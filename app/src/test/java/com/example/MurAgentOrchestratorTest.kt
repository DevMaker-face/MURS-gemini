package com.example

import com.example.capabilities.agent.ModelRouter
import com.example.capabilities.agent.MurAgentOrchestrator
import com.example.capabilities.agent.SubAgentLlmDriver
import com.example.capabilities.agent.SubAgentRole
import com.example.capabilities.agent.SubAgentSession
import com.example.capabilities.agent.SubAgentStatus
import com.example.capabilities.guard.RiskGate
import com.example.capabilities.guard.RiskLevel
import com.example.capabilities.models.ModelCapabilities
import com.example.capabilities.models.ModelClusterHealthManager
import com.example.capabilities.models.ModelHealthStatus
import com.example.capabilities.models.ModelProbeGateway
import com.example.capabilities.models.RegisteredModel
import com.example.data.GeminiRestClient
import com.example.data.MurUserPrefs
import com.example.data.OpenAiCompatibleClient
import com.example.domain.BrainMode
import com.example.domain.GeminiApiConfig
import com.example.domain.MurToolSchemas
import com.example.domain.OpenAiApiConfig
import com.example.ui.hologram.HoloLineKind
import com.example.ui.hologram.HologramFormatter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

class MurAgentOrchestratorTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun modelRouterSelectsHighestCodingScoreForCoderAndFastTextForResearcher() {
        val prefs = MurUserPrefs(
            brainMode = BrainMode.OPENAI_COMPATIBLE,
            openAiConfig = OpenAiApiConfig(
                baseUrl = "https://integrate.api.nvidia.com/v1",
                apiKey = "test-key",
                selectedModel = "meta/llama-3.1-70b-instruct",
            ),
        )
        val models = listOf(
            RegisteredModel(
                id = "nvidia::fast-mini",
                provider = "integrate.api.nvidia.com",
                baseUrl = "https://integrate.api.nvidia.com/v1",
                model = "meta/llama-3.1-8b-mini",
                capabilities = ModelCapabilities(text = true, coding = true, codingScore = 3),
                classified = true,
            ),
            RegisteredModel(
                id = "nvidia::qwen-coder",
                provider = "integrate.api.nvidia.com",
                baseUrl = "https://integrate.api.nvidia.com/v1",
                model = "qwen/qwen-2.5-coder-32b-instruct",
                capabilities = ModelCapabilities(text = true, coding = true, codingScore = 10),
                classified = true,
            ),
            RegisteredModel(
                id = "nvidia::flux-image",
                provider = "integrate.api.nvidia.com",
                baseUrl = "https://integrate.api.nvidia.com/v1",
                model = "black-forest-labs/flux.1-dev",
                capabilities = ModelCapabilities(text = false, coding = false, image = true),
                classified = true,
            ),
        )

        val coderRoute = ModelRouter.selectForSubAgent(SubAgentRole.CODER, prefs, models)
        assertEquals("qwen/qwen-2.5-coder-32b-instruct", coderRoute.modelId)

