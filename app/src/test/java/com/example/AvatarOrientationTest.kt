package com.example

import com.example.capabilities.avatars.AvatarGlbInspector
import com.example.capabilities.avatars.AvatarOrientation
import com.example.capabilities.avatars.CustomAvatar
import com.example.capabilities.avatars.CustomAvatarsJson
import com.example.domain.AvatarPersona
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import java.io.File

/**
 * Detección de orientación al cargar un GLB/VRM (Fase calibración). Todo se
 * resuelve desde el JSON embebido: sin Filament, sin teléfono y sin tocar la
 * corrección que la persona haya guardado con avatar_yaw.
 */
class AvatarOrientationTest {

    private fun leInt(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte(),
    )

    private fun buildGlb(json: String): ByteArray {
        val raw = json.toByteArray(Charsets.UTF_8)
        val pad = (4 - raw.size % 4) % 4
        val chunk = raw + ByteArray(pad) { 0x20 }
        val total = 12 + 8 + chunk.size
        return leInt(0x46546C67) + leInt(2) + leInt(total) + leInt(chunk.size) +
            leInt(0x4E4F534A) + chunk
    }

    /** 24 huesos canónicos: cobertura 1.0 para que no salte el aviso de esqueleto. */
    private val coreJoints = listOf(
        "Hips", "Spine", "Spine1", "Spine2", "Neck", "Head", "LeftEye", "RightEye",
        "LeftShoulder", "RightShoulder", "LeftArm", "RightArm", "LeftForeArm", "RightForeArm",
        "LeftHand", "RightHand", "LeftUpLeg", "RightUpLeg", "LeftLeg", "RightLeg",
        "LeftFoot", "RightFoot", "LeftToeBase", "RightToeBase",
    )

    private fun vrmGlb(
        extensionsUsed: String = "",
        extensions: String = "",
        leftArmX: Double? = null,
        rightArmX: Double? = null,
        leftToeZ: Double? = null,
        rightToeZ: Double? = null,
        joints: List<String> = coreJoints,
    ): ByteArray {
        val nodes = joints.mapIndexed { i, name ->
            val translation = when (name) {
                "LeftArm" -> leftArmX?.let { "[$it,0.0,0.0]" }
                "RightArm" -> rightArmX?.let { "[$it,0.0,0.0]" }
                "LeftToeBase" -> leftToeZ?.let { "[0.0,0.0,$it]" }
                "RightToeBase" -> rightToeZ?.let { "[0.0,0.0,$it]" }
                else -> null
            }
            if (translation == null) "{\"name\":\"$name\"}" else
                "{\"name\":\"$name\",\"translation\":$translation}"
        }.joinToString(",")
        val jointIndices = joints.indices.joinToString(",")
        val used = if (extensionsUsed.isBlank()) "" else "\"extensionsUsed\":[$extensionsUsed],"
        val ext = if (extensions.isBlank()) "" else "\"extensions\":{$extensions},"
        val json = """{"asset":{"generator":"test"},$used$ext"nodes":[$nodes],""" +
            """"skins":[{"joints":[$jointIndices],"inverseBindMatrices":0}],"meshes":[]}"""
        return buildGlb(json)
    }

    @Test
    fun `vrm 0x facing minus z suggests a 180 yaw`() {
        val info = AvatarGlbInspector.inspect(
            vrmGlb(
                extensionsUsed = "\"VRM\"",
                extensions = "\"VRM\":{\"exporterVersion\":\"0.0\"}",
                leftArmX = -0.06, rightArmX = 0.06,
                leftToeZ = -0.03, rightToeZ = -0.03,
            ),
        )
        assertTrue(info.ok)
        assertTrue(info.vrm)
        assertEquals("0", info.vrmSpecVersion)
        assertEquals(-1, info.frontSign)
        assertEquals(180f, info.suggestedYawDegrees, 0.001f)
        assertFalse(info.orientationConflict)
        assertFalse(info.needsTraining)
        assertTrue(info.orientationReason.contains("VRM 0.x"))
    }

