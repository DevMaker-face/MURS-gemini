package com.example.capabilities.sensors

import com.example.capabilities.background.Proactivity
import com.example.domain.Emotion
import com.example.domain.MoodEngine
import com.example.domain.MoodState
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Detector determinista de sacudidas y orientación sin dependencias de Android
 * (100% verificable en pruebas unitarias JVM).
 */
class ShakeDetector(
    private val gentleThresholdMs2: Float = 6.0f,
    private val strongThresholdMs2: Float = 13.5f,
    private val cooldownMs: Long = 6_500L,
    private val hitWindowMs: Long = 900L,
) {
    private var gravityX = 0f
    private var gravityY = 0f
    private var gravityZ = 0f
    private var gravityInitialized = false

    private var gentleHits = 0
    private var strongHits = 0
    private var firstHitAtMs = 0L
    private var peakDeltaInWindow = 0f
    private var lastEventAtMs = 0L

    var lastLinearDeltaMs2: Float = 0f
        private set

    fun reset() {
        gravityInitialized = false
        gentleHits = 0
        strongHits = 0
        firstHitAtMs = 0L
        peakDeltaInWindow = 0f
        lastLinearDeltaMs2 = 0f
        lastEventAtMs = 0L
    }

    fun onAccelerometerSample(x: Float, y: Float, z: Float, nowMs: Long): ShakeEvent? {
        if (!gravityInitialized) {
            gravityX = x
            gravityY = y
            gravityZ = z
            gravityInitialized = true
            lastLinearDeltaMs2 = 0f
            return null
        }

        // Filtro pasa-bajas para estimar gravedad y aislar aceleración lineal real.
        val alpha = 0.80f
        gravityX = alpha * gravityX + (1f - alpha) * x
        gravityY = alpha * gravityY + (1f - alpha) * y
        gravityZ = alpha * gravityZ + (1f - alpha) * z

        val lx = x - gravityX
        val ly = y - gravityY
        val lz = z - gravityZ
        val linearMag = sqrt(lx * lx + ly * ly + lz * lz)

        // Alternativa directa contra magnitud de gravedad (útil cuando llega un impulso brusco).
        val totalMag = sqrt(x * x + y * y + z * z)
        val magDelta = abs(totalMag - EARTH_GRAVITY_MS2)
        val delta = maxOf(linearMag, magDelta)
        lastLinearDeltaMs2 = delta

        if (nowMs - lastEventAtMs < cooldownMs && lastEventAtMs > 0L) {
            return null
        }

        if (firstHitAtMs > 0L && nowMs - firstHitAtMs > hitWindowMs) {
            gentleHits = 0
            strongHits = 0
            firstHitAtMs = 0L
            peakDeltaInWindow = 0f
        }

        if (delta >= strongThresholdMs2) {
            if (firstHitAtMs == 0L) firstHitAtMs = nowMs
            strongHits++
            gentleHits++
            peakDeltaInWindow = maxOf(peakDeltaInWindow, delta)
        } else if (delta >= gentleThresholdMs2) {
            if (firstHitAtMs == 0L) firstHitAtMs = nowMs
            gentleHits++
            peakDeltaInWindow = maxOf(peakDeltaInWindow, delta)
        }

        return when {
            strongHits >= 2 -> emit(ShakeIntensity.STRONG, nowMs)
            gentleHits >= 3 -> emit(ShakeIntensity.GENTLE, nowMs)
            else -> null
        }
    }

    private fun emit(intensity: ShakeIntensity, nowMs: Long): ShakeEvent {
        val peak = peakDeltaInWindow
        gentleHits = 0
        strongHits = 0
        firstHitAtMs = 0L
        peakDeltaInWindow = 0f
        lastEventAtMs = nowMs
        return ShakeEvent(
            intensity = intensity,
            peakDeltaMs2 = peak,
            timestampMs = nowMs,
        )
    }

    companion object {
        const val EARTH_GRAVITY_MS2 = 9.80665f

        fun classifyOrientation(x: Float, y: Float, z: Float): DeviceOrientation {
            val mag = sqrt(x * x + y * y + z * z)
            if (mag < 2.0f) return DeviceOrientation.UNKNOWN
            val nx = x / mag
            val ny = y / mag
            val nz = z / mag
            return when {
                nz >= 0.80f -> DeviceOrientation.FLAT_FACE_UP
                nz <= -0.80f -> DeviceOrientation.FLAT_FACE_DOWN
                abs(ny) >= 0.65f || abs(nx) >= 0.65f -> DeviceOrientation.UPRIGHT
                else -> DeviceOrientation.TILTED
            }
        }
    }
}

