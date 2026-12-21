package com.example

import com.example.capabilities.avatars.AvatarGlbInspector
import com.example.capabilities.avatars.AvatarMorphAliases
import com.example.capabilities.avatars.BoneMapper
import com.example.capabilities.avatars.CustomAvatar
import com.example.capabilities.avatars.CustomAvatarsJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas del sistema de avatares personalizados (Fase avatares): inspector
 * GLB puro con GLB sintéticos, mapeador de huesos entre rigs (Mixamo, Blender,
 * VRM) y codec del registro persistente.
 */
class AvatarSystemTest {

    // --- Constructor de GLB sintético ---

    private fun leInt(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte(),
    )

    private fun buildGlb(json: String): ByteArray {
        val raw = json.toByteArray(Charsets.UTF_8)
        val pad = (4 - raw.size % 4) % 4
        val chunk = raw + ByteArray(pad) { 0x20 }
        val total = 12 + 8 + chunk.size
        return leInt(0x46546C67) + leInt(2) + leInt(total) + leInt(chunk.size) + leInt(0x4E4F534A) + chunk
    }

    /**
     * Rig sintético con los 22 huesos centrales de MUR en convención Mixamo
     * (nodos 1..22; el 0 es la raíz).
     */
    private val mixamoRigJson = """
        {
          "asset": {"generator": "TestRig 1.0"},
          "scene": 0,
          "scenes": [{"nodes": [0]}],
          "nodes": [
            {"name": "Root", "children": [1]},
            {"name": "Hips"},
            {"name": "mixamorig:Spine"},
            {"name": "mixamorig:Spine1"},
            {"name": "mixamorig:Spine2"},
            {"name": "mixamorig:Neck"},
            {"name": "mixamorig:Head"},
            {"name": "LeftEye"},
            {"name": "RightEye"},
            {"name": "mixamorig:LeftShoulder"},
            {"name": "mixamorig:RightShoulder"},
            {"name": "mixamorig:LeftArm"},
            {"name": "mixamorig:RightArm"},
            {"name": "mixamorig:LeftForeArm"},
            {"name": "mixamorig:RightForeArm"},
            {"name": "mixamorig:LeftHand"},
            {"name": "mixamorig:RightHand"},
            {"name": "mixamorig:LeftUpLeg"},
            {"name": "mixamorig:RightUpLeg"},
            {"name": "mixamorig:LeftLeg"},
            {"name": "mixamorig:RightLeg"},
            {"name": "mixamorig:LeftFoot"},
            {"name": "mixamorig:RightFoot"}
          ],
          "meshes": [{"primitives": [{"attributes": {"POSITION": 0, "JOINTS": 1}, "targets": [{"POS": 1}]}]}],
          "skins": [{"joints": [1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22], "inverseBindMatrices": 0}],
          "animations": [{"name": "idle"}]
        }
    """

    // --- Inspector GLB ---

    @Test
    fun `valid glb with skeleton is fully inspected`() {
        val info = AvatarGlbInspector.inspect(buildGlb(mixamoRigJson))
        assertTrue(info.ok)
        assertTrue(info.hasSkeleton)
        assertEquals(22, info.jointNames.size)
        assertEquals("Hips", info.jointNames[0])
        assertEquals("mixamorig:RightFoot", info.jointNames[21])
        assertEquals(1, info.meshCount)
        assertEquals(1, info.morphTargetCount)
        assertEquals(1, info.animationCount)
        assertEquals("TestRig 1.0", info.generator)
    }

