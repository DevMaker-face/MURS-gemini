package com.example

import com.example.domain.PresentationContentParser
import com.example.domain.PresentationSourceKind
import com.example.notifications.BridgedNotification
import com.example.notifications.NotificationBridgeRepository
import com.example.notifications.NotificationRuntimeHandles
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PresentationAndNotificationDedupTest {

    @Before
    fun setUp() {
        NotificationBridgeRepository.resetDedupStateForTests()
    }

    private fun whatsappNotification(
        id: String,
        sbnKey: String,
        sender: String,
        conversationTitle: String = "",
        content: String,
        timestampMs: Long = 10_000L,
    ) = BridgedNotification(
        id = id,
        sbnKey = sbnKey,
        packageName = "com.whatsapp",
        appName = "WhatsApp",
        isWhatsApp = true,
        isMessaging = true,
        sender = sender,
        conversationTitle = conversationTitle,
        title = conversationTitle.ifBlank { sender },
        content = content,
        timestampMs = timestampMs,
    )

    @Test
    fun whatsappTripleBurstAcrossDistinctKeys_emitsOnlyOnce() = runTest {
        val emitted = mutableListOf<BridgedNotification>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            NotificationBridgeRepository.incomingEvents.take(3).toList(emitted)
        }

        val base = 1_000_000L
        val child = whatsappNotification(
            id = "wa_1",
            sbnKey = "0|com.whatsapp|1|chat_ana|100",
            sender = "Ana",
            content = "Hola, ¿nos vemos hoy?",
            timestampMs = base,
        )
        val prefixedRepost = whatsappNotification(
            id = "wa_2",
            sbnKey = "0|com.whatsapp|2|chat_ana|100",
            sender = "WhatsApp",
            conversationTitle = "Ana",
            content = "Ana: Hola, ¿nos vemos hoy?",
            timestampMs = base + 180L,
        )
        val summaryEcho = whatsappNotification(
            id = "wa_3",
            sbnKey = "0|com.whatsapp|3|group_summary|100",
            sender = "WhatsApp",
            content = "2 mensajes nuevos de Ana",
            timestampMs = base + 320L,
        )

        NotificationBridgeRepository.publishFromListener(
            notification = child,
            handles = NotificationRuntimeHandles(sbnKey = child.sbnKey),
            isSummary = false,
            emitIncomingEvent = true,
            nowMs = base,
        )
        NotificationBridgeRepository.publishFromListener(
            notification = prefixedRepost,
            handles = NotificationRuntimeHandles(sbnKey = prefixedRepost.sbnKey),
            isSummary = false,
            emitIncomingEvent = true,
            nowMs = base + 180L,
        )
        NotificationBridgeRepository.publishFromListener(
            notification = summaryEcho,
            handles = NotificationRuntimeHandles(sbnKey = summaryEcho.sbnKey),
            isSummary = true,
            emitIncomingEvent = true,
            nowMs = base + 320L,
        )

        // Emit a genuinely different message outside window to verify stream stays healthy
        val next = whatsappNotification(
            id = "wa_4",
            sbnKey = "0|com.whatsapp|4|chat_luis|100",
            sender = "Luis",
            content = "Ya subí los archivos",
            timestampMs = base + 20_000L,
        )
        NotificationBridgeRepository.publishFromListener(
            notification = next,
            handles = NotificationRuntimeHandles(sbnKey = next.sbnKey),
            isSummary = false,
            emitIncomingEvent = true,
            nowMs = base + 20_000L,
        )

        job.cancel()
        assertEquals(listOf("wa_1", "wa_4"), emitted.map { it.id })
    }

    @Test
    fun whatsappNoiseAndCountSummaries_areFiltered() {
        assertTrue(
            NotificationBridgeRepository.isWhatsAppNoiseOrSummary(
                isSummary = true,
                title = "WhatsApp",
                content = "3 new messages",
                hasMessagingStyle = true,
                hasReplyAction = false,
                isOngoing = false,
            ),
        )
        assertTrue(
            NotificationBridgeRepository.isWhatsAppNoiseOrSummary(
                isSummary = false,
                title = "WhatsApp",
                content = "2 nuevos mensajes",
                hasMessagingStyle = false,
                hasReplyAction = false,
                isOngoing = false,
            ),
        )
        assertTrue(
            NotificationBridgeRepository.isWhatsAppNoiseOrSummary(
                isSummary = false,
                title = "WhatsApp",
                content = "Comprobando mensajes...",
                hasMessagingStyle = false,
                hasReplyAction = false,
                isOngoing = true,
            ),
        )
        assertFalse(
            NotificationBridgeRepository.isWhatsAppNoiseOrSummary(
                isSummary = false,
                title = "Ana",
                content = "¿Puedes revisar el documento?",
                hasMessagingStyle = true,
                hasReplyAction = true,
                isOngoing = false,
            ),
        )
    }

    @Test
    fun reconnectSilentSeed_suppressesImmediateDuplicateReplay() {
        val now = 2_000_000L
        val existing = whatsappNotification(
            id = "wa_seed",
            sbnKey = "0|com.whatsapp|10|ana|100",
            sender = "Ana",
            content = "Llegué bien",
            timestampMs = now,
        )
        NotificationBridgeRepository.publishFromListener(
            notification = existing,
            handles = NotificationRuntimeHandles(sbnKey = existing.sbnKey),
            isSummary = false,
            emitIncomingEvent = false,
            nowMs = now,
        )

        val replayed = existing.copy(id = "wa_replay", sbnKey = "0|com.whatsapp|11|ana|100")
        val shouldEmit = NotificationBridgeRepository.shouldEmitIncomingEvent(
            notification = replayed,
            isSummary = false,
            nowMs = now + 2_000L,
        )
        assertFalse(shouldEmit)

        val laterNew = existing.copy(id = "wa_new", content = "Otra cosa", sbnKey = "0|com.whatsapp|12|ana|100")
        assertTrue(
            NotificationBridgeRepository.shouldEmitIncomingEvent(
                notification = laterNew,
                isSummary = false,
                nowMs = now + 2_500L,
            ),
        )
    }

    @Test
    fun presentationParser_splitsSlidesAndInfersSourceKinds() {
        val deckText = """
            # Portada
            Resumen ejecutivo
            ---
            ## Métricas
            - Crecimiento: 25%
            ---
            ## Próximos pasos
            1. Lanzar piloto
        """.trimIndent()
        val slides = PresentationContentParser.splitSlides(deckText)
        assertEquals(3, slides.size)
        assertEquals(
            PresentationSourceKind.SLIDES,
            PresentationContentParser.inferKind(PresentationSourceKind.AUTO, "", "", deckText, slides),
        )

        assertEquals(
            PresentationSourceKind.BROWSER,
            PresentationContentParser.inferKind(PresentationSourceKind.AUTO, "https://www.youtube.com/watch?v=abc", "", "", emptyList()),
        )
        assertEquals(
            PresentationSourceKind.CODE,
            PresentationContentParser.inferKind(PresentationSourceKind.AUTO, "", "scripts/analisis.py", "print(1)", listOf("print(1)")),
        )
        assertEquals(
            PresentationSourceKind.BROWSER,
            PresentationContentParser.inferKind(PresentationSourceKind.AUTO, "", "informe.html", "<h1>Hola</h1>", emptyList()),
        )
        assertEquals(
            PresentationSourceKind.CODE,
            PresentationContentParser.inferKind(PresentationSourceKind.AUTO, "", "", "```kotlin\nfun main() {}\n```", listOf("```kotlin\nfun main() {}\n```")),
        )
        assertEquals(
            PresentationSourceKind.DOCUMENT,
            PresentationContentParser.inferKind(PresentationSourceKind.SLIDES, "", "", "Texto sin separadores", listOf("Texto sin separadores")),
        )
    }
}
