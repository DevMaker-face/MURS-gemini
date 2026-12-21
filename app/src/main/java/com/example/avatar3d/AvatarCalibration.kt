package com.example.avatar3d

import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2

/**
 * Ángulo de reposo de un brazo a partir de la dirección hueso -> antebrazo,
 * proyectada en el plano frontal XY del mundo. Convención del renderer:
 * 0° = colgando, +90° = extendido hacia la izquierda (+X), -90° = derecha (-X).
 * Devuelve null si la dirección es degenerada o inválida.
 */
internal fun armRestAngleFromDirection(
    upperX: Float,
    upperY: Float,
    lowerX: Float,
    lowerY: Float,
): Float? {
    val dx = lowerX - upperX
    val dy = lowerY - upperY
    if (!dx.isFinite() || !dy.isFinite() || dx * dx + dy * dy < 1e-6f) return null
    return Math.toDegrees(atan2(dx.toDouble(), -dy.toDouble())).toFloat()
}

/**
 * Lo que el renderer verificó al cargar un avatar (Fase calibración): qué huesos
 * responden de verdad, qué puede expresar el rostro y cómo están de reposo los
 * brazos. Se produce al cargar CUALQUIER avatar (incorporado o personalizado) y
 * se inyecta en el prompt de MUR para que no comande lo que no existe.
 */
data class AvatarCalibration(
    val discoveredBones: List<String>,
    val missingBones: List<String>,
    val facialMorphs: List<String>,
    val visemeCount: Int,
    val armRestAngleL: Float,
    val armRestAngleR: Float,
    val heightMeters: Float,
    /** El archivo pide calibración guiada (lados/frente dudosos o esqueleto incompleto). */
    val needsTraining: Boolean = false,
    /** Identidad del avatar calibrado (para emparejar el fin de carga sin carreras). */
    val customId: String? = null,
    val personaId: String? = null,
    /** Giro final aplicado en Y (incluye autocorrección si cargó de espaldas). */
    val appliedYawDegrees: Float = 0f,
    val autoYawCorrected: Boolean = false,
    /** Conteo bruto de morph targets en el archivo y bindings VRM resueltos. */
    val rawMorphTargetCount: Int = 0,
    val vrmExpressionBindCount: Int = 0,
) {
    /** Diferencia de reposo entre brazos espejados (simétrico = L + R ≈ 0). */
    val armRestAngleDelta: Float
        get() = abs(armRestAngleL + armRestAngleR)
}

/** Petición temporal de verificación guiada de rostro o articulaciones en el renderer. */
data class AvatarDiagnosticSession(
    val id: Long,
    val focus: String = "all",
)

/** Informe real emitido por el renderer tras comprobar los canales físicos y faciales. */
data class AvatarDiagnosticReport(
    val sessionId: Long,
    val focus: String,
    val avatarLabel: String,
    val discoveredBones: List<String>,
    val missingBones: List<String>,
    val rawMorphTargetCount: Int,
    val mappedMorphNames: List<String>,
    val vrmExpressionBindCount: Int,
    val eyeChannel: String,
    val mouthChannel: String,
    val blinkChannel: String,
    val bodySummary: String,
    val unmappedMorphSamples: List<String> = emptyList(),
) {
    fun summaryForBrain(): String = buildString {
        appendLine("Diagnóstico en vivo completado en avatar \"$avatarLabel\" (foco: $focus):")
        appendLine("- Ojos: $eyeChannel")
        appendLine("- Boca y habla: $mouthChannel")
        appendLine("- Parpadeo: $blinkChannel")
        appendLine("- Cuerpo: $bodySummary")
        appendLine(
            "- Métricas reales: ${discoveredBones.size} huesos activos; " +
                "${mappedMorphNames.size} morphs mapeados (brutos en archivo: $rawMorphTargetCount, recetas VRM: $vrmExpressionBindCount).",
        )
        if (unmappedMorphSamples.isNotEmpty()) {
            appendLine("- Morphs sin alias estándar detectados: ${unmappedMorphSamples.joinToString(", ")}")
        }
        val missingFace = buildList {
            if ("Sin " in eyeChannel) add("ojos")
            if ("Sin " in mouthChannel) add("boca")
            if ("Sin " in blinkChannel) add("parpadeo")
        }
        if (missingFace.isNotEmpty()) {
            append("Conclusión: este archivo no incluye canales animables para ${missingFace.joinToString(", ")}; ")
            append("si quieres expresividad completa puedo cambiar de avatar (avatar_set) o buscar uno con ARKit 52 / VRM completo (avatar_search).")
        } else {
            append("Conclusión: los canales de rostro y articulaciones probados están activos y respondieron en el modelo.")
        }
    }.trim()
}

/** Digest puro y testeable para el system prompt. */
object AvatarCalibrationDigest {

