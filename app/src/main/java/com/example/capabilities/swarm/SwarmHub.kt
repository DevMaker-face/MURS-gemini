package com.example.capabilities.swarm

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.Closeable
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "SwarmHub"

private data class HubRuntime(
    val desiredEnabled: Boolean = false,
    val running: Boolean = false,
    val port: Int = 0,
    val lastError: String? = null,
    val bluetoothEnabled: Boolean = false,
    val bluetoothActive: Boolean = false,
    val bluetoothStatus: String = "",
    val remoteEnabled: Boolean = false,
    val remoteConnected: Boolean = false,
    val remoteProvider: SwarmRemoteProvider = SwarmRemoteProvider.FIREBASE,
    val remoteRelayUrl: String = SWARM_DEFAULT_RELAY_URL,
    val remoteStatus: String = "",
    val remoteAuthSignedIn: Boolean = false,
    val remoteAuthUid: String = "",
    val remoteAuthLabel: String = "",
    val mqttHost: String = SWARM_DEFAULT_MQTT_HOST,
    val mqttPort: Int = SWARM_DEFAULT_MQTT_PORT,
    val mqttTls: Boolean = true,
    val mqttUsername: String = "",
    val mqttTopicPrefix: String = SWARM_DEFAULT_MQTT_TOPIC_PREFIX,
)

private data class OnlineInfo(
    val connection: SwarmConnection,
    val sas: String,
    val attachedAtMs: Long,
)

private data class PendingPing(
    val peerKey: String,
    val deferred: CompletableDeferred<Unit>,
)

private data class BaseState(
    val identity: SwarmOwnIdentity?,
    val runtime: HubRuntime,
    val records: List<SwarmPeerRecord>,
    val blocks: List<PeerBlock>,
)

private class RateWindow(private val maxPerMinute: Int = 60) {
    private val timestamps = ArrayDeque<Long>()

    fun allow(nowMs: Long): Boolean {
        while (timestamps.isNotEmpty() && nowMs - timestamps.first() > 60_000L) {
            timestamps.removeFirst()
        }
        if (timestamps.size >= maxPerMinute) return false
        timestamps.addLast(nowMs)
        return true
    }
}

/**
 * Núcleo de interconectividad LAN de MUR (Fase 1):
 *  - Identidad de par persistente (ECDSA/ECDH P-256).
 *  - Descubrimiento mDNS/NSD (`_mur-swarm._tcp`) con respaldo UDP broadcast.
 *  - Servidor TCP efímero + conexiones salientes con handshake autenticado y SAS.
 *  - Registro de pares (TOFU + aprobación), bloqueo local y cuarentena.
 *  - Bandeja local acotada para mensajes de pares aprobados que pasan el filtro.
 *
 * La voz, los canales por epochs, la delegación en clúster y Bluetooth llegan en
 * fases posteriores; este hub sienta la base de transporte y confianza.
 */
