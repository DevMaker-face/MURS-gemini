package com.example.capabilities.agent

import com.example.capabilities.models.ModelClusterHealthManager
import com.example.capabilities.models.ModelHealthRecord
import com.example.capabilities.models.ModelHealthStatus
import com.example.capabilities.models.RegisteredModel
import com.example.data.MurUserPrefs
import com.example.domain.BrainMode
import com.example.domain.GeminiApiConfig
import kotlinx.serialization.Serializable
import org.json.JSONArray
import java.net.URI

/**
 * Especialización de un sub-agente que MUR ejecuta en segundo plano sobre su PC.
 */
@Serializable
enum class SubAgentRole(val id: String, val labelEs: String) {
    RESEARCHER("researcher", "Investigación"),
    CODER("coder", "Programación PC"),
    WRITER("writer", "Redacción Docs"),
    MESSAGING("messaging", "Mensajería"),
    MEDIA("media", "Navegador y medios"),
    PRESENTER("presenter", "Presentaciones"),
    SWARM("swarm", "Enjambre y red"),
    SYSTEM("system", "Dispositivo y ajustes"),
    GENERAL("general", "Asistente PC");

    companion object {
        fun fromId(raw: String): SubAgentRole = when (raw.trim().lowercase()) {
            "researcher", "investigador", "investigacion", "research" -> RESEARCHER
            "coder", "programador", "programacion", "code", "dev" -> CODER
            "writer", "redactor", "redaccion", "doc", "docs" -> WRITER
            "messaging", "mensajeria", "notificaciones", "whatsapp", "correo", "email" -> MESSAGING
            "media", "multimedia", "video", "youtube", "browser", "navegador" -> MEDIA
            "presenter", "presentacion", "presentaciones", "slides", "diapositivas" -> PRESENTER
            "swarm", "enjambre", "red", "networking", "peers" -> SWARM
            "system", "sistema", "dispositivo", "ajustes", "device", "avatar", "pose" -> SYSTEM
            else -> GENERAL
        }
    }
}

@Serializable
enum class SubAgentStatus(val id: String, val labelEs: String) {
    QUEUED("queued", "En cola"),
    RUNNING("running", "En marcha"),
    WAITING_FOR_REPLY("waiting_for_reply", "Esperando respuesta"),
    VERIFYING("verifying", "Verificando"),
    RETRYING("retrying", "Reintentando"),
    COMPLETED("completed", "Completado"),
    FAILED("failed", "Error"),
    CANCELLED("cancelled", "Cancelado");

    val isLive: Boolean
        get() = this == QUEUED || this == RUNNING || this == WAITING_FOR_REPLY || this == VERIFYING || this == RETRYING
}

/**
 * Reporte estructurado obligatorio que emite un agente al cerrar una entrega.
 */
@Serializable
data class AgentReport(
    val agentId: String,
    val missionId: String,
    val summary: String,
    val verifiedOk: Boolean,
    val evidence: List<String> = emptyList(),
    val artifacts: List<String> = emptyList(),
    val blockers: List<String> = emptyList(),
    val createdAtMs: Long = System.currentTimeMillis(),
)

/**
 * Sesión persistente con checkpoints de un sub-agente trabajando en la PC de MUR.
 */
