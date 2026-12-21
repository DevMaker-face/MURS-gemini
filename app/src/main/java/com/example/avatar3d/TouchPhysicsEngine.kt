package com.example.avatar3d

import android.opengl.Matrix
import com.example.domain.TouchReactionSnapshot
import com.example.domain.TouchSpeed
import com.example.domain.TouchType
import com.example.domain.TouchZone
import com.google.android.filament.TransformManager
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.tan

data class BodyHitResult(
    val zone: TouchZone,
    val distanceNorm: Float,
)

internal data class ProjectedCapsule(
    val ax: Float,
    val ay: Float,
    val bx: Float,
    val by: Float,
    val radius: Float,
    val zone: TouchZone,
    val priorityBias: Float = 1.0f,
)

class ProjectedBodyHitMap internal constructor(
    private val aspect: Float,
    private val capsules: List<ProjectedCapsule>,
) {
    fun hitTest(u: Float, v: Float): BodyHitResult? {
        if (capsules.isEmpty()) return null
        val px = u * aspect
        val py = v
        val fingerPad = 0.022f

        var bestZone: TouchZone? = null
        var bestScore = Float.MAX_VALUE
        var bestDistRatio = Float.MAX_VALUE

        for (cap in capsules) {
            val d = distPointToSegment(px, py, cap.ax, cap.ay, cap.bx, cap.by)
            val hitRadius = cap.radius + fingerPad
            if (d <= hitRadius) {
                val ratio = (d / hitRadius.coerceAtLeast(0.005f)) * cap.priorityBias
                if (ratio < bestScore) {
                    bestScore = ratio
                    bestDistRatio = (d / hitRadius.coerceAtLeast(0.005f)).coerceIn(0f, 1f)
                    bestZone = cap.zone
                }
            }
        }
        return bestZone?.let { BodyHitResult(zone = it, distanceNorm = bestDistRatio) }
    }

    private fun distPointToSegment(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val abx = bx - ax
        val aby = by - ay
        val lenSq = abx * abx + aby * aby
        if (lenSq < 1e-7f) return hypot(px - ax, py - ay)
        val t = (((px - ax) * abx + (py - ay) * aby) / lenSq).coerceIn(0f, 1f)
        val cx = ax + abx * t
        val cy = ay + aby * t
        return hypot(px - cx, py - cy)
    }
}

class SpringChannel(
    private val stiffness: Float,
    private val damping: Float,
    private val minVal: Float,
    private val maxVal: Float,
) {
    var pos: Float = 0f
    var vel: Float = 0f
    var target: Float = 0f

    fun impulse(deltaVel: Float) {
        vel = (vel + deltaVel).coerceIn(-680f, 680f)
    }

    fun step(dt: Float) {
        val accel = -stiffness * (pos - target) - damping * vel
        vel += accel * dt
        pos = (pos + vel * dt).coerceIn(minVal, maxVal)
        if (abs(pos - target) < 0.03f && abs(vel) < 0.12f && abs(target) < 0.01f) {
            pos = 0f
            vel = 0f
        }
    }

    fun clearTargets() {
        target = 0f
    }
}

class TouchPhysicsSimulation {
    val headPitch = SpringChannel(stiffness = 70f, damping = 8.4f, minVal = -28f, maxVal = 28f)
    val headYaw = SpringChannel(stiffness = 68f, damping = 8.0f, minVal = -38f, maxVal = 38f)
    val headRoll = SpringChannel(stiffness = 66f, damping = 8.0f, minVal = -26f, maxVal = 26f)

    val spinePitch = SpringChannel(stiffness = 48f, damping = 7.2f, minVal = -20f, maxVal = 22f)
    val spineYaw = SpringChannel(stiffness = 46f, damping = 7.0f, minVal = -28f, maxVal = 28f)
    val spineRoll = SpringChannel(stiffness = 46f, damping = 7.0f, minVal = -18f, maxVal = 18f)

    val hipsYaw = SpringChannel(stiffness = 56f, damping = 8.2f, minVal = -18f, maxVal = 18f)
    val hipsRoll = SpringChannel(stiffness = 56f, damping = 8.2f, minVal = -14f, maxVal = 14f)

