package com.example.domain

import java.time.Instant
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign

/**
 * Carácter y estado de ánimo de MUR (portado de server/mood.mjs).
 *
 * Mantiene valencia, energía, tensión y vínculo con decaimiento hacia la línea base,
 * detección determinista de señales en español, tope por turno y calibración emocional.
 */
object MoodEngine {
    private const val DECAY_VALENCIA = 0.82f
    private const val DECAY_TENSION = 0.88f
    private const val DECAY_ENERGIA = 0.995f
    private const val DECAY_VINCULO = 0.998f

    private const val MAX_DELTA_VALENCIA = 0.45f
    private const val MAX_DELTA_TENSION = 0.45f
    private const val MAX_DELTA_ENERGIA = 0.30f
    private const val MAX_DELTA_VINCULO = 0.15f

    private data class SignalRule(
        val tipo: String,
        val regex: Regex,
        val valencia: Float = 0f,
        val tension: Float = 0f,
        val energia: Float = 0f,
        val vinculo: Float = 0f,
    )

    private val SENALES = listOf(
        SignalRule(
            tipo = "desprecio",
            regex = Regex("\\b(tonta|tonto|inutil|inútil|idiota|estupida|estúpida|imbecil|imbécil|basura|mediocre|patetica|patética|no sirves|sirves para nada|cállate|callate|odio|te detesto|pésima|pesima|horrible)\\b", RegexOption.IGNORE_CASE),
            valencia = -0.35f,
            tension = 0.30f,
            vinculo = -0.08f,
        ),
        SignalRule(
            tipo = "elevar-tono",
            regex = Regex("\\b(explicate|explícate|no entiendes|no te entiendo|otra vez|siempre lo mismo|ya te lo dije|es obvio|estupido sistema)\\b", RegexOption.IGNORE_CASE),
            valencia = -0.18f,
            tension = 0.22f,
        ),
        SignalRule(
            tipo = "impaciencia",
            regex = Regex("\\b(apurate|apúrate|rapido|rápido|cuanto falta|cuánto falta|apura|demoras?|te demoras|hace rato)\\b", RegexOption.IGNORE_CASE),
            tension = 0.18f,
            energia = -0.05f,
            valencia = -0.05f,
        ),
        SignalRule(
            tipo = "elogio",
            regex = Regex("\\b(gracias|muchas gracias|genial|excelente|increible|increíble|buen trabajo|bien hecho|te felicito|me gustas|me encantas|te quiero|te amo|te extrañe|te extrañé|eres la mejor|eres el mejor|que linda|qué linda|que tierna|qué tierna|te pasaste)\\b", RegexOption.IGNORE_CASE),
            valencia = 0.30f,
            vinculo = 0.10f,
            tension = -0.12f,
            energia = 0.05f,
        ),
        SignalRule(
            tipo = "ternura",
            regex = Regex("\\b(descansa|cuídate|cuidate|tranquila|tranqui|no te preocupes|sin apuro|linda|tierna|querida|un abrazo|te mando un abrazo)\\b", RegexOption.IGNORE_CASE),
            valencia = 0.18f,
            vinculo = 0.12f,
            tension = -0.10f,
        ),
        SignalRule(
            tipo = "disculpa",
            regex = Regex("\\b(perdon|perdón|perdona|disculpa|disculpame|discúlpame|me pase|me pasé|fue mi culpa|no era mi intencion|no era mi intención|me equivoque|me equivoqué|fue sin querer)\\b", RegexOption.IGNORE_CASE),
            valencia = 0.20f,
            tension = -0.28f,
            vinculo = 0.05f,
        ),
        SignalRule(
            tipo = "empatia",
            regex = Regex("\\b(estoy mal|estoy triste|me siento mal|me siento sol[oa]|tuve un mal d[ií]a|estoy cansad[oa]|estoy agotad[oa]|no doy m[aá]s|estoy hart[oa]|ansios[oa]|estoy preocupad[oa])\\b", RegexOption.IGNORE_CASE),
            valencia = -0.12f,
            vinculo = 0.14f,
            energia = -0.08f,
            tension = 0.08f,
        ),
        SignalRule(
            tipo = "urgencia",
            regex = Regex("\\b(urgente|es urgente|para ayer|ahora mismo|ya mismo|rapidisimo|rapidísimo)\\b", RegexOption.IGNORE_CASE),
            tension = 0.20f,
            energia = -0.06f,
        ),
    )