@Serializable
data class SubAgentSession(
    val id: String,
    val role: SubAgentRole,
    val goal: String,
    val status: SubAgentStatus = SubAgentStatus.RUNNING,
    val modelUsed: String = "",
    val providerUsed: String = "",
    val routeReason: String = "",
    val clusterId: String? = null,
    val currentStep: String = "Iniciando en la PC…",
    val steps: List<String> = emptyList(),
    val toolsUsed: List<String> = emptyList(),
    val resultSummary: String = "",
    val errorMessage: String = "",
    val taskId: String? = null,
    val startedAtMs: Long = System.currentTimeMillis(),
    val finishedAtMs: Long? = null,
    // --- Durabilidad, verificación y comunicación (Swarm / Harness) ---
    val complexityTier: TaskComplexityTier = TaskComplexityTier.STANDARD,
    val acceptanceCriteria: String = "",
    val acceptanceCheckpoints: List<String> = emptyList(),
    val completedCheckpoints: List<String> = emptyList(),
    val attemptCount: Int = 1,
    val maxAttempts: Int = 3,
    val hopCount: Int = 0,
    val maxHops: Int = 12,
    val waitingForMessageFrom: String? = null,
    val checkpointNote: String = "",
    val artifacts: List<String> = emptyList(),
    val resumedCount: Int = 0,
    val lastReport: AgentReport? = null,
    val peerAgentIds: List<String> = emptyList(),
    val evaluatedByMur: Boolean = false,
    val planJson: String = "",
    val blockerReason: String = "",
    val verified: Boolean = false,
)

/**
 * Enrutador inteligente del clúster heterogéneo (Gemini + NVIDIA/OpenAI-compatible)
 * sin asumir un proveedor fijo como "respaldo":
 * - Evalúa cada turno o sub-tarea por nivel de complejidad ([TaskComplexityTier]: FAST T0, STANDARD T1, COMPLEX T2).
 * - Puntúa a todos los modelos sanos de todos los proveedores configurados como pares iguales
 *   según aptitud al nivel, salud real, latencia medida y soporte de herramientas.
 * - Excluye modelos `DEPRECATED` o en `COOLDOWN` / restringidos por plan y diversifica los
 *   siguientes candidatos entre proveedores distintos para reintento resiliente.
 */
object ModelRouter {

    data class RouteChoice(
        val mode: BrainMode,
        val modelId: String,
        val providerLabel: String,
        val reason: String,
        val score: Int = 0,
    )

    private val SUB_AGENT_ALLOWED_TOOLS = setOf(
        "web_search",
        "web_fetch",
        "system_info",
        "tasks_create",
        "tasks_list",
        "tasks_update",
        "memory_write",
        "memory_read",
        "memory_doc",
        "run_skill",
        "list_programs",
        "run_program",
        "pc_file",
        "pc_run",
        "pc_doc",
        "pc_machines",
        "pc_ssh",
        "pc_install",
        "model_catalog",
        "model_delegate",
        "agent_send",
        "agent_report",
        "agent_mailbox",
    )

    private val CODER_NAME_HINTS = listOf("coder", "deepseek", "qwen", "codestral", "claude", "r1", "dev")
    private val FAST_TEXT_HINTS = listOf("flash-lite", "flash", "mini", "lite", "8b", "small", "nano", "haiku")

