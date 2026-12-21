package com.example.capabilities.avatars

/**
 * Puente entre rigs ajenos y el esqueleto de MUR (Fase avatares): los nombres
 * de huesos varían entre motores (Mixamo `mixamorigLeftHand`, Blender
 * `Hand.L`, VRM `J_Bip_C_Hips`…) y las poses de MUR usan SUS nombres
 * (Hips, Spine1, LeftForeArm…). Este mapeador normaliza nombres y los
 * traduce, para que un avatar con esqueleto pueda moverse con las poses que
 * MUR ya sabe. Puro y testeable.
 */
object BoneMapper {

    /**
     * Los 22 huesos centrales que usa el renderer de MUR (CORE_BONES); los 30
     * dedos también se mapean ([FINGER_ALIASES]) pero no puntúan cobertura.
     */
    val MUR_CORE_BONES = listOf(
        "Hips", "Spine", "Spine1", "Spine2", "Neck", "Head",
        "LeftEye", "RightEye",
        "LeftShoulder", "RightShoulder",
        "LeftArm", "RightArm", "LeftForeArm", "RightForeArm",
        "LeftHand", "RightHand",
        "LeftUpLeg", "RightUpLeg", "LeftLeg", "RightLeg",
        "LeftFoot", "RightFoot",
    )

    /** Dedos: LeftHandThumb1..3 … RightHandPinky1..3 (MUR/Mixamo/Blender/VRM). */
    private val FINGER_ALIASES: Map<String, String> = buildMap {
        val fingers = listOf("Thumb", "Index", "Middle", "Ring", "Pinky")
        for (finger in fingers) {
            val f = finger.lowercase()
            for (seg in 1..3) {
                // handthumb1 / thumb1 / handthumb01 / thumb01 (Mixamo lleva "Hand" en el nombre).
                listOf("$f$seg", "${f}0$seg", "hand$f$seg", "hand${f}0$seg").forEach { key ->
                    put("$key:left", "LeftHand$finger$seg")
                    put("$key:right", "RightHand$finger$seg")
                }
            }
        }
        // Segmentos VRM humanoid: metacarpal/proximal/intermediate/distal.
        put("thumbmetacarpal:left", "LeftHandThumb1")
        put("thumbmetacarpal:right", "RightHandThumb1")
        put("thumbproximal:left", "LeftHandThumb2")
        put("thumbproximal:right", "RightHandThumb2")
        put("thumbdistal:left", "LeftHandThumb3")
        put("thumbdistal:right", "RightHandThumb3")
        for (finger in listOf("Index", "Middle", "Ring", "Pinky")) {
            val f = finger.lowercase()
            put("${f}proximal:left", "LeftHand${finger}1")
            put("${f}proximal:right", "RightHand${finger}1")
            put("${f}intermediate:left", "LeftHand${finger}2")
            put("${f}intermediate:right", "RightHand${finger}2")
            put("${f}distal:left", "LeftHand${finger}3")
            put("${f}distal:right", "RightHand${finger}3")
            // VRoid: IndexFinger1_L / LittleFinger2_R …
            put("${f}finger1:left", "LeftHand${finger}1")
            put("${f}finger1:right", "RightHand${finger}1")
            put("${f}finger2:left", "LeftHand${finger}2")
            put("${f}finger2:right", "RightHand${finger}2")
            put("${f}finger3:left", "LeftHand${finger}3")
            put("${f}finger3:right", "RightHand${finger}3")
            put("littlefinger1:left", "LeftHandPinky1")
            put("littlefinger1:right", "RightHandPinky1")
            put("littlefinger2:left", "LeftHandPinky2")
            put("littlefinger2:right", "RightHandPinky2")
            put("littlefinger3:left", "LeftHandPinky3")
            put("littlefinger3:right", "RightHandPinky3")
        }
        // VRoid pulgar: Thumb0_L / Thumb1_L / Thumb2_L (Thumb0 ≈ primer segmento).
        put("thumb0:left", "LeftHandThumb1")
        put("thumb0:right", "RightHandThumb1")
        // VRoid estándar (J_Bip_L_Little1..3): el meñique se llama "Little".
        for (seg in 1..3) {
            put("little$seg:left", "LeftHandPinky$seg")
            put("little$seg:right", "RightHandPinky$seg")
        }
        // 3ds Max / Microsoft Rocketbox (Bip01 L Finger0..4, Finger01/02…).
        val bipFingers = listOf("Thumb", "Index", "Middle", "Ring", "Pinky")
        bipFingers.forEachIndexed { idx, finger ->
            put("finger$idx:left", "LeftHand${finger}1")
            put("finger$idx:right", "RightHand${finger}1")
            put("finger${idx}1:left", "LeftHand${finger}2")
            put("finger${idx}1:right", "RightHand${finger}2")
            put("finger${idx}2:left", "LeftHand${finger}3")
            put("finger${idx}2:right", "RightHand${finger}3")
        }
    }

