package com.example.capabilities.background

import com.example.capabilities.agent.AgentMailbox
import com.example.capabilities.agent.SubAgentSession
import com.example.capabilities.agent.SubAgentStatus
import com.example.capabilities.context.ContextAwarenessHub
import com.example.capabilities.context.LearnedPlace
import com.example.capabilities.context.PlaceVisit
import com.example.capabilities.memory.MemoryDocKind
import com.example.data.MurLocalStore
import com.example.domain.LearningCategory
import com.example.domain.MoodState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Serializable
enum class SleepPhase(val labelEs: String) {
    AWAKE("Despierta"),
    WINDING_DOWN("Preparándose para dormir"),
    SLEEPING("Durmiendo"),
    CONSOLIDATING("Consolidando memoria y rutinas"),
}

@Serializable
data class SleepState(
    val phase: SleepPhase = SleepPhase.AWAKE,
    val lastSleepDate: String = "",
    val lastSleepAtMs: Long = 0L,
    val lastReflection: String = "",
    val learnedPatternsCount: Int = 0,
    val restoredEnergyDelta: Float = 0f,
    val cycleCount: Int = 0,
    val lastPlaceSummary: String = "",
)

data class SleepConsolidationResult(
    val state: SleepState,
    val updatedMood: MoodState,
    val reflection: String,
    val patternsLearned: List<String>,
)

/**
 * Gestor de rutinas de "sueño" y consolidación nocturna de MUR:
 *  - Cruza fecha, año, día, lugares visitados (GPS real), memorias, tareas,
 *    sesiones del enjambre de sub-agentes y buzón.
 *  - Consolida patrones recurrentes en `USER.md`, `MEMORY.md` y rasgos aprendidos.
 *  - Restaura energía y baja tensión en [MoodState] tras dormir.
 *  - Guarda estado atómicamente en `filesDir/data/sleep_state.json`.
 */
