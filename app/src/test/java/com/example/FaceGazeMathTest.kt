package com.example

import com.example.capabilities.config.PowerProfile
import com.example.capabilities.sensors.DeviceOrientation
import com.example.capabilities.vision.FaceGazeMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceGazeMathTest {

    @Test
    fun mapFaceToGaze_mirrorsFrontCameraAndClampsSafely() {
        // User centered -> neutral gaze
        val (cx, cy) = FaceGazeMath.mapFaceToGaze(120f, 90f, frameWidth = 240, frameHeight = 180)
        assertEquals(0f, cx, 0.001f)
        assertEquals(0f, cy, 0.001f)

        // User moves to viewer's right (appears left on raw upright front camera image) -> positive gaze X
        val (rx, ry) = FaceGazeMath.mapFaceToGaze(60f, 135f, frameWidth = 240, frameHeight = 180, mirroredFront = true)
        assertTrue(rx > 0.5f)
        assertTrue(ry > 0.5f)

        // Extreme coordinates clamp inside [-1, 1]
        val (lx, ty) = FaceGazeMath.mapFaceToGaze(240f, 0f, frameWidth = 240, frameHeight = 180, gain = 2.5f)
        assertEquals(-1f, lx, 0.001f)
        assertEquals(-1f, ty, 0.001f)
    }

    @Test
    fun smoothing_deadzone_decay_andSmartGlanceIntervals_workAsExpected() {
        // Deadzone holds value steady against tiny noise
        val (dx, dy) = FaceGazeMath.smoothAndDeadzone(0.40f, -0.20f, 0.43f, -0.18f, alpha = 0.65f, deadzone = 0.04f)
        assertEquals(0.40f, dx, 0.001f)
        assertEquals(-0.20f, dy, 0.001f)

        // Meaningful movement interpolates smoothly
        val (mx, my) = FaceGazeMath.smoothAndDeadzone(0f, 0f, 0.8f, -0.6f, alpha = 0.5f, deadzone = 0.04f)
        assertEquals(0.4f, mx, 0.001f)
        assertEquals(-0.3f, my, 0.001f)

        // Decay relaxes toward center and snaps near zero
        val (rx, ry) = FaceGazeMath.decayTowardCenter(0.4f, 0.04f, factor = 0.5f, snapZeroThreshold = 0.03f)
        assertEquals(0.2f, rx, 0.001f)
        assertEquals(0f, ry, 0.001f)

        // Battery-safe Smart Glance intervals remain strictly within 15s..45s
        assertEquals(15_000L, FaceGazeMath.computeIntervalMs(PowerProfile.BALANCED, isConversing = true))
        assertEquals(15_000L, FaceGazeMath.computeIntervalMs(PowerProfile.ACTIVE, isConversing = false))
        assertEquals(25_000L, FaceGazeMath.computeIntervalMs(PowerProfile.BALANCED, isConversing = false))
        assertEquals(45_000L, FaceGazeMath.computeIntervalMs(PowerProfile.ECO, isConversing = false))

        // Configurable interval X seconds clamps inside [15s, 45s]
        assertEquals(15_000L, FaceGazeMath.computeIntervalMs(PowerProfile.BALANCED, isConversing = false, configuredIntervalSec = 5))
        assertEquals(30_000L, FaceGazeMath.computeIntervalMs(PowerProfile.BALANCED, isConversing = false, configuredIntervalSec = 30))
        assertEquals(45_000L, FaceGazeMath.computeIntervalMs(PowerProfile.BALANCED, isConversing = false, configuredIntervalSec = 90))
    }

    @Test
    fun smartGlanceGate_requiresPresenceOrRecentTouch_andSkipsCoveredOrStillDeskPhone() {
        val now = 1_000_000L

        // Blocked when phone is face down or covered by proximity sensor
        assertFalse(
            FaceGazeMath.shouldCaptureSmartGlance(
                sensorsEnabled = true,
                proximityNear = false,
                orientation = DeviceOrientation.FLAT_FACE_DOWN,
                motionLevelMs2 = 0.8f,
                lastMotionOrShakeAtMs = now - 1_000L,
                lastTouchOrInteractionAtMs = now - 1_000L,
                isConversing = false,
                nowMs = now,
            ),
        )
        assertFalse(
            FaceGazeMath.shouldCaptureSmartGlance(
                sensorsEnabled = true,
                proximityNear = true,
                orientation = DeviceOrientation.UPRIGHT,
                motionLevelMs2 = 0.5f,
                lastMotionOrShakeAtMs = now - 1_000L,
                lastTouchOrInteractionAtMs = now - 1_000L,
                isConversing = true,
                nowMs = now,
            ),
        )

        // Blocked when sitting still on a desk with no recent motion or touch
        assertFalse(
            FaceGazeMath.shouldCaptureSmartGlance(
                sensorsEnabled = true,
                proximityNear = false,
                orientation = DeviceOrientation.FLAT_FACE_UP,
                motionLevelMs2 = 0.01f,
                lastMotionOrShakeAtMs = now - 240_000L,
                lastTouchOrInteractionAtMs = now - 240_000L,
                isConversing = false,
                nowMs = now,
            ),
        )

        // Allowed when accelerometer/motion sensor sees recent user activity
        assertTrue(
            FaceGazeMath.shouldCaptureSmartGlance(
                sensorsEnabled = true,
                proximityNear = false,
                orientation = DeviceOrientation.UPRIGHT,
                motionLevelMs2 = 0.28f,
                lastMotionOrShakeAtMs = now - 12_000L,
                lastTouchOrInteractionAtMs = 0L,
                isConversing = false,
                nowMs = now,
            ),
        )

        // Allowed when screen touch or conversation occurred recently even if sensors are disabled
        assertTrue(
            FaceGazeMath.shouldCaptureSmartGlance(
                sensorsEnabled = false,
                proximityNear = null,
                orientation = DeviceOrientation.UNKNOWN,
                motionLevelMs2 = 0f,
                lastMotionOrShakeAtMs = 0L,
                lastTouchOrInteractionAtMs = now - 20_000L,
                isConversing = false,
                nowMs = now,
            ),
        )
    }
}