    val lShRoll = SpringChannel(stiffness = 58f, damping = 7.5f, minVal = -20f, maxVal = 28f)
    val lArmPitch = SpringChannel(stiffness = 38f, damping = 5.2f, minVal = -48f, maxVal = 48f)
    val lArmYaw = SpringChannel(stiffness = 40f, damping = 5.6f, minVal = -36f, maxVal = 36f)
    val lArmRoll = SpringChannel(stiffness = 38f, damping = 5.2f, minVal = -40f, maxVal = 55f)
    val lForeFlex = SpringChannel(stiffness = 48f, damping = 5.0f, minVal = -35f, maxVal = 50f)

    val rShRoll = SpringChannel(stiffness = 58f, damping = 7.5f, minVal = -28f, maxVal = 20f)
    val rArmPitch = SpringChannel(stiffness = 38f, damping = 5.2f, minVal = -48f, maxVal = 48f)
    val rArmYaw = SpringChannel(stiffness = 40f, damping = 5.6f, minVal = -36f, maxVal = 36f)
    val rArmRoll = SpringChannel(stiffness = 38f, damping = 5.2f, minVal = -55f, maxVal = 40f)
    val rForeFlex = SpringChannel(stiffness = 48f, damping = 5.0f, minVal = -35f, maxVal = 50f)

    val lLegPitch = SpringChannel(stiffness = 54f, damping = 7.8f, minVal = -22f, maxVal = 22f)
    val lLegRoll = SpringChannel(stiffness = 54f, damping = 7.8f, minVal = -18f, maxVal = 18f)
    val rLegPitch = SpringChannel(stiffness = 54f, damping = 7.8f, minVal = -22f, maxVal = 22f)
    val rLegRoll = SpringChannel(stiffness = 54f, damping = 7.8f, minVal = -18f, maxVal = 18f)

    private val allChannels = arrayOf(
        headPitch, headYaw, headRoll,
        spinePitch, spineYaw, spineRoll,
        hipsYaw, hipsRoll,
        lShRoll, lArmPitch, lArmYaw, lArmRoll, lForeFlex,
        rShRoll, rArmPitch, rArmYaw, rArmRoll, rForeFlex,
        lLegPitch, lLegRoll, rLegPitch, rLegRoll,
    )

    private var lastProcessedTs = 0L

