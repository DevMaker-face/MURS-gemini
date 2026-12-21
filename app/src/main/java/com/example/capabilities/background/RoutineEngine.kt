package com.example.capabilities.background

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.example.R
import com.example.capabilities.agent.HeadlessBrain
import com.example.capabilities.config.MurConfigStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * Motor de rutinas (Fase 3.6): coordina store, outbox durable, scheduling y
 * ejecución. Es un singleton porque el [RoutineWorker] (proceso de WorkManager)
 * y el ViewModel comparten la misma instancia.
 *
 * La ejecución real la hace [executor], que instala el ViewModel cuando la app
 * está viva: sin executor, las entregas quedan [pending] en el outbox y se
 * reintentan al abrir la app (semántica at-least-once de nanoMuse).
 */
class RoutineEngine private constructor(private val context: Context) {

    val store = RoutineStore(context)
    val outbox = DeliveryOutbox(context)

    /**
     * Ejecuta la instrucción de la rutina y devuelve el resultado. Lo instala la
     * UI cuando la app está viva (con navegador, voz y poses disponibles); si no
     * hay nadie, se usa el [HeadlessBrain] y las rutinas siguen funcionando.
     */
    var executor: (suspend (Routine) -> String)? = null

    private val headlessExecutor: suspend (Routine) -> String = { routine ->
        HeadlessBrain.get(context).runRoutine(routine)
    }

    private fun currentExecutor(): suspend (Routine) -> String = executor ?: headlessExecutor

    /** Aviso al usuario (notificación / voz). Lo instala la UI. */
    var notifier: ((Routine, String) -> Unit)? = null

    private val _routines = MutableStateFlow<List<Routine>>(emptyList())
    val routines: StateFlow<List<Routine>> = _routines.asStateFlow()

    private val _pending = MutableStateFlow<List<Delivery>>(emptyList())
    val pending: StateFlow<List<Delivery>> = _pending.asStateFlow()

    /** Arranque: carga, siembra el feed diario, reprograma y reintenta lo pendiente. */
    suspend fun start() {
        _routines.value = store.read()
        _pending.value = outbox.undelivered()
        seedDailyFeedIfEmpty()
        RoutineScheduler.rescheduleAll(context, store)
        replayUndelivered()
        _routines.value = store.read()
        _pending.value = outbox.undelivered()
    }

    suspend fun create(name: String, cadence: String, instruction: String, isFeed: Boolean = false): Result<Routine> {
        val result = store.create(name, cadence, instruction, isFeed)
        result.getOrNull()?.let { RoutineScheduler.schedule(context, it) }
        _routines.value = store.read()
        return result
    }

    suspend fun remove(id: String) {
        store.remove(id)
        RoutineScheduler.cancel(context, id)
        _routines.value = store.read()
    }

    suspend fun setEnabled(id: String, enabled: Boolean) {
        val routine = store.read().firstOrNull { it.id == id } ?: return
        store.update(routine.copy(enabled = enabled))
        if (enabled) {
            RoutineScheduler.schedule(context, routine.copy(nextRunMs = store.nextRunFor(routine)))
        } else {
            RoutineScheduler.cancel(context, id)
        }
        _routines.value = store.read()
    }

    /** Ejecuta ahora las rutinas vencidas (lo llama el worker o la app al abrir). */
    suspend fun runDueNow(): List<Routine> {
        val due = store.due(LocalDateTime.now())
        due.forEach { handle(it) }
        _routines.value = store.read()
        _pending.value = outbox.undelivered()
        return due
    }

