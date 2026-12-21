package com.example

import com.example.capabilities.agent.AgentMailbox
import com.example.capabilities.agent.AgentMessage
import com.example.capabilities.agent.AgentMessageStatus
import com.example.capabilities.agent.AgentMessageType
import com.example.capabilities.agent.ComplexityClassifier
import com.example.capabilities.agent.MAILBOX_RECIPIENT_MUR
import com.example.capabilities.agent.ModelRouter
import com.example.capabilities.agent.MurAgentOrchestrator
import com.example.capabilities.agent.SubAgentLlmDriver
import com.example.capabilities.agent.SubAgentRole
import com.example.capabilities.agent.SubAgentSession
import com.example.capabilities.agent.SubAgentStatus
import com.example.capabilities.agent.TaskComplexityTier
import com.example.capabilities.background.SleepPhase
import com.example.capabilities.background.SleepRoutineManager
import com.example.capabilities.context.ContextAwarenessHub
import com.example.data.MurUserPrefs
import com.example.domain.GeminiApiConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger

class SwarmAndSleepTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun complexityClassifier_routesByDifficulty() {
        val fast = ComplexityClassifier.classify("hola, ¿cómo estás?")
        assertEquals(TaskComplexityTier.FAST, fast.tier)

        val standard = ComplexityClassifier.classify("busca en internet el clima de mañana y crea una nota")
        assertEquals(TaskComplexityTier.STANDARD, standard.tier)

        val complex = ComplexityClassifier.classify("coordina varios agentes en paralelo para investigar y programar una arquitectura completa")
        assertEquals(TaskComplexityTier.COMPLEX, complex.tier)