    fun step(touch: TouchReactionSnapshot?, dt: Float, timeSec: Double) {
        for (ch in allChannels) ch.clearTargets()

        if (touch != null && touch.active && touch.onBody) {
            val isNewEvent = touch.timestampMillis != lastProcessedTs
            lastProcessedTs = touch.timestampMillis
            val intensity = touch.intensity.coerceIn(0.15f, 1f)
            val vx = touch.velocityX.coerceIn(-4.5f, 4.5f)
            val vy = touch.velocityY.coerceIn(-4.5f, 4.5f)
            val speedMag = touch.speedValue.coerceIn(0f, 5f)
            val isFast = touch.type == TouchType.SWIPE || touch.speed == TouchSpeed.FAST

            if (touch.type == TouchType.TICKLE) {
                val freqA = sin(timeSec * 22.0).toFloat()
                val freqB = sin(timeSec * 16.5 + 1.1).toFloat()
                headPitch.target = (-6f + freqA * 3.5f) * intensity
                headYaw.target = freqA * 13f * intensity
                headRoll.target = freqB * 9f * intensity
                spinePitch.target = -6.5f * intensity
                spineRoll.target = freqB * 5.5f * intensity
                lShRoll.target = (14f + freqA * 6f) * intensity
                rShRoll.target = -(14f + freqA * 6f) * intensity
                lArmRoll.target = -8f * intensity
                rArmRoll.target = 8f * intensity
                if (isNewEvent && speedMag > 0.25f) {
                    spineYaw.impulse(vx * 65f * dt * 60f)
                    headYaw.impulse(vx * 80f * dt * 60f)
                }
            } else if (touch.type == TouchType.TAP && isNewEvent) {
                // Crisp elastic poke recoil away from tapped region
                when (touch.zone) {
                    TouchZone.HEAD -> {
                        headPitch.impulse(195f * intensity)
                        headRoll.impulse((-touch.normalizedX * 140f) * intensity)
                    }
                    TouchZone.CHEEK_LEFT -> {
                        headYaw.impulse(-220f * intensity)
                        headRoll.impulse(130f * intensity)
                    }
                    TouchZone.CHEEK_RIGHT -> {
                        headYaw.impulse(220f * intensity)
                        headRoll.impulse(-130f * intensity)
                    }
                    TouchZone.NOSE_FACE, TouchZone.CHIN -> {
                        headPitch.impulse(-185f * intensity)
                    }
                    TouchZone.NECK -> {
                        headPitch.impulse(-130f * intensity)
                        lShRoll.impulse(90f * intensity)
                        rShRoll.impulse(-90f * intensity)
                    }
                    TouchZone.SHOULDER_LEFT, TouchZone.ARM_LEFT, TouchZone.HAND_LEFT -> {
                        lArmRoll.impulse(190f * intensity)
                        lForeFlex.impulse(160f * intensity)
                        lShRoll.impulse(110f * intensity)
                        spineYaw.impulse(-70f * intensity)
                    }
                    TouchZone.SHOULDER_RIGHT, TouchZone.ARM_RIGHT, TouchZone.HAND_RIGHT -> {
                        rArmRoll.impulse(-190f * intensity)
                        rForeFlex.impulse(160f * intensity)
                        rShRoll.impulse(-110f * intensity)
                        spineYaw.impulse(70f * intensity)
                    }
                    TouchZone.TORSO, TouchZone.ABDOMEN -> {
                        spinePitch.impulse(-175f * intensity)
                        headPitch.impulse(85f * intensity) // secondary head follow-through
                    }
                    TouchZone.HIPS -> {
                        hipsRoll.impulse((-touch.normalizedX * 135f) * intensity)
                    }
                    TouchZone.LEG_LEFT -> {
                        lLegPitch.impulse(-160f * intensity)
                        lLegRoll.impulse(90f * intensity)
                    }
                    TouchZone.LEG_RIGHT -> {
                        rLegPitch.impulse(-160f * intensity)
                        rLegRoll.impulse(-90f * intensity)
                    }
                }
            } else {
                // Continuous slide: combine soft attraction for slow caress + momentum impulse for movement/swipe
                if (!isFast) {
                    when (touch.zone) {
                        TouchZone.HEAD -> {
                            headRoll.target = (-touch.normalizedX * 11f).coerceIn(-11f, 11f) * intensity
                            headPitch.target = 5.5f * intensity
                            headYaw.target = (touch.normalizedX * 8f).coerceIn(-9f, 9f) * intensity
                        }
                        TouchZone.CHEEK_LEFT -> {
                            headRoll.target = 9.5f * intensity
                            headYaw.target = -12f * intensity
                            headPitch.target = 3.5f * intensity
                        }
                        TouchZone.CHEEK_RIGHT -> {
                            headRoll.target = -9.5f * intensity
                            headYaw.target = 12f * intensity
                            headPitch.target = 3.5f * intensity
                        }
                        TouchZone.CHIN, TouchZone.NECK -> {
                            headPitch.target = -7.5f * intensity
                        }
                        TouchZone.SHOULDER_LEFT, TouchZone.ARM_LEFT, TouchZone.HAND_LEFT -> {
                            lShRoll.target = -5f * intensity
                            lArmPitch.target = -10f * intensity
                            lForeFlex.target = 10f * intensity
                        }
                        TouchZone.SHOULDER_RIGHT, TouchZone.ARM_RIGHT, TouchZone.HAND_RIGHT -> {
                            rShRoll.target = 5f * intensity
                            rArmPitch.target = -10f * intensity
                            rForeFlex.target = 10f * intensity
                        }
                        else -> {
                            headPitch.target = 2.5f * intensity
                        }
                    }
                }

                // Directional physical force impulse scaled by real swipe velocity (vx, vy)
                if (isNewEvent && speedMag > 0.08f) {
                    val forceScale = if (isFast) 1.35f else 0.55f
                    val frameGain = (dt * 60f).coerceIn(0.4f, 1.8f) * forceScale
                    when (touch.zone) {
                        TouchZone.HEAD, TouchZone.CHEEK_LEFT, TouchZone.CHEEK_RIGHT, TouchZone.NOSE_FACE, TouchZone.CHIN -> {
                            headYaw.impulse(vx * 95f * frameGain)
                            headRoll.impulse(-vx * 68f * frameGain)
                            headPitch.impulse(vy * 82f * frameGain)
                            spineYaw.impulse(vx * 24f * frameGain)
                        }
                        TouchZone.NECK -> {
                            headYaw.impulse(vx * 72f * frameGain)
                            headPitch.impulse(vy * 60f * frameGain)
                            spineRoll.impulse(-vx * 36f * frameGain)
                        }
                        TouchZone.SHOULDER_LEFT, TouchZone.ARM_LEFT, TouchZone.HAND_LEFT -> {
                            lArmRoll.impulse(vx * 145f * frameGain)
                            lArmPitch.impulse(vy * 115f * frameGain)
                            lForeFlex.impulse((-vy * 105f - abs(vx) * 40f) * frameGain)
                            lShRoll.impulse((-vy * 55f + vx * 32f) * frameGain)
                            spineYaw.impulse(vx * 36f * frameGain)
                        }
                        TouchZone.SHOULDER_RIGHT, TouchZone.ARM_RIGHT, TouchZone.HAND_RIGHT -> {
                            rArmRoll.impulse(vx * 145f * frameGain)
                            rArmPitch.impulse(vy * 115f * frameGain)
                            rForeFlex.impulse((-vy * 105f - abs(vx) * 40f) * frameGain)
                            rShRoll.impulse((vy * 55f + vx * 32f) * frameGain)
                            spineYaw.impulse(vx * 36f * frameGain)
                        }
                        TouchZone.TORSO, TouchZone.ABDOMEN -> {
                            spineYaw.impulse(vx * 88f * frameGain)
                            spineRoll.impulse(-vx * 56f * frameGain)
                            spinePitch.impulse(vy * 72f * frameGain)
                            // Secondary head inertia lag
                            headYaw.impulse(-vx * 40f * frameGain)
                            headPitch.impulse(-vy * 32f * frameGain)
                        }
                        TouchZone.HIPS -> {
                            hipsYaw.impulse(vx * 74f * frameGain)
                            hipsRoll.impulse(-vx * 54f * frameGain)
                            spineRoll.impulse(vx * 26f * frameGain)
                        }
                        TouchZone.LEG_LEFT -> {
                            lLegRoll.impulse(vx * 92f * frameGain)
                            lLegPitch.impulse(vy * 96f * frameGain)
                            hipsRoll.impulse(-vx * 28f * frameGain)
                        }
                        TouchZone.LEG_RIGHT -> {
                            rLegRoll.impulse(vx * 92f * frameGain)
                            rLegPitch.impulse(vy * 96f * frameGain)
                            hipsRoll.impulse(-vx * 28f * frameGain)
                        }
                    }
                }
            }
        }

        for (ch in allChannels) {
            ch.step(dt)
        }
    }
}

