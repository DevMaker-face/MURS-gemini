package com.example

import com.example.capabilities.agent.AgentTurnRequest
import com.example.capabilities.agent.CognitiveBackend
import com.example.capabilities.agent.DefaultAgentRuntime
import com.example.capabilities.agent.TaskComplexityTier
import com.example.capabilities.models.ModelClusterHealthManager
import com.example.capabilities.models.ModelHealthStatus
import com.example.data.BodyAwarenessSnapshot
import com.example.data.BrainTurnResult
import com.example.data.GeminiRestClient
import com.example.data.OpenAiCompatibleClient
import com.example.domain.BrainMode
import com.example.domain.ChatMessage
import com.example.domain.DirectorOutput
import com.example.domain.Emotion
import com.example.domain.FeelDelta
import com.example.domain.GeminiApiConfig
import com.example.domain.MoodState
import com.example.domain.MurToolSchemas
import com.example.domain.OpenAiApiConfig
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger

class CognitiveFailoverTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun healthManager_detectsFreeTierAndBillingRestrictionsWithLongCooldown() = runTest {
        var now = 1_000_000L
        val mgr = ModelClusterHealthManager(
            storageDir = tmp.newFolder("health_tier"),
            clockMs = { now },
        )

        assertTrue(ModelClusterHealthManager.isPlanOrTierRestriction(429, "Quota exceeded for metric: free_tier_requests, limit: 0"))
        assertTrue(ModelClusterHealthManager.isPlanOrTierRestriction(403, "Model requires a paid billing tier"))
        assertFalse(ModelClusterHealthManager.isPlanOrTierRestriction(401, "API key invalid"))

        val rec = mgr.recordFailure(
            mode = BrainMode.GEMINI,
            modelId = "gemini-2.5-pro",
            provider = "Gemini",
            httpCode = 429,
            errorMessage = "Quota exceeded for metric: free_tier_requests, limit: 0",
            nowMs = now,
        )

