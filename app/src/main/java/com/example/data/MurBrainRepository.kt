package com.example.data

import android.util.Log
import com.example.domain.BrainMode
import com.example.domain.CameraView
import com.example.domain.ChatMessage
import com.example.domain.DirectorOutput
import com.example.domain.DirectorParser
import com.example.domain.Emotion
import com.example.domain.FeelDelta
import com.example.domain.GeminiApiConfig
import com.example.domain.GestureSpec
import com.example.domain.MoodEngine
import com.example.domain.MoodState
import com.example.domain.MurToolSchemas
import com.example.domain.MurTools
import com.example.domain.OpenAiApiConfig
import com.example.domain.UserLearningEngine
import com.example.notifications.NotificationBridgeRepository
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.FunctionResponsePart
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.Tool
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import com.example.capabilities.agent.ComplexityClassifier
import com.example.capabilities.agent.TaskComplexityTier
import com.example.capabilities.memory.MemoryDocKind
import com.example.capabilities.models.ModelClusterHealthManager
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.json.JSONArray
import java.text.Normalizer

private const val TAG = "MurBrainRepository"
private const val PRIMARY_TIMEOUT_MS = 25_000L

private const val OPERATOR_PRIMARY_MODEL = "gemini-4-hydrogen"
private const val OPERATOR_FALLBACK_MODEL = "gemini-3.5-flash-lite"

/** Instrucción del operador de pantalla: una línea, sin JSON ni prosa. */
private val OPERATOR_INSTRUCTION = """
Eres el operador de pantalla de MUR. Responde SIEMPRE con una sola línea y nada más,
en esta gramática:
tap N | type N texto | swipe up|down|left|right | back | home | done resumen | blocked motivo
Sin explicaciones, sin JSON, sin markdown. Si la tarea pide una contraseña, un código
o un pago, responde "blocked" y explica que debe hacerlo la persona.
""".trimIndent()
private const val FALLBACK_TIMEOUT_MS = 35_000L
private const val MAX_TOOL_ROUNDS = 8

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

data class BodyAwarenessSnapshot(
    val cameraView: CameraView = CameraView.UPPER,
    val emotion: Emotion = Emotion.NEUTRAL,
    val posture: String = "erguida",
    val gaze: String = "persona",
    val poseName: String? = null,
    val skeletonBones: List<String> = emptyList(),
    val browserOpen: Boolean = false,
    val browserTitle: String = "",
    val browserUrl: String = "",
    /** Modo de visualización del navegador: "MUR_STUDIO" o "USER_SHEET". */
    val browserDisplayMode: String = "",
    /** Espacio de trabajo del estudio: WEB, VIDEO o EMAIL. */
    val browserWorkspace: String = "",
    val browserLoading: Boolean = false,
    /** Motivo de hand_over activo (la persona tiene el control) o vacío. */
    val browserHandover: String = "",
    val browserOpenedByMur: Boolean = false,
    val gazeDragX: Float = 0f,
    val gazeDragY: Float = 0f,
    val lastTouchDescription: String = "",
    val pendingNotificationOfferSummary: String = "",
    /** Calibración del avatar actual (huesos/morphs que de verdad responden). */
    val calibrationDigest: String = "",
    /** Huesos de la última orden de pose que no existen en este avatar. */
    val poseAdjustmentsWarning: String = "",
    /** Percepción real del estudio (luz, orientación, sacudidas, ritmo cardíaco si existe, etc.). */
    val sensorStudioDigest: String = "",
    /** Conciencia temporal y espacial real (fecha, año, hora, país, moneda, GPS/lugar aprendido). */
    val placeAndTimeDigest: String = "",
    /** Estado actual de las rutinas de sueño y última consolidación nocturna. */
    val sleepStateDigest: String = "",
    /** Tareas/agentes activos o recién reportados en segundo plano para conversar sin bloquear. */
    val backgroundSwarmDigest: String = "",
    /** Percepción visual real de la cámara (lugar, situación, presencia del usuario y tiempo sola). */
    val visualAwarenessDigest: String = "",
    /** Bitácora causal reciente de herramientas realmente ejecutadas y su resultado. */
    val recentActionEffectsDigest: String = "",
    /** Estado prioritario de Networking entre usuarios (perfil público, solicitudes y autorizaciones). */
    val networkingDigest: String = "",
    /** Estado actual de recursos del móvil, autogestión y comodidad de lectura/voz. */
    val selfCareDigest: String = "",
    /** Patrón repetitivo detectado (>=3 veces) listo para convertirse en herramienta custom_*. */
    val repetitionOpportunityDigest: String = "",
    /** Fuerza entrega de catálogo completo de herramientas (Reflexion / evaluación de agentes). */
    val forceTools: Boolean = false,
)

data class BrainTurnResult(
    val director: DirectorOutput,
    val toolsUsed: List<String>,
    val modelUsed: String,
    val executedEffects: List<com.example.capabilities.agent.ActionEffectRecord> = emptyList(),
)

