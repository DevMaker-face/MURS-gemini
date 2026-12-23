package com.example.capabilities.vision

import android.graphics.PointF
import android.media.FaceDetector
import com.example.capabilities.config.PowerProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

sealed class FaceGazeSample {
    data class Found(
        val targetX: Float,
        val targetY: Float,
        val confidence: Float,
    ) : FaceGazeSample()

    data object NoFace : FaceGazeSample()
    data class Skipped(val reason: String) : FaceGazeSample()
}

/**
 * Matemáticas puras y deterministas para seguimiento de mirada/cabeza por muestreo:
 * - Espeja horizontalmente la cámara frontal para que coincida con la posición real
 *   del usuario frente a la pantalla.
 * - Aplica suavizado EMA + zona muerta para evitar temblores.
 * - Adapta la frecuencia de muestreo según el perfil energético activo.
 */
object FaceGazeMath {

    fun mapFaceToGaze(
        midX: Float,
        midY: Float,
        frameWidth: Int,
        frameHeight: Int,
        mirroredFront: Boolean = true,
        gain: Float = 1.65f,
    ): Pair<Float, Float> {
        if (frameWidth <= 0 || frameHeight <= 0) return 0f to 0f
        val normXRaw = (midX / frameWidth.toFloat()).coerceIn(0f, 1f)
        val normX = if (mirroredFront) 1f - normXRaw else normXRaw
        val normY = (midY / frameHeight.toFloat()).coerceIn(0f, 1f)
        val gx = ((normX - 0.5f) * 2f * gain).coerceIn(-1f, 1f)
        val gy = ((normY - 0.5f) * 2f * gain).coerceIn(-1f, 1f)
        return gx to gy
    }

    fun smoothAndDeadzone(
        prevX: Float,
        prevY: Float,
        targetX: Float,
        targetY: Float,
        alpha: Float = 0.65f,
        deadzone: Float = 0.04f,
    ): Pair<Float, Float> {
        val nextX = (prevX + (targetX - prevX) * alpha).coerceIn(-1f, 1f)
        val nextY = (prevY + (targetY - prevY) * alpha).coerceIn(-1f, 1f)
        val outX = if (abs(nextX - prevX) < deadzone) prevX else nextX
        val outY = if (abs(nextY - prevY) < deadzone) prevY else nextY
        return outX to outY
    }

    fun decayTowardCenter(
        curX: Float,
        curY: Float,
        factor: Float = 0.55f,
        snapZeroThreshold: Float = 0.03f,
    ): Pair<Float, Float> {
        val nx = curX * factor
        val ny = curY * factor
        return (if (abs(nx) < snapZeroThreshold) 0f else nx) to
            (if (abs(ny) < snapZeroThreshold) 0f else ny)
    }

    const val MIN_GAZE_INTERVAL_SEC = 15
    const val MAX_GAZE_INTERVAL_SEC = 45

    fun normalizeIntervalSec(rawSec: Int): Int = rawSec.coerceIn(MIN_GAZE_INTERVAL_SEC, MAX_GAZE_INTERVAL_SEC)

    /**
     * Intervalo adaptativo entre "Smart Glances" puntuales (15 s – 45 s configurables):
     * - Conversando o en perfil Máximo: 15 s (o el intervalo configurado si <= 20 s).
     * - Equilibrado: 25 s (o el intervalo configurado en 15..45 s).
     * - Ahorro / batería baja: 45 s.
     */
    fun computeIntervalMs(
        resolvedProfile: PowerProfile,
        isConversing: Boolean,
        configuredIntervalSec: Int? = null,
    ): Long {
        if (configuredIntervalSec != null) {
            val clampedSec = normalizeIntervalSec(configuredIntervalSec)
            val baseMs = clampedSec * 1_000L
            return when {
                resolvedProfile == PowerProfile.ECO -> baseMs.coerceAtLeast(30_000L).coerceAtMost(45_000L)
                isConversing || resolvedProfile == PowerProfile.ACTIVE -> clampedSec.coerceAtMost(20) * 1_000L
                else -> baseMs
            }
        }
        return when {
            isConversing || resolvedProfile == PowerProfile.ACTIVE -> 15_000L
            resolvedProfile == PowerProfile.ECO -> 45_000L
            else -> 25_000L
        }
    }