    /**
     * [orientationHint] y [needsTraining] los aporta el ViewModel desde el
     * avatar activo (el renderer no sabe si el archivo era VRM ni qué corrigió
     * la persona). Se mantienen fuera del renderer para no tocar el pipeline
     * de carga: el digest sigue siendo solo texto, como antes.
     */
    fun digest(
        calibration: AvatarCalibration,
        avatarLabel: String,
        orientationHint: String = "",
        needsTraining: Boolean = false,
    ): String = buildString {
        appendLine("TU CALIBRACIÓN ACTUAL — avatar \"$avatarLabel\" (verificado al cargar):")
        appendLine(
            "- Huesos reales que SÍ responden (${calibration.discoveredBones.size}): " +
                calibration.discoveredBones.joinToString(", "),
        )
        if (calibration.missingBones.isNotEmpty()) {
            appendLine(
                "- NO existen en este avatar (NO los comandes, se ignoran): " +
                    calibration.missingBones.joinToString(", "),
            )
        }
        appendLine(
            "- Rostro: " + (if (calibration.facialMorphs.isEmpty() && "Jaw" !in calibration.discoveredBones) {
                "sin morphs faciales ni hueso Jaw — evita comandar expresiones"
            } else {
                "expresiones disponibles: ${calibration.facialMorphs.joinToString(", ").ifBlank { "solo huesos" }}; " +
                    "visemas de habla: ${calibration.visemeCount}" +
                    if ("Jaw" in calibration.discoveredBones) "; hueso Jaw activo" else ""
            }),
        )
        appendLine(
            "- Brazos en reposo: L≈${calibration.armRestAngleL.toInt()}°, R≈${calibration.armRestAngleR.toInt()}° · " +
                "altura ≈ ${String.format(Locale.US, "%.2f", calibration.heightMeters)} m",
        )
        if (abs(calibration.armRestAngleDelta) > 25f) {
            appendLine(
                "- Brazos asimétricos en reposo (Δ≈${calibration.armRestAngleDelta.toInt()}°): " +
                    "puede ser mapeo de lado o base de pose distinta; no comandes todavía.",
            )
        }
        if (needsTraining || calibration.needsTraining) {
            appendLine("- ATENCIÓN: encaje/orientación dudoso; verifica con la persona antes de comandar poses.")
            // Fase 1: la única corrección disponible hoy es avatar_yaw. La
            // calibración guiada se anunciará aquí cuando su tool exista.
            appendLine("  Si se ve de espaldas, corrígelo con avatar_yaw(turn=\"flip\").")
            if (orientationHint.isNotBlank()) appendLine("  Motivo: ${orientationHint.take(160)}")
        }
        append(buildRigControlManual(calibration))
    }.trim()