    /**
     * Claves normalizadas (sin separadores, minúsculas, prefijos de rig fuera)
     * → nombre de hueso de MUR. Las claves con ":left"/":right" llevan lado.
     */
    private val ALIASES: Map<String, String> = buildMap {
        put("hips", "Hips")
        put("pelvis", "Hips")
        put("spine", "Spine")
        put("spine0", "Spine")
        put("spine00", "Spine")
        put("spine1", "Spine1")
        put("spine001", "Spine1")
        put("spine2", "Spine2")
        put("spine002", "Spine2")
        put("spine01", "Spine2")
        put("chest", "Spine2")
        put("upperchest", "Spine2")
        put("neck", "Neck")
        put("head", "Head")
        // Piernas en naming semántico VRM/Blender.
        put("lowerleg:left", "LeftLeg")
        put("lowerleg:right", "RightLeg")
        put("shoulder:left", "LeftShoulder")
        put("shoulder:right", "RightShoulder")
        put("clavicle:left", "LeftShoulder")
        put("clavicle:right", "RightShoulder")
        put("arm:left", "LeftArm")
        put("arm:right", "RightArm")
        put("upperarm:left", "LeftArm")
        put("upperarm:right", "RightArm")
        put("forearm:left", "LeftForeArm")
        put("forearm:right", "RightForeArm")
        put("lowerarm:left", "LeftForeArm")
        put("lowerarm:right", "RightForeArm")
        put("hand:left", "LeftHand")
        put("hand:right", "RightHand")
        // Codo/muñeca/tobillo/pie (rigs VRoid y de nombre semántico).
        put("elbow:left", "LeftForeArm")
        put("elbow:right", "RightForeArm")
        put("wrist:left", "LeftHand")
        put("wrist:right", "RightHand")
        put("knee:left", "LeftLeg")
        put("knee:right", "RightLeg")
        put("ankle:left", "LeftFoot")
        put("ankle:right", "RightFoot")
        put("toe:left", "LeftToeBase")
        put("toe:right", "RightToeBase")
        put("toe0:left", "LeftToeBase")
        put("toe0:right", "RightToeBase")
        put("toebase:left", "LeftToeBase")
        put("toebase:right", "RightToeBase")
        // Piernas: UpLeg/UpperLeg (muslo), Leg/LowerLeg (espinilla), Foot (pie).
        put("upleg:left", "LeftUpLeg")
        put("upleg:right", "RightUpLeg")
        put("upperleg:left", "LeftUpLeg")
        put("upperleg:right", "RightUpLeg")
        put("thigh:left", "LeftUpLeg")
        put("thigh:right", "RightUpLeg")
        put("leg:left", "LeftLeg")
        put("leg:right", "RightLeg")
        put("shin:left", "LeftLeg")
        put("shin:right", "RightLeg")
        put("calf:left", "LeftLeg")
        put("calf:right", "RightLeg")
        put("foot:left", "LeftFoot")
        put("foot:right", "RightFoot")
        // Ojos y huesos faciales (VRM jaw/eyes, Rocketbox Bip01, Blender/Mixamo).
        put("eye:left", "LeftEye")
        put("eye:right", "RightEye")
        put("eyeball:left", "LeftEye")
        put("eyeball:right", "RightEye")
        put("faceeye:left", "LeftEye")
        put("faceeye:right", "RightEye")
        put("jaw", "Jaw")
        put("lowerjaw", "Jaw")
        put("chin", "Jaw")
        put("tongue", "Tongue")
        put("tongue1", "Tongue")
        put("eyelid:left", "LeftUpperEyelid")
        put("eyelid:right", "RightUpperEyelid")
        put("uppereyelid:left", "LeftUpperEyelid")
        put("uppereyelid:right", "RightUpperEyelid")
        put("eyelidup:left", "LeftUpperEyelid")
        put("eyelidup:right", "RightUpperEyelid")
        put("eyelidupper:left", "LeftUpperEyelid")
        put("eyelidupper:right", "RightUpperEyelid")
        put("lidupper:left", "LeftUpperEyelid")
        put("lidupper:right", "RightUpperEyelid")
        put("lowereyelid:left", "LeftLowerEyelid")
        put("lowereyelid:right", "RightLowerEyelid")
        put("eyeliddown:left", "LeftLowerEyelid")
        put("eyeliddown:right", "RightLowerEyelid")
        put("eyelidlower:left", "LeftLowerEyelid")
        put("eyelidlower:right", "RightLowerEyelid")
    } + FINGER_ALIASES

