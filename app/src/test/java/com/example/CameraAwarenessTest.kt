package com.example

import com.example.capabilities.vision.CameraAttentionPolicy
import com.example.capabilities.vision.CameraAttentionTrigger
import com.example.capabilities.vision.CameraLensPreference
import com.example.capabilities.vision.VisualAwarenessState
import com.example.capabilities.vision.VisualObservation
import com.example.domain.MurToolSchemas
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraAwarenessTest {

    @Test
    fun parseObservationJson_handlesMarkdownWrappedPayload() {
        val raw = """
            ```json
            {
              "personPresent": true,
              "personCount": 1,
              "likelyKnownUser": true,
              "userIdentityNote": "Cabello oscuro, camiseta azul frente al escritorio",
              "environment": "habitación con dos monitores y lámpara cálida",
              "situation": "programando frente a la laptop",
              "lighting": "cálida",
              "moodOrPostureCue": "concentrado",
              "summary": "Te veo concentrado programando en tu escritorio."
            }
            ```
        """.trimIndent()

        val obs = CameraAttentionPolicy.parseObservationJson(
            rawText = raw,
            lensUsed = "FRONT",
            modelUsed = "gemini-2.5-flash",
            timestampMs = 1_000_000L,
        )

        assertTrue(obs.personPresent)
        assertEquals(1, obs.personCount)
        assertTrue(obs.likelyKnownUser)
        assertTrue(obs.userIdentityNote.contains("escritorio"))
        assertTrue(obs.environment.contains("monitores"))
        assertTrue(obs.situation.contains("programando"))
        assertEquals("FRONT", obs.lensUsed)
        assertEquals("gemini-2.5-flash", obs.modelUsed)
    }

    @Test
    fun evaluateAttention_triggersSeekAttentionAfterAloneThresholdOutsideQuietHours() {
        val baseTime = 10_000_000L
        val fortyFiveMinLater = baseTime + 45L * 60_000L

        val prev = VisualAwarenessState(
            enabled = true,
            hasPermission = true,
            lastPersonSeenAtMs = baseTime,
            consecutiveAloneChecks = 2,
            personPresent = false,
            environment = "estudio tranquilo",
        )
        val newObs = VisualObservation(
            timestampMs = fortyFiveMinLater,
            personPresent = false,
            environment = "estudio tranquilo",
            situation = "habitación vacía",
        )
        val updated = prev.copy(
            lastCheckAtMs = fortyFiveMinLater,
            consecutiveAloneChecks = 3,
            personPresent = false,
            environment = "estudio tranquilo",
        )

        val trigger = CameraAttentionPolicy.evaluateAttention(
            previousState = prev,
            newObservation = newObs,
            updatedState = updated,
            proactiveLevel = "default",
            isQuietHours = false,
            nowMs = fortyFiveMinLater,
        )

        assertTrue(trigger is CameraAttentionTrigger.SeekAttention)
        val seek = trigger as CameraAttentionTrigger.SeekAttention
        assertEquals(45L, seek.aloneMinutes)
        assertTrue(seek.spokenLine.contains("45 min"))
    }

    @Test
    fun evaluateAttention_respectsQuietHoursAndCooldown() {
        val baseTime = 10_000_000L
        val fortyFiveMinLater = baseTime + 45L * 60_000L

        val prev = VisualAwarenessState(
            enabled = true,
            hasPermission = true,
            lastPersonSeenAtMs = baseTime,
            consecutiveAloneChecks = 3,
            personPresent = false,
        )
        val newObs = VisualObservation(timestampMs = fortyFiveMinLater, personPresent = false)

        val quietTrigger = CameraAttentionPolicy.evaluateAttention(
            previousState = prev,
            newObservation = newObs,
            updatedState = prev.copy(lastCheckAtMs = fortyFiveMinLater),
            proactiveLevel = "default",
            isQuietHours = true,
            nowMs = fortyFiveMinLater,
        )
        assertEquals(CameraAttentionTrigger.None, quietTrigger)

        val cooldownTrigger = CameraAttentionPolicy.evaluateAttention(
            previousState = prev,
            newObservation = newObs,
            updatedState = prev.copy(
                lastCheckAtMs = fortyFiveMinLater,
                lastAttentionPromptAtMs = fortyFiveMinLater - 10L * 60_000L,
            ),
            proactiveLevel = "default",
            isQuietHours = false,
            nowMs = fortyFiveMinLater,
        )
        assertEquals(CameraAttentionTrigger.None, cooldownTrigger)
    }

    @Test
    fun evaluateAttention_triggersWelcomeBackWhenKnownUserReturnsAfterBeingAlone() {
        val baseTime = 20_000_000L
        val oneHourLater = baseTime + 60L * 60_000L

        val prev = VisualAwarenessState(
            enabled = true,
            hasPermission = true,
            lastPersonSeenAtMs = baseTime,
            consecutiveAloneChecks = 4,
            personPresent = false,
        )
        val newObs = VisualObservation(
            timestampMs = oneHourLater,
            personPresent = true,
            personCount = 1,
            likelyKnownUser = true,
            userIdentityNote = "Mismo usuario",
        )
        val updated = prev.copy(
            lastCheckAtMs = oneHourLater,
            lastPersonSeenAtMs = oneHourLater,
            consecutiveAloneChecks = 0,
            personPresent = true,
            likelyKnownUser = true,
        )

        val trigger = CameraAttentionPolicy.evaluateAttention(
            previousState = prev,
            newObservation = newObs,
            updatedState = updated,
            proactiveLevel = "default",
            isQuietHours = false,
            nowMs = oneHourLater,
        )

        assertTrue(trigger is CameraAttentionTrigger.WelcomeBack)
        val welcome = trigger as CameraAttentionTrigger.WelcomeBack
        assertTrue(welcome.recognizedUser)
        assertEquals(60L, welcome.awayMinutes)
        assertTrue(welcome.spokenLine.contains("60 minutos"))
    }

    @Test
    fun visualAwarenessState_formatsPromptDigestAndNormalizesIntervals() {
        assertEquals(15, CameraAttentionPolicy.normalizeIntervalMinutes(14))
        assertEquals(5, CameraAttentionPolicy.normalizeIntervalMinutes(2))
        assertEquals(60, CameraAttentionPolicy.normalizeIntervalMinutes(90))

        val now = 50_000_000L
        val st = VisualAwarenessState(
            enabled = true,
            hasPermission = true,
            intervalMinutes = 15,
            lensPreference = CameraLensPreference.FRONT,
            lastCheckAtMs = now - 120_000L,
            lastPersonSeenAtMs = now - 120_000L,
            personPresent = true,
            personCount = 1,
            likelyKnownUser = true,
            userIdentityNote = "Con auriculares",
            lastLensUsed = "FRONT",
            environment = "oficina iluminada",
            situation = "revisando código",
            summary = "Estás en la oficina revisando código.",
        )

        val digest = st.formatForPrompt(now)
        assertTrue(digest.contains("El usuario habitual (Con auriculares)"))
        assertTrue(digest.contains("oficina iluminada"))
        assertTrue(digest.contains("revisando código"))
        assertFalse(digest.isBlank())
    }

    @Test
    fun toolSchemas_containsVisionLookTool() {
        val jsonArr = MurToolSchemas.toOpenAiToolsJson()
        val names = (0 until jsonArr.length()).map {
            jsonArr.getJSONObject(it).getJSONObject("function").getString("name")
        }
        assertTrue("vision_look should be registered in MurToolSchemas", "vision_look" in names)
    }
}
