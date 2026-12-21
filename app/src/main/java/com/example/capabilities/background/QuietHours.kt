package com.example.capabilities.background

import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * Horas de silencio (idea portada de nanoMuse): franja en la que MUR no ejecuta
 * rutinas ni molesta. Admite el cruce de medianoche (22:00 → 08:00).
 */
object QuietHours {

    private val FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    /** Interpreta "HH:mm"; devuelve null si viene vacío o mal formado. */
    fun parseTime(raw: String?): LocalTime? {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return null
        return runCatching { LocalTime.parse(clean, FORMAT) }.getOrNull()
    }

    /**
     * true si [now] cae dentro de la franja de silencio.
     *  - Franja normal (inicio <= fin): 22:00–08:00 no, 08:00–22:00 sí.
     *  - Franja que cruza medianoche (inicio > fin): 22:00–06:00 cubre la noche.
     */
    fun isQuiet(now: LocalTime, start: LocalTime, end: LocalTime): Boolean {
        return if (start.isBefore(end) || start == end) {
            !now.isBefore(start) && now.isBefore(end)
        } else {
            !now.isBefore(start) || now.isBefore(end)
        }
    }

    /** Franja formateada para mostrar en la UI. */
    fun describe(start: String, end: String): String = "$start–$end"

    fun format(time: LocalTime): String = time.format(FORMAT)
}

/** Nivel de proactividad del dial (nanoMuse): Off / Low / Default / High. */
object Proactivity {
    const val OFF = "off"
    const val LOW = "low"
    const val DEFAULT = "default"
    const val HIGH = "high"

    val OPTIONS = listOf(OFF to "Silencio total", LOW to "Low", DEFAULT to "Normal", HIGH to "High")

    fun label(value: String): String = OPTIONS.firstOrNull { it.first == value }?.second ?: "Normal"

    /** En Off las rutinas se pausan; el resto se ejecutan con normalidad. */
    fun isPaused(value: String): Boolean = value == OFF
}