    @Test
    fun `vrm 10 facing plus z needs no correction`() {
        val info = AvatarGlbInspector.inspect(
            vrmGlb(
                extensionsUsed = "\"VRMC_vrm\"",
                extensions = "\"VRMC_vrm\":{\"specVersion\":\"1.0\"}",
                leftArmX = 0.06, rightArmX = -0.06,
                leftToeZ = 0.03, rightToeZ = 0.03,
            ),
        )
        assertTrue(info.ok)
        assertEquals("1.0", info.vrmSpecVersion)
        assertEquals(1, info.frontSign)
        assertEquals(0f, info.suggestedYawDegrees, 0.001f)
        assertFalse(info.needsTraining)
    }

    @Test
    fun `file that breaks its own vrm convention asks for training`() {
        val info = AvatarGlbInspector.inspect(
            vrmGlb(
                extensionsUsed = "\"VRMC_vrm\"",
                extensions = "\"VRMC_vrm\":{\"specVersion\":\"1.0\"}",
                leftArmX = -0.06, rightArmX = 0.06, // mira -Z aunque declare 1.0
                leftToeZ = -0.03, rightToeZ = -0.03,
            ),
        )
        assertEquals("1.0", info.vrmSpecVersion)
        assertEquals(-1, info.frontSign)
        assertTrue(info.orientationConflict)
        assertTrue(info.needsTraining)
        assertTrue(info.orientationReason.contains("contradictorias"))
    }

    @Test
    fun `both arms on the same side is a mapping problem not a yaw problem`() {
        val info = AvatarGlbInspector.inspect(
            vrmGlb(
                leftArmX = 0.06, rightArmX = 0.06, // izquierda y derecha en +X
                leftToeZ = 0.03, rightToeZ = 0.03,
            ),
        )
        assertEquals(0, info.frontSign)
        assertTrue(info.orientationConflict)
        assertTrue(info.needsTraining)
    }

    @Test
    fun `arms and toes disagree asks for training`() {
        val info = AvatarGlbInspector.inspect(
            vrmGlb(
                leftArmX = 0.06, rightArmX = -0.06, // brazos dicen +Z
                leftToeZ = -0.03, rightToeZ = -0.03, // dedos dicen -Z
            ),
        )
        assertEquals(0, info.frontSign)
        assertTrue(info.needsTraining)
    }

    @Test
    fun `plain glb uses geometry when no vrm convention is declared`() {
        val info = AvatarGlbInspector.inspect(
            vrmGlb(leftArmX = -0.06, rightArmX = 0.06, leftToeZ = -0.03, rightToeZ = -0.03),
        )
        assertFalse(info.vrm)
        assertEquals("", info.vrmSpecVersion)
        assertEquals(-1, info.frontSign)
        assertEquals(180f, info.suggestedYawDegrees, 0.001f)
        assertFalse(info.needsTraining)
    }

    @Test
    fun `incomplete skeleton also requests training`() {
        val info = AvatarGlbInspector.inspect(
            vrmGlb(
                extensionsUsed = "\"VRMC_vrm\"",
                leftArmX = 0.06, rightArmX = -0.06,
                leftToeZ = 0.03, rightToeZ = 0.03,
                joints = listOf("Hips", "Head", "LeftArm", "RightArm", "LeftToeBase", "RightToeBase"),
            ),
        )
        assertTrue(info.needsTraining)
        assertTrue(info.orientationReason.contains("esqueleto incompleto"))
    }

