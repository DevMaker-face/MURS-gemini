package com.example

import com.example.avatar3d.AvatarDiagnosticReport
import com.example.avatar3d.HumanKinematics
import com.example.capabilities.avatars.AvatarGlbInspector
import com.example.capabilities.avatars.AvatarMorphAliases
import com.example.capabilities.avatars.BoneMapper
import com.example.capabilities.guard.RiskGate
import com.example.capabilities.guard.RiskLevel
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verificación reproducible de los estándares faciales y articulares (VRM 0.x,
 * VRM 1.0, ARKit 52, huesos oculares/mandíbula/párpados y herramienta avatar_diagnose).
 */
class AvatarFacialRigTest {

    private fun leInt(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(),
        ((v shr 8) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(),
        ((v shr 24) and 0xFF).toByte(),
    )

    private fun buildGlb(json: String): ByteArray {
        val raw = json.toByteArray(Charsets.UTF_8)
        val pad = (4 - raw.size % 4) % 4
        val chunk = raw + ByteArray(pad) { 0x20 }
        val total = 12 + 8 + chunk.size
        return leInt(0x46546C67) + leInt(2) + leInt(total) + leInt(chunk.size) + leInt(0x4E4F534A) + chunk
    }

    @Test
    fun `vrm 0 blendShapeMaster binds are extracted without extras targetNames`() {
        val json = """
            {
              "asset": {"generator": "UniVRM-0.110"},
              "nodes": [{"name": "Face", "mesh": 0}],
              "meshes": [
                {
                  "name": "FaceMesh",
                  "primitives": [
                    {"attributes": {"POSITION": 0}, "targets": [{"POS": 1}, {"POS": 2}, {"POS": 3}]}
                  ]
                }
              ],
              "extensions": {
                "VRM": {
                  "firstPerson": {"lookAtTypeName": "Bone"},
                  "blendShapeMaster": {
                    "blendShapeGroups": [
                      {"name": "Blink", "presetName": "blink", "binds": [{"mesh": 0, "index": 0, "weight": 100}]},
                      {"name": "A", "presetName": "a", "binds": [{"mesh": 0, "index": 1, "weight": 85}]},
                      {"name": "Joy", "presetName": "joy", "binds": [{"mesh": 0, "index": 2, "weight": 100}]}
                    ]
                  }
                }
              }
            }
        """
        val meta = AvatarGlbInspector.extractMorphMetadata(buildGlb(json))
        assertEquals("bone", meta.lookAtType)
        assertEquals(0, meta.nodeNameToMeshIndex["Face"])
        assertEquals(3, meta.vrmExpressionBinds.size)

        val blink = meta.vrmExpressionBinds[0]
        assertEquals("eyesClosed", blink.canonicalName)
        assertEquals(0, blink.meshIndex)
        assertEquals(0, blink.morphIndex)
        assertEquals(1.0f, blink.weightScale, 0.01f)

        val vowelA = meta.vrmExpressionBinds[1]
        assertEquals("viseme_aa", vowelA.canonicalName)
        assertEquals(1, vowelA.morphIndex)
        assertEquals(0.85f, vowelA.weightScale, 0.01f)

        val joy = meta.vrmExpressionBinds[2]
        assertEquals("mouthSmile", joy.canonicalName)
        assertEquals(2, joy.morphIndex)
    }

    @Test
    fun `vrm 1 expressions and arkit morph aliases resolve cleanly`() {
        val json = """
            {
              "asset": {"generator": "VRM1Exporter"},
              "nodes": [{"name": "HeadNode", "mesh": 0}],
              "meshes": [
                {
                  "name": "HeadMesh",
                  "extras": {"targetNames": ["jawopen", "eyelookinleft", "Fcl_EYE_Close"]},
                  "primitives": [
                    {"attributes": {"POSITION": 0}, "targets": [{"POS": 1}, {"POS": 2}, {"POS": 3}]}
                  ]
                }
              ],
              "extensions": {
                "VRMC_vrm": {
                  "specVersion": "1.0",
                  "lookAt": {"type": "expression"},
                  "expressions": {
                    "preset": {
                      "happy": {"morphTargetBinds": [{"node": 0, "index": 0, "weight": 0.7}]},
                      "lookLeft": {"morphTargetBinds": [{"node": 0, "index": 1, "weight": 1.0}]},
                      "blink": {"morphTargetBinds": [{"node": 0, "index": 2, "weight": 1.0}]}
                    }
                  }
                }
              }
            }
        """
        val meta = AvatarGlbInspector.extractMorphMetadata(buildGlb(json))
        assertEquals("expression", meta.lookAtType)
        assertEquals(listOf("jawopen", "eyelookinleft", "Fcl_EYE_Close"), meta.meshTargetNames[0])
        val byMorphIdx = meta.vrmExpressionBinds.associateBy { it.morphIndex }
        assertEquals("mouthSmile", byMorphIdx[0]?.canonicalName)
        assertEquals("lookLeft", byMorphIdx[1]?.canonicalName)
        assertEquals("eyesClosed", byMorphIdx[2]?.canonicalName)

        // Alias resolution including lowercase ARKit, VRoid prefix, and preserved "Blink" behavior
        assertEquals("jawOpen", AvatarMorphAliases.resolve("jawopen"))
        assertEquals("eyeLookInLeft", AvatarMorphAliases.resolve("eyelookinleft"))
        assertEquals("eyesClosed", AvatarMorphAliases.resolve("Fcl_EYE_Close"))
        assertEquals("eyeBlinkLeft", AvatarMorphAliases.resolve("Blink"))
    }

    @Test
    fun `facial bones map across vroid and rocketbox without lowering body coverage`() {
        val vroidBones = listOf(
            "J_Bip_C_Hips", "J_Bip_C_Spine", "J_Bip_C_Chest", "J_Bip_C_UpperChest",
            "J_Bip_C_Neck", "J_Bip_C_Head",
            "J_Adj_L_FaceEye", "J_Adj_R_FaceEye",
            "J_Bip_L_Shoulder", "J_Bip_L_UpperArm", "J_Bip_L_LowerArm", "J_Bip_L_Hand",
            "J_Bip_R_Shoulder", "J_Bip_R_UpperArm", "J_Bip_R_LowerArm", "J_Bip_R_Hand",
            "J_Bip_L_UpperLeg", "J_Bip_L_LowerLeg", "J_Bip_L_Foot",
            "J_Bip_R_UpperLeg", "J_Bip_R_LowerLeg", "J_Bip_R_Foot",
            "Bip01 Jaw", "LeftUpperEyelid", "RightUpperEyelid",
        )
        val mapped = BoneMapper.mapToMur(vroidBones)
        assertEquals("J_Adj_L_FaceEye", mapped["LeftEye"])
        assertEquals("J_Adj_R_FaceEye", mapped["RightEye"])
        assertEquals("Bip01 Jaw", mapped["Jaw"])
        assertEquals("LeftUpperEyelid", mapped["LeftUpperEyelid"])
        assertEquals("RightUpperEyelid", mapped["RightUpperEyelid"])
        assertEquals(1.0, BoneMapper.coverage(vroidBones), 0.01)
    }

    @Test
    fun `kinematics synthesizes arkit speech, jaw pitch, and eye look weights`() {
        val aa = HumanKinematics.arkitMouthWeights("aa", 0.8f)
        assertTrue(aa.jawOpen > 0.45f)
        assertTrue(aa.mouthOpen > 0.35f)

        val o = HumanKinematics.arkitMouthWeights("O", 0.9f)
        assertTrue(o.mouthFunnel > 0.5f)
        assertTrue(o.mouthPucker > 0.2f)

        val jawNoMorph = HumanKinematics.jawBoneSpeechPitchDeg("aa", 0.8f, hasMorphMouth = false)
        val jawWithMorph = HumanKinematics.jawBoneSpeechPitchDeg("aa", 0.8f, hasMorphMouth = true)
        assertTrue(jawNoMorph > 10f)
        assertTrue(jawNoMorph > jawWithMorph * 2f)

        val lookLeftUp = HumanKinematics.eyeLookMorphWeights(eyeYawDeg = 16f, eyePitchDeg = -12f)
        assertTrue(lookLeftUp.lookLeft > 0.7f)
        assertEquals(0f, lookLeftUp.lookRight, 0.001f)
        assertTrue(lookLeftUp.lookUp > 0.7f)
        assertEquals(0f, lookLeftUp.lookDown, 0.001f)
    }

    @Test
    fun `diagnostic tool is safe in risk gate and reports missing facial channels clearly`() {
        assertEquals(RiskLevel.SAFE, RiskGate.assess("avatar_diagnose", emptyMap()))

        val report = AvatarDiagnosticReport(
            sessionId = 42L,
            focus = "face",
            avatarLabel = "custom_static",
            discoveredBones = listOf("Hips", "Spine", "Head", "LeftArm", "RightArm"),
            missingBones = listOf("LeftEye", "RightEye"),
            rawMorphTargetCount = 0,
            mappedMorphNames = emptyList(),
            vrmExpressionBindCount = 0,
            eyeChannel = "Sin huesos oculares ni morphs de mirada en este archivo",
            mouthChannel = "Sin visemas, morphs de boca ni hueso Jaw en este archivo",
            blinkChannel = "Sin morphs ni huesos de párpado en este archivo",
            bodySummary = "torso=ok, brazos=ok, dedos=sin rig de dedos, piernas=no",
        )
        val summary = report.summaryForBrain()
        assertTrue(summary.contains("custom_static"))
        assertTrue(summary.contains("ojos, boca, parpadeo"))
        assertTrue(summary.contains("avatar_search"))
    }

    @Test
    fun `bundled vrm avatars extract real vrm expression bindings and eye joints`() {
        val candidates = listOf("src/main/assets/avatars/sendagaya.vrm", "app/src/main/assets/avatars/sendagaya.vrm")
        val vrmFile = candidates.map(::File).firstOrNull { it.isFile } ?: return
        val bytes = vrmFile.readBytes()
        val info = AvatarGlbInspector.inspect(bytes)
        val meta = AvatarGlbInspector.extractMorphMetadata(bytes)
        assertTrue(info.ok)
        assertTrue(info.vrm)
        assertTrue(meta.vrmExpressionBinds.isNotEmpty())
        assertTrue(meta.vrmExpressionBinds.any { it.canonicalName == "eyesClosed" || it.canonicalName == "eyeBlinkLeft" })
        assertTrue(meta.vrmExpressionBinds.any { it.canonicalName.startsWith("viseme_") })
        val mapped = BoneMapper.mapToMur(info.jointNames)
        assertTrue(mapped.containsKey("LeftEye") && mapped.containsKey("RightEye"))
    }
}