    private suspend fun handle(routine: Routine) {
        val scheduledFor = routine.nextRunMs
        val delivery = outbox.ensurePending(routine.id, scheduledFor)
        outbox.markAttempt(delivery.id)

        // Horas de silencio o dial en Off: no se ejecuta ni molesta. La entrega
        // queda registrada como suprimida (no se reintenta) y la rutina se
        // re-programa a su siguiente ocurrencia.
        val suppression = currentSuppression()
        if (suppression != null) {
            outbox.markSuppressed(delivery.id)
            val advanced = routine.copy(nextRunMs = store.nextRunFor(routine))
            store.update(advanced)
            RoutineScheduler.schedule(context, advanced)
            return
        }

        val reply = runCatching { currentExecutor()(routine) }.getOrNull().orEmpty()
        val advanced = routine.copy(
            lastRunMs = System.currentTimeMillis(),
            nextRunMs = store.nextRunFor(routine),
        )
        store.update(advanced)
        outbox.markDelivered(delivery.id)
        RoutineScheduler.schedule(context, advanced)
        notifyUser(routine, reply)
    }

    /** Motivo por el que ahora mismo no debe ejecutarse nada, o null si puede. */
    private suspend fun currentSuppression(): String? {
        val cfg = MurConfigStore(context).current()
        if (Proactivity.isPaused(cfg.proactiveLevel)) return "proactividad en Off"
        val start = QuietHours.parseTime(cfg.quietHoursStart) ?: return null
        val end = QuietHours.parseTime(cfg.quietHoursEnd) ?: return null
        val now = LocalTime.now()
        return if (QuietHours.isQuiet(now, start, end)) {
            "horas de silencio ${QuietHours.format(start)}–${QuietHours.format(end)}"
        } else {
            null
        }
    }

    /** Avisa por el gancho de la UI o, si no hay, por notificación directa. */
    private fun notifyUser(routine: Routine, reply: String) {
        val hook = notifier
        if (hook != null) {
            hook(routine, reply)
            return
        }
        postFallbackNotification(routine.name, reply)
    }

    private fun postFallbackNotification(title: String, body: String) {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val systemManager = context.getSystemService(NotificationManager::class.java)
            systemManager.createNotificationChannel(
                NotificationChannel(CHANNEL_ROUTINES, "Rutinas de MUR", NotificationManager.IMPORTANCE_DEFAULT),
            )
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_ROUTINES)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body.take(160))
            .setStyle(NotificationCompat.BigTextStyle().bigText(body.take(600)))
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(System.currentTimeMillis().toInt(), notification) }
    }

    /** Reintenta una vez las entregas pendientes escritas antes de encoluar. */
    private suspend fun replayUndelivered() {
        val exec = executor ?: return
        val routinesById = store.read().associateBy { it.id }
        outbox.undelivered().forEach { delivery ->
            val routine = routinesById[delivery.routineId]?.takeIf { it.enabled } ?: return@forEach
            val reply = runCatching { exec(routine) }.getOrNull().orEmpty()
            val advanced = routine.copy(
                lastRunMs = System.currentTimeMillis(),
                nextRunMs = store.nextRunFor(routine),
            )
            store.update(advanced)
            outbox.markDelivered(delivery.id)
            RoutineScheduler.schedule(context, advanced)
            notifier?.invoke(routine, reply)
        }
    }

    /** Primera ejecución: siembra el brief diario (Fase 3.7) cuando no hay rutinas. */
    private fun seedDailyFeedIfEmpty() {
        if (store.read().isNotEmpty()) return
        store.create(
            name = "Brief diario",
            cadence = "daily 08:00",
            instruction = FEED_INSTRUCTION,
            isFeed = true,
        )
    }

    companion object {
        /** Mismo canal de notificaciones que usa la UI. */
        const val CHANNEL_ROUTINES = "mur_routines"

        const val FEED_INSTRUCTION =
            "Prepara el brief de hoy sin usar herramientas: pendientes y tareas, ánimo, " +
                "recordatorios y cualquier acuerdo reciente. Cita de dónde sale cada dato " +
                "(tareas, memoria o USER.md) y sé breve."

        @Volatile
        private var instance: RoutineEngine? = null

        fun get(context: Context): RoutineEngine = instance ?: synchronized(this) {
            instance ?: RoutineEngine(context.applicationContext).also { instance = it }
        }
    }
}