    /** Nombre de hueso de MUR al que corresponde [jointName], o null. */
    fun murBoneFor(jointName: String): String? {
        val normalized = normalize(jointName)
        if (normalized.isEmpty()) return null
        val (base, side) = splitSide(normalized)
        if (side != null) {
            ALIASES["$base:$side"]?.let { return it }
        }
        return if (side == null) ALIASES[base] else null
    }

    /**
     * Detección de perfil VRoid (nombres como Thumb0_L, IndexFinger1_L o la
     * cadena leg/knee/ankle): en estos rigs "leg" es el MUSLO y "knee" la
     * espinilla — al revés que Mixamo. Puro y testeable.
     */
    fun isVroidProfile(jointNames: List<String>): Boolean {
        val normalized = jointNames.map { normalize(it) }
        return normalized.any { it.startsWith("thumb0") } ||
            normalized.any { it.contains("finger1l") || it.contains("finger1r") } ||
            (normalized.contains("leftleg") && normalized.contains("leftknee") && normalized.contains("leftankle"))
    }

    /**
     * Sobrescrituras del perfil VRoid: cadena de piernas (muslo/espinilla) y
     * pulgar Thumb0/1/2 → segmentos 1/2/3 de MUR.
     */
    private val VROID_OVERRIDES: Map<String, String> = buildMap {
        put("leg:left", "LeftUpLeg")
        put("leg:right", "RightUpLeg")
        put("knee:left", "LeftLeg")
        put("knee:right", "RightLeg")
        put("thumb0:left", "LeftHandThumb1")
        put("thumb0:right", "RightHandThumb1")
        put("thumb1:left", "LeftHandThumb2")
        put("thumb1:right", "RightHandThumb2")
        put("thumb2:left", "LeftHandThumb3")
        put("thumb2:right", "RightHandThumb3")
    }

    /** huesoDeMUR → nombreDelJointEnElGLB (el primer match gana; perfiles y tabla VRM lo ajustan). */
    fun mapToMur(
        jointNames: List<String>,
        vrmBoneOverrides: Map<String, String> = emptyMap(),
    ): Map<String, String> {
        val vroid = isVroidProfile(jointNames)
        // Rig VRoid estándar (J_Bip): tiene Chest Y UpperChest → Chest=Spine1, UpperChest=Spine2.
        // Sin UpperChest (ej: Rin), "Chest" único se queda en Spine2 (convención por defecto).
        val hasUpperChest = jointNames.any { normalize(it) == "upperchest" } ||
            vrmBoneOverrides.values.any { it == "Spine1" }
        val out = LinkedHashMap<String, String>()
        jointNames.forEach { joint ->
            vrmBoneOverrides[joint]?.let { vrmMur ->
                out.putIfAbsent(vrmMur, joint)
                return@forEach
            }
            val (base, side) = splitSide(normalize(joint))
            val key = if (side != null) "$base:$side" else base
            val override = when {
                vroid -> VROID_OVERRIDES[key]
                hasUpperChest && key == "chest" -> "Spine1"
                else -> null
            }
            (override ?: murBoneFor(joint))?.let { murBone -> out.putIfAbsent(murBone, joint) }
        }
        return out
    }

