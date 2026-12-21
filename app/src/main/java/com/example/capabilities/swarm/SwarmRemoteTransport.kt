package com.example.capabilities.swarm

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

private const val REMOTE_TAG = "SwarmRemote"
private const val INVITE_PREFIX = "mur-card://v1/"
private const val REMOTE_CHUNK_RAW_BYTES = 1_800
private const val REMOTE_MAX_CHUNKS = 32
private const val REMOTE_MAX_REASSEMBLIES = 64

/** Derivación de buzón remoto y validación estricta de URLs de relay. */
object RemoteTopicDirectory {
    fun inboxTopic(peerId: String, fingerprint: String): String {
        val seed = "mur-remote-v1|${peerId.trim().lowercase()}|${fingerprint.trim().lowercase()}"
        return "mur1_" + SwarmCrypto.sha256Hex(seed.toByteArray(Charsets.UTF_8)).take(28)
    }

    /**
     * Normaliza y valida la URL base de un relay HTTPS (por defecto https://ntfy.sh).
     * Rechaza credenciales embebidas, IP de metadatos 169.254.* y esquemas inseguros.
     */
    fun normalizeRelayUrl(raw: String?, allowLocalHttp: Boolean = false): String? {
        val clean = raw?.trim().orEmpty().trimEnd('/')
        if (clean.isEmpty()) return null
        if (clean.length > 256 || clean.any { it.isWhitespace() || it.isISOControl() }) return null
        val uri = runCatching { URI(clean) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
        if (!uri.userInfo.isNullOrEmpty()) return null
        if (host.startsWith("169.254.")) return null
        val allowedScheme = when (scheme) {
            "https" -> true
            "http" -> allowLocalHttp && isLoopbackOrPrivateHost(host)
            else -> false
        }
        if (!allowedScheme) return null
        return buildString {
            append(scheme).append("://").append(host)
            if (uri.port != -1) append(":").append(uri.port)
            val path = uri.rawPath?.trimEnd('/').orEmpty()
            if (path.isNotEmpty() && path != "/") append(path)
        }
    }

    private fun isLoopbackOrPrivateHost(host: String): Boolean {
        if (host == "localhost" || host == "127.0.0.1" || host == "::1") return true
        val addr = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return false
        return addr.isLoopbackAddress || addr.isSiteLocalAddress
    }
}

@Serializable
data class SwarmInviteCardPayload(
    val v: Int = SWARM_PROTOCOL_VERSION,
    val card: SwarmPeerCard,
    val relayUrl: String = SWARM_DEFAULT_RELAY_URL,
    val firebaseUid: String? = null,
    val mqttHost: String? = null,
    val mqttPort: Int? = null,
    val mqttPrefix: String? = null,
)

/**
 * Codifica/decodifica tarjetas de contacto públicas para agregar un MUR a
 * distancia (sin compartir claves privadas, correos, ubicación ni datos del usuario).
 */
object SwarmInviteCardCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun encode(
        card: SwarmPeerCard,
        relayUrl: String = SWARM_DEFAULT_RELAY_URL,
        firebaseUid: String? = null,
        mqttHost: String? = null,
        mqttPort: Int? = null,
        mqttPrefix: String? = null,
    ): String {
        SwarmHandshake.validateCard(card)
        val cleanRelay = RemoteTopicDirectory.normalizeRelayUrl(relayUrl)
            ?: throw SwarmProtocolException("URL de relay inválida (debe ser https://)")
        val payload = SwarmInviteCardPayload(
            v = SWARM_PROTOCOL_VERSION,
            card = card,
            relayUrl = cleanRelay,
            firebaseUid = firebaseUid?.trim()?.takeIf { it.isNotEmpty() && it.length <= 128 },
            mqttHost = mqttHost?.trim()?.takeIf { it.isNotEmpty() && it.length <= 128 },
            mqttPort = mqttPort?.takeIf { it in 1..65535 },
            mqttPrefix = mqttPrefix?.trim()?.takeIf { it.isNotEmpty() && it.length <= 128 },
        )
        val raw = json.encodeToString(payload).toByteArray(Charsets.UTF_8)
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
        return "$INVITE_PREFIX$encoded"
    }

