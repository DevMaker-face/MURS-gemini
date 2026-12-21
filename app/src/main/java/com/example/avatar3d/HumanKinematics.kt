package com.example.avatar3d

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure, testable human-motion math helpers for MUR's 3D avatar.
 * Provides smooth gesture envelopes (attack -> breathing hold -> soft release),
 * second-order spring smoothing with organic follow-through (no robotic snaps),
 * elbow axis deduplication, and natural posture blending weights.
 */
object HumanKinematics {

    /**
     * Smooth gesture weight in [0f, 1f] with human ease-out attack,
     * subtle living sustain, and cosine release so gestures never pop on/off.
     */
    fun gestureEnvelope(elapsedSec: Float, durationSec: Float): Float {
        if (durationSec <= 0.05f || elapsedSec < 0f || elapsedSec >= durationSec) return 0f
        val attack = (durationSec * 0.22f).coerceIn(0.16f, 0.36f)
        val release = (durationSec * 0.30f).coerceIn(0.24f, 0.48f)
        val clampedReleaseStart = (durationSec - release).coerceAtLeast(attack)

        return when {
            elapsedSec < attack -> {
                val t = (elapsedSec / attack).coerceIn(0f, 1f)
                // Smooth ease-out cubic with tiny gentle anticipation
                1f - (1f - t) * (1f - t) * (1f - t)
            }
            elapsedSec < clampedReleaseStart -> {
                val sustainSpan = (clampedReleaseStart - attack).coerceAtLeast(0.01f)
                val u = (elapsedSec - attack) / sustainSpan
                // Subtle breathing pulse while holding a gesture so it stays alive
                (0.96f + 0.04f * sin(u * PI * 2.0).toFloat()).coerceIn(0.90f, 1f)
            }
            else -> {
                val t = ((elapsedSec - clampedReleaseStart) / release).coerceIn(0f, 1f)
                // Smooth cosine ease-in-out release back to relaxed posture
                (0.5f * (1f + cos(t * PI).toFloat())).coerceIn(0f, 1f)
            }
        }
    }

    /**
     * Computes elbow flexion from model pose inputs WITHOUT double-bending
     * when an LLM sends both x and y hints (takes the dominant axis instead of summing).
     */
    fun resolveElbowFlexionDeg(poseXDeg: Float, poseYDeg: Float, maxDeg: Float = 120f): Float {
        val sx = poseXDeg.coerceAtLeast(0f)
        val sy = poseYDeg
        val dominant = when {
            abs(sy) >= abs(sx) && abs(sy) > 0.5f -> sy
            sx > 0.5f -> sx
            else -> 0f
        }
        return dominant.coerceIn(-5f, maxDeg)
    }

    /**
     * Scales down background speaking/idle arm sway when the model intentionally
     * sent an explicit arm/hand pose so the LLM's choreography isn't fought by noise.
     */
    fun backgroundSwayAttenuation(hasExplicitPoseBone: Boolean, gestureWeight: Float): Float {
        val afterGesture = (1f - gestureWeight * 0.85f).coerceIn(0.15f, 1f)
        return if (hasExplicitPoseBone) afterGesture * 0.22f else afterGesture
    }

    /**
     * Smooth damped harmonic spring step for natural inertia, soft arrival,
     * and delicate human follow-through without oscillation instability.
     *
     * @param omega Natural angular frequency (rad/s): ~6-10 torso/hips, ~9-13 arms/head, ~18-26 eyes.
     * @param dampingRatio 1.0 = critically damped, 0.78-0.88 = slight organic overshoot, >1.0 = heavy/calm.
     */
    fun stepSpring(
        current: Float,
        velocity: Float,
        target: Float,
        omega: Float,
        dampingRatio: Float,
        dt: Float,
    ): Pair<Float, Float> {
        val safeDt = dt.coerceIn(0.0005f, 0.033f)
        // Semi-implicit Euler with sub-stepping for guaranteed stability at any refresh rate
        val subSteps = if (safeDt > 0.018f || omega > 16f) 2 else 1
        val h = safeDt / subSteps
        var x = current
        var v = velocity
        val k = omega * omega
        val c = 2f * dampingRatio * omega
        for (i in 0 until subSteps) {
            val acc = -k * (x - target) - c * v
            v += acc * h
            x += v * h
        }
        if (abs(x - target) < 0.015f && abs(v) < 0.06f) {
            return target to 0f
        }
        return x to v
    }

    /**
     * Computes natural counter-balance hip sway & subtle knee softening from weight shift,
     * preventing stiff "floating mannequin" posture during idle and speech.
     */
    fun naturalWeightShift(timeSec: Double, energy: Float): WeightShift {
        val amp = 0.65f + energy.coerceIn(0.2f, 1f) * 0.55f
        val yaw = (sin(timeSec * 0.34) * 0.62 + sin(timeSec * 0.57 + 1.1) * 0.38).toFloat() * 3.6f * amp
        val roll = (sin(timeSec * 0.27 + 0.4) * 0.68 + sin(timeSec * 0.49) * 0.32).toFloat() * 2.5f * amp
        // Slight weight-bearing knee softness alternates gently with lateral shift
        val kneeL = max(0f, -roll) * 1.15f
        val kneeR = max(0f, roll) * 1.15f
        return WeightShift(
            hipsYawDeg = yaw * 0.6f,
            hipsRollDeg = roll * 0.7f,
            spineYawDeg = -yaw * 0.45f,
            spineRollDeg = -roll * 0.5f,
            kneeLeftDeg = kneeL,
            kneeRightDeg = kneeR,
        )
    }

