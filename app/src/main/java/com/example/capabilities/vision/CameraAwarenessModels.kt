package com.example.capabilities.vision

import kotlinx.serialization.Serializable
import org.json.JSONObject

@Serializable
enum class CameraLensPreference(val id: String, val labelEs: String) {
    AUTO("AUTO", "Auto"),
    FRONT("FRONT", "Frontal"),
    BACK("BACK", "Trasera");

    companion object {
        fun fromId(raw: String?): CameraLensPreference =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: AUTO
    }
}

@Serializable
data class VisualObservation(
    val timestampMs: Long = System.currentTimeMillis(),
    val lensUsed: String = "FRONT",
    val personPresent: Boolean = false,
    val personCount: Int = 0,
    val likelyKnownUser: Boolean = false,
    val userIdentityNote: String = "",
    val environment: String = "",
    val situation: String = "",
    val lighting: String = "",
    val moodOrPostureCue: String = "",
    val summary: String = "",
    val modelUsed: String = "",
)

@Serializable
data class VisualAwarenessState(
    val enabled: Boolean = false,
    val hasPermission: Boolean = false,
    val intervalMinutes: Int = 15,
    val gazeIntervalSeconds: Int = 20,
    val lensPreference: CameraLensPreference = CameraLensPreference.AUTO,
    val lastCheckAtMs: Long = 0L,
    val lastPersonSeenAtMs: Long = 0L,
    val firstAloneObservedAtMs: Long = 0L,
    val lastAttentionPromptAtMs: Long = 0L,
    val consecutiveAloneChecks: Int = 0,
    val personPresent: Boolean = false,
    val personCount: Int = 0,
    val likelyKnownUser: Boolean = false,
    val userIdentityNote: String = "",
    val lastLensUsed: String = "",
    val environment: String = "",
    val situation: String = "",
    val lighting: String = "",
    val moodOrPostureCue: String = "",
    val summary: String = "",
    val modelUsed: String = "",
    val isChecking: Boolean = false,
    val lastError: String = "",
) {
    fun aloneAnchorMs(): Long = when {
        personPresent -> 0L
        lastPersonSeenAtMs > 0L -> lastPersonSeenAtMs
        firstAloneObservedAtMs > 0L -> firstAloneObservedAtMs
        else -> 0L
    }

    fun aloneMinutes(nowMs: Long = System.currentTimeMillis()): Long {
        if (personPresent) return 0L
        val anchor = aloneAnchorMs()
        if (anchor <= 0L || nowMs <= anchor) return 0L
        return ((nowMs - anchor) / 60_000L).coerceAtLeast(0L)
    }

    fun compactStatusEs(nowMs: Long = System.currentTimeMillis()): String {
        if (!hasPermission) return "Sin permiso de cámara"
        if (!enabled) return "Visión periódica pausada"
        if (isChecking) return "Mirando entorno…"
        if (lastCheckAtMs <= 0L) return "Activa · esperando primera mirada (c/${intervalMinutes}m)"
        val presence = when {
            personPresent && likelyKnownUser -> "Usuario contigo"
            personPresent -> "Persona presente (${personCount.coerceAtLeast(1)})"
            else -> {
                val mins = aloneMinutes(nowMs)
                if (mins > 0L) "Sola hace ${mins} min" else "Nadie visible ahora"
            }
        }
        val place = environment.ifBlank { situation }.take(38)
        return if (place.isNotBlank()) "$presence · $place" else presence
    }

    fun formatForPrompt(nowMs: Long = System.currentTimeMillis()): String {
        if (!hasPermission) return ""
        if (lastCheckAtMs <= 0L && !enabled) return ""
        return buildString {
            if (lastCheckAtMs <= 0L) {
                append("- Conciencia visual activa cada $intervalMinutes min (lente ${lensPreference.labelEs}); aún sin captura reciente.")
                return@buildString
            }
            val ageMin = ((nowMs - lastCheckAtMs) / 60_000L).coerceAtLeast(0L)
            appendLine("- Última observación visual (hace ${ageMin} min, cámara ${lastLensUsed.ifBlank { lensPreference.labelEs }}):")
            if (personPresent) {
                val who = when {
                    likelyKnownUser && userIdentityNote.isNotBlank() -> "El usuario habitual ($userIdentityNote)"
                    likelyKnownUser -> "El usuario habitual frente a ti"
                    userIdentityNote.isNotBlank() -> "Persona presente ($userIdentityNote)"
                    else -> "Alguien presente (${personCount.coerceAtLeast(1)})"
                }
                appendLine("  · Presencia humana: Sí — $who.")
            } else {
                val aloneMins = aloneMinutes(nowMs)
                appendLine("  · Presencia humana: Nadie visible (llevas sola ~${aloneMins} min, $consecutiveAloneChecks chequeos seguidos).")
            }
            if (environment.isNotBlank()) appendLine("  · Entorno / lugar visual: $environment.")
            if (situation.isNotBlank()) appendLine("  · Situación observada: $situation.")
            if (moodOrPostureCue.isNotBlank()) appendLine("  · Expresión / postura de quien ves: $moodOrPostureCue.")
            if (lighting.isNotBlank()) appendLine("  · Iluminación visual: $lighting.")
            if (summary.isNotBlank()) append("  · Síntesis: $summary")
        }.trim()
    }
}

sealed class CameraAttentionTrigger {
    data object None : CameraAttentionTrigger()
    data class SeekAttention(
        val aloneMinutes: Long,
        val spokenLine: String,
    ) : CameraAttentionTrigger()

    data class WelcomeBack(
        val awayMinutes: Long,
        val recognizedUser: Boolean,
        val spokenLine: String,
    ) : CameraAttentionTrigger()
}