    @Test
    fun `garbage is rejected with readable errors`() {
        assertFalse(AvatarGlbInspector.inspect(ByteArray(4)).ok)
        assertTrue(AvatarGlbInspector.inspect(ByteArray(4)).error.contains("pequeño"))

        val notGlb = "no soy un glb válido en absoluto".toByteArray()
        val info = AvatarGlbInspector.inspect(notGlb)
        assertFalse(info.ok)
        assertTrue(info.error.contains("glTF"))

        // GLB con chunk JSON truncado.
        val truncated = buildGlb(mixamoRigJson).copyOf(30)
        assertFalse(AvatarGlbInspector.inspect(truncated).ok)

        // JSON roto dentro de un GLB estructuralmente válido.
        val broken = buildGlb("{esto no es json")
        val brokenInfo = AvatarGlbInspector.inspect(broken)
        assertFalse(brokenInfo.ok)
        assertTrue(brokenInfo.error.contains("JSON"))
    }

    @Test
    fun `glb without skeleton is valid but flagged`() {
        val json = """{"asset":{"generator":"G"},"meshes":[{"primitives":[{"attributes":{"POSITION":0}}]}],"nodes":[{"name":"Mesh"}]}"""
        val info = AvatarGlbInspector.inspect(buildGlb(json))
        assertTrue(info.ok)
        assertFalse(info.hasSkeleton)
        assertTrue(info.jointNames.isEmpty())
    }

    // --- Mapeador de huesos ---

    @Test
    fun `mixamo names map to MUR bones`() {
        assertEquals("Hips", BoneMapper.murBoneFor("mixamorigHips"))
        assertEquals("Hips", BoneMapper.murBoneFor("mixamorig:Hips"))
        assertEquals("LeftHand", BoneMapper.murBoneFor("mixamorig:LeftHand"))
        assertEquals("RightForeArm", BoneMapper.murBoneFor("mixamorigRightForeArm"))
        assertEquals("Spine1", BoneMapper.murBoneFor("mixamorig:Spine1"))
        assertEquals("LeftShoulder", BoneMapper.murBoneFor("mixamorigLeftShoulder"))
        assertEquals("LeftUpLeg", BoneMapper.murBoneFor("mixamorig:LeftUpLeg"))
        assertEquals("RightLeg", BoneMapper.murBoneFor("mixamorigRightLeg"))
        assertEquals("LeftFoot", BoneMapper.murBoneFor("mixamorigLeftFoot"))
    }

    @Test
    fun `blender and VRM conventions also map`() {
        assertEquals("LeftHand", BoneMapper.murBoneFor("Hand.L"))
        assertEquals("RightHand", BoneMapper.murBoneFor("hand_r"))
        assertEquals("Spine1", BoneMapper.murBoneFor("Spine.001"))
        assertEquals("Hips", BoneMapper.murBoneFor("J_Bip_C_Hips"))
        assertEquals("Head", BoneMapper.murBoneFor("head"))
        assertEquals("LeftShoulder", BoneMapper.murBoneFor("clavicle_left"))
        assertEquals("LeftArm", BoneMapper.murBoneFor("UpperArm.L"))
        assertEquals("LeftEye", BoneMapper.murBoneFor("EyeLeft"))
    }

    @Test
    fun `finger bones map to MUR finger naming`() {
        assertEquals("LeftHandThumb1", BoneMapper.murBoneFor("mixamorigLeftHandThumb1"))
        assertEquals("RightHandIndex2", BoneMapper.murBoneFor("mixamorig:RightHandIndex2"))
        assertEquals("LeftHandIndex1", BoneMapper.murBoneFor("Index1.l"))
        assertEquals("LeftHandThumb1", BoneMapper.murBoneFor("Thumb.01.l"))
        assertEquals("RightHandPinky3", BoneMapper.murBoneFor("pinky03_r"))
    }

    @Test
    fun `bones outside MUR's rig map to nothing`() {
        assertNull(BoneMapper.murBoneFor("tail_01"))
        assertNull(BoneMapper.murBoneFor("weapon_bone"))
        assertNull(BoneMapper.murBoneFor(""))
        assertNull(BoneMapper.murBoneFor("camera"))
    }