    @Test
    fun `hint respects normalized yaw and reaches persisted avatar`() {
        val info = AvatarGlbInspector.inspect(
            vrmGlb(
                extensionsUsed = "\"VRM\"",
                leftArmX = -0.06, rightArmX = 0.06,
                leftToeZ = -0.03, rightToeZ = -0.03,
            ),
        )
        val hint = AvatarOrientation.hintFrom(info)
        assertEquals(180f, hint.suggestedYawDegrees, 0.001f)
        assertEquals("0", hint.vrmSpecVersion)
        assertFalse(hint.needsTraining)

        val avatar = CustomAvatar(
            id = "a1", name = "VRM de espaldas", fileName = "avatar_a1.glb",
            format = "vrm", yawDegrees = hint.suggestedYawDegrees,
            vrmSpecVersion = hint.vrmSpecVersion,
            needsTraining = hint.needsTraining,
            orientationHint = hint.reason,
        )
        val decoded = CustomAvatarsJson.decode(CustomAvatarsJson.encode(listOf(avatar))).single()
        assertEquals(avatar, decoded)
        assertEquals(180f, decoded.yawDegrees, 0.001f)
    }

    @Test
    fun `old saved avatars still decode with default orientation fields`() {
        val oldJson = """[{"id":"old","name":"viejo","fileName":"avatar_old.glb"}]"""
        val avatar = CustomAvatarsJson.decode(oldJson).single()
        assertEquals(0f, avatar.yawDegrees, 0.001f)
        assertEquals("", avatar.vrmSpecVersion)
        assertFalse(avatar.needsTraining)
        assertEquals("", avatar.orientationHint)
    }

    @Test
    fun `builtin VRM personas face the camera with a 180 degree yaw`() {
        // Rin.vrm, sendagaya.vrm y vDroid.vrm son VRM 0.x (miran -Z): necesitan giro 180°.
        for (persona in AvatarPersona.entries) {
            val expected = if (persona.id == "rin" || persona.id == "sendagaya" || persona.id == "vdroid") 180f else 0f
            assertEquals(persona.id, expected, persona.yawDegrees, 0.001f)
        }
    }

    @Test
    fun `real vDroid asset is detected as a backwards VRM 0x`() {
        val file = listOf(
            "src/main/assets/avatars/vDroid.vrm",
            "app/src/main/assets/avatars/vDroid.vrm",
        ).map(::File).firstOrNull { it.isFile }
        Assume.assumeTrue("El asset vDroid.vrm no está disponible", file != null)

        val info = AvatarGlbInspector.inspect(file!!.readBytes())
        println(
            "V DROID INSPECT: ok=${info.ok} vrm=${info.vrm} spec='${info.vrmSpecVersion}' " +
                "frontSign=${info.frontSign} yaw=${info.suggestedYawDegrees} " +
                "conflict=${info.orientationConflict} needsTraining=${info.needsTraining} " +
                "reason='${info.orientationReason}' joints=${info.jointNames.size}",
        )
        assertTrue(info.error, info.ok)
        assertTrue(info.vrm)
        assertEquals("0", info.vrmSpecVersion)
        assertEquals(-1, info.frontSign)
        assertEquals(180f, info.suggestedYawDegrees, 0.001f)
    }

    @Test
    fun `nested armature 180y rotation is resolved in world space rather than local translation`() {
        // Parent "Armature" rotates 180° around Y (quaternion [0, 1, 0, 0]):
        // local LeftArm has +X (+0.20), which becomes world -X (-0.20) -> model faces -Z!
        val json = """
            {
              "asset": {"generator": "blender-nested"},
              "scene": 0,
              "scenes": [{"nodes": [0]}],
              "nodes": [
                {"name": "Armature", "rotation": [0.0, 1.0, 0.0, 0.0], "children": [1, 2, 3, 4]},
                {"name": "Hips"},
                {"name": "Head", "translation": [0.0, 1.5, 0.0]},
                {"name": "LeftArm", "translation": [0.20, 1.3, 0.0]},
                {"name": "RightArm", "translation": [-0.20, 1.3, 0.0]}
              ],
              "skins": [{"joints": [1, 2, 3, 4], "inverseBindMatrices": 0}],
              "meshes": []
            }
        """.trimIndent()
        val info = AvatarGlbInspector.inspect(buildGlb(json))
        assertTrue(info.ok)
        assertEquals(-1, info.frontSign)
        assertEquals(180f, info.suggestedYawDegrees, 0.001f)
    }