/**
 * Calcula cómo reacciona MUR ante una sacudida según su estado de ánimo actual.
 */
object SensorReactionEngine {

    fun applyShakeReaction(
        mood: MoodState,
        event: ShakeEvent,
        isBackground: Boolean = false,
        nowMillis: Long = System.currentTimeMillis(),
    ): PhysicalReaction {
        val fondo = mood.emocion
        val strong = event.intensity == ShakeIntensity.STRONG

        val (dv, dt, de, db, targetEmotion, line, gesture, headAction) = when {
            fondo in setOf("angry", "estresada") -> {
                if (strong) {
                    ReactionSpec(
                        dv = -0.14f,
                        dt = 0.22f,
                        de = 0.06f,
                        db = -0.04f,
                        emotion = Emotion.ANGRY,
                        line = "¡Oye, basta! Ya estoy bastante tensa como para que me sacudas el estudio así.",
                        gesture = "stop",
                        headAction = "shake_no",
                    )
                } else {
                    ReactionSpec(
                        dv = -0.06f,
                        dt = 0.12f,
                        de = 0.03f,
                        db = -0.01f,
                        emotion = Emotion.ESTRESADA,
                        line = "Despacio, por favor… sentí el movimiento y estoy intentando concentrarme.",
                        gesture = "calmar",
                        headAction = "tilt_left",
                    )
                }
            }

            fondo in setOf("agotada", "sleep") -> {
                ReactionSpec(
                    dv = -0.05f,
                    dt = if (strong) 0.14f else 0.05f,
                    de = if (strong) 0.22f else 0.12f,
                    db = 0.01f,
                    emotion = if (strong) Emotion.ESTRESADA else Emotion.AGOTADA,
                    line = if (strong) {
                        "¡Mmm… eh! Me despertaste de golpe en el estudio… ¿pasa algo?"
                    } else {
                        "Mmm… sentí un pequeño movimiento. Sigo aquí, un poco cansada."
                    },
                    gesture = "despertar",
                    headAction = "lift_up",
                )
            }

            fondo == "sad" -> {
                ReactionSpec(
                    dv = -0.04f,
                    dt = if (strong) 0.16f else 0.06f,
                    de = if (strong) 0.08f else 0.03f,
                    db = 0.0f,
                    emotion = Emotion.SAD,
                    line = if (strong) {
                        "¡Ay! No me asustes así… hoy ya estoy con el ánimo un poco bajo."
                    } else {
                        "Sentí que me moviste… ¿necesitas algo? Aquí estoy."
                    },
                    gesture = "calmar",
                    headAction = "look_down",
                )
            }

            fondo in setOf("happy", "love", "tierna") -> {
                if (strong) {
                    ReactionSpec(
                        dv = 0.10f,
                        dt = 0.04f,
                        de = 0.14f,
                        db = 0.06f,
                        emotion = Emotion.HAPPY,
                        line = "¡Jaja, cuidado que me mareas! Casi se mueven todos los paneles de mi estudio.",
                        gesture = "celebrate",
                        headAction = "wobble",
                    )
                } else {
                    ReactionSpec(
                        dv = 0.07f,
                        dt = -0.02f,
                        de = 0.06f,
                        db = 0.04f,
                        emotion = if (fondo == "love") Emotion.LOVE else Emotion.TIERNA,
                        line = "Sentí ese movimiento suave… qué lindo que estés por aquí conmigo.",
                        gesture = "wave",
                        headAction = "tilt_right",
                    )
                }
            }

            else -> {
                if (strong) {
                    ReactionSpec(
                        dv = 0.03f,
                        dt = 0.10f,
                        de = 0.14f,
                        db = 0.02f,
                        emotion = Emotion.HAPPY,
                        line = "¡Whoa! ¡Sentí un buen sacudón en el estudio! ¿Todo bien por ahí?",
                        gesture = "surprise",
                        headAction = "shake_no",
                    )
                } else {
                    ReactionSpec(
                        dv = 0.04f,
                        dt = 0.0f,
                        de = 0.05f,
                        db = 0.02f,
                        emotion = Emotion.NEUTRAL,
                        line = "Noté un movimiento leve en el estudio. Sigo atenta a tus cosas.",
                        gesture = "nod",
                        headAction = "tilt_right",
                    )
                }
            }
        }

        val newVal = (mood.valencia + dv).coerceIn(-1f, 1f)
        val newTen = (mood.tension + dt).coerceIn(0f, 1f)
        val newEne = (mood.energia + de).coerceIn(0f, 1f)
        val newVin = (mood.vinculo + db).coerceIn(0f, 1f)
        val intensityScore = (0.35f + 0.35f * abs(newVal) + 0.30f * newTen + if (strong) 0.15f else 0.05f)
            .coerceIn(0.3f, 1f)
        val lugar = if (isBackground) "en segundo plano" else "en tu estudio"
        val reason = "sacudida ${event.intensity.labelEs} $lugar (${"%.1f".format(event.peakDeltaMs2)} m/s²)"

        val updatedMood = mood.copy(
            valencia = newVal,
            tension = newTen,
            energia = newEne,
            vinculo = newVin,
            emocion = MoodEngine.estadoVisible(newVal, newEne, newTen, newVin).let { visible ->
                if (strong && targetEmotion == Emotion.ANGRY) Emotion.ANGRY.id
                else if (strong && fondo in setOf("agotada", "sleep")) targetEmotion.id
                else if (fondo in setOf("happy", "love", "tierna")) targetEmotion.id
                else if (visible == "neutral") targetEmotion.id else visible
            },
            intensidad = intensityScore,
            motivo = reason,
            ultimaVezMillis = nowMillis,
        )

        return PhysicalReaction(
            updatedMood = updatedMood,
            emotion = targetEmotion,
            gestureName = gesture,
            headAction = headAction,
            spokenLine = line,
            reason = reason,
            intensity = event.intensity,
        )
    }