    @Test
    fun `coverage measures skeleton compatibility`() {
        val fullRig = AvatarGlbInspector.inspect(buildGlb(mixamoRigJson)).jointNames
        assertEquals(1.0, BoneMapper.coverage(fullRig), 0.001)
        assertEquals(2.0 / 22, BoneMapper.coverage(listOf("Hips", "Head")), 0.001)
        assertEquals(0.0, BoneMapper.coverage(emptyList()), 0.001)
        assertEquals(0.0, BoneMapper.coverage(listOf("tail_01", "weapon_bone")), 0.001)
        // Dedos no puntúan la cobertura de huesos centrales.
        assertEquals(0.0, BoneMapper.coverage(listOf("mixamorigLeftHandThumb1")), 0.001)
    }

    @Test
    fun `mapToMur keeps the first joint per MUR bone`() {
        val map = BoneMapper.mapToMur(listOf("Hand.L", "mixamorig:LeftHand", "Hips"))
        assertEquals("Hand.L", map["LeftHand"])
        assertEquals("Hips", map["Hips"])
        assertEquals(2, map.size)
    }

    // --- Registro persistente ---

    @Test
    fun `custom avatars json roundtrips and tolerates garbage`() {
        val avatars = listOf(
            CustomAvatar(id = "a1", name = "Chica Mixamo", fileName = "avatar_a1.glb", jointCount = 64, coverage = 0.85),
            CustomAvatar(id = "a2", name = "sin esqueleto", fileName = "avatar_a2.glb"),
        )
        val encoded = CustomAvatarsJson.encode(avatars)
        assertEquals(avatars, CustomAvatarsJson.decode(encoded))
        assertEquals(emptyList<CustomAvatar>(), CustomAvatarsJson.decode(""))
        assertEquals(emptyList<CustomAvatar>(), CustomAvatarsJson.decode("{dañado"))
    }

    @Test
    fun `full pipeline inspects and measures a synthetic rig`() {
        val info = AvatarGlbInspector.inspect(buildGlb(mixamoRigJson))
        assertTrue(info.ok)
        assertEquals(1.0, BoneMapper.coverage(info.jointNames), 0.001)
        val mapped = BoneMapper.mapToMur(info.jointNames)
        assertEquals("Hips", mapped["Hips"])
        assertEquals("mixamorig:LeftHand", mapped["LeftHand"])
        assertTrue(mapped.size >= 22)
    }

    // --- VRM (GLB + extensiones) ---

    @Test
    fun `vrm glb is detected as vrm format`() {
        val vrmJson = """
            {"asset":{"generator":"VRoid Studio"},
             "extensionsUsed":["VRM"],
             "extensions":{"VRM":{"exporterVersion":"0.0.0"}},
             "nodes":[{"name":"J_Bip_C_Hips"},{"name":"J_Bip_L_UpperArm"}],
             "skins":[{"joints":[0,1],"inverseBindMatrices":0}],
             "meshes":[{"primitives":[{"attributes":{"POSITION":0,"JOINTS":1,"WEIGHTS":2}}]}]}
        """
        val info = AvatarGlbInspector.inspect(buildGlb(vrmJson))
        assertTrue(info.ok)
        assertTrue(info.vrm)
        assertEquals(2, info.jointNames.size)

        // VRM 1.0 usa VRMC_vrm*.
        val vrm1Json = """{"asset":{"generator":"Unity"},"extensionsUsed":["VRMC_vrm","VRMC_materials_mtoon"],"nodes":[{"name":"Hips"}],"meshes":[]}"""
        assertTrue(AvatarGlbInspector.inspect(buildGlb(vrm1Json)).vrm)

        // Un GLB normal no es VRM.
        assertFalse(AvatarGlbInspector.inspect(buildGlb(mixamoRigJson)).vrm)
    }