    fun decode(rawInput: String): SwarmInviteCardPayload {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) throw SwarmProtocolException("Tarjeta vacía")
        val jsonText = if (trimmed.startsWith(INVITE_PREFIX, ignoreCase = true)) {
            val token = trimmed.substring(INVITE_PREFIX.length).trim()
            val bytes = runCatching { Base64.getUrlDecoder().decode(token) }.getOrNull()
                ?: throw SwarmProtocolException("Formato Base64 de tarjeta inválido")
            String(bytes, Charsets.UTF_8)
        } else {
            trimmed
        }
        val payload = runCatching { json.decodeFromString<SwarmInviteCardPayload>(jsonText) }.getOrNull()
            ?: runCatching {
                val cardOnly = json.decodeFromString<SwarmPeerCard>(jsonText)
                SwarmInviteCardPayload(card = cardOnly, relayUrl = SWARM_DEFAULT_RELAY_URL)
            }.getOrNull()
            ?: throw SwarmProtocolException("Tarjeta de contacto MUR no reconocida")

        if (payload.v != SWARM_PROTOCOL_VERSION) {
            throw SwarmProtocolException("Versión de tarjeta no soportada")
        }
        SwarmHandshake.validateCard(payload.card)
        val validRelay = RemoteTopicDirectory.normalizeRelayUrl(payload.relayUrl)
            ?: throw SwarmProtocolException("La tarjeta contiene una URL de relay inválida")
        return payload.copy(
            relayUrl = validRelay,
            firebaseUid = payload.firebaseUid?.trim()?.takeIf { it.isNotEmpty() && it.length <= 128 },
        )
    }
}

@Serializable
data class RemotePacket(
    val v: Int = SWARM_PROTOCOL_VERSION,
    val sid: String,
    val fromPid: String,
    val fromFp: String,
    val seq: Int,
    val total: Int,
    val idx: Int,
    val dataB64: String,
)

/** Divide frames de hasta 48 KB en paquetes < 3.5 KB aptos para relays gratuitos (p. ej. límite 4 KB de ntfy.sh). */
object RemotePacketChunker {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun splitFrame(
        sid: String,
        fromPid: String,
        fromFp: String,
        seq: Int,
        frameBytes: ByteArray,
    ): List<RemotePacket> {
        if (frameBytes.isEmpty() || frameBytes.size > SWARM_MAX_FRAME_BYTES + 4) {
            throw SwarmProtocolException("Frame remoto fuera de límites (${frameBytes.size})")
        }
        val parts = mutableListOf<ByteArray>()
        var offset = 0
        while (offset < frameBytes.size) {
            val end = minOf(offset + REMOTE_CHUNK_RAW_BYTES, frameBytes.size)
            parts += frameBytes.copyOfRange(offset, end)
            offset = end
        }
        if (parts.size > REMOTE_MAX_CHUNKS) {
            throw SwarmProtocolException("Demasiados fragmentos remotos")
        }
        return parts.mapIndexed { idx, slice ->
            RemotePacket(
                v = SWARM_PROTOCOL_VERSION,
                sid = sid,
                fromPid = fromPid,
                fromFp = fromFp,
                seq = seq,
                total = parts.size,
                idx = idx,
                dataB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(slice),
            )
        }
    }

    fun encodePacket(packet: RemotePacket): String = json.encodeToString(packet)

    fun decodePacket(raw: String): RemotePacket? {
        if (raw.isBlank() || raw.length > 8_192) return null
        val pkt = runCatching { json.decodeFromString<RemotePacket>(raw) }.getOrNull() ?: return null
        if (pkt.v != SWARM_PROTOCOL_VERSION) return null
        if (pkt.sid.isBlank() || pkt.sid.length > 48) return null
        if (pkt.fromPid.isBlank() || pkt.fromFp.isBlank()) return null
        if (pkt.total !in 1..REMOTE_MAX_CHUNKS || pkt.idx !in 0 until pkt.total) return null
        if (pkt.dataB64.isEmpty() || pkt.dataB64.length > 4_096) return null
        return pkt
    }
}

/** Buffer acotado que reensambla fragmentos [RemotePacket] por `(fromPid, sid, seq)`. */
class RemoteReassemblyBuffer {
    private data class Assembly(
        val total: Int,
        val parts: Array<ByteArray?>,
        var received: Int = 0,
        var totalBytes: Int = 0,
    )