    fun detectarSenales(texto: String): List<String> =
        SENALES.filter { it.regex.containsMatchIn(texto) }.map { it.tipo }

    fun estadoVisible(valencia: Float, energia: Float, tension: Float, vinculo: Float): String {
        if (energia <= 0.12f) return "sleep"
        if (energia <= 0.30f) return "agotada"
        if (tension >= 0.55f && valencia <= -0.20f) return "angry"
        if (tension >= 0.55f) return "estresada"
        if (valencia <= -0.45f) return "angry"
        if (valencia <= -0.18f) return "sad"
        if (valencia >= 0.55f && vinculo >= 0.60f) return "love"
        if (valencia >= 0.30f && vinculo >= 0.50f && tension <= 0.35f) return "tierna"
        if (valencia >= 0.30f) return "happy"
        return "neutral"
    }

    fun aplicarTurno(
        anterior: MoodState,
        texto: String,
        emocionPropuesta: String = "",
        feel: FeelDelta = FeelDelta(),
        porque: String = "",
        errores: Boolean = false,
        nowMillis: Long = System.currentTimeMillis(),
    ): MoodState {
        var valencia = anterior.valencia
        var tension = anterior.tension
        var energia = anterior.energia
        var vinculo = anterior.vinculo

        // 1. Deltas propuestos por el modelo (appraisal)
        feel.valencia?.let { valencia += it.coerceIn(-0.5f, 0.5f) }
        feel.tension?.let { tension += it.coerceIn(-0.5f, 0.5f) }
        feel.energia?.let { energia += it.coerceIn(-0.5f, 0.5f) }
        feel.vinculo?.let { vinculo += it.coerceIn(-0.5f, 0.5f) }

        // 2. Señales deterministas del texto
        val senales = detectarSenales(texto)
        for (rule in SENALES) {
            if (rule.tipo in senales) {
                valencia += rule.valencia
                tension += rule.tension
                energia += rule.energia
                vinculo += rule.vinculo
            }
        }

        // 3. Sistema / hora del día / descanso
        if (errores) tension += 0.15f
        val cal = Calendar.getInstance().apply { timeInMillis = nowMillis }
        val horaLocal = cal.get(Calendar.HOUR_OF_DAY)
        if (horaLocal != anterior.horaLocal) {
            when {
                horaLocal in 1..5 -> {
                    energia -= 0.35f
                    valencia -= 0.05f
                }
                horaLocal >= 23 || horaLocal == 0 -> energia -= 0.18f
                horaLocal in 6..8 -> energia -= 0.08f
            }
        }

        val elapsedHours = (nowMillis - anterior.ultimaVezMillis).coerceAtLeast(0L) / 3_600_000f
        if (elapsedHours >= 0.5f) {
            val factor = min(1f, elapsedHours / 12f)
            energia += 0.45f * factor
            tension -= 0.50f * factor
            if (abs(anterior.valencia) >= 0.2f) {
                valencia += 0.25f * factor * (anterior.valencia.sign.takeIf { it != 0f } ?: 1f)
            }
        }

        // 4. Decaimiento hacia la línea base
        valencia *= DECAY_VALENCIA
        tension *= DECAY_TENSION
        vinculo *= DECAY_VINCULO
        energia += (0.80f - energia) * (1f - DECAY_ENERGIA) * 6f

        // 5. Tope por turno (sin latigazos emocionales)
        val newValencia = (anterior.valencia + (valencia - anterior.valencia).coerceIn(-MAX_DELTA_VALENCIA, MAX_DELTA_VALENCIA)).coerceIn(-1f, 1f)
        var newTension = (anterior.tension + (tension - anterior.tension).coerceIn(-MAX_DELTA_TENSION, MAX_DELTA_TENSION)).coerceIn(0f, 1f)
        val newEnergia = (anterior.energia + (energia - anterior.energia).coerceIn(-MAX_DELTA_ENERGIA, MAX_DELTA_ENERGIA)).coerceIn(0f, 1f)
        val newVinculo = (anterior.vinculo + (vinculo - anterior.vinculo).coerceIn(-MAX_DELTA_VINCULO, MAX_DELTA_VINCULO)).coerceIn(0f, 1f)

        // 6. Disculpa genuina reduce tensión adicional
        if ("disculpa" in senales && anterior.tension >= 0.4f) {
            newTension = max(0f, newTension - 0.1f)
        }

        val visible = estadoVisible(newValencia, newEnergia, newTension, newVinculo)
        val intensidad = (0.3f +
            0.4f * abs(newValencia) +
            0.3f * newTension +
            0.25f * (1f - newEnergia) +
            0.2f * newVinculo).coerceIn(0.3f, 1f)

        val motivo = (porque.ifBlank { senales.joinToString(", ") }).take(200)
        val snapshot = MoodSnapshot(
            at = Instant.ofEpochMilli(nowMillis).toString(),
            visible = visible,
            valencia = newValencia,
            tension = newTension,
            energia = newEnergia,
            vinculo = newVinculo,
            senales = senales,
            emocionPropuesta = emocionPropuesta,
        )

        return MoodState(
            valencia = newValencia,
            energia = newEnergia,
            tension = newTension,
            vinculo = newVinculo,
            emocion = visible,
            intensidad = intensidad,
            motivo = motivo,
            ultimaVezMillis = nowMillis,
            horaLocal = horaLocal,
            historial = (anterior.historial + snapshot).takeLast(24),
        )
    }

