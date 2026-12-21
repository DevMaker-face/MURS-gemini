package com.example.capabilities.avatars

/**
 * Alias de morphs de expresiones para rigs ajenos (VRM y similares, Fase avatares):
 * los nombres de VRoid/VRM (Blink, Joy, Angry, AA…) se resuelven a los nombres
 * globales de MUR (ARKit/visemas) para que la coreografía facial, las emociones
 * y el lipsync funcionen también con avatares personalizados. Puro: cualquier
 * otro nombre pasa tal cual (los avatares incorporados no se ven afectados).
 */
object AvatarMorphAliases {

    private val ALIASES: Map<String, String> = mapOf(
        // Expresiones base de VRM → morphs globales de MUR.
        "blink" to "eyeBlinkLeft",
        "blink_l" to "eyeBlinkLeft",
        "blink_r" to "eyeBlinkRight",
        "blinkleft" to "eyeBlinkLeft",
        "blinkright" to "eyeBlinkRight",
        "joy" to "mouthSmile",
        "happy" to "mouthSmile",
        "fun" to "mouthSmile",
        "relaxed" to "mouthSmile",
        "anger" to "browDownLeft",
        "angry" to "browDownLeft",
        "sorrow" to "mouthFrownLeft",
        "sad" to "mouthFrownLeft",
        "surprised" to "browInnerUp",
        "surprise" to "browInnerUp",
        // Mirada VRM 0.x / 1.0 (lookAt tipo BlendShape/expression).
        "lookup" to "lookUp",
        "lookdown" to "lookDown",
        "lookleft" to "lookLeft",
        "lookright" to "lookRight",
        // Visemas VRM (AA/IH/OU/EE/OH) → visemas de MUR (lipsync).
        "a" to "viseme_aa",
        "i" to "viseme_I",
        "u" to "viseme_U",
        "e" to "viseme_E",
        "o" to "viseme_O",
        "aa" to "viseme_aa",
        "oh" to "viseme_O",
        "ee" to "viseme_E",
        "ih" to "viseme_I",
        "ou" to "viseme_U",
        // ARKit 52 (normalización sin importar mayúsculas/minúsculas ni guiones bajos).
        "jawopen" to "jawOpen",
        "mouthopen" to "mouthOpen",
        "mouthclose" to "mouthClose",
        "mouthfunnel" to "mouthFunnel",
        "mouthpucker" to "mouthPucker",
        "mouthsmile" to "mouthSmile",
        "mouthsmileleft" to "mouthSmileLeft",
        "mouthsmileright" to "mouthSmileRight",
        "mouthfrownleft" to "mouthFrownLeft",
        "mouthfrownright" to "mouthFrownRight",
        "mouthstretchleft" to "mouthStretchLeft",
        "mouthstretchright" to "mouthStretchRight",
        "browinnerup" to "browInnerUp",
        "browouterupleft" to "browOuterUpLeft",
        "browouterupright" to "browOuterUpRight",
        "browdownleft" to "browDownLeft",
        "browdownright" to "browDownRight",
        "eyeblinkleft" to "eyeBlinkLeft",
        "eyeblinkright" to "eyeBlinkRight",
        "eyesclosed" to "eyesClosed",
        "eyesquintleft" to "eyeSquintLeft",
        "eyesquintright" to "eyeSquintRight",
        "eyewideleft" to "eyeWideLeft",
        "eyewideright" to "eyeWideRight",
        "eyelookinleft" to "eyeLookInLeft",
        "eyelookinright" to "eyeLookInRight",
        "eyelookoutleft" to "eyeLookOutLeft",
        "eyelookoutright" to "eyeLookOutRight",
        "eyelookupleft" to "eyeLookUpLeft",
        "eyelookupright" to "eyeLookUpRight",
        "eyelookdownleft" to "eyeLookDownLeft",
        "eyelookdownright" to "eyeLookDownRight",
        "cheeksquintleft" to "cheekSquintLeft",
        "cheeksquintright" to "cheekSquintRight",
        "cheekpuff" to "cheekPuff",
        // VRM/VRoid "vrc.*": parpadeos y visemas (variantes con guion bajo y con espacio).
        "vrc.blink_left" to "eyeBlinkLeft",
        "vrc.blink left" to "eyeBlinkLeft",
        "vrc.blink_right" to "eyeBlinkRight",
        "vrc.blink right" to "eyeBlinkRight",
        "vrc.lowerlid_left" to "eyeSquintLeft",
        "vrc.lowerlid left" to "eyeSquintLeft",
        "vrc.lowerlid_right" to "eyeSquintRight",
        "vrc.lowerlid right" to "eyeSquintRight",
        "vrc.v_aa" to "viseme_aa", "vrc.v aa" to "viseme_aa",
        "vrc.v_ch" to "viseme_CH", "vrc.v ch" to "viseme_CH",
        "vrc.v_dd" to "viseme_DD", "vrc.v dd" to "viseme_DD",
        "vrc.v_e" to "viseme_E", "vrc.v e" to "viseme_E",
        "vrc.v_ff" to "viseme_FF", "vrc.v ff" to "viseme_FF",
        "vrc.v_ih" to "viseme_I", "vrc.v ih" to "viseme_I",
        "vrc.v_kk" to "viseme_kk", "vrc.v kk" to "viseme_kk",
        "vrc.v_nn" to "viseme_nn", "vrc.v nn" to "viseme_nn",
        "vrc.v_oh" to "viseme_O", "vrc.v oh" to "viseme_O",
        "vrc.v_ou" to "viseme_U", "vrc.v ou" to "viseme_U",
        "vrc.v_pp" to "viseme_PP", "vrc.v pp" to "viseme_PP",
        "vrc.v_rr" to "viseme_RR", "vrc.v rr" to "viseme_RR",
        "vrc.v_sil" to "viseme_sil", "vrc.v sil" to "viseme_sil",
        "vrc.v_ss" to "viseme_SS", "vrc.v ss" to "viseme_SS",
        "vrc.v_th" to "viseme_TH", "vrc.v th" to "viseme_TH",
        // Expresiones VRoid (pack MTH/EYE/BRW).
        "mth joy" to "mouthSmile",
        "mth fun" to "mouthSmile",
        "mth angry" to "browDownLeft",
        "mth sorrow" to "mouthFrownLeft",
        "mth surprised" to "browInnerUp",
        "mth a" to "viseme_aa",
        "mth i" to "viseme_I",
        "mth u" to "viseme_U",
        "mth e" to "viseme_E",
        "mth o" to "viseme_O",
        "eye close" to "eyesClosed",
        "eye close l" to "eyeBlinkLeft",
        "eye close r" to "eyeBlinkRight",
        "brw angry" to "browDownLeft",
        "brw sorrow" to "browInnerUp",
        "brw surprised" to "browInnerUp",
        "brw joy" to "browOuterUpLeft",
    )

