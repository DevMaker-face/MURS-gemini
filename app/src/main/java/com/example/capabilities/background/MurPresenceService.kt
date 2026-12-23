package com.example.capabilities.background

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.capabilities.config.MurConfigStore
import com.example.capabilities.sensors.MurSensorHub
import com.example.capabilities.sensors.SensorPowerMode
import com.example.capabilities.sensors.SensorReactionEngine
import com.example.capabilities.sensors.StudioAwarenessFormatter
import com.example.capabilities.swarm.SwarmHub
import com.example.data.MurLocalStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.LocalTime

/**
 * Servicio en primer plano de muy bajo consumo que mantiene a MUR presente en segundo plano:
 *  - Activa el perfil [SensorPowerMode.BACKGROUND_LOW_POWER] (acelerómetro con batching,
 *    sin giroscopio ni LED cardíaco).
 *  - Reacciona a sacudidas fuertes según su estado de ánimo, respetando horas de silencio.
 *  - Comprueba rutinas vencidas de forma pausada (sin bucles agresivos).
 *  - Cumple Android 14+/15+ (tipo `dataSync` y cierre limpio en [onTimeout] cayendo a WorkManager).
 */
class MurPresenceService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var collectorJob: Job? = null
    private var tickJob: Job? = null
    private var swarmKeepAliveJob: Job? = null
    private var lastShakeNotifAtMs = 0L
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var networkReconnectJob: Job? = null
    @Volatile
    private var swarmKeepAliveRequested = false
    @Volatile
    private var lastNotifStatus: String = ""

    private lateinit var sensorHub: MurSensorHub
    private lateinit var configStore: MurConfigStore
    private lateinit var localStore: MurLocalStore

    override fun onCreate() {
        super.onCreate()
        sensorHub = MurSensorHub.get(this)
        configStore = MurConfigStore(this)
        localStore = MurLocalStore(this)
        ensureChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            scope.launch {
                configStore.update { it.copy(backgroundPresenceEnabled = false) }
                sensorHub.setBackgroundPresenceFlag(false)
            }
            stopPresence()
            return START_NOT_STICKY
        }

        val hub = SwarmHub.activeInstance
        val swarmFlag = intent?.getBooleanExtra(EXTRA_SWARM_KEEPALIVE, false) == true ||
            hub?.isSwarmDesiredOrRunning == true
        swarmKeepAliveRequested = swarmFlag

        val statusText = buildNotificationStatus(hub)
        lastNotifStatus = statusText
        val notification = buildOngoingNotification(contentText = statusText)
        runCatching {
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
        }.onFailure { err ->
            Log.e(TAG, "No se pudo iniciar MurPresenceService en primer plano", err)
            stopSelf()
            return START_NOT_STICKY
        }

        _running.value = true
        if (swarmFlag) {
            acquireSwarmLocks()
        } else {
            releaseSwarmLocks()
        }
        scope.launch {
            val cfg = runCatching { configStore.current() }.getOrNull()
            if (cfg != null && cfg.backgroundPresenceEnabled && cfg.sensorsEnabled) {
                sensorHub.setBackgroundPresenceFlag(true)
                sensorHub.setPowerMode(SensorPowerMode.BACKGROUND_LOW_POWER)
            } else {
                sensorHub.setBackgroundPresenceFlag(cfg?.backgroundPresenceEnabled == true)
            }
            if (cfg?.swarmEnabled == true) {
                swarmKeepAliveRequested = true
                acquireSwarmLocks()
                val liveHub = SwarmHub.get(this@MurPresenceService)
                runCatching { liveHub.applyConfig(cfg) }
                runCatching { liveHub.ensureAlive() }
                if (!liveHub.isSwarmDesiredOrRunning) {
                    runCatching { liveHub.start() }
                }
            } else if (swarmFlag) {
                swarmKeepAliveRequested = true
                acquireSwarmLocks()
                SwarmHub.activeInstance?.ensureAlive()
            } else {
                swarmKeepAliveRequested = false
                releaseSwarmLocks()
            }
            updateOngoingNotification()
        }
        startWorkers()
        return START_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15+: dataSync tiene límite diario acumulado. Reprogramamos WorkManager y cerramos limpio.
        Log.w(TAG, "MurPresenceService recibió onTimeout (fgsType=$fgsType)")
        scope.launch {
            runCatching { RoutineScheduler.rescheduleAll(this@MurPresenceService, RoutineEngine.get(this@MurPresenceService).store) }
        }
        stopPresence()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        _running.value = false
        collectorJob?.cancel()
        tickJob?.cancel()
        swarmKeepAliveJob?.cancel()
        networkReconnectJob?.cancel()
        releaseSwarmLocks()
        scope.cancel()
        if (sensorHub.snapshot.value.isBackground) {
            sensorHub.setPowerMode(SensorPowerMode.OFF)
        }
        super.onDestroy()
    }

    private fun startWorkers() {
        if (collectorJob?.isActive != true) {
            collectorJob = scope.launch {
                sensorHub.shakes.collect { event ->
                    val cfg = configStore.current()
                    val currentMood = localStore.readMoodState()
                    val reaction = SensorReactionEngine.applyShakeReaction(
                        mood = currentMood,
                        event = event,
                        isBackground = true,
                        nowMillis = event.timestampMs,
                    )
                    sensorHub.recordReaction(reaction.spokenLine)
                    localStore.saveMoodState(reaction.updatedMood)

                    val start = QuietHours.parseTime(cfg.quietHoursStart)
                    val end = QuietHours.parseTime(cfg.quietHoursEnd)
                    val isQuiet = start != null && end != null && QuietHours.isQuiet(LocalTime.now(), start, end)

                    if (SensorReactionEngine.shouldNotifyBackgroundShake(
                            intensity = event.intensity,
                            isQuiet = isQuiet,
                            proactiveLevel = cfg.proactiveLevel,
                            lastNotifAtMs = lastShakeNotifAtMs,
                            nowMs = event.timestampMs,
                        )
                    ) {
                        lastShakeNotifAtMs = event.timestampMs
                        postShakeNotification(reaction.spokenLine)
                    }
                    updateOngoingNotification()
                }
            }
        }

        if (tickJob?.isActive != true) {
            tickJob = scope.launch {
                val sleepManager = SleepRoutineManager(java.io.File(filesDir, "data"))
                val contextHub = com.example.capabilities.context.ContextAwarenessHub(this@MurPresenceService)
                val mailbox = com.example.capabilities.agent.AgentMailbox(java.io.File(filesDir, "data"))
                val storageEngine = com.example.capabilities.memory.StorageCompactionEngine(
                    filesDir = filesDir,
                    cacheDir = cacheDir,
                    store = localStore,
                    context = this@MurPresenceService,
                )
                while (isActive) {
                    delay(MAINTENANCE_INTERVAL_MS)
                    runCatching { RoutineEngine.get(this@MurPresenceService).runDueNow() }
                    runCatching {
                        val cfg = configStore.current()
                        sleepManager.maybeRunAutoSleep(
                            store = localStore,
                            contextHub = contextHub,
                            quietStartRaw = cfg.quietHoursStart,
                            quietEndRaw = cfg.quietHoursEnd,
                            mailbox = mailbox,
                            storageCompactor = {
                                storageEngine.compact(
                                    mode = com.example.capabilities.memory.CompactionMode.COMPACT_SUMMARIZE,
                                    mailbox = mailbox,
                                )
                            },
                        )
                    }
                    updateOngoingNotification()
                }
            }
        }
        if (swarmKeepAliveJob?.isActive != true) {
            swarmKeepAliveJob = scope.launch {
                var nextDelayMs = SWARM_KEEPALIVE_INTERVAL_MS
                while (isActive) {
                    delay(nextDelayMs)
                    val cfg = runCatching { configStore.current() }.getOrNull()
                    val activeHub = SwarmHub.activeInstance
                    val shouldKeepSwarm = cfg?.swarmEnabled == true ||
                        activeHub?.isSwarmDesiredOrRunning == true ||
                        swarmKeepAliveRequested
                    val onlinePeers = activeHub?.state?.value?.onlineCount ?: 0
                    val devState = com.example.capabilities.config.DeviceResourceProbe.sample(
                        context = this@MurPresenceService,
                        swarmOnlinePeers = onlinePeers,
                        swarmDesiredOrRunning = shouldKeepSwarm,
                    )
                    val policy = com.example.capabilities.config.ResourcePolicyEngine.computePolicy(
                        configuredProfile = com.example.capabilities.config.PowerProfile.fromId(cfg?.powerProfile),
                        deviceState = devState,
                        appInForeground = false,
                        stageOccluded = true,
                        isAnimatingActive = false,
                    )
                    nextDelayMs = policy.keepaliveIntervalMs
                    sensorHub.setEcoMode(policy.sensorEcoMode, policy.accelerometerUiThrottleMs)
                    if (shouldKeepSwarm) {
                        val hub = if (cfg?.swarmEnabled == true) {
                            SwarmHub.get(this@MurPresenceService).also {
                                if (!it.isSwarmDesiredOrRunning) runCatching { it.applyConfig(cfg) }
                            }
                        } else {
                            activeHub
                        }
                        hub?.setLowPowerMode(policy.swarmBtScanLowPower)
                        if (policy.holdSwarmLocks) {
                            acquireSwarmLocks()
                        } else {
                            releaseSwarmLocks()
                        }
                        runCatching {
                            if (hub != null && !hub.isSwarmDesiredOrRunning && cfg?.swarmEnabled == true) {
                                hub.start()
                            } else {
                                hub?.ensureAlive()
                            }
                        }
                    } else {
                        releaseSwarmLocks()
                    }
                    updateOngoingNotification()
                }
            }
        }
    }

    private fun acquireSwarmLocks() {
        runCatching {
            val existing = wakeLock
            if (existing == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mur:swarm_presence")?.apply {
                    setReferenceCounted(false)
                }
            }
            wakeLock?.let { lock ->
                lock.acquire(WAKELOCK_TIMEOUT_MS)
            }
        }
        runCatching {
            if (wifiLock == null) {
                val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wifi?.createWifiLock(mode, "mur:swarm_wifi")?.apply {
                    setReferenceCounted(false)
                }
            }
            wifiLock?.let { lock ->
                if (!lock.isHeld) lock.acquire()
            }
        }
        registerNetworkCallbackIfNeeded()
    }

    private fun registerNetworkCallbackIfNeeded() {
        if (networkCallback != null) return
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    scheduleNetworkReconnect()
                }

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                        scheduleNetworkReconnect()
                    }
                }
            }
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(request, cb)
            networkCallback = cb
        }
    }

    private fun unregisterNetworkCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        networkReconnectJob?.cancel()
        networkReconnectJob = null
        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.unregisterNetworkCallback(cb)
        }
    }

    private fun scheduleNetworkReconnect() {
        if (!swarmKeepAliveRequested) return
        networkReconnectJob?.cancel()
        networkReconnectJob = scope.launch {
            delay(NETWORK_RECONNECT_DEBOUNCE_MS)
            val hub = SwarmHub.activeInstance ?: return@launch
            if (hub.isSwarmDesiredOrRunning) {
                runCatching { hub.onNetworkChanged() }
                updateOngoingNotification()
            }
        }
    }

    private fun releaseSwarmLocks() {
        unregisterNetworkCallback()
        runCatching {
            wakeLock?.let { lock -> if (lock.isHeld) lock.release() }
        }
        wakeLock = null
        runCatching {
            wifiLock?.let { lock -> if (lock.isHeld) lock.release() }
        }
        wifiLock = null
    }

    private fun buildNotificationStatus(hub: SwarmHub?): String {
        val swarmLine = if (swarmKeepAliveRequested || hub?.isSwarmDesiredOrRunning == true) {
            hub?.compactNotificationStatus() ?: "Enjambre activo en segundo plano"
        } else {
            null
        }
        val sensorLine = StudioAwarenessFormatter.describeCompactStatus(sensorHub.snapshot.value)
        return if (swarmLine != null) swarmLine else sensorLine
    }

    private fun stopPresence() {
        _running.value = false
        swarmKeepAliveRequested = false
        releaseSwarmLocks()
        if (sensorHub.snapshot.value.isBackground) {
            sensorHub.setPowerMode(SensorPowerMode.OFF)
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun updateOngoingNotification() {
        val manager = NotificationManagerCompat.from(this)
        if (!manager.areNotificationsEnabled()) return
        val status = buildNotificationStatus(SwarmHub.activeInstance)
        if (status == lastNotifStatus) return
        lastNotifStatus = status
        runCatching { manager.notify(NOTIFICATION_ID, buildOngoingNotification(status)) }
    }

    private fun buildOngoingNotification(contentText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = Intent(this, MurPresenceService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPi = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_PRESENCE)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.presence_notif_title))
            .setContentText(contentText)
            .setContentIntent(openPi)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, getString(R.string.presence_notif_pause), stopPi)
            .build()
    }

    private fun postShakeNotification(line: String) {
        val manager = NotificationManagerCompat.from(this)
        if (!manager.areNotificationsEnabled()) return
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPi = PendingIntent.getActivity(
            this,
            2,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_SENSATION)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.presence_shake_notif_title))
            .setContentText(line)
            .setStyle(NotificationCompat.BigTextStyle().bigText(line))
            .setContentIntent(openPi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        runCatching { manager.notify(SHAKE_NOTIFICATION_ID, notification) }
    }

    private fun ensureChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val systemManager = getSystemService(NotificationManager::class.java) ?: return
        systemManager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_PRESENCE,
                getString(R.string.presence_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setShowBadge(false)
                description = getString(R.string.presence_channel_desc)
            },
        )
        systemManager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_SENSATION,
                getString(R.string.presence_sensation_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = getString(R.string.presence_sensation_channel_desc)
            },
        )
    }

    companion object {
        private const val TAG = "MurPresenceService"
        const val CHANNEL_PRESENCE = "mur_background_presence"
        const val CHANNEL_SENSATION = "mur_studio_sensations"
        const val NOTIFICATION_ID = 4102
        const val SHAKE_NOTIFICATION_ID = 4103
        const val ACTION_STOP = "com.example.action.STOP_MUR_PRESENCE"
        const val EXTRA_SWARM_KEEPALIVE = "com.example.extra.SWARM_KEEPALIVE"
        private const val MAINTENANCE_INTERVAL_MS = 15L * 60L * 1000L
        private const val SWARM_KEEPALIVE_INTERVAL_MS = 45L * 1000L
        private const val NETWORK_RECONNECT_DEBOUNCE_MS = 2_000L
        private const val WAKELOCK_TIMEOUT_MS = 10L * 60L * 1000L

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running.asStateFlow()

        fun start(context: Context, swarmKeepAlive: Boolean = false) {
            val intent = Intent(context, MurPresenceService::class.java).apply {
                putExtra(EXTRA_SWARM_KEEPALIVE, swarmKeepAlive)
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }.onFailure { err ->
                Log.e(TAG, "Fallo startForegroundService(swarmKeepAlive=$swarmKeepAlive)", err)
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, MurPresenceService::class.java))
            }
        }
    }
}