    @Test
    fun `vrm and vroid bone names map to MUR bones`() {
        assertEquals("Hips", BoneMapper.murBoneFor("J_Bip_C_Hips"))
        assertEquals("Head", BoneMapper.murBoneFor("J_Bip_C_Head"))
        assertEquals("LeftArm", BoneMapper.murBoneFor("J_Bip_L_UpperArm"))
        assertEquals("LeftForeArm", BoneMapper.murBoneFor("J_Bip_L_LowerArm"))
        assertEquals("LeftHand", BoneMapper.murBoneFor("J_Bip_L_Hand"))
        assertEquals("LeftUpLeg", BoneMapper.murBoneFor("J_Bip_L_UpperLeg"))
        assertEquals("LeftLeg", BoneMapper.murBoneFor("J_Bip_L_LowerLeg"))
        assertEquals("LeftFoot", BoneMapper.murBoneFor("J_Bip_L_Foot"))
        // Nombres semánticos VRM.
        assertEquals("LeftArm", BoneMapper.murBoneFor("leftUpperArm"))
        assertEquals("Spine2", BoneMapper.murBoneFor("upperChest"))
        // Variantes aplanadas (sin guiones bajos).
        assertEquals("LeftArm", BoneMapper.murBoneFor("JBipLUpperArm"))
        assertEquals("Hips", BoneMapper.murBoneFor("JBipCHips"))
    }

    @Test
    fun `vrm finger segments map to MUR finger numbering`() {
        assertEquals("LeftHandThumb1", BoneMapper.murBoneFor("J_Bip_L_ThumbMetacarpal"))
        assertEquals("LeftHandThumb2", BoneMapper.murBoneFor("J_Bip_L_ThumbProximal"))
        assertEquals("LeftHandThumb3", BoneMapper.murBoneFor("J_Bip_L_ThumbDistal"))
        assertEquals("RightHandIndex1", BoneMapper.murBoneFor("J_Bip_R_IndexProximal"))
        assertEquals("LeftHandMiddle2", BoneMapper.murBoneFor("J_Bip_L_MiddleIntermediate"))
        assertEquals("RightHandPinky3", BoneMapper.murBoneFor("J_Bip_R_PinkyDistal"))
    }

    @Test
    fun `vrm expression morphs resolve to MUR global morph names`() {
        assertEquals("eyeBlinkLeft", AvatarMorphAliases.resolve("Blink"))
        assertEquals("mouthSmile", AvatarMorphAliases.resolve("Joy"))
        assertEquals("browDownLeft", AvatarMorphAliases.resolve("Angry"))
        assertEquals("mouthFrownLeft", AvatarMorphAliases.resolve("Sorrow"))
        assertEquals("viseme_aa", AvatarMorphAliases.resolve("AA"))
        assertEquals("viseme_O", AvatarMorphAliases.resolve("oh"))
        // Los nombres propios de MUR pasan tal cual (avaturn no se ve afectado).
        assertEquals("mouthSmileLeft", AvatarMorphAliases.resolve("mouthSmileLeft"))
        assertEquals("viseme_PP", AvatarMorphAliases.resolve("viseme_PP"))
    }

    // --- Nomenclatura VRoid (Rin.vrm incorporado) ---

    @Test
    fun `vroid semantic bone names map to MUR bones`() {
        assertEquals("LeftForeArm", BoneMapper.murBoneFor("Left elbow"))
        assertEquals("LeftHand", BoneMapper.murBoneFor("Left wrist"))
        assertEquals("LeftFoot", BoneMapper.murBoneFor("Left ankle"))
        assertEquals("LeftToeBase", BoneMapper.murBoneFor("Left toe"))
        assertEquals("Spine2", BoneMapper.murBoneFor("Chest"))
        assertEquals("LeftEye", BoneMapper.murBoneFor("Eye_L"))
        assertEquals("RightEye", BoneMapper.murBoneFor("Eye_R"))
        assertEquals("LeftLeg", BoneMapper.murBoneFor("Left leg"))
    }

