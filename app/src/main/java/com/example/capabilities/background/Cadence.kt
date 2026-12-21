package com.example.capabilities.background

import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * Gramática de cadencia de las rutinas (idea portada de nanoMuse):
 *  - `daily 08:00`        → todos los días a las 08:00
 *  - `weekdays 07:30`     → lunes a viernes
 *  - `weekly mon 09:00`   → un día concreto de la semana
 *  - `monthly 1 09:00`    → un día concreto del mes
 *
 * El parseo es tolerante (acepta "todos los días", inglés/español básico) y
 * nunca lanza: devuelve null si la cadencia no se entiende.
 */
sealed class Cadence {

    abstract val time: LocalTime

    data class Daily(override val time: LocalTime) : Cadence()

    data class Weekdays(override val time: LocalTime) : Cadence()

    data class Weekly(val day: DayOfWeek, override val time: LocalTime) : Cadence()

    data class Monthly(val dayOfMonth: Int, override val time: LocalTime) : Cadence()

    /** Primera ocurrencia estrictamente posterior a [now]. */
    fun nextAfter(now: LocalDateTime): LocalDateTime {
        val atTime = now.toLocalDate().atTime(time)
        return when (this) {
            is Daily -> if (atTime.isAfter(now)) atTime else atTime.plusDays(1)

            is Weekdays -> {
                var candidate = atTime
                var guard = 0
                while ((!candidate.dayOfWeek.isWeekday() || !candidate.isAfter(now)) && guard < 10) {
                    candidate = candidate.plusDays(1)
                    guard++
                }
                candidate
            }

            is Weekly -> {
                var candidate = atTime
                var guard = 0
                while ((candidate.dayOfWeek != day || !candidate.isAfter(now)) && guard < 14) {
                    candidate = candidate.plusDays(1)
                    guard++
                }
                candidate
            }

            is Monthly -> {
                var candidate = now.toLocalDate().withDayOfMonth(minOf(dayOfMonth, now.toLocalDate().lengthOfMonth())).atTime(time)
                if (!candidate.isAfter(now)) {
                    val nextMonth = now.toLocalDate().plusMonths(1)
                    candidate = nextMonth.withDayOfMonth(minOf(dayOfMonth, nextMonth.lengthOfMonth())).atTime(time)
                }
                candidate
            }
        }
    }

    fun describeEs(): String = when (this) {
        is Daily -> "todos los días a las ${hhmm()}"
        is Weekdays -> "de lunes a viernes a las ${hhmm()}"
        is Weekly -> "los ${day.dayNameEs()} a las ${hhmm()}"
        is Monthly -> "el día $dayOfMonth de cada mes a las ${hhmm()}"
    }

    private fun hhmm(): String = time.format(TIME_FORMAT)

    companion object {
        private val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
        private val DAY_NAMES = mapOf(
            "mon" to DayOfWeek.MONDAY, "lun" to DayOfWeek.MONDAY,
            "tue" to DayOfWeek.TUESDAY, "mar" to DayOfWeek.TUESDAY,
            "wed" to DayOfWeek.WEDNESDAY, "mie" to DayOfWeek.WEDNESDAY, "mié" to DayOfWeek.WEDNESDAY,
            "thu" to DayOfWeek.THURSDAY, "jue" to DayOfWeek.THURSDAY,
            "fri" to DayOfWeek.FRIDAY, "vie" to DayOfWeek.FRIDAY,
            "sat" to DayOfWeek.SATURDAY, "sab" to DayOfWeek.SATURDAY,
            "sun" to DayOfWeek.SUNDAY, "dom" to DayOfWeek.SUNDAY,
        )

        fun parse(raw: String): Cadence? {
            val tokens = raw.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
            if (tokens.isEmpty()) return null
            val timeToken = tokens.lastOrNull { TIME_REGEX.matches(it) } ?: return null
            val time = runCatching { LocalTime.parse(timeToken) }.getOrNull() ?: return null
            val kindTokens = tokens.filter { it != timeToken }
            val kind = kindTokens.firstOrNull { it in setOf("daily", "weekdays", "weekly", "monthly") }

            return when (kind) {
                "daily" -> Daily(time)
                "weekdays" -> Weekdays(time)
                "weekly" -> {
                    val dayToken = kindTokens.drop(1).firstOrNull { it in DAY_NAMES } ?: return null
                    Weekly(DAY_NAMES[dayToken]!!, time)
                }

                "monthly" -> {
                    val dayToken = kindTokens.drop(1).firstOrNull { it.toIntOrNull() != null } ?: return null
                    val day = dayToken.toInt()
                    if (day !in 1..31) return null
                    Monthly(day, time)
                }

                else -> null
            }
        }

        private val TIME_REGEX = Regex("^([01]?\\d|2[0-3]):[0-5]\\d$")

        private fun DayOfWeek.dayNameEs(): String = when (this) {
            DayOfWeek.MONDAY -> "lunes"
            DayOfWeek.TUESDAY -> "martes"
            DayOfWeek.WEDNESDAY -> "miércoles"
            DayOfWeek.THURSDAY -> "jueves"
            DayOfWeek.FRIDAY -> "viernes"
            DayOfWeek.SATURDAY -> "sábados"
            DayOfWeek.SUNDAY -> "domingos"
        }
    }
}

private fun DayOfWeek.isWeekday(): Boolean =
    this != DayOfWeek.SATURDAY && this != DayOfWeek.SUNDAY