    /**
     * El crítico: si el modelo propone una emoción que choca con el estado de fondo, gana el estado.
     */
    fun calibrarEmocion(estado: MoodState, propuesta: Emotion?): Emotion {
        val emo = propuesta?.id ?: return Emotion.fromId(estado.emocion) ?: Emotion.NEUTRAL
        val fondo = estado.emocion
        val negativas = setOf("angry", "sad", "agotada", "estresada")
        val positivas = setOf("happy", "love", "tierna")
        val fondoNeg = fondo in negativas
        val fondoPos = fondo in positivas

        if (fondo != "neutral" && estado.intensidad >= 0.5f) {
            if (emo == "neutral") return Emotion.fromId(fondo) ?: Emotion.NEUTRAL
            if (fondoNeg && emo in positivas) return Emotion.fromId(fondo) ?: Emotion.NEUTRAL
            if (fondoPos && emo in negativas) return Emotion.fromId(fondo) ?: Emotion.NEUTRAL
        }
        if (fondoNeg && emo in positivas && estado.tension > 0.4f) {
            return Emotion.fromId(fondo) ?: Emotion.NEUTRAL
        }
        if (fondoPos && emo in negativas && estado.valencia > 0.35f) {
            return Emotion.fromId(fondo) ?: Emotion.NEUTRAL
        }
        return propuesta
    }

    fun prosodia(emocion: Emotion): VoiceProsody = when (emocion) {
        Emotion.HAPPY -> VoiceProsody(rateMultiplier = 1.08f, pitchMultiplier = 1.06f, volumeMultiplier = 1.0f)
        Emotion.LOVE -> VoiceProsody(rateMultiplier = 0.94f, pitchMultiplier = 0.96f, volumeMultiplier = 0.97f)
        Emotion.TIERNA -> VoiceProsody(rateMultiplier = 0.92f, pitchMultiplier = 0.98f, volumeMultiplier = 0.96f)
        Emotion.ESTRESADA -> VoiceProsody(rateMultiplier = 1.15f, pitchMultiplier = 1.08f, volumeMultiplier = 1.04f)
        Emotion.AGOTADA -> VoiceProsody(rateMultiplier = 0.84f, pitchMultiplier = 0.94f, volumeMultiplier = 0.92f)
        Emotion.SAD -> VoiceProsody(rateMultiplier = 0.90f, pitchMultiplier = 0.93f, volumeMultiplier = 0.95f)
        Emotion.ANGRY -> VoiceProsody(rateMultiplier = 1.10f, pitchMultiplier = 1.07f, volumeMultiplier = 1.06f)
        Emotion.SLEEP -> VoiceProsody(rateMultiplier = 0.78f, pitchMultiplier = 0.91f, volumeMultiplier = 0.88f)
        Emotion.NEUTRAL -> VoiceProsody(rateMultiplier = 1.0f, pitchMultiplier = 1.0f, volumeMultiplier = 1.0f)
    }