        assertEquals(ModelHealthStatus.COOLDOWN, rec.status)
        assertTrue(rec.accessRestricted)
        assertEquals(now + ModelClusterHealthManager.TIER_COOLDOWN_MS, rec.cooldownUntilMs)
        assertFalse(mgr.isUsable(BrainMode.GEMINI, "gemini-2.5-pro", now + 60_000L))
    }

    @Test
    fun healthManager_ranksHealthyToolCapableChatModelsAheadOfRestrictedAndGuardModels() = runTest {
        val now = 2_000_000L
        val mgr = ModelClusterHealthManager(
            storageDir = tmp.newFolder("health_rank"),
            clockMs = { now },
        )

        mgr.recordFailure(
            mode = BrainMode.OPENAI_COMPATIBLE,
            modelId = "nvidia/restricted-pro",
            provider = "NVIDIA",
            httpCode = 403,
            errorMessage = "This model is not enabled for your account tier",
            nowMs = now,
        )
        mgr.recordFailure(
            mode = BrainMode.OPENAI_COMPATIBLE,
            modelId = "legacy/retired-model",
            provider = "NVIDIA",
            httpCode = 404,
            errorMessage = "Model not found",
            nowMs = now,
        )
        mgr.recordToolsUnsupported(
            mode = BrainMode.OPENAI_COMPATIBLE,
            modelId = "deepseek-ai/no-tools-r1",
            provider = "NVIDIA",
            nowMs = now,
        )
        mgr.recordSuccess(
            mode = BrainMode.OPENAI_COMPATIBLE,
            modelId = "meta/llama-3.3-70b-instruct",
            provider = "NVIDIA",
            latencyMs = 420L,
            nowMs = now,
        )

        val ranked = mgr.rankedCandidates(
            mode = BrainMode.OPENAI_COMPATIBLE,
            candidates = listOf(
                "legacy/retired-model",
                "nvidia/restricted-pro",
                "meta/llama-guard-3-8b",
                "deepseek-ai/no-tools-r1",
                "meta/llama-3.3-70b-instruct",
                "qwen/qwen2.5-72b-instruct",
            ),
            requireTools = true,
            nowMs = now,
        )

        assertFalse("Deprecated model must be excluded", "legacy/retired-model" in ranked)
        assertEquals("Healthy instruct chat model should lead", "meta/llama-3.3-70b-instruct", ranked.first())
        val noToolsIdx = ranked.indexOf("deepseek-ai/no-tools-r1")
        val unknownChatIdx = ranked.indexOf("qwen/qwen2.5-72b-instruct")
        val restrictedIdx = ranked.indexOf("nvidia/restricted-pro")
        val guardIdx = ranked.indexOf("meta/llama-guard-3-8b")
        assertTrue(unknownChatIdx < noToolsIdx)
        assertTrue(noToolsIdx < restrictedIdx)
        assertTrue(ranked.indexOf("meta/llama-3.3-70b-instruct") < guardIdx)
    }

    @Test
    fun looksLikeImageOrNonChatModel_catchesNvidiaGuardEmbedRewardAndParseModels() {
        assertTrue(ModelClusterHealthManager.looksLikeImageOrNonChatModel("meta/llama-guard-3-8b"))
        assertTrue(ModelClusterHealthManager.looksLikeImageOrNonChatModel("nvidia/nemoguard-jailbreak-detect"))
        assertTrue(ModelClusterHealthManager.looksLikeImageOrNonChatModel("nvidia/llama-3.2-nv-embedqa-1b-v2"))
        assertTrue(ModelClusterHealthManager.looksLikeImageOrNonChatModel("nvidia/nemotron-4-340b-reward"))
        assertTrue(ModelClusterHealthManager.looksLikeImageOrNonChatModel("nvidia/nvclip"))
        assertFalse(ModelClusterHealthManager.looksLikeImageOrNonChatModel("meta/llama-3.3-70b-instruct"))
        assertFalse(ModelClusterHealthManager.looksLikeImageOrNonChatModel("qwen/qwen2.5-coder-32b-instruct"))
    }

    @Test
    fun geminiRestClient_fallbackEligibilityCoversTimeoutsTier403AndBadRequestsButNotInvalid401Key() {
        assertTrue(GeminiRestClient.isFallbackEligibleError(SocketTimeoutException("Read timed out")))
        assertTrue(GeminiRestClient.isFallbackEligibleError(IOException("Error HTTP 403: free_tier_requests not enabled")))
        assertTrue(GeminiRestClient.isFallbackEligibleError(IOException("Petición inválida (400): unsupported parameter")))
        assertTrue(GeminiRestClient.isFallbackEligibleError(IOException("Cuota alcanzada (429)")))
        assertTrue(GeminiRestClient.isFallbackEligibleError(IllegalStateException("El modelo x devolvió una respuesta vacía.")))
        assertFalse(GeminiRestClient.isFallbackEligibleError(IOException("API Key de Gemini inválida o sin permiso (401): bad key")))
        assertFalse(GeminiRestClient.isFallbackEligibleError(IllegalArgumentException("Falta configurar la API Key de Gemini")))
    }

    @Test
    fun geminiParseModelsList_skipsRoboticsAudioAndPrioritizesStableFlash() {
        val client = GeminiRestClient()
        val body = """
            {
              "models": [
                {"name": "models/gemini-2.0-flash-exp", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-robotics-er-1.5-preview", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-2.5-flash-native-audio-preview", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-2.5-pro", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-2.5-flash", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-2.5-flash-lite", "supportedGenerationMethods": ["generateContent"]}
              ]
            }
        """.trimIndent()

        val parsed = client.parseModelsList(body)
        assertFalse(parsed.any { "robotics" in it || "native-audio" in it })
        assertEquals("gemini-2.5-flash-lite", parsed[0])
        assertEquals("gemini-2.5-flash", parsed[1])
        assertTrue(parsed.indexOf("gemini-2.5-flash") < parsed.indexOf("gemini-2.0-flash-exp"))
    }

    @Test
    fun openAiClient_parseModelsListFiltersEmbeddingsAndFiresToolsUnsupportedCallback() = runTest {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val callbackHits = AtomicInteger(0)
        server.createContext("/v1/chat/completions") { exchange ->
            val req = JSONObject(exchange.requestBody.bufferedReader().readText())
            if (req.has("tools")) {
                val err = """{"error":{"message":"tools not supported on this endpoint"}}""".toByteArray()
                exchange.sendResponseHeaders(400, err.size.toLong())
                exchange.responseBody.use { it.write(err) }
            } else {
                val ok = JSONObject().put(
                    "choices",
                    JSONArray().put(
                        JSONObject().put(
                            "message",
                            JSONObject().put("role", "assistant").put("content", """{"reply":"listo sin tools","emotion":"happy"}"""),
                        ),
                    ),
                ).toString().toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, ok.size.toLong())
                exchange.responseBody.use { it.write(ok) }
            }
        }
        server.start()
        try {
            val client = OpenAiCompatibleClient()
            val models = client.parseModelsList(
                """
                {
                  "data": [
                    {"id": "nvidia/nv-embedqa-e5-v5"},
                    {"id": "baai/bge-m3"},
                    {"id": "meta/llama-3.3-70b-instruct"}
                  ]
                }
                """.trimIndent(),
            )
            assertEquals(listOf("meta/llama-3.3-70b-instruct"), models)

            val port = server.address.port
            val tools = MurToolSchemas.toOpenAiToolsJson(setOf("web_search"))
            val out = client.completeChatWithTools(
                baseUrl = "http://127.0.0.1:$port/v1",
                apiKey = "test-key",
                modelId = "meta/llama-3.3-70b-instruct",
                systemPrompt = "sys",
                history = emptyList(),
                userText = "hola",
                toolsJson = tools,
                onToolsUnsupported = { callbackHits.incrementAndGet() },
                onToolExecuted = { _, _ -> "" },
            )

            assertEquals(1, callbackHits.get())
            assertTrue(out.rawResponse.contains("listo sin tools"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun toolSchemas_prunesCorrectlyByAllowedSubset() {
        val full = MurToolSchemas.toOpenAiToolsJson()
        val subset = MurToolSchemas.toOpenAiToolsJson(setOf("web_search", "tasks_create", "memory_write"))
        assertTrue(full.length() > 30)
        assertEquals(3, subset.length())
        assertEquals(0, MurToolSchemas.toOpenAiToolsJson(emptySet()).length())
    }

    @Test
    fun modelRouter_routesByQuestionComplexityAcrossProvidersAsPeers() {
        val fastHealthDir = tmp.newFolder("router_health")
        val healthMgr = ModelClusterHealthManager(storageDir = fastHealthDir)
        healthMgr.recordSuccess(BrainMode.GEMINI, "gemini-2.5-flash-lite", "Gemini", latencyMs = 120L)
        healthMgr.recordSuccess(BrainMode.OPENAI_COMPATIBLE, "meta/llama-3.3-70b-instruct", "NVIDIA", latencyMs = 2_400L)
        healthMgr.recordSuccess(BrainMode.OPENAI_COMPATIBLE, "qwen/qwen-2.5-coder-32b-instruct", "NVIDIA", latencyMs = 600L)

        val geminiCfg = GeminiApiConfig(
            apiKey = "AIzaTestKey",
            selectedModel = "gemini-2.5-flash-lite",
            availableModels = listOf("gemini-2.5-flash-lite"),
        )
        val openAiCfg = OpenAiApiConfig(
            baseUrl = OpenAiApiConfig.DEFAULT_NVIDIA_BASE_URL,
            apiKey = "nvapi-test",
            selectedModel = "meta/llama-3.3-70b-instruct",
            availableModels = listOf("meta/llama-guard-3-8b", "meta/llama-3.3-70b-instruct", "qwen/qwen-2.5-coder-32b-instruct"),
        )

        // T0 simple chat: even when user left OPENAI_COMPATIBLE selected, fast 120ms flash-lite wins T0
        val fastRoutes = com.example.capabilities.agent.ModelRouter.routeTurnCandidates(
            userText = "hola, ¿cómo vas?",
            preferredMode = BrainMode.OPENAI_COMPATIBLE,
            geminiConfig = geminiCfg,
            openAiConfig = openAiCfg,
            healthMap = healthMgr.snapshotMap(),
            requireTools = false,
        )
        assertEquals(BrainMode.GEMINI, fastRoutes.first().mode)
        assertEquals("gemini-2.5-flash-lite", fastRoutes.first().modelId)
        assertFalse(fastRoutes.any { "llama-guard" in it.modelId })

        // T2 complex coding task: even when user left GEMINI selected, NVIDIA coder/70b wins T2 over flash-lite
        val complexRoutes = com.example.capabilities.agent.ModelRouter.routeTurnCandidates(
            userText = "coordina varios agentes para programar una arquitectura modular en Node y depurar errores complejos",
            preferredMode = BrainMode.GEMINI,
            geminiConfig = geminiCfg,
            openAiConfig = openAiCfg,
            healthMap = healthMgr.snapshotMap(),
            requireTools = true,
        )
        assertEquals(BrainMode.OPENAI_COMPATIBLE, complexRoutes.first().mode)
        assertTrue(complexRoutes.first().modelId in setOf("qwen/qwen-2.5-coder-32b-instruct", "meta/llama-3.3-70b-instruct"))
        // Retry diversity: slot #2 alternates to the peer provider instead of staying stuck in one provider
        assertEquals(BrainMode.GEMINI, complexRoutes[1].mode)
    }

    @Test
    fun defaultAgentRuntime_routesTurnsWithRetriesAndNeverBlocksBackgroundSwarm() = runTest {
        val narrations = mutableListOf<String>()
        val failingModels = mutableSetOf<String>()
        val attemptCounts = mutableMapOf<String, Int>()
        var sawSwarmDigest = ""

        val fakeBackend = object : CognitiveBackend {
            override suspend fun askGemini(
                config: GeminiApiConfig,
                userText: String,
                history: List<ChatMessage>,
                moodState: MoodState,
                bodyState: BodyAwarenessSnapshot,
                onNarration: (String) -> Unit,
                onToolExecuted: (String) -> Unit,
            ): BrainTurnResult = throw AssertionError("Should invoke askRoutedModel")

            override suspend fun askOpenAiCompatible(
                config: OpenAiApiConfig,
                userText: String,
                history: List<ChatMessage>,
                moodState: MoodState,
                bodyState: BodyAwarenessSnapshot,
                onToolExecuted: (String) -> Unit,
            ): BrainTurnResult = throw AssertionError("Should invoke askRoutedModel")

            override suspend fun askRoutedModel(
                route: com.example.capabilities.agent.ModelRouter.RouteChoice,
                tier: TaskComplexityTier,
                geminiConfig: GeminiApiConfig,
                openAiConfig: OpenAiApiConfig,
                userText: String,
                history: List<ChatMessage>,
                moodState: MoodState,
                bodyState: BodyAwarenessSnapshot,
                onNarration: (String) -> Unit,
                onToolExecuted: (String) -> Unit,
            ): BrainTurnResult {
                sawSwarmDigest = bodyState.backgroundSwarmDigest
                attemptCounts[route.modelId] = (attemptCounts[route.modelId] ?: 0) + 1
                if (route.modelId in failingModels) {
                    throw SocketTimeoutException("Timeout en ${route.modelId}")
                }
                return BrainTurnResult(
                    director = DirectorOutput(
                        reply = "Respuesta de ${route.modelId}",
                        emotion = Emotion.HAPPY,
                        gestures = emptyList(),
                        body = null,
                        feel = FeelDelta(),
                        intensity = null,
                        porque = "",
                        skill = "",
                    ),
                    toolsUsed = emptyList(),
                    modelUsed = route.modelId,
                )
            }

            override fun stubDirector(input: String): BrainTurnResult =
                BrainTurnResult(
                    DirectorOutput(
                        reply = "stub",
                        emotion = Emotion.NEUTRAL,
                        gestures = emptyList(),
                        body = null,
                        feel = FeelDelta(),
                        intensity = null,
                        porque = "",
                        skill = "",
                    ),
                    emptyList(),
                    "local-stub",
                )
        }

        val runtime = DefaultAgentRuntime(fakeBackend)

        // 1. Failing Gemini candidates cleanly re-route to NVIDIA peer while carrying live backgroundSwarmDigest
        failingModels += setOf("gemini-2.5-flash-lite", "gemini-2.5-flash", "gemini-2.0-flash-lite", "gemini-2.0-flash")
        val routedResult = runtime.runTurn(
            request = AgentTurnRequest(
                userText = "hola",
                history = emptyList(),
                moodState = MoodState(),
                bodyState = BodyAwarenessSnapshot(backgroundSwarmDigest = "En marcha ahora: coder-1 en NodeJS"),
                mode = BrainMode.GEMINI,
                geminiConfig = GeminiApiConfig(apiKey = "AIzaTestKey"),
                openAiConfig = OpenAiApiConfig(
                    baseUrl = OpenAiApiConfig.DEFAULT_NVIDIA_BASE_URL,
                    apiKey = "nvapi-test",
                    selectedModel = "",
                    availableModels = listOf("meta/llama-guard-3-8b", "meta/llama-3.3-70b-instruct"),
                ),
            ),
            onNarration = { narrations += it },
        )
        assertEquals("En marcha ahora: coder-1 en NodeJS", sawSwarmDigest)
        assertTrue(routedResult.modelUsed.contains("meta/llama-3.3-70b-instruct"))
        assertFalse(routedResult.modelUsed.contains("respaldo", ignoreCase = true))
        assertTrue(narrations.any { "Reenrutando" in it })

        // 2. Single-route transient error retries once before failing
        failingModels.clear()
        attemptCounts.clear()
        val flakySingleRuntime = DefaultAgentRuntime(
            object : CognitiveBackend by fakeBackend {
                override suspend fun askRoutedModel(
                    route: com.example.capabilities.agent.ModelRouter.RouteChoice,
                    tier: TaskComplexityTier,
                    geminiConfig: GeminiApiConfig,
                    openAiConfig: OpenAiApiConfig,
                    userText: String,
                    history: List<ChatMessage>,
                    moodState: MoodState,
                    bodyState: BodyAwarenessSnapshot,
                    onNarration: (String) -> Unit,
                    onToolExecuted: (String) -> Unit,
                ): BrainTurnResult {
                    val c = (attemptCounts[route.modelId] ?: 0) + 1
                    attemptCounts[route.modelId] = c
                    if (c == 1) throw SocketTimeoutException("Blip temporal")
                    return BrainTurnResult(
                        director = DirectorOutput(
                            reply = "Respuesta de ${route.modelId}",
                            emotion = Emotion.HAPPY,
                            gestures = emptyList(),
                            body = null,
                            feel = FeelDelta(),
                            intensity = null,
                            porque = "",
                            skill = "",
                        ),
                        toolsUsed = emptyList(),
                        modelUsed = route.modelId,
                    )
                }
            },
        )
        val retried = flakySingleRuntime.runTurn(
            request = AgentTurnRequest(
                userText = "hola",
                history = emptyList(),
                moodState = MoodState(),
                bodyState = BodyAwarenessSnapshot(),
                mode = BrainMode.OPENAI_COMPATIBLE,
                geminiConfig = GeminiApiConfig(apiKey = ""),
                openAiConfig = OpenAiApiConfig(
                    baseUrl = OpenAiApiConfig.DEFAULT_NVIDIA_BASE_URL,
                    apiKey = "nvapi-test",
                    selectedModel = "meta/llama-3.3-70b-instruct",
                ),
            ),
        )
        assertEquals(2, attemptCounts["meta/llama-3.3-70b-instruct"])
        assertEquals("Respuesta de meta/llama-3.3-70b-instruct", retried.director.reply)

        // 3. CancellationException propagates immediately without retrying
        val cancellingRuntime = DefaultAgentRuntime(
            object : CognitiveBackend by fakeBackend {
                override suspend fun askRoutedModel(
                    route: com.example.capabilities.agent.ModelRouter.RouteChoice,
                    tier: TaskComplexityTier,
                    geminiConfig: GeminiApiConfig,
                    openAiConfig: OpenAiApiConfig,
                    userText: String,
                    history: List<ChatMessage>,
                    moodState: MoodState,
                    bodyState: BodyAwarenessSnapshot,
                    onNarration: (String) -> Unit,
                    onToolExecuted: (String) -> Unit,
                ): BrainTurnResult = throw CancellationException("cancelled")
            },
        )
        try {
            cancellingRuntime.runTurn(
                request = AgentTurnRequest(
                    userText = "hola",
                    history = emptyList(),
                    moodState = MoodState(),
                    bodyState = BodyAwarenessSnapshot(),
                    mode = BrainMode.GEMINI,
                    geminiConfig = GeminiApiConfig(apiKey = "AIzaTestKey"),
                    openAiConfig = OpenAiApiConfig(
                        baseUrl = OpenAiApiConfig.DEFAULT_NVIDIA_BASE_URL,
                        apiKey = "nvapi-test",
                        selectedModel = "meta/llama-3.3-70b-instruct",
                    ),
                ),
            )
            fail("Expected CancellationException to propagate")
        } catch (_: CancellationException) {
            // Expected
        }
    }

    @Test
    fun nvidiaKeyOnly_sweepFetchesDiversifiesAndProbesMoreThanSixActiveModels() = runTest {
        val probedModels = java.util.Collections.synchronizedList(mutableListOf<String>())
        val syncedCatalogs = mutableListOf<Pair<BrainMode, List<String>>>()
        val rawNvidiaCatalog = listOf(
            "01-ai/yi-large",
            "adept/fuyu-8b",
            "ai21labs/jamba-1.5-mini-instruct",
            "aisingapore/sea-lion-7b-instruct",
            "baai/bge-m3",
            "bigcode/starcoder2-15b",
            "databricks/dbrx-instruct",
            "nvidia/nemoguard-jailbreak-detect",
            "nvidia/nv-embedqa-e5-v5",
            "nvidia/nemotron-4-340b-reward",
            "nvidia/canary-1b",
            "meta/llama-3.3-70b-instruct",
            "meta/llama-4-maverick-17b-128e-instruct",
            "nvidia/llama-3.1-nemotron-70b-instruct",
            "nvidia/llama-3.3-nemotron-super-49b-v1",
            "deepseek-ai/deepseek-r1",
            "deepseek-ai/deepseek-v3",
            "qwen/qwen3-235b-a22b",
            "qwen/qwen2.5-coder-32b-instruct",
            "mistralai/mistral-small-3.1-24b-instruct-2503",
            "google/gemma-3-27b-it",
            "moonshotai/kimi-k2-instruct",
            "z-ai/glm-4.5",
        )
        val gateway = object : com.example.capabilities.models.ModelProbeGateway {
            override suspend fun listGeminiModels(apiKey: String): Result<List<String>> = Result.success(emptyList())
            override suspend fun pingGeminiModel(apiKey: String, modelId: String): GeminiRestClient.PingOutcome =
                GeminiRestClient.PingOutcome(false, 401, 0L)

            override suspend fun listOpenAiModels(baseUrl: String, apiKey: String): Result<List<String>> =
                Result.success(rawNvidiaCatalog)

            override suspend fun pingOpenAiModel(
                baseUrl: String,
                apiKey: String,
                modelId: String,
            ): OpenAiCompatibleClient.PingOutcome {
                probedModels += modelId
                val retired = modelId.startsWith("01-ai/") || modelId.startsWith("aisingapore/") || modelId.startsWith("databricks/")
                return if (retired) {
                    OpenAiCompatibleClient.PingOutcome(false, 410, 40L, "Model retired (410)")
                } else {
                    OpenAiCompatibleClient.PingOutcome(true, 200, 180L)
                }
            }
        }

        val mgr = ModelClusterHealthManager(
            storageDir = tmp.newFolder("nvidia_sweep"),
            gateway = gateway,
            onCatalogSynced = { mode, models -> syncedCatalogs += mode to models },
        )

        // Simulate user having ONLY entered the NVIDIA API key (availableModels and selectedModel empty!)
        val prefs = com.example.data.MurUserPrefs(
            brainMode = BrainMode.OPENAI_COMPATIBLE,
            openAiConfig = OpenAiApiConfig(
                baseUrl = OpenAiApiConfig.DEFAULT_NVIDIA_BASE_URL,
                apiKey = "nvapi-real-test-key-123456",
                selectedModel = "",
                availableModels = emptyList(),
            ),
        )

        val report = mgr.runPingPongSweep(prefs = prefs, forceCatalogRefresh = true)

        assertTrue("Expected >6 live models probed from empty initial prefs, got ${report.healthyCount}", report.healthyCount >= 8)
        assertEquals(0, report.deprecatedPurged.size)
        assertTrue("Catalog should be synced with real prioritized models", syncedCatalogs.isNotEmpty())
        val syncedOpenAi = syncedCatalogs.last().second
        assertTrue("Synced list should contain >8 real chat models", syncedOpenAi.size >= 10)
        assertFalse("Non-chat guard/embed/reward/canary should be filtered", syncedOpenAi.any {
            "nemoguard" in it || "embedqa" in it || "reward" in it || "canary" in it || "fuyu" in it || "starcoder" in it
        })
        assertFalse("Legacy 01-ai should not be probed ahead of live families", probedModels.any { it.startsWith("01-ai/") })
        // Verify publisher diversity (meta, nvidia, deepseek-ai, qwen, mistralai, google)
        val vendors = probedModels.map { it.substringBefore('/') }.toSet()
        assertTrue("Expected >=5 distinct publishers probed, got $vendors", vendors.size >= 5)

        // Verify clearProviderHealth resets stale deprecation records for a new API key
        mgr.recordFailure(BrainMode.OPENAI_COMPATIBLE, "meta/llama-3.3-70b-instruct", "NVIDIA", 410, "Retired")
        assertFalse(mgr.isUsable(BrainMode.OPENAI_COMPATIBLE, "meta/llama-3.3-70b-instruct"))
        mgr.clearProviderHealth(BrainMode.OPENAI_COMPATIBLE)
        assertTrue(mgr.isUsable(BrainMode.OPENAI_COMPATIBLE, "meta/llama-3.3-70b-instruct"))
    }

    @Test
    fun nvidiaErrors_distinguishAccount404AndLatencyDigitsFromTrueDeprecation() = runTest {
        val mgr = ModelClusterHealthManager(storageDir = tmp.newFolder("nvidia_errors"))

        // Account-level 404 from NVIDIA NIM must NOT permanently deprecate a valid model
        assertTrue(ModelClusterHealthManager.isPlanOrTierRestriction(404, "Function 'abc': Not found for account 'org-1'"))
        assertFalse(ModelClusterHealthManager.isDeprecationFailure(404, "Function 'abc': Not found for account 'org-1'"))
        val accountRec = mgr.recordFailure(
            mode = BrainMode.OPENAI_COMPATIBLE,
            modelId = "meta/llama-3.3-70b-instruct",
            provider = "NVIDIA",
            httpCode = 404,
            errorMessage = "Function 'abc': Not found for account 'org-1'",
        )
        assertEquals(ModelHealthStatus.COOLDOWN, accountRec.status)
        assertTrue(accountRec.accessRestricted)

        // Unrelated digits containing "404" must NOT trigger deprecation
        assertFalse(ModelClusterHealthManager.isDeprecationFailure(0, "Timeout after 1404ms reading stream"))
        assertFalse(ModelClusterHealthManager.isDeprecationFailure(0, "Error code 4100 temporary hiccup"))

        // Genuine 410 / retired model IS deprecated
        assertTrue(ModelClusterHealthManager.isDeprecationFailure(410, "Model retired and no longer available"))
        assertTrue(ModelClusterHealthManager.isDeprecationFailure(404, "The model does not exist"))
    }

    @Test
    fun openAiClient_parseModelsListSkipsExplicitlyDeprecatedAndPingRetriesMaxCompletionTokens() = runTest {
        val client = OpenAiCompatibleClient()
        val parsed = client.parseModelsList(
            """
            {
              "data": [
                {"id": "legacy/old-chat", "deprecated": true},
                {"id": "legacy/retired-status", "status": "retired"},
                {"id": "nvidia/nemoguard-jailbreak-detect"},
                {"id": "nvidia/canary-1b"},
                {"id": "meta/llama-3.3-70b-instruct"},
                {"id": "meta/llama-4-maverick-17b-128e-instruct"},
                {"id": "deepseek-ai/deepseek-r1"},
                {"id": "deepseek-ai/deepseek-v3"},
                {"id": "qwen/qwen3-235b-a22b"},
                {"id": "nvidia/llama-3.3-nemotron-super-49b-v1"},
                {"id": "mistralai/mistral-small-3.1-24b-instruct-2503"},
                {"id": "google/gemma-3-27b-it"}
              ]
            }
            """.trimIndent(),
        )
        assertEquals(8, parsed.size)
        assertFalse(parsed.any { "legacy/" in it || "nemoguard" in it || "canary" in it })

        val seenPayloads = mutableListOf<JSONObject>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/chat/completions") { exchange ->
            val req = JSONObject(exchange.requestBody.bufferedReader().readText())
            seenPayloads += req
            if (req.has("max_tokens")) {
                val err = """{"error":{"message":"Unsupported parameter: 'max_tokens'. Use 'max_completion_tokens'."}}""".toByteArray()
                exchange.sendResponseHeaders(400, err.size.toLong())
                exchange.responseBody.use { it.write(err) }
            } else {
                val ok = """{"choices":[{"message":{"role":"assistant","content":"OK"}}]}""".toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, ok.size.toLong())
                exchange.responseBody.use { it.write(ok) }
            }
        }
        server.start()
        try {
            val outcome = client.pingModel(
                baseUrl = "http://127.0.0.1:${server.address.port}/v1",
                apiKey = "nvapi-test",
                modelId = "deepseek-ai/deepseek-r1",
            )
            assertTrue(outcome.healthy)
            assertEquals(2, seenPayloads.size)
            assertTrue(seenPayloads[0].getInt("max_tokens") >= 16)
            assertFalse(seenPayloads[0].has("temperature"))
            assertTrue(seenPayloads[1].has("max_completion_tokens"))
        } finally {
            server.stop(0)
        }
    }
}