    @Test
    fun `vroid finger naming maps to MUR fingers`() {
        assertEquals("LeftHandIndex1", BoneMapper.murBoneFor("IndexFinger1_L"))
        assertEquals("LeftHandIndex2", BoneMapper.murBoneFor("IndexFinger2_L"))
        assertEquals("RightHandMiddle3", BoneMapper.murBoneFor("MiddleFinger3_R"))
        assertEquals("LeftHandPinky1", BoneMapper.murBoneFor("LittleFinger1_L"))
        assertEquals("RightHandPinky2", BoneMapper.murBoneFor("LittleFinger2_R"))
        assertEquals("LeftHandThumb1", BoneMapper.murBoneFor("Thumb0_L"))
    }

    @Test
    fun `vroid profile maps leg to thigh and knee to shin`() {
        val vroidRig = listOf(
            "Hips", "Left leg", "Left knee", "Left ankle", "Left toe",
            "Thumb0_L", "Thumb1_L", "Thumb2_L", "IndexFinger1_L",
        )
        assertTrue(BoneMapper.isVroidProfile(vroidRig))
        val map = BoneMapper.mapToMur(vroidRig)
        assertEquals("Left leg", map["LeftUpLeg"])      // en VRoid "leg" es el muslo
        assertEquals("Left knee", map["LeftLeg"])       // y "knee" la espinilla
        assertEquals("Left ankle", map["LeftFoot"])
        assertEquals("Left toe", map["LeftToeBase"])
        assertEquals("Thumb0_L", map["LeftHandThumb1"]) // pulgar VRoid completo
        assertEquals("Thumb1_L", map["LeftHandThumb2"])
        assertEquals("Thumb2_L", map["LeftHandThumb3"])
        assertEquals("IndexFinger1_L", map["LeftHandIndex1"])
    }

    @Test
    fun `mixamo rigs keep the classic leg and thumb mapping`() {
        val mixamo = listOf(
            "Hips", "mixamorig:LeftUpLeg", "mixamorig:LeftLeg", "mixamorig:LeftFoot",
            "mixamorigLeftHandThumb1", "mixamorigLeftHandThumb2", "mixamorigLeftHandThumb3",
        )
        assertFalse(BoneMapper.isVroidProfile(mixamo))
        val map = BoneMapper.mapToMur(mixamo)
        assertEquals("mixamorig:LeftUpLeg", map["LeftUpLeg"])
        assertEquals("mixamorig:LeftLeg", map["LeftLeg"])
        assertEquals("mixamorigLeftHandThumb1", map["LeftHandThumb1"])
        assertEquals("mixamorigLeftHandThumb3", map["LeftHandThumb3"])
    }

    @Test
    fun `rin-style rig reaches near-full core coverage`() {
        // Rig completo de Rin.vrm (lo esencial): con perfil VRoid debe cubrir
        // 21 de los 22 huesos centrales (a Rin le falta Spine1 en su rig).
        val rin = listOf(
            "Hips", "Spine", "Chest", "Neck", "Head", "Eye_L", "Eye_R",
            "Left shoulder", "Right shoulder", "Left arm", "Right arm",
            "Left elbow", "Right elbow", "Left wrist", "Right wrist",
            "Left leg", "Right leg", "Left knee", "Right knee",
            "Left ankle", "Right ankle", "Left toe", "Right toe",
            "IndexFinger1_L", "IndexFinger1_R", "Thumb0_L", "Thumb0_R",
        )
        assertTrue(BoneMapper.isVroidProfile(rin))
        val coverage = BoneMapper.coverage(rin)
        assertTrue("cobertura inesperada: $coverage", coverage >= 20.0 / 22.0)
        val map = BoneMapper.mapToMur(rin)
        assertEquals("Left leg", map["LeftUpLeg"])
        assertEquals("Left knee", map["LeftLeg"])
    }