        assertTrue(ComplexityClassifier.looksLikeTechnicalError("SyntaxError: unexpected token in module.js"))
        assertFalse(ComplexityClassifier.looksLikeTechnicalError("Informe completado con 3 fuentes verificadas y archivo guardado."))
    }

    @Test
    fun agentMailbox_persistsAndEmitsWakeUp() = runBlocking {
        val dir = tmp.newFolder("mailbox")
        val mailbox = AgentMailbox(dir)

        val received = mutableListOf<AgentMessage>()
        val collector = launch(Dispatchers.Unconfined) {
            received += mailbox.incoming.first()
        }
        val sent = mailbox.send(
            missionId = "cl_1",
            fromId = "sa_a",
            toId = MAILBOX_RECIPIENT_MUR,
            type = AgentMessageType.REPORT,
            payload = "Investigación lista",
            evidence = listOf("fuentes.md"),
        )
        withTimeout(2_000L) { collector.join() }

        assertEquals(1, received.size)
        assertEquals(sent.id, received.first().id)
        assertEquals(1, mailbox.unreadReportsForMur().size)

        mailbox.markProcessed(sent.id)
        val reloaded = AgentMailbox(dir)
        val restored = reloaded.messages.value.firstOrNull { it.id == sent.id }
        assertNotNull(restored)
        assertEquals(AgentMessageStatus.PROCESSED, restored?.status)
    }

    @Test
    fun orchestrator_retriesAfterVerificationFailure_andWakesMur() = runBlocking {
        val dir = tmp.newFolder("orch_retry")
        val calls = AtomicInteger(0)
        val wokeMessages = java.util.concurrent.CopyOnWriteArrayList<AgentMessage>()
        val prefs = MurUserPrefs(geminiConfig = GeminiApiConfig(apiKey = "test-key"))

        val driver = object : SubAgentLlmDriver {
            override suspend fun runAgentLoop(
                route: ModelRouter.RouteChoice,
                prefs: MurUserPrefs,
                systemPrompt: String,
                goal: String,
                toolsJson: JSONArray,
                maxRounds: Int,
                onToolCall: suspend (String, Map<String, JsonElement>) -> String,
            ): Pair<String, List<String>> {
                val n = calls.incrementAndGet()
                return if (n == 1) {
                    "Error: SyntaxError al compilar script.js" to listOf("pc_run")
                } else {
                    "Corregido y verificado correctamente: script.js ejecutó sin errores." to listOf("pc_file", "pc_run")
                }
            }
        }

        val orchestrator = MurAgentOrchestrator(
            storageDir = dir,
            prefsProvider = { prefs },
            registeredModelsProvider = { emptyList() },
            toolExecutor = { _, _ -> "ok" },
            toolsJsonProvider = { JSONArray() },
            llmDriver = driver,
            enableVerificationLoop = true,
            onMurWakeUp = { msg -> wokeMessages += msg },
            dispatcher = Dispatchers.IO,
        )

        val launched = orchestrator.launch(goal = "Escribe y verifica script.js", role = SubAgentRole.CODER)
        val finished = withTimeout(5_000L) {
            while (true) {
                val s = orchestrator.sessions.value.first { it.id == launched.id }
                if (!s.status.isLive) return@withTimeout s
                delay(25L)
            }
        } as SubAgentSession

        assertEquals(SubAgentStatus.COMPLETED, finished.status)
        assertEquals(2, calls.get())
        assertEquals(2, finished.attemptCount)
        assertNotNull(finished.lastReport)
        withTimeout(2_000L) {
            while (wokeMessages.none { it.toId == MAILBOX_RECIPIENT_MUR && it.type == AgentMessageType.REPORT }) {
                delay(20L)
            }
        }
        assertTrue(wokeMessages.any { it.toId == MAILBOX_RECIPIENT_MUR && it.type == AgentMessageType.REPORT })
        orchestrator.shutdown()
    }

    @Test
    fun orchestrator_convertsInterruptedRunningToQueued_andResumes() = runBlocking {
        val dir = tmp.newFolder("orch_resume")
        val prefs = MurUserPrefs(geminiConfig = GeminiApiConfig(apiKey = "test-key"))
        val json = Json { encodeDefaults = true; prettyPrint = true }

        val interrupted = SubAgentSession(
            id = "sa_live1",
            role = SubAgentRole.RESEARCHER,
            goal = "Terminar resumen pendiente",
            status = SubAgentStatus.RUNNING,
            checkpointNote = "Paso 2/3 completado",
        )
        val wrapper = mapOf("sessions" to listOf(interrupted))
        File(dir, "sub_agents.json").writeText(json.encodeToString(wrapper))

        val driver = object : SubAgentLlmDriver {
            override suspend fun runAgentLoop(
                route: ModelRouter.RouteChoice,
                prefs: MurUserPrefs,
                systemPrompt: String,
                goal: String,
                toolsJson: JSONArray,
                maxRounds: Int,
                onToolCall: suspend (String, Map<String, JsonElement>) -> String,
            ): Pair<String, List<String>> = "Resumen retomado y finalizado con evidencia." to listOf("web_search")
        }

        val orchestrator = MurAgentOrchestrator(
            storageDir = dir,
            prefsProvider = { prefs },
            registeredModelsProvider = { emptyList() },
            toolExecutor = { _, _ -> "ok" },
            toolsJsonProvider = { JSONArray() },
            llmDriver = driver,
            dispatcher = Dispatchers.IO,
        )

        val beforeResume = orchestrator.sessions.value.first { it.id == "sa_live1" }
        assertEquals(SubAgentStatus.QUEUED, beforeResume.status)

        val resumedCount = orchestrator.resumeInterruptedSessions()
        assertEquals(1, resumedCount)

        val completed = withTimeout(5_000L) {
            while (true) {
                val s = orchestrator.sessions.value.first { it.id == "sa_live1" }
                if (!s.status.isLive) return@withTimeout s
                delay(25L)
            }
        } as SubAgentSession

        assertEquals(SubAgentStatus.COMPLETED, completed.status)
        assertTrue(completed.resumedCount >= 1)
        orchestrator.shutdown()
    }

    @Test
    fun contextAwarenessHub_clustersPlaces_mapsCurrency_andTagsLabel() {
        val dir = tmp.newFolder("ctx_hub")
        val hub = ContextAwarenessHub(context = null, storageDir = dir)
        val zone = ZoneId.of("America/Santiago")

        val snap1 = hub.recordObservation(
            latitude = -33.4489,
            longitude = -70.6693,
            neighborhood = "Centro",
            city = "Santiago",
            country = "Chile",
            countryCode = "CL",
            zoneId = zone,
        )
        assertEquals("CLP", snap1.currencyCode)
        assertEquals(1, hub.places.value.size)

        // ~40 m away: must merge into the same learned place
        val snap2 = hub.recordObservation(
            latitude = -33.4492,
            longitude = -70.6691,
            neighborhood = "Centro",
            city = "Santiago",
            country = "Chile",
            countryCode = "CL",
            zoneId = zone,
        )
        assertEquals(1, hub.places.value.size)
        assertEquals(2, hub.places.value.first().visitCount)
        assertEquals(snap1.currentPlaceId, snap2.currentPlaceId)

        val tagReply = hub.tagCurrentPlace("Oficina")
        assertTrue(tagReply.contains("Oficina"))
        assertEquals("Oficina", hub.snapshot.value.currentPlaceLabel)

        val prompt = hub.formatForPrompt()
        assertTrue(prompt.contains("Año"))
        assertTrue(prompt.contains("CLP"))
        assertTrue(prompt.contains("Oficina"))

        val (eurCode, _) = ContextAwarenessHub.resolveCurrencyForCountry("ES")
        assertEquals("EUR", eurCode)
        val (mxnCode, _) = ContextAwarenessHub.resolveCurrencyForCountry("MX")
        assertEquals("MXN", mxnCode)
    }

    @Test
    fun sleepRoutineManager_respectsQuietHoursWindow() {
        val dir = tmp.newFolder("sleep_mgr")
        val mgr = SleepRoutineManager(dir)

        val lateNight = LocalDateTime.of(2026, 12, 20, 23, 30)
        val morning = LocalDateTime.of(2026, 12, 20, 10, 0)

        assertTrue(mgr.shouldAutoSleep("22:30", "07:00", lateNight))
        assertFalse(mgr.shouldAutoSleep("22:30", "07:00", morning))
        assertTrue(mgr.isWindingDown("22:30", LocalTime.of(22, 0)))
        assertFalse(mgr.isWindingDown("22:30", LocalTime.of(18, 0)))
        assertEquals(SleepPhase.AWAKE, mgr.state.value.phase)
    }
}