    @Test
    fun `eye position in front of or behind head determines facing when arms have zero x offset`() {
        val backJson = """
            {
              "asset": {"generator": "test"},
              "scene": 0,
              "scenes": [{"nodes": [0]}],
              "nodes": [
                {"name": "Head", "translation": [0.0, 1.5, 0.0], "children": [1, 2]},
                {"name": "LeftEye", "translation": [-0.03, 0.05, -0.08]},
                {"name": "RightEye", "translation": [0.03, 0.05, -0.08]}
              ],
              "skins": [{"joints": [0, 1, 2], "inverseBindMatrices": 0}],
              "meshes": []
            }
        """.trimIndent()
        val backInfo = AvatarGlbInspector.inspect(buildGlb(backJson))
        assertEquals(-1, backInfo.frontSign)
        assertEquals(180f, backInfo.suggestedYawDegrees, 0.001f)
    }

    @Test
    fun `renderer world-space backward check detects flipped arms eyes and toes`() {
        // Camera at +Z: facing camera => LeftArm at +X, RightArm at -X
        assertFalse(
            com.example.avatar3d.MurFilamentRenderer.isFacingBackwardInWorld(
                leftArmX = 0.22f,
                rightArmX = -0.22f,
            ),
        )
        // Facing -Z (dando la espalda) => LeftArm at -X, RightArm at +X
        assertTrue(
            com.example.avatar3d.MurFilamentRenderer.isFacingBackwardInWorld(
                leftArmX = -0.22f,
                rightArmX = 0.22f,
            ),
        )
        // Fallback to eye/head Z if arms unavailable
        assertTrue(
            com.example.avatar3d.MurFilamentRenderer.isFacingBackwardInWorld(
                leftArmX = null,
                rightArmX = null,
                headZ = 0.0f,
                eyeZ = -0.08f,
            ),
        )
        assertFalse(
            com.example.avatar3d.MurFilamentRenderer.isFacingBackwardInWorld(
                leftArmX = null,
                rightArmX = null,
                headZ = 0.0f,
                eyeZ = 0.08f,
            ),
        )
    }

    @Test
    fun `real bundled avatars report expected orientation hints`() {
        val baseDir = listOf("src/main/assets/avatars", "app/src/main/assets/avatars")
            .map(::File).firstOrNull { it.isDirectory }
        Assume.assumeTrue("Assets avatars dir not available", baseDir != null)

        val expectations = mapOf(
            "avaturn.glb" to 0f,
            "avaturn2.glb" to 0f,
            "sendagaya.vrm" to 180f,
            "vDroid.vrm" to 180f,
        )
        for ((filename, expectedYaw) in expectations) {
            val file = File(baseDir, filename)
            if (!file.isFile) continue
            val info = AvatarGlbInspector.inspect(file.readBytes())
            assertTrue("$filename error: ${info.error}", info.ok)
            assertEquals("$filename suggestedYaw", expectedYaw, info.suggestedYawDegrees, 0.001f)
        }
    }

    @Test
    fun `vrm 10 humanoid humanBones resolves orientation even with opaque node names`() {
        val json = """
            {
              "asset": {"generator": "custom-vrm1"},
              "extensionsUsed": ["VRMC_vrm"],
              "extensions": {
                "VRMC_vrm": {
                  "specVersion": "1.0",
                  "humanoid": {
                    "humanBones": {
                      "hips": {"node": 0},
                      "leftUpperArm": {"node": 1},
                      "rightUpperArm": {"node": 2},
                      "head": {"node": 3},
                      "leftEye": {"node": 4},
                      "rightEye": {"node": 5}
                    }
                  }
                }
              },
              "nodes": [
                {"name": "bone_root", "translation": [0.5, 1.0, 0.0]},
                {"name": "opaque_l_sh", "translation": [0.32, 1.35, 0.0]},
                {"name": "opaque_r_sh", "translation": [0.68, 1.35, 0.0]},
                {"name": "opaque_head", "translation": [0.5, 1.55, 0.0]},
                {"name": "opaque_eye_1", "translation": [0.53, 1.58, -0.07]},
                {"name": "opaque_eye_2", "translation": [0.47, 1.58, -0.07]}
              ],
              "skins": [{"joints": [0, 1, 2, 3, 4, 5], "inverseBindMatrices": 0}],
              "meshes": []
            }
        """.trimIndent()
        val glb = buildGlb(json)
        val info = AvatarGlbInspector.inspect(glb)
        assertTrue(info.ok)
        assertEquals("opaque_l_sh", info.vrmMurBoneToNodeName["LeftArm"])
        assertEquals(-1, info.frontSign)
        assertEquals(180f, info.suggestedYawDegrees, 0.001f)
        assertEquals(info.vrmMurBoneToNodeName, AvatarGlbInspector.extractVrmHumanoidBoneMap(glb))
    }