    @Test
    fun `standard vroid J_Bip bones map completely`() {
        assertEquals("LeftHandPinky1", BoneMapper.murBoneFor("J_Bip_L_Little1"))
        assertEquals("RightHandPinky3", BoneMapper.murBoneFor("J_Bip_R_Little3"))
        assertEquals("LeftToeBase", BoneMapper.murBoneFor("J_Bip_L_ToeBase"))
        assertEquals("LeftUpLeg", BoneMapper.murBoneFor("J_Bip_L_UpperLeg"))
        assertEquals("LeftLeg", BoneMapper.murBoneFor("J_Bip_L_LowerLeg"))
        assertEquals("LeftHandIndex2", BoneMapper.murBoneFor("J_Bip_L_Index2"))
        assertEquals("RightHandThumb3", BoneMapper.murBoneFor("J_Bip_R_Thumb3"))
        assertEquals("LeftArm", BoneMapper.murBoneFor("J_Bip_L_UpperArm"))
    }

    @Test
    fun `standard vroid torso uses Chest as Spine1 when UpperChest exists`() {
        val torso = listOf(
            "J_Bip_C_Hips", "J_Bip_C_Spine", "J_Bip_C_Chest",
            "J_Bip_C_UpperChest", "J_Bip_C_Neck", "J_Bip_C_Head",
        )
        val map = BoneMapper.mapToMur(torso)
        assertEquals("J_Bip_C_Spine", map["Spine"])
        assertEquals("J_Bip_C_Chest", map["Spine1"])
        assertEquals("J_Bip_C_UpperChest", map["Spine2"])
        // Sin UpperChest (rig como el de Rin), el Chest único va a Spine2.
        val rinMap = BoneMapper.mapToMur(listOf("Hips", "Spine", "Chest"))
        assertEquals("Chest", rinMap["Spine2"])
        assertNull(rinMap["Spine1"])
    }

    @Test
    fun `vroid face morph layer resolves to MUR morphs`() {
        assertEquals("mouthSmile", AvatarMorphAliases.resolve("Face.M_F00_000_00_Fcl_ALL_Joy"))
        assertEquals("viseme_aa", AvatarMorphAliases.resolve("Face.M_F00_000_00_Fcl_MTH_A"))
        assertEquals("viseme_O", AvatarMorphAliases.resolve("Face.M_F00_000_00_Fcl_MTH_O"))
        assertEquals("eyeBlinkLeft", AvatarMorphAliases.resolve("Face.M_F00_000_00_Fcl_EYE_Close_L"))
        assertEquals("eyesClosed", AvatarMorphAliases.resolve("Face.M_F00_000_00_Fcl_EYE_Close"))
        assertEquals("browDownLeft", AvatarMorphAliases.resolve("Face.M_F00_000_00_Fcl_BRW_Angry"))
        assertEquals("mouthFrownLeft", AvatarMorphAliases.resolve("Face.M_F00_000_00_Fcl_ALL_Sorrow"))
        assertEquals("mouthOpen", AvatarMorphAliases.resolve("Face.M_F00_000_00_Fcl_MTH_Down"))
        // Un morph que no es de la capa facial de VRoid pasa intacto.
        assertEquals(
            "EyeExtra.M_F00_000_00_EyeExtra_On",
            AvatarMorphAliases.resolve("EyeExtra.M_F00_000_00_EyeExtra_On"),
        )
    }

    @Test
    fun `vroid vrc morphs resolve to MUR morph names`() {
        assertEquals("eyeBlinkLeft", AvatarMorphAliases.resolve("vrc.blink_left"))
        assertEquals("eyeBlinkRight", AvatarMorphAliases.resolve("vrc.blink right"))
        assertEquals("viseme_aa", AvatarMorphAliases.resolve("vrc.v_aa"))
        assertEquals("viseme_PP", AvatarMorphAliases.resolve("vrc.v_pp"))
        assertEquals("mouthSmile", AvatarMorphAliases.resolve("MTH Joy"))
        assertEquals("browDownLeft", AvatarMorphAliases.resolve("MTH Angry"))
        assertEquals("eyesClosed", AvatarMorphAliases.resolve("EYE Close"))
    }
}