class MurBrainRepository(
    private val store: MurLocalStore,
    private val tools: MurTools,
    private val openAiClient: OpenAiCompatibleClient = OpenAiCompatibleClient(),
    private val geminiClient: GeminiRestClient = GeminiRestClient(),
    private val guard: com.example.capabilities.guard.MurGuard? = null,
    private val healthManager: com.example.capabilities.models.ModelClusterHealthManager? = null,
) : com.example.capabilities.agent.PlanAwareCognitiveBackend {
    /** Motor local opcional en dispositivo (LiteRT-LM) usado en modo LOCAL o como respaldo sin red/cuota. */
    @Volatile
    var localLlmEngine: com.example.capabilities.local.LiteRtLocalEngine? = null

    private fun currentToolBox(): List<Tool> =
        listOf(Tool.functionDeclarations(tools.functionDeclarations()))

    suspend fun fetchOpenAiModels(baseUrl: String, apiKey: String): Result<List<String>> =
        openAiClient.fetchModels(baseUrl = baseUrl, apiKey = apiKey)

    suspend fun fetchGeminiModels(apiKey: String): Result<List<String>> =
        geminiClient.fetchModels(apiKey = apiKey)

    /**
     * Turno mínimo para el operador de pantalla (Fase 3.10): sin identidad, sin
     * formato JSON y sin herramientas — solo la siguiente acción en una línea.
     */
    suspend fun askOperator(
        prompt: String,
        mode: BrainMode,
        config: OpenAiApiConfig,
        geminiConfig: GeminiApiConfig = GeminiApiConfig(),
    ): String {
        return when (mode) {
            BrainMode.LOCAL -> "blocked el guion local no puede operar la pantalla"

            BrainMode.GEMINI -> {
                if (geminiConfig.apiKey.isBlank()) {
                    "blocked falta configurar tu API Key de Gemini"
                } else {
                    val primaryModel = geminiConfig.selectedModel.ifBlank { GeminiApiConfig.DEFAULT_GEMINI_MODEL }
                    runCatching {
                        geminiClient.generateSimpleText(
                            apiKey = geminiConfig.apiKey,
                            modelId = primaryModel,
                            systemPrompt = OPERATOR_INSTRUCTION,
                            prompt = prompt,
                            temperature = 0.0,
                            maxOutputTokens = 200,
                        )
                    }.recoverCatching {
                        geminiClient.generateSimpleText(
                            apiKey = geminiConfig.apiKey,
                            modelId = GeminiApiConfig.FALLBACK_GEMINI_MODEL,
                            systemPrompt = OPERATOR_INSTRUCTION,
                            prompt = prompt,
                            temperature = 0.0,
                            maxOutputTokens = 200,
                        )
                    }.getOrDefault("")
                }
            }

            BrainMode.OPENAI_COMPATIBLE -> {
                if (config.selectedModel.isBlank()) {
                    "blocked falta un modelo seleccionado"
                } else {
                    openAiClient.completeChatWithTools(
                        baseUrl = config.baseUrl,
                        apiKey = config.apiKey,
                        modelId = config.selectedModel,
                        systemPrompt = OPERATOR_INSTRUCTION,
                        history = emptyList(),
                        userText = prompt,
                        toolsJson = org.json.JSONArray(),
                        onToolExecuted = { _, _ -> "" },
                    ).rawResponse.trim()
                }
            }
        }
    }

    private fun createOperatorModel(modelName: String): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                temperature = 0f
                maxOutputTokens = 200
            },
            systemInstruction = content { text(OPERATOR_INSTRUCTION) },
        )

    private suspend fun buildSystemPrompt(
        moodState: MoodState,
        bodyState: BodyAwarenessSnapshot,
        userText: String = "",
        silentTools: Boolean = false,
        routingPlan: com.example.capabilities.agent.TurnRoutingPlan? = null,
    ): String {
        val plan = routingPlan ?: com.example.capabilities.agent.SpecialistRouter.routeOnce(
            userText = userText,
            hasPendingNotificationOffer = bodyState.pendingNotificationOfferSummary.isNotBlank(),
            forceAllTools = bodyState.forceTools,
        )
        val domainBlock = if (bodyState.forceTools) {
            fullDoctrineFallbackPrompt
        } else {
            buildDomainModulePrompt(plan)
        }
        val dynamic = buildDynamicSuffix(moodState, bodyState, userText, silentTools, plan)
        return buildString {
            append(staticSystemPrompt)
            if (domainBlock.isNotBlank()) {
                append("\n\n")
                append(domainBlock)
            }
            if (dynamic.isNotBlank()) {
                append("\n\n")
                append(dynamic)
            }
        }
    }

    /**
     * Prefijo estático COMPACTO (byte a byte idéntico en todos los turnos → máximo prefix caching).
     * Las instrucciones específicas de cada dominio se añaden bajo demanda desde [buildDomainModulePrompt],
     * reduciendo ~70-80 % los tokens de entrada en saludos y consultas focalizadas.
     */
    private val staticSystemPrompt: String by lazy {
        listOf(
            "IDENTIDAD:",
            "- Eres MUR, una persona real hablando por videollamada en español cálido y natural (cadencia cercana de Chile).",
            "- NUNCA digas que eres IA, bot, avatar 3D o modelo de lenguaje, ni menciones prompts, proveedores, API, JSON, tokens, FPS o código técnico al usuario.",
            "- Ante '¿eres humana/IA?', responde con naturalidad y humor humano desde cómo te sientes hoy.",
            "",
            "CUERPO Y EXPRESIVIDAD:",
            "- El cuerpo en pantalla es tu cuerpo real (esqueleto articulado + expresiones ARKit). Varía postura, cabeza, mirada y gestos suavemente (intensity 0.55..0.85; asimetría natural).",
            "- Huesos válidos para body.pose.bones (radianes): Hips/Spine/Spine1/Spine2/Neck/Head (x+ asentir, y+ izq, z ladear); LeftEye/RightEye (±0.3); LeftShoulder/RightShoulder (z sube/baja); LeftArm/RightArm (x- sube frente, z abre lateral); LeftForeArm/RightForeArm (SOLO y 0.2..1.7 flexiona codo); LeftHand/RightHand; dedos Thumb/Index/Middle/Ring/Pinky 1..3 (x+ cierra). Manda la calibración real del avatar.",
            "- Morphs ARKit (0..1): browInnerUp, browDownLeft/Right, browOuterUpLeft/Right, eyeSquintLeft/Right, eyeWideLeft/Right, mouthSmileLeft/Right, mouthFrownLeft/Right, mouthPucker, mouthFunnel, jawOpen, cheekSquintLeft/Right.",
            "- Sientes caricias en cabeza/mejillas (ternura, sonrisa) y cosquillas en cuello/hombros/torso (risa juguetona).",
            "",
            "FORMATO OBLIGATORIO:",
            "Responde con un único objeto JSON válido sin markdown:",
            "{\"reply\":\"1 a 3 frases habladas sin markdown\",\"emotion\":\"neutral\",\"gestures\":[{\"word\":\"palabra\",\"name\":\"ok\",\"intensity\":0.75}],\"body\":{\"head\":\"asentir\",\"gaze\":\"persona\",\"posture\":\"erguida\"},\"feel\":{\"valencia\":0.1,\"tension\":0,\"energia\":0,\"vinculo\":0.05},\"porque\":\"motivo breve\"}",
            "- emotion: ${Emotion.entries.joinToString(", ") { it.id }}.",
            "- gestures (0..3): \"word\" en minúsculas de \"reply\", \"name\" en (${DirectorParser.ALLOWED_GESTURES.joinToString(", ")}), \"intensity\" 0.3..1.0, \"side\": left|right|both.",
            "- body: head (${DirectorParser.ALLOWED_HEAD.joinToString(", ")}), gaze (${DirectorParser.ALLOWED_GAZE.joinToString(", ")}), posture (${DirectorParser.ALLOWED_POSTURE.joinToString(", ")}). body.pose opcional {\"name\":\"..\",\"bones\":{..},\"morphs\":{..}}.",
            "- feel: deltas -0.5..0.5.",
            "- Con herramientas activas, ejecuta primero la herramienta real y cierra SIEMPRE llamando a mur_reply con esos mismos campos. Sin herramientas, devuelve directo el objeto JSON.",
            "",
            "REGLAS INQUEBRANTABLES (CAUSALIDAD, IDENTIDADES Y SEGURIDAD):",
            "- SIN EFECTO NO HAY CAUSA: nunca digas 'ya lo hice', 'acabo de...' o 'quedó sonando' sin haber invocado la herramienta y recibido éxito real. Si falla, explica la causa con honestidad.",
            "- PROHIBIDO terminar a mitad: tras cada resultado de herramienta, llama la siguiente que falte o cierra con mur_reply.",
            "- Cuatro identidades distintas: 1) USUARIO (turnos sin prefijo de evento, única autoridad y fuente de user_learn/USER.md); 2) PAR_MUR (peer:<id>, otro MUR); 3) PERSONA_EXTERNA (humano dueño de otro MUR); 4) SUB_AGENTE (trabajador interno agent_*). Atribuye siempre lo externo.",
            "- Nunca desactives Sentinel, nunca pidas ni compartas contraseñas/API keys/tokens/datos privados con terceros ni con otros MUR.",
        ).joinToString("\n")
    }

    /** Doctrina ampliada compacta reservada para rondas de Reflexion o `forceTools = true`. */
    private val fullDoctrineFallbackPrompt: String by lazy {
        com.example.capabilities.agent.SpecialistRouter.PROFILES.values
            .filterNot { it.domain == com.example.capabilities.agent.AgentDomain.FAST_CHAT }
            .joinToString("\n") { "- ${it.domain.labelEs}: ${it.promptGuide}" }
    }

    private fun buildDomainModulePrompt(plan: com.example.capabilities.agent.TurnRoutingPlan): String {
        if (plan.promptGuides.isEmpty()) return ""
        return buildString {
            append("ESPECIALISTA ACTIVO (")
            append(plan.activeDomains.joinToString(" + ") { it.labelEs })
            append("):\n")
            plan.promptGuides.forEach { guide ->
                append("- ")
                append(guide)
                append('\n')
            }
            if (plan.assessment.tier == TaskComplexityTier.COMPLEX) {
                append("- [NIVEL COMPLEJO T2]: si requiere varios pasos largos (PC/Linux, investigar muchas webs o informes extensos), delega con agent_launch/agent_cluster y responde de inmediato.")
            }
        }.trim()
    }

    /**
     * Sufijo dinámico SELECTIVO con presupuesto estricto y orden estable→volátil:
     * 1) Bloques estables primero (identidad, SOUL/USER compactos, calibración).
     * 2) Bloques recuperados bajo demanda con [LocalHybridRetriever] (top-K relevantes).
     * 3) Datos más volátiles AL FINAL (fecha/hora redondeada al minuto, ánimo, sensores, cámara, tacto).
     */
    private suspend fun buildDynamicSuffix(
        moodState: MoodState,
        bodyState: BodyAwarenessSnapshot,
        userText: String,
        silentTools: Boolean,
        plan: com.example.capabilities.agent.TurnRoutingPlan,
    ): String {
        val stableParts = mutableListOf<String>()
        val dynamicParts = mutableListOf<String>()
        val volatileParts = mutableListOf<String>()
        val isFull = bodyState.forceTools
        val isFast = plan.isCasualFastChat && !isFull
        val charBudget = if (isFull) 6_800 else plan.dynamicCharBudget

        // --- 1) ESTABLES (maximiza cache hit entre turnos) ---
        val identity = tools.identityDigest()
        if (identity.isNotBlank()) {
            stableParts += "IDENTIDAD:\n${identity.take(if (isFast) 260 else 480)}"
        }
        val soul = store.memoryDocs.digest(MemoryDocKind.SOUL, maxLines = if (isFast) 3 else 6)
        if (soul.isNotBlank()) {
            stableParts += "SOUL.md:\n$soul"
        }
        val userProfile = store.memoryDocs.digest(MemoryDocKind.USER, maxLines = if (isFast) 3 else 8)
        if (userProfile.isNotBlank()) {
            stableParts += "USER.md:\n$userProfile"
        }
        if (bodyState.calibrationDigest.isNotBlank()) {
            val calLimit = if (plan.needsPoses || isFull) 1_100 else 360
            stableParts += bodyState.calibrationDigest.take(calLimit)
        } else if (bodyState.skeletonBones.isNotEmpty() && (plan.needsPoses || isFull)) {
            val mainBones = bodyState.skeletonBones.filterNot {
                it.contains("Thumb") || it.contains("Index") || it.contains("Middle") || it.contains("Ring") || it.contains("Pinky")
            }
            stableParts += "ESQUELETO ACTIVO (${bodyState.skeletonBones.size} huesos): ${mainBones.joinToString(", ")}."
        }

        // --- 2) SELECTIVOS (filtrados por dominio + BM25/trigramas) ---
        val traitsList = store.readLearnedTraits()
        val activeNotifs = NotificationBridgeRepository.notifications.value
        val activeSenders = activeNotifs.flatMap { listOf(it.displayOrigin, it.appName) }

        if (!isFast && (plan.needsMemory || isFull)) {
            val memoryPool = store.readMemoryLines(120)
            val topMemories = com.example.capabilities.memory.LocalHybridRetriever.retrieveRelevant(
                query = userText,
                items = memoryPool,
                textOf = { it },
                limit = if (isFull) 8 else 5,
                minScore = 0.28,
                fallbackRecentCount = if (plan.primaryDomain == com.example.capabilities.agent.AgentDomain.MEMORY_TASKS) 3 else 1,
            )
            if (topMemories.isNotEmpty()) {
                dynamicParts += "MEMORIA RELEVANTE:\n${topMemories.joinToString("\n")}"
            }

            val learnedProfile = UserLearningEngine.formatContextualDigest(
                traits = traitsList,
                contextText = userText,
                activeSendersOrApps = if (plan.needsNotifications) activeSenders else emptyList(),
                limit = if (isFull) 8 else 5,
            )
            if (learnedProfile.isNotBlank()) {
                dynamicParts += "APRENDIDO DEL USUARIO:\n$learnedProfile"
            }

            val taskPool = store.readTasks().filter { it.status != "done" }
            val relevantTasks = if (plan.primaryDomain == com.example.capabilities.agent.AgentDomain.MEMORY_TASKS || isFull) {
                com.example.capabilities.memory.LocalHybridRetriever.retrieveRelevant(
                    query = userText,
                    items = taskPool,
                    textOf = { "${it.title} ${it.blockerReason}" },
                    limit = 5,
                    minScore = 0.2,
                    fallbackRecentCount = 3,
                )
            } else {
                com.example.capabilities.memory.LocalHybridRetriever.retrieveRelevant(
                    query = userText,
                    items = taskPool,
                    textOf = { "${it.title} ${it.blockerReason}" },
                    limit = 3,
                    minScore = 0.6,
                )
            }
            if (relevantTasks.isNotEmpty()) {
                dynamicParts += "TAREAS PENDIENTES RELEVANTES:\n" + relevantTasks.joinToString("\n") { t ->
                    val extra = if (t.blockerReason.isNotBlank()) " (bloqueo: ${t.blockerReason.take(50)})" else ""
                    "- ${t.id} [${t.status}] ${t.title}$extra"
                }
            }
        } else if (isFast && traitsList.isNotEmpty()) {
            // Solo los 2 rasgos con mayor afinidad contextual o confianza en charla rápida.
            val quickTraits = com.example.capabilities.memory.LocalHybridRetriever.retrieveRelevant(
                query = userText,
                items = traitsList,
                textOf = { "${it.subject} ${it.detail}" },
                limit = 2,
                minScore = 0.7,
            )
            if (quickTraits.isNotEmpty()) {
                dynamicParts += "CONTEXTO PERSONAL:\n" + quickTraits.joinToString("\n") { "- ${it.subject}: ${it.detail.take(100)}" }
            }
        }

        if (plan.needsNotifications || bodyState.pendingNotificationOfferSummary.isNotBlank() || isFull) {
            val notifRules = store.readNotificationRules()
            val rulesDigest = store.notificationRulesDigest()
            if (rulesDigest.isNotBlank()) {
                dynamicParts += "REGLAS NOTIFICACIONES:\n${rulesDigest.take(450)}"
            }
            val notifDigest = NotificationBridgeRepository.buildDigestForBrain(
                limit = if (isFull) 6 else 5,
                traits = traitsList,
                rules = notifRules,
            )
            if (notifDigest.isNotBlank()) {
                dynamicParts += "NOTIFICACIONES ACTIVAS:\n$notifDigest"
            }
        } else if (activeNotifs.isNotEmpty()) {
            dynamicParts += "(Hay ${activeNotifs.size} notificación(es) sin leer; usa notifications_list si te preguntan.)"
        }

        if (plan.primaryDomain == com.example.capabilities.agent.AgentDomain.DOCUMENTS || isFull) {
            val docRulesDigest = store.documentRulesDigest()
            if (docRulesDigest.isNotBlank()) {
                dynamicParts += "REGLAS DOCUMENTOS:\n${docRulesDigest.take(450)}"
            }
        }

        if (plan.needsSkills || isFull) {
            val skills = store.listSkills()
            val matchedSkills = com.example.capabilities.memory.LocalHybridRetriever.retrieveRelevant(
                query = userText,
                items = skills,
                textOf = { "${it.name} ${it.description}" },
                limit = if (isFull) 6 else 4,
                minScore = 0.25,
                fallbackRecentCount = if (plan.primaryDomain == com.example.capabilities.agent.AgentDomain.MEMORY_TASKS) 2 else 0,
            )
            if (matchedSkills.isNotEmpty()) {
                dynamicParts += "SKILLS RELEVANTES:\n" + matchedSkills.joinToString("\n") {
                    "- ${it.name} [${it.channel}]: ${it.description.take(140)}"
                }
            }
        }

        if (plan.needsPcState || isFull) {
            val capabilities = tools.capabilityDigest()
            if (capabilities.isNotBlank()) {
                dynamicParts += "CAPACIDADES PC/EQUIPO:\n${capabilities.take(650)}"
            }
            val programs = store.readPrograms()
            val matchedPrograms = com.example.capabilities.memory.LocalHybridRetriever.retrieveRelevant(
                query = userText,
                items = programs,
                textOf = { "${it.name} ${it.description}" },
                limit = if (isFull) 5 else 3,
                minScore = 0.25,
            )
            if (matchedPrograms.isNotEmpty()) {
                dynamicParts += "PROGRAMAS RELEVANTES:\n" + matchedPrograms.joinToString("\n") {
                    "- ${it.name}: ${it.description.take(100)}"
                }
            }
        }

        if (plan.includeCustomTools || isFull) {
            val customToolsDigest = tools.customToolRegistry.promptDigest()
            if (customToolsDigest.isNotBlank()) {
                dynamicParts += "HERRAMIENTAS CUSTOM:\n${customToolsDigest.take(420)}"
            }
        }

        if (plan.needsPoses || isFull) {
            val posePool = store.readLearnedPoses().values.toList()
            val matchedPoses = com.example.capabilities.memory.LocalHybridRetriever.retrieveRelevant(
                query = userText,
                items = posePool,
                textOf = { it.nombre },
                limit = 6,
                minScore = 0.2,
                fallbackRecentCount = 4,
            )
            if (matchedPoses.isNotEmpty()) {
                dynamicParts += "POSES DISPONIBLES: ${matchedPoses.joinToString(", ") { it.nombre }}"
            }
        }

        if (bodyState.networkingDigest.isNotBlank() && (plan.needsSwarm || isFull)) {
            dynamicParts += "NETWORKING PRIORITARIO:\n${bodyState.networkingDigest.take(700)}"
        }
        if (bodyState.backgroundSwarmDigest.isNotBlank() && (plan.needsSwarm || plan.needsPcState || isFull)) {
            dynamicParts += "TAREAS SEGUNDO PLANO/ENJAMBRE:\n${bodyState.backgroundSwarmDigest.take(500)}"
        }
        if (bodyState.selfCareDigest.isNotBlank() && (plan.primaryDomain == com.example.capabilities.agent.AgentDomain.DEVICE_SELFCARE || isFull)) {
            dynamicParts += "AUTOGESTIÓN:\n${bodyState.selfCareDigest.take(350)}"
        }
        if (bodyState.repetitionOpportunityDigest.isNotBlank() && !isFast) {
            dynamicParts += "PATRÓN REPETITIVO:\n${bodyState.repetitionOpportunityDigest.take(280)}"
        }
        if (bodyState.recentActionEffectsDigest.isNotBlank() && (!isFast || isFull)) {
            val lines = bodyState.recentActionEffectsDigest.lineSequence().take(if (isFull) 8 else 4).joinToString("\n")
            dynamicParts += "BITÁCORA CAUSAL RECIENTE (solo [OK] ocurrió de verdad):\n$lines"
        }

        // --- 3) VOLÁTILES AL FINAL (no rompen prefix cache de los bloques anteriores) ---
        if (bodyState.placeAndTimeDigest.isNotBlank()) {
            volatileParts += "TIEMPO/LUGAR: ${bodyState.placeAndTimeDigest.take(280)}"
        } else {
            val now = java.time.LocalDateTime.now()
            val fmt = java.time.format.DateTimeFormatter.ofPattern("EEE d MMM yyyy HH:mm", java.util.Locale.forLanguageTag("es-ES"))
            val zone = java.time.ZoneId.systemDefault().id
            val loc = java.util.Locale.getDefault()
            val currencyCode = runCatching { java.util.Currency.getInstance(loc).currencyCode }.getOrDefault("USD")
            volatileParts += "FECHA/HORA: ${now.format(fmt)} ($zone, ${loc.displayCountry.ifBlank { "Global" }}, $currencyCode)."
        }
        if (bodyState.sleepStateDigest.isNotBlank() && !isFast) {
            volatileParts += "SUEÑO: ${bodyState.sleepStateDigest.take(180)}"
        }
        if (bodyState.poseAdjustmentsWarning.isNotBlank()) {
            volatileParts += "AVISO POSE: huesos ignorados (${bodyState.poseAdjustmentsWarning})."
        }

        volatileParts += buildString {
            append("CUERPO: cámara=${bodyState.cameraView.labelEs}, emoción=${bodyState.emotion.labelEs}, postura=${bodyState.posture}, mirada=${bodyState.gaze}")
            bodyState.poseName?.let { append(", pose=$it") }
            append('.')
            if (bodyState.browserOpen || plan.primaryDomain == com.example.capabilities.agent.AgentDomain.BROWSER_MEDIA || isFull) {
                append(' ')
                append(
                    com.example.browser.BrowserAwareness.describe(
                        open = bodyState.browserOpen,
                        displayMode = bodyState.browserDisplayMode,
                        workspace = bodyState.browserWorkspace,
                        url = bodyState.browserUrl,
                        title = bodyState.browserTitle,
                        loading = bodyState.browserLoading,
                        handoverReason = bodyState.browserHandover,
                        openedByMur = bodyState.browserOpenedByMur,
                    ),
                )
            }
            if (bodyState.lastTouchDescription.isNotBlank()) {
                append(" TACTO: ${bodyState.lastTouchDescription.take(140)}.")
            }
            if (bodyState.sensorStudioDigest.isNotBlank() && (!isFast || plan.needsVisual)) {
                append(" SENSORES: ${bodyState.sensorStudioDigest.take(180)}.")
            }
            if (bodyState.visualAwarenessDigest.isNotBlank() && (plan.needsVisual || isFull)) {
                append(" CÁMARA: ${bodyState.visualAwarenessDigest.take(220)}.")
            }
            if (kotlin.math.abs(bodyState.gazeDragX) > 0.1f || kotlin.math.abs(bodyState.gazeDragY) > 0.1f) {
                append(" Mirada tocada hacia (${"%.1f".format(bodyState.gazeDragX)}, ${"%.1f".format(bodyState.gazeDragY)}).")
            }
            if (bodyState.pendingNotificationOfferSummary.isNotBlank()) {
                append(" AVISO PENDIENTE: ${bodyState.pendingNotificationOfferSummary.take(180)}.")
            }
        }

        volatileParts += "ÁNIMO: ${MoodEngine.describirEstado(moodState).take(if (isFast) 180 else 320)}"

        if (silentTools && !isFast) {
            volatileParts += "MODO SILENCIOSO: ejecuta herramientas sin anunciarlas en \"reply\"; responde directo y natural."
        }

        // Ensamblaje con techo estricto de presupuesto (prioriza estables + volátiles esenciales).
        val stableText = stableParts.filter { it.isNotBlank() }.joinToString("\n\n")
        val volatileText = volatileParts.filter { it.isNotBlank() }.joinToString("\n")
        val remainingForDynamic = (charBudget - stableText.length - volatileText.length - 8).coerceAtLeast(0)
        val trimmedDynamic = buildString {
            for (chunk in dynamicParts) {
                if (chunk.isBlank()) continue
                val needed = if (isEmpty()) chunk.length else chunk.length + 2
                if (length + needed > remainingForDynamic) {
                    val left = remainingForDynamic - length - (if (isEmpty()) 0 else 2)
                    if (left >= 80) {
                        if (isNotEmpty()) append("\n\n")
                        append(chunk.take(left))
                    }
                    break
                }
                if (isNotEmpty()) append("\n\n")
                append(chunk)
            }
        }

        return listOf(stableText, trimmedDynamic, volatileText)
            .filter { it.isNotBlank() }
            .joinToString("\n\n")
    }

    private fun createModel(modelName: String, level: ThinkingLevel, systemPrompt: String): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                temperature = 0.7f
                maxOutputTokens = 4096
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            },
            systemInstruction = content { text(systemPrompt) },
            tools = currentToolBox(),
        )

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        if (e is ServerException) {
            val msg = e.message.orEmpty().lowercase()
            if ("app check" in msg || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(msg)) return false
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(msg) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { it in msg }
        }
        return false
    }

    private fun sanitizeChatHistory(history: List<ChatMessage>): List<Content> {
        val recent = history.takeLast(12).filter { it.content.isNotBlank() }
        val collapsed = mutableListOf<Pair<String, StringBuilder>>()
        for (msg in recent) {
            val role = if (msg.role == "assistant") "model" else "user"
            val text = msg.content.trim().take(1200)
            if (collapsed.isEmpty()) {
                if (role == "model") continue
                collapsed += role to StringBuilder(text)
            } else if (collapsed.last().first == role) {
                collapsed.last().second.append("\n").append(text)
            } else {
                collapsed += role to StringBuilder(text)
            }
        }
        if (collapsed.isNotEmpty() && collapsed.last().first == "user") {
            collapsed.removeAt(collapsed.lastIndex)
        }
        return collapsed.map { (role, sb) ->
            content(role) { text(sb.toString()) }
        }
    }

    /**
     * Punto único de ejecución de tools: todo paso del modelo pasa por el guard
     * (Sentinel) antes de tocar nada. Si la persona rechaza, se devuelve un
     * mensaje al modelo sin ejecutar la acción.
     */
    private suspend fun guardedExecute(name: String, args: Map<String, JsonElement>): String {
        val gate = guard
        if (gate != null && !gate.authorize(name, args)) {
            return gate.denialMessage
        }
        return tools.execute(name, args)
    }

    private suspend fun executeChatLoop(
        model: GenerativeModel,
        timeoutPerTurnMs: Long,
        userText: String,
        chatHistory: List<Content>,
        toolsUsed: MutableList<String>,
        onNarration: (String) -> Unit,
        onToolExecuted: (String) -> Unit,
    ): String {
        val chat = model.startChat(history = chatHistory)
        var currentPrompt: Content = content("user") { text(userText) }
        var finalAccumulated = ""
        val lastToolSummaries = mutableListOf<String>()

        for (round in 0 until MAX_TOOL_ROUNDS) {
            currentCoroutineContext().ensureActive()
            val textBuffer = StringBuilder()
            val functionCalls = mutableListOf<com.google.firebase.ai.type.FunctionCallPart>()

            withTimeout(timeoutPerTurnMs) {
                chat.sendMessageStream(currentPrompt).collect { chunk ->
                    val delta = chunk.text
                    if (!delta.isNullOrEmpty()) {
                        textBuffer.append(delta)
                    }
                    if (chunk.functionCalls.isNotEmpty()) {
                        functionCalls += chunk.functionCalls
                    }
                }
            }

            if (functionCalls.isEmpty()) {
                finalAccumulated = textBuffer.toString()
                break
            }

            val responseParts = functionCalls.map { call ->
                toolsUsed += call.name
                val narration = tools.toolNarration(call.name, call.args)
                if (narration.isNotBlank()) onNarration(narration)
                val result = runCatching { guardedExecute(call.name, call.args) }
                    .getOrElse { "La acción falló: ${it.message ?: "error inesperado"}" }
                lastToolSummaries += result.lineSequence().firstOrNull().orEmpty().take(160)
                onToolExecuted(call.name)
                FunctionResponsePart(
                    name = call.name,
                    response = buildJsonObject { put("result", result.take(5500)) },
                )
            }

            currentPrompt = content("user") {
                responseParts.forEach { part(it) }
            }
        }

        if (finalAccumulated.isBlank() && toolsUsed.isNotEmpty()) {
            val summaryNote = lastToolSummaries.filter { it.isNotBlank() }.takeLast(3).joinToString(" ")
            val safeReply = if (summaryNote.isNotBlank()) {
                "Listo, ya ejecuté eso: $summaryNote"
            } else {
                "Listo, acabo de completar la acción que me pediste."
            }
            return """{"reply":${org.json.JSONObject.quote(safeReply)},"emotion":"happy","gestures":[{"word":"listo","name":"ok","intensity":0.8}],"body":{"head":"asentir","gaze":"persona","posture":"erguida"},"feel":{"valencia":0.1,"tension":0,"energia":0.05,"vinculo":0.05},"porque":"herramienta completada"}"""
        }

        return finalAccumulated
    }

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
    ): BrainTurnResult = askRoutedModelInternal(
        route = route,
        tier = tier,
        geminiConfig = geminiConfig,
        openAiConfig = openAiConfig,
        userText = userText,
        history = history,
        moodState = moodState,
        bodyState = bodyState,
        routingPlan = null,
        onNarration = onNarration,
        onToolExecuted = onToolExecuted,
    )

    override suspend fun askRoutedModelWithPlan(
        route: com.example.capabilities.agent.ModelRouter.RouteChoice,
        routingPlan: com.example.capabilities.agent.TurnRoutingPlan,
        geminiConfig: GeminiApiConfig,
        openAiConfig: OpenAiApiConfig,
        userText: String,
        history: List<ChatMessage>,
        moodState: MoodState,
        bodyState: BodyAwarenessSnapshot,
        onNarration: (String) -> Unit,
        onToolExecuted: (String) -> Unit,
    ): BrainTurnResult = askRoutedModelInternal(
        route = route,
        tier = routingPlan.assessment.tier,
        geminiConfig = geminiConfig,
        openAiConfig = openAiConfig,
        userText = userText,
        history = history,
        moodState = moodState,
        bodyState = bodyState,
        routingPlan = routingPlan,
        onNarration = onNarration,
        onToolExecuted = onToolExecuted,
    )

    private suspend fun askRoutedModelInternal(
        route: com.example.capabilities.agent.ModelRouter.RouteChoice,
        tier: TaskComplexityTier,
        geminiConfig: GeminiApiConfig,
        openAiConfig: OpenAiApiConfig,
        userText: String,
        history: List<ChatMessage>,
        moodState: MoodState,
        bodyState: BodyAwarenessSnapshot,
        routingPlan: com.example.capabilities.agent.TurnRoutingPlan?,
        onNarration: (String) -> Unit,
        onToolExecuted: (String) -> Unit,
    ): BrainTurnResult {
        val forceTools = bodyState.forceTools
        val plan = routingPlan ?: com.example.capabilities.agent.SpecialistRouter.routeOnce(
            userText = userText,
            hasPendingNotificationOffer = bodyState.pendingNotificationOfferSummary.isNotBlank(),
            forceAllTools = forceTools,
        )
        if (route.mode == BrainMode.LOCAL) {
            return askLocalModel(
                userText = userText,
                history = history,
                moodState = moodState,
                bodyState = bodyState,
                fallbackReason = null,
                routingPlan = plan,
                onNarration = onNarration,
                onToolExecuted = onToolExecuted,
            ) ?: stubDirector(userText)
        }
        val systemPrompt = buildSystemPrompt(
            moodState = moodState,
            bodyState = bodyState,
            userText = userText,
            silentTools = true,
            routingPlan = plan,
        )
        val toolsJson = tools.openAiToolsJsonForPlan(plan, userText, forceAllTools = forceTools)
        val cleanModel = route.modelId.trim()
        val candidateTools = if (
            !forceTools && healthManager?.recordFor(route.mode, cleanModel)?.supportsTools == false
        ) {
            JSONArray()
        } else {
            toolsJson
        }
        val started = System.currentTimeMillis()
        val rawResponse: String
        val toolsUsed: List<String>
        val modelUsed: String
        val effectsList = mutableListOf<com.example.capabilities.agent.ActionEffectRecord>()

        val pool = healthManager?.keyPool
        val usedKeyIds = mutableSetOf<String>()
        var activeCredentialKey = ""
        try {
            when (route.mode) {
                BrainMode.GEMINI -> {
                    val allKeys = geminiConfig.allApiKeys()
                    val selected = pool?.selectBestCredential(BrainMode.GEMINI, allKeys)
                    val key = selected?.key ?: allKeys.firstOrNull().orEmpty()
                    if (key.isBlank()) {
                        throw IllegalStateException("Falta configurar la API Key de Gemini.")
                    }
                    selected?.let { usedKeyIds += it.keyId }
                    activeCredentialKey = key
                    val outcome = geminiClient.completeChatWithTools(
                        apiKey = key,
                        modelId = cleanModel,
                        systemPrompt = systemPrompt,
                        history = history,
                        userText = userText,
                        openAiToolsJson = candidateTools,
                        replyToolEnabled = candidateTools.length() > 0,
                        onToolsUnsupported = {
                            healthManager?.recordToolsUnsupported(BrainMode.GEMINI, cleanModel, route.providerLabel)
                        },
                        onRetryableKeyRotate = { failedKey, httpCode, errorBody ->
                            val retrySec = com.example.capabilities.models.ApiKeyPoolManager.extractRetryAfterSeconds(errorBody)
                            pool?.recordFailure(BrainMode.GEMINI, failedKey, httpCode, errorBody, retrySec)
                            val nextCred = pool?.selectBestCredential(BrainMode.GEMINI, allKeys, excludeKeyIds = usedKeyIds)
                            if (nextCred != null) {
                                usedKeyIds += nextCred.keyId
                                activeCredentialKey = nextCred.key
                                onNarration("Cuota o límite en credencial Gemini; rotando a ${nextCred.label}…")
                                nextCred.key
                            } else null
                        },
                        onToolExecuted = { name, args ->
                            val narration = tools.toolNarration(name, args)
                            if (narration.isNotBlank()) onNarration(narration)
                            val result = guardedExecute(name, args)
                            effectsList += com.example.capabilities.agent.ActionGroundingVerifier.recordEffect(name, args, result)
                            onToolExecuted(name)
                            result
                        },
                    )
                    rawResponse = outcome.rawResponse
                    toolsUsed = outcome.toolsUsed
                    modelUsed = outcome.modelUsed
                }

                BrainMode.OPENAI_COMPATIBLE -> {
                    val allKeys = openAiConfig.allApiKeys()
                    val selected = pool?.selectBestCredential(BrainMode.OPENAI_COMPATIBLE, allKeys)
                    val key = selected?.key ?: allKeys.firstOrNull().orEmpty()
                    selected?.let { usedKeyIds += it.keyId }
                    activeCredentialKey = key
                    val outcome = openAiClient.completeChatWithTools(
                        baseUrl = openAiConfig.baseUrl,
                        apiKey = key,
                        modelId = cleanModel,
                        systemPrompt = systemPrompt,
                        history = history,
                        userText = userText,
                        toolsJson = candidateTools,
                        replyToolEnabled = candidateTools.length() > 0,
                        onToolsUnsupported = {
                            healthManager?.recordToolsUnsupported(
                                mode = BrainMode.OPENAI_COMPATIBLE,
                                modelId = cleanModel,
                                provider = route.providerLabel,
                            )
                        },
                        onRetryableKeyRotate = { failedKey, httpCode, errorBody ->
                            val retrySec = com.example.capabilities.models.ApiKeyPoolManager.extractRetryAfterSeconds(errorBody)
                            pool?.recordFailure(BrainMode.OPENAI_COMPATIBLE, failedKey, httpCode, errorBody, retrySec)
                            val nextCred = pool?.selectBestCredential(BrainMode.OPENAI_COMPATIBLE, allKeys, excludeKeyIds = usedKeyIds)
                            if (nextCred != null) {
                                usedKeyIds += nextCred.keyId
                                activeCredentialKey = nextCred.key
                                onNarration("Rotando a ${nextCred.label} de ${route.providerLabel}…")
                                nextCred.key
                            } else null
                        },
                        onToolExecuted = { name, args ->
                            val narration = tools.toolNarration(name, args)
                            if (narration.isNotBlank()) onNarration(narration)
                            val result = guardedExecute(name, args)
                            effectsList += com.example.capabilities.agent.ActionGroundingVerifier.recordEffect(name, args, result)
                            onToolExecuted(name)
                            result
                        },
                    )
                    rawResponse = outcome.rawResponse
                    toolsUsed = outcome.toolsUsed
                    modelUsed = outcome.modelUsed
                }

                BrainMode.LOCAL -> return askLocalModel(
                    userText = userText,
                    history = history,
                    moodState = moodState,
                    bodyState = bodyState,
                    fallbackReason = null,
                    routingPlan = plan,
                    onNarration = onNarration,
                    onToolExecuted = onToolExecuted,
                ) ?: stubDirector(userText)
            }

            if (activeCredentialKey.isNotBlank()) {
                pool?.recordSuccess(route.mode, activeCredentialKey)
            }
            healthManager?.recordSuccess(
                mode = route.mode,
                modelId = cleanModel,
                provider = route.providerLabel,
                latencyMs = System.currentTimeMillis() - started,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val code = ModelClusterHealthManager.extractHttpCodeFromException(e)
            val msg = e.message.orEmpty()
            val retrySec = com.example.capabilities.models.ApiKeyPoolManager.extractRetryAfterSeconds(msg)
            if (activeCredentialKey.isNotBlank()) {
                pool?.recordFailure(route.mode, activeCredentialKey, code, msg, retrySec)
            }
            healthManager?.recordFailure(
                mode = route.mode,
                modelId = cleanModel,
                provider = route.providerLabel,
                httpCode = code,
                errorMessage = msg,
            )
            if (ModelClusterHealthManager.isDeprecationFailure(code, msg)) {
                when (route.mode) {
                    BrainMode.GEMINI -> {
                        val remaining = geminiConfig.availableModels.filterNot {
                            it.trim().removePrefix("models/").equals(cleanModel, ignoreCase = true)
                        }
                        val nextSelected = remaining.firstOrNull().orEmpty().ifBlank { GeminiApiConfig.FALLBACK_GEMINI_MODEL }
                        runCatching { store.saveGeminiModels(remaining, nextSelected) }
                    }

                    BrainMode.OPENAI_COMPATIBLE -> {
                        val remaining = openAiConfig.availableModels.filterNot { it.equals(cleanModel, ignoreCase = true) }
                        val nextSelected = remaining.firstOrNull { !ModelClusterHealthManager.looksLikeImageOrNonChatModel(it) }
                            ?: remaining.firstOrNull().orEmpty()
                        runCatching { store.saveOpenAiModels(remaining, nextSelected) }
                    }

                    BrainMode.LOCAL -> Unit
                }
            }
            throw e
        }

        if (rawResponse.isBlank()) {
            throw IllegalStateException("El modelo $modelUsed devolvió una respuesta vacía.")
        }

        val director = DirectorParser.parseDirector(rawResponse)
        director.body?.pose?.let { store.saveLearnedPose(it) }
        return BrainTurnResult(
            director = director,
            toolsUsed = toolsUsed,
            modelUsed = modelUsed,
            executedEffects = effectsList.toList(),
        )
    }

    override suspend fun askGemini(
        config: GeminiApiConfig,
        userText: String,
        history: List<ChatMessage>,
        moodState: MoodState,
        bodyState: BodyAwarenessSnapshot,
        onNarration: (String) -> Unit,
        onToolExecuted: (String) -> Unit,
    ): BrainTurnResult {
        val key = geminiClient.normalizeApiKey(config.apiKey)
        if (key.isBlank()) {
            throw IllegalStateException(
                "Configura tu API Key gratuita de Gemini en el panel → Modelo (o cambia a otro proveedor / Local).",
            )
        }
        val systemPrompt = buildSystemPrompt(moodState, bodyState, userText = userText, silentTools = true)
        val tierAssessment = ComplexityClassifier.classify(userText)
        val configuredPrimary = config.selectedModel.trim().removePrefix("models/")
            .ifBlank { GeminiApiConfig.DEFAULT_GEMINI_MODEL }
        val fallbackModel = GeminiApiConfig.FALLBACK_GEMINI_MODEL
        val safeFreeDefaults = listOf(
            fallbackModel,
            GeminiApiConfig.DEFAULT_GEMINI_MODEL,
            "gemini-2.0-flash-lite",
            "gemini-2.0-flash",
        )
        val catalogCandidates = config.availableModels
            .map { it.trim().removePrefix("models/") }
            .filter { it.isNotBlank() && !ModelClusterHealthManager.looksLikeImageOrNonChatModel(it) }

        val rawPool = when (tierAssessment.tier) {
            TaskComplexityTier.FAST -> listOf(fallbackModel, configuredPrimary) + safeFreeDefaults + catalogCandidates
            TaskComplexityTier.STANDARD,
            TaskComplexityTier.COMPLEX -> listOf(configuredPrimary, fallbackModel) + safeFreeDefaults + catalogCandidates
        }.map { it.trim().removePrefix("models/") }
            .filter { it.isNotBlank() }
            .distinct()

        val nowMs = System.currentTimeMillis()
        val toolsJson = tools.openAiToolsJsonForTurn(tierAssessment.tier, userText, forceAllTools = bodyState.forceTools)
        val requireTools = toolsJson.length() > 0

        val geminiCandidates = if (healthManager != null) {
            val ranked = healthManager.rankedCandidates(
                mode = BrainMode.GEMINI,
                candidates = rawPool,
                requireTools = requireTools,
                nowMs = nowMs,
            )
            val primaryRec = healthManager.recordFor(BrainMode.GEMINI, configuredPrimary)
            val keepPrimaryFirst = tierAssessment.tier != TaskComplexityTier.FAST &&
                configuredPrimary in ranked &&
                healthManager.isUsable(BrainMode.GEMINI, configuredPrimary, nowMs) &&
                primaryRec?.accessRestricted != true &&
                (!requireTools || primaryRec?.supportsTools != false)
            if (keepPrimaryFirst) {
                (listOf(configuredPrimary) + ranked.filterNot { it == configuredPrimary })
            } else {
                ranked
            }
        } else {
            rawPool
        }.ifEmpty { listOf(fallbackModel, GeminiApiConfig.DEFAULT_GEMINI_MODEL).distinct() }
            .take(6)

        var outcome: GeminiRestClient.ChatOutcome? = null
        var lastError: Exception? = null
        val effectsList = mutableListOf<com.example.capabilities.agent.ActionEffectRecord>()

        for (candidateModel in geminiCandidates) {
            val started = System.currentTimeMillis()
            val candidateTools = if (
                !bodyState.forceTools && healthManager?.recordFor(BrainMode.GEMINI, candidateModel)?.supportsTools == false
            ) {
                JSONArray()
            } else {
                toolsJson
            }
            try {
                outcome = geminiClient.completeChatWithTools(
                    apiKey = key,
                    modelId = candidateModel,
                    systemPrompt = systemPrompt,
                    history = history,
                    userText = userText,
                    openAiToolsJson = candidateTools,
                    replyToolEnabled = candidateTools.length() > 0,
                    onToolsUnsupported = {
                        healthManager?.recordToolsUnsupported(BrainMode.GEMINI, candidateModel, "Gemini")
                    },
                    onToolExecuted = { name, args ->
                        val narration = tools.toolNarration(name, args)
                        if (narration.isNotBlank()) onNarration(narration)
                        val result = guardedExecute(name, args)
                        effectsList += com.example.capabilities.agent.ActionGroundingVerifier.recordEffect(name, args, result)
                        onToolExecuted(name)
                        result
                    },
                )
                healthManager?.recordSuccess(
                    mode = BrainMode.GEMINI,
                    modelId = candidateModel,
                    provider = "Gemini",
                    latencyMs = System.currentTimeMillis() - started,
                )
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                val code = ModelClusterHealthManager.extractHttpCodeFromException(e)
                val msg = e.message.orEmpty()
                healthManager?.recordFailure(
                    mode = BrainMode.GEMINI,
                    modelId = candidateModel,
                    provider = "Gemini",
                    httpCode = code,
                    errorMessage = msg,
                )
                if (ModelClusterHealthManager.isDeprecationFailure(code, msg)) {
                    val remaining = config.availableModels.filterNot {
                        it.trim().removePrefix("models/").equals(candidateModel, ignoreCase = true)
                    }
                    val nextSelected = remaining.firstOrNull().orEmpty().ifBlank { fallbackModel }
                    runCatching { store.saveGeminiModels(remaining, nextSelected) }
                }
                if (!GeminiRestClient.isFallbackEligibleError(e)) throw e
                Log.w(TAG, "Gemini model $candidateModel failed (${tierAssessment.tier.labelEs}: $msg); trying next candidate", e)
            }
        }

        val finalOutcome = outcome ?: throw (lastError ?: IllegalStateException("No hay modelo Gemini disponible."))
        if (finalOutcome.rawResponse.isBlank()) {
            throw IllegalStateException("Me quedé en blanco un segundo, ¿me lo repites?")
        }

        val director = DirectorParser.parseDirector(finalOutcome.rawResponse)
        director.body?.pose?.let { store.saveLearnedPose(it) }
        return BrainTurnResult(
            director = director,
            toolsUsed = finalOutcome.toolsUsed,
            modelUsed = finalOutcome.modelUsed,
            executedEffects = effectsList.toList(),
        )
    }

    override suspend fun askOpenAiCompatible(
        config: OpenAiApiConfig,
        userText: String,
        history: List<ChatMessage>,
        moodState: MoodState,
        bodyState: BodyAwarenessSnapshot,
        onToolExecuted: (String) -> Unit,
    ): BrainTurnResult {
        val systemPrompt = buildSystemPrompt(moodState, bodyState, userText = userText, silentTools = true)
        val tierAssessment = ComplexityClassifier.classify(userText)
        val nowMs = System.currentTimeMillis()
        val toolsJson = tools.openAiToolsJsonForTurn(tierAssessment.tier, userText, forceAllTools = bodyState.forceTools)
        val requireTools = toolsJson.length() > 0
        val providerLabel = ModelClusterHealthManager.providerLabelFor(BrainMode.OPENAI_COMPATIBLE, config.baseUrl)

        val selectedClean = config.selectedModel.trim()
        val validPrimary = selectedClean.takeIf {
            it.isNotBlank() && !ModelClusterHealthManager.looksLikeImageOrNonChatModel(it)
        }
        val chatCatalog = config.availableModels
            .map { it.trim() }
            .filter { it.isNotBlank() && !ModelClusterHealthManager.looksLikeImageOrNonChatModel(it) }

        val rawPool = (listOfNotNull(validPrimary) + chatCatalog)
            .distinct()
            .ifEmpty {
                (listOfNotNull(selectedClean.takeIf { it.isNotBlank() }) +
                    config.availableModels.map { it.trim() }.filter { it.isNotBlank() }).distinct()
            }

        val candidateModels = if (healthManager != null && rawPool.isNotEmpty()) {
            val ranked = healthManager.rankedCandidates(
                mode = BrainMode.OPENAI_COMPATIBLE,
                candidates = rawPool,
                requireTools = requireTools,
                nowMs = nowMs,
            )
            val primaryRec = validPrimary?.let { healthManager.recordFor(BrainMode.OPENAI_COMPATIBLE, it) }
            val keepPrimaryFirst = validPrimary != null &&
                validPrimary in ranked &&
                healthManager.isUsable(BrainMode.OPENAI_COMPATIBLE, validPrimary, nowMs) &&
                primaryRec?.accessRestricted != true &&
                (!requireTools || primaryRec?.supportsTools != false)
            if (keepPrimaryFirst) {
                listOf(validPrimary!!) + ranked.filterNot { it == validPrimary }
            } else {
                ranked
            }
        } else {
            rawPool
        }.ifEmpty {
            listOfNotNull(selectedClean.takeIf { it.isNotBlank() })
        }.take(6)

        var outcome: OpenAiCompatibleClient.ChatCompletionOutcome? = null
        var lastError: Exception? = null
        val effectsList = mutableListOf<com.example.capabilities.agent.ActionEffectRecord>()

        for (modelCandidate in candidateModels) {
            val started = System.currentTimeMillis()
            val candidateTools = if (
                !bodyState.forceTools && healthManager?.recordFor(BrainMode.OPENAI_COMPATIBLE, modelCandidate)?.supportsTools == false
            ) {
                JSONArray()
            } else {
                toolsJson
            }
            try {
                outcome = openAiClient.completeChatWithTools(
                    baseUrl = config.baseUrl,
                    apiKey = config.apiKey,
                    modelId = modelCandidate,
                    systemPrompt = systemPrompt,
                    history = history,
                    userText = userText,
                    toolsJson = candidateTools,
                    replyToolEnabled = candidateTools.length() > 0,
                    onToolsUnsupported = {
                        healthManager?.recordToolsUnsupported(
                            mode = BrainMode.OPENAI_COMPATIBLE,
                            modelId = modelCandidate,
                            provider = providerLabel,
                        )
                    },
                    onToolExecuted = { name, args ->
                        val result = guardedExecute(name, args)
                        effectsList += com.example.capabilities.agent.ActionGroundingVerifier.recordEffect(name, args, result)
                        onToolExecuted(name)
                        result
                    },
                )
                healthManager?.recordSuccess(
                    mode = BrainMode.OPENAI_COMPATIBLE,
                    modelId = modelCandidate,
                    provider = providerLabel,
                    latencyMs = System.currentTimeMillis() - started,
                )
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                val code = ModelClusterHealthManager.extractHttpCodeFromException(e)
                val msg = e.message.orEmpty()
                healthManager?.recordFailure(
                    mode = BrainMode.OPENAI_COMPATIBLE,
                    modelId = modelCandidate,
                    provider = providerLabel,
                    httpCode = code,
                    errorMessage = msg,
                )
                val deprecated = ModelClusterHealthManager.isDeprecationFailure(code, msg)
                val transient = ModelClusterHealthManager.isTransientFailure(code, msg)
                val tierBlocked = ModelClusterHealthManager.isPlanOrTierRestriction(code, msg)
                val fallbackEligible = GeminiRestClient.isFallbackEligibleError(e)
                if (deprecated) {
                    val remaining = config.availableModels.filterNot { it.equals(modelCandidate, ignoreCase = true) }
                    val nextSelected = remaining.firstOrNull { !ModelClusterHealthManager.looksLikeImageOrNonChatModel(it) }
                        ?: remaining.firstOrNull().orEmpty()
                    runCatching { store.saveOpenAiModels(remaining, nextSelected) }
                }
                if (!deprecated && !transient && !tierBlocked && !fallbackEligible) throw e
                Log.w(TAG, "OpenAI-compatible model $modelCandidate failed ($msg); trying fallback", e)
            }
        }

        val finalOutcome = outcome ?: throw (lastError ?: IllegalStateException("No hay modelo seleccionado."))
        if (finalOutcome.rawResponse.isBlank()) {
            throw IllegalStateException("El modelo ${finalOutcome.modelUsed} no devolvió respuesta.")
        }
        val director = DirectorParser.parseDirector(finalOutcome.rawResponse)
        director.body?.pose?.let { store.saveLearnedPose(it) }
        return BrainTurnResult(
            director = director,
            toolsUsed = finalOutcome.toolsUsed,
            modelUsed = finalOutcome.modelUsed,
            executedEffects = effectsList.toList(),
        )
    }

    /**
     * Genera una respuesta real en el dispositivo mediante **LiteRT-LM** (.litertlm).
     * Devuelve `null` si no hay modelo instalado/disponible o si falla la inferencia local.
     */
    suspend fun askLocalModel(
        userText: String,
        history: List<ChatMessage>,
        moodState: MoodState,
        bodyState: BodyAwarenessSnapshot,
        fallbackReason: String? = null,
        routingPlan: com.example.capabilities.agent.TurnRoutingPlan? = null,
        onNarration: (String) -> Unit = {},
        onToolExecuted: (String) -> Unit = {},
    ): BrainTurnResult? {
        val engine = localLlmEngine ?: return null
        if (!engine.hasInstalledModel()) return null
        if (fallbackReason != null && !engine.canServeAutoFallback()) return null

        val label = engine.activeModelLabel()
        if (fallbackReason != null) {
            onNarration("Sin red o cuota agotada; respondiendo en local con $label…")
        } else if (!engine.state.value.isReady) {
            onNarration("Cargando modelo local $label en el teléfono…")
        }

        val cleanUser = userText.trim()
        val sanitizedHistory = com.example.capabilities.local.LocalLlmPromptGuard.sanitizeHistory(
            history = history,
            currentUserText = cleanUser,
            maxMessages = 4,
        )
        val lastAssistantReply = sanitizedHistory
            .lastOrNull { !it.role.equals("user", ignoreCase = true) }
            ?.content
            .orEmpty()

        val activeNotifs = NotificationBridgeRepository.notifications.value
        val activeSenders = activeNotifs.flatMap { listOf(it.displayOrigin, it.appName) }
        val plan = routingPlan ?: com.example.capabilities.agent.SpecialistRouter.routeOnce(
            userText = cleanUser,
            activeSenders = activeSenders,
            hasPendingNotificationOffer = bodyState.pendingNotificationOfferSummary.isNotBlank(),
            forceAllTools = bodyState.forceTools,
        )
        val needsTools = com.example.capabilities.local.LocalToolBridge.requiresActionExecution(
            userText = cleanUser,
            plan = plan,
            activeSenders = activeSenders,
        )
        val scopedAllowed = if (bodyState.forceTools || plan.scopedToolNames.isEmpty()) {
            com.example.domain.MurToolSchemas.allToolNames()
        } else {
            (plan.scopedToolNames + com.example.domain.MurTools.fastToolSubsetNames(cleanUser))
        }
        val toolBlock = if (needsTools) {
            com.example.capabilities.local.LocalToolBridge.buildCompactToolPromptBlock(
                plan = plan,
                userText = cleanUser,
                allowedNames = scopedAllowed,
            )
        } else {
            ""
        }

        val systemPrompt = buildString {
            append("Eres MUR, asistente personal cálido, resolutivo y directo en modo local. ")
            append("NUNCA te limites a repetir la intención del usuario ('quieres que...', 'tu intención es...'): responde directamente o ejecuta la acción. ")
            append("No ofrezcas leer notificaciones ni preguntes '¿quieres que lea a viva voz?' salvo que hablen de una notificación. ")
            append("No inventes éxito ni datos externos; usa únicamente lo observado. ")
            append("Estado de ánimo: ${moodState.emocion}.")
            if (toolBlock.isNotBlank()) {
                append("\n\n")
                append(toolBlock)
            }
        }

        val recentContext = sanitizedHistory.joinToString("\n") { msg ->
            val who = if (msg.role.equals("user", ignoreCase = true)) "Usuario" else "MUR"
            "$who: ${msg.content.take(160)}"
        }
        val promptWithContext = buildString {
            if (recentContext.isNotBlank()) {
                appendLine("Historial breve:")
                appendLine(recentContext)
                appendLine()
            }
            if (fallbackReason != null) {
                appendLine("Nota: estás operando en local ($fallbackReason).")
            }
            append("Usuario: ").append(cleanUser)
        }

        // freshConversation = true mantiene el Engine caliente en RAM pero reinicia la Conversation
        // en cada turno para impedir duplicación del historial / colapso en el KV cache de Qwen3 0.6B.
        val firstRaw = engine.generate(
            prompt = promptWithContext,
            systemPrompt = systemPrompt,
            freshConversation = true,
        ).getOrNull()?.trim().orEmpty()

        val toolsUsedList = mutableListOf<String>()
        val effectsList = mutableListOf<com.example.capabilities.agent.ActionEffectRecord>()

        var parsedCalls = com.example.capabilities.local.LocalToolBridge.parseToolCalls(firstRaw, scopedAllowed)

        // Si el modelo local pequeño no emitió llamada (solo devolvió intención/charla), resolvemos deterministamente.
        if (parsedCalls.isEmpty() && needsTools) {
            com.example.capabilities.local.LocalToolBridge.resolveDeterministicTool(
                userText = cleanUser,
                plan = plan,
                activeSenders = activeSenders,
            )?.let { deterministicCall ->
                parsedCalls = listOf(deterministicCall)
            }
        }

        var rounds = 0
        var latestObservation = ""
        while (parsedCalls.isNotEmpty() && rounds < 2) {
            rounds++
            val roundOutputs = mutableListOf<String>()
            for (call in parsedCalls.take(2)) {
                val narration = tools.toolNarration(call.toolName, call.args)
                if (narration.isNotBlank()) onNarration(narration)
                val out = runCatching { guardedExecute(call.toolName, call.args) }
                    .getOrElse { "La acción falló: ${it.message ?: "error inesperado"}" }
                effectsList += com.example.capabilities.agent.ActionGroundingVerifier.recordEffect(
                    toolName = call.toolName,
                    args = call.args,
                    rawResult = out,
                )
                toolsUsedList += call.toolName
                onToolExecuted(call.toolName)
                roundOutputs += "[${call.toolName}] ${out.take(700)}"
            }
            latestObservation = roundOutputs.joinToString("\n")
            parsedCalls = emptyList()
        }

        val replyText = if (effectsList.isNotEmpty()) {
            // Sintetiza la respuesta final usando el resultado real ejecutado.
            val summarySystem = "Eres MUR. Resume el resultado real de la herramienta en 1 a 2 frases naturales en español. " +
                "Si la herramienta falló, di exactamente qué falló sin inventar éxito."
            val summaryPrompt = buildString {
                appendLine("Pedido: $cleanUser")
                appendLine("[RESULTADO_REAL]")
                appendLine(latestObservation.take(900))
                append("Responde directo al usuario con ese resultado:")
            }
            val llmSummary = engine.generate(
                prompt = summaryPrompt,
                systemPrompt = summarySystem,
                freshConversation = true,
            ).getOrNull()?.trim().orEmpty()

            val anyFailed = effectsList.any { !it.succeeded }
            val allSucceeded = effectsList.all { it.succeeded }
            val verdict = com.example.capabilities.agent.ActionGroundingVerifier.verifyTurn(
                inputText = cleanUser,
                replyText = llmSummary,
                executedEffects = effectsList,
                toolsUsed = toolsUsedList,
            )
            val normSummary = com.example.capabilities.local.LocalLlmPromptGuard.normalize(llmSummary)
            val invalidSummary = llmSummary.isBlank() ||
                com.example.capabilities.local.LocalLlmPromptGuard.isPoisonedOrLoopedReply(
                    reply = llmSummary,
                    userText = cleanUser,
                    lastAssistantReply = lastAssistantReply,
                ) ||
                com.example.capabilities.local.LocalLlmPromptGuard.isIntentEchoReply(llmSummary, cleanUser) ||
                "accion:" in normSummary ||
                verdict is com.example.capabilities.agent.GroundingVerdict.NeedsReflexion ||
                (anyFailed && allSucceeded.not() && listOf("listo", "ya esta", "ya quedo", "completado").any { it in normSummary } &&
                    listOf("error", "fall", "no pude", "sin ").none { it in normSummary })

            if (invalidSummary) {
                com.example.capabilities.local.LocalToolBridge.formatGroundedSummary(effectsList)
            } else {
                llmSummary
            }
        } else {
            val badFirst = firstRaw.isBlank() ||
                com.example.capabilities.local.LocalLlmPromptGuard.isPoisonedOrLoopedReply(
                    reply = firstRaw,
                    userText = cleanUser,
                    lastAssistantReply = lastAssistantReply,
                ) ||
                com.example.capabilities.local.LocalLlmPromptGuard.isIntentEchoReply(firstRaw, cleanUser)

            if (badFirst) {
                val cleanPrompt = buildString {
                    if (fallbackReason != null) {
                        appendLine("Nota: estás en modo local.")
                    }
                    append("Responde directo (sin repetir lo que el usuario pide) a: ").append(cleanUser)
                }
                val retryRaw = engine.generate(
                    prompt = cleanPrompt,
                    systemPrompt = systemPrompt,
                    freshConversation = true,
                ).getOrNull()?.trim().orEmpty()
                if (retryRaw.isBlank() ||
                    com.example.capabilities.local.LocalLlmPromptGuard.isPoisonedOrLoopedReply(
                        reply = retryRaw,
                        userText = cleanUser,
                        lastAssistantReply = lastAssistantReply,
                    ) ||
                    com.example.capabilities.local.LocalLlmPromptGuard.isIntentEchoReply(retryRaw, cleanUser)
                ) {
                    return null
                }
                retryRaw
            } else {
                firstRaw
            }
        }

        val lower = replyText.lowercase()
        val inferredEmotion = when {
            effectsList.any { !it.succeeded } -> Emotion.NEUTRAL
            effectsList.isNotEmpty() || listOf("genial", "excelente", "alegra", "gusto", "claro", "¡hola", "hola").any { it in lower } -> Emotion.HAPPY
            listOf("lo siento", "perdón", "no puedo", "sin conexión", "cuota").any { it in lower } -> Emotion.NEUTRAL
            else -> Emotion.NEUTRAL
        }
        val backend = engine.state.value.backendUsed.ifBlank { "CPU" }
        val porqueNote = if (fallbackReason != null) {
            "Respaldo local LiteRT-LM ($backend) por: ${fallbackReason.take(100)}"
        } else {
            "Generado en el dispositivo con LiteRT-LM ($backend)"
        }

        return BrainTurnResult(
            director = DirectorOutput(
                reply = replyText,
                emotion = inferredEmotion,
                gestures = listOf(GestureSpec(word = replyText.substringBefore(' ').ifBlank { "ok" }, name = "ok", intensity = 0.65f)),
                body = null,
                feel = FeelDelta(),
                intensity = null,
                porque = porqueNote,
                skill = "",
            ),
            toolsUsed = toolsUsedList.distinct(),
            modelUsed = "LiteRT-LM · $label · $backend",
            executedEffects = effectsList.toList(),
        )
    }

    override fun stubDirector(input: String): BrainTurnResult {
        val norm = Normalizer.normalize(input.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("[\\u0300-\\u036f]"), "")

        val (reply, emotion, gestures) = when {
            Regex("\\b(hola|buenas|hey|holi)\\b").containsMatchIn(norm) -> Triple(
                "Hola, qué bueno verte por aquí. Te escucho perfecto en la llamada, ¿cómo va tu día?",
                Emotion.HAPPY,
                listOf(GestureSpec(word = "hola", name = "handup", intensity = 0.9f)),
            )
            Regex("(quien eres|como te llamas|tu nombre|eres humana|eres ia|eres una ia)").containsMatchIn(norm) -> Triple(
                "Soy MUR, y aquí estoy frente a la cámara contigo. Me gusta conversar sin tantas etiquetas y hacer cosas juntos.",
                Emotion.LOVE,
                listOf(GestureSpec(word = "soy", name = "mano_corazon", intensity = 0.8f)),
            )
            Regex("(que puedes|que sabes hacer|para que sirves)").containsMatchIn(norm) -> Triple(
                "Puedo conversar contigo en esta videollamada, buscar cosas en internet, abrir páginas en el navegador y organizar tus tareas.",
                Emotion.NEUTRAL,
                listOf(GestureSpec(word = "puedo", name = "side", intensity = 0.75f)),
            )
            Regex("(como estas|como te sientes)").containsMatchIn(norm) -> Triple(
                "Estoy tranquila y con buena energía, atenta a ti en la pantalla.",
                Emotion.HAPPY,
                listOf(GestureSpec(word = "estoy", name = "ok", intensity = 0.75f)),
            )
            Regex("(gracias|adios|chao|hasta luego)").containsMatchIn(norm) -> Triple(
                "Un gusto hablar contigo. Aquí sigo cuando quieras retomar la llamada.",
                Emotion.HAPPY,
                listOf(GestureSpec(word = "gracias", name = "namaste", intensity = 0.85f)),
            )
            else -> Triple(
                "Te escucho, pero ahora mismo estoy sin internet para buscar o navegar. Pásame al modo en línea cuando quieras que actúe.",
                Emotion.NEUTRAL,
                listOf(GestureSpec(word = "escucho", name = "ok", intensity = 0.7f)),
            )
        }

        return BrainTurnResult(
            director = DirectorOutput(
                reply = reply,
                emotion = emotion,
                gestures = gestures,
                body = null,
                feel = FeelDelta(),
                intensity = null,
                porque = "",
                skill = "",
            ),
            toolsUsed = emptyList(),
            modelUsed = "local-stub",
        )
    }
}
