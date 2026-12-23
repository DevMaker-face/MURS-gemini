package com.example

import android.content.ComponentCallbacks2
import com.example.capabilities.agent.AgentTurnRequest
import com.example.capabilities.agent.CognitiveBackend
import com.example.capabilities.agent.DefaultAgentRuntime
import com.example.capabilities.agent.ModelRouter
import com.example.capabilities.agent.TaskComplexityTier
import com.example.capabilities.local.LiteRtLocalEngine
import com.example.capabilities.local.LiteRtRuntimeAdapter
import com.example.capabilities.local.LiteRtSession
import com.example.capabilities.local.LocalLlmCatalog
import com.example.capabilities.local.LocalLlmPromptGuard
import com.example.capabilities.local.LocalLlmStatus
import com.example.data.BodyAwarenessSnapshot
import com.example.data.BrainTurnResult
import com.example.domain.BrainMode
import com.example.domain.ChatMessage
import com.example.domain.DirectorOutput
import com.example.domain.Emotion
import com.example.domain.FeelDelta
import com.example.domain.GeminiApiConfig
import com.example.domain.MoodState
import com.example.domain.OpenAiApiConfig
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LiteRtLocalEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeSession(
        override val backendLabel: String,
        private val rawReply: String = "<think>razonamiento interno</think>Hola, sigo funcionando en local.",
    ) : LiteRtSession {
        var generateCalls = 0
        var freshCalls = 0
        var resetCalls = 0
        var closeCalls = 0
        val seenPrompts = mutableListOf<String>()
        override suspend fun generate(
            prompt: String,
            systemPrompt: String,
            freshConversation: Boolean,
        ): String {
            generateCalls++
            if (freshConversation) freshCalls++
            seenPrompts += prompt
            return rawReply
        }
        override fun resetConversation() {
            resetCalls++
        }
        override fun cancelActiveGeneration() = Unit
        override fun closeOnce() {
            closeCalls++
        }
    }

    private class FakeAdapter(
        private val failGpu: Boolean = false,
    ) : LiteRtRuntimeAdapter {
        val openAttempts = mutableListOf<Boolean>()
        val createdSessions = mutableListOf<FakeSession>()
        override fun openSession(
            modelPath: String,
            cacheDir: String,
            systemPrompt: String,
            useGpu: Boolean,
        ): LiteRtSession {
            openAttempts += useGpu
            if (useGpu && failGpu) {
                throw IllegalStateException("Can not find OpenCL library on this device")
            }
            return FakeSession(backendLabel = if (useGpu) "GPU" else "CPU").also {
                createdSessions += it
            }
        }
    }

    @Test
    fun localEngine_fallsBackGpuToCpu_reusesSession_stripsThinkTags_andUnloadsOnTrimMemory() = runTest {
        val modelsDir = tempFolder.newFolder("models")
        val cacheDir = tempFolder.newFolder("cache")
        val modelSpec = LocalLlmCatalog.byId(LocalLlmCatalog.ID_QWEN3_06B)!!
        val dummyFile = File(modelsDir, modelSpec.fileName).apply {
            writeBytes(ByteArray(2048) { 1 })
        }

        val adapter = FakeAdapter(failGpu = true)
        val engine = LiteRtLocalEngine(
            modelsDir = modelsDir,
            cacheDirPath = cacheDir.absolutePath,
            adapter = adapter,
        )

        assertTrue(engine.hasInstalledModel())
        assertTrue(engine.canServeAutoFallback())
        assertEquals(LocalLlmStatus.UNLOADED, engine.state.value.status)

        // First generation tries GPU -> fails -> falls back automatically to CPU
        val first = engine.generate("Hola MUR")
        assertTrue(first.isSuccess)
        assertEquals(listOf(true, false), adapter.openAttempts)
        assertEquals("CPU", engine.state.value.backendUsed)
        assertEquals(LocalLlmStatus.READY, engine.state.value.status)
        assertEquals("Hola, sigo funcionando en local.", first.getOrThrow())
        assertFalse(first.getOrThrow().contains("<think>"))

        // Second generation reuses the loaded session without reloading weights
        val second = engine.generate("Seguimos hablando")
        assertTrue(second.isSuccess)
        assertEquals(1, adapter.createdSessions.size)
        assertEquals(2, adapter.createdSessions.first().generateCalls)

        // Unload releases native session once while keeping file intact on disk
        engine.unload()
        assertEquals(1, adapter.createdSessions.first().closeCalls)
        assertEquals(LocalLlmStatus.UNLOADED, engine.state.value.status)
        assertTrue(dummyFile.exists())
        assertTrue(engine.lastUsedAtMs() > 0L)

        // Reload: TRIM_MEMORY_UI_HIDDEN keeps weights warm for the 15-min background grace window,
        // whereas TRIM_MEMORY_RUNNING_CRITICAL unloads immediately.
        assertTrue(engine.ensureLoaded().isSuccess)
        assertEquals(LocalLlmStatus.READY, engine.state.value.status)
        engine.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        Thread.sleep(60L)
        assertEquals(LocalLlmStatus.READY, engine.state.value.status)

        engine.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        // Wait for single-thread executor unload using real wall time (runTest delay skips real time)
        val deadline = System.currentTimeMillis() + 2_000L
        while (engine.state.value.status != LocalLlmStatus.UNLOADED && System.currentTimeMillis() < deadline) {
            Thread.sleep(15L)
        }
        assertEquals(LocalLlmStatus.UNLOADED, engine.state.value.status)
        engine.shutdown()
    }

    @Test
    fun defaultAgentRuntime_fallsBackToLocalLiteRt_whenAllCloudRoutesFailOrAreMissing() = runTest {
        var fallbackReasons = mutableListOf<String>()
        val failingBackend = object : CognitiveBackend {
            override suspend fun askGemini(
                config: GeminiApiConfig,
                userText: String,
                history: List<ChatMessage>,
                moodState: MoodState,
                bodyState: BodyAwarenessSnapshot,
                onNarration: (String) -> Unit,
                onToolExecuted: (String) -> Unit,
            ): BrainTurnResult {
                throw IllegalStateException("HTTP 429 RESOURCE_EXHAUSTED")
            }

            override suspend fun askOpenAiCompatible(
                config: OpenAiApiConfig,
                userText: String,
                history: List<ChatMessage>,
                moodState: MoodState,
                bodyState: BodyAwarenessSnapshot,
                onToolExecuted: (String) -> Unit,
            ): BrainTurnResult {
                throw IllegalStateException("HTTP 429 RESOURCE_EXHAUSTED")
            }

            override suspend fun askRoutedModel(
                route: ModelRouter.RouteChoice,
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
                throw IllegalStateException("HTTP 429 RESOURCE_EXHAUSTED")
            }

            override fun stubDirector(input: String): BrainTurnResult = BrainTurnResult(
                director = DirectorOutput(
                    reply = "stub",
                    emotion = Emotion.NEUTRAL,
                    gestures = emptyList(),
                    body = null,
                    feel = FeelDelta(),
                    intensity = null,
                    porque = "",
                    skill = "",
                ),
                toolsUsed = emptyList(),
                modelUsed = "stub",
            )
        }

        val runtime = DefaultAgentRuntime(
            brain = failingBackend,
            localFallbackProvider = { _, _, _, _, reason, _ ->
                fallbackReasons += reason
                BrainTurnResult(
                    director = DirectorOutput(
                        reply = "Respuesta local LiteRT",
                        emotion = Emotion.HAPPY,
                        gestures = emptyList(),
                        body = null,
                        feel = FeelDelta(),
                        intensity = null,
                        porque = "",
                        skill = "",
                    ),
                    toolsUsed = emptyList(),
                    modelUsed = "LiteRT-LM · Qwen3 0.6B · CPU",
                )
            },
        )

        // 1) Cloud configured, but every route throws 429 -> seamlessly returns local LiteRT reply
        val quotaTurn = runtime.runTurn(
            request = AgentTurnRequest(
                userText = "Hola, ¿estás ahí?",
                mode = BrainMode.GEMINI,
                geminiConfig = GeminiApiConfig(apiKey = "AIzaTestKey123456"),
                openAiConfig = OpenAiApiConfig(),
                history = emptyList(),
                moodState = MoodState(),
                bodyState = BodyAwarenessSnapshot(),
            ),
            onNarration = {},
            onToolExecuted = {},
        )
        assertEquals("Respuesta local LiteRT", quotaTurn.director.reply)
        assertTrue(quotaTurn.modelUsed.startsWith("LiteRT-LM"))
        assertTrue(fallbackReasons.any { "429" in it })

        // 2) No cloud keys configured at all -> seamlessly falls back to local LiteRT
        val noKeyTurn = runtime.runTurn(
            request = AgentTurnRequest(
                userText = "Buenos días",
                mode = BrainMode.GEMINI,
                geminiConfig = GeminiApiConfig(apiKey = ""),
                openAiConfig = OpenAiApiConfig(apiKey = ""),
                history = emptyList(),
                moodState = MoodState(),
                bodyState = BodyAwarenessSnapshot(),
            ),
            onNarration = {},
            onToolExecuted = {},
        )
        assertEquals("Respuesta local LiteRT", noKeyTurn.director.reply)
        assertTrue(fallbackReasons.any { "sin modelos" in it })
    }

    @Test
    fun localLlmPromptGuard_filtersNotificationBoilerplate_stripsTokens_andDetectsLoops() = runTest {
        val poisonedHistory = listOf(
            ChatMessage(role = "assistant", content = "Ana te envió un mensaje por WhatsApp. ¿Quieres que lo lea?"),
            ChatMessage(role = "user", content = "Sí"),
            ChatMessage(role = "assistant", content = "Mensaje de Ana: nos vemos hoy. ¿Quieres que intente leer a viva voz o responder?"),
            ChatMessage(role = "user", content = "[EVENTO_NO_USUARIO · MENSAJE ENTRANTE] hola"),
            ChatMessage(role = "user", content = "Hola MUR"),
            ChatMessage(role = "assistant", content = "Hola, ¿cómo estás?"),
            ChatMessage(role = "assistant", content = "Hola, ¿cómo estás?"),
            ChatMessage(role = "user", content = "Qué hora es"),
        )
        val clean = LocalLlmPromptGuard.sanitizeHistory(
            history = poisonedHistory,
            currentUserText = "Qué hora es",
            maxMessages = 4,
        )
        assertFalse(clean.any { it.content.contains("viva voz", ignoreCase = true) })
        assertFalse(clean.any { it.content.contains("¿Quieres que lo lea?", ignoreCase = true) })
        assertFalse(clean.any { it.content.startsWith("[EVENTO_NO_USUARIO") })
        // Deduplicated assistant reply and trailing duplicate current user message removed
        assertEquals(1, clean.count { it.content == "Hola, ¿cómo estás?" })
        assertFalse(clean.lastOrNull()?.content == "Qué hora es")

        // Sanitization strips closed/unclosed think blocks and chat template control tokens
        assertEquals(
            "Hoy hace buen día.",
            LocalLlmPromptGuard.sanitizeReply("<think>razonamiento</think>/no_think MUR: Hoy hace buen día.<|im_end|>"),
        )
        assertEquals(
            "",
            LocalLlmPromptGuard.sanitizeReply("<think>razonamiento sin cerrar"),
        )

        // Detects poisoned read-aloud echo when user asked something unrelated
        assertTrue(
            LocalLlmPromptGuard.isPoisonedOrLoopedReply(
                reply = "¿Quieres que lea a viva voz?",
                userText = "Cuéntame un chiste corto",
                lastAssistantReply = "Hola, ¿en qué te ayudo?",
            ),
        )
        // Allows read-aloud reply when user actually asked about a notification/message
        assertFalse(
            LocalLlmPromptGuard.isPoisonedOrLoopedReply(
                reply = "Claro, ¿quieres que lea a viva voz el mensaje de Ana?",
                userText = "Qué notificaciones tengo de WhatsApp",
                lastAssistantReply = "Hola, ¿en qué te ayudo?",
            ),
        )
        // Detects exact repetition of the previous assistant reply
        assertTrue(
            LocalLlmPromptGuard.isPoisonedOrLoopedReply(
                reply = "Estoy aquí para ayudarte con lo que necesites.",
                userText = "Dime la capital de Chile",
                lastAssistantReply = "Estoy aquí para ayudarte con lo que necesites.",
            ),
        )

        // Fresh conversation flag defaults to true and resetConversation keeps session loaded
        val modelsDir = tempFolder.newFolder("models_guard")
        val cacheDir = tempFolder.newFolder("cache_guard")
        val modelSpec = LocalLlmCatalog.byId(LocalLlmCatalog.ID_QWEN3_06B)!!
        File(modelsDir, modelSpec.fileName).writeBytes(ByteArray(2048) { 1 })
        val adapter = FakeAdapter(failGpu = false)
        val engine = LiteRtLocalEngine(
            modelsDir = modelsDir,
            cacheDirPath = cacheDir.absolutePath,
            adapter = adapter,
        )
        assertTrue(engine.generate("Hola").isSuccess)
        assertTrue(engine.generate("¿Cómo estás?").isSuccess)
        val session = adapter.createdSessions.single()
        assertEquals(2, session.freshCalls)
        engine.resetConversation()
        assertEquals(1, session.resetCalls)
        assertEquals(0, session.closeCalls)
        engine.shutdown()
    }

    @Test
    fun localEngine_withoutInstalledModel_staysIdleAndDoesNotInvokeAdapter() = runTest {
        val emptyModelsDir = tempFolder.newFolder("empty_models")
        val cacheDir = tempFolder.newFolder("empty_cache")
        val adapter = FakeAdapter(failGpu = false)
        val engine = LiteRtLocalEngine(
            modelsDir = emptyModelsDir,
            cacheDirPath = cacheDir.absolutePath,
            adapter = adapter,
        )
        assertFalse(engine.hasInstalledModel())
        assertFalse(engine.canServeAutoFallback())
        assertEquals(LocalLlmStatus.NOT_INSTALLED, engine.state.value.status)
        assertTrue(engine.ensureLoaded().isFailure)
        assertTrue(engine.generate("Hola").isFailure)
        assertTrue(adapter.openAttempts.isEmpty())
        assertTrue(adapter.createdSessions.isEmpty())
        engine.unload()
        engine.shutdown()
    }

    @Test
    fun localCatalog_containsCoherentModelsWithin8GbRamBudget() {
        val ids = LocalLlmCatalog.models.map { it.id }
        assertEquals(
            listOf(
                LocalLlmCatalog.ID_QWEN3_06B,
                LocalLlmCatalog.ID_QWEN25_15B,
                LocalLlmCatalog.ID_GEMMA4_E2B,
            ),
            ids,
        )
        LocalLlmCatalog.models.forEach { spec ->
            assertTrue(spec.downloadUrl.startsWith("https://"))
            assertTrue(spec.fileName.endsWith(".litertlm"))
            assertTrue(spec.fallbackUrls.isNotEmpty())
            assertTrue(spec.fallbackUrls.all { it.startsWith("https://") })
            val estRam = LocalLlmCatalog.estimatedRamMb(spec.id)
            assertTrue("Estimated RAM for ${spec.id} must stay <= 2500 MB", estRam in 500L..2500L)
        }
    }
}