    /**
     * Enruta un turno conversacional completo de MUR por complejidad (T0/T1/T2) entre todos
     * los proveedores configurados (Gemini + OpenAI/NVIDIA/locales) como pares equivalentes.
     */
    fun routeTurnCandidates(
        userText: String,
        preferredMode: BrainMode,
        geminiConfig: com.example.domain.GeminiApiConfig,
        openAiConfig: com.example.domain.OpenAiApiConfig,
        registeredModels: List<RegisteredModel> = emptyList(),
        healthMap: Map<String, ModelHealthRecord> = emptyMap(),
        requireTools: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        precomputedAssessment: ComplexityAssessment? = null,
    ): List<RouteChoice> {
        if (preferredMode == BrainMode.LOCAL) return emptyList()

        val assessment = precomputedAssessment ?: ComplexityClassifier.classify(userText)
        val tier = assessment.tier
        val hasGemini = geminiConfig.allApiKeys().isNotEmpty()
        val normalizedBase = normalizeBaseUrl(openAiConfig.baseUrl)
        val isLocal = isLocalBaseUrl(normalizedBase)
        val hasOpenAi = normalizedBase.isNotBlank() &&
            (openAiConfig.allApiKeys().isNotEmpty() || isLocal) &&
            (openAiConfig.selectedModel.isNotBlank() ||
                openAiConfig.availableModels.any { it.isNotBlank() && !looksNonChat(it) } ||
                registeredModels.any { normalizedBase == normalizeBaseUrl(it.baseUrl) })

        if (!hasGemini && !hasOpenAi) return emptyList()

        val scored = mutableListOf<ScoredRoute>()

        if (hasGemini) {
            val selected = geminiConfig.selectedModel.trim().removePrefix("models/")
            val defaults = listOf(
                GeminiApiConfig.FALLBACK_GEMINI_MODEL,
                GeminiApiConfig.DEFAULT_GEMINI_MODEL,
                "gemini-2.0-flash-lite",
                "gemini-2.0-flash",
            )
            val pool = buildList {
                if (selected.isNotBlank() && !looksNonChat(selected)) add(selected)
                addAll(
                    geminiConfig.availableModels
                        .map { it.trim().removePrefix("models/") }
                        .filter { it.isNotBlank() && !looksNonChat(it) },
                )
                addAll(defaults)
            }.distinct()

            for (modelId in pool) {
                val rec = healthMap[ModelClusterHealthManager.keyFor(BrainMode.GEMINI, modelId)]
                if (rec != null && rec.status == ModelHealthStatus.DEPRECATED) continue
                val inCooldown = rec != null && rec.status == ModelHealthStatus.COOLDOWN && nowMs < rec.cooldownUntilMs
                val lower = modelId.lowercase()

                val baseHealth = when {
                    inCooldown -> -200
                    rec?.accessRestricted == true -> -120
                    else -> healthPriority(rec)
                }
                val toolScore = when {
                    !requireTools -> 0
                    rec?.supportsTools == false -> -45
                    else -> 8
                }
                val tierScore = when (tier) {
                    TaskComplexityTier.FAST -> when {
                        "flash-lite" in lower && "-exp" !in lower && "preview" !in lower -> 42
                        "flash" in lower && "-exp" !in lower && "preview" !in lower -> 34
                        "flash" in lower -> 20
                        "pro" in lower -> -30 // Protege cuota de modelos de alta capacidad en tareas rápidas
                        else -> 8
                    }
                    TaskComplexityTier.STANDARD -> when {
                        "flash" in lower && "-exp" !in lower && "preview" !in lower -> 32
                        "pro" in lower && "-exp" !in lower && "preview" !in lower -> 26
                        "flash" in lower -> 20
                        else -> 10
                    }
                    TaskComplexityTier.COMPLEX -> when {
                        "pro" in lower && "-exp" !in lower && "preview" !in lower -> 38
                        "pro" in lower -> 28
                        "flash" in lower && "lite" !in lower -> 24
                        "lite" in lower -> 10
                        else -> 14
                    }
                }
                val selectionHint = if (preferredMode == BrainMode.GEMINI && modelId == selected && !inCooldown && rec?.accessRestricted != true) 6 else 0
                val latencyBonus = rec?.latencyMs?.takeIf { it > 0L }?.let { ((5_000L - it).coerceAtLeast(0L) / 500L).toInt() } ?: 0
                val total = baseHealth * 100 + tierScore + toolScore + selectionHint + latencyBonus
                val reason = buildString {
                    append("Router Gemini ($modelId) · ${tier.labelEs}")
                    if (rec?.status == ModelHealthStatus.HEALTHY && rec.latencyMs > 0L) append(" · ${rec.latencyMs}ms")
                }
                scored += ScoredRoute(
                    score = total,
                    choice = RouteChoice(
                        mode = BrainMode.GEMINI,
                        modelId = modelId,
                        providerLabel = "Gemini",
                        reason = reason,
                        score = total,
                    ),
                )
            }
        }

        if (hasOpenAi) {
            val providerLabel = ModelClusterHealthManager.providerLabelFor(BrainMode.OPENAI_COMPATIBLE, normalizedBase)
            val selected = openAiConfig.selectedModel.trim()
            val regForProvider = registeredModels.filter {
                normalizedBase.isBlank() || normalizeBaseUrl(it.baseUrl) == normalizedBase
            }.associateBy { it.model.lowercase() }

            val pool = buildList {
                if (selected.isNotBlank() && !looksNonChat(selected)) add(selected)
                regForProvider.values
                    .filterNot { (it.capabilities.image && !it.capabilities.coding && !it.capabilities.text) || looksNonChat(it.model) }
                    .forEach { add(it.model) }
                openAiConfig.availableModels
                    .map { it.trim() }
                    .filter { it.isNotBlank() && !looksNonChat(it) }
                    .forEach(::add)
            }.distinct()

            for (modelId in pool) {
                val rec = healthMap[ModelClusterHealthManager.keyFor(BrainMode.OPENAI_COMPATIBLE, modelId)]
                if (rec != null && rec.status == ModelHealthStatus.DEPRECATED) continue
                val inCooldown = rec != null && rec.status == ModelHealthStatus.COOLDOWN && nowMs < rec.cooldownUntilMs
                val lower = modelId.lowercase()
                val reg = regForProvider[modelId.lowercase()]

                val baseHealth = when {
                    inCooldown -> -200
                    rec?.accessRestricted == true -> -120
                    else -> healthPriority(rec)
                }
                val toolScore = when {
                    !requireTools -> 0
                    rec?.supportsTools == false -> -45
                    else -> 8
                }
                val tierScore = when (tier) {
                    TaskComplexityTier.FAST -> when {
                        FAST_TEXT_HINTS.any { it in lower } -> 34
                        "llama-3.1" in lower || "llama-3.2" in lower || "mistral" in lower -> 26
                        "instruct" in lower || "chat" in lower -> 18
                        else -> 12
                    }
                    TaskComplexityTier.STANDARD -> when {
                        "llama-3.3-70b" in lower || "llama-3.1-70b" in lower -> 34
                        "qwen2.5" in lower || "qwen-2.5" in lower || "qwen3" in lower -> 32
                        "instruct" in lower || "chat" in lower -> 24
                        else -> 14
                    }
                    TaskComplexityTier.COMPLEX -> {
                        val codingBoost = reg?.takeIf { it.classified }?.capabilities?.codingScore ?: 0
                        when {
                            codingBoost >= 7 || "coder" in lower || "deepseek-r1" in lower || "405b" in lower -> 40
                            "70b" in lower || "235b" in lower || "qwen" in lower || "deepseek" in lower -> 34
                            "instruct" in lower -> 22
                            else -> 14
                        }
                    }
                }
                val selectionHint = if (preferredMode == BrainMode.OPENAI_COMPATIBLE && modelId == selected && !inCooldown && rec?.accessRestricted != true) 6 else 0
                val latencyBonus = rec?.latencyMs?.takeIf { it > 0L }?.let { ((5_000L - it).coerceAtLeast(0L) / 500L).toInt() } ?: 0
                val total = baseHealth * 100 + tierScore + toolScore + selectionHint + latencyBonus
                val reason = buildString {
                    append("Router $providerLabel ($modelId) · ${tier.labelEs}")
                    if (rec?.status == ModelHealthStatus.HEALTHY && rec.latencyMs > 0L) append(" · ${rec.latencyMs}ms")
                }
                scored += ScoredRoute(
                    score = total,
                    choice = RouteChoice(
                        mode = BrainMode.OPENAI_COMPATIBLE,
                        modelId = modelId,
                        providerLabel = providerLabel,
                        reason = reason,
                        score = total,
                    ),
                )
            }
        }

        val sorted = scored.sortedByDescending { it.score }.map { it.choice }.distinctBy { it.mode to it.modelId.lowercase() }
        return interleaveProvidersForResilience(sorted).take(8)
    }

