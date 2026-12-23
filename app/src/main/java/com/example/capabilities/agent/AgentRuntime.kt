package com.example.capabilities.agent

import android.util.Log
import com.example.capabilities.models.ModelClusterHealthManager
import com.example.capabilities.models.RegisteredModel
import com.example.data.BodyAwarenessSnapshot
import com.example.data.BrainTurnResult
import com.example.data.GeminiRestClient
import com.example.data.MurBrainRepository
import com.example.domain.BrainMode
import com.example.domain.ChatMessage
import com.example.domain.GeminiApiConfig
import com.example.domain.MoodState
import com.example.domain.OpenAiApiConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

private const val AGENT_RUNTIME_TAG = "DefaultAgentRuntime"

/**
 * Petición de una vuelta completa del agente.
 *
 * Es el contrato único que cualquier runtime debe satisfacer: la UI construye un
 * [AgentTurnRequest] y solo conoce [AgentRuntime].
 */
data class AgentTurnRequest(
    val userText: String,
    val history: List<ChatMessage>,
    val moodState: MoodState,
    val bodyState: BodyAwarenessSnapshot,
    val mode: BrainMode,
    val geminiConfig: GeminiApiConfig = GeminiApiConfig(),
    val openAiConfig: OpenAiApiConfig = OpenAiApiConfig(),
    val origin: TurnOrigin = TurnOrigin.USER,
    val forceTools: Boolean = false,
)

/**
 * Puente de agente: la fachada estable detrás de la cual vive el enrutador de modelos.
 */
interface AgentRuntime {

    suspend fun runTurn(
        request: AgentTurnRequest,
        onNarration: (String) -> Unit = {},
        onToolExecuted: (String) -> Unit = {},
    ): BrainTurnResult
}

/**
 * Contrato mínimo de cerebro que consume [DefaultAgentRuntime], implementado por
 * [MurBrainRepository] en producción y sustituible en pruebas unitarias del enrutador.
 */
interface CognitiveBackend {
    suspend fun askGemini(
        config: GeminiApiConfig = GeminiApiConfig(),
        userText: String,
        history: List<ChatMessage>,
        moodState: MoodState,
        bodyState: BodyAwarenessSnapshot,
        onNarration: (String) -> Unit = {},
        onToolExecuted: (String) -> Unit = {},
    ): BrainTurnResult

    suspend fun askOpenAiCompatible(
        config: OpenAiApiConfig,
        userText: String,
        history: List<ChatMessage>,
        moodState: MoodState,
        bodyState: BodyAwarenessSnapshot,
        onToolExecuted: (String) -> Unit = {},
    ): BrainTurnResult

    /**
     * Ejecuta una ruta concreta seleccionada por [ModelRouter.routeTurnCandidates]
     * tratando a todos los proveedores configurados como pares por nivel y salud.
     */
    suspend fun askRoutedModel(
        route: ModelRouter.RouteChoice,
        tier: TaskComplexityTier,
        geminiConfig: GeminiApiConfig,
        openAiConfig: OpenAiApiConfig,
        userText: String,
        history: List<ChatMessage>,
        moodState: MoodState,
        bodyState: BodyAwarenessSnapshot,
        onNarration: (String) -> Unit = {},
        onToolExecuted: (String) -> Unit = {},
    ): BrainTurnResult = when (route.mode) {
        BrainMode.GEMINI -> askGemini(
            config = geminiConfig.copy(selectedModel = route.modelId),
            userText = userText,
            history = history,
            moodState = moodState,
            bodyState = bodyState,
            onNarration = onNarration,
            onToolExecuted = onToolExecuted,
        )

        BrainMode.OPENAI_COMPATIBLE -> askOpenAiCompatible(
            config = openAiConfig.copy(selectedModel = route.modelId),
            userText = userText,
            history = history,
            moodState = moodState,
            bodyState = bodyState,
            onToolExecuted = onToolExecuted,
        )

        BrainMode.LOCAL -> stubDirector(userText)
    }