    private val assemblies = object : LinkedHashMap<String, Assembly>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Assembly>?): Boolean =
            size > REMOTE_MAX_REASSEMBLIES
    }

    @Synchronized
    fun push(packet: RemotePacket): ByteArray? {
        val rawChunk = runCatching { Base64.getUrlDecoder().decode(packet.dataB64) }.getOrNull()
            ?: return null
        if (rawChunk.isEmpty() || rawChunk.size > REMOTE_CHUNK_RAW_BYTES + 64) return null
        if (packet.total == 1) return rawChunk

        val key = "${packet.fromPid.lowercase()}|${packet.sid}|${packet.seq}"
        val assembly = assemblies.getOrPut(key) {
            Assembly(total = packet.total, parts = arrayOfNulls(packet.total))
        }
        if (assembly.total != packet.total) {
            assemblies.remove(key)
            return null
        }
        if (assembly.parts[packet.idx] == null) {
            val nextBytes = assembly.totalBytes + rawChunk.size
            if (nextBytes > SWARM_MAX_FRAME_BYTES + 4) {
                assemblies.remove(key)
                return null
            }
            assembly.parts[packet.idx] = rawChunk
            assembly.received++
            assembly.totalBytes = nextBytes
        }
        if (assembly.received < assembly.total) return null
        assemblies.remove(key)
        val combined = ByteArray(assembly.totalBytes)
        var pos = 0
        for (p in assembly.parts) {
            val chunk = p ?: return null
            System.arraycopy(chunk, 0, combined, pos, chunk.size)
            pos += chunk.size
        }
        return combined
    }
}

/**
 * Canal [SwarmStreamLink] bidireccional sobre paquetes de relay fragmentados.
 * Usa cola bloqueante para lectura (sin hilos acoplados tipo `PipedInputStream`)
 * y acumula frames completos `[4-byte len][body]` antes de enviarlos.
 */
class RelaySwarmStreamLink(
    val sid: String,
    override val remoteHost: String?,
    private val sendFramePackets: (frameBytes: ByteArray, seq: Int) -> Unit,
    private val onCloseCallback: (String) -> Unit,
    private val watchdogScope: CoroutineScope,
) : SwarmStreamLink {

    override val transportKind: SwarmTransportKind = SwarmTransportKind.REMOTE
    override val remotePort: Int = 0
    override val remoteAddress: String? = sid
    override val handshakeTimeoutMs: Int = SWARM_REMOTE_HANDSHAKE_TIMEOUT_MS

    private val closed = AtomicBoolean(false)
    override val isClosed: Boolean get() = closed.get()

    private val seqCounter = AtomicInteger(0)
    private val inboundQueue = LinkedBlockingQueue<ByteArray>(256)
    private val inboundOrderLock = Any()
    private val pendingInboundFrames = java.util.TreeMap<Int, ByteArray>()
    private var nextExpectedSeq = 1
    private val eofSentinel = ByteArray(0)
    private val timeoutJob = AtomicReference<Job?>(null)

    override val input: InputStream = object : InputStream() {
        private var current: ByteArray? = null
        private var pos = 0

        override fun read(): Int {
            val buf = ByteArray(1)
            val n = read(buf, 0, 1)
            return if (n == -1) -1 else (buf[0].toInt() and 0xFF)
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (true) {
                val cur = current
                if (cur != null && pos < cur.size) {
                    val avail = cur.size - pos
                    val toCopy = minOf(avail, len)
                    System.arraycopy(cur, pos, b, off, toCopy)
                    pos += toCopy
                    if (pos >= cur.size) {
                        current = null
                        pos = 0
                    }
                    return toCopy
                }
                if (closed.get() && inboundQueue.isEmpty()) return -1
                val next = try {
                    inboundQueue.take()
                } catch (_: InterruptedException) {
                    return -1
                }
                if (next.isEmpty()) {
                    // Reponer EOF por si otro read vuelve a preguntar tras cierre.
                    inboundQueue.offer(eofSentinel)
                    return -1
                }
                current = next
                pos = 0
            }
        }
    }

    override val output: OutputStream = object : OutputStream() {
        private val outBuf = ByteArrayOutputStream(2048)

        @Synchronized
        override fun write(b: Int) {
            if (closed.get()) throw IOException("Canal remoto cerrado")
            outBuf.write(b)
            drainCompleteFrames()
        }

        @Synchronized
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (closed.get()) throw IOException("Canal remoto cerrado")
            outBuf.write(b, off, len)
            drainCompleteFrames()
        }

        @Synchronized
        override fun flush() {
            if (closed.get()) throw IOException("Canal remoto cerrado")
            drainCompleteFrames()
        }

        private fun drainCompleteFrames() {
            while (true) {
                val bytes = outBuf.toByteArray()
                if (bytes.size < 4) return
                val bodyLen = ((bytes[0].toInt() and 0xFF) shl 24) or
                    ((bytes[1].toInt() and 0xFF) shl 16) or
                    ((bytes[2].toInt() and 0xFF) shl 8) or
                    (bytes[3].toInt() and 0xFF)
                if (bodyLen <= 0 || bodyLen > SWARM_MAX_FRAME_BYTES) {
                    throw IOException("Frame saliente inválido ($bodyLen)")
                }
                val totalFrame = 4 + bodyLen
                if (bytes.size < totalFrame) return
                val singleFrame = bytes.copyOfRange(0, totalFrame)
                val remaining = if (bytes.size > totalFrame) bytes.copyOfRange(totalFrame, bytes.size) else ByteArray(0)
                outBuf.reset()
                if (remaining.isNotEmpty()) outBuf.write(remaining)
                val seq = seqCounter.incrementAndGet()
                sendFramePackets(singleFrame, seq)
            }
        }
    }

    fun deliverInboundBytes(frameBytes: ByteArray) {
        if (closed.get() || frameBytes.isEmpty()) return
        inboundQueue.offer(frameBytes)
    }

    /**
     * Entrega un frame completo respetando el número de secuencia `seq` (1, 2, 3…)
     * para evitar fallos de handshake cuando Firestore/MQTT/HTTP entregan en paralelo.
     */
    fun deliverInboundFrame(seq: Int, frameBytes: ByteArray) {
        if (closed.get() || frameBytes.isEmpty()) return
        if (seq <= 0) {
            deliverInboundBytes(frameBytes)
            return
        }
        synchronized(inboundOrderLock) {
            if (seq < nextExpectedSeq) return
            if (seq == nextExpectedSeq) {
                inboundQueue.offer(frameBytes)
                nextExpectedSeq++
                while (true) {
                    val queued = pendingInboundFrames.remove(nextExpectedSeq) ?: break
                    inboundQueue.offer(queued)
                    nextExpectedSeq++
                }
            } else {
                // Evita crecer sin cota si un paquete previo nunca llegó.
                if (pendingInboundFrames.size < 64) {
                    pendingInboundFrames[seq] = frameBytes
                }
            }
        }
    }

    override fun setTimeout(timeoutMs: Int) {
        timeoutJob.getAndSet(null)?.cancel()
        if (timeoutMs <= 0 || closed.get()) return
        val job = watchdogScope.launch {
            delay(timeoutMs.toLong())
            if (!closed.get()) close()
        }
        timeoutJob.getAndSet(job)?.cancel()
    }

    override fun clearTimeout() {
        timeoutJob.getAndSet(null)?.cancel()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        timeoutJob.getAndSet(null)?.cancel()
        inboundQueue.offer(eofSentinel)
        onCloseCallback(sid)
    }
}

