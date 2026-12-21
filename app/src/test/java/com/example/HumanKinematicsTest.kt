package com.example

import com.example.avatar3d.HumanKinematics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HumanKinematicsTest {

    @Test
    fun gestureEnvelope_rampsSmoothlyAndReleasesToZero() {
        assertEquals(0f, HumanKinematics.gestureEnvelope(-0.1f, 1.8f), 0.001f)
        assertEquals(0f, HumanKinematics.gestureEnvelope(0f, 1.8f), 0.001f)
        val early = HumanKinematics.gestureEnvelope(0.10f, 1.8f)
        val mid = HumanKinematics.gestureEnvelope(0.85f, 1.8f)
        val late = HumanKinematics.gestureEnvelope(1.65f, 1.8f)
        val end = HumanKinematics.gestureEnvelope(1.8f, 1.8f)

        assertTrue("Expected smooth ramp up, got $early", early in 0.45f..0.95f)
        assertTrue("Expected full sustained hold, got $mid", mid in 0.90f..1.0f)
        assertTrue("Expected soft release, got $late", late in 0.01f..0.45f)
        assertEquals(0f, end, 0.001f)
    }

    @Test
    fun resolveElbowFlexionDeg_doesNotDoubleBendWhenBothAxesPresent() {
        // LLM passes both x=45° and y=45°: must NOT sum to 90°
        val result = HumanKinematics.resolveElbowFlexionDeg(45f, 45f)
        assertEquals(45f, result, 0.01f)
        // Prefers Y when larger
        assertEquals(65f, HumanKinematics.resolveElbowFlexionDeg(20f, 65f), 0.01f)
        // Accepts X fallback when Y is zero
        assertEquals(50f, HumanKinematics.resolveElbowFlexionDeg(50f, 0f), 0.01f)
        // Rejects negative hyperextension on X fallback
        assertEquals(0f, HumanKinematics.resolveElbowFlexionDeg(-40f, 0f), 0.01f)
    }

    @Test
    fun backgroundSwayAttenuation_yieldsControlToExplicitPoseAndGestures() {
        assertEquals(1.0f, HumanKinematics.backgroundSwayAttenuation(false, 0f), 0.001f)
        assertTrue(HumanKinematics.backgroundSwayAttenuation(false, 1.0f) < 0.2f)
        assertTrue(HumanKinematics.backgroundSwayAttenuation(true, 0f) < 0.25f)
    }

    @Test
    fun stepSpring_convergesSmoothlyWithoutBlowingUp() {
        var pos = 0f
        var vel = 0f
        val target = 60f
        for (i in 0 until 90) {
            val (np, nv) = HumanKinematics.stepSpring(pos, vel, target, omega = 9.5f, dampingRatio = 0.86f, dt = 0.016f)
            pos = np
            vel = nv
            assertTrue("Spring diverged at frame $i: pos=$pos", pos.isFinite() && pos in -10f..80f)
        }
        assertEquals(target, pos, 0.5f)
    }

    @Test
    fun gazeBrowCoupling_liftsOnUpwardGazeAndSoftensDownward() {
        val (upLookUp, downLookUp) = HumanKinematics.gazeBrowCoupling(-14f)
        assertTrue(upLookUp > 0.1f)
        assertEquals(0f, downLookUp, 0.001f)

        val (upLookDown, downLookDown) = HumanKinematics.gazeBrowCoupling(14f)
        assertEquals(0f, upLookDown, 0.001f)
        assertTrue(downLookDown > 0.05f)
    }
}