    fun stubDirector(input: String): BrainTurnResult
}

/**
 * Extensión opcional de [CognitiveBackend] que recibe el [TurnRoutingPlan] ya calculado
 * una sola vez en [DefaultAgentRuntime] sin afectar implementaciones ni delegaciones (`by`)
 * de [CognitiveBackend].
 */
interface PlanAwareCognitiveBackend : CognitiveBackend {
    suspend fun askRoutedModelWithPlan(
        route: ModelRouter.RouteChoice,
        routingPlan: TurnRoutingPlan,
        geminiConfig: GeminiApiConfig,
        openAiConfig: OpenAiApiConfig,
        userText: String,
        history: List<ChatMessage>,
        moodState: MoodState,
        bodyState: BodyAwarenessSnapshot,
        onNarration: (String) -> Unit = {},
        onToolExecuted: (String) -> Unit = {},
    ): BrainTurnResult
}

/**
 * Runtime conversacional con enrutador multi-proveedor y bucle causal de verificación (Reflexion):
 * - Evalúa complejidad ([ComplexityClassifier]: T0/T1/T2) y enruta entre pares Gemini + OpenAI/NVIDIA.
 * - Exige causalidad ("sin efecto no hay causa"): tras cada turno verifica con
 *   [ActionGroundingVerifier] si MUR afirmó o debía actuar sin efecto real o tras errores técnicos,
 *   lanzando automáticamente una ronda de reflexión con todas las herramientas habilitadas antes
 *   de aceptar la respuesta.
 */
