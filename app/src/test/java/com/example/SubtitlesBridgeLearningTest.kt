package com.example

import com.example.domain.LearnedUserTrait
import com.example.domain.LearningCategory
import com.example.domain.MurToolSchemas
import com.example.domain.NotificationRulePolicy
import com.example.domain.NotificationSenderRule
import com.example.domain.SubtitleCueEngine
import com.example.domain.UserLearningEngine
import com.example.notifications.BridgedNotification
import com.example.notifications.BridgedNotificationAction
import com.example.notifications.NotificationActionKind
import com.example.notifications.NotificationBridgeRepository
import com.example.notifications.NotificationRuntimeHandles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitlesBridgeLearningTest {

    @Test
    fun subtitleCueEngineSplitsLongSpeechIntoTwoLineDynamicChunks() {
        val text = "Hola, acabo de revisar tus mensajes de WhatsApp. Tienes una invitación para cenar hoy a las ocho y también un enlace interesante para abrir."
        val cues = SubtitleCueEngine.buildCues(text, maxCharsPerCue = 76)

        assertTrue("Long reply should produce multiple dynamic cues", cues.size >= 2)
        cues.forEach { cue ->
            assertTrue("Cue exceeded bound (${cue.text.length}): ${cue.text}", cue.text.length <= 92)
            assertTrue(cue.endFraction >= cue.startFraction)
        }
        assertEquals(0f, cues.first().startFraction, 0.001f)
        assertEquals(1f, cues.last().endFraction, 0.001f)

        val midCue = SubtitleCueEngine.cueForProgress(cues, 0.55f)
        assertNotNull(midCue)
        val lateCue = SubtitleCueEngine.cueForCharIndex(cues, text.length - 10)
        assertEquals(cues.last().text, lateCue?.text)
    }

    @Test
    fun subtitleTailWindowKeepsLatestWordsCleanly() {
        val longTranscript = "mur por favor revisa los mensajes de whatsapp que llegaron hoy en la tarde y responde a carlos que llego a las ocho"
        val window = SubtitleCueEngine.tailWindow(longTranscript, maxChars = 60)
        assertTrue(window.startsWith("…"))
        assertTrue(window.endsWith("ocho"))
        assertTrue(window.length <= 64)
    }

    @Test
    fun notificationBridgeDetectsOtpUrlsAndContextualSuggestions() {
        val otpMsg = "Tu código de verificación de WhatsApp es 482910. No lo compartas."
        assertTrue(NotificationBridgeRepository.isSensitiveOtpMessage(otpMsg))

        val normalMsg = "Oye, ¿nos vemos mañana a las 19:30? Mira el lugar aquí https://maps.example.com/cafe"
        assertFalse(NotificationBridgeRepository.isSensitiveOtpMessage(normalMsg))
        val urls = NotificationBridgeRepository.extractUrls(normalMsg)
        assertEquals(listOf("https://maps.example.com/cafe"), urls)

        val suggestions = NotificationBridgeRepository.buildContextualSuggestions(
            appName = "WhatsApp",
            isWhatsApp = true,
            sender = "Camila",
            content = normalMsg,
            urls = urls,
            canReply = true,
            quickActions = listOf(BridgedNotificationAction(1, "Marcar como leído", isReply = false)),
        )

        val kinds = suggestions.map { it.kind }
        assertTrue(NotificationActionKind.REPLY in kinds)
        assertTrue(NotificationActionKind.OPEN_BACKGROUND in kinds)
        assertTrue(NotificationActionKind.ADD_CALENDAR in kinds)
    }

    @Test
    fun userLearningEngineRanksContextuallyAndDetectsQuickPreferences() {
        val traits = listOf(
            LearnedUserTrait(
                id = "1",
                category = LearningCategory.HABIT,
                subject = "Noticias",
                detail = "Prefiere resúmenes de tecnología por la mañana.",
                confidence = 0.7f,
            ),
            LearnedUserTrait(
                id = "2",
                category = LearningCategory.RELATIONSHIP,
                subject = "Mamá",
                detail = "Contacto prioritario en WhatsApp; responder siempre con tono cariñoso.",
                confidence = 0.85f,
                uses = 4,
            ),
        )

        val ranked = UserLearningEngine.rankTraitsForContext(
            traits = traits,
            contextText = "llegó un mensaje de mamá",
            activeSendersOrApps = listOf("Mamá", "WhatsApp"),
        )
        assertEquals("Mamá", ranked.first().subject)

        val detected = UserLearningEngine.detectQuickUserPreference("por favor habla más corto y directo")
        assertNotNull(detected)
        assertEquals(LearningCategory.PREFERENCE, detected?.first)
    }

    @Test
    fun notificationDecisionClassifierHandlesDeclineAcceptIgnoreAndUnignore() {
        assertTrue(
            UserLearningEngine.classifyNotificationDecision("no", "Carlos")
                is UserLearningEngine.NotificationDecisionIntent.DeclineRead,
        )
        assertTrue(
            UserLearningEngine.classifyNotificationDecision("no lo leas ni lo abras", "Carlos")
                is UserLearningEngine.NotificationDecisionIntent.DeclineRead,
        )
        assertNull(UserLearningEngine.classifyNotificationDecision("no", activeOfferSender = null))

        val acceptOnce = UserLearningEngine.classifyNotificationDecision("sí", "Carlos")
        assertEquals(UserLearningEngine.NotificationDecisionIntent.AcceptRead(always = false), acceptOnce)

        val acceptAlways = UserLearningEngine.classifyNotificationDecision("sí siempre léelo", "Carlos")
        assertEquals(UserLearningEngine.NotificationDecisionIntent.AcceptRead(always = true), acceptAlways)

        val ignoreCarlos = UserLearningEngine.classifyNotificationDecision("no me avises sobre mensajes de Carlos")
        assertEquals(UserLearningEngine.NotificationDecisionIntent.IgnoreTarget("carlos"), ignoreCarlos)

        val ignoreActive = UserLearningEngine.classifyNotificationDecision("no me avises sobre mensajes de ese contacto", "Camila")
        assertEquals(UserLearningEngine.NotificationDecisionIntent.IgnoreTarget("Camila"), ignoreActive)

        val unignore = UserLearningEngine.classifyNotificationDecision("vuelve a avisarme sobre mensajes de Carlos")
        assertEquals(UserLearningEngine.NotificationDecisionIntent.UnignoreTarget("carlos"), unignore)
    }

    @Test
    fun notificationDigestMasksUnreadFirstTimeMessagesAndHidesDeclinedOrIgnored() {
        val idCarlos = "test_carlos_${System.nanoTime()}"
        val idCamila = "test_camila_${System.nanoTime()}"
        val sbnCarlos = "sbn_$idCarlos"
        val sbnCamila = "sbn_$idCamila"

        try {
            NotificationBridgeRepository.publishFromListener(
                BridgedNotification(
                    id = idCarlos,
                    sbnKey = sbnCarlos,
                    packageName = "com.whatsapp",
                    appName = "WhatsApp",
                    isWhatsApp = true,
                    isMessaging = true,
                    sender = "Carlos",
                    conversationTitle = "Carlos",
                    title = "Carlos",
                    content = "Secreto que no debe leerse sin permiso",
                    isReadByMur = false,
                ),
                NotificationRuntimeHandles(sbnKey = sbnCarlos),
            )
            NotificationBridgeRepository.publishFromListener(
                BridgedNotification(
                    id = idCamila,
                    sbnKey = sbnCamila,
                    packageName = "com.whatsapp",
                    appName = "WhatsApp",
                    isWhatsApp = true,
                    isMessaging = true,
                    sender = "Camila",
                    conversationTitle = "Camila",
                    title = "Camila",
                    content = "Nos vemos a las cinco",
                    isReadByMur = false,
                ),
                NotificationRuntimeHandles(sbnKey = sbnCamila),
            )

            // 1. Before consent or ALWAYS_READ rule, raw content is masked
            val firstPassDigest = NotificationBridgeRepository.buildDigestForBrain(limit = 10)
            assertTrue(firstPassDigest.contains("Carlos"))
            assertFalse(firstPassDigest.contains("Secreto que no debe leerse sin permiso"))
            assertTrue(firstPassDigest.contains("pendiente de permiso para leer"))

            // 2. When IGNORE rule exists for Carlos and ALWAYS_READ exists for Camila:
            val rules = listOf(
                NotificationSenderRule(id = "r1", target = "Carlos", policy = NotificationRulePolicy.IGNORE),
                NotificationSenderRule(id = "r2", target = "Camila", policy = NotificationRulePolicy.ALWAYS_READ),
            )
            val ruledDigest = NotificationBridgeRepository.buildDigestForBrain(limit = 10, rules = rules)
            assertFalse(ruledDigest.contains("Carlos"))
            assertTrue(ruledDigest.contains("Camila"))
            assertTrue(ruledDigest.contains("Nos vemos a las cinco"))

            // 3. When user declines Camila explicitly, Camila disappears too
            NotificationBridgeRepository.markDeclinedByUser(idCamila)
            val declinedDigest = NotificationBridgeRepository.buildDigestForBrain(limit = 10, rules = rules)
            assertFalse(declinedDigest.contains("Camila"))
            assertFalse(declinedDigest.contains("Nos vemos a las cinco"))
        } finally {
            NotificationBridgeRepository.removeBySbnKey(sbnCarlos)
            NotificationBridgeRepository.removeBySbnKey(sbnCamila)
        }
    }

    @Test
    fun toolSchemasExposeNotificationBridgeRuleAndLearningTools() {
        val toolsArray = MurToolSchemas.toOpenAiToolsJson()
        val names = (0 until toolsArray.length()).map {
            toolsArray.getJSONObject(it).getJSONObject("function").getString("name")
        }.toSet()
        assertTrue("notifications_list" in names)
        assertTrue("notifications_reply" in names)
        assertTrue("notifications_action" in names)
        assertTrue("notifications_rule" in names)
        assertTrue("user_learn" in names)
        assertTrue("user_profile_read" in names)
        assertTrue("video_play" in names)
        assertTrue("video_control" in names)
        assertTrue("email_action" in names)
        assertTrue("device_action" in names)
        assertTrue("create_program" in names)
        assertTrue("list_programs" in names)
        assertTrue("run_program" in names)
    }

    @Test
    fun notificationBridgeSuggestsStudioVideoAndEmailActions() {
        val ytMessage = "Mira este tutorial genial: https://youtu.be/dQw4w9WgXcQ"
        val ytUrls = NotificationBridgeRepository.extractUrls(ytMessage)
        val videoSuggestions = NotificationBridgeRepository.buildContextualSuggestions(
            appName = "WhatsApp",
            isWhatsApp = true,
            sender = "Carlos",
            content = ytMessage,
            urls = ytUrls,
            canReply = true,
            packageName = "com.whatsapp",
        )
        assertTrue(videoSuggestions.any { it.kind == NotificationActionKind.PLAY_VIDEO })

        val emailSuggestions = NotificationBridgeRepository.buildContextualSuggestions(
            appName = "Gmail",
            isWhatsApp = false,
            sender = "Soporte",
            content = "Factura de servicio adjunta",
            urls = emptyList(),
            canReply = false,
            packageName = "com.google.android.gm",
        )
        assertTrue(emailSuggestions.any { it.kind == NotificationActionKind.OPEN_EMAIL_STUDIO })
    }
}
