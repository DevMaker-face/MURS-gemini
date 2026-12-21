package com.example

import com.example.data.LimbMovementAnalyzer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lectura de vuelta de extremidades: describe movimiento real o la ausencia de efecto. */
class LimbMovementAnalyzerTest {

    @Test
    fun `sin lecturas no fabrica observacion`() {
        assertTrue(LimbMovementAnalyzer.describe(null, null).isBlank())
        assertTrue(LimbMovementAnalyzer.describe(emptyMap(), emptyMap()).isBlank())
        assertTrue(LimbMovementAnalyzer.describe(null, mapOf("LeftHand" to floatArrayOf(1f, 2f, 3f))).isBlank())
    }

    @Test
    fun `detecta extremidades que se movieron y la maxima distancia`() {
        val before = mapOf(
            "LeftHand" to floatArrayOf(0f, 0f, 0f),
            "RightHand" to floatArrayOf(0f, 0f, 0f),
            "Head" to floatArrayOf(0f, 0f, 0f),
        )
        val after = mapOf(
            "LeftHand" to floatArrayOf(0.25f, 0f, 0f),
            "RightHand" to floatArrayOf(0f, 0.05f, 0f),
            "Head" to floatArrayOf(0f, 0f, 0f),
        )
        val report = LimbMovementAnalyzer.describe(before, after)
        assertTrue("LeftHand" in report)
        assertTrue("RightHand" in report)
        assertFalse("Head" in report)
        assertTrue("0.250 m" in report)
        assertFalse(LimbMovementAnalyzer.reportsNoMovement(report))
    }

    @Test
    fun `reporta honestamente cuando ninguna extremidad se movio`() {
        val before = mapOf("LeftHand" to floatArrayOf(0f, 0f, 0f), "Head" to floatArrayOf(0f, 0f, 0f))
        val after = mapOf("LeftHand" to floatArrayOf(0.002f, 0f, 0f), "Head" to floatArrayOf(0f, 0f, 0f))
        val report = LimbMovementAnalyzer.describe(before, after)
        assertTrue(LimbMovementAnalyzer.reportsNoMovement(report))
        assertTrue("NO se movieron" in report)
        assertTrue("Observación real" in report)
    }
}
