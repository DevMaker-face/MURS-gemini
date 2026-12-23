package com.example

import android.app.PendingIntent
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.test.core.app.ApplicationProvider
import com.example.domain.MurToolSchemas
import com.example.domain.MurTools
import com.example.notifications.BridgedNotification
import com.example.notifications.NotificationActionKind
import com.example.notifications.NotificationBridgeRepository
import com.example.notifications.NotificationRuntimeHandles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class NotificationBridgeCompatibilityTest {

    @Before
    fun setUp() {
        NotificationBridgeRepository.resetDedupStateForTests()
    }

    private fun sampleNotification(
        id: String,
        pkg: String,
        appName: String,
        sender: String,
        content: String,
        isWhatsApp: Boolean = false,
        canReply: Boolean = true,
    ) = BridgedNotification(
        id = id,
        sbnKey = "0|$pkg|1|$id|100",
        packageName = pkg,
        appName = appName,
        isWhatsApp = isWhatsApp,
        isMessaging = true,
        sender = sender,
        conversationTitle = "",
        title = sender,
        content = content,
        canReply = canReply,
        timestampMs = 10_000L,
    )

    @Test
    fun knownMessagingPackagesAndFriendlyNamesCoverMajorPlatforms() {
        val expected = mapOf(
            "com.whatsapp" to "WhatsApp",
            "com.whatsapp.w4b" to "WhatsApp Business",
            "org.telegram.messenger" to "Telegram",
            "org.thunderdog.challegram" to "Telegram X",
            "com.twitter.android" to "X",
            "com.zhiliaoapp.musically" to "TikTok",
            "com.ss.android.ugc.trill" to "TikTok",
            "com.zhiliaoapp.musically.go" to "TikTok Lite",
            "com.google.android.youtube" to "YouTube",
            "com.google.android.apps.youtube.creator" to "YouTube Studio",
            "com.instagram.android" to "Instagram",
            "com.instagram.barcelona" to "Threads",
            "com.facebook.orca" to "Messenger",
            "com.facebook.mlite" to "Messenger Lite",
            "com.facebook.katana" to "Facebook",
            "com.discord" to "Discord",
            "org.thoughtcrime.securesms" to "Signal",
            "com.snapchat.android" to "Snapchat",
            "com.linkedin.android" to "LinkedIn",
            "com.slack" to "Slack",
            "com.microsoft.teams" to "Teams",
            "com.reddit.frontpage" to "Reddit",
            "xyz.blueskyweb.app" to "Bluesky",
            "com.google.android.apps.messaging" to "Mensajes",
            "com.samsung.android.messaging" to "Mensajes",
            "com.google.android.gm" to "Gmail",
            "com.microsoft.office.outlook" to "Outlook",
        )
        expected.forEach { (pkg, label) ->
            assertTrue("Expected known messaging package: $pkg", NotificationBridgeRepository.isKnownMessagingPackage(pkg))
            assertEquals(label, NotificationBridgeRepository.friendlyAppName(pkg, resolvedLabel = pkg))
        }
        // Twitter label must normalize to canonical "X" even if system reports "Twitter".
        assertEquals("X", NotificationBridgeRepository.friendlyAppName("com.twitter.android", "Twitter"))
        assertFalse(NotificationBridgeRepository.isKnownMessagingPackage("com.example.calculator"))
    }

    @Test
    fun shortAliasXMatchesXWithoutFalseSubstringHits() {
        val other = sampleNotification(
            id = "n_other",
            pkg = "com.example.notes",
            appName = "Notas",
            sender = "Recordatorio",
            content = "Próximo texto importante",
        )
        val xItem = sampleNotification(
            id = "n_x",
            pkg = "com.twitter.android",
            appName = "X",
            sender = "@dev",
            content = "Hola por DM",
        )
        NotificationBridgeRepository.publishFromListener(other, NotificationRuntimeHandles(other.sbnKey), emitIncomingEvent = false)
        assertNull(NotificationBridgeRepository.findNotification("x"))

        NotificationBridgeRepository.publishFromListener(xItem, NotificationRuntimeHandles(xItem.sbnKey), emitIncomingEvent = false)
        assertEquals("n_x", NotificationBridgeRepository.findNotification("x")?.id)
        assertEquals("n_x", NotificationBridgeRepository.findNotification("twitter")?.id)
    }

    @Test
    fun aliasesResolveForPopularMessagingAndSocialApps() {
        val cases = listOf(
            Triple("n_wa", "com.whatsapp", "wa"),
            Triple("n_tg", "org.telegram.messenger", "tg"),
            Triple("n_tt", "com.zhiliaoapp.musically", "tt"),
            Triple("n_yt", "com.google.android.youtube", "yt"),
            Triple("n_ig", "com.instagram.android", "ig"),
            Triple("n_fb", "com.facebook.orca", "fb"),
            Triple("n_sms", "com.google.android.apps.messaging", "sms"),
        )
        cases.forEach { (id, pkg, alias) ->
            NotificationBridgeRepository.resetDedupStateForTests()
            val item = sampleNotification(id = id, pkg = pkg, appName = "App", sender = "Ana", content = "Hola")
            NotificationBridgeRepository.publishFromListener(item, NotificationRuntimeHandles(item.sbnKey), emitIncomingEvent = false)
            assertTrue("Alias $alias should match $pkg", NotificationBridgeRepository.matchesAppAlias(item, alias))
            assertEquals(id, NotificationBridgeRepository.findNotification(alias)?.id)
        }
    }

    @Test
    fun contextualSuggestionsUseAppSpecificReplyLabels() {
        val wa = NotificationBridgeRepository.buildContextualSuggestions(
            appName = "WhatsApp",
            isWhatsApp = true,
            sender = "Ana",
            content = "Hola",
            urls = emptyList(),
            canReply = true,
            packageName = "com.whatsapp",
        )
        assertEquals("Responder WhatsApp", wa.first { it.kind == NotificationActionKind.REPLY }.label)

        val x = NotificationBridgeRepository.buildContextualSuggestions(
            appName = "X",
            isWhatsApp = false,
            sender = "@ana",
            content = "Hola",
            urls = emptyList(),
            canReply = true,
            packageName = "com.twitter.android",
        )
        assertEquals("Responder en X", x.first { it.kind == NotificationActionKind.REPLY }.label)

        val tiktok = NotificationBridgeRepository.buildContextualSuggestions(
            appName = "TikTok",
            isWhatsApp = false,
            sender = "@user",
            content = "Buen video",
            urls = emptyList(),
            canReply = true,
            packageName = "com.zhiliaoapp.musically",
        )
        assertEquals("Responder en TikTok", tiktok.first { it.kind == NotificationActionKind.REPLY }.label)

        val youtube = NotificationBridgeRepository.buildContextualSuggestions(
            appName = "YouTube",
            isWhatsApp = false,
            sender = "Canal",
            content = "Nuevo comentario",
            urls = emptyList(),
            canReply = true,
            packageName = "com.google.android.youtube",
        )
        assertEquals("Responder en YouTube", youtube.first { it.kind == NotificationActionKind.REPLY }.label)
    }

    @Test
    fun pickBestReplyActionSkipsNullIntentAndPrefersFreeFormReply() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            1,
            Intent("com.example.TEST_REPLY"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )

        val nullIntentAction = NotificationCompat.Action.Builder(0, "Responder", null)
            .addRemoteInput(RemoteInput.Builder("key_null").setAllowFreeFormInput(true).build())
            .build()

        val choicesOnlyInput = RemoteInput.Builder("key_choice")
            .setAllowFreeFormInput(false)
            .setChoices(arrayOf("OK", "Gracias"))
            .build()
        val choicesAction = NotificationCompat.Action.Builder(0, "Reaccionar", pendingIntent)
            .addRemoteInput(choicesOnlyInput)
            .build()

        val freeFormInput = RemoteInput.Builder("key_free")
            .setAllowFreeFormInput(true)
            .build()
        val freeFormAction = NotificationCompat.Action.Builder(0, "Responder", pendingIntent)
            .addRemoteInput(freeFormInput)
            .build()

        val picked = NotificationBridgeRepository.pickBestReplyAction(
            listOf(nullIntentAction, choicesAction, freeFormAction),
        )
        assertSame(freeFormAction, picked)

        val pickedInput = NotificationBridgeRepository.pickBestFreeFormRemoteInput(
            arrayOf(choicesOnlyInput, freeFormInput),
        )
        assertSame(freeFormInput, pickedInput)

        assertNull(NotificationBridgeRepository.pickBestReplyAction(listOf(nullIntentAction)))
    }

    @Test
    fun toolSchemasExposeMessagingAndReplyableFilters() {
        val arr = MurToolSchemas.toOpenAiToolsJson(setOf("notifications_list", "notifications_reply"))
        assertEquals(2, arr.length())
        var listTool = arr.getJSONObject(0).getJSONObject("function")
        if (listTool.getString("name") != "notifications_list") {
            listTool = arr.getJSONObject(1).getJSONObject("function")
        }
        val enumValues = listTool
            .getJSONObject("parameters")
            .getJSONObject("properties")
            .getJSONObject("filter")
            .getJSONArray("enum")
        val values = (0 until enumValues.length()).map { enumValues.getString(it) }
        assertTrue(values.contains("messaging"))
        assertTrue(values.contains("replyable"))
        assertTrue(values.contains("whatsapp"))
    }

    @Test
    fun fastToolSubsetIncludesNotificationsReplyForMessagingRequests() {
        val positivePrompts = listOf(
            "Responde mi whatsapp de Ana",
            "Contesta el mensaje en Telegram",
            "Revisa mis mensajes en X",
            "Responde el comentario de TikTok",
            "Responde ese comentario en YouTube",
            "Mira el DM de Instagram",
            "Hay algo en Discord?",
            "Contesta en Signal",
            "Responde el SMS",
        )
        positivePrompts.forEach { prompt ->
            val tools = MurTools.fastToolSubsetNames(prompt)
            assertTrue("Missing notifications_reply for: $prompt", "notifications_reply" in tools)
            assertTrue("Missing notifications_list for: $prompt", "notifications_list" in tools)
            assertTrue("Missing notifications_action for: $prompt", "notifications_action" in tools)
        }

        val unrelated = MurTools.fastToolSubsetNames("Ayúdame a estudiar para el examen de cálculo")
        assertFalse("Should not trigger on 'examen'", "notifications_reply" in unrelated)
        assertNotNull(unrelated)
    }

    @Test
    fun colloquialPhrasesTriggerActionGroundingAndMessagingTools() {
        val phrases = listOf(
            "Dile a Ana que ya voy",
            "Mándale un wsp a Carlos que llego tarde",
            "Escríbele por wasap que sí",
            "Avísale por Telegram que gracias",
            "Ponle en IG que qué bueno",
            "Dile en X que lo reviso hoy",
            "Qué me escribió mamá",
        )
        phrases.forEach { text ->
            assertTrue(
                "ActionGroundingVerifier should treat as action: $text",
                com.example.capabilities.agent.ActionGroundingVerifier.looksLikeActionRequest(text),
            )
            val subset = MurTools.fastToolSubsetNames(text)
            assertTrue("fastToolSubsetNames missing notifications_reply for: $text", "notifications_reply" in subset)
            assertTrue("fastToolSubsetNames missing notifications_list for: $text", "notifications_list" in subset)
        }
    }

    @Test
    fun activeSenderMentionUnlocksNotificationToolsEvenWithoutAppKeyword() {
        val anaMsg = sampleNotification(
            id = "n_ana",
            pkg = "com.whatsapp",
            appName = "WhatsApp",
            sender = "Valeria",
            content = "¿Pasas hoy?",
            isWhatsApp = true,
        )
        NotificationBridgeRepository.publishFromListener(anaMsg, NotificationRuntimeHandles(anaMsg.sbnKey), emitIncomingEvent = false)

        val subset = MurTools.fastToolSubsetNames("avísale a Valeria en 5 minutos")
        assertTrue("Expected notifications_reply when active sender is mentioned", "notifications_reply" in subset)
    }

    @Test
    fun findNotificationResolvesCompoundQueriesAndPrefersReplyable() {
        val promo = sampleNotification(
            id = "n_tt_promo",
            pkg = "com.zhiliaoapp.musically",
            appName = "TikTok",
            sender = "TikTok",
            content = "Nuevo video en tendencia",
            canReply = false,
        )
        val dm = sampleNotification(
            id = "n_tt_dm",
            pkg = "com.zhiliaoapp.musically",
            appName = "TikTok",
            sender = "Lucas",
            content = "¿Viste esto?",
            canReply = true,
        )
        val wa = sampleNotification(
            id = "n_wa_ana",
            pkg = "com.whatsapp",
            appName = "WhatsApp",
            sender = "Ana María",
            content = "Avísame al salir",
            isWhatsApp = true,
            canReply = true,
        )
        NotificationBridgeRepository.publishFromListener(promo, NotificationRuntimeHandles(promo.sbnKey), emitIncomingEvent = false)
        NotificationBridgeRepository.publishFromListener(dm, NotificationRuntimeHandles(dm.sbnKey), emitIncomingEvent = false)
        NotificationBridgeRepository.publishFromListener(wa, NotificationRuntimeHandles(wa.sbnKey), emitIncomingEvent = false)

        assertEquals("n_tt_dm", NotificationBridgeRepository.findNotification("tiktok", preferReplyable = true)?.id)
        assertEquals("n_wa_ana", NotificationBridgeRepository.findNotification("WhatsApp de Ana", preferReplyable = true)?.id)
        assertEquals("n_wa_ana", NotificationBridgeRepository.findNotification("wsp de Ana")?.id)
        assertEquals("n_wa_ana", NotificationBridgeRepository.findNotification("el último whatsapp", preferReplyable = true)?.id)
    }

    @Test
    fun userLearningEngineDoesNotSwallowExplicitReplyOrders() {
        assertNull(
            com.example.domain.UserLearningEngine.classifyNotificationDecision(
                userText = "Sí, dile que llego en 10 minutos",
                activeOfferSender = "Ana",
            ),
        )
        assertNull(
            com.example.domain.UserLearningEngine.classifyNotificationDecision(
                userText = "No la leas, respóndele que luego",
                activeOfferSender = "Ana",
            ),
        )
    }
}