/** Abstracción mínima de red HTTP para permitir pruebas en memoria sin Internet. */
interface RelayTransportIo {
    fun publish(relayUrl: String, topic: String, body: String)
    fun openSubscribeStream(
        relayUrl: String,
        topic: String,
        since: String,
    ): CloseableSubscription
}

interface CloseableSubscription : Closeable {
    fun readLine(): String?
}

/** Implementación estándar sobre `java.net.HttpURLConnection` compatible con ntfy.sh (HTTPS + NDJSON stream). */
object HttpRelayTransportIo : RelayTransportIo {
    override fun publish(relayUrl: String, topic: String, body: String) {
        val url = URL("$relayUrl/$topic")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 8_000
            readTimeout = 8_000
            setRequestProperty("Content-Type", "text/plain; charset=utf-8")
            setRequestProperty("User-Agent", "MUR-Swarm/1.0")
        }
        try {
            val bytes = body.toByteArray(Charsets.UTF_8)
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("Relay HTTP $code")
            }
        } finally {
            conn.disconnect()
        }
    }

    override fun openSubscribeStream(
        relayUrl: String,
        topic: String,
        since: String,
    ): CloseableSubscription {
        val query = if (since.isNotBlank()) "?since=$since" else ""
        val url = URL("$relayUrl/$topic/json$query")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 75_000
            setRequestProperty("Accept", "application/x-ndjson, application/json")
            setRequestProperty("User-Agent", "MUR-Swarm/1.0")
        }
        val code = conn.responseCode
        if (code !in 200..299) {
            conn.disconnect()
            throw IOException("Relay subscribe HTTP $code")
        }
        val reader = conn.inputStream.bufferedReader(Charsets.UTF_8)
        return object : CloseableSubscription {
            override fun readLine(): String? = reader.readLine()
            override fun close() {
                runCatching { reader.close() }
                runCatching { conn.disconnect() }
            }
        }
    }
}