class SwarmHub(
    context: Context,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    val identityManager: SwarmIdentityManager = SwarmIdentityManager(
        File(context.applicationContext.filesDir, "swarm"),
        clockMs,
    ),
    val registry: SwarmPeerRegistry = SwarmPeerRegistry(
        File(context.applicationContext.filesDir, "swarm"),
        clockMs,
    ),
    val blockRegistry: PeerBlockRegistry = PeerBlockRegistry(
        File(context.applicationContext.filesDir, "swarm"),
        clockMs,
    ),
    val inbox: SwarmInboxStore = SwarmInboxStore(
        File(context.applicationContext.filesDir, "swarm"),
        clockMs,
    ),
    private val onNotice: (String) -> Unit = {},
    private val onPeerMessage: (
        peerId: String,
        peerName: String,
        text: String,
        safetyLabel: String,
        dialogue: SwarmDialogueInbound,
    ) -> Unit = { _, _, _, _, _ -> },
    private val onDialogueStart: (peerId: String, peerName: String) -> Unit = { _, _ -> },
    private val onDialogueSpoken: (peerId: String, text: String) -> Unit = { _, _ -> },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : SwarmController, Closeable {

    private val appContext: Context = context.applicationContext
    private val opMutex = Mutex()
    @Volatile
    private var callbackOwner: Any? = null
    @Volatile
    private var onNoticeCb: (String) -> Unit = onNotice
    @Volatile
    private var onPeerMessageCb: (
        peerId: String,
        peerName: String,
        text: String,
        safetyLabel: String,
        dialogue: SwarmDialogueInbound,
    ) -> Unit = onPeerMessage
    @Volatile
    private var onDialogueStartCb: (peerId: String, peerName: String) -> Unit = onDialogueStart
    @Volatile
    private var onDialogueSpokenCb: (peerId: String, text: String) -> Unit = onDialogueSpoken
    @Volatile
    private var onNetworkingPacketCb: (
        peerId: String,
        peerName: String,
        packet: com.example.capabilities.networking.NetworkingWirePacket,
    ) -> Unit = { _, _, _ -> }
    @Volatile
    private var onPeerConnectedCb: (peerId: String, peerName: String) -> Unit = { _, _ -> }
    @Volatile
    private var onPeerFileReceivedCb: (
        peerId: String,
        peerName: String,
        relativePath: String,
        fileName: String,
        totalBytes: Long,
        sha256Short: String,
        note: String,
    ) -> Unit = { _, _, _, _, _, _, _ -> }
    private val pcWorkspace = com.example.capabilities.pc.PcWorkspace(File(appContext.filesDir, "workspace"))
    private val fileReassembler = SwarmFileReassembler(pcWorkspace, clockMs)
    val peerOutbox = SwarmOutboxStore(File(appContext.filesDir, "swarm"), clockMs)
    val relationships = SwarmRelationshipStore(File(appContext.filesDir, "swarm"), clockMs)
    private val networkingJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun attachCallbacks(
        owner: Any,
        onNotice: (String) -> Unit,
        onPeerMessage: (
            peerId: String,
            peerName: String,
            text: String,
            safetyLabel: String,
            dialogue: SwarmDialogueInbound,
        ) -> Unit,
        onDialogueStart: (peerId: String, peerName: String) -> Unit,
        onDialogueSpoken: (peerId: String, text: String) -> Unit,
    ) {
        callbackOwner = owner
        onNoticeCb = onNotice
        onPeerMessageCb = onPeerMessage
        onDialogueStartCb = onDialogueStart
        onDialogueSpokenCb = onDialogueSpoken
    }

    /** Conecta el receptor de paquetes prioritarios de networking de usuarios (`__SWARM_NET__`). */
    fun setNetworkingPacketListener(
        listener: (peerId: String, peerName: String, packet: com.example.capabilities.networking.NetworkingWirePacket) -> Unit,
    ) {
        onNetworkingPacketCb = listener
    }

    /** Notifica cuando un par aprobado queda conectado para sincronizar el Tablón del círculo. */
    fun setPeerConnectedListener(
        listener: (peerId: String, peerName: String) -> Unit,
    ) {
        onPeerConnectedCb = listener
    }

    /** Notifica cuando un archivo colaborativo recibido de un par aprobado queda guardado en workspace/swarm_inbox/. */
    fun setPeerFileReceivedListener(
        listener: (
            peerId: String,
            peerName: String,
            relativePath: String,
            fileName: String,
            totalBytes: Long,
            sha256Short: String,
            note: String,
        ) -> Unit,
    ) {
        onPeerFileReceivedCb = listener
    }

    fun detachCallbacks(owner: Any) {
        if (callbackOwner !== owner) return
        callbackOwner = null
        onNoticeCb = {}
        onPeerMessageCb = { _, _, _, _, _ -> }
        onDialogueStartCb = { _, _ -> }
        onDialogueSpokenCb = { _, _ -> }
    }

    private val _identity = MutableStateFlow<SwarmOwnIdentity?>(null)
    private val _runtime = MutableStateFlow(HubRuntime())
    private val online = MutableStateFlow<Map<String, OnlineInfo>>(emptyMap())
    private val _alerts = MutableStateFlow<List<SwarmAlert>>(emptyList())
    private val dialogue = SwarmDialogueEngine(clockMs = clockMs)

    private val baseState = combine(
        _identity,
        _runtime,
        registry.records,
        blockRegistry.blocks,
    ) { identity, runtime, records, blocks ->
        BaseState(identity, runtime, records, blocks)
    }

    override val state: StateFlow<SwarmRuntimeState> = combine(
        baseState,
        inbox.messages,
        online,
        _alerts,
        dialogue.state,
    ) { base, inboxMessages, onlineMap, alerts, dialogueState ->
        buildRuntimeState(base, inboxMessages, onlineMap, alerts, dialogueState)
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = SwarmRuntimeState(),
    )

    private val lifecycleLock = Any()
    private val connectionLock = Any()
    private val alertsLock = Any()
    private val wakeRate = RateWindow(maxPerMinute = 6)
    private var startInProgress = false

    private val connections = ConcurrentHashMap<String, SwarmConnection>()
    private val pendingPings = ConcurrentHashMap<String, PendingPing>()
    private val connectThrottle = ConcurrentHashMap<String, Long>()
    private val remoteConnectThrottle = ConcurrentHashMap<String, Long>()
    private val announcedPending = ConcurrentHashMap.newKeySet<String>()
    private val announcedSas = ConcurrentHashMap.newKeySet<String>()
    /** Perfil público de networking de este MUR (se intercambia con pares aprobados). */
    private var localProfile = SwarmPeerProfile(
        peerId = "",
        publicName = "",
        interests = emptyList(),
        capabilities = listOf("lan", "chat", "networking"),
        email = "",
    )
    /** Perfiles recibidos de pares aprobados. */
    private val profilesByPeer = ConcurrentHashMap<String, SwarmPeerProfile>()
    /** Proximidad híbrida por par: cerca si está online por red y la cámara detecta persona. */
    private val proximityByPeer = ConcurrentHashMap<String, SwarmProximity>()
    /** Canales MUR-MUR conocidos por este dispositivo (channelId -> canal). */
    private val channels = ConcurrentHashMap<String, SwarmChannel>()

    private var server: SwarmTcpServer? = null
    private var udpSocket: DatagramSocket? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var nsdManager: NsdManager? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var registered = false
    private var discovering = false
    @Volatile
    private var lastNsdAttemptMs = 0L
    private var ourServiceName: String = ""
    private val discoveredServices = ConcurrentHashMap<String, NsdServiceInfo>()
    private val discoveryJobs = mutableListOf<Job>()
    private var dialogueTickerJob: Job? = null
    private val dialogueStartPending = ConcurrentHashMap.newKeySet<String>()
    @Volatile
    private var dialogueTurnActive: Boolean = false
    @Volatile
    private var lowPowerMode: Boolean = false

    fun setLowPowerMode(lowPower: Boolean) {
        if (lowPowerMode == lowPower) return
        lowPowerMode = lowPower
        runCatching { bluetoothTransport.setLowPowerMode(lowPower) }
    }

    private val bluetoothTransport by lazy {
        SwarmBluetoothTransport(
            context = appContext,
            identityProvider = { _identity.value ?: identityManager.loadOrCreate() },
            isBlocked = { pid, fp -> blockRegistry.isBlocked(pid.orEmpty(), fp) },
            hasActiveConnection = { key -> activeConnection(key) != null },
            authorizePeer = { card, btAddr, _ ->
                authorizePeerCard(card = card, host = null, port = null, bluetoothAddress = btAddr)
            },
            onConnection = { conn -> attachConnection(conn) },
            knownPeersProvider = { registry.records.value },
            onStatusChanged = { active, status ->
                _runtime.update { it.copy(bluetoothActive = active, bluetoothStatus = status) }
            },
            clockMs = clockMs,
        )
    }

    val googleAuthManager = SwarmGoogleAuthManager(appContext)

    init {
        activeInstanceRef = java.lang.ref.WeakReference(this)
        scope.launch {
            googleAuthManager.userState.collect { authSnap ->
                _runtime.update {
                    it.copy(
                        remoteAuthSignedIn = authSnap.signedIn,
                        remoteAuthUid = authSnap.uid,
                        remoteAuthLabel = authSnap.label,
                    )
                }
                val rt = _runtime.value
                if (rt.running && rt.remoteEnabled && rt.remoteProvider == SwarmRemoteProvider.FIREBASE) {
                    opMutex.withLock {
                        if (authSnap.signedIn) firebaseTransport.start() else firebaseTransport.stop()
                    }
                }
            }
        }
    }

    private val remoteTransport: SwarmRemoteTransport by lazy {
        SwarmRemoteTransport(
            identityProvider = { _identity.value ?: identityManager.loadOrCreate() },
            isBlocked = { pid, fp -> blockRegistry.isBlocked(pid.orEmpty(), fp) },
            peerRelayProvider = { pid -> registry.find(pid)?.lastRelayUrl },
            authorizePeer = { card, relayUrl ->
                authorizePeerCard(card = card, host = null, port = null, relayUrl = relayUrl)
            },
            onConnection = { conn -> attachConnection(conn) },
            onStatusChanged = { connected, status ->
                if (_runtime.value.remoteProvider == SwarmRemoteProvider.HTTPS_RELAY) {
                    _runtime.update { it.copy(remoteConnected = connected, remoteStatus = status) }
                }
            },
        )
    }

    private val firebaseTransport: SwarmFirebaseTransport by lazy {
        SwarmFirebaseTransport(
            context = appContext,
            identityProvider = { _identity.value ?: identityManager.loadOrCreate() },
            isBlocked = { pid, fp -> blockRegistry.isBlocked(pid.orEmpty(), fp) },
            peerUidProvider = { pid -> registry.find(pid)?.lastRemoteUid },
            authorizePeer = { card, remoteUid ->
                authorizePeerCard(card = card, host = null, port = null, remoteUid = remoteUid)
            },
            onPeerDiscoveredSameAccount = { card, uid ->
                val res = registry.upsertSeen(card = card, remoteUid = uid)
                val record = when (res) {
                    is SwarmPeerUpsert.NewPending -> res.record
                    is SwarmPeerUpsert.Known -> res.record
                    else -> null
                }
                if (record != null && _runtime.value.running && _runtime.value.remoteEnabled &&
                    activeConnection(record.card.peerId.lowercase()) == null
                ) {
                    launchThrottledRemoteConnect(record)
                }
            },
            onConnection = { conn -> attachConnection(conn) },
            onStatusChanged = { connected, status ->
                if (_runtime.value.remoteProvider == SwarmRemoteProvider.FIREBASE) {
                    _runtime.update { it.copy(remoteConnected = connected, remoteStatus = status) }
                }
            },
        )
    }

    private val mqttTransport: SwarmMqttTransport by lazy {
        SwarmMqttTransport(
            identityProvider = { _identity.value ?: identityManager.loadOrCreate() },
            isBlocked = { pid, fp -> blockRegistry.isBlocked(pid.orEmpty(), fp) },
            authorizePeer = { card ->
                authorizePeerCard(card = card, host = null, port = null)
            },
            onConnection = { conn -> attachConnection(conn) },
            onStatusChanged = { connected, status ->
                if (_runtime.value.remoteProvider == SwarmRemoteProvider.MQTT) {
                    _runtime.update { it.copy(remoteConnected = connected, remoteStatus = status) }
                }
            },
        )
    }

    private var activeMqttConfig: MqttBrokerConfig = MqttBrokerConfig()

    // --- Ciclo de vida ------------------------------------------------------

    /** Actualiza las preferencias de Bluetooth y transporte Remoto (Firebase / MQTT / HTTPS) en runtime. */
    fun configureTransports(
        bluetoothEnabled: Boolean,
        remoteEnabled: Boolean,
        remoteProvider: SwarmRemoteProvider = SwarmRemoteProvider.FIREBASE,
        relayUrl: String = SWARM_DEFAULT_RELAY_URL,
        mqttConfig: MqttBrokerConfig = MqttBrokerConfig(),
    ) {
        val cleanRelay = RemoteTopicDirectory.normalizeRelayUrl(relayUrl, allowLocalHttp = true)
            ?: SWARM_DEFAULT_RELAY_URL
        activeMqttConfig = mqttConfig
        _runtime.update {
            it.copy(
                bluetoothEnabled = bluetoothEnabled,
                remoteEnabled = remoteEnabled,
                remoteProvider = remoteProvider,
                remoteRelayUrl = cleanRelay,
                mqttHost = mqttConfig.host,
                mqttPort = mqttConfig.port,
                mqttTls = mqttConfig.useTls,
                mqttUsername = mqttConfig.username,
                mqttTopicPrefix = mqttConfig.topicPrefix,
            )
        }
        scope.launch {
            opMutex.withLock {
                if (_runtime.value.running) {
                    if (bluetoothEnabled) bluetoothTransport.start() else bluetoothTransport.stop()
                    applyRemoteTransportLocked(remoteEnabled, remoteProvider, cleanRelay, mqttConfig)
                }
            }
        }
    }

    /** Aplica la configuración persistida completa del Enjambre (reutilizado por UI y Servicio 2º plano). */
    fun applyConfig(cfg: com.example.capabilities.config.MurCapabilitiesConfig) {
        setDialogueAutoEnabled(cfg.swarmDialogueEnabled)
        setBackgroundContinue(cfg.swarmBackgroundContinue)
        configureTransports(
            bluetoothEnabled = cfg.swarmBluetoothEnabled,
            remoteEnabled = cfg.swarmRemoteEnabled,
            remoteProvider = SwarmRemoteProvider.fromId(cfg.swarmRemoteProvider),
            relayUrl = cfg.swarmRelayUrl,
            mqttConfig = MqttBrokerConfig.normalize(
                host = cfg.swarmMqttHost,
                port = cfg.swarmMqttPort,
                useTls = cfg.swarmMqttTls,
                username = cfg.swarmMqttUsername,
                password = cfg.swarmMqttPassword,
                topicPrefix = cfg.swarmMqttTopicPrefix,
            ) ?: MqttBrokerConfig(),
        )
    }

    private fun applyRemoteTransportLocked(
        remoteEnabled: Boolean,
        provider: SwarmRemoteProvider,
        relayUrl: String,
        mqttConfig: MqttBrokerConfig,
    ) {
        if (!remoteEnabled) {
            firebaseTransport.stop()
            mqttTransport.stop()
            remoteTransport.stop()
            _runtime.update { it.copy(remoteConnected = false, remoteStatus = "Apagado") }
            return
        }
        when (provider) {
            SwarmRemoteProvider.FIREBASE -> {
                mqttTransport.stop()
                remoteTransport.stop()
                firebaseTransport.start()
            }
            SwarmRemoteProvider.MQTT -> {
                firebaseTransport.stop()
                remoteTransport.stop()
                mqttTransport.start(mqttConfig)
            }
            SwarmRemoteProvider.HTTPS_RELAY -> {
                firebaseTransport.stop()
                mqttTransport.stop()
                remoteTransport.start(relayUrl)
            }
        }
    }

    fun beforeFirebaseSignOut() {
        runCatching { firebaseTransport.stop() }
    }

    /** Reintenta iniciar Bluetooth tras conceder permisos o encender el adaptador. */
    fun refreshBluetoothTransport() {
        scope.launch {
            opMutex.withLock {
                if (_runtime.value.running && _runtime.value.bluetoothEnabled) {
                    bluetoothTransport.start()
                }
            }
        }
    }

    override fun start() {
        synchronized(lifecycleLock) {
            if (startInProgress || _runtime.value.running) {
                _runtime.update { it.copy(desiredEnabled = true) }
                if (startInProgress) return
                if (_runtime.value.running) return
            }
            _runtime.update { it.copy(desiredEnabled = true, lastError = null) }
            startInProgress = true
        }
        scope.launch {
            try {
                opMutex.withLock {
                    if (_runtime.value.desiredEnabled && !_runtime.value.running) startInternal()
                }
            } catch (e: Exception) {
                Log.w(TAG, "No se pudo iniciar el enjambre", e)
                _runtime.update {
                    it.copy(
                        running = false,
                        port = 0,
                        lastError = e.message ?: "No se pudo iniciar el enjambre",
                    )
                }
                onNoticeCb("No pude iniciar Enjambre: ${e.message ?: "error de red"}")
            } finally {
                synchronized(lifecycleLock) { startInProgress = false }
            }
        }
    }

    override fun stop() {
        val wasActive: Boolean = synchronized(lifecycleLock) {
            val active = _runtime.value.desiredEnabled || _runtime.value.running || startInProgress
            startInProgress = false
            _runtime.update { it.copy(desiredEnabled = false) }
            active
        }
        if (!wasActive) return
        scope.launch {
            opMutex.withLock {
                if (!_runtime.value.desiredEnabled) closeNetworkResources()
            }
        }
    }

    val isSwarmDesiredOrRunning: Boolean
        get() = _runtime.value.desiredEnabled || _runtime.value.running

    /**
     * Verifica y reactiva los transportes del Enjambre tras volver de suspensión
     * o durante el mantenimiento periódico en segundo plano.
     */
    fun ensureAlive() {
        val rt = _runtime.value
        if (!rt.desiredEnabled) return
        if (!rt.running) {
            start()
            return
        }
        runCatching {
            val lock = multicastLock
            if (lock != null && !lock.isHeld) lock.acquire()
        }
        val own = _identity.value ?: identityManager.loadOrCreate()
        val listeningPort = rt.port
        if (listeningPort in 1..65535 && (udpSocket == null || udpSocket?.isClosed == true)) {
            runCatching { startUdp(own, listeningPort) }
        }
        val now = clockMs()
        if (listeningPort in 1..65535 && !discovering && now - lastNsdAttemptMs > 20_000L) {
            runCatching {
                val nsd = nsdManager
                discoveryListener?.let { runCatching { nsd?.stopServiceDiscovery(it) } }
                registrationListener?.let { runCatching { nsd?.unregisterService(it) } }
                startNsd(own, listeningPort)
            }
        }
        if (rt.bluetoothEnabled && !rt.bluetoothActive) {
            runCatching { bluetoothTransport.start() }
        }
        if (rt.remoteEnabled) {
            when (rt.remoteProvider) {
                SwarmRemoteProvider.FIREBASE -> {
                    runCatching { firebaseTransport.ensureConnected() }
                }
                SwarmRemoteProvider.MQTT -> {
                    if (!rt.remoteConnected && activeMqttConfig.host.isNotBlank()) {
                        runCatching { mqttTransport.start(activeMqttConfig) }
                    }
                }
                SwarmRemoteProvider.HTTPS_RELAY -> {
                    if (!rt.remoteConnected) {
                        runCatching { remoteTransport.start(rt.remoteRelayUrl) }
                    }
                }
            }
            maybeReconnectRemotePeers()
        }
    }

    /**
     * Reacciona al instante cuando Android cambia de red (Wi-Fi ↔ datos móviles)
     * o recupera conectividad tras Doze, sin esperar al siguiente ciclo de 30 s.
     */
    fun onNetworkChanged() {
        val rt = _runtime.value
        if (!rt.desiredEnabled) return
        lastNsdAttemptMs = 0L
        ensureAlive()
    }

    fun compactNotificationStatus(): String {
        val snapshot = state.value
        return when {
            !snapshot.running && snapshot.enabled -> "Enjambre · reconectando…"
            !snapshot.running -> "Enjambre en pausa"
            snapshot.onlineCount > 0 -> "Enjambre activo · ${snapshot.onlineCount} en línea"
            snapshot.remoteEnabled && snapshot.remoteConnected ->
                "Enjambre activo · ${snapshot.remoteProvider.labelEs}"
            snapshot.bluetoothActive -> "Enjambre activo · WiFi + Bluetooth"
            else -> "Enjambre activo · buscando pares"
        }
    }

    private fun startInternal() {
        val own = identityManager.loadOrCreate()
        _identity.value = own

        // 1) Servidor TCP en puerto efímero (se anuncia por NSD y UDP).
        val tcpServer = SwarmTcpServer(
            identityProvider = { _identity.value ?: identityManager.loadOrCreate() },
            authorizePeer = { card, host, _ ->
                // El puerto remoto de una conexión entrante es efímero (no el de
                // escucha del par); se conserva el último puerto conocido y el
                // descubrimiento NSD/UDP aportará el puerto real de escucha.
                authorizePeerCard(card, host, null)
            },
            onConnection = { conn -> attachConnection(conn) },
            clockMs = clockMs,
            onRejected = { reason -> Log.d(TAG, "Conexión entrante rechazada: $reason") },
        )
        val port = tcpServer.start(0)
        server = tcpServer
        _runtime.update { it.copy(running = true, port = port, lastError = null) }

        // 2) Descubrimiento mDNS/NSD + respaldo UDP broadcast.
        val errors = mutableListOf<String>()
        runCatching { startNsd(own, port) }.onFailure { e ->
            Log.w(TAG, "NSD no disponible", e)
            errors += "mDNS: ${e.message ?: "no disponible"}"
        }
        runCatching { startUdp(own, port) }.onFailure { e ->
            Log.w(TAG, "UDP de descubrimiento no disponible", e)
            errors += "UDP: ${e.message ?: "no disponible"}"
        }
        if (errors.isNotEmpty()) {
            _runtime.update { it.copy(lastError = errors.joinToString(" · ")) }
        }
        val rt = _runtime.value
        if (rt.bluetoothEnabled) {
            runCatching { bluetoothTransport.start() }
        }
        if (rt.remoteEnabled) {
            runCatching {
                applyRemoteTransportLocked(true, rt.remoteProvider, rt.remoteRelayUrl, activeMqttConfig)
            }
        }
        startDialogueTicker()
    }

    private fun startDialogueTicker() {
        dialogueTickerJob?.cancel()
        dialogueTickerJob = scope.launch(Dispatchers.IO) {
            while (currentCoroutineContext().isActive) {
                delay(if (lowPowerMode) 30_000L else 15_000L)
                runCatching {
                    dialogue.tick().forEach { paused ->
                        addAlert(
                            kind = SwarmAlertKind.INFO,
                            peerId = paused.peerId,
                            message = "Conversación con ${paused.peerName} en pausa: ${paused.reason.ifBlank { "sin actividad" }}.",
                            notify = false,
                        )
                    }
                    retryEligibleDialogues()
                    maybeReconnectRemotePeers()
                }
            }
        }
    }

    private fun launchThrottledRemoteConnect(rec: SwarmPeerRecord) {
        val key = rec.card.peerId.lowercase()
        val now = clockMs()
        val last = remoteConnectThrottle[key]
        if (last != null && now - last < 20_000L) return
        remoteConnectThrottle[key] = now
        if (remoteConnectThrottle.size > 256) {
            remoteConnectThrottle.entries.removeIf { now - it.value > 120_000L }
        }
        scope.launch(Dispatchers.IO) {
            connectRemoteByProviderSync(rec)
        }
    }

    private fun maybeReconnectRemotePeers() {
        val rt = _runtime.value
        if (!rt.running || !rt.remoteEnabled) return
        if (rt.remoteProvider == SwarmRemoteProvider.FIREBASE) {
            firebaseTransport.ensureConnected()
        }
        registry.records.value
            .filter {
                it.status != SwarmPeerStatus.REVOKED &&
                    !blockRegistry.isBlocked(it.card.peerId, it.card.fingerprint)
            }
            .forEach { rec ->
                val key = rec.card.peerId.lowercase()
                if (activeConnection(key) == null) {
                    launchThrottledRemoteConnect(rec)
                }
            }
    }

    private fun retryEligibleDialogues() {
        if (!dialogue.state.value.autoEnabled) return
        registry.records.value
            .filter { it.status == SwarmPeerStatus.APPROVED }
            .forEach { rec ->
                val key = rec.card.peerId.lowercase()
                if (activeConnection(key) != null) maybeStartDialogue(rec, key)
            }
    }

    private fun closeNetworkResources() {
        dialogueTickerJob?.cancel()
        dialogueTickerJob = null
        runCatching {
            val nsd = nsdManager
            val disc = discoveryListener
            if (discovering) runCatching { nsd?.stopServiceDiscovery(disc) }
            val reg = registrationListener
            if (registered) runCatching { nsd?.unregisterService(reg) }
        }
        discovering = false
        registered = false
        nsdManager = null
        discoveryListener = null
        registrationListener = null
        ourServiceName = ""
        discoveredServices.clear()

        val jobs = discoveryJobs.toList()
        discoveryJobs.clear()
        jobs.forEach { runCatching { it.cancel() } }

        runCatching { udpSocket?.close() }
        udpSocket = null
        runCatching {
            multicastLock?.let { lock -> if (lock.isHeld) lock.release() }
        }
        multicastLock = null

        val active = synchronized(connectionLock) {
            val copy = connections.values.toList()
            connections.clear()
            copy
        }
        active.forEach { runCatching { it.close() } }
        online.value = emptyMap()

        val pings = pendingPings.values.toList()
        pendingPings.clear()
        pings.forEach { it.deferred.completeExceptionally(CancellationException("Conexión cerrada")) }

        dialogueStartPending.clear()
        dialogue.pauseAllBySystem("Enjambre apagado")
        runCatching { bluetoothTransport.stop() }
        runCatching { firebaseTransport.stop() }
        runCatching { mqttTransport.stop() }
        runCatching { remoteTransport.stop() }
        runCatching { server?.close() }
        server = null
        announcedSas.clear()
        _runtime.update {
            it.copy(
                running = false,
                port = 0,
                bluetoothActive = false,
                remoteConnected = false,
            )
        }
    }

    override fun close() = shutdown()

    fun shutdown() {
        synchronized(lifecycleLock) {
            startInProgress = false
            _runtime.update { it.copy(desiredEnabled = false) }
        }
        runCatching { closeNetworkResources() }
        runCatching { bluetoothTransport.close() }
        runCatching { firebaseTransport.close() }
        runCatching { mqttTransport.close() }
        runCatching { remoteTransport.close() }
        runCatching { googleAuthManager.release() }
        if (activeInstanceRef.get() === this) {
            activeInstanceRef = java.lang.ref.WeakReference(null)
        }
        synchronized(singletonLock) {
            if (singletonInstance === this) singletonInstance = null
        }
        scope.cancel()
    }

    // --- Descubrimiento mDNS/NSD -------------------------------------------

    private fun startNsd(own: SwarmOwnIdentity, port: Int) {
        lastNsdAttemptMs = clockMs()
        val nsd = appContext.getSystemService(NsdManager::class.java)
            ?: throw IllegalStateException("NsdManager no disponible")
        nsdManager = nsd
        ourServiceName = "MUR-${own.peerId.filter { it.isLetterOrDigit() }.take(8)}"
        val serviceInfo = NsdServiceInfo().apply {
            serviceName = ourServiceName
            serviceType = SWARM_SERVICE_TYPE
            this.port = port
            if (Build.VERSION.SDK_INT >= 30) {
                setAttribute("v", SWARM_PROTOCOL_VERSION.toString())
                setAttribute("pid", own.peerId)
                setAttribute("fp", own.card.fingerprint)
            }
        }
        @Suppress("DEPRECATION")
        val registration = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                registered = true
                Log.d(TAG, "NSD registrado: ${info.serviceName}")
            }

            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                registered = false
                Log.w(TAG, "NSD registro falló: $errorCode")
            }

            override fun onServiceUnregistered(info: NsdServiceInfo) {
                registered = false
            }

            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                registered = false
            }
        }
        registrationListener = registration
        @Suppress("DEPRECATION")
        nsd.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, registration)

        @Suppress("DEPRECATION")
        val discovery = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                discovering = true
                Log.d(TAG, "NSD descubrimiento iniciado")
            }

            override fun onServiceFound(info: NsdServiceInfo) {
                if (info.serviceName == ourServiceName) return
                val pid = attributeText(info, "pid")
                if (pid != null && (pid.equals(own.peerId, ignoreCase = true) || blockRegistry.isBlocked(pid))) {
                    return
                }
                discoveredServices[info.serviceName] = info
                resolveNsdService(nsd, info)
            }

            override fun onServiceLost(info: NsdServiceInfo) {
                discoveredServices.remove(info.serviceName)
            }

            override fun onDiscoveryStopped(serviceType: String) {
                discovering = false
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                discovering = false
                Log.w(TAG, "NSD inicio de descubrimiento falló: $errorCode")
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "NSD parada de descubrimiento falló: $errorCode")
            }
        }
        discoveryListener = discovery
        @Suppress("DEPRECATION")
        nsd.discoverServices(SWARM_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery)

        // Re-resuelve servicios conocidos cada pocos segundos para reconectar
        // si una conexión se pierde aunque no llegue un nuevo onServiceFound.
        discoveryJobs += scope.launch(Dispatchers.IO) {
            while (currentCoroutineContext().isActive) {
                val intervalMs = when {
                    lowPowerMode -> 60_000L
                    online.value.isNotEmpty() -> 25_000L
                    else -> 12_000L
                }
                delay(intervalMs)
                val snapshot = discoveredServices.values.toList()
                snapshot.forEach { info ->
                    val pid = attributeText(info, "pid")
                    if (pid != null && activeConnection(pid.lowercase()) != null) return@forEach
                    resolveNsdService(nsd, info)
                }
            }
        }
    }

    private fun attributeText(info: NsdServiceInfo, key: String): String? = runCatching {
        if (Build.VERSION.SDK_INT < 30) return@runCatching null
        val attrs = info.attributes ?: return@runCatching null
        val raw = attrs[key] ?: return@runCatching null
        String(raw, Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
    }.getOrNull()

    @Suppress("DEPRECATION")
    private fun resolveNsdService(nsd: NsdManager, info: NsdServiceInfo) {
        val listener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.d(TAG, "NSD resolve falló (${serviceInfo.serviceName}): $errorCode")
            }

            override fun onServiceResolved(resolved: NsdServiceInfo) {
                val host = runCatching {
                    resolved.host?.hostAddress
                        ?: if (Build.VERSION.SDK_INT >= 34) {
                            resolved.hostAddresses?.firstOrNull { it is Inet4Address }?.hostAddress
                                ?: resolved.hostAddresses?.firstOrNull()?.hostAddress
                        } else {
                            null
                        }
                }.getOrNull()
                if (host.isNullOrBlank()) return
                val port = resolved.port
                if (port !in 1..65535) return
                val pid = attributeText(resolved, "pid")
                val fp = attributeText(resolved, "fp")
                val ownId = _identity.value?.peerId
                if (pid != null && (pid.equals(ownId, ignoreCase = true) || blockRegistry.isBlocked(pid))) return
                scope.launch(Dispatchers.IO) {
                    connectAsync(host, port, pid, fp)
                }
            }
        }
        runCatching { nsd.resolveService(info, listener) }.onFailure {
            Log.d(TAG, "No pude resolver ${info.serviceName}: ${it.message}")
        }
    }

    // --- Descubrimiento UDP broadcast (respaldo y reconexión rápida) -------

    private fun startUdp(own: SwarmOwnIdentity, port: Int) {
        val socket = DatagramSocket(null).apply {
            reuseAddress = true
            broadcast = true
            bind(InetSocketAddress(SWARM_UDP_PORT))
        }
        udpSocket = socket
        runCatching {
            val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wifi?.createMulticastLock("mur-swarm")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }

        discoveryJobs += scope.launch(Dispatchers.IO) {
            val buffer = ByteArray(SWARM_MAX_BEACON_BYTES)
            while (currentCoroutineContext().isActive && !socket.isClosed) {
                val packet = DatagramPacket(buffer, buffer.size)
                val received = try {
                    socket.receive(packet)
                    true
                } catch (e: Exception) {
                    if (socket.isClosed) break else false
                }
                if (!received) continue
                val beacon = SwarmDiscoveryBeacon.decode(packet.data.copyOf(packet.length)) ?: continue
                if (beacon.pid.equals(own.peerId, ignoreCase = true)) continue
                if (blockRegistry.isBlocked(beacon.pid, beacon.fp)) continue
                val host = packet.address?.hostAddress ?: continue
                scope.launch(Dispatchers.IO) {
                    connectAsync(
                        host = host,
                        port = beacon.port,
                        expectedPeerId = beacon.pid,
                        expectedFingerprint = beacon.fp,
                    )
                }
            }
        }

        discoveryJobs += scope.launch(Dispatchers.IO) {
            val payload = runCatching { SwarmDiscoveryBeacon.encode(own.card, port) }.getOrNull()
                ?: return@launch
            while (currentCoroutineContext().isActive && !socket.isClosed) {
                runCatching {
                    val packetTargets = broadcastTargets()
                    packetTargets.forEach { address ->
                        socket.send(DatagramPacket(payload, payload.size, address, SWARM_UDP_PORT))
                    }
                }
                val udpDelayMs = when {
                    lowPowerMode -> 45_000L
                    online.value.isNotEmpty() -> 15_000L
                    else -> 5_000L
                }
                delay(udpDelayMs)
            }
        }
    }

    private fun broadcastTargets(): List<InetAddress> {
        val out = LinkedHashSet<InetAddress>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                iface.interfaceAddresses.forEach { addr ->
                    val broadcast = addr.broadcast
                    if (broadcast is Inet4Address) out += broadcast
                }
            }
        }
        runCatching { out += InetAddress.getByName("255.255.255.255") }
        return out.take(8)
    }

    // --- Conexiones y confianza --------------------------------------------

    private fun authorizePeerCard(
        card: SwarmPeerCard,
        host: String?,
        port: Int?,
        expectedPeerId: String? = null,
        expectedFingerprint: String? = null,
        bluetoothAddress: String? = null,
        relayUrl: String? = null,
        remoteUid: String? = null,
    ): Boolean {
        val own = _identity.value ?: identityManager.loadOrCreate()
        if (card.peerId.equals(own.peerId, ignoreCase = true)) return false
        if (expectedPeerId != null && !card.peerId.equals(expectedPeerId, ignoreCase = true)) {
            addAlert(
                kind = SwarmAlertKind.SECURITY,
                peerId = card.peerId,
                message = "Respuesta de identidad inesperada al conectar con ${expectedPeerId.take(8)}…; conexión rechazada.",
                notify = true,
            )
            return false
        }
        if (expectedFingerprint != null && expectedFingerprint != card.fingerprint) {
            addAlert(
                kind = SwarmAlertKind.SECURITY,
                peerId = card.peerId,
                message = "La huella de ${card.displayName} no coincide con la anunciada en la red; conexión rechazada.",
                notify = true,
            )
            return false
        }
        if (blockRegistry.isBlocked(card.peerId, card.fingerprint)) return false

        return when (val result = registry.upsertSeen(card, host, port, bluetoothAddress = bluetoothAddress, relayUrl = relayUrl, remoteUid = remoteUid)) {
            is SwarmPeerUpsert.Invalid -> false
            is SwarmPeerUpsert.IdentityChanged -> {
                addAlert(
                    kind = SwarmAlertKind.SECURITY,
                    peerId = card.peerId,
                    message = "El MUR ${result.existing.publicName} presentó una identidad distinta (huella ${card.fingerprint.take(8)}…). Rechazado; olvídalo para volver a emparejar.",
                    notify = true,
                )
                false
            }
            is SwarmPeerUpsert.NewPending -> {
                if (announcedPending.add(card.peerId.lowercase())) {
                    addAlert(
                        kind = SwarmAlertKind.INFO,
                        peerId = card.peerId,
                        message = "Nuevo MUR cercano: ${card.displayName}. Abre Enjambre para confirmar el código y aprobarlo.",
                        notify = true,
                    )
                }
                true
            }
            is SwarmPeerUpsert.Known -> true
        }
    }

    private fun connectAsync(
        host: String,
        port: Int,
        expectedPeerId: String? = null,
        expectedFingerprint: String? = null,
    ) {
        val own = _identity.value ?: identityManager.loadOrCreate()
        if (expectedPeerId != null) {
            if (expectedPeerId.equals(own.peerId, ignoreCase = true)) return
            if (blockRegistry.isBlocked(expectedPeerId, expectedFingerprint)) return
            if (activeConnection(expectedPeerId.lowercase()) != null) return
        } else {
            val alreadyConnected = registry.records.value.any { rec ->
                rec.lastHost == host && rec.lastPort == port &&
                    activeConnection(rec.card.peerId.lowercase()) != null
            }
            if (alreadyConnected) return
        }
        val now = clockMs()
        val throttleKey = expectedPeerId?.lowercase() ?: "$host:$port"
        val last = connectThrottle[throttleKey]
        if (last != null && now - last < 4_000L) return
        connectThrottle[throttleKey] = now
        if (connectThrottle.size > 256) {
            connectThrottle.entries.removeIf { now - it.value > 60_000L }
        }
        connectSync(host, port, expectedPeerId, expectedFingerprint)
    }

    /** Conexión saliente (bloqueante; llamar desde IO). Devuelve la conexión si queda adjunta. */
    private fun connectSync(
        host: String,
        port: Int,
        expectedPeerId: String? = null,
        expectedFingerprint: String? = null,
    ): SwarmConnection? {
        val own = _identity.value ?: identityManager.loadOrCreate()
        if (port !in 1..65535) return null
        if (expectedPeerId != null) {
            if (expectedPeerId.equals(own.peerId, ignoreCase = true)) return null
            if (blockRegistry.isBlocked(expectedPeerId, expectedFingerprint)) return null
        }
        val socket = Socket()
        return try {
            socket.tcpNoDelay = true
            socket.keepAlive = true
            socket.connect(InetSocketAddress(host, port), 4_000)
            val remoteHost = runCatching { socket.inetAddress?.hostAddress }.getOrNull() ?: host
            val conn = SwarmConnection(
                socket = socket,
                identity = own,
                initiator = true,
                clockMs = clockMs,
            )
            conn.performHandshake { card ->
                authorizePeerCard(
                    card = card,
                    host = remoteHost,
                    port = port,
                    expectedPeerId = expectedPeerId,
                    expectedFingerprint = expectedFingerprint,
                )
            }
            attachConnection(conn)
            if (activeConnection(conn.peerCard?.peerId?.lowercase().orEmpty()) === conn) conn else null
        } catch (e: Exception) {
            runCatching { socket.close() }
            null
        }
    }

    private fun attachConnection(conn: SwarmConnection) {
        val card = conn.peerCard
        val session = conn.session
        if (card == null || session == null) {
            conn.close()
            return
        }
        val own = _identity.value ?: identityManager.loadOrCreate()
        val key = card.peerId.lowercase()
        val initiatorId = if (conn.initiator) own.peerId else card.peerId
        val responderId = if (conn.initiator) card.peerId else own.peerId
        // Desempate determinista si ambos MUR conectan a la vez.
        val newPreferred = initiatorId.lowercase() < responderId.lowercase()

        val now = clockMs()
        var keepNew = true
        synchronized(connectionLock) {
            val existing = connections[key]
            if (existing != null && existing !== conn && !existing.isClosed && existing.session != null) {
                val existingPriority = transportPriority(existing.transportKind)
                val newPriority = transportPriority(conn.transportKind)
                val existingInfo = online.value[key]
                val simultaneousTieBreak = existingInfo != null &&
                    kotlin.math.abs(now - existingInfo.attachedAtMs) < 5_000L &&
                    newPreferred
                if (newPriority > existingPriority || simultaneousTieBreak) {
                    connections[key] = conn
                    online.update { it + (key to OnlineInfo(conn, session.sas, now)) }
                    runCatching { existing.close() }
                } else {
                    keepNew = false
                    runCatching { conn.close() }
                }
            } else {
                connections[key] = conn
                online.update { it + (key to OnlineInfo(conn, session.sas, now)) }
            }
        }
        if (!keepNew) return

        val record = registry.find(card.peerId)
        if (record?.status == SwarmPeerStatus.PENDING && announcedSas.add(key)) {
            addAlert(
                kind = SwarmAlertKind.INFO,
                peerId = card.peerId,
                message = "Código de verificación de ${record.publicName}: ${formatSas(session.sas)}. Debe coincidir en ambos MUR antes de aprobar.",
                notify = false,
            )
        }
        if (record != null && record.status == SwarmPeerStatus.APPROVED) {
            maybeStartDialogue(record, key)
            scope.launch(Dispatchers.IO) {
                drainOutboxForPeer(record, conn)
                runCatching { onPeerConnectedCb(record.card.peerId, record.publicName) }
            }
        }

        scope.launch(Dispatchers.IO) {
            readLoop(conn, key, session)
        }
    }

    /**
     * Arranque determinista de la conversación autónoma: al quedar conectados y
     * aprobados ambos MUR, solo el de `peer_id` menor propone el primer tema.
     */
    private fun maybeStartDialogue(record: SwarmPeerRecord, key: String) {
        val own = _identity.value ?: return
        if (record.status != SwarmPeerStatus.APPROVED) return
        if (blockRegistry.isBlocked(record.card.peerId, record.card.fingerprint)) return
        if (activeConnection(key) == null || !dialogue.state.value.autoEnabled) return
        val startedPrimary = dialogue.beginIfEligible(
            localPeerId = own.peerId,
            peerId = record.card.peerId,
            peerName = record.publicName,
            approved = true,
            online = true,
        )
        val startedBackup = !startedPrimary && dialogue.beginBackupIfEligible(
            localPeerId = own.peerId,
            peerId = record.card.peerId,
            peerName = record.publicName,
            approved = true,
            online = true,
        )
        if (!startedPrimary && !startedBackup) return
        val startedAt = dialogue.state.value.thread(record.card.peerId)?.startedAtMs ?: clockMs()
        val token = "${key}:$startedAt"
        if (!dialogueStartPending.add(token)) return
        scope.launch(Dispatchers.IO) {
            try {
                // El inicio primario espera un instante a que se estabilice la conexión;
                // el respaldo del lado mayor da tiempo a recibir el primer mensaje del menor.
                delay(if (startedPrimary) 2_500L else 20_000L)
                val stillOnline = activeConnection(key) != null
                val current = registry.find(record.card.peerId)
                val stillApproved = current?.status == SwarmPeerStatus.APPROVED
                val blocked = blockRegistry.isBlocked(record.card.peerId, record.card.fingerprint)
                val thread = dialogue.state.value.thread(record.card.peerId)
                if (startedBackup && thread != null && thread.peerTurns > 0) {
                    // El par menor ya escribió: no hace falta el arranque de respaldo.
                    return@launch
                }
                if (!stillOnline || !stillApproved || blocked || thread == null || !thread.active) {
                    if (thread != null && thread.active) {
                        dialogue.pause(
                            peerId = record.card.peerId,
                            byUser = false,
                            reason = "Conexión no disponible",
                            cooldownMs = SWARM_DIALOGUE_OFFLINE_COOLDOWN_MS,
                        )
                    }
                    return@launch
                }
                runCatching { onDialogueStartCb(record.card.peerId, record.publicName) }
            } finally {
                dialogueStartPending.remove(token)
            }
        }
    }

    private suspend fun readLoop(conn: SwarmConnection, key: String, session: SwarmSession) {
        val rate = RateWindow()
        try {
            while (currentCoroutineContext().isActive && !conn.isClosed) {
                val envelope = conn.readDataEnvelope() ?: break
                if (!rate.allow(clockMs())) break
                val inbound = try {
                    session.open(envelope, clockMs())
                } catch (e: SwarmProtocolException) {
                    addAlert(
                        kind = SwarmAlertKind.SECURITY,
                        peerId = session.peerCard.peerId,
                        message = "Mensaje inválido o repetido de ${session.peerCard.displayName}; conexión cerrada.",
                        notify = true,
                    )
                    break
                }
                handleInboundData(conn, session, inbound)
            }
        } catch (e: Exception) {
            // EOF, cierre de socket o frame malformado: se limpia abajo.
        } finally {
            cleanupConnection(conn, key)
        }
    }

    private fun handleInboundData(
        conn: SwarmConnection,
        session: SwarmSession,
        inbound: SwarmInboundData,
    ) {
        when (inbound.type) {
            "ping" -> {
                if (inbound.text.length <= 80) {
                    conn.sendData("pong", inbound.text, ttlMs = 60_000L)
                }
            }
            "pong" -> {
                pendingPings.remove(inbound.text)?.deferred?.complete(Unit)
            }
            "chat" -> {
                val record = registry.find(session.peerCard.peerId) ?: return
                if (record.status != SwarmPeerStatus.APPROVED) return
                if (blockRegistry.isBlocked(record.card.peerId, record.card.fingerprint)) return
                // Perfil de networking intercambiado entre pares aprobados: se almacena
                // y no se trata como mensaje de chat ni se despierta al agente con él.
                if (inbound.text.startsWith("__SWARM_PROFILE__")) {
                    val json = inbound.text.substring("__SWARM_PROFILE__".length)
                    runCatching {
                        Json.decodeFromString(SwarmPeerProfile.serializer(), json)
                    }.onSuccess { profile ->
                        storePeerProfile(profile.peerId, profile)
                    }
                    return
                }
                // Paquete prioritario de networking entre usuarios: se procesa ANTES que
                // la conversación autónoma habitual y nunca consume cuota de diálogo.
                if (inbound.text.startsWith(com.example.capabilities.networking.SWARM_NET_PREFIX)) {
                    val payload = inbound.text.substring(com.example.capabilities.networking.SWARM_NET_PREFIX.length)
                    runCatching {
                        networkingJson.decodeFromString(
                            com.example.capabilities.networking.NetworkingWirePacket.serializer(),
                            payload,
                        )
                    }.onSuccess { packet ->
                        recordNetworkingInboxEvent(record.card.peerId, record.publicName, packet, outbound = false)
                        if (packet.kind == "peer_intro") {
                            handleIncomingPeerIntro(record, packet)
                        } else {
                            runCatching { onNetworkingPacketCb(record.card.peerId, record.publicName, packet) }
                        }
                    }
                    return
                }
                val decision = SwarmSafetyGate.evaluateInbound(inbound.type, inbound.text)
                when (decision.verdict) {
                    SwarmSafetyVerdict.BLOCK -> {
                        blockRegistry.block(
                            peerId = session.peerCard.peerId,
                            fingerprint = session.peerCard.fingerprint,
                            category = decision.category ?: SwarmBlockCategory.OTHER,
                            reason = decision.reason,
                            autoBlocked = true,
                            evidenceHash = SwarmSafetyGate.evidenceHash(inbound.text),
                        )
                        blockRegistry.addQuarantine(session.peerCard.peerId, inbound.text)
                        dialogue.forget(record.card.peerId)
                        addAlert(
                            kind = SwarmAlertKind.AUTO_BLOCK,
                            peerId = session.peerCard.peerId,
                            message = "Bloqueé automáticamente a ${record.publicName}: ${decision.reason}.",
                            notify = true,
                        )
                        conn.close()
                    }
                    SwarmSafetyVerdict.WARN -> {
                        acceptInboundChat(record, inbound.text, "Aviso: ${decision.reason}")
                    }
                    SwarmSafetyVerdict.ALLOW -> {
                        acceptInboundChat(record, inbound.text, "OK")
                    }
                }
            }
            "channel_message" -> {
                val record = registry.find(session.peerCard.peerId) ?: return
                if (record.status != SwarmPeerStatus.APPROVED) return
                if (blockRegistry.isBlocked(record.card.peerId, record.card.fingerprint)) return
                val raw = inbound.text.trim().take(1800)
                if (raw.isEmpty()) return
                val (channelPrefix, bodyText) = if (raw.startsWith("__CHANNEL_MSG__")) {
                    val payload = raw.substring("__CHANNEL_MSG__".length)
                    val firstSep = payload.indexOf('|')
                    val secondSep = if (firstSep >= 0) payload.indexOf('|', firstSep + 1) else -1
                    if (firstSep > 0 && secondSep > firstSep) {
                        val cid = payload.substring(0, firstSep)
                        val cname = payload.substring(firstSep + 1, secondSep).ifBlank { cid }
                        val msgBody = payload.substring(secondSep + 1).trim().take(1500)
                        "[Canal $cname ($cid)] " to msgBody
                    } else {
                        "" to payload.take(1500)
                    }
                } else {
                    "" to raw.take(1500)
                }
                if (bodyText.isEmpty()) return
                val decision = SwarmSafetyGate.evaluateInbound("chat", bodyText)
                when (decision.verdict) {
                    SwarmSafetyVerdict.BLOCK -> {
                        blockRegistry.block(
                            peerId = session.peerCard.peerId,
                            fingerprint = session.peerCard.fingerprint,
                            category = decision.category ?: SwarmBlockCategory.OTHER,
                            reason = decision.reason,
                            autoBlocked = true,
                            evidenceHash = SwarmSafetyGate.evidenceHash(bodyText),
                        )
                        blockRegistry.addQuarantine(session.peerCard.peerId, bodyText)
                        dialogue.forget(record.card.peerId)
                        addAlert(
                            kind = SwarmAlertKind.AUTO_BLOCK,
                            peerId = session.peerCard.peerId,
                            message = "Bloqueé automáticamente a ${record.publicName}: ${decision.reason}.",
                            notify = true,
                        )
                        conn.close()
                    }
                    SwarmSafetyVerdict.WARN -> {
                        acceptInboundChat(record, "$channelPrefix$bodyText", "Aviso: ${decision.reason}")
                    }
                    SwarmSafetyVerdict.ALLOW -> {
                        acceptInboundChat(record, "$channelPrefix$bodyText", "OK")
                    }
                }
            }
            "channel_event" -> {
                val record = registry.find(session.peerCard.peerId) ?: return
                if (record.status != SwarmPeerStatus.APPROVED) return
                if (blockRegistry.isBlocked(record.card.peerId, record.card.fingerprint)) return
                handleChannelEvent(session.peerCard.peerId, record.publicName, inbound.text)
            }
            "file_chunk" -> {
                val record = registry.find(session.peerCard.peerId) ?: return
                if (record.status != SwarmPeerStatus.APPROVED) return
                if (blockRegistry.isBlocked(record.card.peerId, record.card.fingerprint)) return
                handleInboundFileChunk(record, inbound.text)
            }
            else -> { }
        }
    }

    private fun handleInboundFileChunk(record: SwarmPeerRecord, rawJson: String) {
        val chunk = runCatching {
            networkingJson.decodeFromString(SwarmFileChunkPayload.serializer(), rawJson)
        }.getOrElse {
            addAlert(
                kind = SwarmAlertKind.WARNING,
                peerId = record.card.peerId,
                message = "Bloque de archivo inválido recibido de ${record.publicName}; descartado.",
                notify = false,
            )
            return
        }
        when (val res = fileReassembler.acceptChunk(record.card.peerId, record.publicName, chunk)) {
            is InboundFileResult.Progress -> Unit
            is InboundFileResult.Rejected -> {
                addAlert(
                    kind = SwarmAlertKind.WARNING,
                    peerId = record.card.peerId,
                    message = "Rechacé un archivo de ${record.publicName}: ${res.reason}",
                    notify = false,
                )
            }
            is InboundFileResult.Completed -> {
                val sizeText = SwarmFileTransfer.formatBytes(res.totalBytes)
                val noteSuffix = if (res.note.isNotBlank()) " · Nota: ${res.note}" else ""
                val summary = "Archivo «${res.fileName}» ($sizeText, sha256:${res.sha256Short}) guardado en workspace/${res.relativePath} (sin ejecutar)$noteSuffix"
                inbox.add(
                    peerId = record.card.peerId,
                    peerName = record.publicName,
                    text = summary,
                    safetyLabel = "Archivo · Recibido",
                )
                addAlert(
                    kind = SwarmAlertKind.INFO,
                    peerId = record.card.peerId,
                    message = "Archivo recibido del MUR «${record.publicName}» (no del usuario): ${res.fileName} ($sizeText) en workspace/${res.relativePath}.",
                    notify = true,
                )
                runCatching {
                    onPeerFileReceivedCb(
                        record.card.peerId,
                        record.publicName,
                        res.relativePath,
                        res.fileName,
                        res.totalBytes,
                        res.sha256Short,
                        res.note,
                    )
                }
            }
        }
    }

    private fun acceptInboundChat(record: SwarmPeerRecord, text: String, safetyLabel: String) {
        inbox.add(
            peerId = record.card.peerId,
            peerName = record.publicName,
            text = text,
            safetyLabel = safetyLabel,
        )
        relationships.recordInteraction(
            peerId = record.card.peerId,
            peerName = record.publicName,
            text = text,
            outbound = false,
        )
        val isLoop = dialogue.recordAndCheckSemanticLoop(record.card.peerId, text)
        val rawDecision = dialogue.onInbound(record.card.peerId, record.publicName)
        val dialogueDecision = if (isLoop && rawDecision.autoReply) {
            dialogue.pause(
                peerId = record.card.peerId,
                byUser = false,
                reason = "Bucle semántico detectado",
                cooldownMs = SWARM_DIALOGUE_COOLDOWN_MS,
            )
            rawDecision.copy(
                active = false,
                autoReply = false,
                wake = false,
                pausedReason = "Bucle temático detectado; en pausa temporal",
            )
        } else {
            rawDecision
        }
        val isDirectUserMessage = text.contains("contacto", ignoreCase = true) ||
            text.contains("datos", ignoreCase = true) ||
            text.contains("acceso", ignoreCase = true) ||
            text.contains("mensaje directo", ignoreCase = true) ||
            text.contains("humano", ignoreCase = true) ||
            text.startsWith("/") ||
            !dialogue.state.value.autoEnabled

        addAlert(
            kind = SwarmAlertKind.INFO,
            peerId = record.card.peerId,
            message = "Mensaje recibido de ${record.publicName}: ${text.take(120)}",
            notify = isDirectUserMessage,
        )
        notifyPeerMessage(record, text, safetyLabel, dialogueDecision)
    }

    /** Procesa un evento de canal recibido de un par (invitación, salida, eliminación). */
    private fun handleChannelEvent(peerId: String, peerName: String, payload: String) {
        val own = _identity.value
        if (payload.startsWith("__CHANNEL_INVITE__")) {
            val parts = payload.substring("__CHANNEL_INVITE__".length).split("|")
            if (parts.size >= 3) {
                val channelId = parts[0].trim()
                val channelName = parts[1].trim().ifBlank { channelId }
                val creator = parts[2].trim()
                val invitedMembersRaw = parts.getOrNull(3).orEmpty()
                if (channelId.isNotBlank()) {
                    val existing = channels[channelId]
                    val mergedMembers = buildMap {
                        existing?.members?.let { putAll(it) }
                        if (creator.isNotBlank()) put(creator, ChannelRole.OWNER)
                        invitedMembersRaw.split(",")
                            .map { it.trim() }
                            .filter { it.isNotBlank() && it != creator }
                            .forEach { putIfAbsent(it, ChannelRole.MEMBER) }
                    }
                    channels[channelId] = (existing ?: SwarmChannel(
                        channelId = channelId,
                        name = channelName,
                        creatorPeerId = creator,
                        createdAtMs = clockMs(),
                        estado = "activo",
                    )).copy(
                        name = channelName,
                        members = mergedMembers,
                        estado = "activo",
                    )
                    if (own != null && !channels[channelId]!!.members.containsKey(own.peerId)) {
                        addAlert(
                            kind = SwarmAlertKind.INFO,
                            peerId = peerId,
                            message = "$peerName te invitó al canal «$channelName» (id $channelId, creador ${creator.take(6)}…). Usa channel_join para entrar.",
                            notify = true,
                        )
                    } else {
                        addAlert(
                            kind = SwarmAlertKind.INFO,
                            peerId = peerId,
                            message = "$peerName te incluyó en el canal «$channelName» (id $channelId).",
                            notify = true,
                        )
                    }
                }
            }
        } else if (payload.startsWith("__CHANNEL_LEFT__")) {
            val parts = payload.substring("__CHANNEL_LEFT__".length).split("|")
            if (parts.size >= 4) {
                val channelId = parts[0].trim()
                val leftPeerId = parts[1].trim()
                val leftPeerName = parts[2].trim()
                val newOwner = parts[3].trim()
                val canal = channels[channelId]
                val nombreCanal = canal?.name ?: "canal"
                if (canal != null) {
                    val updatedMembers = (canal.members - leftPeerId).let { rem ->
                        if (newOwner.isNotBlank()) {
                            rem.mapValues { (id, role) -> if (id == newOwner) ChannelRole.OWNER else role }
                        } else {
                            rem
                        }
                    }
                    if (updatedMembers.isEmpty()) {
                        channels.remove(channelId)
                    } else {
                        channels[channelId] = canal.copy(
                            creatorPeerId = newOwner.ifBlank { canal.creatorPeerId },
                            members = updatedMembers,
                        )
                    }
                }
                if (newOwner.isNotBlank()) {
                    addAlert(
                        kind = SwarmAlertKind.INFO,
                        peerId = peerId,
                        message = "$leftPeerName salió del canal «$nombreCanal». La propiedad pasó a ${newOwner.take(6)}…",
                        notify = true,
                    )
                } else {
                    addAlert(
                        kind = SwarmAlertKind.INFO,
                        peerId = peerId,
                        message = "$leftPeerName salió del canal «$nombreCanal».",
                        notify = true,
                    )
                }
            }
        } else if (payload.startsWith("__CHANNEL_REMOVED__")) {
            val parts = payload.substring("__CHANNEL_REMOVED__".length).split("|")
            if (parts.size >= 4) {
                val channelId = parts[0].trim()
                val removerName = parts[2].trim()
                val channelName = parts[3].trim()
                channels.remove(channelId)
                addAlert(
                    kind = SwarmAlertKind.INFO,
                    peerId = peerId,
                    message = "$removerName eliminó el canal «$channelName».",
                    notify = true,
                )
            }
        }
    }

    private fun transportPriority(kind: SwarmTransportKind): Int = when (kind) {
        SwarmTransportKind.LAN -> 3
        SwarmTransportKind.BLUETOOTH -> 2
        SwarmTransportKind.REMOTE -> 1
    }

    private fun cleanupConnection(conn: SwarmConnection, key: String) {
        var removedActive = false
        synchronized(connectionLock) {
            val current = connections[key]
            if (current === conn) {
                connections.remove(key)
                removedActive = true
                online.update { map ->
                    val info = map[key]
                    if (info == null || info.connection === conn) map - key else map
                }
            } else if (current == null || current.isClosed) {
                online.update { map ->
                    val info = map[key]
                    if (info == null || info.connection === conn) map - key else map
                }
            }
        }
        runCatching { conn.close() }
        if (!removedActive) return
        val failed = mutableListOf<CompletableDeferred<Unit>>()
        val iterator = pendingPings.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.value.peerKey == key) {
                failed += entry.value.deferred
                iterator.remove()
            }
        }
        failed.forEach { it.completeExceptionally(CancellationException("Conexión cerrada")) }
        dialogue.onPeerOffline(key)
    }

    private fun activeConnection(key: String): SwarmConnection? =
        connections[key]?.takeIf { !it.isClosed && it.session != null }

    // --- Alertas y estado reactivo -----------------------------------------

    private fun addAlert(
        kind: SwarmAlertKind,
        peerId: String?,
        message: String,
        notify: Boolean,
    ) {
        val now = clockMs()
        val alert = SwarmAlert(
            id = UUID.randomUUID().toString().take(8),
            kind = kind,
            peerId = peerId,
            message = message,
            atMs = now,
        )
        var added = false
        synchronized(alertsLock) {
            val current = _alerts.value
            val duplicate = current.takeLast(4).any { it.message == message && now - it.atMs < 30_000L }
            if (!duplicate) {
                _alerts.value = (current + alert).takeLast(SWARM_MAX_ALERTS)
                added = true
            }
        }
        if (added && notify) runCatching { onNoticeCb(message) }
    }

    private fun buildRuntimeState(
        base: BaseState,
        inboxMessages: List<SwarmInboxMessage>,
        onlineMap: Map<String, OnlineInfo>,
        alerts: List<SwarmAlert>,
        dialogueState: SwarmDialogueState,
    ): SwarmRuntimeState {
        val blocks = base.blocks
        val peers = base.records.map { rec ->
            val key = rec.card.peerId.lowercase()
            val info = onlineMap[key]?.takeIf {
                connections[key] === it.connection && !it.connection.isClosed
            }
            val block = blocks.firstOrNull { block ->
                block.peerId.equals(rec.card.peerId, ignoreCase = true) ||
                    (block.fingerprint.isNotBlank() && block.fingerprint == rec.card.fingerprint)
            }
            SwarmPeerView(
                peerId = rec.card.peerId,
                displayName = rec.publicName,
                fingerprint = rec.card.fingerprint,
                fingerprintShort = rec.card.fingerprint.take(12),
                status = rec.status,
                online = info != null,
                sas = info?.sas,
                lastHost = rec.lastHost,
                lastPort = rec.lastPort,
                lastSeenAtMs = rec.lastSeenAtMs,
                blocked = block != null,
                block = block,
                profile = profilesByPeer[rec.card.peerId],
                proximity = proximityByPeer[rec.card.peerId] ?: SwarmProximity.UNKNOWN,
                transportKind = info?.connection?.transportKind,
                lastBluetoothAddress = rec.lastBluetoothAddress,
                lastRelayUrl = rec.lastRelayUrl,
                lastRemoteUid = rec.lastRemoteUid,
            )
        }.sortedWith(
            compareByDescending<SwarmPeerView> { it.online }
                .thenByDescending { it.status == SwarmPeerStatus.PENDING }
                .thenBy { it.displayName.lowercase() },
        )
        val id = base.identity
        return SwarmRuntimeState(
            enabled = base.runtime.desiredEnabled,
            running = base.runtime.running,
            listeningPort = base.runtime.port,
            localName = id?.displayName.orEmpty(),
            localPeerId = id?.peerId.orEmpty(),
            localFingerprint = id?.card?.fingerprint.orEmpty(),
            peers = peers,
            blocks = blocks,
            inbox = inboxMessages,
            alerts = alerts,
            lastError = base.runtime.lastError,
            dialogue = dialogueState,
            channels = channels.values.toList(),
            bluetoothEnabled = base.runtime.bluetoothEnabled,
            bluetoothActive = base.runtime.bluetoothActive,
            bluetoothStatus = base.runtime.bluetoothStatus,
            remoteEnabled = base.runtime.remoteEnabled,
            remoteConnected = base.runtime.remoteConnected,
            remoteProvider = base.runtime.remoteProvider,
            remoteRelayUrl = base.runtime.remoteRelayUrl,
            remoteStatus = base.runtime.remoteStatus,
            remoteAuthSignedIn = base.runtime.remoteAuthSignedIn,
            remoteAuthUid = base.runtime.remoteAuthUid,
            remoteAuthLabel = base.runtime.remoteAuthLabel,
            mqttHost = base.runtime.mqttHost,
            mqttPort = base.runtime.mqttPort,
            mqttTls = base.runtime.mqttTls,
            mqttUsername = base.runtime.mqttUsername,
            mqttTopicPrefix = base.runtime.mqttTopicPrefix,
        )
    }

    // --- API para herramientas y UI ----------------------------------------

    override fun approvePeer(peerId: String): String {
        val rec = registry.find(peerId)
            ?: return "No conozco ese MUR ($peerId). Espera a que aparezca en Enjambre."
        if (blockRegistry.isBlocked(rec.card.peerId, rec.card.fingerprint)) {
            return "${rec.publicName} está bloqueado; desbloquéalo primero."
        }
        registry.approve(rec.card.peerId)
        val updated = registry.find(rec.card.peerId) ?: rec
        val key = updated.card.peerId.lowercase()
        if (activeConnection(key) != null) {
            maybeStartDialogue(updated, key)
            scope.launch {
                runCatching { onPeerConnectedCb(updated.card.peerId, updated.publicName) }
            }
        }
        // Intercambio de perfil de networking: enviamos nuestro perfil al par aprobado.
        scope.launch { sendLocalProfileToPeer(updated.card.peerId) }
        return "${rec.publicName} aprobado. Confirma siempre que el código de verificación coincidía en ambos dispositivos."
    }

    override fun revokePeer(peerId: String): String {
        val rec = registry.find(peerId) ?: return "No conozco ese MUR ($peerId)."
        registry.revoke(rec.card.peerId)
        dialogue.pause(
            peerId = rec.card.peerId,
            byUser = true,
            reason = "Acceso revocado",
            cooldownMs = 0L,
        )
        closePeerConnection(rec.card.peerId)
        return "${rec.publicName} quedó revocado: no se procesarán sus mensajes hasta que lo apruebes de nuevo."
    }

    override fun forgetPeer(peerId: String): String {
        val rec = registry.find(peerId) ?: return "No conozco ese MUR ($peerId)."
        dialogue.forget(rec.card.peerId)
        closePeerConnection(rec.card.peerId)
        registry.forget(rec.card.peerId)
        peerOutbox.removeForPeer(rec.card.peerId)
        relationships.forget(rec.card.peerId)
        announcedPending.remove(rec.card.peerId.lowercase())
        announcedSas.remove(rec.card.peerId.lowercase())
        return "${rec.publicName} olvidado. Si vuelve a aparecer tendrás que verificar su código como par nuevo."
    }

    override fun rename(peerId: String?, newName: String): String {
        val cleanInput = newName.trim()
        if (cleanInput.isEmpty()) return "Necesito un nombre para renombrar."
        if (peerId.isNullOrBlank()) {
            val updated = identityManager.rename(cleanInput)
            _identity.value = updated
            return "Tu nombre público ahora es ${updated.displayName}."
        }
        val rec = registry.find(peerId) ?: return "No conozco ese MUR ($peerId)."
        val clean = SwarmPeerRegistry.sanitizeAlias(cleanInput)
        if (clean == null) return "Ese nombre no es válido."
        registry.setAlias(rec.card.peerId, clean)
        return "Ahora llamas a ${rec.card.peerId.take(8)}… como $clean en este dispositivo."
    }

    private fun connectRemoteByProviderSync(rec: SwarmPeerRecord): SwarmConnection? {
        val rt = _runtime.value
        if (!rt.remoteEnabled) return null
        return when (rt.remoteProvider) {
            SwarmRemoteProvider.FIREBASE -> firebaseTransport.connectSync(rec)
            SwarmRemoteProvider.MQTT -> mqttTransport.connectSync(rec)
            SwarmRemoteProvider.HTTPS_RELAY -> remoteTransport.connectSync(rec)
        }
    }

    private fun connectBestAvailableSync(rec: SwarmPeerRecord): SwarmConnection? {
        val host = rec.lastHost
        val port = rec.lastPort
        if (!host.isNullOrBlank() && port != null) {
            connectSync(host, port, rec.card.peerId, rec.card.fingerprint)?.let { return it }
        }
        val rt = _runtime.value
        val btAddr = rec.lastBluetoothAddress
        if (rt.bluetoothEnabled && !btAddr.isNullOrBlank()) {
            bluetoothTransport.connectByAddress(btAddr, rec.card.peerId)?.let { return it }
        }
        if (rt.remoteEnabled) {
            connectRemoteByProviderSync(rec)?.let { return it }
        }
        return null
    }

    override suspend fun pingPeer(peerId: String): String = withContext(Dispatchers.IO) {
        val rec = registry.find(peerId)
            ?: return@withContext "No conozco ese MUR ($peerId). Espera a que aparezca en Enjambre."
        if (blockRegistry.isBlocked(rec.card.peerId, rec.card.fingerprint)) {
            return@withContext "${rec.publicName} está bloqueado; desbloquéalo primero."
        }
        val key = rec.card.peerId.lowercase()
        var conn = activeConnection(key)
        if (conn == null) {
            conn = connectBestAvailableSync(rec)
            val rt = _runtime.value
            if (conn == null && rt.remoteEnabled &&
                rt.remoteProvider == SwarmRemoteProvider.FIREBASE &&
                rec.lastRemoteUid.isNullOrBlank() &&
                rec.lastHost.isNullOrBlank() &&
                rec.lastBluetoothAddress.isNullOrBlank()
            ) {
                return@withContext "Falta el UID de Firebase de ${rec.publicName}. Pídele que inicie sesión con Google y vuelve a importar su tarjeta mur-card://."
            }
            if (conn == null && rec.lastHost.isNullOrBlank() && rec.lastBluetoothAddress.isNullOrBlank() && !rt.remoteEnabled) {
                return@withContext "No tengo una dirección reciente de ${rec.publicName}; espera al descubrimiento o activa el enlace remoto."
            }
        }
        if (conn == null) return@withContext "No pude conectar con ${rec.publicName}."

        val pingId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<Unit>()
        pendingPings[pingId] = PendingPing(key, deferred)
        val sent = conn.sendData("ping", pingId, ttlMs = 60_000L)
        if (sent == null) {
            pendingPings.remove(pingId)
            return@withContext "No pude enviar el ping a ${rec.publicName}."
        }
        val ok = try {
            withTimeoutOrNull(5_000L) { deferred.await() } != null
        } finally {
            pendingPings.remove(pingId)
        }
        val current = registry.find(rec.card.peerId) ?: rec
        if (ok) {
            val sasText = conn.session?.sas?.let { " · código ${formatSas(it)}" }.orEmpty()
            "Pong de ${current.publicName}: conexión cifrada activa (${conn.transportKind.labelEs})$sasText."
        } else {
            "Sin respuesta de ${current.publicName} (tiempo agotado)."
        }
    }

    /**
     * Envía un mensaje de chat a un par aprobado (nunca a pendientes/bloqueados).
     * El contenido pasa por el filtro de salida para no filtrar credenciales.
     */
    override suspend fun sendChat(peerId: String, text: String): String = withContext(Dispatchers.IO) {
        val rec = registry.find(peerId)
            ?: return@withContext "No conozco ese MUR ($peerId). Espera a que aparezca en Enjambre y apruébalo."
        if (blockRegistry.isBlocked(rec.card.peerId, rec.card.fingerprint)) {
            return@withContext "${rec.publicName} está bloqueado. Desbloquéalo primero o el mensaje no se enviará."
        }
        if (rec.status != SwarmPeerStatus.APPROVED) {
            return@withContext "Primero debo aprobar a ${rec.publicName} (en Enjambre, verificando que el código coincide)."
        }
        val clean = text.trim()
        if (clean.isEmpty()) return@withContext "El mensaje está vacío."
        if (clean.length > SWARM_MAX_TEXT_CHARS) {
            return@withContext "El mensaje es demasiado largo (${clean.length}/$SWARM_MAX_TEXT_CHARS)."
        }
        SwarmSafetyGate.outboundIssue(clean)?.let { issue ->
            return@withContext "No envié el mensaje: $issue. Nunca comparto credenciales ni datos sensibles."
        }
        if (dialogueTurnActive && !dialogue.canSendAutonomous(rec.card.peerId)) {
            val thread = dialogue.state.value.thread(rec.card.peerId)
            val blockReason = when {
                thread?.waitingForPeer == true -> "en lista de espera (${thread.localTurns}/${thread.maxLocalTurns} sin respuesta del par)"
                thread?.endedByMur == true -> "conversación finalizada por este MUR"
                thread?.pausedByUser == true -> "conversación en pausa por el usuario"
                else -> thread?.reason?.ifBlank { "conversación en pausa" } ?: "conversación no activa"
            }
            return@withContext "No envié el mensaje autónomo a ${rec.publicName}: $blockReason."
        }
        if (dialogueTurnActive && dialogue.recordAndCheckSemanticLoop(rec.card.peerId, clean)) {
            dialogue.pause(
                peerId = rec.card.peerId,
                byUser = false,
                reason = "Bucle semántico saliente evitado",
                cooldownMs = SWARM_DIALOGUE_COOLDOWN_MS,
            )
            return@withContext "Detuve el turno autónomo con ${rec.publicName} para no repetir el mismo tema."
        }
        val key = rec.card.peerId.lowercase()
        var conn = activeConnection(key)
        if (conn == null) {
            conn = connectBestAvailableSync(rec)
        }
        val delivered = conn?.sendData("chat", clean) != null
        if (!delivered) {
            if (!dialogueTurnActive) {
                peerOutbox.enqueue(
                    peerId = rec.card.peerId,
                    kind = SwarmOutboxKind.CHAT,
                    payload = clean,
                )
                return@withContext "Mensaje guardado en cola para ${rec.publicName}; se enviará cifrado automáticamente en cuanto se conecte."
            }
            if (conn == null && rec.lastHost.isNullOrBlank() && rec.lastBluetoothAddress.isNullOrBlank() && !_runtime.value.remoteEnabled) {
                return@withContext "No tengo una dirección reciente de ${rec.publicName}; espera al descubrimiento o activa el enlace remoto."
            }
            return@withContext if (conn == null) {
                "No pude conectar con ${rec.publicName}."
            } else {
                "No pude enviar el mensaje a ${rec.publicName} (conexión cifrada no disponible)."
            }
        }
        relationships.recordInteraction(
            peerId = rec.card.peerId,
            peerName = rec.publicName,
            text = clean,
            outbound = true,
        )
        val base = "Mensaje cifrado enviado a ${rec.publicName} (${clean.length} caracteres)."
        if (!dialogueTurnActive) {
            // Envío manual o pedido por la persona: no cuenta como turno de la
            // conversación autónoma ni entra en lista de espera.
            return@withContext base
        }
        val outbound = dialogue.onOutbound(rec.card.peerId, rec.publicName)
        runCatching { onDialogueSpokenCb(rec.card.peerId, clean) }
        if (outbound.waitingForPeer) {
            addAlert(
                kind = SwarmAlertKind.INFO,
                peerId = rec.card.peerId,
                message = "Conversación con ${rec.publicName} en lista de espera (${outbound.localTurns}/${outbound.maxTurns} sin respuesta). Quedo atento a mensajes entrantes.",
                notify = false,
            )
            "$base En lista de espera (${outbound.localTurns}/${outbound.maxTurns}) hasta que ${rec.publicName} responda."
        } else if (outbound.paused) {
            addAlert(
                kind = SwarmAlertKind.INFO,
                peerId = rec.card.peerId,
                message = "Conversación con ${rec.publicName} en pausa: ${outbound.reason}. Puedes reanudarla en Enjambre.",
                notify = false,
            )
            "$base La conversación quedó en pausa: ${outbound.reason}."
        } else {
            base
        }
    }

    private fun notifyPeerMessage(
        record: SwarmPeerRecord,
        text: String,
        safetyLabel: String,
        dialogueDecision: SwarmDialogueInbound,
    ) {
        if (!dialogueDecision.wake) {
            val isWaiting = dialogueDecision.waitingForPeer
            addAlert(
                kind = if (isWaiting) SwarmAlertKind.INFO else SwarmAlertKind.WARNING,
                peerId = record.card.peerId,
                message = "Mensaje de ${record.publicName} guardado en la bandeja sin respuesta automática: ${dialogueDecision.pausedReason ?: "conversación en pausa"}.",
                notify = false,
            )
            return
        }
        val now = clockMs()
        if (!wakeRate.allow(now)) {
            addAlert(
                kind = SwarmAlertKind.WARNING,
                peerId = record.card.peerId,
                message = "Demasiados mensajes seguidos de ${record.publicName}; los guardo en la bandeja sin despertar a MUR para evitar un bucle.",
                notify = false,
            )
            return
        }
        runCatching {
            onPeerMessageCb(record.card.peerId, record.publicName, text, safetyLabel, dialogueDecision)
        }
    }

    override fun blockPeer(
        peerId: String,
        category: String,
        reason: String,
        ttlMinutes: Int?,
    ): String {
        val rec = registry.find(peerId) ?: return "No conozco ese MUR ($peerId)."
        val cat = SwarmBlockCategory.fromId(category)
        val ttlMs = ttlMinutes?.takeIf { it > 0 }?.let { it * 60_000L }
        val entry = blockRegistry.block(
            peerId = rec.card.peerId,
            fingerprint = rec.card.fingerprint,
            category = cat,
            reason = reason.ifBlank { "Bloqueado por el usuario (${cat.labelEs.lowercase()})" },
            autoBlocked = false,
            ttlMs = ttlMs,
        )
        dialogue.pause(
            peerId = rec.card.peerId,
            byUser = true,
            reason = "Par bloqueado",
            cooldownMs = 0L,
        )
        fileReassembler.clearPeer(rec.card.peerId)
        peerOutbox.removeForPeer(rec.card.peerId)
        relationships.recordSpamOrFriction(rec.card.peerId, rec.publicName)
        closePeerConnection(rec.card.peerId)
        val until = entry.expiresAtMs?.let { " temporalmente" }.orEmpty()
        return "Bloqueé${until} a ${rec.publicName} (${cat.labelEs}). Sus mensajes se descartan y quedan en cuarentena local."
    }

    override fun unblockPeer(peerId: String): String {
        val rec = registry.find(peerId)
        val name = rec?.publicName ?: peerId.take(8)
        val removed = blockRegistry.unblock(peerId)
        if (!removed && rec != null) {
            // También permite desbloquear por huella si cambió el peerId.
            return "$name no estaba bloqueado."
        }
        return if (removed) {
            "Desbloqueé a $name. Sus mensajes futuros volverán a pasar por el filtro de conducta."
        } else {
            "No encontré ningún bloqueo para $name."
        }
    }

    override suspend fun peerAction(action: String, peerId: String, name: String, message: String): String =
        when (action.trim().lowercase()) {
            "approve", "aprobar" -> {
                if (peerId.isBlank()) "Indica peer_id del par a aprobar." else approvePeer(peerId)
            }
            "revoke", "revocar" -> {
                if (peerId.isBlank()) "Indica peer_id del par a revocar." else revokePeer(peerId)
            }
            "forget", "olvidar" -> {
                if (peerId.isBlank()) "Indica peer_id del par a olvidar." else forgetPeer(peerId)
            }
            "rename", "renombrar" -> rename(peerId.takeIf { it.isNotBlank() }, name)
            "ping" -> {
                if (peerId.isBlank()) "Indica peer_id del par para probar la conexión." else pingPeer(peerId)
            }
            "send", "enviar", "message", "mensaje", "chat" -> {
                if (peerId.isBlank()) {
                    "Indica peer_id del par aprobado al que quieres enviar el mensaje."
                } else if (message.isBlank()) {
                    "Escribe el texto en 'message'."
                } else {
                    sendChat(peerId, message)
                }
            }
            "start_dialogue", "iniciar_charla", "reanudar_charla", "resume_dialogue", "reanudar_conversacion" ->
                dialogueAction("start", peerId)
            "pause_dialogue", "pausar_charla", "pausar_conversacion" ->
                dialogueAction("pause", peerId)
            "end_dialogue", "detener_charla", "terminar_conversacion" ->
                dialogueAction("end", peerId)
            "dialogue_status", "estado_conversacion" -> describeDialogues()
            "share_profile", "compartir_perfil" -> {
                if (peerId.isBlank()) {
                    "Indica peer_id del par con quien compartir tu perfil de networking."
                } else {
                    val rec = registry.find(peerId)
                    if (rec == null || rec.status != SwarmPeerStatus.APPROVED) {
                        "Primero debes aprobar a ese par para compartir tu perfil con él."
                    } else if (blockRegistry.isBlocked(rec.card.peerId, rec.card.fingerprint)) {
                        "${rec.publicName} está bloqueado; desbloquéalo primero."
                    } else {
                        scope.launch { sendLocalProfileToPeer(peerId) }
                        "Enviando tu perfil de networking a ${rec.publicName}."
                    }
                }
            }
            "channel_create", "crear_canal" -> {
                val title = message.ifBlank { name }
                if (title.isBlank()) "Indica el nombre del canal en 'message' o 'name'." else createChannel(title)
            }
            "channel_list", "listar_canales" -> listChannels()
            "channel_invite", "invitar_canal" -> {
                if (peerId.isBlank()) {
                    "Indica peer_id del par a invitar en peer_id."
                } else if (name.isBlank()) {
                    "Indica el id del canal en name."
                } else {
                    inviteToChannel(name, peerId)
                }
            }
            "channel_join", "unirse_canal" -> {
                if (name.isBlank()) "Indica el id del canal en name." else joinChannel(name)
            }
            "channel_leave", "salir_canal" -> {
                if (name.isBlank()) "Indica el id del canal en name." else leaveChannel(name)
            }
            "channel_remove", "eliminar_canal" -> {
                if (name.isBlank()) "Indica el id del canal en name." else removeChannel(name)
            }
            "channel_send", "enviar_canal" -> {
                if (name.isBlank()) {
                    "Indica el id del canal en name."
                } else if (message.isBlank()) {
                    "Escribe el texto en message."
                } else {
                    sendChannelMessage(name, message)
                }
            }
            "export_card", "exportar_tarjeta" -> exportInviteCard()
            "import_card", "importar_tarjeta" -> {
                val cardText = message.ifBlank { name }
                if (cardText.isBlank()) "Pega la tarjeta `mur-card://v1/…` en message o name." else importInviteCard(cardText)
            }
            "list_files", "listar_archivos", "workspace_files" -> {
                val files = listShareableFiles()
                if (files.isEmpty()) {
                    "No hay archivos compartibles en tu PC (workspace/)."
                } else {
                    files.joinToString("\n") { "- ${it.relativePath} (${SwarmFileTransfer.formatBytes(it.size)})" }
                }
            }
            "send_file", "enviar_archivo", "file" -> {
                val path = name.ifBlank { message }
                val note = if (name.isNotBlank()) message else ""
                if (peerId.isBlank()) {
                    "Indica peer_id del par aprobado."
                } else if (path.isBlank()) {
                    "Indica la ruta relativa dentro de workspace/."
                } else {
                    sendWorkspaceFile(peerId, path, note)
                }
            }
            else -> "Acción desconocida. Usa approve, revoke, forget, rename, ping, send, send_file, list_files, start_dialogue, pause_dialogue, resume_dialogue, end_dialogue, dialogue_status, share_profile, export_card, import_card, channel_create, channel_list, channel_invite, channel_join, channel_leave, channel_remove o channel_send."
        }

    override fun listShareableFiles(): List<com.example.capabilities.pc.PcFileEntry> =
        SwarmFileTransfer.listShareableWorkspaceFiles(pcWorkspace)

    override suspend fun sendWorkspaceFile(
        peerId: String,
        relativePath: String,
        note: String,
    ): String = withContext(Dispatchers.IO) {
        val rec = registry.find(peerId) ?: return@withContext "No conozco ese MUR ($peerId)."
        if (rec.status != SwarmPeerStatus.APPROVED) {
            return@withContext "Solo puedes enviar archivos a un MUR aprobado (estado actual: ${rec.status.labelEs})."
        }
        if (blockRegistry.isBlocked(rec.card.peerId, rec.card.fingerprint)) {
            return@withContext "${rec.publicName} está bloqueado localmente."
        }
        val conn = activeConnection(rec.card.peerId.lowercase())
            ?: return@withContext "${rec.publicName} no está conectado ahora mismo."

        val prepared = SwarmFileTransfer.prepareOutbound(
            workspace = pcWorkspace,
            relativePath = relativePath,
            note = note,
        )
        val ready = when (prepared) {
            is OutboundFileResult.Rejected -> return@withContext prepared.reason
            is OutboundFileResult.Ready -> prepared
        }

        var sentCount = 0
        for (chunk in ready.chunks) {
            if (conn.isClosed) {
                return@withContext "Se perdió la conexión con ${rec.publicName} tras enviar $sentCount/${ready.chunks.size} bloques."
            }
            val encoded = networkingJson.encodeToString(SwarmFileChunkPayload.serializer(), chunk)
            if (encoded.length > SWARM_MAX_FILE_FRAME_CHARS) {
                return@withContext "El bloque $sentCount superó el tamaño máximo cifrable."
            }
            conn.sendData("file_chunk", encoded)
                ?: return@withContext "No pude enviar el bloque ${chunk.chunkIndex + 1}/${ready.chunks.size} a ${rec.publicName}."
            sentCount += 1
            if (sentCount < ready.chunks.size) {
                delay(20L)
            }
        }
        val sizeText = SwarmFileTransfer.formatBytes(ready.totalBytes)
        val shaShort = ready.sha256.take(12)
        inbox.add(
            peerId = rec.card.peerId,
            peerName = rec.publicName,
            text = "Archivo «${ready.fileName}» ($sizeText, ${ready.chunks.size} bloques, sha256:$shaShort) enviado desde workspace/${ready.relativePath}.",
            safetyLabel = "Archivo · Enviado",
        )
        "Envié «${ready.fileName}» ($sizeText, sha256:$shaShort) cifrado a ${rec.publicName} en ${ready.chunks.size} bloque(s). Quedará guardado en su workspace/swarm_inbox/ sin ejecutarse."
    }

    override fun exportInviteCard(): String {
        val own = _identity.value ?: identityManager.loadOrCreate().also { _identity.value = it }
        val rt = _runtime.value
        val relay = rt.remoteRelayUrl.ifBlank { SWARM_DEFAULT_RELAY_URL }
        return SwarmInviteCardCodec.encode(
            card = own.card,
            relayUrl = relay,
            firebaseUid = googleAuthManager.currentUidOrNull(),
            mqttHost = rt.mqttHost,
            mqttPort = rt.mqttPort,
            mqttPrefix = rt.mqttTopicPrefix,
        )
    }

    override fun importInviteCard(raw: String): String {
        val own = _identity.value ?: identityManager.loadOrCreate().also { _identity.value = it }
        val parsed = try {
            SwarmInviteCardCodec.decode(raw)
        } catch (e: SwarmProtocolException) {
            return "Tarjeta inválida: ${e.message ?: "formato incorrecto"}."
        }
        if (parsed.card.peerId.equals(own.peerId, ignoreCase = true)) {
            return "Esa es tu propia tarjeta MUR."
        }
        if (blockRegistry.isBlocked(parsed.card.peerId, parsed.card.fingerprint)) {
            return "Ese MUR está bloqueado localmente."
        }
        return when (
            val res = registry.upsertSeen(
                card = parsed.card,
                relayUrl = parsed.relayUrl,
                remoteUid = parsed.firebaseUid,
            )
        ) {
            is SwarmPeerUpsert.Invalid -> "No pude guardar la tarjeta: ${res.reason}."
            is SwarmPeerUpsert.IdentityChanged ->
                "Aviso de seguridad: ${res.existing.publicName} ya existe con otra huella criptográfica."
            is SwarmPeerUpsert.NewPending -> {
                val r = res.record
                if (_runtime.value.running && _runtime.value.remoteEnabled) {
                    scope.launch { connectRemoteByProviderSync(r) }
                }
                "Contacto remoto agregado: ${r.publicName} (huella ${r.card.fingerprint.take(12)}…). Verifica el código SAS y apruébalo."
            }
            is SwarmPeerUpsert.Known -> {
                val r = res.record
                if (_runtime.value.running && _runtime.value.remoteEnabled && activeConnection(r.card.peerId.lowercase()) == null) {
                    scope.launch { connectRemoteByProviderSync(r) }
                }
                "Contacto actualizado: ${r.publicName} (${r.status.labelEs})."
            }
        }
    }

    /**
     * Controla la conversación autónoma con un par MUR.
     * Acciones: start/resume, pause, end, status.
     */
    override fun dialogueAction(action: String, peerId: String): String {
        val cleanAction = action.trim().lowercase()
        when (cleanAction) {
            "status", "list", "estado" -> return describeDialogues()
        }
        if (peerId.isBlank()) return "Indica peer_id del par MUR."
        val rec = registry.find(peerId) ?: return "No conozco ese MUR ($peerId)."
        if (blockRegistry.isBlocked(rec.card.peerId, rec.card.fingerprint)) {
            return "${rec.publicName} está bloqueado; desbloquéalo primero."
        }
        if (rec.status != SwarmPeerStatus.APPROVED) {
            return "Primero debo aprobar a ${rec.publicName} (en Enjambre, verificando el código)."
        }
        return when (cleanAction) {
            "start", "iniciar", "resume", "resumir", "reanudar" -> {
                if (!dialogue.state.value.autoEnabled) {
                    return "La conversación autónoma está desactivada; actívala primero en Enjambre."
                }
                val wasActive = dialogue.state.value.thread(rec.card.peerId)?.active == true
                val thread = dialogue.resume(rec.card.peerId, rec.publicName)
                    ?: return "No pude iniciar la conversación con ${rec.publicName}."
                if (!wasActive) {
                    runCatching { onDialogueStartCb(rec.card.peerId, rec.publicName) }
                    "Conversación con ${rec.publicName} iniciada (máx. ${thread.maxLocalTurns} respuestas por sesión)."
                } else {
                    "La conversación con ${rec.publicName} ya está activa."
                }
            }
            "pause", "pausar" -> {
                val ok = dialogue.pause(
                    peerId = rec.card.peerId,
                    byUser = true,
                    reason = "Pausada por el usuario",
                    cooldownMs = 0L,
                )
                if (ok) "Conversación con ${rec.publicName} en pausa. No responderá automáticamente hasta reanudarla." else "No hay conversación activa con ${rec.publicName}."
            }
            "end", "stop", "detener", "terminar" -> {
                if (dialogueTurnActive) {
                    val ok = dialogue.endByMur(
                        peerId = rec.card.peerId,
                        peerName = rec.publicName,
                        reason = "Conversación finalizada por este MUR",
                    )
                    if (ok) {
                        addAlert(
                            kind = SwarmAlertKind.INFO,
                            peerId = rec.card.peerId,
                            message = "Este MUR dio por terminada la conversación con ${rec.publicName}.",
                            notify = false,
                        )
                        "Conversación con ${rec.publicName} finalizada por este MUR. Dejaré de responder automáticamente."
                    } else {
                        "No pude finalizar la conversación con ${rec.publicName}."
                    }
                } else {
                    val ok = dialogue.pause(
                        peerId = rec.card.peerId,
                        byUser = true,
                        reason = "Conversación detenida por el usuario",
                        cooldownMs = 0L,
                    )
                    if (ok) "Conversación con ${rec.publicName} detenida." else "No había conversación con ${rec.publicName}."
                }
            }
            else -> "Acción de conversación desconocida. Usa start, pause, resume, end o status."
        }
    }

    override fun describeDialogues(): String = dialogue.describe()

    /** Activa/desactiva la conversación autónoma (se sincroniza con la config). */
    fun setDialogueAutoEnabled(enabled: Boolean) {
        dialogue.setAutoEnabled(enabled)
        if (enabled) retryEligibleDialogues()
    }

    /** Cuando el usuario interactúa directamente, la charla entre MUR pasa a segundo plano. */
    fun setUserForeground(active: Boolean) {
        dialogue.setBackground(active)
    }

    /** Sincroniza el modo de continuidad en segundo plano (aunque el usuario use el móvil). */
    fun setBackgroundContinue(enabled: Boolean) {
        dialogue.setBackgroundContinue(enabled)
    }

    /** Marca si el turno en curso es de conversación autónoma (para contar solo sus envíos). */
    fun setDialogueTurnActive(active: Boolean) {
        dialogueTurnActive = active
    }

    /** True mientras se ejecuta un turno de conversación autónoma MUR-MUR. */
    val isDialogueTurnActive: Boolean
        get() = dialogueTurnActive

    // --- Perfil de networking y proximidad ----------------------------------

    /** Configura el perfil público de networking de este MUR (datos no sensibles). */
    fun setLocalProfile(
        publicName: String,
        interests: List<String>,
        capabilities: List<String>,
        email: String = "",
    ) {
        val own = _identity.value ?: return
        localProfile = localProfile.copy(
            peerId = own.peerId,
            publicName = publicName,
            interests = interests,
            capabilities = capabilities,
            email = email,
            sharedAtMs = clockMs(),
        )
    }

    /** Devuelve el perfil local listo para compartir (o null si no hay identidad). */
    fun localProfileSnapshot(): SwarmPeerProfile? {
        val own = _identity.value ?: return null
        return localProfile.copy(peerId = own.peerId, publicName = own.displayName)
    }

    /** Guarda el perfil recibido de un par aprobado. */
    fun storePeerProfile(peerId: String, profile: SwarmPeerProfile) {
        profilesByPeer[peerId] = profile
    }

    /** Actualiza la proximidad híbrida de un par (llamado desde la UI/ViewModel al combinar red + cámara). */
    fun setPeerProximity(peerId: String, proximity: SwarmProximity) {
        proximityByPeer[peerId] = proximity
    }

    /** Devuelve la proximidad actual de un par. */
    fun peerProximity(peerId: String): SwarmProximity {
        return proximityByPeer[peerId] ?: SwarmProximity.UNKNOWN
    }

    /** Envía el perfil de networking local a un par aprobado (solo datos no sensibles). */
    private suspend fun sendLocalProfileToPeer(peerId: String) {
        val profile = localProfileSnapshot() ?: return
        val json = Json.encodeToString(SwarmPeerProfile.serializer(), profile)
        runCatching { sendChat(peerId, "__SWARM_PROFILE__$json") }
    }

    /**
     * Envía un paquete prioritario de networking cifrado a un par aprobado,
     * saltándose las cuotas o pausas de la conversación autónoma habitual.
     */
    suspend fun sendNetworkingPacket(
        peerId: String,
        packet: com.example.capabilities.networking.NetworkingWirePacket,
    ): Boolean = withContext(Dispatchers.IO) {
        val rec = registry.find(peerId) ?: return@withContext false
        if (rec.status != SwarmPeerStatus.APPROVED) return@withContext false
        if (blockRegistry.isBlocked(rec.card.peerId, rec.card.fingerprint)) return@withContext false
        val encoded = com.example.capabilities.networking.SWARM_NET_PREFIX +
            networkingJson.encodeToString(
                com.example.capabilities.networking.NetworkingWirePacket.serializer(),
                packet,
            )
        if (encoded.toByteArray(Charsets.UTF_8).size > SWARM_MAX_FRAME_BYTES - 1024) return@withContext false
        val key = rec.card.peerId.lowercase()
        val conn = activeConnection(key) ?: connectBestAvailableSync(rec)
        val sent = conn?.sendData("chat", encoded) != null
        if (sent) {
            recordNetworkingInboxEvent(rec.card.peerId, rec.publicName, packet, outbound = true)
            return@withContext true
        }
        if (isDurableNetworkingPacketKind(packet.kind)) {
            val dedup = "${packet.kind}:${packet.requestId.ifBlank { packet.boardPost?.id ?: packet.profile?.peerId.orEmpty() }}"
            peerOutbox.enqueue(
                peerId = rec.card.peerId,
                kind = SwarmOutboxKind.NETWORKING_PACKET,
                payload = encoded,
                dedupKey = dedup,
            )
        }
        false
    }

    private fun isDurableNetworkingPacketKind(kind: String): Boolean = kind in setOf(
        "profile_announce",
        "search_req",
        "search_hit",
        "contact_req",
        "contact_res",
        "board_publish",
        "board_reply",
        "peer_intro",
    )

    private fun drainOutboxForPeer(record: SwarmPeerRecord, conn: SwarmConnection) {
        val pending = peerOutbox.pendingForPeer(record.card.peerId)
        if (pending.isEmpty()) return
        for (item in pending) {
            if (conn.isClosed) break
            val sent = conn.sendData("chat", item.payload) != null
            if (sent) {
                peerOutbox.markDelivered(item.id)
                if (item.kind == SwarmOutboxKind.CHAT) {
                    runCatching {
                        inbox.add(
                            peerId = record.card.peerId,
                            peerName = record.publicName,
                            text = "→ [Cola entregada] ${item.payload.take(140)}",
                            safetyLabel = "Enjambre · Enviado",
                        )
                    }
                }
            } else {
                peerOutbox.markAttemptFailed(item.id)
                break
            }
        }
    }

    /** Cuenta cuántos MURs aprobados están conectados ahora mismo (para reportes honestos). */
    fun onlineApprovedPeerCount(): Int =
        registry.records.value.count { rec ->
            rec.status == SwarmPeerStatus.APPROVED &&
                !blockRegistry.isBlocked(rec.card.peerId, rec.card.fingerprint) &&
                activeConnection(rec.card.peerId.lowercase()) != null
        }

    /** Registra eventos de Tablón/Networking visibles en el buzón del Enjambre (sin datos privados). */
    private fun recordNetworkingInboxEvent(
        peerId: String,
        peerName: String,
        packet: com.example.capabilities.networking.NetworkingWirePacket,
        outbound: Boolean,
    ) {
        val dir = if (outbound) "→" else "←"
        val formatted: Pair<String, String>? = when (packet.kind) {
            "board_publish" -> {
                val post = packet.boardPost ?: return
                val label = if (outbound) "Tablón · Enviado" else "Tablón · Recibido"
                val safeTitle = com.example.capabilities.networking.ProgressiveProfileBuilder.stripPrivatePii(post.title).take(90)
                label to "$dir [${post.kind.labelEs}] $safeTitle"
            }
            "board_sync" -> {
                if (packet.boardPosts.isEmpty()) return
                val label = if (outbound) "Tablón · Sync enviado" else "Tablón · Sync recibido"
                label to "$dir Sincronizados ${packet.boardPosts.size} anuncio(s) activo(s) del círculo."
            }
            "board_reply" -> {
                val rep = packet.boardReply ?: return
                val label = if (outbound) "Tablón · Coincidencia enviada" else "Tablón · Coincidencia"
                val safeMsg = com.example.capabilities.networking.ProgressiveProfileBuilder.stripPrivatePii(rep.message).take(120)
                label to "$dir $safeMsg"
            }
            "search_req" -> {
                val label = if (outbound) "Networking · Búsqueda" else "Networking · Consulta"
                val safeQ = com.example.capabilities.networking.ProgressiveProfileBuilder.stripPrivatePii(packet.query).take(90)
                label to "$dir Búsqueda prioritaria: \"$safeQ\""
            }
            "search_hit" -> {
                val cand = packet.candidate ?: return
                val label = if (outbound) "Networking · Candidato enviado" else "Networking · Candidato"
                val head = cand.headline.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                label to "$dir Candidato compatible: ${cand.userPublicName}$head"
            }
            "contact_req" -> {
                val label = "Networking · Prioridad"
                val safeNeed = com.example.capabilities.networking.ProgressiveProfileBuilder.stripPrivatePii(packet.needSummary.ifBlank { packet.query }).take(90)
                label to "$dir Solicitud de autorización de contacto por \"$safeNeed\""
            }
            "contact_res" -> {
                val label = "Networking · Autorización"
                val decision = if (packet.granted) {
                    "Autorizó compartir contacto (sin exponer datos aquí)."
                } else {
                    val reason = packet.declineReason.takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()
                    "No autorizó compartir contacto$reason"
                }
                label to "$dir $decision"
            }
            "peer_intro" -> {
                val label = "Enjambre · Presentación"
                val note = com.example.capabilities.networking.ProgressiveProfileBuilder.stripPrivatePii(packet.needSummary).take(100)
                label to "$dir ${if (note.isNotBlank()) note else "Recomendación de nuevo par MUR"}"
            }
            else -> null
        }
        formatted?.let { (label, text) ->
            runCatching { inbox.add(peerId, peerName, text, label) }
        }
    }

    /**
     * Presenta a un par aprobado ([recommendedPeerId]) ante otro par aprobado ([targetPeerId])
     * compartiendo únicamente su tarjeta pública (`mur-card://v1/...`) sin exponer datos privados.
     * El receptor sigue exigiendo verificación SAS / aprobación antes de abrir chat E2EE.
     */
    override suspend fun introducePeer(
        targetPeerId: String,
        recommendedPeerId: String,
        note: String,
    ): String = withContext(Dispatchers.IO) {
        val target = registry.find(targetPeerId)
            ?: return@withContext "No conozco al destinatario ($targetPeerId)."
        val recommended = registry.find(recommendedPeerId)
            ?: return@withContext "No conozco al par recomendado ($recommendedPeerId)."
        if (target.card.peerId.equals(recommended.card.peerId, ignoreCase = true)) {
            return@withContext "No tiene sentido presentar un MUR consigo mismo."
        }
        if (target.status != SwarmPeerStatus.APPROVED || blockRegistry.isBlocked(target.card.peerId, target.card.fingerprint)) {
            return@withContext "${target.publicName} debe estar aprobado y no bloqueado para recibir presentaciones."
        }
        if (recommended.status != SwarmPeerStatus.APPROVED || blockRegistry.isBlocked(recommended.card.peerId, recommended.card.fingerprint)) {
            return@withContext "${recommended.publicName} debe estar aprobado y no bloqueado para poder recomendarlo."
        }
        val cleanNote = com.example.capabilities.networking.ProgressiveProfileBuilder
            .stripPrivatePii(note.trim())
            .take(180)
        SwarmSafetyGate.outboundIssue(cleanNote)?.let { issue ->
            return@withContext "No envié la presentación: $issue."
        }
        val cardToken = runCatching {
            SwarmInviteCardCodec.encode(
                card = recommended.card,
                relayUrl = recommended.lastRelayUrl ?: _runtime.value.remoteRelayUrl,
                firebaseUid = recommended.lastRemoteUid,
            )
        }.getOrElse {
            return@withContext "No pude generar la tarjeta pública de ${recommended.publicName}."
        }
        val own = _identity.value
        val packet = com.example.capabilities.networking.NetworkingWirePacket(
            kind = "peer_intro",
            requesterPeerId = own?.peerId.orEmpty(),
            requesterName = own?.displayName ?: "MUR",
            needSummary = cleanNote.ifBlank { "Te presento a ${recommended.publicName}" },
            introducedInviteCard = cardToken,
            sentAtMs = clockMs(),
        )
        val sentNow = sendNetworkingPacket(target.card.peerId, packet)
        relationships.recordHelpfulMatch(target.card.peerId, target.publicName, cleanNote)
        if (sentNow) {
            "Presenté a ${recommended.publicName} ante ${target.publicName} con su tarjeta pública cifrada."
        } else {
            "Presentación de ${recommended.publicName} encolada para ${target.publicName}; se entregará al conectarse."
        }
    }

    override fun describeRelationships(): String = relationships.describeSummary()

    /** Sincroniza el perfil público opt-in (sin PII) con `/circle_directory/{peerId}`. */
    suspend fun syncPublicDirectory(
        profile: com.example.capabilities.networking.UserPublicNetworkingProfile,
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        firebaseTransport.publishToCircleDirectory(profile)
    }

    /** Explora el directorio público opt-in del círculo e importa coincidencias nuevas como PENDING (SAS). */
    suspend fun discoverCircleDirectory(
        query: String,
        importAsPending: Boolean = true,
    ): Result<List<CircleDirectoryMatch>> = withContext(Dispatchers.IO) {
        val result = firebaseTransport.searchCircleDirectory(query = query)
        if (importAsPending) {
            result.getOrNull()?.forEach { match ->
                if (match.inviteCard.isNotBlank()) {
                    val decoded = runCatching { SwarmInviteCardCodec.decode(match.inviteCard) }.getOrNull()
                    if (decoded != null && !blockRegistry.isBlocked(decoded.card.peerId, decoded.card.fingerprint)) {
                        registry.upsertSeen(
                            card = decoded.card,
                            relayUrl = decoded.relayUrl,
                            remoteUid = decoded.firebaseUid ?: match.ownerUid,
                        )
                    }
                }
            }
        }
        result
    }

    private fun handleIncomingPeerIntro(
        sender: SwarmPeerRecord,
        packet: com.example.capabilities.networking.NetworkingWirePacket,
    ) {
        if (sender.status != SwarmPeerStatus.APPROVED) return
        if (blockRegistry.isBlocked(sender.card.peerId, sender.card.fingerprint)) return
        val rawCard = packet.introducedInviteCard.trim()
        if (rawCard.isEmpty()) return
        val decoded = runCatching { SwarmInviteCardCodec.decode(rawCard) }.getOrNull() ?: return
        val ownPeerId = _identity.value?.peerId
        if (ownPeerId != null && decoded.card.peerId.equals(ownPeerId, ignoreCase = true)) return
        if (blockRegistry.isBlocked(decoded.card.peerId, decoded.card.fingerprint)) return

        val upsert = registry.upsertSeen(
            card = decoded.card,
            relayUrl = decoded.relayUrl,
            remoteUid = decoded.firebaseUid,
        )
        if (upsert is SwarmPeerUpsert.NewPending) {
            relationships.recordIntroduction(
                peerId = decoded.card.peerId,
                peerName = decoded.card.displayName,
                introducedByPeerId = sender.card.peerId,
            )
            relationships.recordHelpfulMatch(sender.card.peerId, sender.publicName, packet.needSummary)
            val safeNote = com.example.capabilities.networking.ProgressiveProfileBuilder
                .stripPrivatePii(packet.needSummary)
                .take(120)
                .ifBlank { "Presentación social en tu círculo" }
            addAlert(
                kind = SwarmAlertKind.INFO,
                peerId = decoded.card.peerId,
                message = "${sender.publicName} te presentó a ${decoded.card.displayName} ($safeNote). Revisa Enjambre si deseas aprobarlo.",
                notify = true,
            )
        }
    }

    /** Difunde un paquete prioritario de networking a todos los pares aprobados en línea. */
    suspend fun broadcastNetworkingPacket(
        packet: com.example.capabilities.networking.NetworkingWirePacket,
    ): Int = withContext(Dispatchers.IO) {
        val approved = registry.records.value.filter {
            it.status == SwarmPeerStatus.APPROVED &&
                !blockRegistry.isBlocked(it.card.peerId, it.card.fingerprint)
        }
        var sentCount = 0
        for (rec in approved) {
            if (sendNetworkingPacket(rec.card.peerId, packet)) {
                sentCount++
            }
        }
        sentCount
    }

    // --- Canales MUR-MUR ------------------------------------------------------

    /** Crea un canal. El creador es OWNER. */
    fun createChannel(name: String): String {
        val own = _identity.value ?: return "No tengo identidad propia aún."
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return "El canal necesita un nombre."
        val channelId = "mur_${own.peerId.take(8)}_${clockMs()}"
        val channel = SwarmChannel(
            channelId = channelId,
            name = cleanName,
            creatorPeerId = own.peerId,
            createdAtMs = clockMs(),
            members = mapOf(own.peerId to ChannelRole.OWNER),
            estado = "activo",
        )
        channels[channelId] = channel
        return "Canal «$cleanName» creado (id $channelId). Tú eres el creador."
    }

    /** Lista los canales activos conocidos. */
    fun listChannels(): String {
        val active = channels.values.filter { it.estado == "activo" }
        if (active.isEmpty()) return "No hay canales MUR-MUR creados todavía."
        val own = _identity.value?.peerId.orEmpty()
        return buildString {
            appendLine("Canales MUR (${active.size}):")
            active.forEach { c ->
                val me = c.members[own]
                appendLine("- ${c.name} (id ${c.channelId}) · creador ${c.creatorPeerId.take(6)}… · ${c.members.size} miembro(s)${if (me == ChannelRole.OWNER) " · tú eres el creador" else ""}")
            }
        }.trim()
    }

    /** Invita a un par aprobado a un canal (el creador o miembro autorizado puede invitar). */
    fun inviteToChannel(channelId: String, peerId: String): String {
        val channel = channels[channelId] ?: return "No conozco el canal $channelId."
        if (channel.estado != "activo") return "El canal ${channel.name} está cerrado."
        val own = _identity.value ?: return "No tengo identidad propia."
        if (channel.creatorPeerId != own.peerId) return "Solo el creador del canal puede invitar."
        val rec = registry.find(peerId)
            ?: registry.records.value.firstOrNull {
                it.publicName.equals(peerId.trim(), ignoreCase = true) ||
                    it.card.displayName.equals(peerId.trim(), ignoreCase = true)
            }
            ?: return "No conozco a ese MUR."
        if (rec.status != SwarmPeerStatus.APPROVED) return "${rec.publicName} no está aprobado."
        if (blockRegistry.isBlocked(rec.card.peerId, rec.card.fingerprint)) return "${rec.publicName} está bloqueado."
        val updated = channel.copy(members = channel.members + (rec.card.peerId to ChannelRole.MEMBER))
        channels[channelId] = updated
        scope.launch { notifyChannelInvited(updated, rec.card.peerId) }
        return "Invitación enviada a ${rec.publicName} para el canal «${channel.name}» (id $channelId)."
    }

    /** Unirse a un canal (si se es miembro o se es invitado). */
    fun joinChannel(channelId: String): String {
        val channel = channels[channelId] ?: return "No conozco el canal $channelId."
        if (channel.estado != "activo") return "El canal ${channel.name} está cerrado."
        val own = _identity.value ?: return "No tengo identidad propia."
        if (channel.members.containsKey(own.peerId)) return "Ya eres miembro del canal «${channel.name}»."
        channels[channelId] = channel.copy(members = channel.members + (own.peerId to ChannelRole.MEMBER))
        return "Te uniste al canal «${channel.name}»."
    }

    /** Salir de un canal. Notifica a los demás miembros. */
    fun leaveChannel(channelId: String): String {
        val channel = channels[channelId] ?: return "No conozco el canal $channelId."
        val own = _identity.value ?: return "No tienes identidad propia."
        if (!channel.members.containsKey(own.peerId)) return "No eres miembro de ese canal."
        val wasOwner = channel.members[own.peerId] == ChannelRole.OWNER
        val remaining = channel.members - own.peerId
        if (remaining.isEmpty()) {
            channels.remove(channelId)
            return "Saliste del canal «${channel.name}» y se cerró por no quedar miembros."
        }
        if (wasOwner) {
            val newOwner = remaining.entries.firstOrNull { it.value == ChannelRole.MEMBER }?.key
            val updatedMembers = remaining.mapValues { if (it.key == newOwner) ChannelRole.OWNER else it.value }
            channels[channelId] = channel.copy(members = updatedMembers)
            scope.launch { notifyChannelLeft(channelId, own.peerId, own.displayName, newOwner.orEmpty()) }
            return "Saliste del canal «${channel.name}». La propiedad pasó a ${newOwner.orEmpty().take(6)}… (el canal sigue abierto)."
        }
        channels[channelId] = channel.copy(members = remaining)
        scope.launch { notifyChannelLeft(channelId, own.peerId, own.displayName, "") }
        return "Saliste del canal «${channel.name}»."
    }

    /** Eliminar un canal. Solo el creador. Notifica a todos los miembros. */
    fun removeChannel(channelId: String): String {
        val channel = channels[channelId] ?: return "No conozco el canal $channelId."
        val own = _identity.value ?: return "No tienes identidad propia."
        if (channel.creatorPeerId != own.peerId) return "Solo el creador del canal puede eliminarlo."
        channels.remove(channelId)
        scope.launch { notifyChannelRemoved(channel, own.peerId, own.displayName) }
        return "Eliminaste el canal «${channel.name}». Los miembros fueron notificados."
    }

    /** Envía un mensaje a un canal (solo miembros). */
    suspend fun sendChannelMessage(channelId: String, text: String): String {
        val channel = channels[channelId] ?: return "No conozco el canal $channelId."
        if (channel.estado != "activo") return "El canal ${channel.name} está cerrado."
        val own = _identity.value ?: return "No tienes identidad propia."
        if (!channel.members.containsKey(own.peerId)) return "No eres miembro del canal «${channel.name}»."
        val clean = text.trim()
        if (clean.isEmpty()) return "El mensaje está vacío."
        if (clean.length > SWARM_MAX_TEXT_CHARS) {
            return "El mensaje es demasiado largo (${clean.length}/$SWARM_MAX_TEXT_CHARS)."
        }
        SwarmSafetyGate.outboundIssue(clean)?.let { issue ->
            return "No envié el mensaje: $issue. Nunca comparto credenciales ni datos sensibles."
        }
        val wireText = "__CHANNEL_MSG__${channel.channelId}|${channel.name}|$clean"
        var delivered = 0
        channel.members.keys.forEach { memberPeerId ->
            if (memberPeerId.equals(own.peerId, ignoreCase = true)) return@forEach
            val key = memberPeerId.lowercase()
            val conn = activeConnection(key)
            if (conn != null) {
                val ok = runCatching { conn.sendData("channel_message", wireText) }.getOrNull() != null
                if (ok) delivered++
            }
        }
        return "Mensaje enviado al canal «${channel.name}» ($delivered destinatario(s) en línea)."
    }

    /** Notifica a un par que ha sido invitado a un canal. */
    private suspend fun notifyChannelInvited(channel: SwarmChannel, peerId: String) {
        val key = peerId.lowercase()
        val conn = activeConnection(key)
        if (conn != null) {
            val creator = _identity.value?.peerId ?: channel.creatorPeerId
            val membersCsv = channel.members.keys.joinToString(",")
            runCatching {
                conn.sendData("channel_event", "__CHANNEL_INVITE__${channel.channelId}|${channel.name}|$creator|$membersCsv")
            }
        }
    }

    /** Notifica a los miembros que un par salió del canal. */
    private suspend fun notifyChannelLeft(channelId: String, leftPeerId: String, leftPeerName: String, newOwnerPeerId: String) {
        val channel = channels[channelId] ?: return
        val payload = "__CHANNEL_LEFT__$channelId|$leftPeerId|$leftPeerName|$newOwnerPeerId"
        channel.members.keys.forEach { memberPeerId ->
            if (memberPeerId.equals(leftPeerId, ignoreCase = true)) return@forEach
            val key = memberPeerId.lowercase()
            val conn = activeConnection(key)
            if (conn != null) {
                runCatching { conn.sendData("channel_event", payload) }
            }
        }
    }

    /** Notifica a los miembros que el canal fue eliminado. */
    private suspend fun notifyChannelRemoved(channel: SwarmChannel, removerPeerId: String, removerName: String) {
        val payload = "__CHANNEL_REMOVED__${channel.channelId}|$removerPeerId|$removerName|${channel.name}"
        channel.members.keys.forEach { memberPeerId ->
            if (memberPeerId.equals(removerPeerId, ignoreCase = true)) return@forEach
            val key = memberPeerId.lowercase()
            val conn = activeConnection(key)
            if (conn != null) {
                runCatching { conn.sendData("channel_event", payload) }
            }
        }
    }

    override fun blockAction(
        action: String,
        peerId: String,
        category: String,
        reason: String,
        ttlMinutes: Int?,
    ): String = when (action.trim().lowercase()) {
        "block", "bloquear" -> {
            if (peerId.isBlank()) "Indica peer_id del par a bloquear." else blockPeer(peerId, category, reason, ttlMinutes)
        }
        "unblock", "desbloquear" -> {
            if (peerId.isBlank()) "Indica peer_id del par a desbloquear." else unblockPeer(peerId)
        }
        "list", "listar" -> describeBlocks()
        else -> "Acción desconocida. Usa block, unblock o list."
    }

    override fun describeBlocks(): String {
        val blocks = blockRegistry.list()
        if (blocks.isEmpty()) return "No hay ningún MUR bloqueado."
        return buildString {
            appendLine("MUR bloqueados (${blocks.size}):")
            blocks.forEach { b ->
                val rec = registry.find(b.peerId)
                val name = rec?.publicName ?: "MUR-${b.peerId.take(6)}"
                val origin = if (b.autoBlocked) "automático" else "manual"
                val expiry = b.expiresAtMs?.let { " · caduca en ${((it - clockMs()) / 60_000L).coerceAtLeast(0)} min" }.orEmpty()
                val quarantine = if (b.quarantineCount > 0) " · ${b.quarantineCount} mensaje(s) en cuarentena" else ""
                appendLine("- $name (peer_id=${b.peerId}) · ${b.category.labelEs} · $origin$expiry$quarantine" + (if (b.reason.isNotBlank()) " · ${b.reason}" else ""))
            }
        }.trim()
    }

    override fun describePeers(includeBlocked: Boolean): String {
        val snapshot = state.value
        return buildString {
            appendLine(
                "Enjambre MUR — " +
                    when {
                        snapshot.running -> "activo"
                        snapshot.enabled -> "iniciando…"
                        else -> "apagado"
                    } +
                    " · ${snapshot.discoveryLabel}" +
                    if (snapshot.running && snapshot.listeningPort > 0) " · puerto ${snapshot.listeningPort}" else "",
            )
            if (snapshot.localPeerId.isNotBlank()) {
                appendLine("Soy ${snapshot.localName} · peer_id=${snapshot.localPeerId} · huella ${snapshot.localFingerprint.take(12)}…")
            }
            if (!snapshot.enabled && !snapshot.running) {
                appendLine("Enjambre está desactivado. Actívalo en Apps → Enjambre (o pide activarlo) para descubrir MUR por WiFi/LAN, Bluetooth o enlace remoto.")
            }
            if (snapshot.bluetoothEnabled) {
                appendLine("Bluetooth: ${snapshot.bluetoothStatus.ifBlank { if (snapshot.bluetoothActive) "activo" else "en espera" }}")
            }
            if (snapshot.remoteEnabled) {
                val targetLabel = when (snapshot.remoteProvider) {
                    SwarmRemoteProvider.FIREBASE -> "Firebase"
                    SwarmRemoteProvider.MQTT -> "MQTT ${snapshot.mqttHost}:${snapshot.mqttPort}"
                    SwarmRemoteProvider.HTTPS_RELAY -> snapshot.remoteRelayUrl
                }
                appendLine("Enlace remoto ($targetLabel): ${snapshot.remoteStatus.ifBlank { if (snapshot.remoteConnected) "conectado" else "en espera" }}")
            }
            if (snapshot.lastError != null) {
                appendLine("Aviso de red: ${snapshot.lastError}")
            }
            val visiblePeers = snapshot.peers.filter { includeBlocked || !it.blocked }
            if (visiblePeers.isEmpty()) {
                appendLine("No hay pares MUR conocidos todavía.")
            } else {
                appendLine("Pares MUR (${visiblePeers.size}, ${snapshot.onlineCount} en línea):")
                visiblePeers.forEach { peer ->
                    val transportSuffix = peer.transportLabel?.let { " ($it)" }.orEmpty()
                    val online = if (peer.online) "en línea$transportSuffix" else "sin conexión"
                    val code = peer.sas?.let { " · código ${formatSas(it)}" }.orEmpty()
                    val blockInfo = peer.block?.let { " · BLOQUEADO (${it.category.labelEs}${if (it.autoBlocked) ", auto" else ""})" }.orEmpty()
                    val queuedCount = peerOutbox.pendingForPeer(peer.peerId).size
                    val queuedInfo = if (queuedCount > 0) " · $queuedCount en cola" else ""
                    val pendingHint = if (peer.status == SwarmPeerStatus.PENDING && !peer.blocked) {
                        " · requiere aprobación (confirma que el código coincide en ambos MUR)"
                    } else {
                        ""
                    }
                    appendLine("- ${peer.displayName} · ${peer.status.labelEs} · $online$code$queuedInfo$blockInfo$pendingHint · peer_id=${peer.peerId} · huella ${peer.fingerprintShort}…")
                }
            }
            if (includeBlocked && snapshot.blocks.isNotEmpty()) {
                appendLine()
                appendLine("Bloqueados (${snapshot.blocks.size}):")
                snapshot.blocks.forEach { b ->
                    appendLine("- ${b.peerId} · ${b.category.labelEs}${if (b.autoBlocked) " (automático)" else ""}${if (b.reason.isNotBlank()) " · ${b.reason.take(80)}" else ""}")
                }
            }
            if (snapshot.inbox.isNotEmpty()) {
                appendLine()
                appendLine("Bandeja de pares (últimos ${snapshot.inbox.takeLast(5).size}):")
                snapshot.inbox.takeLast(5).forEach { msg ->
                    val timePart = formatReceivedTime(msg.receivedAtMs, clockMs())
                    val prefix = if (timePart.isNotEmpty()) "[$timePart] " else ""
                    appendLine("- $prefix[${msg.safetyLabel}] ${msg.peerName}: ${msg.text.replace(Regex("\\s+"), " ").take(160)}")
                }
            }
            if (snapshot.alerts.isNotEmpty()) {
                appendLine()
                appendLine("Último aviso: ${snapshot.alerts.last().message.take(200)}")
            }
            appendLine()
            appendLine(snapshot.dialogue.let { d ->
                buildString {
                    append("Conversación autónoma: ${if (d.autoEnabled) "activada" else "desactivada"}")
                    if (d.background) append(" · en segundo plano (usuario activo)")
                    val threads = d.threads
                    if (threads.isNotEmpty()) {
                        appendLine()
                        threads.forEach { t ->
                            appendLine("- ${t.peerName} (${t.peerId}): ${t.statusLabel}${if (t.reason.isNotBlank()) " · ${t.reason}" else ""}")
                        }
                    }
                }.trim()
            })
        }.trim()
    }

    private fun closePeerConnection(peerId: String) {
        val key = peerId.lowercase()
        val conn = synchronized(connectionLock) { connections.remove(key) }
        if (conn != null) runCatching { conn.close() }
        online.update { it - key }
    }

    companion object {
        private val singletonLock = Any()
        @Volatile
        private var singletonInstance: SwarmHub? = null

        @Volatile
        private var activeInstanceRef: java.lang.ref.WeakReference<SwarmHub?> =
            java.lang.ref.WeakReference(null)

        val activeInstance: SwarmHub?
            get() = singletonInstance ?: activeInstanceRef.get()

        /** Obtiene la instancia compartida del proceso para sobrevivir al cierre de MainActivity en 2º plano. */
        fun get(context: Context): SwarmHub {
            singletonInstance?.let { return it }
            return synchronized(singletonLock) {
                singletonInstance ?: SwarmHub(context = context.applicationContext).also {
                    singletonInstance = it
                    activeInstanceRef = java.lang.ref.WeakReference(it)
                }
            }
        }

        private val TIME_ONLY_FMT: java.time.format.DateTimeFormatter =
            java.time.format.DateTimeFormatter.ofPattern("HH:mm")
        private val DATE_TIME_FMT: java.time.format.DateTimeFormatter =
            java.time.format.DateTimeFormatter.ofPattern("dd/MM HH:mm")

        fun formatSas(sas: String): String =
            if (sas.length == 6) "${sas.take(3)} ${sas.drop(3)}" else sas

        fun formatReceivedTime(
            epochMs: Long,
            nowMs: Long = System.currentTimeMillis(),
            zoneId: java.time.ZoneId = java.time.ZoneId.systemDefault(),
        ): String {
            if (epochMs <= 0L) return ""
            return runCatching {
                val msgDateTime = java.time.Instant.ofEpochMilli(epochMs).atZone(zoneId)
                val today = java.time.Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
                val fmt = if (msgDateTime.toLocalDate() == today) TIME_ONLY_FMT else DATE_TIME_FMT
                msgDateTime.format(fmt)
            }.getOrDefault("")
        }
    }
}