        val researchRoute = ModelRouter.selectForSubAgent(SubAgentRole.RESEARCHER, prefs, models)
        assertEquals("meta/llama-3.1-8b-mini", researchRoute.modelId)
    }

    @Test
    fun modelRouterRespectsUserGeminiSelection() {
        val prefs = MurUserPrefs(
            brainMode = BrainMode.GEMINI,
            geminiConfig = GeminiApiConfig(
                apiKey = "AIzaTestUserKey1234567890",
                selectedModel = "gemini-2.5-pro",
                availableModels = listOf("gemini-2.5-flash", "gemini-2.5-pro"),
            ),
        )
        val route = ModelRouter.selectForSubAgent(SubAgentRole.CODER, prefs, emptyList())
        assertEquals(BrainMode.GEMINI, route.mode)
        assertEquals("gemini-2.5-pro", route.modelId)
    }

    @Test
    fun pingPongSweepPrunesObsolete404And410ModelsAndMeasuresHealthyLatencies() = runBlocking {
        val purged = mutableListOf<Pair<BrainMode, String>>()
        val fakeGateway = object : ModelProbeGateway {
            override suspend fun listGeminiModels(apiKey: String) = Result.success(
                listOf("gemini-2.5-flash", "gemini-1.5-pro-retired"),
            )

            override suspend fun pingGeminiModel(apiKey: String, modelId: String): GeminiRestClient.PingOutcome {
                return if ("retired" in modelId) {
                    GeminiRestClient.PingOutcome(healthy = false, httpCode = 404, latencyMs = 95, message = "Model not found (404)")
                } else {
                    GeminiRestClient.PingOutcome(healthy = true, httpCode = 200, latencyMs = 180)
                }
            }

            override suspend fun listOpenAiModels(baseUrl: String, apiKey: String) = Result.success(
                listOf("meta/llama-3.3-70b-instruct", "legacy/nemotron-old"),
            )

            override suspend fun pingOpenAiModel(
                baseUrl: String,
                apiKey: String,
                modelId: String,
            ): OpenAiCompatibleClient.PingOutcome {
                return if ("old" in modelId) {
                    OpenAiCompatibleClient.PingOutcome(healthy = false, httpCode = 410, latencyMs = 110, message = "Model retired (410)")
                } else {
                    OpenAiCompatibleClient.PingOutcome(healthy = true, httpCode = 200, latencyMs = 140)
                }
            }
        }

        val healthManager = ModelClusterHealthManager(
            storageDir = tmp.newFolder("health_ping"),
            gateway = fakeGateway,
            onModelDeprecated = { mode, id -> purged += mode to id },
        )

        val prefs = MurUserPrefs(
            brainMode = BrainMode.GEMINI,
            geminiConfig = GeminiApiConfig(
                apiKey = "user-gemini-key",
                selectedModel = "gemini-2.5-flash",
                availableModels = listOf("gemini-2.5-flash", "gemini-1.5-pro-retired"),
            ),
            openAiConfig = OpenAiApiConfig(
                baseUrl = "https://integrate.api.nvidia.com/v1",
                apiKey = "nvapi-user-key",
                selectedModel = "meta/llama-3.3-70b-instruct",
                availableModels = listOf("meta/llama-3.3-70b-instruct", "legacy/nemotron-old"),
            ),
        )

        val report = healthManager.runPingPongSweep(prefs, forceCatalogRefresh = true)
        assertEquals(5, report.probedCount)
        assertEquals(3, report.healthyCount)
        assertTrue("gemini-1.5-pro-retired" in report.deprecatedPurged)
        assertTrue("legacy/nemotron-old" in report.deprecatedPurged)
        assertTrue((BrainMode.GEMINI to "gemini-1.5-pro-retired") in purged)
        assertTrue((BrainMode.OPENAI_COMPATIBLE to "legacy/nemotron-old") in purged)

        val candidates = ModelRouter.selectCandidateRoutes(
            role = SubAgentRole.CODER,
            prefs = prefs,
            registeredModels = emptyList(),
            healthMap = healthManager.snapshotMap(),
        )
        val candidateIds = candidates.map { it.modelId }
        assertFalse("gemini-1.5-pro-retired" in candidateIds)
        assertFalse("legacy/nemotron-old" in candidateIds)
        assertTrue("gemini-2.5-flash" in candidateIds)
        assertTrue("meta/llama-3.3-70b-instruct" in candidateIds)
    }

    @Test
    fun circuitBreakerTripsOn429AndRecoversAfterCooldown() = runBlocking {
        val now = AtomicLong(1_000_000L)
        val healthManager = ModelClusterHealthManager(
            storageDir = tmp.newFolder("health_cb"),
            clockMs = { now.get() },
        )

        val prefs = MurUserPrefs(
            brainMode = BrainMode.OPENAI_COMPATIBLE,
            geminiConfig = GeminiApiConfig(apiKey = "user-gemini-key", selectedModel = "gemini-2.5-flash"),
            openAiConfig = OpenAiApiConfig(
                baseUrl = "https://integrate.api.nvidia.com/v1",
                apiKey = "nvapi-key",
                selectedModel = "meta/llama-3.3-70b-instruct",
            ),
        )

        val rec = healthManager.recordFailure(
            mode = BrainMode.OPENAI_COMPATIBLE,
            modelId = "meta/llama-3.3-70b-instruct",
            provider = "NVIDIA",
            httpCode = 429,
            errorMessage = "Límite de peticiones excedido (429)",
        )
        assertEquals(ModelHealthStatus.COOLDOWN, rec.status)
        assertFalse(healthManager.isUsable(BrainMode.OPENAI_COMPATIBLE, "meta/llama-3.3-70b-instruct", now.get()))

        // During cooldown, router fails over to Gemini Flash
        val duringCooldown = ModelRouter.selectCandidateRoutes(
            role = SubAgentRole.CODER,
            prefs = prefs,
            registeredModels = emptyList(),
            healthMap = healthManager.snapshotMap(),
            nowMs = now.get(),
        )
        assertEquals(BrainMode.GEMINI, duringCooldown.first().mode)

        // Advance past cooldown (30s) -> NVIDIA becomes eligible again
        now.addAndGet(35_000L)
        assertTrue(healthManager.isUsable(BrainMode.OPENAI_COMPATIBLE, "meta/llama-3.3-70b-instruct", now.get()))
    }

    @Test
    fun subAgentAutomaticallyFailsOverFromDeadNvidiaModelToGemini() = runBlocking {
        val finishedSignal = CompletableDeferred<SubAgentSession>()
        val attemptedModels = mutableListOf<String>()

        val fakeDriver = object : SubAgentLlmDriver {
            override suspend fun runAgentLoop(
                route: ModelRouter.RouteChoice,
                prefs: MurUserPrefs,
                systemPrompt: String,
                goal: String,
                toolsJson: JSONArray,
                maxRounds: Int,
                onToolCall: suspend (name: String, args: Map<String, JsonElement>) -> String,
            ): Pair<String, List<String>> {
                attemptedModels += "${route.providerLabel}:${route.modelId}"
                if (route.mode == BrainMode.OPENAI_COMPATIBLE) {
                    throw IOException("Modelo o endpoint no encontrado (404): legacy/broken-nvidia")
                }
                return "Resuelto mediante respaldo Gemini tras detectar modelo NVIDIA obsoleto." to listOf("pc_file")
            }
        }

        val orchestrator = MurAgentOrchestrator(
            storageDir = tmp.newFolder("failover_test"),
            prefsProvider = {
                MurUserPrefs(
                    brainMode = BrainMode.OPENAI_COMPATIBLE,
                    geminiConfig = GeminiApiConfig(apiKey = "user-gemini-key", selectedModel = "gemini-2.5-flash"),
                    openAiConfig = OpenAiApiConfig(
                        baseUrl = "https://integrate.api.nvidia.com/v1",
                        apiKey = "nvapi-key",
                        selectedModel = "legacy/broken-nvidia",
                    ),
                )
            },
            registeredModelsProvider = { emptyList() },
            toolExecutor = { _, _ -> "ok" },
            toolsJsonProvider = { MurToolSchemas.toOpenAiToolsJson() },
            llmDriver = fakeDriver,
            onSessionFinished = { session -> finishedSignal.complete(session) },
            dispatcher = Dispatchers.Default,
        )

        orchestrator.launch("Analizar fallo de servidor", SubAgentRole.CODER)
        val completed = withTimeout(5_000L) { finishedSignal.await() }

        assertEquals(SubAgentStatus.COMPLETED, completed.status)
        assertEquals("Gemini", completed.providerUsed)
        assertEquals("gemini-2.5-flash", completed.modelUsed)
        assertEquals(
            listOf("NVIDIA:legacy/broken-nvidia", "Gemini:gemini-2.5-flash"),
            attemptedModels,
        )
        val nvidiaRecord = orchestrator.healthManager.recordFor(BrainMode.OPENAI_COMPATIBLE, "legacy/broken-nvidia")
        assertEquals(ModelHealthStatus.DEPRECATED, nvidiaRecord?.status)
        orchestrator.shutdown()
    }

    @Test
    fun launchClusterSplitsWorkAcrossGeminiAndNvidiaInParallel() = runBlocking {
        val clusterDone = CompletableDeferred<String>()
        val seenRoutes = mutableListOf<String>()

        val fakeDriver = object : SubAgentLlmDriver {
            override suspend fun runAgentLoop(
                route: ModelRouter.RouteChoice,
                prefs: MurUserPrefs,
                systemPrompt: String,
                goal: String,
                toolsJson: JSONArray,
                maxRounds: Int,
                onToolCall: suspend (name: String, args: Map<String, JsonElement>) -> String,
            ): Pair<String, List<String>> {
                synchronized(seenRoutes) {
                    seenRoutes += "${route.providerLabel}:${route.modelId}"
                }
                if ("planificador" in systemPrompt.lowercase()) {
                    return """
                        [
                          {"role":"researcher","goal":"Investigar API de pagos"},
                          {"role":"coder","goal":"Escribir cliente JS en la PC"}
                        ]
                    """.trimIndent() to emptyList()
                }
                return "Parte lista para: ${goal.take(40)}" to listOf("web_search")
            }
        }

        val orchestrator = MurAgentOrchestrator(
            storageDir = tmp.newFolder("cluster_parallel"),
            prefsProvider = {
                MurUserPrefs(
                    brainMode = BrainMode.GEMINI,
                    geminiConfig = GeminiApiConfig(apiKey = "user-gemini-key", selectedModel = "gemini-2.5-flash"),
                    openAiConfig = OpenAiApiConfig(
                        baseUrl = "https://integrate.api.nvidia.com/v1",
                        apiKey = "nvapi-key",
                        selectedModel = "meta/llama-3.3-70b-instruct",
                    ),
                )
            },
            registeredModelsProvider = { emptyList() },
            toolExecutor = { _, _ -> "ok" },
            toolsJsonProvider = { MurToolSchemas.toOpenAiToolsJson() },
            llmDriver = fakeDriver,
            onClusterFinished = { _, summary -> clusterDone.complete(summary) },
            dispatcher = Dispatchers.Default,
        )

        val launch = orchestrator.launchCluster("Investigar e implementar cliente de pagos", maxAgents = 2)
        assertTrue(launch.clusterId.startsWith("cl_"))

        val digest = withTimeout(5_000L) { clusterDone.await() }
        assertTrue(digest.contains("2/2 exitosos"))
        assertTrue(seenRoutes.any { it.startsWith("Gemini:") })
        assertTrue(seenRoutes.any { it.startsWith("NVIDIA:") })
        orchestrator.shutdown()
    }

    @Test
    fun filterSubAgentToolsExcludesUiBlockingAndRecursiveTools() {
        val filtered = ModelRouter.filterSubAgentToolsJson(MurToolSchemas.toOpenAiToolsJson())
        val names = (0 until filtered.length()).map {
            filtered.getJSONObject(it).getJSONObject("function").getString("name")
        }.toSet()

        assertTrue("pc_file" in names)
        assertTrue("pc_run" in names)
        assertTrue("pc_doc" in names)
        assertTrue("pc_ssh" in names)
        assertTrue("web_search" in names)
        assertTrue("web_fetch" in names)

        assertFalse("browser_open" in names)
        assertFalse("hands_act" in names)
        assertFalse("gmail_login" in names)
        assertFalse("agent_launch" in names)
        assertFalse("agent_cluster" in names)
        assertFalse("agent_cancel" in names)
    }

    @Test
    fun launchReturnsImmediatelyWhileBackgroundPcSubAgentCompletes() = runBlocking {
        val releaseWorker = CompletableDeferred<Unit>()
        val finishedSignal = CompletableDeferred<SubAgentSession>()
        val executedTools = mutableListOf<String>()
        val updatedTasks = mutableListOf<Pair<String, String>>()
        val memoryNotes = mutableListOf<String>()
        val holoLines = mutableListOf<Pair<String, HoloLineKind>>()

        val fakeDriver = object : SubAgentLlmDriver {
            override suspend fun runAgentLoop(
                route: ModelRouter.RouteChoice,
                prefs: MurUserPrefs,
                systemPrompt: String,
                goal: String,
                toolsJson: JSONArray,
                maxRounds: Int,
                onToolCall: suspend (name: String, args: Map<String, JsonElement>) -> String,
            ): Pair<String, List<String>> {
                releaseWorker.await()
                onToolCall("pc_file", mapOf("action" to JsonPrimitive("write"), "path" to JsonPrimitive("fib.js")))
                onToolCall("pc_run", mapOf("path" to JsonPrimitive("fib.js")))
                return "Script fib.js ejecutado y verificado en PC." to listOf("pc_file", "pc_run")
            }
        }

        val orchestrator = MurAgentOrchestrator(
            storageDir = tmp.root,
            prefsProvider = {
                MurUserPrefs(
                    brainMode = BrainMode.GEMINI,
                    geminiConfig = GeminiApiConfig(apiKey = "user-key", selectedModel = "gemini-2.5-flash"),
                )
            },
            registeredModelsProvider = { emptyList() },
            toolExecutor = { name, _ ->
                executedTools += name
                "ok-$name"
            },
            toolsJsonProvider = { MurToolSchemas.toOpenAiToolsJson() },
            llmDriver = fakeDriver,
            taskCreator = { _, _ -> "task_42" },
            taskUpdater = { id, status, _ -> updatedTasks += id to status },
            memoryAppender = { note, _ -> memoryNotes += note },
            hologramPoster = { text, kind, _, _ -> holoLines += text to kind },
            onSessionFinished = { session -> finishedSignal.complete(session) },
            dispatcher = Dispatchers.Default,
        )

        val launched = orchestrator.launch(goal = "Programar fibonacci en JS y probarlo", role = SubAgentRole.CODER)
        assertEquals(SubAgentStatus.RUNNING, launched.status)
        assertEquals(SubAgentRole.CODER, launched.role)
        assertTrue(orchestrator.activeSummaryForPrompt().contains(launched.id))

        releaseWorker.complete(Unit)
        val completed = withTimeout(5_000L) { finishedSignal.await() }

        assertEquals(SubAgentStatus.COMPLETED, completed.status)
        assertEquals(listOf("pc_file", "pc_run"), executedTools)
        assertTrue(completed.resultSummary.contains("fib.js"))
        assertTrue(updatedTasks.contains("task_42" to "done"))
        assertTrue(memoryNotes.any { it.contains("fib.js") })
        assertTrue(holoLines.any { it.second == HoloLineKind.SUCCESS })

        orchestrator.shutdown()

        val reloaded = MurAgentOrchestrator(
            storageDir = tmp.root,
            prefsProvider = { MurUserPrefs() },
            registeredModelsProvider = { emptyList() },
            toolExecutor = { _, _ -> "" },
            toolsJsonProvider = { JSONArray() },
        )
        val restored = reloaded.sessions.value.firstOrNull { it.id == launched.id }
        assertNotNull(restored)
        assertEquals(SubAgentStatus.COMPLETED, restored?.status)
        reloaded.shutdown()
    }

    @Test
    fun cancelStopsRunningSubAgentAndMarksCancelled() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val driver = object : SubAgentLlmDriver {
            override suspend fun runAgentLoop(
                route: ModelRouter.RouteChoice,
                prefs: MurUserPrefs,
                systemPrompt: String,
                goal: String,
                toolsJson: JSONArray,
                maxRounds: Int,
                onToolCall: suspend (name: String, args: Map<String, JsonElement>) -> String,
            ): Pair<String, List<String>> {
                started.complete(Unit)
                delay(30_000L)
                return "never" to emptyList()
            }
        }

        val orchestrator = MurAgentOrchestrator(
            storageDir = tmp.root,
            prefsProvider = {
                MurUserPrefs(
                    brainMode = BrainMode.GEMINI,
                    geminiConfig = GeminiApiConfig(apiKey = "user-key"),
                )
            },
            registeredModelsProvider = { emptyList() },
            toolExecutor = { _, _ -> "" },
            toolsJsonProvider = { MurToolSchemas.toOpenAiToolsJson() },
            llmDriver = driver,
            dispatcher = Dispatchers.Default,
        )

        val session = orchestrator.launch("Investigar arquitectura Android", SubAgentRole.RESEARCHER)
        withTimeout(3_000L) { started.await() }

        val cancelMsg = orchestrator.cancel(session.id)
        assertTrue(cancelMsg.contains("cancelado"))

        delay(100L)
        val current = orchestrator.sessions.value.first { it.id == session.id }
        assertEquals(SubAgentStatus.CANCELLED, current.status)
        orchestrator.shutdown()
    }

    @Test
    fun schemasRiskGateAndHologramSupportSubAgentClusterAndHealthTools() {
        val toolsArray = MurToolSchemas.toOpenAiToolsJson()
        val names = (0 until toolsArray.length()).map {
            toolsArray.getJSONObject(it).getJSONObject("function").getString("name")
        }.toSet()
        assertTrue("agent_launch" in names)
        assertTrue("agent_cluster" in names)
        assertTrue("agent_status" in names)
        assertTrue("agent_list" in names)
        assertTrue("agent_cancel" in names)
        assertTrue("model_health" in names)

        assertEquals(RiskLevel.SAFE, RiskGate.assess("agent_list", emptyMap()))
        assertEquals(RiskLevel.SAFE, RiskGate.assess("agent_status", emptyMap()))
        assertEquals(RiskLevel.SAFE, RiskGate.assess("model_health", emptyMap()))
        assertEquals(RiskLevel.MODERATE, RiskGate.assess("agent_launch", emptyMap()))
        assertEquals(RiskLevel.MODERATE, RiskGate.assess("agent_cluster", emptyMap()))
        assertEquals(RiskLevel.MODERATE, RiskGate.assess("agent_cancel", emptyMap()))

        val spec = HologramFormatter.commandLine(
            HologramFormatter.ToolCall(tool = "agent_cluster", goal = "Auditar proyecto"),
        )
        assertNotNull(spec)
        assertTrue(spec!!.text.contains("Gemini+NVIDIA"))
    }
}
