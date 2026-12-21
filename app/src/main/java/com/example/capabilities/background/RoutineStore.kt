package com.example.capabilities.background

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.time.LocalDateTime
import java.util.UUID

/**
 * Rutina de MUR: una instrucción que se repite según una cadencia
 * (`daily 08:00`, `weekdays 07:30`, `weekly mon 09:00`, `monthly 1 09:00`).
 */
@Serializable
data class Routine(
    val id: String,
    val name: String,
    val cadence: String,
    val instruction: String,
    val enabled: Boolean = true,
    val isFeed: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis(),
    val lastRunMs: Long = 0,
    val nextRunMs: Long = 0,
)

/**
 * Persistencia de rutinas en `data/routines.json`.
 *
 * [due] devuelve las rutinas activas cuya próxima ocurrencia ya pasó; el
 * programador (worker o arranque de app) las ejecuta y actualiza [Routine.nextRunMs].
 */
class RoutineStore(private val file: File) {

    constructor(context: Context) : this(
        File(context.filesDir, "data/routines.json").apply { parentFile?.mkdirs() },
    )

    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }

    fun read(): List<Routine> {
        if (!file.exists()) return emptyList()
        return runCatching { json.decodeFromString<List<Routine>>(file.readText()) }.getOrDefault(emptyList())
    }

    fun save(routines: List<Routine>) {
        file.writeText(json.encodeToString(routines))
    }

    fun create(name: String, cadence: String, instruction: String, isFeed: Boolean = false): Result<Routine> {
        val cleanName = name.trim()
        val cleanInstruction = instruction.trim()
        if (cleanName.isBlank()) return Result.failure(IllegalArgumentException("La rutina necesita un nombre."))
        if (cleanInstruction.isBlank()) return Result.failure(IllegalArgumentException("La rutina necesita una instrucción."))
        val parsed = Cadence.parse(cadence.trim())
            ?: return Result.failure(
                IllegalArgumentException("Cadencia no entendida: \"$cadence\". Ejemplos: daily 08:00, weekdays 07:30, weekly mon 09:00, monthly 1 09:00."),
            )
        val now = LocalDateTime.now()
        val routine = Routine(
            id = UUID.randomUUID().toString().take(8),
            name = cleanName,
            cadence = cadence.trim().lowercase(),
            instruction = cleanInstruction,
            isFeed = isFeed,
            nextRunMs = parsed.nextAfter(now).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(),
        )
        save(read() + routine)
        return Result.success(routine)
    }

    fun update(routine: Routine) {
        save(read().map { if (it.id == routine.id) routine else it })
    }

    fun remove(id: String) {
        save(read().filterNot { it.id == id })
    }

    fun findByName(name: String): Routine? {
        val wanted = name.trim().lowercase()
        return read().firstOrNull { it.name.lowercase() == wanted || it.id == wanted }
    }

    /** Rutinas activas vencidas en [now] (con margen para no repetir ocurrencias). */
    fun due(now: LocalDateTime, graceMs: Long = 5 * 60 * 1000L): List<Routine> {
        val nowMs = now.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        return read().filter { it.enabled && it.nextRunMs in 1..nowMs + graceMs }
    }

    /** Próxima ocurrencia tras [now], según su cadencia. */
    fun nextRunFor(routine: Routine, now: LocalDateTime = LocalDateTime.now()): Long {
        val cadence = Cadence.parse(routine.cadence) ?: return 0L
        return cadence.nextAfter(now).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    }
}