class BodyProjectionUpdater {
    private val viewMat = FloatArray(16)
    private val projMat = FloatArray(16)
    private val viewProjMat = FloatArray(16)
    private val worldMat = FloatArray(16)
    private val inVec = FloatArray(4)
    private val outVec = FloatArray(4)
    private val projectedPts = HashMap<String, FloatArray>(24)
    private var tanHalfFov = 0.28f

    fun update(
        eyeX: Float,
        eyeY: Float,
        eyeZ: Float,
        targetY: Float,
        fovDeg: Float,
        aspect: Float,
        boneEntities: Map<String, Int>,
        headRestInv: FloatArray?,
        tm: TransformManager,
    ): ProjectedBodyHitMap {
        val safeAspect = aspect.coerceIn(0.3f, 3.0f)
        tanHalfFov = tan(Math.toRadians(fovDeg * 0.5)).toFloat().coerceAtLeast(0.05f)
        Matrix.setLookAtM(viewMat, 0, eyeX, eyeY, eyeZ, 0f, targetY, 0f, 0f, 1f, 0f)
        Matrix.perspectiveM(projMat, 0, fovDeg, safeAspect, 0.08f, 20.0f)
        Matrix.multiplyMM(viewProjMat, 0, projMat, 0, viewMat, 0)

        projectedPts.clear()
        val headWorld = FloatArray(16)
        var hasHead = false

        for ((name, entity) in boneEntities) {
            val inst = tm.getInstance(entity)
            if (inst == 0) continue
            tm.getWorldTransform(inst, worldMat)
            if (name == "Head") {
                System.arraycopy(worldMat, 0, headWorld, 0, 16)
                hasHead = true
            }
            projectPoint(worldMat[12], worldMat[13], worldMat[14], safeAspect)?.let {
                projectedPts[name] = it
            }
        }

        val capsules = ArrayList<ProjectedCapsule>(24)

        if (hasHead) {
            val hx = headWorld[12]
            val hy = headWorld[13]
            val hz = headWorld[14]

            // Orthonormalize headWorld rotation and remove rest orientation so axes are true world meters (+X left, +Y up, +Z forward)
            val headOrtho = FloatArray(16)
            Matrix.setIdentityM(headOrtho, 0)
            for (col in 0..2) {
                val base = col * 4
                val bx = headWorld[base]
                val by = headWorld[base + 1]
                val bz = headWorld[base + 2]
                val len = kotlin.math.sqrt(bx * bx + by * by + bz * bz).coerceAtLeast(1e-5f)
                headOrtho[base] = bx / len
                headOrtho[base + 1] = by / len
                headOrtho[base + 2] = bz / len
            }
            val headBasis = FloatArray(16)
            if (headRestInv != null) {
                Matrix.multiplyMM(headBasis, 0, headOrtho, 0, headRestInv, 0)
            } else {
                Matrix.setIdentityM(headBasis, 0)
            }

            val rx = headBasis[0]; val ry = headBasis[1]; val rz = headBasis[2]
            val ux = headBasis[4]; val uy = headBasis[5]; val uz = headBasis[6]
            val fx = headBasis[8]; val fy = headBasis[9]; val fz = headBasis[10]

            fun addHeadSphere(ox: Float, oy: Float, oz: Float, radiusM: Float, zone: TouchZone, bias: Float) {
                val p = projectPoint(hx + ox, hy + oy, hz + oz, safeAspect) ?: return
                val r = projectRadius(radiusM, p[2])
                capsules += ProjectedCapsule(p[0], p[1], p[0], p[1], r, zone, bias)
            }

            // Crown / hair
            addHeadSphere(ux * 0.145f, uy * 0.145f, uz * 0.145f, 0.105f, TouchZone.HEAD, 0.96f)
            // Left cheek (+X anatomical left) & Right cheek (-X anatomical right)
            addHeadSphere(
                rx * 0.058f + ux * 0.032f + fx * 0.055f,
                ry * 0.058f + uy * 0.032f + fy * 0.055f,
                rz * 0.058f + uz * 0.032f + fz * 0.055f,
                0.052f, TouchZone.CHEEK_LEFT, 0.85f,
            )
            addHeadSphere(
                -rx * 0.058f + ux * 0.032f + fx * 0.055f,
                -ry * 0.058f + uy * 0.032f + fy * 0.055f,
                -rz * 0.058f + uz * 0.032f + fz * 0.055f,
                0.052f, TouchZone.CHEEK_RIGHT, 0.85f,
            )
            // Nose / center face
            addHeadSphere(
                ux * 0.048f + fx * 0.085f,
                uy * 0.048f + fy * 0.085f,
                uz * 0.048f + fz * 0.085f,
                0.046f, TouchZone.NOSE_FACE, 0.82f,
            )
            // Chin
            addHeadSphere(
                -ux * 0.022f + fx * 0.068f,
                -uy * 0.022f + fy * 0.068f,
                -uz * 0.022f + fz * 0.068f,
                0.046f, TouchZone.CHIN, 0.85f,
            )
        }

        fun addBoneSegment(from: String, to: String, radiusM: Float, zone: TouchZone, bias: Float = 1.0f) {
            val a = projectedPts[from] ?: return
            val b = projectedPts[to] ?: return
            val r = projectRadius(radiusM, (a[2] + b[2]) * 0.5f)
            capsules += ProjectedCapsule(a[0], a[1], b[0], b[1], r, zone, bias)
        }

        fun addBoneSphere(name: String, radiusM: Float, zone: TouchZone, bias: Float = 1.0f) {
            val p = projectedPts[name] ?: return
            val r = projectRadius(radiusM, p[2])
            capsules += ProjectedCapsule(p[0], p[1], p[0], p[1], r, zone, bias)
        }

        addBoneSegment("Spine2", "Neck", 0.065f, TouchZone.NECK, 0.96f)
        addBoneSegment("Neck", "Head", 0.062f, TouchZone.NECK, 0.96f)
        addBoneSegment("Spine1", "Spine2", 0.145f, TouchZone.TORSO, 1.05f)
        addBoneSegment("Spine", "Spine1", 0.130f, TouchZone.ABDOMEN, 1.05f)
        addBoneSegment("Hips", "Spine", 0.145f, TouchZone.HIPS, 1.05f)

        addBoneSphere("LeftShoulder", 0.075f, TouchZone.SHOULDER_LEFT, 0.92f)
        addBoneSegment("LeftShoulder", "LeftArm", 0.068f, TouchZone.SHOULDER_LEFT, 0.92f)
        addBoneSegment("LeftArm", "LeftForeArm", 0.060f, TouchZone.ARM_LEFT, 0.90f)
        addBoneSegment("LeftForeArm", "LeftHand", 0.052f, TouchZone.ARM_LEFT, 0.90f)
        addBoneSphere("LeftHand", 0.060f, TouchZone.HAND_LEFT, 0.84f)

        addBoneSphere("RightShoulder", 0.075f, TouchZone.SHOULDER_RIGHT, 0.92f)
        addBoneSegment("RightShoulder", "RightArm", 0.068f, TouchZone.SHOULDER_RIGHT, 0.92f)
        addBoneSegment("RightArm", "RightForeArm", 0.060f, TouchZone.ARM_RIGHT, 0.90f)
        addBoneSegment("RightForeArm", "RightHand", 0.052f, TouchZone.ARM_RIGHT, 0.90f)
        addBoneSphere("RightHand", 0.060f, TouchZone.HAND_RIGHT, 0.84f)

        addBoneSegment("LeftUpLeg", "LeftLeg", 0.092f, TouchZone.LEG_LEFT, 0.96f)
        addBoneSegment("LeftLeg", "LeftFoot", 0.072f, TouchZone.LEG_LEFT, 0.96f)
        addBoneSegment("RightUpLeg", "RightLeg", 0.092f, TouchZone.LEG_RIGHT, 0.96f)
        addBoneSegment("RightLeg", "RightFoot", 0.072f, TouchZone.LEG_RIGHT, 0.96f)

        return ProjectedBodyHitMap(safeAspect, capsules)
    }

    private fun projectPoint(wx: Float, wy: Float, wz: Float, aspect: Float): FloatArray? {
        inVec[0] = wx
        inVec[1] = wy
        inVec[2] = wz
        inVec[3] = 1f
        Matrix.multiplyMV(outVec, 0, viewProjMat, 0, inVec, 0)
        val w = outVec[3]
        if (w <= 0.05f) return null
        val ndcX = outVec[0] / w
        val ndcY = outVec[1] / w
        val u = (ndcX + 1f) * 0.5f
        val v = (1f - ndcY) * 0.5f
        return floatArrayOf(u * aspect, v, w)
    }

    private fun projectRadius(radiusMeters: Float, clipW: Float): Float {
        return ((radiusMeters / (clipW.coerceAtLeast(0.15f) * tanHalfFov)) * 0.5f).coerceIn(0.015f, 0.25f)
    }
}