    @Test
    fun `renderer world-space backward check handles shifted rig centers and bone prefix aliases`() {
        // Shifted to x = +0.50: facing +Z => LeftArm (+0.70) > RightArm (+0.30)
        assertFalse(
            com.example.avatar3d.MurFilamentRenderer.isFacingBackwardInWorld(
                leftArmX = 0.70f,
                rightArmX = 0.30f,
            ),
        )
        // Shifted to x = +0.50: facing -Z => LeftArm (+0.30) < RightArm (+0.70)
        assertTrue(
            com.example.avatar3d.MurFilamentRenderer.isFacingBackwardInWorld(
                leftArmX = 0.30f,
                rightArmX = 0.70f,
            ),
        )
        assertEquals("LeftArm", com.example.capabilities.avatars.BoneMapper.murBoneFor("L_UpperArm"))
        assertEquals("RightArm", com.example.capabilities.avatars.BoneMapper.murBoneFor("CC_Base_R_Upperarm"))
    }

    @Test
    fun `avatar swap fade-out gate waits during active switch and passes after deadline`() {
        assertTrue(com.example.avatar3d.MurFilamentRenderer.isSwapFadeOutComplete(nowNanos = 100L, swapFadeOutWaitUntilNanos = 0L))
        val start = 1_000_000_000L
        val deadline = start + com.example.avatar3d.MurFilamentRenderer.SWAP_FADE_OUT_WAIT_NANOS
        assertFalse(com.example.avatar3d.MurFilamentRenderer.isSwapFadeOutComplete(start + 50_000_000L, deadline))
        assertTrue(com.example.avatar3d.MurFilamentRenderer.isSwapFadeOutComplete(deadline, deadline))
    }

    @Test
    fun `post-upload warmup settles arm and torso springs from raw T-pose to relaxed posture`() {
        var armPos = 0f
        var armVel = 0f
        var hipsPos = 0f
        var hipsVel = 0f
        val armTarget = -74f
        val hipsTarget = 4.5f
        repeat(com.example.avatar3d.MurFilamentRenderer.POST_UPLOAD_WARMUP_STEPS) {
            val (na, nva) = com.example.avatar3d.HumanKinematics.stepSpring(
                current = armPos,
                velocity = armVel,
                target = armTarget,
                omega = 9.5f,
                dampingRatio = 0.88f,
                dt = com.example.avatar3d.MurFilamentRenderer.POST_UPLOAD_WARMUP_DT,
            )
            armPos = na; armVel = nva

            val (nh, nvh) = com.example.avatar3d.HumanKinematics.stepSpring(
                current = hipsPos,
                velocity = hipsVel,
                target = hipsTarget,
                omega = 5.5f,
                dampingRatio = 0.94f,
                dt = com.example.avatar3d.MurFilamentRenderer.POST_UPLOAD_WARMUP_DT,
            )
            hipsPos = nh; hipsVel = nvh
        }
        assertTrue("Arm spring should converge before reveal (pos=$armPos)", kotlin.math.abs(armPos - armTarget) < 0.25f)
        assertTrue("Torso spring should converge before reveal (pos=$hipsPos)", kotlin.math.abs(hipsPos - hipsTarget) < 0.25f)
    }
}