    /**
     * Prefijo de los morphs de capa facial de VRoid/UniGLTF
     * ("Face.M_F00_000_00_Fcl_ALL_Joy" → "all_joy").
     */
    private val VROID_PREFIX = Regex("^(?:face\\.m_f[\\d_]+?)?fcl_")

    /** Nombres cortos VRoid (tras quitar el prefijo) → morphs globales de MUR. */
    private val VROID_SHORT: Map<String, String> = mapOf(
        "all_joy" to "mouthSmile",
        "all_fun" to "mouthSmile",
        "mth_joy" to "mouthSmile",
        "mth_fun" to "mouthSmile",
        "all_angry" to "browDownLeft",
        "brw_angry" to "browDownLeft",
        "mth_angry" to "browDownLeft",
        "all_sorrow" to "mouthFrownLeft",
        "mth_sorrow" to "mouthFrownLeft",
        "all_surprised" to "browInnerUp",
        "brw_surprised" to "browInnerUp",
        "mth_surprised" to "browInnerUp",
        "eye_close" to "eyesClosed",
        "eye_close_l" to "eyeBlinkLeft",
        "eye_close_r" to "eyeBlinkRight",
        "eye_joy_l" to "eyeSquintLeft",
        "eye_joy_r" to "eyeSquintRight",
        "mth_a" to "viseme_aa",
        "mth_i" to "viseme_I",
        "mth_u" to "viseme_U",
        "mth_e" to "viseme_E",
        "mth_o" to "viseme_O",
        "mth_down" to "mouthOpen",
    )

    fun resolve(morphName: String): String {
        val normalized = morphName.trim().lowercase()
        ALIASES[normalized]?.let { return it }
        val compact = normalized.replace("_", "").replace("-", "").replace(" ", "")
        if (compact != normalized) {
            ALIASES[compact]?.let { return it }
        }
        VROID_SHORT[normalized.replace(VROID_PREFIX, "")]?.let { return it }
        return morphName
    }

    /**
     * Resuelve presets de VRM 0.x (`blendShapeGroups`) / VRM 1.0 (`VRMC_vrm.expressions`):
     * aquí `"blink"` representa parpadeo completo (ambos ojos), así que mapea a `eyesClosed`.
     */
    fun resolveVrmPreset(presetOrName: String): String {
        val normalized = presetOrName.trim().lowercase()
        if (normalized == "blink") return "eyesClosed"
        return resolve(presetOrName)
    }
}