    fun selectForSubAgent(
        role: SubAgentRole,
        prefs: MurUserPrefs,
        registeredModels: List<RegisteredModel>,
        healthMap: Map<String, ModelHealthRecord> = emptyMap(),
        preferredMode: BrainMode? = null,
        nowMs: Long = System.currentTimeMillis(),
        tier: TaskComplexityTier? = null,
    ): RouteChoice {
        val candidates = selectCandidateRoutes(
            role = role,
            prefs = prefs,
            registeredModels = registeredModels,
            healthMap = healthMap,
            preferredMode = preferredMode,
            nowMs = nowMs,
            tier = tier,
        )
        return candidates.firstOrNull() ?: RouteChoice(
            mode = BrainMode.LOCAL,
            modelId = "local",
            providerLabel = "Local",
            reason = "Sin proveedores configurados en línea",
        )
    }

    /**
     * Genera la cadena ordenada de candidatos entre todos los proveedores configurados como pares,
     * filtrando modelos obsoletos (`DEPRECATED`) o en pausa temporal (`COOLDOWN`).
     */
    fun selectCandidateRoutes(
        role: SubAgentRole,
        prefs: MurUserPrefs,
        registeredModels: List<RegisteredModel>,
        healthMap: Map<String, ModelHealthRecord> = emptyMap(),
        preferredMode: BrainMode? = null,
        nowMs: Long = System.currentTimeMillis(),
        tier: TaskComplexityTier? = null,
    ): List<RouteChoice> {
        val hasGemini = prefs.geminiConfig.allApiKeys().isNotEmpty()
        val normalizedBase = normalizeBaseUrl(prefs.openAiConfig.baseUrl)
        val hasOpenAi = normalizedBase.isNotBlank() &&
            (prefs.openAiConfig.allApiKeys().isNotEmpty() || isLocalBaseUrl(normalizedBase)) &&
            (prefs.openAiConfig.selectedModel.isNotBlank() ||
                prefs.openAiConfig.availableModels.isNotEmpty() ||
                registeredModels.any { normalizedBase == normalizeBaseUrl(it.baseUrl) })

        if (!hasGemini && !hasOpenAi) return emptyList()

        val geminiRoutes = if (hasGemini) {
            buildGeminiCandidates(role, prefs, healthMap, nowMs, tier, preferredMode)
        } else emptyList()

        val openAiRoutes = if (hasOpenAi) {
            buildOpenAiCandidates(role, prefs, registeredModels, normalizedBase, healthMap, nowMs, tier, preferredMode)
        } else emptyList()

        val merged = (geminiRoutes + openAiRoutes)
            .sortedByDescending { it.score }
            .distinctBy { it.mode to it.modelId.lowercase() }

        return interleaveProvidersForResilience(merged)
    }

