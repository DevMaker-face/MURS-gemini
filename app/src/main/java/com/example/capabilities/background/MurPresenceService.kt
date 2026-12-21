package com.example.capabilities.background

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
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
    private var lastShakeNotifAtMs = 0L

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

        val notification = buildOngoingNotification(
            contentText = StudioAwarenessFormatter.describeCompactStatus(sensorHub.snapshot.value),
        )
        runCatching {
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
        }.onFailure {
            stopSelf()
            return START_NOT_STICKY
        }

        _running.value = true
        sensorHub.setBackgroundPresenceFlag(true)
        sensorHub.setPowerMode(SensorPowerMode.BACKGROUND_LOW_POWER)
        startWorkers()
        return START_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15+: dataSync tiene límite diario acumulado. Reprogramamos WorkManager y cerramos limpio.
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
                        )
                    }
                    updateOngoingNotification()
                }
            }
        }
    }

    private fun stopPresence() {
        _running.value = false
        if (sensorHub.snapshot.value.isBackground) {
            sensorHub.setPowerMode(SensorPowerMode.OFF)
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun updateOngoingNotification() {
        val manager = NotificationManagerCompat.from(this)
        if (!manager.areNotificationsEnabled()) return
        val status = StudioAwarenessFormatter.describeCompactStatus(sensorHub.snapshot.value)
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
        const val CHANNEL_PRESENCE = "mur_background_presence"
        const val CHANNEL_SENSATION = "mur_studio_sensations"
        const val NOTIFICATION_ID = 4102
        const val SHAKE_NOTIFICATION_ID = 4103
        const val ACTION_STOP = "com.example.action.STOP_MUR_PRESENCE"
        private const val MAINTENANCE_INTERVAL_MS = 15L * 60L * 1000L

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running.asStateFlow()

        fun start(context: Context) {
            val intent = Intent(context, MurPresenceService::class.java)
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, MurPresenceService::class.java))
            }
        }
    }
}
