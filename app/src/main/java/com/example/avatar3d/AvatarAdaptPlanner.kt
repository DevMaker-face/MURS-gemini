package com.example.avatar3d

import com.example.domain.BoneRotation
import com.example.domain.BodyPose
import com.example.domain.Emotion

/**
 * Planifica la pose de la "adaptación autónoma" (`avatar_adapt`) a partir de un
 * objetivo en lenguaje natural, usando SOLO huesos y morphs que el avatar actual
 * tiene verificados en su calibración ([AvatarCalibration.discoveredBones] /
 * [AvatarCalibration.facialMorphs]).
 *
 * Es lógica pura y testeable: no toca el renderer, el estado ni la red. Su trabajo
 * es cerrar el lazo "observar → corregir" de forma honesta: observa la calibración
 * real del avatar (qué huesos/morphs responden) y corrige la pose para que sólo
 * comande lo que de verdad existe, reportando lo que no pudo lograr en vez de
 * fingir éxito.
 */
object AvatarAdaptPlanner {

    /** Quita diacríticos para que "sonríe", "adiós" o "señal" casen con sus stems. */
    private fun stripAccents(text: String): String =
        java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD)
            .filter { it.code !in 0x300..0x36F }

    data class Plan(
        val intent: String,
        val pose: BodyPose?,
        val emotion: Emotion?,
        val appliedBones: List<String>,
        val missingBones: List<String>,
        val appliedMorphs: List<String>,
        val missingMorphs: List<String>,
        val notes: List<String>,
    ) {
        /** True si la pose se pudo aplicar y no quedó ningún hueso pedido fuera. */
        val fullyAchieved: Boolean
            get() = pose != null && missingBones.isEmpty() &&
                (appliedBones.isNotEmpty() || appliedMorphs.isNotEmpty())
    }

    fun plan(
        goal: String,
        discoveredBones: Collection<String>,
        facialMorphs: Collection<String>,
    ): Plan {
        val bones = discoveredBones.toSet()
        val morphs = facialMorphs.toSet()
        val lower = stripAccents(goal).lowercase()

        val appliedBones = mutableListOf<String>()
        val missingBones = mutableListOf<String>()
        val appliedMorphs = mutableListOf<String>()
        val missingMorphs = mutableListOf<String>()
        val notes = mutableListOf<String>()
        val rot = mutableMapOf<String, BoneRotation>()
        val morphValues = mutableMapOf<String, Float>()
        var emotion: Emotion? = null
        var intent = "expresion"

        fun bone(name: String, x: Float = 0f, y: Float = 0f, z: Float = 0f): Boolean {
            return if (name in bones) {
                rot[name] = BoneRotation(x, y, z)
                appliedBones += name
                true
            } else {
                if (name !in missingBones) missingBones += name
                false
            }
        }

        /**
         * Aplica un morph si el avatar lo tiene. Los morphs faciales son adornos: si
         * no existen NO se marcan como limitación (la emoción y la pose transportan la
         * intención). Un objetivo puramente facial sin morphs quedará sin pose y se
         * reportará con honestidad.
         */
        fun morph(name: String, v: Float) {
            if (name in morphs) {
                morphValues[name] = v
                appliedMorphs += name
            }
        }

        /** Levanta un brazo (y flexiona su antebrazo si existe). Devuelve si pudo. */
        fun raiseArm(upper: String, fore: String, ux: Float, uy: Float, uz: Float, foreY: Float): Boolean {
            if (upper !in bones) {
                if (upper !in missingBones) missingBones += upper
                return false
            }
            rot[upper] = BoneRotation(ux, uy, uz)
            appliedBones += upper
            if (fore in bones) {
                rot[fore] = BoneRotation(0f, foreY, 0f)
                appliedBones += fore
            }
            return true
        }

        fun smile(amount: Float = 0.45f) {
            val hasLeft = "mouthSmileLeft" in morphs
            val hasRight = "mouthSmileRight" in morphs
            when {
                hasLeft || hasRight -> {
                    if (hasLeft) morph("mouthSmileLeft", amount)
                    if (hasRight) morph("mouthSmileRight", amount)
                }
                "mouthSmile" in morphs -> morph("mouthSmile", amount)
            }
        }

        when {
            listOf("cruzad", "cruzar los brazos", "brazos cruz").any { it in lower } -> {
                intent = "brazos_cruzados"
                bone("LeftArm", -0.35f, 0.55f, -0.5f)
                bone("RightArm", -0.35f, -0.55f, 0.5f)
                emotion = Emotion.NEUTRAL
            }

            listOf("salud", "adiós", "adios", "chau", "hola con la mano", "hola con mano").any { it in lower } -> {
                intent = "saludo"
                val rightUp = raiseArm("RightArm", "RightForeArm", -0.5f, 0.15f, -0.9f, 1.1f)
                if (!rightUp) {
                    val leftUp = raiseArm("LeftArm", "LeftForeArm", -0.5f, -0.15f, 0.9f, 1.1f)
                    when {
                        leftUp -> notes += "Saludé con el brazo izquierdo (el derecho no existe en este avatar)."
                        else -> notes += "Este avatar no tiene brazos que levantar para saludar."
                    }
                }
                smile()
                emotion = Emotion.HAPPY
            }

            listOf("brazos abiertos", "abrir los brazos", "abre los brazos", "bienvenid", "recibir").any { it in lower } -> {
                intent = "brazos_abiertos"
                bone("LeftArm", -0.3f, 0f, 0.75f)
                bone("RightArm", -0.3f, 0f, -0.75f)
                smile(0.35f)
                emotion = Emotion.HAPPY
            }

            listOf("pensar", "pensando", "reflexion", "meditando", "dudando").any { it in lower } -> {
                intent = "pensativa"
                bone("Head", -0.08f, 0.14f, 0.14f)
                if (!raiseArm("RightArm", "RightForeArm", -0.7f, 0.3f, -0.15f, 1.5f)) {
                    raiseArm("LeftArm", "LeftForeArm", -0.7f, -0.3f, 0.15f, 1.5f)
                }
                emotion = Emotion.NEUTRAL
            }

            listOf("señal", "senal", "apunta", "indic", "mostrar").any { it in lower } -> {
                intent = "senalar"
                if (!raiseArm("RightArm", "RightForeArm", -0.9f, 0.1f, -0.3f, 0.3f)) {
                    raiseArm("LeftArm", "LeftForeArm", -0.9f, -0.1f, 0.3f, 0.3f)
                }
                bone("RightHandIndex1", 0.05f)
                bone("LeftHandIndex1", 0.05f)
                emotion = Emotion.NEUTRAL
            }

            listOf("sonri", "sonris", "feliz", "alegri", "alegr", "content", "dich", "gozo").any { it in lower } -> {
                intent = "sonrisa"
                smile(0.55f)
                morph("cheekSquintLeft", 0.3f)
                morph("cheekSquintRight", 0.3f)
                emotion = Emotion.HAPPY
            }

            listOf("triste", "tristic", "llorar", "deca", "melanc").any { it in lower } -> {
                intent = "tristeza"
                emotion = Emotion.SAD
                morph("mouthFrownLeft", 0.4f)
                morph("mouthFrownRight", 0.4f)
                morph("browInnerUp", 0.3f)
                bone("Head", 0.18f, 0f, 0f)
            }

            listOf("coraz", "amor", "quiero", "cariñ", "carin", "abrazo", "ternur").any { it in lower } -> {
                intent = "cariño"
                emotion = Emotion.LOVE
                smile(0.3f)
                bone("LeftArm", -0.4f, 0.5f, 0.2f)
                bone("RightArm", -0.4f, -0.5f, -0.2f)
            }

            listOf("asint", "asient", "afirmativo", "confirm", "dicen que sí", "dice que si").any { it in lower } -> {
                intent = "asentir"
                bone("Head", 0.2f, 0f, 0f)
                bone("Neck", 0.1f, 0f, 0f)
                emotion = Emotion.NEUTRAL
            }

            listOf("negar", "niegue", "negative", "negativo", "cabecear", "shake").any { it in lower } -> {
                intent = "negar"
                bone("Head", -0.12f, 0.25f, 0f)
                emotion = Emotion.NEUTRAL
            }

            listOf("reverencia", "inclin", "curtos", "saludo con la cabeza").any { it in lower } -> {
                intent = "reverencia"
                bone("Spine", 0.35f, 0f, 0f)
                bone("Spine1", 0.25f, 0f, 0f)
                bone("Head", 0.3f, 0f, 0f)
                emotion = Emotion.LOVE
            }

            else -> {
                intent = "pose_sutil"
                // Objetivo no reconocido: pose neutra expresiva mínima y honesta.
                bone("Head", -0.05f, 0.08f, 0.05f)
                notes += "No reconocí un gesto específico en \"$goal\"; apliqué una pose neutra expresiva."
                emotion = Emotion.NEUTRAL
            }
        }

        val pose = if (rot.isNotEmpty() || morphValues.isNotEmpty()) {
            BodyPose(
                name = "adapt_${intent.lowercase().replace(' ', '_')}",
                bones = rot,
                morphs = morphValues,
            )
        } else {
            null
        }

        if (pose == null) {
            notes += "La calibración de este avatar no incluye huesos ni morphs que permitan esta pose."
        }

        return Plan(
            intent = intent,
            pose = pose,
            emotion = emotion,
            appliedBones = appliedBones,
            missingBones = missingBones,
            appliedMorphs = appliedMorphs,
            missingMorphs = missingMorphs,
            notes = notes,
        )
    }
}