    /**
     * Mantiene al mejor candidato global en #1, pero evita apilar 5 modelos del mismo proveedor
     * delante del mejor modelo del proveedor par en los reintentos (#2..#8).
     */
    private fun interleaveProvidersForResilience(ordered: List<RouteChoice>): List<RouteChoice> {
        if (ordered.size <= 1) return ordered
        val byMode = ordered.groupBy { it.mode }
        if (byMode.size <= 1) return ordered

        val winner = ordered.first()
        val queues = LinkedHashMap<BrainMode, ArrayDeque<RouteChoice>>()
        ordered.forEach { r ->
            queues.getOrPut(r.mode) { ArrayDeque() }.addLast(r)
        }
        queues[winner.mode]?.removeFirstOrNull()

        val out = mutableListOf(winner)
        var lastMode = winner.mode
        while (queues.values.any { it.isNotEmpty() }) {
            val nextMode = queues.entries
                .filter { it.value.isNotEmpty() && it.key != lastMode }
                .maxByOrNull { it.value.first().score }
                ?.key
                ?: queues.entries.first { it.value.isNotEmpty() }.key
            val picked = queues[nextMode]?.removeFirstOrNull() ?: continue
            out += picked
            lastMode = picked.mode
        }
        return out
    }

    private fun buildGeminiCandidates(
        role: SubAgentRole,
        prefs: MurUserPrefs,
        healthMap: Map<String, ModelHealthRecord>,
        nowMs: Long,
        tier: TaskComplexityTier? = null,
        preferredMode: BrainMode? = null,
    ): List<RouteChoice> {
        val selected = prefs.geminiConfig.selectedModel.trim().removePrefix("models/")
            .ifBlank { GeminiApiConfig.DEFAULT_GEMINI_MODEL }
        val pool = buildList {
            if (role == SubAgentRole.CODER || selected.isNotBlank()) add(selected)
            addAll(prefs.geminiConfig.availableModels.map { it.trim().removePrefix("models/") })
            add(GeminiApiConfig.DEFAULT_GEMINI_MODEL)
            add(GeminiApiConfig.FALLBACK_GEMINI_MODEL)
        }.filter { it.isNotBlank() && !looksNonChat(it) }.distinct()

        return pool.mapNotNull { modelId ->
            val rec = healthMap[ModelClusterHealthManager.keyFor(BrainMode.GEMINI, modelId)]
            if (rec != null && !isRecordAvailable(rec, nowMs)) return@mapNotNull null
            val lower = modelId.lowercase()
            val healthScore = if (rec?.accessRestricted == true) -1 else healthPriority(rec)
            val roleScore = when (role) {
                SubAgentRole.CODER -> if (modelId == selected) 20 else if ("pro" in lower) 15 else 10
                SubAgentRole.MESSAGING, SubAgentRole.MEDIA, SubAgentRole.SYSTEM ->
                    if ("flash-lite" in lower) 28 else if ("flash" in lower) 24 else 10
                SubAgentRole.RESEARCHER, SubAgentRole.SWARM, SubAgentRole.GENERAL ->
                    if ("flash" in lower) 25 else if (modelId == selected) 15 else 10
                SubAgentRole.WRITER, SubAgentRole.PRESENTER -> if (modelId == selected) 20 else 12
            }
            val tierBonus = when (tier) {
                TaskComplexityTier.FAST -> when {
                    "lite" in lower -> 22
                    "flash" in lower -> 15
                    else -> 0
                }
                TaskComplexityTier.COMPLEX -> when {
                    "pro" in lower -> 24
                    modelId == selected -> 14
                    "lite" in lower -> -8
                    else -> 4
                }
                TaskComplexityTier.STANDARD -> if (modelId == selected) 12 else if ("flash" in lower) 8 else 0
                null -> 0
            }
            val explicitBoost = when {
                preferredMode == BrainMode.GEMINI -> 150
                preferredMode == null && prefs.brainMode == BrainMode.GEMINI && modelId == selected -> 27
                else -> 0
            }
            val latencyBonus = rec?.latencyMs?.takeIf { it > 0L }?.let { (5_000L - it).coerceAtLeast(0L) / 500L } ?: 0L
            val total = healthScore * 100 + roleScore + tierBonus + explicitBoost + latencyBonus.toInt()
            val reason = buildString {
                append("Gemini ($modelId)")
                tier?.let { append(" · ${it.labelEs}") }
                if (rec?.status == ModelHealthStatus.HEALTHY && rec.latencyMs > 0L) {
                    append(" · ${rec.latencyMs}ms")
                }
            }
            ScoredRoute(
                score = total,
                choice = RouteChoice(
                    mode = BrainMode.GEMINI,
                    modelId = modelId,
                    providerLabel = "Gemini",
                    reason = reason,
                    score = total,
                ),
            )
        }.sortedByDescending { it.score }.map { it.choice }
    }

