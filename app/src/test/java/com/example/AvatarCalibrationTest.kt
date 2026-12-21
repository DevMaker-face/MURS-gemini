package com.example

import com.example.avatar3d.AvatarCalibration
import com.example.avatar3d.AvatarCalibrationDigest
import com.example.avatar3d.armRestAngleFromDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas del digest de calibración del avatar (Fase cuerpo dual): qué huesos
 * responden, cuáles NO existen y qué puede expresar el rostro.
 */
class AvatarCalibrationTest {

    private val calibration = AvatarCalibration(
        discoveredBones = listOf("Hips", "Spine", "Head", "LeftArm", "LeftHandIndex1"),
        missingBones = listOf("LeftToeBase", "RightHandPinky3"),
        facialMorphs = listOf("eyeBlinkLeft", "mouthSmile", "jawOpen"),
        visemeCount = 15,
        armRestAngleL = 70f,
        armRestAngleR = -10f,
        heightMeters = 1.6543f,
    )

    @Test
    fun `digest lists what responds and what does not exist`() {
        val digest = AvatarCalibrationDigest.digest(calibration, "avaturn")
        assertTrue(digest.contains("avaturn"))
        assertTrue(digest.contains("Hips"))
        assertTrue(digest.contains("LeftHandIndex1"))
        assertTrue(digest.contains("NO existen"))
        assertTrue(digest.contains("LeftToeBase"))
        assertTrue(digest.contains("RightHandPinky3"))
        assertTrue(digest.contains("eyeBlinkLeft"))
        assertTrue(digest.contains("visemas de habla: 15"))
        assertTrue(digest.contains("1.65 m"))
    }

    @Test
    fun `digest without facial morphs warns about expressions`() {
        val noFace = calibration.copy(facialMorphs = emptyList(), visemeCount = 0)
        val digest = AvatarCalibrationDigest.digest(noFace, "avatar personalizado")
        assertTrue(digest.contains("sin morphs faciales"))
        assertFalse(digest.contains("visemas"))
    }

    @Test
    fun `digest warns about asymmetric rest arms`() {
        val digest = AvatarCalibrationDigest.digest(calibration, "avaturn")
        assertTrue(digest.contains("Brazos asimétricos"))
        assertTrue(digest.contains("60°"))
    }

    @Test
    fun `symmetric mirrored arms do not warn`() {
        val digest = AvatarCalibrationDigest.digest(
            calibration.copy(armRestAngleL = 87f, armRestAngleR = -87f),
            "Vivi",
        )
        assertFalse(digest.contains("Brazos asimétricos"))
    }

    @Test
    fun `arm rest angle follows real bone direction not local plus Y axis`() {
        // T-pose: brazo izquierdo hacia +X, derecho hacia -X.
        assertEquals(90f, armRestAngleFromDirection(0f, 1.3f, 0.25f, 1.3f)!!, 0.01f)
        assertEquals(-90f, armRestAngleFromDirection(0f, 1.3f, -0.25f, 1.3f)!!, 0.01f)
        // VRoid/VRM: rotación de reposo identidad; el hueso va por +X aunque +Y local sea arriba.
        assertEquals(87.3f, armRestAngleFromDirection(0f, 1.3f, 0.219f, 1.29f)!!, 0.1f)
        // A-pose: brazo caído ~55°.
        assertEquals(35.3f, armRestAngleFromDirection(0f, 0f, 0.155f, -0.219f)!!, 0.1f)
        assertNull(armRestAngleFromDirection(0f, 0f, 0f, 0f))
    }

    @Test
    fun `digest of a doubtful avatar points to the yaw tool that exists today`() {
        val digest = AvatarCalibrationDigest.digest(
            calibration = calibration.copy(needsTraining = true),
            avatarLabel = "rin",
            orientationHint = "VRM 0.x mira -Z",
            needsTraining = true,
        )
        assertTrue(digest.contains("ATENCIÓN"))
        assertTrue(digest.contains("avatar_yaw"))
        assertTrue(digest.contains("VRM 0.x mira -Z"))
    }

    @Test
    fun `digest stays quiet when the avatar orientation is sound`() {
        val digest = AvatarCalibrationDigest.digest(calibration, "avaturn")
        assertFalse(digest.contains("ATENCIÓN"))
        assertFalse(digest.contains("avatar_yaw"))
    }

    @Test
    fun `digest generates grouped anatomical control manual for real bones only`() {
        val rich = AvatarCalibration(
            discoveredBones = listOf(
                "Hips", "Spine", "Head", "LeftEye", "RightEye",
                "LeftShoulder", "RightShoulder", "LeftArm", "RightArm",
                "LeftForeArm", "RightForeArm", "LeftHand", "RightHand",
                "LeftHandIndex1", "LeftHandMiddle1",
                "LeftUpLeg", "RightUpLeg", "LeftLeg", "RightLeg",
            ),
            missingBones = listOf("LeftToeBase"),
            facialMorphs = listOf("browInnerUp", "eyeBlinkLeft", "mouthSmileLeft", "mouthSmileRight"),
            visemeCount = 15,
            armRestAngleL = 88f,
            armRestAngleR = -88f,
            heightMeters = 1.70f,
        )
        val digest = AvatarCalibrationDigest.digest(rich, "avaturn")
        assertTrue(digest.contains("GUÍA EXACTA DE CONTROL"))
        assertTrue(digest.contains("Codos"))
        assertTrue(digest.contains("SOLO \"y\""))
        assertTrue(digest.contains("Piernas"))
        assertTrue(digest.contains("Saludo natural:"))
        assertTrue(digest.contains("Pensativa:"))
        assertTrue(digest.contains("Señalar suave:"))
        assertTrue(digest.contains("cejas: browInnerUp"))
    }
}