    /**
     * Genera una guía compacta y universal ("qué mueve qué y cómo") filtrada a los
     * huesos y morphs REALES de este avatar, para que cualquier modelo seleccionado
     * (Gemini, GPT, Llama, Qwen, DeepSeek o local) genere movimientos humanos sin
     * inventar nombres ni invertir ejes.
     */
    private fun buildRigControlManual(calibration: AvatarCalibration): String {
        val bones = calibration.discoveredBones.toSet()
        val morphs = calibration.facialMorphs.toSet()
        if (bones.isEmpty() && morphs.isEmpty()) return ""

        fun present(vararg names: String): List<String> = names.filter { it in bones }

        val sb = StringBuilder()
        sb.appendLine()
        sb.appendLine("GUÍA EXACTA DE CONTROL DE ESTE AVATAR (radianes por defecto; también puedes añadir \"unit\":\"deg\"):")

        val headBones = present("Neck", "Head")
        if (headBones.isNotEmpty()) {
            sb.appendLine("- Cabeza (${headBones.joinToString("/")}): +x asiente/baja, -x sube; +y gira a TU izquierda, -y a TU derecha; +z ladea lateral.")
        }
        val eyeBones = present("LeftEye", "RightEye")
        if (eyeBones.isNotEmpty()) {
            sb.appendLine("- Ojos (${eyeBones.joinToString("/")}): +x mira abajo, -x arriba; +y izquierda, -y derecha (máx ±0.38 rad).")
        }
        if ("Jaw" in bones) {
            sb.appendLine("- Mandíbula (Jaw): +x abre boca hacia abajo (0.0..0.4 rad).")
        }
        val torsoBones = present("Hips", "Spine", "Spine1", "Spine2")
        if (torsoBones.isNotEmpty()) {
            sb.appendLine("- Torso (${torsoBones.joinToString("/")}): +x inclina adelante (empatía/escucha), -x abre el pecho atrás; +y gira izq, -y der; +z ladea (±0.35 rad).")
        }
        val shoulderBones = present("LeftShoulder", "RightShoulder")
        if (shoulderBones.isNotEmpty()) {
            sb.appendLine("- Hombros (${shoulderBones.joinToString("/")}): LeftShoulder +z sube, RightShoulder -z sube (encoger/expresar duda); -x encorva adelante.")
        }
        val armBones = present("LeftArm", "RightArm")
        if (armBones.isNotEmpty()) {
            sb.appendLine("- Brazos (${armBones.joinToString("/")}): ya caen relajados al cuerpo. -x levanta al frente (ej. -0.7), +y gira LeftArm adentro / RightArm afuera; LeftArm +z abre lateral (+0.6), RightArm -z abre lateral (-0.6).")
        }
        val elbowBones = present("LeftForeArm", "RightForeArm")
        if (elbowBones.isNotEmpty()) {
            sb.appendLine("- Codos (${elbowBones.joinToString("/")}): usa SOLO \"y\" (0.2..1.7 rad flexiona antebrazo hacia arriba). NO envíes x e y juntos ni valores negativos.")
        }
        val wristBones = present("LeftHand", "RightHand")
        if (wristBones.isNotEmpty()) {
            sb.appendLine("- Muñecas (${wristBones.joinToString("/")}): +x flexiona palma abajo, -x arriba; z inclina palma lateral (máx ±0.7 rad).")
        }
        val fingerCount = bones.count {
            it.startsWith("LeftHand") || it.startsWith("RightHand")
        } - wristBones.size
        if (fingerCount > 0) {
            sb.appendLine("- Dedos ($fingerCount huesos Thumb/Index/Middle/Ring/Pinky 1..3): +x 0.1..1.2 rad cierra hacia la palma (señalar: Index 0.0, resto 0.9..1.1).")
        }
        val legBones = present("LeftUpLeg", "RightUpLeg", "LeftLeg", "RightLeg", "LeftFoot", "RightFoot", "LeftToeBase", "RightToeBase")
        if (legBones.isNotEmpty()) {
            sb.appendLine("- Piernas (${legBones.joinToString("/")}): muslos (UpLeg) -x adelanta; rodillas (Leg) +x flexiona atrás; pies (Foot) ±0.4 rad (límites suaves).")
        }

        if (morphs.isNotEmpty()) {
            val brows = morphs.filter { it.startsWith("brow") }
            val eyes = morphs.filter { it.startsWith("eye") || it.startsWith("cheek") }
            val mouth = morphs.filter { it.startsWith("mouth") || it.startsWith("jaw") }
            val parts = buildList {
                if (brows.isNotEmpty()) add("cejas: ${brows.joinToString(",")}")
                if (eyes.isNotEmpty()) add("ojos/mejillas: ${eyes.joinToString(",")}")
                if (mouth.isNotEmpty()) add("boca: ${mouth.joinToString(",")}")
            }
            if (parts.isNotEmpty()) {
                sb.appendLine("- Músculos faciales (0.0..1.0): ${parts.joinToString(" | ")}.")
            }
        }

        // Recetas compactas de referencia usando únicamente huesos/morphs reales.
        val recipes = buildList {
            if ("RightArm" in bones && "RightForeArm" in bones) {
                val smileMorph = when {
                    "mouthSmileLeft" in morphs && "mouthSmileRight" in morphs ->
                        ",\"morphs\":{\"mouthSmileLeft\":0.45,\"mouthSmileRight\":0.45}"
                    "mouthSmile" in morphs -> ",\"morphs\":{\"mouthSmile\":0.5}"
                    else -> ""
                }
                add("Saludo natural: {\"name\":\"saludo\",\"bones\":{\"RightArm\":{\"x\":-0.55,\"y\":0.15,\"z\":-0.95},\"RightForeArm\":{\"y\":1.1,\"x\":0,\"z\":0}}$smileMorph}")
            }
            if ("Head" in bones && "RightArm" in bones && "RightForeArm" in bones) {
                val browMorph = if ("browInnerUp" in morphs) ",\"morphs\":{\"browInnerUp\":0.32}" else ""
                add("Pensativa: {\"name\":\"pensativa\",\"bones\":{\"Head\":{\"x\":-0.08,\"y\":0.14,\"z\":0.14},\"RightArm\":{\"x\":-0.72,\"y\":0.32,\"z\":-0.15},\"RightForeArm\":{\"y\":1.55,\"x\":0,\"z\":0}}$browMorph}")
            }
            if ("LeftArm" in bones && "LeftForeArm" in bones && "LeftHandIndex1" in bones) {
                add("Señalar suave: {\"name\":\"senalar\",\"bones\":{\"LeftArm\":{\"x\":-0.82,\"y\":-0.1,\"z\":0.28},\"LeftForeArm\":{\"y\":0.55,\"x\":0,\"z\":0},\"LeftHandIndex1\":{\"x\":0.02,\"y\":0,\"z\":0},\"LeftHandMiddle1\":{\"x\":1.0,\"y\":0,\"z\":0}}}")
            }
        }
        if (recipes.isNotEmpty()) {
            sb.appendLine("- Ejemplos válidos (ajústalos con asimetría humana; la respiración y el peso los añade el cuerpo):")
            recipes.forEach { sb.appendLine("  • $it") }
        }
        return sb.toString().trimEnd()
    }
}