    private fun buildOpenAiCandidates(
        role: SubAgentRole,
        prefs: MurUserPrefs,
        registeredModels: List<RegisteredModel>,
        normalizedBase: String,
        healthMap: Map<String, ModelHealthRecord>,
        nowMs: Long,
        tier: TaskComplexityTier? = null,
        preferredMode: BrainMode? = null,
    ): List<RouteChoice> {
        val providerLabel = ModelClusterHealthManager.providerLabelFor(BrainMode.OPENAI_COMPATIBLE, normalizedBase)
        val selected = prefs.openAiConfig.selectedModel.trim()
        val sameProvider = registeredModels.filter { model ->
            normalizedBase.isBlank() || normalizeBaseUrl(model.baseUrl) == normalizedBase
        }
        val textCapable = sameProvider.filterNot {
            (it.capabilities.image && !it.capabilities.coding && !it.capabilities.text) ||
                looksNonChat(it.model)
        }
        val registeredByName = textCapable.associateBy { it.model.lowercase() }

        val candidateNames = buildList {
            if (selected.isNotBlank() && !looksNonChat(selected)) add(selected)
            textCapable.forEach { add(it.model) }
            prefs.openAiConfig.availableModels
                .filter { it.isNotBlank() && !looksNonChat(it) }
                .forEach(::add)
        }.distinct()

        return candidateNames.mapNotNull { modelName ->
            val rec = healthMap[ModelClusterHealthManager.keyFor(BrainMode.OPENAI_COMPATIBLE, modelName)]
            if (rec != null && !isRecordAvailable(rec, nowMs)) return@mapNotNull null

            val reg = registeredByName[modelName.lowercase()]
            val lower = modelName.lowercase()
            val healthTier = if (rec?.accessRestricted == true) -1 else healthPriority(rec)
            var roleScore = if (modelName == selected) 8 else 0
            var reasonTag = "$providerLabel ($modelName)"

            when (role) {
                SubAgentRole.CODER -> {
                    if (reg != null && reg.classified && reg.capabilities.codingScore > 0) {
                        roleScore += 40 + reg.capabilities.codingScore * 3
                        reasonTag = "Coding ${reg.capabilities.codingScore}/10 ($providerLabel)"
                    } else if (CODER_NAME_HINTS.any { it in lower }) {
                        roleScore += 30
                        reasonTag = "Especialista código ($providerLabel)"
                    }
                }

                SubAgentRole.RESEARCHER, SubAgentRole.MESSAGING, SubAgentRole.MEDIA,
                SubAgentRole.SWARM, SubAgentRole.SYSTEM, SubAgentRole.GENERAL -> {
                    if (FAST_TEXT_HINTS.any { it in lower }) {
                        roleScore += 36
                        reasonTag = "Texto ágil ($providerLabel)"
                    }
                }

                SubAgentRole.WRITER, SubAgentRole.PRESENTER -> {
                    if (reg != null && reg.classified && reg.capabilities.text) {
                        roleScore += 20 + reg.uses.coerceAtMost(10)
                        reasonTag = "Redacción ($providerLabel)"
                    }
                }
            }

            val tierBonus = when (tier) {
                TaskComplexityTier.FAST -> if (FAST_TEXT_HINTS.any { it in lower }) 22 else 0
                TaskComplexityTier.COMPLEX -> {
                    val codingBoost = reg?.takeIf { it.classified }?.capabilities?.codingScore ?: 0
                    codingBoost * 2 + (if (CODER_NAME_HINTS.any { it in lower } || "70b" in lower || "405b" in lower) 16 else 0)
                }
                TaskComplexityTier.STANDARD -> if (modelName == selected) 10 else 0
                null -> 0
            }

            val explicitBoost = when {
                preferredMode == BrainMode.OPENAI_COMPATIBLE -> 150
                preferredMode == null && prefs.brainMode == BrainMode.OPENAI_COMPATIBLE && modelName == selected -> 27
                else -> 0
            }
            val latencyBonus = rec?.latencyMs?.takeIf { it > 0L }?.let { (5_000L - it).coerceAtLeast(0L) / 500L } ?: 0L
            val total = healthTier * 100 + roleScore + tierBonus + explicitBoost + latencyBonus.toInt()
            val finalReason = buildString {
                append(reasonTag)
                tier?.let { append(" · ${it.labelEs}") }
                if (rec?.status == ModelHealthStatus.HEALTHY && rec.latencyMs > 0L) {
                    append(" · ${rec.latencyMs}ms")
                }
            }

            ScoredRoute(
                score = total,
                choice = RouteChoice(
                    mode = BrainMode.OPENAI_COMPATIBLE,
                    modelId = modelName,
                    providerLabel = providerLabel,
                    reason = finalReason,
                    score = total,
                ),
            )
        }.sortedByDescending { it.score }.map { it.choice }
    }