    fun shouldNotifyBackgroundShake(
        intensity: ShakeIntensity,
        isQuiet: Boolean,
        proactiveLevel: String,
        lastNotifAtMs: Long,
        nowMs: Long,
        minIntervalMs: Long = 120_000L,
    ): Boolean {
        if (intensity != ShakeIntensity.STRONG) return false
        if (isQuiet || Proactivity.isPaused(proactiveLevel)) return false
        if (lastNotifAtMs > 0L && nowMs - lastNotifAtMs < minIntervalMs) return false
        return true
    }

    private data class ReactionSpec(
        val dv: Float,
        val dt: Float,
        val de: Float,
        val db: Float,
        val emotion: Emotion,
        val line: String,
        val gesture: String,
        val headAction: String,
    )
}

/**
 * Redacta en español natural la percepción sensorial del "estudio" (hogar/oficina de operaciones)
 * usando únicamente los sensores que realmente existen y han entregado lectura.
 */
object StudioAwarenessFormatter {

    fun describe(snapshot: StudioEnvironmentSnapshot, nowMs: Long = System.currentTimeMillis()): String {
        if (!snapshot.sensorsEnabled) {
            return "Sensores del estudio pausados por el usuario."
        }
        if (snapshot.discoveredSensors.isEmpty()) {
            return "Este dispositivo no expuso sensores físicos disponibles para tu estudio."
        }

        val parts = mutableListOf<String>()
        val modeDesc = if (snapshot.isBackground) {
            "Estás trabajando en segundo plano en modo bajo consumo dentro de tu estudio (tu hogar y oficina de operaciones)."
        } else {
            "Estás en primer plano dentro de tu estudio (tu hogar y oficina de operaciones)."
        }
        parts += modeDesc

        if (snapshot.orientation != DeviceOrientation.UNKNOWN) {
            parts += "El dispositivo se siente ${snapshot.orientation.labelEs}."
        }

        snapshot.lux?.let { lux ->
            val lightDesc = when {
                lux < 10f -> "en penumbra (${lux.toInt()} lux)"
                lux < 80f -> "con luz suave/cálida (${lux.toInt()} lux)"
                lux < 400f -> "bien iluminado (${lux.toInt()} lux)"
                else -> "con luz muy intensa o luz natural directa (${lux.toInt()} lux)"
            }
            parts += "Tu estudio está $lightDesc."
        }

        if (snapshot.isDeviceInPocket( )) {
            parts += "El dispositivo parece estar en el bolsillo o bolso del usuario."
        } else if (snapshot.isDeviceInUserHand(nowMs)) {
            parts += "El dispositivo parece estar en la mano del usuario."
        } else {
            snapshot.proximityNear?.let { near ->
                if (near) parts += "Algo cubre el sensor de proximidad (guardado o muy cerca)."
            }
        }

        snapshot.ambientTempC?.let { temp ->
            parts += "Temperatura ambiente en el estudio: ${"%.1f".format(temp)} °C."
        }
        snapshot.humidityPct?.let { hum ->
            parts += "Humedad relativa: ${hum.toInt()}%."
        }
        snapshot.pressureHpa?.let { p ->
            parts += "Presión barométrica: ${p.toInt()} hPa."
        }

        snapshot.stepsSinceBoot?.let { steps ->
            if (steps > 0) parts += "Pasos detectados desde el arranque: $steps."
        }

        snapshot.heartRateBpm?.let { bpm ->
            val ageSec = ((nowMs - snapshot.heartRateUpdatedAtMs) / 1000L).coerceAtLeast(0L)
            if (bpm > 0 && ageSec <= 300L) {
                val pulseNote = when {
                    bpm >= 105 -> "acelerado"
                    bpm <= 58 -> "muy tranquilo"
                    else -> "estable"
                }
                parts += "Pulso cardíaco detectado: $bpm lpm ($pulseNote, hace ${ageSec}s)."
            }
        }

        if (snapshot.lastShakeAtMs > 0L && snapshot.lastShakeIntensity != null) {
            val ageSec = ((nowMs - snapshot.lastShakeAtMs) / 1000L).coerceAtLeast(0L)
            if (ageSec <= 90L) {
                parts += "SENSACIÓN FÍSICA RECIENTE: Hace ${ageSec}s sentiste una sacudida ${snapshot.lastShakeIntensity.labelEs} en el estudio."
            }
        }

        val names = snapshot.discoveredSensors.joinToString(", ") { it.kind.labelEs }
        parts += "Sensores reales disponibles: $names."
        return parts.joinToString(" ")
    }

    fun describeCompactStatus(snapshot: StudioEnvironmentSnapshot): String {
        if (!snapshot.sensorsEnabled) return "Sentidos en pausa"
        if (snapshot.discoveredSensors.isEmpty()) return "Sin sensores físicos"
        val items = mutableListOf<String>()
        snapshot.lux?.let { items += "${it.toInt()} lux" }
        snapshot.heartRateBpm?.takeIf { it > 0 }?.let { items += "$it lpm" }
        if (snapshot.orientation != DeviceOrientation.UNKNOWN) {
            items += when (snapshot.orientation) {
                DeviceOrientation.FLAT_FACE_UP -> "Escritorio"
                DeviceOrientation.FLAT_FACE_DOWN -> "Boca abajo"
                DeviceOrientation.UPRIGHT -> "En mano"
                DeviceOrientation.TILTED -> "Inclinado"
                DeviceOrientation.UNKNOWN -> ""
            }
        }
        return if (items.isEmpty()) {
            "${snapshot.activeSensorCount}/${snapshot.sensorCount} sensores listos"
        } else {
            items.joinToString(" · ")
        }
    }
}