    /**
     * Dispara la cámara únicamente si los sensores físicos (acelerómetro, orientación, proximidad)
     * o una interacción táctil/conversacional reciente confirman presencia o movimiento del usuario.
     * Evita despertar la cámara cuando el teléfono está quieto boca abajo, en bolsillo o sin usuario.
     */
    fun shouldCaptureSmartGlance(
        sensorsEnabled: Boolean,
        proximityNear: Boolean?,
        orientation: com.example.capabilities.sensors.DeviceOrientation,
        motionLevelMs2: Float,
        lastMotionOrShakeAtMs: Long,
        lastTouchOrInteractionAtMs: Long,
        isConversing: Boolean,
        nowMs: Long,
        presenceWindowMs: Long = 90_000L,
    ): Boolean {
        if (orientation == com.example.capabilities.sensors.DeviceOrientation.FLAT_FACE_DOWN) return false
        if (sensorsEnabled && proximityNear == true) return false
        if (isConversing) return true
        val recentTouch = lastTouchOrInteractionAtMs > 0L &&
            nowMs >= lastTouchOrInteractionAtMs &&
            (nowMs - lastTouchOrInteractionAtMs) <= presenceWindowMs
        if (recentTouch) return true
        if (!sensorsEnabled) return false
        val recentMotion = lastMotionOrShakeAtMs > 0L &&
            nowMs >= lastMotionOrShakeAtMs &&
            (nowMs - lastMotionOrShakeAtMs) <= presenceWindowMs
        if (recentMotion) return true
        val heldWithMicroMotion =
            (orientation == com.example.capabilities.sensors.DeviceOrientation.UPRIGHT ||
                orientation == com.example.capabilities.sensors.DeviceOrientation.TILTED) &&
                motionLevelMs2 >= 0.12f
        return heldWithMicroMotion
    }
}

/**
 * Rastreador facial puntual 100% en dispositivo mediante `android.media.FaceDetector`:
 * - Cero dependencias adicionales, cero tamaño extra de APK y cero consumo de API/red.
 * - Abre la cámara frontal unos milisegundos cada X segundos y la libera de inmediato.
 */
class FaceGazeTracker(
    private val capturer: CameraFrameCapturer,
) {
    private var cachedDetector: FaceDetector? = null
    private var cachedW: Int = 0
    private var cachedH: Int = 0

    suspend fun sampleFaceGaze(): FaceGazeSample = withContext(Dispatchers.IO) {
        val bitmapRes = capturer.captureCompactFrontBitmap(maxDimension = 240, timeoutMs = 2_800L)
        val bitmap = bitmapRes.getOrElse { err ->
            return@withContext FaceGazeSample.Skipped(err.message ?: "Cámara frontal no disponible")
        }
        try {
            val w = bitmap.width
            val h = bitmap.height
            if (w < 32 || h < 32) {
                return@withContext FaceGazeSample.NoFace
            }
            val detector = if (cachedDetector != null && cachedW == w && cachedH == h) {
                cachedDetector!!
            } else {
                FaceDetector(w, h, 2).also {
                    cachedDetector = it
                    cachedW = w
                    cachedH = h
                }
            }
            val faces = arrayOfNulls<FaceDetector.Face>(2)
            val foundCount = runCatching { detector.findFaces(bitmap, faces) }.getOrDefault(0)
            if (foundCount <= 0) {
                return@withContext FaceGazeSample.NoFace
            }
            val best = faces.take(foundCount)
                .filterNotNull()
                .maxByOrNull { it.confidence() }
                ?: return@withContext FaceGazeSample.NoFace

            val conf = best.confidence()
            if (conf < 0.30f) {
                return@withContext FaceGazeSample.NoFace
            }
            val mid = PointF()
            best.getMidPoint(mid)
            val (gx, gy) = FaceGazeMath.mapFaceToGaze(
                midX = mid.x,
                midY = mid.y,
                frameWidth = w,
                frameHeight = h,
                mirroredFront = true,
            )
            FaceGazeSample.Found(targetX = gx, targetY = gy, confidence = conf)
        } finally {
            bitmap.recycle()
        }
    }
}