    private data class ScoredRoute(val score: Int, val choice: RouteChoice)

    private fun isRecordAvailable(rec: ModelHealthRecord, nowMs: Long): Boolean = when (rec.status) {
        ModelHealthStatus.DEPRECATED -> false
        ModelHealthStatus.COOLDOWN -> nowMs >= rec.cooldownUntilMs
        else -> true
    }

    private fun healthPriority(rec: ModelHealthRecord?): Int = when (rec?.status) {
        ModelHealthStatus.HEALTHY -> 4
        null, ModelHealthStatus.UNKNOWN -> 3
        ModelHealthStatus.COOLDOWN -> 2
        ModelHealthStatus.DEGRADED -> 1
        ModelHealthStatus.DEPRECATED -> 0
    }

    private fun looksNonChat(modelName: String): Boolean =
        ModelClusterHealthManager.looksLikeImageOrNonChatModel(modelName) ||
            "robotics" in modelName.lowercase() ||
            "computer-use" in modelName.lowercase() ||
            "native-audio" in modelName.lowercase()

    /**
     * Filtra las definiciones de herramientas para los sub-agentes en segundo plano:
     * conserva PC, archivos, SSH, web, tareas y memoria, y excluye herramientas que
     * bloquean la UI o roban el navegador/pantalla mientras MUR habla con la persona.
     */
    fun filterSubAgentToolsJson(fullToolsJson: JSONArray): JSONArray =
        filterSubAgentToolsJson(fullToolsJson, role = null)

