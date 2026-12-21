package com.example

import com.example.domain.DirectorParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas del esqueleto completo en el sistema de poses (Fase esqueleto total):
 * una pose admite hasta 30 de los 54 huesos reales (centrales, piernas, toes,
 * ojos y dedos); los huesos desconocidos se reportan en ajustes.
 */
class DirectorParserPoseTest {

    private fun bonesJson(names: List<String>): String =
        names.joinToString(separator = ",", prefix = "{", postfix = "}") {
            "\"$it\":{\"x\":0.1,\"y\":0.2,\"z\":0.3}"
        }

    private val knownBones = listOf(
        "Hips", "Spine", "Spine1", "Spine2", "Neck", "Head",
        "LeftEye", "RightEye",
        "LeftShoulder", "RightShoulder", "LeftArm", "RightArm",
        "LeftForeArm", "RightForeArm", "LeftHand", "RightHand",
        "LeftUpLeg", "RightUpLeg", "LeftLeg", "RightLeg",
        "LeftFoot", "RightFoot", "LeftToeBase", "RightToeBase",
    ) + listOf("LeftHand", "RightHand").flatMap { side ->
        listOf("Thumb", "Index", "Middle", "Ring", "Pinky").flatMap { finger ->
            (1..3).map { seg -> "$side$finger$seg" }
        }
    } // 54 nombres conocidos

    @Test
    fun `a pose can use fingers legs eyes and toes together`() {
        val bones = knownBones.take(29)
        val raw = """{"reply":"hola","body":{"pose":{"name":"prueba","bones":${bonesJson(bones)}}}}"""
        val pose = DirectorParser.parseDirector(raw).body?.pose
        assertNotNull(pose)
        assertEquals(29, pose?.bones?.size)
        assertTrue(pose?.bones?.containsKey("LeftHandIndex1") == true)
        assertTrue(pose?.bones?.containsKey("LeftToeBase") == true)
        assertTrue(pose?.bones?.containsKey("LeftEye") == true)
    }

    @Test
    fun `poses are truncated to 30 bones`() {
        val raw = """{"reply":"hola","body":{"pose":{"name":"llena","bones":${bonesJson(knownBones)}}}}"""
        val pose = DirectorParser.parseDirector(raw).body?.pose
        assertNotNull(pose)
        assertEquals(30, pose?.bones?.size)
    }

    @Test
    fun `unknown bones are rejected and reported in ajustes`() {
        val raw = """{"reply":"hola","body":{"pose":{"name":"x","bones":{"TailFin":{"x":0.1,"y":0,"z":0},"Head":{"x":0.1,"y":0,"z":0}}}}}"""
        val pose = DirectorParser.parseDirector(raw).body?.pose
        assertNotNull(pose)
        assertEquals(1, pose?.bones?.size)
        assertTrue(pose?.ajustes?.any { it.contains("TailFin") } == true)
    }

    @Test
    fun `leg rotations keep the tighter clamp`() {
        // ±0.7 rad en piernas (LEG_BONES) vs ±2.6 en el resto.
        val bones = "\"LeftLeg\":{\"x\":5.0,\"y\":0,\"z\":0},\"Head\":{\"x\":5.0,\"y\":0,\"z\":0}"
        val raw = """{"reply":"hola","body":{"pose":{"name":"clamp","bones":{$bones}}}}"""
        val pose = DirectorParser.parseDirector(raw).body?.pose
        assertEquals(0.7f, pose?.bones?.get("LeftLeg")?.x ?: -1f, 0.001f)
        assertEquals(2.6f, pose?.bones?.get("Head")?.x ?: -1f, 0.001f)
    }
}