    /**
     * Returns subtle brow coupling to vertical eye/head gaze: humans lift brows
     * gently when looking upward and soften/lower slightly when looking downward.
     */
    fun gazeBrowCoupling(gazePitchDeg: Float): Pair<Float, Float> {
        val up = ((-gazePitchDeg) / 28f).coerceIn(0f, 0.28f)
        val down = (gazePitchDeg / 35f).coerceIn(0f, 0.16f)
        return up to down
    }

    /**
     * Returns a smooth organic micro-saccade offset pair bounded for natural, visible eye contact.
     */
    fun boundedSaccade(phaseA: Float, phaseB: Float, focusedOnUser: Boolean): Pair<Float, Float> {
        val yawRange = if (focusedOnUser) 6.5f else 13.0f
        val pitchRange = if (focusedOnUser) 4.0f else 8.0f
        return (phaseA * yawRange) to (phaseB * pitchRange)
    }

    /**
     * Synthesizes ARKit facial blendshape weights from a viseme and voice amplitude
     * so avatars with ARKit-52 (e.g. Google VALID VRM 1.0) without Oculus `viseme_*`
     * move mouth, jaw, and lips clearly during speech.
     */
    fun arkitMouthWeights(viseme: String, amplitude: Float): ArkitMouthShape {
        val a = amplitude.coerceIn(0f, 1f)
        if (a <= 0.015f || viseme == "sil") return ArkitMouthShape()
        return when (viseme) {
            "aa" -> ArkitMouthShape(
                jawOpen = (0.64f * a).coerceIn(0f, 0.85f),
                mouthOpen = 0.56f * a,
                mouthFunnel = 0.12f * a,
            )
            "O" -> ArkitMouthShape(
                jawOpen = 0.44f * a,
                mouthOpen = 0.38f * a,
                mouthFunnel = 0.64f * a,
                mouthPucker = 0.32f * a,
            )
            "U" -> ArkitMouthShape(
                jawOpen = 0.22f * a,
                mouthFunnel = 0.32f * a,
                mouthPucker = 0.68f * a,
            )
            "E" -> ArkitMouthShape(
                jawOpen = 0.38f * a,
                mouthOpen = 0.32f * a,
                mouthStretch = 0.44f * a,
                mouthSmile = 0.24f * a,
            )
            "I" -> ArkitMouthShape(
                jawOpen = 0.22f * a,
                mouthStretch = 0.52f * a,
                mouthSmile = 0.30f * a,
            )
            "PP" -> ArkitMouthShape(
                jawOpen = 0.02f,
                mouthClose = 0.65f * a,
            )
            "FF", "TH", "SS", "CH" -> ArkitMouthShape(
                jawOpen = 0.18f * a,
                mouthStretch = 0.24f * a,
            )
            else -> ArkitMouthShape(
                jawOpen = 0.30f * a,
                mouthOpen = 0.26f * a,
            )
        }
    }

    /**
     * Computes Jaw bone rotation (positive pitch opens downward) for rigs that
     * animate the mouth via a skeletal `Jaw` / `Bip01 Jaw` bone.
     */
    fun jawBoneSpeechPitchDeg(viseme: String, amplitude: Float, hasMorphMouth: Boolean): Float {
        val a = amplitude.coerceIn(0f, 1f)
        if (a <= 0.015f || viseme == "sil") return 0f
        val baseDeg = when (viseme) {
            "aa" -> 16.5f
            "O" -> 12.0f
            "E" -> 10.5f
            "U", "I" -> 6.5f
            "PP" -> 0.5f
            "FF", "SS", "TH" -> 4.0f
            else -> 8.0f
        }
        val scale = if (hasMorphMouth) 0.28f else 1.0f
        return (baseDeg * a * scale).coerceIn(0f, 22f)
    }

    /**
     * Converts eye yaw (+ = avatar looks left, - = right) and pitch (+ = down, - = up)
     * into ARKit eyeLook* and VRM look* expression weights in [0, 1].
     */
    fun eyeLookMorphWeights(eyeYawDeg: Float, eyePitchDeg: Float): EyeLookWeights {
        val lookLeft = (eyeYawDeg / 20f).coerceIn(0f, 1f)
        val lookRight = (-eyeYawDeg / 20f).coerceIn(0f, 1f)
        val lookUp = (-eyePitchDeg / 16f).coerceIn(0f, 1f)
        val lookDown = (eyePitchDeg / 16f).coerceIn(0f, 1f)
        return EyeLookWeights(
            lookLeft = lookLeft,
            lookRight = lookRight,
            lookUp = lookUp,
            lookDown = lookDown,
        )
    }

    data class ArkitMouthShape(
        val jawOpen: Float = 0f,
        val mouthOpen: Float = 0f,
        val mouthFunnel: Float = 0f,
        val mouthPucker: Float = 0f,
        val mouthStretch: Float = 0f,
        val mouthSmile: Float = 0f,
        val mouthClose: Float = 0f,
    )

    data class EyeLookWeights(
        val lookLeft: Float = 0f,
        val lookRight: Float = 0f,
        val lookUp: Float = 0f,
        val lookDown: Float = 0f,
    )

    data class WeightShift(
        val hipsYawDeg: Float,
        val hipsRollDeg: Float,
        val spineYawDeg: Float,
        val spineRollDeg: Float,
        val kneeLeftDeg: Float,
        val kneeRightDeg: Float,
    )
}