    fun filterSubAgentToolsJson(fullToolsJson: JSONArray, role: SubAgentRole?): JSONArray {
        val roleAllowed = if (role != null && role != SubAgentRole.GENERAL) {
            SpecialistRouter.profileForRole(role).allowedToolNames + setOf("agent_send", "agent_report", "agent_mailbox", "tasks_update")
        } else {
            SUB_AGENT_ALLOWED_TOOLS
        }
        val filtered = JSONArray()
        for (i in 0 until fullToolsJson.length()) {
            val item = fullToolsJson.optJSONObject(i) ?: continue
            val fn = item.optJSONObject("function") ?: continue
            val name = fn.optString("name", "").trim()
            if (name in roleAllowed || (role == null && name.startsWith("mcp_")) ||
                (name.startsWith("custom_") && name != "custom_tool_create" && name != "custom_tool_delete" &&
                    (role == null || role == SubAgentRole.CODER || role == SubAgentRole.GENERAL))
            ) {
                filtered.put(item)
            }
        }
        return filtered
    }

    internal fun normalizeBaseUrl(rawUrl: String): String {
        var trimmed = rawUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        if (!trimmed.startsWith("http://", true) && !trimmed.startsWith("https://", true)) {
            val isLocal = isLocalBaseUrl(trimmed)
            trimmed = (if (isLocal) "http://" else "https://") + trimmed
        }
        val path = runCatching { URI(trimmed).path }.getOrNull().orEmpty()
        if (path.isBlank() || path == "/") {
            trimmed = "$trimmed/v1"
        }
        return trimmed.trimEnd('/')
    }

    private fun isLocalBaseUrl(url: String): Boolean {
        val lower = url.lowercase()
        return "localhost" in lower || "127.0.0.1" in lower || "192.168." in lower || "10." in lower
    }
}
