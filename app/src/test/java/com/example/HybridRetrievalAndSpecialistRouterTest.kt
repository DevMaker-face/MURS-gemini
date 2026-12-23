package com.example

import com.example.capabilities.agent.AgentDomain
import com.example.capabilities.agent.AgentTurnRequest
import com.example.capabilities.agent.CognitiveBackend
import com.example.capabilities.agent.ComplexityClassifier
import com.example.capabilities.agent.DefaultAgentRuntime
import com.example.capabilities.agent.ModelRouter
import com.example.capabilities.agent.SpecialistRouter
import com.example.capabilities.agent.SubAgentRole
import com.example.capabilities.agent.TaskComplexityTier
import com.example.capabilities.agent.TurnOrigin
import com.example.capabilities.agent.TurnRoutingPlan
import com.example.capabilities.memory.BoundedVectorCache
import com.example.capabilities.memory.LocalEmbeddingProvider
import com.example.capabilities.memory.LocalHybridRetriever
import com.example.data.BodyAwarenessSnapshot
import com.example.data.BrainTurnResult
import com.example.domain.BrainMode
import com.example.domain.ChatMessage
import com.example.domain.DirectorOutput
import com.example.domain.Emotion
import com.example.domain.FeelDelta
import com.example.domain.GeminiApiConfig
import com.example.domain.MoodState
import com.example.domain.MurToolSchemas
import com.example.domain.OpenAiApiConfig
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HybridRetrievalAndSpecialistRouterTest {

    @After
    fun tearDown() {
        LocalHybridRetriever.embeddingProvider = null
        LocalHybridRetriever.clearVectorCache()
    }

    @Test
    fun `BM25 with Spanish synonyms retrieves relevant memory over unrelated items`() {
        val memories = listOf(
            "Le gusta escuchar jazz los domingos por la mañana",
            "Su perro se llama Milo y tiene 4 años",
            "Presupuesto mensual de gastos del supermercado: 180 mil pesos",
            "Prefiere programar scripts en Kotlin antes que en Bash",
            "Tiene reunión con el dentista el viernes a las 10",
        )

        val hits = LocalHybridRetriever.retrieveRelevant(
            query = "¿cuánta plata debo considerar para la boleta del súper?",
            items = memories,
            textOf = { it },
            limit = 2,
            minScore = 0.25,
        )

        assertTrue("Expected budget memory to be retrieved", hits.isNotEmpty())
        assertTrue(hits.first().contains("Presupuesto"))
        assertFalse(hits.any { it.contains("Milo") })
    }

    @Test
    fun `char trigrams tolerate spelling typos on messaging terms`() {
        val items = listOf(
            "Reunión de arquitectura backend",
            "Mensaje de WhatsApp de Ana sobre el almuerzo",
            "Receta de pan amasado casero",
        )

        val hits = LocalHybridRetriever.retrieveRelevant(
            query = "revisa el wasap de ana",
            items = items,
            textOf = { it },
            limit = 1,
            minScore = 0.2,
        )

        assertEquals(1, hits.size)
        assertTrue(hits.first().contains("WhatsApp"))
    }

    @Test
    fun `optional embedding provider fuses semantic similarity and caches vectors`() {
        var embedCalls = 0
        LocalHybridRetriever.embeddingProvider = object : LocalEmbeddingProvider {
            override val providerId: String = "fake-unit"
            override val dimension: Int = 3
            override fun isReady(): Boolean = true
            override fun embed(text: String): FloatArray {
                embedCalls++
                val lower = text.lowercase()
                return when {
                    "felino" in lower || "gato" in lower -> floatArrayOf(1f, 0f, 0f)
                    "trabajo" in lower -> floatArrayOf(0f, 1f, 0f)
                    else -> floatArrayOf(0f, 0f, 1f)
                }
            }
        }

        val items = listOf(
            "Revisión de entregas de trabajo",
            "Mi felino duerme en la ventana",
            "Plan de vacaciones en la playa",
        )

        val first = LocalHybridRetriever.retrieveRelevant(
            query = "cómo está mi gato",
            items = items,
            textOf = { it },
            limit = 1,
            keyOf = { it },
        )
        val callsAfterFirst = embedCalls

        val second = LocalHybridRetriever.retrieveRelevant(
            query = "cómo está mi gato",
            items = items,
            textOf = { it },
            limit = 1,
            keyOf = { it },
        )

        assertEquals("Mi felino duerme en la ventana", first.firstOrNull())
        assertEquals(first, second)
        assertEquals("Vectors should be cached and not recomputed", callsAfterFirst, embedCalls)
    }

    @Test
    fun `bounded vector cache evicts oldest entries`() {
        val cache = BoundedVectorCache(maxEntries = 16)
        repeat(24) { i ->
            cache.put("k$i", floatArrayOf(i.toFloat()))
        }
        assertEquals(16, cache.size())
    }

    @Test
    fun `specialist router sends greetings to fast chat with zero tools and tiny budget`() {
        val plan = SpecialistRouter.routeOnce("Hola, cómo estás?")
        assertEquals(AgentDomain.FAST_CHAT, plan.primaryDomain)
        assertTrue(plan.isCasualFastChat)
        assertFalse(plan.requireTools)
        assertTrue(plan.scopedToolNames.isEmpty())
        assertEquals(TaskComplexityTier.FAST, plan.assessment.tier)
        assertTrue(plan.dynamicCharBudget <= 1_600)
    }

    @Test
    fun `specialist router isolates video playback, messaging, and presentations`() {
        val mediaPlan = SpecialistRouter.routeOnce("ponme música lofi en youtube")
        assertEquals(AgentDomain.BROWSER_MEDIA, mediaPlan.primaryDomain)
        assertTrue("video_play" in mediaPlan.scopedToolNames)
        assertFalse(mediaPlan.needsNotifications)
        assertFalse(mediaPlan.needsSwarm)

        val msgPlan = SpecialistRouter.routeOnce("responde a Ana por WhatsApp que ya voy")
        assertEquals(AgentDomain.MESSAGING, msgPlan.primaryDomain)
        assertTrue(msgPlan.needsNotifications)
        assertTrue("notifications_reply" in msgPlan.scopedToolNames)

        val deckPlan = SpecialistRouter.routeOnce("hazme una presentación con diapositivas de energía solar")
        assertEquals(AgentDomain.PRESENTATIONS, deckPlan.primaryDomain)
        assertTrue("presentation_generate" in deckPlan.scopedToolNames)
    }

    @Test
    fun `specialist router combines domains for multi-domain tasks`() {
        val plan = SpecialistRouter.routeOnce("busca noticias en internet y hazme una presentación con diapositivas")
        assertTrue(AgentDomain.PRESENTATIONS in plan.activeDomains)
        assertTrue(AgentDomain.RESEARCH in plan.activeDomains)
        assertTrue("presentation_generate" in plan.scopedToolNames)
        assertTrue("web_search" in plan.scopedToolNames)
    }

    @Test
    fun `swarm events route directly to SWARM_NETWORK`() {
        val plan = SpecialistRouter.routeOnce("[MENSAJE ENTRANTE DE OTRO MUR peer:abc] Hola, ¿compartimos notas?")
        assertEquals(AgentDomain.SWARM_NETWORK, plan.primaryDomain)
        assertTrue(plan.needsSwarm)
        assertTrue("swarm_peer_action" in plan.scopedToolNames)
    }

    @Test
    fun `all pre-created sub-agent roles resolve and scope tool JSON strictly`() {
        assertEquals(SubAgentRole.MESSAGING, SubAgentRole.fromId("whatsapp"))
        assertEquals(SubAgentRole.MEDIA, SubAgentRole.fromId("youtube"))
        assertEquals(SubAgentRole.PRESENTER, SubAgentRole.fromId("slides"))
        assertEquals(SubAgentRole.SWARM, SubAgentRole.fromId("enjambre"))
        assertEquals(SubAgentRole.SYSTEM, SubAgentRole.fromId("avatar"))

        val full = MurToolSchemas.toOpenAiToolsJson()
        val presenterTools = ModelRouter.filterSubAgentToolsJson(full, SubAgentRole.PRESENTER)
        val names = (0 until presenterTools.length()).map {
            presenterTools.getJSONObject(it).getJSONObject("function").getString("name")
        }.toSet()
        assertTrue("presentation_generate" in names)
        assertTrue(names.size < full.length())

        val checkpoints = ComplexityClassifier.generateAcceptanceCheckpoints("Crear deck", SubAgentRole.PRESENTER)
        assertTrue(checkpoints.any { it.contains("HTML offline") })
    }

    @Test
    fun `runtime passes single-pass routing plan and fails fast on single-route quota error`() = runBlocking {
        var receivedPlan: TurnRoutingPlan? = null
        var calls = 0
        val fakeBackend = object : com.example.capabilities.agent.PlanAwareCognitiveBackend {
            override suspend fun askGemini(
                config: GeminiApiConfig,
                userText: String,
                history: List<ChatMessage>,
                moodState: MoodState,
                bodyState: BodyAwarenessSnapshot,
                onNarration: (String) -> Unit,
                onToolExecuted: (String) -> Unit,
            ): BrainTurnResult = throw AssertionError("Should call askRoutedModelWithPlan")

            override suspend fun askOpenAiCompatible(
                config: OpenAiApiConfig,
                userText: String,
                history: List<ChatMessage>,
                moodState: MoodState,
                bodyState: BodyAwarenessSnapshot,
                onToolExecuted: (String) -> Unit,
            ): BrainTurnResult = throw AssertionError("Should call askRoutedModelWithPlan")

            override suspend fun askRoutedModelWithPlan(
                route: ModelRouter.RouteChoice,
                routingPlan: TurnRoutingPlan,
                geminiConfig: GeminiApiConfig,
                openAiConfig: OpenAiApiConfig,
                userText: String,
                history: List<ChatMessage>,
                moodState: MoodState,
                bodyState: BodyAwarenessSnapshot,
                onNarration: (String) -> Unit,
                onToolExecuted: (String) -> Unit,
            ): BrainTurnResult {
                calls++
                receivedPlan = routingPlan
                return BrainTurnResult(
                    director = DirectorOutput(
                        reply = "Hola, qué gusto verte.",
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

            override fun stubDirector(input: String): BrainTurnResult = throw AssertionError("Unexpected stub")
        }

        val runtime = DefaultAgentRuntime(brain = fakeBackend)
        val result = runtime.runTurn(
            AgentTurnRequest(
                userText = "Hola!",
                history = emptyList(),
                moodState = MoodState(),
                bodyState = BodyAwarenessSnapshot(),
                mode = BrainMode.GEMINI,
                geminiConfig = GeminiApiConfig(apiKey = "test-key", selectedModel = "gemini-2.5-flash-lite"),
            ),
        )
        assertEquals(1, calls)
        assertEquals(AgentDomain.FAST_CHAT, receivedPlan?.primaryDomain)
        assertTrue(result.modelUsed.contains("Conversación rápida"))

        // Single-route quota error (429) must NOT retry twice with delay.
        var quotaCalls = 0
        val quotaRuntime = DefaultAgentRuntime(
            brain = object : CognitiveBackend by fakeBackend {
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
                    quotaCalls++
                    throw IllegalStateException("HTTP 429 quota exceeded")
                }
            },
        )
        val caught = runCatching {
            quotaRuntime.runTurn(
                AgentTurnRequest(
                    userText = "Hola!",
                    history = emptyList(),
                    moodState = MoodState(),
                    bodyState = BodyAwarenessSnapshot(),
                    mode = BrainMode.OPENAI_COMPATIBLE,
                    openAiConfig = OpenAiApiConfig(
                        baseUrl = "https://example.com/v1",
                        apiKey = "k",
                        selectedModel = "single-model",
                        availableModels = listOf("single-model"),
                    ),
                ),
            )
        }
        assertTrue(caught.isFailure)
        assertEquals("Single-route 429 must fail fast without duplicate retry", 1, quotaCalls)
    }
}