class DefaultAgentRuntime(
    private val brain: CognitiveBackend,
    private val healthManager: ModelClusterHealthManager? = null,
    private val registeredModelsProvider: suspend () -> List<RegisteredModel> = { emptyList() },
    private val localFallbackProvider: (suspend (
        userText: String,
        history: List<ChatMessage>,
        moodState: MoodState,
        bodyState: BodyAwarenessSnapshot,
        reason: String,
        onNarration: (String) -> Unit,
    ) -> BrainTurnResult?)? = null,
) : AgentRuntime {

    override suspend fun runTurn(
        request: AgentTurnRequest,
        onNarration: (String) -> Unit,
        onToolExecuted: (String) -> Unit,
    ): BrainTurnResult {
        if (request.mode == BrainMode.LOCAL) {
            val local = runCatching {
                localFallbackProvider?.invoke(
                    request.userText,
                    request.history,
                    request.moodState,
                    request.bodyState,
                    "modo local activo",
                    onNarration,
                )
            }.getOrNull()
            if (local != null) {
                local.toolsUsed.forEach(onToolExecuted)
                return local
            }
            return brain.stubDirector(request.userText)
        }

        val isAgentEval = request.origin == TurnOrigin.AGENT
        val forceInitialTools = request.forceTools || isAgentEval ||
            ActionGroundingVerifier.looksLikeActionRequest(request.userText)

        // Enrutamiento determinista de UNA SOLA PASADA por turno (< 1 ms, 0 tokens).
        val routingPlan = SpecialistRouter.routeOnce(
            userText = request.userText,
            origin = request.origin,
            hasPendingNotificationOffer = request.bodyState.pendingNotificationOfferSummary.isNotBlank(),
            forceAllTools = request.forceTools,
        )
        // Caché por turno de registro de modelos y salud para no releer en Reflexion.
        val cachedRegistered = runCatching { registeredModelsProvider() }.getOrDefault(emptyList())
        val cachedHealth = healthManager?.snapshotMap().orEmpty()

        val firstResult = executeRoutedAttempt(
            request = request,
            turnPrompt = request.userText,
            routingPlan = routingPlan,
            registeredModels = cachedRegistered,
            healthMap = cachedHealth,
            forceTools = forceInitialTools,
            onNarration = onNarration,
            onToolExecuted = onToolExecuted,
        )

        val firstVerdict = ActionGroundingVerifier.verifyTurn(
            inputText = request.userText,
            replyText = firstResult.director.reply,
            becauseText = firstResult.director.porque,
            executedEffects = firstResult.executedEffects,
            toolsUsed = firstResult.toolsUsed,
            isAgentEvaluation = isAgentEval,
        )

        if (firstVerdict is GroundingVerdict.Passed) {
            return firstResult
        }

        val needsReflexion = firstVerdict as GroundingVerdict.NeedsReflexion
        Log.i(AGENT_RUNTIME_TAG, "ActionGroundingVerifier triggered Reflexion: ${needsReflexion.reason}")
        onNarration("Verificando efectos reales…")

        val reflexionPlan = routingPlan.copy(
            assessment = routingPlan.assessment.copy(
                tier = if (routingPlan.assessment.tier == TaskComplexityTier.FAST) {
                    TaskComplexityTier.STANDARD
                } else {
                    routingPlan.assessment.tier
                },
            ),
            requireTools = true,
            isCasualFastChat = false,
            dynamicCharBudget = maxOf(routingPlan.dynamicCharBudget, 5_600),
        )

        val reflexionResult = executeRoutedAttempt(
            request = request,
            turnPrompt = needsReflexion.critiquePrompt,
            routingPlan = reflexionPlan,
            registeredModels = cachedRegistered,
            healthMap = healthManager?.snapshotMap().orEmpty(),
            forceTools = true,
            onNarration = onNarration,
            onToolExecuted = onToolExecuted,
        )

        val mergedTools = (firstResult.toolsUsed + reflexionResult.toolsUsed).distinct()
        val mergedEffects = firstResult.executedEffects + reflexionResult.executedEffects
        val secondVerdict = ActionGroundingVerifier.verifyTurn(
            inputText = request.userText,
            replyText = reflexionResult.director.reply,
            becauseText = reflexionResult.director.porque,
            executedEffects = mergedEffects,
            toolsUsed = mergedTools,
            isAgentEvaluation = isAgentEval,
        )

        if (secondVerdict is GroundingVerdict.Passed) {
            return reflexionResult.copy(
                toolsUsed = mergedTools,
                executedEffects = mergedEffects,
            )
        }

        val unresolved = secondVerdict as GroundingVerdict.NeedsReflexion
        val groundedReply = ActionGroundingVerifier.enforceHonestFallback(
            replyText = reflexionResult.director.reply,
            executedEffects = mergedEffects,
            verdict = unresolved,
        )
        return reflexionResult.copy(
            director = reflexionResult.director.copy(
                reply = groundedReply,
                porque = "Verificación causal: ${unresolved.reason.take(140)}",
            ),
            toolsUsed = mergedTools,
            executedEffects = mergedEffects,
        )
    }

    private suspend fun executeRoutedAttempt(
        request: AgentTurnRequest,
        turnPrompt: String,
        routingPlan: TurnRoutingPlan,
        registeredModels: List<RegisteredModel>,
        healthMap: Map<String, com.example.capabilities.models.ModelHealthRecord>,
        forceTools: Boolean,
        onNarration: (String) -> Unit,
        onToolExecuted: (String) -> Unit,
    ): BrainTurnResult {
        val effectiveTier = routingPlan.assessment.tier
        val requireTools = forceTools || routingPlan.requireTools

        val routes = ModelRouter.routeTurnCandidates(
            userText = turnPrompt,
            preferredMode = request.mode,
            geminiConfig = request.geminiConfig,
            openAiConfig = request.openAiConfig,
            registeredModels = registeredModels,
            healthMap = healthMap,
            requireTools = requireTools,
            precomputedAssessment = routingPlan.assessment,
        )

        if (routes.isEmpty()) {
            val local = runCatching {
                localFallbackProvider?.invoke(
                    turnPrompt,
                    request.history,
                    request.moodState,
                    request.bodyState,
                    "sin modelos en línea configurados",
                    onNarration,
                )
            }.getOrNull()
            if (local != null) {
                local.toolsUsed.forEach(onToolExecuted)
                return local
            }
            throw IllegalStateException(
                "Configura al menos una API Key de Gemini, un proveedor OpenAI/NVIDIA o descarga un modelo local LiteRT-LM en Ajustes.",
            )
        }

        val attemptQueue = if (routes.size == 1) {
            listOf(routes.first(), routes.first())
        } else {
            routes
        }

        var lastError: Exception? = null
        val errorsSummary = mutableListOf<String>()

        for ((index, route) in attemptQueue.withIndex()) {
            if (index > 0) {
                val isSameSingleRoute = routes.size == 1
                if (isSameSingleRoute) {
                    delay(350L)
                }
                val shortName = route.modelId.substringAfterLast('/')
                onNarration("Reenrutando (${effectiveTier.labelEs}) → ${route.providerLabel} ($shortName)…")
            }

            try {
                val res = if (brain is PlanAwareCognitiveBackend) {
                    brain.askRoutedModelWithPlan(
                        route = route,
                        routingPlan = routingPlan,
                        geminiConfig = request.geminiConfig,
                        openAiConfig = request.openAiConfig,
                        userText = turnPrompt,
                        history = request.history,
                        moodState = request.moodState,
                        bodyState = request.bodyState.copy(forceTools = forceTools),
                        onNarration = onNarration,
                        onToolExecuted = onToolExecuted,
                    )
                } else {
                    brain.askRoutedModel(
                        route = route,
                        tier = effectiveTier,
                        geminiConfig = request.geminiConfig,
                        openAiConfig = request.openAiConfig,
                        userText = turnPrompt,
                        history = request.history,
                        moodState = request.moodState,
                        bodyState = request.bodyState.copy(forceTools = forceTools),
                        onNarration = onNarration,
                        onToolExecuted = onToolExecuted,
                    )
                }
                return res.copy(
                    modelUsed = "${route.providerLabel} · ${res.modelUsed} · ${routingPlan.primaryDomain.labelEs} · ${effectiveTier.labelEs}",
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                val shortMsg = e.message?.lineSequence()?.firstOrNull()?.take(90) ?: "error"
                errorsSummary += "${route.providerLabel}/${route.modelId.substringAfterLast('/')}: $shortMsg"
                Log.w(
                    AGENT_RUNTIME_TAG,
                    "Route ${route.providerLabel}/${route.modelId} failed on turn (${effectiveTier.labelEs}): $shortMsg",
                    e,
                )
                val msgLower = shortMsg.lowercase()
                val isKeyInvalid = "401" in msgLower || "api key inválida" in msgLower || "falta configurar" in msgLower
                if (isKeyInvalid && routes.none { it.mode != route.mode }) {
                    throw e
                }
                // En ruta única, no desperdiciar tiempo reintentando errores permanentes o de cuota agotada.
                if (routes.size == 1 && index == 0) {
                    val isPermanentOrQuota = listOf("400", "403", "404", "429", "quota", "resource_exhausted", "rate limit")
                        .any { it in msgLower }
                    if (isPermanentOrQuota) break
                }
            }
        }

        val detail = errorsSummary.takeLast(3).joinToString(" | ")
        val localFallback = runCatching {
            localFallbackProvider?.invoke(
                turnPrompt,
                request.history,
                request.moodState,
                request.bodyState,
                detail.ifBlank { "cuota agotada o sin red" },
                onNarration,
            )
        }.getOrNull()
        if (localFallback != null) {
            localFallback.toolsUsed.forEach(onToolExecuted)
            return localFallback
        }
        throw IllegalStateException(
            "Ningún modelo del enrutador pudo completar el turno (${effectiveTier.labelEs}): $detail",
            lastError,
        )
    }
}