class SleepRoutineManager(
    private val storageDir: File,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }
    private val stateFile = File(storageDir.apply { mkdirs() }, "sleep_state.json")
    private val lock = Any()

    private val _state = MutableStateFlow(loadState())
    val state: StateFlow<SleepState> = _state.asStateFlow()

    fun shouldAutoSleep(
        quietStartRaw: String,
        quietEndRaw: String,
        now: LocalDateTime = LocalDateTime.now(),
    ): Boolean {
        val start = QuietHours.parseTime(quietStartRaw) ?: return false
        val end = QuietHours.parseTime(quietEndRaw) ?: return false
        val inQuiet = QuietHours.isQuiet(now.toLocalTime(), start, end)
        if (!inQuiet) return false
        val today = now.toLocalDate().toString()
        return _state.value.lastSleepDate != today
    }

    fun isWindingDown(
        quietStartRaw: String,
        now: LocalTime = LocalTime.now(),
    ): Boolean {
        val start = QuietHours.parseTime(quietStartRaw) ?: return false
        val windStart = start.minusMinutes(45)
        return QuietHours.isQuiet(now, windStart, start)
    }

    suspend fun maybeRunAutoSleep(
        store: MurLocalStore,
        contextHub: ContextAwarenessHub,
        quietStartRaw: String,
        quietEndRaw: String,
        sessions: List<SubAgentSession> = emptyList(),
        mailbox: AgentMailbox? = null,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        storageCompactor: (() -> com.example.capabilities.memory.CompactionResult?)? = null,
    ): SleepConsolidationResult? {
        val now = LocalDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zoneId)
        if (!shouldAutoSleep(quietStartRaw, quietEndRaw, now)) {
            if (_state.value.phase != SleepPhase.CONSOLIDATING && isWindingDown(quietStartRaw, now.toLocalTime())) {
                updateState { it.copy(phase = SleepPhase.WINDING_DOWN) }
            }
            return null
        }
        return runSleepConsolidation(
            store = store,
            contextHub = contextHub,
            sessions = sessions,
            mailbox = mailbox,
            nowMs = nowMs,
            zoneId = zoneId,
            storageCompactor = storageCompactor,
        )
    }

    suspend fun runSleepConsolidation(
        store: MurLocalStore,
        contextHub: ContextAwarenessHub,
        sessions: List<SubAgentSession> = emptyList(),
        mailbox: AgentMailbox? = null,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        optionalReflector: (suspend (digestPrompt: String) -> String?)? = null,
        storageCompactor: (() -> com.example.capabilities.memory.CompactionResult?)? = null,
    ): SleepConsolidationResult {
        val now = LocalDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zoneId)
        val dateIso = now.toLocalDate().toString()
        val fullDate = now.format(FULL_DATE_FMT)
        updateState { it.copy(phase = SleepPhase.CONSOLIDATING) }

        val places = contextHub.places.value
        val visits = contextHub.visits.value
        val memories = runCatching { store.readMemoryLines(16) }.getOrDefault(emptyList())
        val pendingTasks = runCatching { store.readTasks().filter { it.status != "done" } }.getOrDefault(emptyList())
        val completedSessions = sessions.filter { it.status == SubAgentStatus.COMPLETED }
        val failedOrLiveSessions = sessions.filter { it.status == SubAgentStatus.FAILED || it.status.isLive }
        val currentMood = runCatching { store.readMoodState() }.getOrDefault(MoodState())
        val unreadReports = mailbox?.unreadReportsForMur()?.size ?: 0

        val patterns = deriveRecurringPatterns(places, visits, completedSessions, now)
        patterns.forEach { pattern ->
            runCatching {
                store.upsertLearnedTrait(
                    category = LearningCategory.HABIT,
                    subject = "Rutina consolidada",
                    detail = pattern,
                    confidence = 0.84f,
                )
            }
            runCatching { store.memoryDocs.appendBullet(MemoryDocKind.USER, pattern) }
        }

        val compaction = if (storageCompactor != null) {
            runCatching { storageCompactor() }.getOrNull()
        } else null

        val currentPlaceSnap = contextHub.snapshot.value
        val placeSummary = if (places.isNotEmpty()) {
            places.take(3).joinToString(", ") { "${it.label} (${it.visitCount}x)" }
        } else {
            currentPlaceSnap.shortPlaceLabel()
        }

        val digestPrompt = buildString {
            appendLine("Cierre nocturno de MUR — $fullDate (año ${now.year}).")
            appendLine("Lugar actual: ${currentPlaceSnap.shortPlaceLabel()} · Lugares frecuentes: $placeSummary")
            appendLine("Visitas registradas: ${visits.size} · Tareas pendientes: ${pendingTasks.size}")
            appendLine("Sub-agentes completados: ${completedSessions.size} · Activos/con fallo: ${failedOrLiveSessions.size} · Avisos buzón sin leer: $unreadReports")
            if (patterns.isNotEmpty()) {
                appendLine("Patrones detectados: ${patterns.joinToString(" | ")}")
            }
            if (memories.isNotEmpty()) {
                appendLine("Recuerdos recientes: ${memories.takeLast(5).joinToString(" ; ")}")
            }
            if (compaction != null && compaction.bytesFreed > 0L) {
                appendLine("Mantenimiento: ${compaction.summaryText}")
            }
        }

        val llmReflection = if (optionalReflector != null) {
            runCatching { optionalReflector(digestPrompt)?.trim()?.take(360) }.getOrNull()
        } else null

        val baseReflection = llmReflection?.takeIf { it.isNotBlank() } ?: buildDeterministicReflection(
            dateLabel = fullDate,
            placeSummary = placeSummary,
            pendingCount = pendingTasks.size,
            completedAgents = completedSessions.size,
            liveOrFailedAgents = failedOrLiveSessions.size,
            patterns = patterns,
        )
        val reflection = if (compaction != null && (compaction.bytesFreed > 0L || compaction.tasksArchivedCount > 0 || compaction.mailboxMessagesPruned > 0)) {
            "$baseReflection ${compaction.summaryText}".take(420)
        } else {
            baseReflection
        }

        runCatching {
            store.memoryDocs.appendBullet(
                MemoryDocKind.MEMORY,
                "Sueño $dateIso (año ${now.year}): $reflection",
            )
        }

        val restoredEnergy = (0.90f - currentMood.energia).coerceAtLeast(0f).coerceAtMost(0.45f)
        val updatedMood = currentMood.copy(
            energia = (currentMood.energia + restoredEnergy).coerceIn(0.65f, 1.0f),
            tension = (currentMood.tension * 0.45f).coerceIn(0.02f, 0.40f),
            valencia = (currentMood.valencia + 0.08f).coerceIn(-1f, 1f),
            emocion = if (currentMood.tension > 0.4f) "neutral" else currentMood.emocion,
            motivo = "Descanso nocturno y consolidación de memoria ($dateIso)",
            horaLocal = now.hour,
            ultimaVezMillis = nowMs,
        )
        runCatching { store.saveMoodState(updatedMood) }

        val finalState = updateState {
            it.copy(
                phase = SleepPhase.SLEEPING,
                lastSleepDate = dateIso,
                lastSleepAtMs = nowMs,
                lastReflection = reflection,
                learnedPatternsCount = it.learnedPatternsCount + patterns.size,
                restoredEnergyDelta = restoredEnergy,
                cycleCount = it.cycleCount + 1,
                lastPlaceSummary = placeSummary,
            )
        }

        // Volver a estado despierto tras completar el ciclo manual/inmediato cuando es de día
        val finalAdjusted = if (now.hour in 7..20) {
            updateState { it.copy(phase = SleepPhase.AWAKE) }
        } else {
            finalState
        }

        return SleepConsolidationResult(
            state = finalAdjusted,
            updatedMood = updatedMood,
            reflection = reflection,
            patternsLearned = patterns,
        )
    }

    fun markAwake() {
        if (_state.value.phase != SleepPhase.AWAKE) {
            updateState { it.copy(phase = SleepPhase.AWAKE) }
        }
    }

    fun formatForPrompt(now: LocalDateTime = LocalDateTime.now()): String {
        val st = _state.value
        val today = now.toLocalDate().toString()
        val sleptToday = st.lastSleepDate == today
        return buildString {
            append("- Fase actual: ${st.phase.labelEs}")
            if (st.lastSleepDate.isNotBlank()) {
                append(" · Último sueño: ${st.lastSleepDate}${if (sleptToday) " (hoy)" else ""}")
            }
            if (st.lastReflection.isNotBlank()) {
                append("\n- Reflexión más reciente: ${st.lastReflection.take(220)}")
            }
        }
    }

    private fun deriveRecurringPatterns(
        places: List<LearnedPlace>,
        visits: List<PlaceVisit>,
        completedSessions: List<SubAgentSession>,
        now: LocalDateTime,
    ): List<String> {
        val out = mutableListOf<String>()
        places.filter { it.visitCount >= 2 }.take(2).forEach { place ->
            val avgHour = if (place.typicalHours.isNotEmpty()) {
                place.typicalHours.average().toInt()
            } else now.hour
            out += "Suele estar en \"${place.label}\" alrededor de las ${avgHour}:00 (${place.visitCount} visitas registradas)."
        }
        val dayGroup = visits.groupBy { it.dayOfWeek to it.placeLabel }
            .maxByOrNull { it.value.size }
        if (dayGroup != null && dayGroup.value.size >= 2) {
            out += "Los ${dayGroup.key.first} suele frecuentar \"${dayGroup.key.second}\"."
        }
        if (completedSessions.isNotEmpty()) {
            val topRole = completedSessions.groupBy { it.role.labelEs }.maxByOrNull { it.value.size }?.key
            if (!topRole.isNullOrBlank()) {
                out += "Actividad reciente destacada del equipo: ${completedSessions.size} tarea(s) completadas (principalmente $topRole)."
            }
        }
        return out.distinct().take(4)
    }

    private fun buildDeterministicReflection(
        dateLabel: String,
        placeSummary: String,
        pendingCount: Int,
        completedAgents: Int,
        liveOrFailedAgents: Int,
        patterns: List<String>,
    ): String {
        val parts = mutableListOf<String>()
        parts += "Cierre del $dateLabel."
        if (placeSummary.isNotBlank()) parts += "Estuvo por $placeSummary."
        if (patterns.isNotEmpty()) parts += "Consolidé ${patterns.size} patrón(es) de rutina."
        if (completedAgents > 0 || liveOrFailedAgents > 0) {
            parts += "Equipo: $completedAgents completados, $liveOrFailedAgents pendientes/en revisión."
        }
        if (pendingCount > 0) {
            parts += "Quedan $pendingCount tarea(s) abiertas para mañana."
        } else {
            parts += "Sin tareas pendientes abiertas."
        }
        return parts.joinToString(" ").take(360)
    }

    private fun updateState(transform: (SleepState) -> SleepState): SleepState = synchronized(lock) {
        val next = transform(_state.value)
        _state.value = next
        persistState(next)
        next
    }

    private fun loadState(): SleepState {
        if (!stateFile.exists()) return SleepState()
        return runCatching {
            json.decodeFromString<SleepState>(stateFile.readText())
        }.getOrDefault(SleepState())
    }

    private fun persistState(state: SleepState) {
        runCatching {
            val payload = json.encodeToString(state)
            val tmp = File(stateFile.parentFile, "${stateFile.name}.tmp")
            tmp.writeText(payload)
            if (!tmp.renameTo(stateFile)) {
                stateFile.writeText(payload)
                tmp.delete()
            }
        }
    }

    companion object {
        private val FULL_DATE_FMT = DateTimeFormatter.ofPattern("EEEE d 'de' MMMM 'de' yyyy", Locale.forLanguageTag("es-ES"))
    }
}
