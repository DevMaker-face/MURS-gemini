package com.example.domain

import java.text.Normalizer

/**
 * Vocabulario de gestos, micro-acciones de cabeza, mirada y planificación temporal
 * (portado de public/avatar-motion.mjs y public/app.js).
 */
object AvatarMotion {

    data class PlannedGesture(
        val name: String,
        val intensity: Float,
        val side: BodySide,
        val startMs: Long,
        val durationMs: Long,
    )

    private val PALABRAS = listOf(
        "senalar" to Regex("senal|apunt|indic|muestr|dedo hacia|flecha"),
        "brazo_perpendicular" to Regex("perpendicular|recto|90|horizontal|lado del cuerpo"),
        "mano_corazon" to Regex("corazon|pecho|tocar el pecho"),
        "brazos_cruzados" to Regex("cruzad|cruza los brazos|manos al pecho"),
        "palma_arriba" to Regex("palma|ofrec|presenta|te ofrezco"),
        "palma_alto" to Regex("alto|detente|espera|no sigas"),
        "saludar" to Regex("saluda|saludo|hola|agita"),
        "pensar" to Regex("piensa|pensar|medita|duda|reflex"),
        "brazos_abiertos" to Regex("abraz|abrir los brazos"),
        "empujar" to Regex("empuj|aleja|para atras"),
        "hombro_al_hombro" to Regex("hombro|encog|me da igual|shrug"),
        "dedo_corazon" to Regex("dedo corazon|corazon con los dedos"),
        "tocar_pantalla" to Regex("pantalla|monitor|camara"),
        "contar" to Regex("cuenta|cuentas|numero"),
        "mirar_abajo" to Regex("mira abajo|baja la mirada|al piso"),
        "mirar_arriba" to Regex("mira arriba|levanta la mirada|al techo"),
        "mirar_lado" to Regex("mira a un lado|gira la cabeza"),
    )

    private val GESTURE_DURATIONS_MS = mapOf(
        "handup" to 1800L,
        "saludar" to 2100L,
        "thumbup" to 1600L,
        "thumbdown" to 1600L,
        "ok" to 1600L,
        "index" to 1700L,
        "side" to 1800L,
        "shrug" to 1800L,
        "hombro_al_hombro" to 1900L,
        "namaste" to 2000L,
        "senalar" to 1600L,
        "brazo_perpendicular" to 1900L,
        "mano_corazon" to 1900L,
        "brazos_cruzados" to 2100L,
        "palma_arriba" to 1800L,
        "palma_alto" to 1700L,
        "pensar" to 2300L,
        "brazos_abiertos" to 2200L,
        "empujar" to 1600L,
        "dedo_corazon" to 1800L,
        "tocar_pantalla" to 1700L,
        "contar" to 1900L,
    )

    private fun sinAcentos(text: String): String =
        Normalizer.normalize(text.lowercase().trim(), Normalizer.Form.NFD)
            .replace(Regex("[\\u0300-\\u036f]"), "")

    fun normalizeWord(value: String): String =
        sinAcentos(value).replace(Regex("[^\\p{L}\\p{N}]"), "")

    fun resolveMotion(description: String, sideOverride: String? = null, intensityOverride: Float? = null): Triple<String, BodySide, Float> {
        val text = sinAcentos(description)
        val direct = text.replace(Regex("[^a-z0-9_-]+"), "_").trim('_')
        val name = if (direct in DirectorParser.ALLOWED_GESTURES) {
            direct
        } else {
            PALABRAS.firstOrNull { (_, re) -> re.containsMatchIn(text) }?.first ?: direct.ifBlank { "ok" }
        }
        val side = BodySide.fromId(sideOverride) ?: when {
            Regex("izquierd").containsMatchIn(text) -> BodySide.LEFT
            Regex("derech").containsMatchIn(text) -> BodySide.RIGHT
            Regex("ambos|los dos|dos brazos").containsMatchIn(text) -> BodySide.BOTH
            name in setOf("brazos_cruzados", "brazos_abiertos", "hombro_al_hombro", "shrug", "namaste") -> BodySide.BOTH
            else -> BodySide.LEFT
        }
        val intensity = (intensityOverride ?: when {
            Regex("muy|bastante|fuerte|amplio|grande").containsMatchIn(text) -> 0.95f
            Regex("leve|suave|sutil|poco|discreto").containsMatchIn(text) -> 0.45f
            else -> 0.80f
        }).coerceIn(0.3f, 1f)
        return Triple(name, side, intensity)
    }

    fun planGestures(
        gestures: List<GestureSpec>,
        wordTimings: List<Pair<String, Long>>,
    ): List<PlannedGesture> {
        if (gestures.isEmpty()) return emptyList()
        val usedIndices = mutableSetOf<Int>()
        return gestures.mapIndexed { idx, g ->
            val anchor = normalizeWord(g.word)
            var matchedIdx = -1
            if (anchor.isNotEmpty()) {
                matchedIdx = wordTimings.indexOfFirst { (w, _) -> w == anchor }
                if (matchedIdx in usedIndices) matchedIdx = -1
                if (matchedIdx == -1) {
                    matchedIdx = wordTimings.withIndex().firstOrNull { (i, pair) ->
                        i !in usedIndices && (pair.first.startsWith(anchor) || (pair.first.length > 2 && anchor.startsWith(pair.first)))
                    }?.index ?: -1
                }
            }
            if (matchedIdx == -1 && wordTimings.isNotEmpty()) {
                matchedIdx = wordTimings.indices.firstOrNull { it !in usedIndices } ?: -1
            }
            if (matchedIdx >= 0) usedIndices += matchedIdx
            val startMs = if (matchedIdx >= 0) wordTimings[matchedIdx].second else 320L + idx * 1100L
            val (resolvedName, side, intensity) = resolveMotion(g.name, g.side, g.intensity)
            PlannedGesture(
                name = resolvedName,
                intensity = intensity,
                side = side,
                startMs = startMs,
                durationMs = GESTURE_DURATIONS_MS[resolvedName] ?: 1700L,
            )
        }
    }
}