/**
 * Transporte remoto fuera de la LAN mediante buzón ciego HTTPS+NDJSON (ntfy.sh por defecto
 * o cualquier relay propio HTTPS). Todo mensaje del enjambre viaja con el mismo handshake
 * Noise-like + cifrado AES-256-GCM; el servidor nunca ve texto claro ni identidad del usuario.
 */
class SwarmRemoteTransport(
    private val identityProvider: () -> SwarmOwnIdentity,
    private val isBlocked: (peerId: String?, fingerprint: String?) -> Boolean,
    private val peerRelayProvider: (peerId: String) -> String?,
    private val authorizePeer: (card: SwarmPeerCard, relayUrl: String?) -> Boolean,
    private val onConnection: (SwarmConnection) -> Unit,
    private val onStatusChanged: (connected: Boolean, status: String) -> Unit,
    private val io: RelayTransportIo = HttpRelayTransportIo,
) : Closeable {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val ndjsonParser = Json { ignoreUnknownKeys = true }
    private val linksBySid = ConcurrentHashMap<String, RelaySwarmStreamLink>()
    private val reassembler = RemoteReassemblyBuffer()

    @Volatile
    private var running = false
    @Volatile
    private var relayUrl: String = SWARM_DEFAULT_RELAY_URL
    private var subscribeJob: Job? = null
    @Volatile
    private var currentSub: CloseableSubscription? = null
    @Volatile
    private var lastEventId: String = "30s"

    fun currentRelayUrl(): String = relayUrl

    fun start(configuredRelayUrl: String = SWARM_DEFAULT_RELAY_URL) {
        val valid = RemoteTopicDirectory.normalizeRelayUrl(configuredRelayUrl, allowLocalHttp = true)
        if (valid == null) {
            onStatusChanged(false, "URL de relay remota inválida (usa https://)")
            return
        }
        synchronized(lock) {
            if (running && relayUrl == valid) return
            stopInternal()
            relayUrl = valid
            running = true
            lastEventId = "30s"
            val own = identityProvider()
            val topic = RemoteTopicDirectory.inboxTopic(own.peerId, own.card.fingerprint)
            onStatusChanged(false, "Conectando a $valid…")
            subscribeJob = scope.launch { subscribeLoop(valid, topic) }
        }
    }

    fun stop() {
        synchronized(lock) {
            stopInternal()
            onStatusChanged(false, "Apagado")
        }
    }

    private fun stopInternal() {
        running = false
        runCatching { currentSub?.close() }
        currentSub = null
        subscribeJob?.cancel()
        subscribeJob = null
        linksBySid.values.toList().forEach { runCatching { it.close() } }
        linksBySid.clear()
    }

    /** Inicia una sesión saliente cifrada hacia un par MUR remoto conocido. */
    fun connectSync(record: SwarmPeerRecord): SwarmConnection? {
        if (!running) return null
        val own = identityProvider()
        if (record.card.peerId.equals(own.peerId, ignoreCase = true)) return null
        if (isBlocked(record.card.peerId, record.card.fingerprint)) return null

        val targetRelay = RemoteTopicDirectory.normalizeRelayUrl(record.lastRelayUrl, allowLocalHttp = true)
            ?: relayUrl
        val targetTopic = RemoteTopicDirectory.inboxTopic(record.card.peerId, record.card.fingerprint)
        val sid = UUID.randomUUID().toString().replace("-", "").take(16)
        val link = createLink(
            sid = sid,
            peerHostLabel = URI(targetRelay).host ?: targetRelay,
            targetRelay = targetRelay,
            targetTopic = targetTopic,
        )
        return try {
            val conn = SwarmConnection(
                link = link,
                identity = own,
                initiator = true,
            )
            conn.performHandshake { card ->
                if (!card.peerId.equals(record.card.peerId, ignoreCase = true)) {
                    false
                } else {
                    authorizePeer(card, targetRelay)
                }
            }
            onConnection(conn)
            conn
        } catch (e: Exception) {
            Log.d(REMOTE_TAG, "Fallo conexión remota con ${record.publicName}: ${e.message}")
            link.close()
            null
        }
    }

    private fun createLink(
        sid: String,
        peerHostLabel: String?,
        targetRelay: String,
        targetTopic: String,
    ): RelaySwarmStreamLink {
        lateinit var created: RelaySwarmStreamLink
        created = RelaySwarmStreamLink(
            sid = sid,
            remoteHost = peerHostLabel,
            sendFramePackets = { frameBytes, seq ->
                val own = identityProvider()
                val packets = RemotePacketChunker.splitFrame(
                    sid = sid,
                    fromPid = own.peerId,
                    fromFp = own.card.fingerprint,
                    seq = seq,
                    frameBytes = frameBytes,
                )
                packets.forEach { pkt ->
                    io.publish(targetRelay, targetTopic, RemotePacketChunker.encodePacket(pkt))
                }
            },
            onCloseCallback = { closedSid ->
                linksBySid.remove(closedSid, created)
            },
            watchdogScope = scope,
        )
        linksBySid[sid] = created
        return created
    }

    private suspend fun subscribeLoop(baseUrl: String, ownTopic: String) {
        var backoffMs = 2_000L
        while (running && currentCoroutineContext().isActive) {
            try {
                val sub = io.openSubscribeStream(baseUrl, ownTopic, lastEventId)
                currentSub = sub
                backoffMs = 2_000L
                while (running && currentCoroutineContext().isActive) {
                    val line = sub.readLine() ?: break
                    if (line.isBlank()) continue
                    handleStreamLine(baseUrl, line)
                }
                runCatching { sub.close() }
                if (currentSub === sub) currentSub = null
            } catch (e: Exception) {
                if (!running) break
                Log.d(REMOTE_TAG, "Desconexión stream relay: ${e.message}")
                onStatusChanged(false, "Reconectando ($baseUrl)…")
            }
            if (!running) break
            delay(backoffMs)
            backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
        }
    }

    /** Procesa una línea NDJSON del stream remoto (público para pruebas unitarias deterministas). */
    internal fun handleStreamLine(baseUrl: String, line: String) {
        val obj = runCatching { ndjsonParser.decodeFromString<JsonObject>(line) }.getOrNull() ?: return
        val event = obj["event"]?.jsonPrimitive?.content.orEmpty()
        val evId = obj["id"]?.jsonPrimitive?.content
        if (!evId.isNullOrBlank()) lastEventId = evId

        when (event) {
            "open" -> onStatusChanged(true, "Conectado a ${URI(baseUrl).host ?: baseUrl}")
            "message" -> {
                onStatusChanged(true, "Conectado a ${URI(baseUrl).host ?: baseUrl}")
                val body = obj["message"]?.jsonPrimitive?.content ?: return
                val packet = RemotePacketChunker.decodePacket(body) ?: return
                handleInboundPacket(baseUrl, packet)
            }
        }
    }

    internal fun handleInboundPacket(baseUrl: String, packet: RemotePacket) {
        val own = identityProvider()
        if (packet.fromPid.equals(own.peerId, ignoreCase = true)) return
        if (isBlocked(packet.fromPid, packet.fromFp)) return
        val fullFrame = reassembler.push(packet) ?: return

        val existing = linksBySid[packet.sid]
        if (existing != null) {
            existing.deliverInboundFrame(packet.seq, fullFrame)
            return
        }

        val peerRelay = RemoteTopicDirectory.normalizeRelayUrl(
            peerRelayProvider(packet.fromPid) ?: baseUrl,
            allowLocalHttp = true,
        ) ?: baseUrl
        val peerTopic = RemoteTopicDirectory.inboxTopic(packet.fromPid, packet.fromFp)
        val responderLink = createLink(
            sid = packet.sid,
            peerHostLabel = URI(peerRelay).host ?: peerRelay,
            targetRelay = peerRelay,
            targetTopic = peerTopic,
        )
        responderLink.deliverInboundFrame(packet.seq, fullFrame)

        scope.launch {
            var conn: SwarmConnection? = null
            try {
                conn = SwarmConnection(
                    link = responderLink,
                    identity = identityProvider(),
                    initiator = false,
                )
                conn.performHandshake { card ->
                    if (!card.peerId.equals(packet.fromPid, ignoreCase = true)) {
                        false
                    } else {
                        authorizePeer(card, peerRelay)
                    }
                }
                if (!running) {
                    conn.close()
                    return@launch
                }
                onConnection(conn)
            } catch (e: Exception) {
                Log.d(REMOTE_TAG, "Handshake remoto entrante rechazado: ${e.message}")
                if (conn != null) conn.close() else responderLink.close()
            }
        }
    }

    override fun close() {
        stop()
        scope.cancel()
    }
}
