package com.example

import com.example.avatar3d.AvatarAdaptPlanner
import com.example.domain.Emotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * El planificador de avatar_adapt debe comandar SÓLO huesos/morphs que la
 * calibración confirma y reportar con honestidad lo que no puede lograr.
 */
class AvatarAdaptPlannerTest {

    private val fullBones = setOf(
        "Hips", "Spine", "Spine1", "Spine2", "Neck", "Head",
        "LeftShoulder", "RightShoulder", "LeftArm", "RightArm",
        "LeftForeArm", "RightForeArm", "LeftHand", "RightHand",
        "LeftUpLeg", "RightUpLeg", "LeftLeg", "RightLeg",
        "LeftFoot", "RightFoot", "LeftEye", "RightEye", "Jaw",
        "LeftHandIndex1", "RightHandIndex1",
    )
    private val fullMorphs = setOf(
        "mouthSmileLeft", "mouthSmileRight", "mouthFrownLeft", "mouthFrownRight",
        "browInnerUp", "cheekSquintLeft", "cheekSquintRight",
    )

    @Test
    fun `greet with full rig raises the right arm and is happy`() {
        val plan = AvatarAdaptPlanner.plan("saludar con la mano", fullBones, fullMorphs)
        assertEquals("saludo", plan.intent)
        assertNotNull(plan.pose)
        assertTrue("RightArm" in plan.pose!!.bones)
        assertTrue("RightForeArm" in plan.pose!!.bones)
        assertFalse("LeftArm" in plan.pose!!.bones) // sólo un brazo
        assertEquals(Emotion.HAPPY, plan.emotion)
        assertTrue(plan.missingBones.isEmpty())
        assertTrue(plan.fullyAchieved)
    }

    @Test
    fun `greet falls back to the left arm when the right arm is missing`() {
        val bones = fullBones - "RightArm" - "RightForeArm"
        val plan = AvatarAdaptPlanner.plan("saludame", bones, fullMorphs)
        assertEquals("saludo", plan.intent)
        assertTrue("LeftArm" in plan.pose!!.bones)
        assertTrue(plan.notes.any { "izquierdo" in it })
    }

    @Test
    fun `greet with no arms reports honestly and keeps only morphs`() {
        val bones = fullBones - "LeftArm" - "RightArm" - "LeftForeArm" - "RightForeArm"
        val plan = AvatarAdaptPlanner.plan("saludar", bones, fullMorphs)
        assertEquals("saludo", plan.intent)
        assertTrue(plan.notes.any { "brazos" in it })
        assertTrue(plan.pose?.bones?.isEmpty() == true)
        assertTrue(plan.appliedMorphs.isNotEmpty())
    }

    @Test
    fun `smile applies mouth morphs and happy emotion`() {
        val plan = AvatarAdaptPlanner.plan("sonríe", fullBones, fullMorphs)
        assertEquals("sonrisa", plan.intent)
        assertEquals(Emotion.HAPPY, plan.emotion)
        assertTrue("mouthSmileLeft" in plan.pose!!.morphs)
        assertTrue("mouthSmileRight" in plan.pose!!.morphs)
    }

    @Test
    fun `smile without facial morphs yields no pose and is not faked as success`() {
        val plan = AvatarAdaptPlanner.plan("sonríe", fullBones, emptyList())
        assertEquals("sonrisa", plan.intent)
        assertNull(plan.pose) // sin morphs ni huesos de gesto -> sin pose
        assertFalse(plan.fullyAchieved)
    }

    @Test
    fun `sad sets sad emotion and head bone`() {
        val plan = AvatarAdaptPlanner.plan("estoy triste", fullBones, fullMorphs)
        assertEquals("tristeza", plan.intent)
        assertEquals(Emotion.SAD, plan.emotion)
        assertTrue("Head" in plan.pose!!.bones)
    }

    @Test
    fun `cross arms uses both arm bones`() {
        val plan = AvatarAdaptPlanner.plan("brazos cruzados", fullBones, fullMorphs)
        assertEquals("brazos_cruzados", plan.intent)
        assertTrue("LeftArm" in plan.pose!!.bones)
        assertTrue("RightArm" in plan.pose!!.bones)
    }

    @Test
    fun `a missing core bone is reported as a real limitation`() {
        val bones = fullBones - "RightArm"
        val plan = AvatarAdaptPlanner.plan("brazos cruzados", bones, fullMorphs)
        assertTrue("RightArm" in plan.missingBones)
        assertFalse(plan.fullyAchieved)
    }

    @Test
    fun `unknown goal falls back to a subtle pose with an honest note`() {
        val plan = AvatarAdaptPlanner.plan("pon algo raro", fullBones, fullMorphs)
        assertEquals("pose_sutil", plan.intent)
        assertTrue(plan.notes.isNotEmpty())
        assertTrue("Head" in plan.pose!!.bones)
    }

    @Test
    fun `accents do not break intent matching`() {
        // "señalar" -> "senal"; "adiós" -> "adios"; "cariño" -> "carino"
        assertEquals("senalar", AvatarAdaptPlanner.plan("señalar la puerta", fullBones, fullMorphs).intent)
        assertEquals("saludo", AvatarAdaptPlanner.plan("adiós", fullBones, fullMorphs).intent)
        assertEquals("cariño", AvatarAdaptPlanner.plan("te quiero cariño", fullBones, fullMorphs).intent)
    }
}