    /** Qué tan compatible es un esqueleto externo con las poses de MUR (0..1). */
    fun coverage(
        jointNames: List<String>,
        vrmBoneOverrides: Map<String, String> = emptyMap(),
    ): Double {
        if (jointNames.isEmpty() && vrmBoneOverrides.isEmpty()) return 0.0
        val mapped = mapToMur(jointNames, vrmBoneOverrides).keys.count { it in MUR_CORE_BONES }
        return mapped.toDouble() / MUR_CORE_BONES.size
    }

    /** Minúsculas, sin separadores ni prefijos de convención (Mixamo/VRM/VRoid/Bip01). */
    internal fun normalize(raw: String): String {
        var n = raw.trim().lowercase()
        n = n.replace("mixamorig:", "").replace("mixamorig", "")
        // 3ds Max / Microsoft Rocketbox: "Bip01 L UpperArm" / "Bip01_R_Thigh" / "Bip01 Pelvis"
        n = BIP01_SIDE_PREFIX.replace(n) { match ->
            if (match.groupValues[1] == "l") "left" else "right"
        }
        n = BIP01_CENTER_PREFIX.replace(n, "")
        n = RIG_COMMON_PREFIX.replace(n, "")
        // VRM/VRoid con guiones bajos: J_Bip_L_UpperArm → leftupperarm
        n = n.replace("j_bip_l_", "left").replace("j_bip_r_", "right")
        n = n.replace("j_bip_c_", "")
        n = n.replace("j_sec_l_", "left").replace("j_sec_r_", "right")
        n = n.replace("j_adv_l_", "left").replace("j_adv_r_", "right")
        n = n.replace("j_adj_l_", "left").replace("j_adj_r_", "right").replace("j_adj_c_", "")
        // Prefijos L_/R_ o _L_/_R_ en rigs custom (ej. L_UpperArm, def_l_forearm)
        n = SIDE_TOKEN_PREFIX.replace(n) { m -> if (m.groupValues[1] == "l") "left" else "right" }
        n = n.replace("_l_", "_left_").replace("_r_", "_right_")
        n = n.filter { it.isLetterOrDigit() }
        // Variantes aplanadas (JBipLUpperArm): primero los lados, luego el prefijo.
        n = n.replace("jbiplr", "right").replace("jbipl", "left").replace("jbipc", "")
        n = n.replace("jbip", "")
        return n
    }

    private val RIG_COMMON_PREFIX = Regex("^(?:cc_base_|def_|org_|mch_|character\\d+[_:])+")
    private val SIDE_TOKEN_PREFIX = Regex("^([lr])[_\\-.]+")
    private val BIP01_SIDE_PREFIX = Regex("^bip0?1[\\s_\\-]+([lr])[\\s_\\-]+")
    private val BIP01_CENTER_PREFIX = Regex("^bip0?1[\\s_\\-]+")

    /** Separa el lado (left/right) del nombre base de varias convenciones. */
    internal fun splitSide(normalized: String): Pair<String, String?> {
        if (normalized.startsWith("left") && normalized.length > 4) return normalized.removePrefix("left") to "left"
        if (normalized.startsWith("right") && normalized.length > 5) return normalized.removePrefix("right") to "right"
        if (normalized.endsWith("left") && normalized.length > 4) return normalized.removeSuffix("left") to "left"
        if (normalized.endsWith("right") && normalized.length > 5) return normalized.removeSuffix("right") to "right"
        if (normalized.length > 2 && (normalized.endsWith("l") || normalized.endsWith("r"))) {
            val side = if (normalized.endsWith("l")) "left" else "right"
            return normalized.dropLast(1) to side
        }
        return normalized to null
    }
}