    fun describirEstado(estado: MoodState): String {
        val partes = mutableListOf<String>()
        val descValencia = when {
            estado.valencia >= 0.5f -> "de muy buen humor"
            estado.valencia >= 0.25f -> "de buen humor"
            estado.valencia <= -0.45f -> "francamente molesta"
            estado.valencia <= -0.15f -> "con el ánimo bajo"
            else -> "tranquila"
        }
        partes += "Ahora mismo estás $descValencia (valencia ${"%.2f".format(estado.valencia)})."
        if (estado.tension >= 0.5f) {
            partes += "Estás tensa, con el aguante corto (tensión ${"%.2f".format(estado.tension)})."
        } else if (estado.tension >= 0.3f) {
            partes += "Hay algo de tensión en ti (${"%.2f".format(estado.tension)})."
        }
        if (estado.energia <= 0.3f) {
            partes += "Estás cansada, con poca energía (${"%.2f".format(estado.energia)})."
        } else if (estado.energia <= 0.5f) {
            partes += "Estás algo cansada (${"%.2f".format(estado.energia)})."
        }
        if (estado.vinculo >= 0.6f) {
            partes += "Le tienes mucho cariño a esta persona (vínculo ${"%.2f".format(estado.vinculo)})."
        } else if (estado.vinculo <= 0.25f) {
            partes += "Todavía no le tienes confianza a esta persona (vínculo ${"%.2f".format(estado.vinculo)})."
        }
        val motivoTxt = if (estado.motivo.isNotBlank()) " (${estado.motivo})" else ""
        partes += "Tu cara y tu voz ahora mismo: ${estado.emocion}$motivoTxt."
        return partes.joinToString(" ")
    }

    fun applyTouchReaction(
        estado: MoodState,
        zone: TouchZone,
        type: TouchType,
        speed: TouchSpeed = TouchSpeed.SLOW,
    ): Pair<MoodState, Emotion> {
        val deltaV = when (type) {
            TouchType.CARESS -> if (speed == TouchSpeed.SLOW) 0.24f else 0.18f
            TouchType.TICKLE -> 0.28f
            TouchType.SWIPE -> 0.14f
            TouchType.TAP -> 0.10f
        }
        val deltaVinculo = when (type) {
            TouchType.CARESS -> if (speed == TouchSpeed.SLOW) 0.16f else 0.11f
            TouchType.TICKLE -> 0.10f
            TouchType.SWIPE -> 0.06f
            TouchType.TAP -> 0.05f
        }
        val deltaTension = when (type) {
            TouchType.CARESS -> -0.18f
            TouchType.TICKLE -> 0.06f
            TouchType.SWIPE -> if (speed == TouchSpeed.FAST) 0.08f else 0.02f
            TouchType.TAP -> -0.04f
        }
        val deltaEnergia = when (type) {
            TouchType.TICKLE -> 0.20f
            TouchType.SWIPE -> 0.14f
            TouchType.CARESS -> -0.04f
            TouchType.TAP -> 0.03f
        }

        val newVal = (estado.valencia + deltaV).coerceIn(-1f, 1f)
        val newTen = (estado.tension + deltaTension).coerceIn(0f, 1f)
        val newEne = (estado.energia + deltaEnergia).coerceIn(0f, 1f)
        val newVin = (estado.vinculo + deltaVinculo).coerceIn(0f, 1f)

        val targetEmotion = when {
            type == TouchType.TICKLE -> Emotion.HAPPY
            type == TouchType.SWIPE -> Emotion.HAPPY
            type == TouchType.CARESS && speed == TouchSpeed.SLOW &&
                (zone == TouchZone.HEAD || zone == TouchZone.CHEEK_LEFT || zone == TouchZone.CHEEK_RIGHT ||
                    zone == TouchZone.HAND_LEFT || zone == TouchZone.HAND_RIGHT) -> Emotion.TIERNA
            type == TouchType.CARESS -> Emotion.LOVE
            else -> Emotion.HAPPY
        }

        val motivo = when (type) {
            TouchType.TICKLE -> "cosquillas (${speed.labelEs}) en ${zone.labelEs}"
            TouchType.SWIPE -> "movimiento ${speed.labelEs} en ${zone.labelEs}"
            TouchType.CARESS -> "caricia ${speed.labelEs} en ${zone.labelEs}"
            TouchType.TAP -> "contacto en ${zone.labelEs}"
        }

        val nextState = estado.copy(
            valencia = newVal,
            tension = newTen,
            energia = newEne,
            vinculo = newVin,
            emocion = targetEmotion.id,
            intensidad = 0.65f,
            motivo = motivo,
            ultimaVezMillis = System.currentTimeMillis(),
        )
        return nextState to targetEmotion
    }
}