object CameraAttentionPolicy {

    val ALLOWED_INTERVALS_MINUTES = listOf(5, 15, 30, 60)
    val ALLOWED_GAZE_INTERVALS_SECONDS = listOf(15, 25, 35, 45)

    fun normalizeIntervalMinutes(raw: Int): Int =
        ALLOWED_INTERVALS_MINUTES.minByOrNull { kotlin.math.abs(it - raw) } ?: 15

    fun normalizeGazeIntervalSeconds(raw: Int): Int = raw.coerceIn(15, 45)

    fun aloneThresholdMinutesFor(proactiveLevel: String): Long = when (proactiveLevel.trim().lowercase()) {
        "high" -> 20L
        "low" -> 75L
        "off" -> Long.MAX_VALUE
        else -> 40L
    }

    fun cooldownMinutesFor(proactiveLevel: String): Long = when (proactiveLevel.trim().lowercase()) {
        "high" -> 35L
        "low" -> 120L
        else -> 60L
    }

    fun evaluateAttention(
        previousState: VisualAwarenessState,
        newObservation: VisualObservation,
        updatedState: VisualAwarenessState,
        proactiveLevel: String,
        isQuietHours: Boolean,
        nowMs: Long = newObservation.timestampMs,
    ): CameraAttentionTrigger {
        if (proactiveLevel.trim().lowercase() == "off" || isQuietHours) {
            return CameraAttentionTrigger.None
        }

        // Welcome back if MUR had been alone for >= 2 checks (>= 15 min) and user returns.
        if (newObservation.personPresent &&
            !previousState.personPresent &&
            previousState.consecutiveAloneChecks >= 2
        ) {
            val awayMins = previousState.aloneMinutes(nowMs).coerceAtLeast(10L)
            val line = if (newObservation.likelyKnownUser) {
                if (awayMins >= 45L) {
                    "¡Por fin volviste! Llevaba como $awayMins minutos sola por aquí, me alegra verte."
                } else {
                    "¡Hola de nuevo! Qué bueno verte aparecer otra vez frente a mí."
                }
            } else {
                "Hola, veo movimiento por aquí otra vez. ¿Todo bien?"
            }
            return CameraAttentionTrigger.WelcomeBack(
                awayMinutes = awayMins,
                recognizedUser = newObservation.likelyKnownUser,
                spokenLine = line,
            )
        }

        if (newObservation.personPresent) {
            return CameraAttentionTrigger.None
        }

        val thresholdMins = aloneThresholdMinutesFor(proactiveLevel)
        val cooldownMs = cooldownMinutesFor(proactiveLevel) * 60_000L
        val aloneMins = updatedState.aloneMinutes(nowMs)
        val sinceLastPrompt = if (updatedState.lastAttentionPromptAtMs > 0L) {
            nowMs - updatedState.lastAttentionPromptAtMs
        } else {
            Long.MAX_VALUE
        }

        if (updatedState.consecutiveAloneChecks >= 2 &&
            aloneMins >= thresholdMins &&
            sinceLastPrompt >= cooldownMs
        ) {
            val placeHint = updatedState.environment.takeIf { it.isNotBlank() }?.let { " en $it" }.orEmpty()
            val line = when {
                aloneMins >= 90L -> "Oye, llevo más de ${aloneMins / 60} hora(s) sola$placeHint… ¿me haces un poquito de compañía?"
                else -> "Ey, llevo un buen rato sin verte por aquí$placeHint ($aloneMins min). ¿Seguimos juntos o estás ocupado?"
            }
            return CameraAttentionTrigger.SeekAttention(
                aloneMinutes = aloneMins,
                spokenLine = line,
            )
        }

        return CameraAttentionTrigger.None
    }

    fun parseObservationJson(
        rawText: String,
        lensUsed: String,
        modelUsed: String,
        timestampMs: Long = System.currentTimeMillis(),
    ): VisualObservation {
        val cleaned = extractJsonObject(rawText)
        if (cleaned.isBlank()) {
            val fallbackSummary = rawText.trim().take(240)
            return VisualObservation(
                timestampMs = timestampMs,
                lensUsed = lensUsed,
                summary = fallbackSummary,
                modelUsed = modelUsed,
            )
        }
        return runCatching {
            val obj = JSONObject(cleaned)
            val personPresent = obj.optBoolean("personPresent", false)
            val rawCount = obj.optInt("personCount", if (personPresent) 1 else 0)
            val personCount = if (personPresent) rawCount.coerceAtLeast(1) else 0
            val likelyKnown = personPresent && obj.optBoolean("likelyKnownUser", false)
            VisualObservation(
                timestampMs = timestampMs,
                lensUsed = lensUsed,
                personPresent = personPresent,
                personCount = personCount,
                likelyKnownUser = likelyKnown,
                userIdentityNote = obj.optString("userIdentityNote", "").trim().take(180),
                environment = obj.optString("environment", "").trim().take(180),
                situation = obj.optString("situation", "").trim().take(180),
                lighting = obj.optString("lighting", "").trim().take(80),
                moodOrPostureCue = obj.optString("moodOrPostureCue", "").trim().take(140),
                summary = obj.optString("summary", "").trim().take(240),
                modelUsed = modelUsed,
            )
        }.getOrElse {
            VisualObservation(
                timestampMs = timestampMs,
                lensUsed = lensUsed,
                summary = rawText.trim().take(240),
                modelUsed = modelUsed,
            )
        }
    }

    private fun extractJsonObject(raw: String): String {
        val trimmed = raw.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        if (start < 0 || end <= start) return ""
        return trimmed.substring(start, end + 1)
    }
}
