package com.example.data

import java.util.Locale
import kotlin.math.sqrt

/**
 * Analiza la lectura de vuelta real de las extremidades (posición mundial en metros de
 * Head, manos, antebrazos, pies y cadera) antes y después de aplicar una pose.
 *
 * Es la "observación" del lazo observar→corregir: si las extremidades no se movieron de
 * verdad, lo dice en vez de fingir que la pose se aplicó.
 */
object LimbMovementAnalyzer {

    /** Umbral mínimo de desplazamiento (metros) para considerar que una extremidad se movió. */
    const val MIN_MOVEMENT_METERS = 0.01f

    const val NO_MOVEMENT_REPORT =
        "Observación real: las extremidades NO se movieron; la pose no produjo un cambio visible en el cuerpo."

    fun describe(
        before: Map<String, FloatArray>?,
        after: Map<String, FloatArray>?,
    ): String {
        if (before.isNullOrEmpty() || after.isNullOrEmpty()) return ""
        val moved = mutableListOf<String>()
        var maxMove = 0f
        for ((bone, posAfter) in after) {
            val posBefore = before[bone] ?: continue
            if (posBefore.size < 3 || posAfter.size < 3) continue
            val dx = posAfter[0] - posBefore[0]
            val dy = posAfter[1] - posBefore[1]
            val dz = posAfter[2] - posBefore[2]
            val dist = sqrt(dx * dx + dy * dy + dz * dz)
            if (dist > maxMove) maxMove = dist
            if (dist > MIN_MOVEMENT_METERS) {
                moved += "$bone (${String.format(Locale.US, "%.3f", dist)} m)"
            }
        }
        return if (moved.isEmpty()) {
            NO_MOVEMENT_REPORT
        } else {
            "Observación real de extremidades: se movieron ${moved.joinToString(", ")} " +
                "(máx ${String.format(Locale.US, "%.3f", maxMove)} m)."
        }
    }

    fun reportsNoMovement(report: String?): Boolean =
        report != null && NO_MOVEMENT_REPORT in report
}
