package com.example.capabilities.agent

import android.content.Context
import android.util.Log
import com.example.capabilities.models.ApiKeyPoolManager
import com.example.capabilities.models.DefaultModelProbeGateway
import com.example.capabilities.models.ModelClusterHealthManager
import com.example.capabilities.models.ModelHealthRecord
import com.example.capabilities.models.ModelHealthStatus
import com.example.capabilities.models.ModelProbeGateway
import com.example.capabilities.models.ModelRegistry
import com.example.capabilities.models.PingSweepReport
import com.example.capabilities.models.RegisteredModel
import com.example.data.GeminiRestClient
import com.example.data.MurLocalStore
import com.example.data.MurUserPrefs
import com.example.data.OpenAiCompatibleClient
import com.example.domain.BrainMode
import com.example.domain.GeminiApiConfig
import com.example.ui.hologram.HoloLineKind
import com.example.ui.hologram.HologramBus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

private const val TAG = "MurAgentOrchestrator"
private const val MAX_PERSISTED_SESSIONS = 24
private const val SUB_AGENT_MAX_ROUNDS = 18

@Serializable
private data class SubAgentSessionsWrapper(
    val sessions: List<SubAgentSession> = emptyList(),
)

data class ClusterLaunchResult(
    val clusterId: String,
    val workers: List<SubAgentSession>,
    val message: String,
)

/**
 * Abstracción ligera para ejecutar el bucle multi-herramienta de un sub-agente
 * (en producción usa [GeminiRestClient] y [OpenAiCompatibleClient]; en pruebas unitarias
 * permite probar ejecución asíncrona y failover multi-proveedor de forma determinista).
 */
interface SubAgentLlmDriver {
    suspend fun runAgentLoop(
        route: ModelRouter.RouteChoice,
        prefs: MurUserPrefs,
        systemPrompt: String,
        goal: String,
        toolsJson: JSONArray,
        maxRounds: Int,
        onToolCall: suspend (name: String, args: Map<String, JsonElement>) -> String,
    ): Pair<String, List<String>>
}

class DefaultSubAgentLlmDriver(
    private val geminiClient: GeminiRestClient = GeminiRestClient(
        connectTimeoutMs = 20_000,
        readTimeoutMs = 60_000,
        turnTimeoutMs = 70_000L,
    ),
    private val openAiClient: OpenAiCompatibleClient = OpenAiCompatibleClient(
        connectTimeoutMs = 20_000,
        readTimeoutMs = 60_000,
        turnTimeoutMs = 70_000L,
    ),
    var keyPool: ApiKeyPoolManager? = null,
) : SubAgentLlmDriver {

    override suspend fun runAgentLoop(
        route: ModelRouter.RouteChoice,
        prefs: MurUserPrefs,
        systemPrompt: String,
        goal: String,
        toolsJson: JSONArray,
        maxRounds: Int,
        onToolCall: suspend (name: String, args: Map<String, JsonElement>) -> String,
    ): Pair<String, List<String>> = when (route.mode) {
        BrainMode.LOCAL -> throw IllegalStateException(
            "Los sub-agentes requieren un cerebro en línea (Gemini o proveedor OpenAI-compatible).",
        )

        BrainMode.GEMINI -> {
            val allKeys = prefs.geminiConfig.allApiKeys()
            val pool = keyPool
            val usedKeyIds = mutableSetOf<String>()
            val selected = pool?.selectBestCredential(BrainMode.GEMINI, allKeys)
            val initialKey = geminiClient.normalizeApiKey(selected?.key ?: allKeys.firstOrNull().orEmpty())
            if (initialKey.isBlank()) {
                throw IllegalStateException("Falta tu API Key de Gemini en Ajustes → Modelo.")
            }
            selected?.let { usedKeyIds += it.keyId }
            var activeKey = initialKey
            val modelId = route.modelId.ifBlank { GeminiApiConfig.DEFAULT_GEMINI_MODEL }
            try {
                val outcome = geminiClient.completeChatWithTools(
                    apiKey = initialKey,
                    modelId = modelId,
                    systemPrompt = systemPrompt,
                    history = emptyList(),
                    userText = goal,
                    openAiToolsJson = toolsJson,
                    maxRounds = maxRounds,
                    onRetryableKeyRotate = { failedKey, httpCode, errorBody ->
                        val retrySec = ApiKeyPoolManager.extractRetryAfterSeconds(errorBody)
                        pool?.recordFailure(BrainMode.GEMINI, failedKey, httpCode, errorBody, retrySec)
                        val nextCred = pool?.selectBestCredential(BrainMode.GEMINI, allKeys, excludeKeyIds = usedKeyIds)
                        if (nextCred != null) {
                            usedKeyIds += nextCred.keyId
                            activeKey = geminiClient.normalizeApiKey(nextCred.key)
                            activeKey
                        } else null
                    },
                    onToolExecuted = onToolCall,
                )
                pool?.recordSuccess(BrainMode.GEMINI, activeKey)
                outcome.rawResponse.trim() to outcome.toolsUsed
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val code = ModelClusterHealthManager.extractHttpCodeFromException(e)
                val msg = e.message.orEmpty()
                pool?.recordFailure(BrainMode.GEMINI, activeKey, code, msg, ApiKeyPoolManager.extractRetryAfterSeconds(msg))
                throw e
            }
        }

        BrainMode.OPENAI_COMPATIBLE -> {
            val allKeys = prefs.openAiConfig.allApiKeys()
            val pool = keyPool
            val usedKeyIds = mutableSetOf<String>()
            val selected = pool?.selectBestCredential(BrainMode.OPENAI_COMPATIBLE, allKeys)
            val initialKey = selected?.key ?: allKeys.firstOrNull().orEmpty()
            var activeKey = initialKey
            selected?.let { usedKeyIds += it.keyId }
            val modelId = route.modelId.ifBlank { prefs.openAiConfig.selectedModel.trim() }
            if (modelId.isBlank()) {
                throw IllegalStateException("Selecciona un modelo OpenAI-compatible antes de lanzar un sub-agente.")
            }
            try {
                val outcome = openAiClient.completeChatWithTools(
                    baseUrl = prefs.openAiConfig.baseUrl,
                    apiKey = initialKey,
                    modelId = modelId,
                    systemPrompt = systemPrompt,
                    history = emptyList(),
                    userText = goal,
                    toolsJson = toolsJson,
                    maxRounds = maxRounds,
                    onRetryableKeyRotate = { failedKey, httpCode, errorBody ->
                        val retrySec = ApiKeyPoolManager.extractRetryAfterSeconds(errorBody)
                        pool?.recordFailure(BrainMode.OPENAI_COMPATIBLE, failedKey, httpCode, errorBody, retrySec)
                        val nextCred = pool?.selectBestCredential(BrainMode.OPENAI_COMPATIBLE, allKeys, excludeKeyIds = usedKeyIds)
                        if (nextCred != null) {
                            usedKeyIds += nextCred.keyId
                            activeKey = nextCred.key
                            activeKey
                        } else null
                    },
                    onToolExecuted = onToolCall,
                )
                if (activeKey.isNotBlank()) pool?.recordSuccess(BrainMode.OPENAI_COMPATIBLE, activeKey)
                outcome.rawResponse.trim() to outcome.toolsUsed
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (activeKey.isNotBlank()) {
                    val code = ModelClusterHealthManager.extractHttpCodeFromException(e)
                    val msg = e.message.orEmpty()
                    pool?.recordFailure(BrainMode.OPENAI_COMPATIBLE, activeKey, code, msg, ApiKeyPoolManager.extractRetryAfterSeconds(msg))
                }
                throw e
            }
        }
    }
}

/**
 * Orquestador de sub-agentes y clúster heterogéneo (Gemini + NVIDIA / OpenAI-compatible).
 *
 * - Lanza workers especializados (`Researcher`, `Coder`, `Writer`, `General`) o divide una
 *   tarea compleja entre N sub-agentes paralelos (`launchCluster`).
 * - Antes de asignar trabajo pesado verifica salud mediante `ping-pong` ([ModelClusterHealthManager]),
 *   descarta modelos obsoletos (404/410) y aplica Circuit Breaker + failover cruzado automático
 *   entre proveedores (Gemini ⇄ NVIDIA) sin bloquear la conversación en tiempo real.
 */
class MurAgentOrchestrator(
    private val storageDir: File,
    private val prefsProvider: suspend () -> MurUserPrefs,
    private val registeredModelsProvider: suspend () -> List<RegisteredModel>,
    private val toolExecutor: suspend (name: String, args: Map<String, JsonElement>) -> String,
    private val toolsJsonProvider: () -> JSONArray,
    private val llmDriver: SubAgentLlmDriver = DefaultSubAgentLlmDriver(),
    private val probeGateway: ModelProbeGateway = DefaultModelProbeGateway(),
    val healthManager: ModelClusterHealthManager = ModelClusterHealthManager(
        storageDir = storageDir,
        gateway = probeGateway,
    ),
    private val enablePreFlightPing: Boolean = false,
    private val taskCreator: ((title: String, description: String) -> String?) = { _, _ -> null },
    private val taskUpdater: ((id: String, status: String, note: String) -> Unit) = { _, _, _ -> },
    private val memoryAppender: ((note: String, topic: String) -> Unit) = { _, _ -> },
    private val hologramPoster: ((text: String, kind: HoloLineKind, machine: String?, result: String?) -> Unit) = { _, _, _, _ -> },
    private val onSessionFinished: (SubAgentSession) -> Unit = {},
    private val onClusterFinished: (clusterId: String, summary: String) -> Unit = { _, _ -> },
    val mailbox: AgentMailbox = AgentMailbox(storageDir = storageDir),
    private val onMurWakeUp: (AgentMessage) -> Unit = {},
    private val enableVerificationLoop: Boolean = true,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    constructor(
        context: Context,
        store: MurLocalStore,
        toolExecutor: suspend (name: String, args: Map<String, JsonElement>) -> String,
        toolsJsonProvider: () -> JSONArray,
        onSessionFinished: (SubAgentSession) -> Unit = {},
        onClusterFinished: (clusterId: String, summary: String) -> Unit = { _, _ -> },
        onMurWakeUp: (AgentMessage) -> Unit = {},
    ) : this(
        storageDir = File(context.filesDir, "data"),
        prefsProvider = { store.userPrefsFlow.first() },
        registeredModelsProvider = { ModelRegistry(context).list() },
        toolExecutor = toolExecutor,
        toolsJsonProvider = toolsJsonProvider,
        healthManager = createContextHealthManager(context, store),
        enablePreFlightPing = true,
        taskCreator = { title, desc ->
            val created = store.createTask(title = title, description = desc, auto = false)
            store.updateTask(created.id, status = "doing", note = "Iniciado en sub-agente en PC")
            created.id
        },
        taskUpdater = { id, status, note ->
            store.updateTask(id, status = status, note = note)
        },
        memoryAppender = { note, topic ->
            store.appendMemory(note, topic)
        },
        hologramPoster = { text, kind, machine, result ->
            try {
                HologramBus.post(text = text, kind = kind, machine = machine, result = result)
            } catch (_: Throwable) {
            }
        },
        onSessionFinished = onSessionFinished,
        onClusterFinished = onClusterFinished,
        onMurWakeUp = onMurWakeUp,
    )

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }
    private val storageFile = File(storageDir, "sub_agents.json")
    private val persistLock = Any()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val idCounter = AtomicInteger(0)

    private val _sessions = MutableStateFlow(loadPersistedSessions())
    val sessions: StateFlow<List<SubAgentSession>> = _sessions.asStateFlow()

    val clusterHealth: StateFlow<List<ModelHealthRecord>> = healthManager.records
    val clusterProbing: StateFlow<Boolean> = healthManager.isProbing
    val mailboxMessages: StateFlow<List<AgentMessage>> = mailbox.messages

    init {
        if (llmDriver is DefaultSubAgentLlmDriver && llmDriver.keyPool == null) {
            llmDriver.keyPool = healthManager.keyPool
        }
        startMailboxWakeUpLoop()
    }

    /**
     * Escucha el buzón persistente y despierta únicamente al receptor de cada mensaje:
     * - Si `toId == "mur"`, dispara [onMurWakeUp] para que MUR reporte o actúe.
     * - Si `toId` corresponde a un sub-agente vivo/en espera/fallido recuperable, lo reanuda
     *   con el mensaje nuevo inyectado en su contexto (respetando `maxHops`).
     */
    private fun startMailboxWakeUpLoop() {
        scope.launch {
            mailbox.incoming.collect { msg ->
                if (msg.toId.equals(MAILBOX_RECIPIENT_MUR, ignoreCase = true)) {
                    mailbox.markDelivered(msg.id)
                    runCatching { onMurWakeUp(msg) }
                        .onFailure { Log.w(TAG, "onMurWakeUp failed for ${msg.id}", it) }
                    return@collect
                }
                if (msg.toId.equals(MAILBOX_RECIPIENT_SUPERVISOR, ignoreCase = true)) {
                    handleSupervisorMessage(msg)
                    return@collect
                }
                val target = _sessions.value.firstOrNull {
                    it.id.equals(msg.toId, ignoreCase = true)
                } ?: return@collect

                if (target.hopCount >= target.maxHops) {
                    mailbox.markDeadLetter(msg.id)
                    mailbox.send(
                        missionId = msg.missionId,
                        fromId = MAILBOX_RECIPIENT_SUPERVISOR,
                        toId = MAILBOX_RECIPIENT_MUR,
                        type = AgentMessageType.ERROR,
                        payload = "El sub-agente ${target.id} alcanzó el límite de saltos (${target.maxHops}) y pasó a cuarentena.",
                        evidence = listOf("Último mensaje bloqueado: ${msg.id}"),
                    )
                    return@collect
                }

                // Despertar al agente solo si no está ejecutándose activamente en este instante
                val active = activeJobs[target.id]?.isActive == true
                if (!active && (target.status == SubAgentStatus.WAITING_FOR_REPLY || target.status == SubAgentStatus.QUEUED)) {
                    wakeAgentWithMessage(target.id, msg)
                }
            }
        }
    }

    private fun handleSupervisorMessage(msg: AgentMessage) {
        mailbox.markProcessed(msg.id)
        if (msg.type == AgentMessageType.ERROR || msg.type == AgentMessageType.REVIEW_REQUEST) {
            hologramPoster(
                "[Supervisor] ${msg.fromId}: ${msg.payload.take(70)}",
                if (msg.type == AgentMessageType.ERROR) HoloLineKind.ERROR else HoloLineKind.INFO,
                null,
                null,
            )
            mailbox.send(
                missionId = msg.missionId,
                fromId = MAILBOX_RECIPIENT_SUPERVISOR,
                toId = MAILBOX_RECIPIENT_MUR,
                type = msg.type,
                payload = "[Escalado de ${msg.fromId}] ${msg.payload}",
                evidence = msg.evidence,
                replyToId = msg.id,
            )
        }
    }

    private fun wakeAgentWithMessage(agentId: String, msg: AgentMessage) {
        mailbox.markDelivered(msg.id)
        val woke = updateSession(agentId) {
            it.copy(
                status = SubAgentStatus.RUNNING,
                waitingForMessageFrom = null,
                hopCount = it.hopCount + 1,
                currentStep = "Despertado por mensaje de ${msg.fromId}",
                checkpointNote = "Wake-up por ${msg.type.labelEs} (${msg.fromId}): ${msg.payload.take(180)}",
                steps = (it.steps + "Despertado por ${msg.fromId} (${msg.type.labelEs})").takeLast(16),
            )
        } ?: return
        persistSessions()
        val job = scope.launch {
            executeSession(woke, incomingFeedback = "MENSAJE RECIBIDO DE ${msg.fromId} (${msg.type.labelEs}):\n${msg.payload}")
            mailbox.markProcessed(msg.id)
        }
        activeJobs[agentId] = job
    }

    /** Envía un mensaje en el buzón persistente (dispara wake-up automático). */
    fun sendMessage(
        missionId: String,
        fromId: String,
        toId: String,
        type: AgentMessageType,
        payload: String,
        evidence: List<String> = emptyList(),
        replyToId: String? = null,
    ): AgentMessage {
        val msg = mailbox.send(
            missionId = missionId.ifBlank { "default" },
            fromId = fromId,
            toId = toId,
            type = type,
            payload = payload,
            evidence = evidence,
            replyToId = replyToId,
        )
        if (!fromId.equals(MAILBOX_RECIPIENT_MUR, ignoreCase = true)) {
            updateSession(fromId) {
                it.copy(
                    hopCount = it.hopCount + 1,
                    waitingForMessageFrom = if (type == AgentMessageType.QUESTION) toId else it.waitingForMessageFrom,
                    status = if (type == AgentMessageType.QUESTION && it.status == SubAgentStatus.RUNNING) {
                        SubAgentStatus.WAITING_FOR_REPLY
                    } else it.status,
                )
            }
            persistSessions()
        }
        return msg
    }

    /** Registra el reporte estructurado obligatorio de un agente y despierta al receptor. */
    fun submitReport(
        agentId: String,
        summary: String,
        verifiedOk: Boolean,
        evidence: List<String> = emptyList(),
        artifacts: List<String> = emptyList(),
        blockers: List<String> = emptyList(),
    ): AgentReport {
        val session = _sessions.value.firstOrNull { it.id == agentId }
        val missionId = session?.clusterId ?: agentId
        val report = AgentReport(
            agentId = agentId,
            missionId = missionId,
            summary = summary.trim().take(2500),
            verifiedOk = verifiedOk,
            evidence = evidence.take(10),
            artifacts = artifacts.take(10),
            blockers = blockers.take(6),
        )
        updateSession(agentId) {
            it.copy(
                lastReport = report,
                artifacts = (it.artifacts + artifacts).distinct().takeLast(16),
                checkpointNote = "Reporte emitido (${if (verifiedOk) "OK" else "con pendientes"}): ${summary.take(140)}",
            )
        }
        persistSessions()
        mailbox.send(
            missionId = missionId,
            fromId = agentId,
            toId = MAILBOX_RECIPIENT_MUR,
            type = if (verifiedOk) AgentMessageType.REPORT else AgentMessageType.ERROR,
            payload = buildString {
                append(report.summary)
                if (report.blockers.isNotEmpty()) append("\nBloqueos: ${report.blockers.joinToString("; ")}")
                if (report.artifacts.isNotEmpty()) append("\nArchivos: ${report.artifacts.joinToString(", ")}")
            },
            evidence = report.evidence,
        )
        return report
    }

    /**
     * Reanuda sesiones que quedaron vivas (`QUEUED`, `RUNNING`, `RETRYING`, `VERIFYING`)
     * tras un cierre o reinicio de la app, y entrega mensajes pendientes en buzón.
     */
    fun resumeInterruptedSessions(): Int {
        var resumed = 0
        val live = _sessions.value.filter { it.status.isLive && activeJobs[it.id]?.isActive != true }
        live.forEach { session ->
            val pending = mailbox.pendingFor(session.id)
            if (session.status == SubAgentStatus.WAITING_FOR_REPLY) {
                val msg = pending.firstOrNull() ?: return@forEach
                wakeAgentWithMessage(session.id, msg)
                resumed++
                return@forEach
            }
            val remainingCps = session.acceptanceCheckpoints - session.completedCheckpoints.toSet()
            val decodedPlan = AutonomousTaskPlanner.decode(session.planJson)
            val feedback = buildString {
                if (decodedPlan != null) {
                    appendLine(AutonomousTaskPlanner.buildRecoveryContext(decodedPlan))
                    appendLine()
                }
                if (session.checkpointNote.isNotBlank()) {
                    appendLine("REANUDACIÓN DESDE CHECKPOINT PREVIO: ${session.checkpointNote}")
                }
                if (session.completedCheckpoints.isNotEmpty()) {
                    appendLine("Hitos ya completados y verificados:")
                    session.completedCheckpoints.forEach { appendLine("✓ $it") }
                }
                if (remainingCps.isNotEmpty()) {
                    appendLine("PUNTOS RESTANTES POR COMPLETAR:")
                    remainingCps.forEach { appendLine("- $it") }
                    appendLine("Continúa a partir de lo ya avanzado y completa los puntos restantes sin repetir el trabajo anterior.")
                }
                if (pending.isNotEmpty()) {
                    appendLine("Mensajes pendientes en buzón:")
                    pending.forEach { appendLine("- De ${it.fromId} (${it.type.labelEs}): ${it.payload.take(240)}") }
                }
            }.trim().ifBlank { null }

            val restarted = updateSession(session.id) {
                it.copy(
                    status = SubAgentStatus.RUNNING,
                    resumedCount = it.resumedCount + 1,
                    currentStep = "Reanudando desde checkpoint (${it.resumedCount + 1})…",
                    steps = (it.steps + "Reanudado tras cierre/pausa").takeLast(16),
                )
            } ?: return@forEach
            persistSessions()
            val job = scope.launch {
                executeSession(restarted, incomingFeedback = feedback)
                pending.forEach { mailbox.markProcessed(it.id) }
            }
            activeJobs[session.id] = job
            resumed++
        }
        // Entregar también avisos pendientes a MUR
        mailbox.unreadReportsForMur().forEach { msg ->
            if (msg.status == AgentMessageStatus.PENDING) {
                mailbox.markDelivered(msg.id)
                runCatching { onMurWakeUp(msg) }
            }
        }
        return resumed
    }

    /** Reintenta manualmente una misión o sesión específica (preservando su contexto previo). */
    fun retrySession(idOrQuery: String): String {
        val target = _sessions.value.firstOrNull {
            it.id.equals(idOrQuery.trim(), ignoreCase = true) ||
                it.goal.contains(idOrQuery.trim(), ignoreCase = true)
        } ?: return "No encontré la sesión \"$idOrQuery\"."
        if (activeJobs[target.id]?.isActive == true) return "La sesión ${target.id} ya está en marcha."

        val updated = updateSession(target.id) {
            it.copy(
                status = SubAgentStatus.RETRYING,
                attemptCount = 1,
                errorMessage = "",
                resumedCount = it.resumedCount + 1,
                currentStep = "Reintento manual solicitado…",
                steps = (it.steps + "Reintento manual desde checkpoint").takeLast(16),
                finishedAtMs = null,
            )
        } ?: return "No se pudo preparar el reintento."
        persistSessions()
        val remainingCps = target.acceptanceCheckpoints - target.completedCheckpoints.toSet()
        val decodedPlan = AutonomousTaskPlanner.decode(target.planJson)
        val retryFeedback = buildString {
            if (decodedPlan != null) {
                appendLine(AutonomousTaskPlanner.buildRecoveryContext(decodedPlan))
                appendLine()
            }
            if (target.errorMessage.isNotBlank()) {
                appendLine("Reintento tras pausa previa: ${target.errorMessage}.")
            }
            if (target.completedCheckpoints.isNotEmpty()) {
                appendLine("Hitos ya completados y verificados:")
                target.completedCheckpoints.forEach { appendLine("✓ $it") }
            }
            if (remainingCps.isNotEmpty()) {
                appendLine("Puntos de aceptación restantes:")
                remainingCps.forEach { appendLine("- $it") }
                appendLine("Despliega y completa lo restante para satisfacer todos los criterios.")
            }
        }.trim().ifBlank { null }
        val job = scope.launch {
            executeSession(
                updated,
                incomingFeedback = retryFeedback,
            )
        }
        activeJobs[target.id] = job
        return "Reintentando sesión ${target.id} (${target.role.labelEs})."
    }

    fun hasLiveSessions(): Boolean = _sessions.value.any { it.status.isLive }

    /**
     * Lanza un sub-agente en segundo plano sobre la PC de MUR y retorna DE INMEDIATO
     * con la sesión creada para no bloquear la conversación en tiempo real.
     */
    fun launch(
        goal: String,
        role: SubAgentRole = SubAgentRole.GENERAL,
        createLinkedTask: Boolean = true,
        preferredMode: BrainMode? = null,
        clusterId: String? = null,
        acceptanceCriteria: String = "",
        peerAgentIds: List<String> = emptyList(),
    ): SubAgentSession {
        val cleanGoal = goal.trim()
        require(cleanGoal.isNotEmpty()) { "La tarea del sub-agente necesita un objetivo claro." }

        val assessment = ComplexityClassifier.classify(cleanGoal, explicitRole = role)
        val id = generateId()
        val taskId = if (createLinkedTask) {
            runCatching {
                taskCreator("[PC · ${role.labelEs}] ${cleanGoal.take(64)}", cleanGoal)
            }.getOrNull()
        } else null

        val autoCheckpoints = ComplexityClassifier.generateAcceptanceCheckpoints(cleanGoal, role)
        val generatedPlan = AutonomousTaskPlanner.generatePlan(
            goal = cleanGoal,
            explicitAcceptance = acceptanceCriteria,
            roleHint = role,
        )
        val encodedPlan = AutonomousTaskPlanner.encode(generatedPlan)
        val criteriaText = if (acceptanceCriteria.isNotBlank()) {
            acceptanceCriteria.trim()
        } else {
            generatedPlan.acceptanceCriteria.mapIndexed { idx, cp -> "${idx + 1}. $cp" }.joinToString("\n")
        }

        val initial = SubAgentSession(
            id = id,
            role = role,
            goal = cleanGoal,
            status = SubAgentStatus.RUNNING,
            clusterId = clusterId,
            currentStep = "Preparando ${role.labelEs.lowercase()} (${assessment.tier.labelEs}, ${generatedPlan.subtasks.size} subtareas)…",
            steps = listOf("Plan generado (${generatedPlan.subtasks.size} subtareas · ${role.labelEs}, ${assessment.tier.labelEs})"),
            taskId = taskId,
            complexityTier = assessment.tier,
            acceptanceCriteria = criteriaText,
            acceptanceCheckpoints = autoCheckpoints,
            completedCheckpoints = emptyList(),
            checkpointNote = "Plan ${generatedPlan.planId} creado con ${generatedPlan.subtasks.size} subtareas",
            peerAgentIds = peerAgentIds,
            planJson = encodedPlan,
        )

        upsertSession(initial)
        hologramPoster(
            "Sub-agente ${role.labelEs} ($id): ${cleanGoal.take(72)}",
            HoloLineKind.INFO,
            null,
            "${assessment.tier.labelEs} · en marcha",
        )

        val job = scope.launch {
            executeSession(initial, preferredMode = preferredMode)
        }
        activeJobs[id] = job
        return initial
    }

    /**
     * Divide una tarea compleja entre N sub-agentes paralelos repartidos en el clúster
     * Gemini + NVIDIA/OpenAI. Si [explicitSubtasks] viene vacío, un modelo rápido descompone
     * el objetivo en subtareas atómicas en segundo plano sin bloquear el chat.
     */
    fun launchCluster(
        goal: String,
        maxAgents: Int = 3,
        explicitSubtasks: List<Pair<SubAgentRole, String>> = emptyList(),
    ): ClusterLaunchResult {
        val cleanGoal = goal.trim()
        require(cleanGoal.isNotEmpty()) { "El clúster necesita un objetivo claro para dividir la tarea." }
        val targetCount = maxAgents.coerceIn(2, 4)
        val clusterId = "cl_${java.lang.Long.toString(System.currentTimeMillis() and 0xFFFFF, 36)}_${idCounter.incrementAndGet()}"

        val parentTaskId = runCatching {
            taskCreator("[Clúster IA · ${targetCount}x] ${cleanGoal.take(58)}", cleanGoal)
        }.getOrNull()

        hologramPoster(
            "Clúster ($clusterId): dividiendo tarea entre $targetCount agentes",
            HoloLineKind.INFO,
            null,
            cleanGoal.take(90),
        )

        if (explicitSubtasks.isNotEmpty()) {
            val specs = explicitSubtasks.take(targetCount)
            val workers = dispatchClusterWorkers(clusterId, specs)
            monitorClusterCompletion(clusterId, cleanGoal, parentTaskId, workers.map { it.id })
            return ClusterLaunchResult(
                clusterId = clusterId,
                workers = workers,
                message = "Clúster $clusterId iniciado con ${workers.size} sub-agentes paralelos.",
            )
        }

        // Descomposición rápida y lanzamiento paralelo completamente en segundo plano
        scope.launch {
            val prefs = runCatching { prefsProvider() }.getOrElse { MurUserPrefs() }
            val registered = runCatching { registeredModelsProvider() }.getOrDefault(emptyList())
            val specs = decomposeGoalWithFastAgent(cleanGoal, targetCount, prefs, registered)
            val workers = dispatchClusterWorkers(clusterId, specs)
            monitorClusterCompletion(clusterId, cleanGoal, parentTaskId, workers.map { it.id })
        }

        return ClusterLaunchResult(
            clusterId = clusterId,
            workers = emptyList(),
            message = "Clúster $clusterId descomponiendo \"$cleanGoal\" en hasta $targetCount sub-agentes paralelos (Gemini + NVIDIA).",
        )
    }

    suspend fun refreshAndProbeCluster(forceCatalog: Boolean = true): PingSweepReport {
        val prefs = prefsProvider()
        val registered = runCatching { registeredModelsProvider() }.getOrDefault(emptyList())
        return healthManager.runPingPongSweep(
            prefs = prefs,
            registeredModels = registered,
            forceCatalogRefresh = forceCatalog,
        )
    }

    private fun dispatchClusterWorkers(
        clusterId: String,
        specs: List<Pair<SubAgentRole, String>>,
    ): List<SubAgentSession> {
        val created = specs.mapIndexed { idx, (role, subGoal) ->
            val preferredMode = when (role) {
                SubAgentRole.CODER -> BrainMode.OPENAI_COMPATIBLE
                SubAgentRole.RESEARCHER -> BrainMode.GEMINI
                else -> if (idx % 2 == 0) BrainMode.GEMINI else BrainMode.OPENAI_COMPATIBLE
            }
            launch(
                goal = subGoal,
                role = role,
                createLinkedTask = false,
                preferredMode = preferredMode,
                clusterId = clusterId,
            )
        }
        val allIds = created.map { it.id }
        created.forEach { w ->
            val peers = allIds.filterNot { it == w.id }
            updateSession(w.id) { it.copy(peerAgentIds = peers) }
        }
        persistSessions()
        return _sessions.value.filter { it.id in allIds }
    }

    private fun monitorClusterCompletion(
        clusterId: String,
        originalGoal: String,
        parentTaskId: String?,
        workerIds: List<String>,
    ) {
        scope.launch {
            workerIds.forEach { wid ->
                runCatching { activeJobs[wid]?.join() }
            }
            val finishedWorkers = _sessions.value.filter { it.id in workerIds }
            val completedCount = finishedWorkers.count { it.status == SubAgentStatus.COMPLETED }
            val digest = buildString {
                appendLine("Clúster $clusterId finalizó ($completedCount/${finishedWorkers.size} exitosos) para: ${originalGoal.take(80)}")
                finishedWorkers.forEach { w ->
                    val prov = w.providerUsed.ifBlank { w.modelUsed.ifBlank { "Clúster" } }
                    val snippet = when (w.status) {
                        SubAgentStatus.COMPLETED -> w.resultSummary.lineSequence().firstOrNull().orEmpty().take(180)
                        SubAgentStatus.FAILED -> "Error: ${w.errorMessage.take(120)}"
                        else -> w.status.labelEs
                    }
                    appendLine("- [${w.role.labelEs} · $prov] $snippet")
                }
            }.trim()

            parentTaskId?.let { tid ->
                runCatching {
                    taskUpdater(
                        tid,
                        if (completedCount > 0) "done" else "todo",
                        digest.take(360),
                    )
                }
            }
            runCatching { memoryAppender(digest.take(600), "cluster_ia") }
            hologramPoster(
                "Clúster $clusterId completado ($completedCount/${finishedWorkers.size})",
                if (completedCount > 0) HoloLineKind.SUCCESS else HoloLineKind.ERROR,
                null,
                finishedWorkers.firstOrNull { it.resultSummary.isNotBlank() }?.resultSummary?.take(100),
            )
            mailbox.send(
                missionId = clusterId,
                fromId = MAILBOX_RECIPIENT_SUPERVISOR,
                toId = MAILBOX_RECIPIENT_MUR,
                type = if (completedCount == finishedWorkers.size && completedCount > 0) {
                    AgentMessageType.REPORT
                } else {
                    AgentMessageType.ERROR
                },
                payload = digest,
                evidence = finishedWorkers.flatMap { it.artifacts }.distinct().take(10),
            )
            onClusterFinished(clusterId, digest)
        }
    }

    private suspend fun decomposeGoalWithFastAgent(
        goal: String,
        maxAgents: Int,
        prefs: MurUserPrefs,
        registered: List<RegisteredModel>,
    ): List<Pair<SubAgentRole, String>> {
        val candidates = ModelRouter.selectCandidateRoutes(
            role = SubAgentRole.RESEARCHER,
            prefs = prefs,
            registeredModels = registered,
            healthMap = healthManager.snapshotMap(),
            nowMs = System.currentTimeMillis(),
        )
        val fastRoute = candidates.firstOrNull() ?: return fallbackDecompose(goal, maxAgents)

        val decomposePrompt = """
            Eres el planificador rápido de un clúster multi-agente.
            Divide el objetivo del usuario en $maxAgents subtareas INDEPENDIENTES que puedan ejecutarse EN PARALELO.
            Responde ÚNICAMENTE con un JSON válido (sin markdown):
            [{"role":"researcher|coder|writer|general","goal":"instrucción concreta y verificable"}]
        """.trimIndent()

        val raw = runCatching {
            val started = System.currentTimeMillis()
            val (text, _) = llmDriver.runAgentLoop(
                route = fastRoute,
                prefs = prefs,
                systemPrompt = decomposePrompt,
                goal = "Objetivo a dividir: $goal",
                toolsJson = JSONArray(),
                maxRounds = 1,
                onToolCall = { _, _ -> "" },
            )
            val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
            healthManager.recordSuccess(fastRoute.mode, fastRoute.modelId, fastRoute.providerLabel, elapsed)
            text
        }.getOrElse { err ->
            healthManager.recordFailure(
                mode = fastRoute.mode,
                modelId = fastRoute.modelId,
                provider = fastRoute.providerLabel,
                httpCode = ModelClusterHealthManager.extractHttpCodeFromException(err),
                errorMessage = err.message.orEmpty(),
            )
            ""
        }

        return parseDecomposedSubtasks(raw, maxAgents).ifEmpty {
            fallbackDecompose(goal, maxAgents)
        }
    }

    private suspend fun executeSession(
        initial: SubAgentSession,
        preferredMode: BrainMode? = null,
        incomingFeedback: String? = null,
    ) {
        val sessionId = initial.id
        val stepHistory = initial.steps.toMutableList()
        val toolsUsed = linkedSetOf<String>().apply { addAll(initial.toolsUsed) }
        val artifacts = linkedSetOf<String>().apply { addAll(initial.artifacts) }
        var chosenModel = initial.modelUsed
        var chosenProvider = initial.providerUsed
        var chosenReason = initial.routeReason
        var currentAttempt = initial.attemptCount.coerceAtLeast(1)
        val maxAttempts = initial.maxAttempts.coerceIn(1, 5)
        var pendingFeedback = incomingFeedback
        val accumulatedToolErrors = mutableListOf<String>()
        var activePlan: TaskPlan = AutonomousTaskPlanner.decode(initial.planJson)
            ?: AutonomousTaskPlanner.generatePlan(
                goal = initial.goal,
                explicitAcceptance = initial.acceptanceCriteria,
                roleHint = initial.role,
            )

        try {
            val prefs = prefsProvider()
            runCatching { healthManager.syncCatalogIfStale(prefs) }
            val registered = runCatching { registeredModelsProvider() }.getOrDefault(emptyList())
            val scopedTools = ModelRouter.filterSubAgentToolsJson(toolsJsonProvider(), initial.role)
            var finalSummary = ""
            var finalVerified = false
            var lastVerificationNote = ""

            while (currentAttempt <= maxAttempts) {
                val candidates = ModelRouter.selectCandidateRoutes(
                    role = initial.role,
                    prefs = prefs,
                    registeredModels = registered,
                    healthMap = healthManager.snapshotMap(),
                    preferredMode = if (currentAttempt == 1) preferredMode else null,
                    tier = initial.complexityTier,
                )

                if (candidates.isEmpty()) {
                    throw IllegalStateException("No hay modelos activos o API Keys configuradas (Gemini o NVIDIA/OpenAI).")
                }

                var finalRawResult = ""
                var succeeded = false
                var lastFailure: Exception? = null
                val toolErrors = mutableListOf<String>()

                val effectiveGoal = buildString {
                    append(initial.goal)
                    if (initial.acceptanceCriteria.isNotBlank()) {
                        append("\n\nCriterio de aceptación: ${initial.acceptanceCriteria}")
                    }
                    if (!pendingFeedback.isNullOrBlank()) {
                        append("\n\n[Retroalimentación / reintento $currentAttempt de $maxAttempts]:\n$pendingFeedback")
                    }
                    val peers = _sessions.value.firstOrNull { it.id == sessionId }?.peerAgentIds.orEmpty()
                    if (peers.isNotEmpty()) {
                        append("\n\nCompañeros de enjambre en esta misión: ${peers.joinToString(", ")} (puedes escribirles con agent_send).")
                    }
                }

                for ((idx, route) in candidates.withIndex()) {
                    if (enablePreFlightPing && healthManager.needsPreFlightPing(route.mode, route.modelId)) {
                        updateSession(sessionId) {
                            it.copy(
                                modelUsed = route.modelId,
                                providerUsed = route.providerLabel,
                                currentStep = "Ping-pong a ${route.providerLabel} (${route.modelId.substringAfterLast('/')})…",
                            )
                        }
                        val probe = healthManager.probeCandidate(route.mode, route.modelId, prefs)
                        if (probe.status == ModelHealthStatus.DEPRECATED || probe.status == ModelHealthStatus.COOLDOWN) {
                            val skipNote = "Saltando ${route.modelId} (${probe.status.labelEs})"
                            stepHistory += skipNote
                            hologramPoster("[$sessionId] $skipNote", HoloLineKind.INFO, null, probe.lastError.take(80))
                            lastFailure = IllegalStateException(probe.lastError.ifBlank { skipNote })
                            continue
                        }
                    }

                    chosenModel = route.modelId
                    chosenProvider = route.providerLabel
                    chosenReason = route.reason

                    updateSession(sessionId) {
                        it.copy(
                            status = if (currentAttempt > 1) SubAgentStatus.RETRYING else SubAgentStatus.RUNNING,
                            attemptCount = currentAttempt,
                            modelUsed = route.modelId,
                            providerUsed = route.providerLabel,
                            routeReason = route.reason,
                            currentStep = "Trabajando (${currentAttempt}/$maxAttempts) con ${route.providerLabel}: ${route.modelId.substringAfterLast('/')}…",
                            checkpointNote = "Intento $currentAttempt con ${route.providerLabel}/${route.modelId}",
                        )
                    }
                    persistSessions()

                    val systemPrompt = buildRoleSystemPrompt(initial.role, route.modelId, route.providerLabel, sessionId, initial.clusterId)
                    val attemptStarted = System.currentTimeMillis()
                    try {
                        val (rawResult, reportedTools) = llmDriver.runAgentLoop(
                            route = route,
                            prefs = prefs,
                            systemPrompt = systemPrompt,
                            goal = effectiveGoal,
                            toolsJson = scopedTools,
                            maxRounds = SUB_AGENT_MAX_ROUNDS,
                        ) { toolName, args ->
                            toolsUsed += toolName
                            val stepDesc = describeStep(toolName, args)
                            stepHistory += stepDesc
                            if (stepHistory.size > 16) stepHistory.removeAt(0)

                            if (toolName == "pc_file" || toolName == "pc_doc") {
                                val p = (args["path"] as? JsonPrimitive)?.content
                                    ?: (args["filename"] as? JsonPrimitive)?.content
                                if (!p.isNullOrBlank()) artifacts += p
                            }

                            updateSession(sessionId) {
                                it.copy(
                                    currentStep = stepDesc,
                                    steps = stepHistory.toList(),
                                    toolsUsed = toolsUsed.toList(),
                                    artifacts = artifacts.toList(),
                                    checkpointNote = "Último paso: $stepDesc",
                                )
                            }
                            persistSessions()
                            hologramPoster(
                                "[$sessionId] $stepDesc",
                                kindForTool(toolName),
                                (args["machine"] as? JsonPrimitive)?.content
                                    ?: (args["target"] as? JsonPrimitive)?.content,
                                null,
                            )
                            val toolOut = toolExecutor(toolName, args)
                            if (ComplexityClassifier.looksLikeTechnicalError(toolOut)) {
                                val errStr = "$toolName: ${toolOut.take(180)}"
                                toolErrors += errStr
                                accumulatedToolErrors += errStr
                            } else {
                                // Avanzar automáticamente la primera subtarea ejecutable que coincida con la herramienta
                                val runnable = AutonomousTaskPlanner.nextRunnableSubtasks(activePlan)
                                val matched = runnable.firstOrNull {
                                    it.requiredTool.isNotBlank() && it.requiredTool.equals(toolName, ignoreCase = true)
                                } ?: runnable.firstOrNull {
                                    it.stage == PlanStage.EXECUTION || it.stage == PlanStage.PREPARATION
                                }
                                if (matched != null) {
                                    activePlan = AutonomousTaskPlanner.updateSubtask(
                                        plan = activePlan,
                                        subtaskId = matched.id,
                                        status = SubtaskStatus.DONE,
                                        evidence = "$toolName: ${toolOut.lineSequence().firstOrNull().orEmpty().take(140).ifBlank { "OK" }}",
                                        summary = stepDesc,
                                    )
                                    updateSession(sessionId) {
                                        it.copy(planJson = AutonomousTaskPlanner.encode(activePlan))
                                    }
                                }
                            }
                            toolOut
                        }
                        val elapsed = (System.currentTimeMillis() - attemptStarted).coerceAtLeast(1L)
                        healthManager.recordSuccess(route.mode, route.modelId, route.providerLabel, elapsed)
                        reportedTools.forEach { toolsUsed += it }
                        finalRawResult = rawResult
                        succeeded = true
                        break
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        lastFailure = e
                        val code = ModelClusterHealthManager.extractHttpCodeFromException(e)
                        val record = healthManager.recordFailure(
                            mode = route.mode,
                            modelId = route.modelId,
                            provider = route.providerLabel,
                            httpCode = code,
                            errorMessage = e.message.orEmpty(),
                        )
                        val hasBackup = idx + 1 < candidates.size
                        val failLabel = if (record.status == ModelHealthStatus.DEPRECATED) "obsoleto" else "falló"
                        val note = "${route.providerLabel}/${route.modelId.substringAfterLast('/')} $failLabel" +
                            if (hasBackup) " → failover automático" else ""
                        stepHistory += note
                        if (stepHistory.size > 16) stepHistory.removeAt(0)
                        hologramPoster("[$sessionId] $note", HoloLineKind.INFO, null, e.message?.take(80))
                        Log.w(TAG, "Route ${route.providerLabel}/${route.modelId} failed for $sessionId: ${e.message}")
                    }
                }

                if (!succeeded) {
                    throw lastFailure ?: IllegalStateException("Todos los modelos del clúster fallaron.")
                }

                val candidateSummary = finalRawResult.ifBlank {
                    if (toolsUsed.isNotEmpty()) {
                        "Sub-agente finalizó usando: ${toolsUsed.joinToString(", ")}."
                    } else {
                        ""
                    }
                }.take(3000)

                // Si el agente envió una pregunta y entró en WAITING_FOR_REPLY, hibernar sin gastar tokens
                val currentStatus = _sessions.value.firstOrNull { it.id == sessionId }?.status
                if (currentStatus == SubAgentStatus.WAITING_FOR_REPLY) {
                    updateSession(sessionId) {
                        it.copy(
                            currentStep = "Esperando respuesta de ${it.waitingForMessageFrom ?: "otro agente"}",
                            checkpointNote = "En espera con contexto guardado",
                        )
                    }
                    persistSessions()
                    return
                }

                // Paso de VERIFICACIÓN antes de cerrar
                updateSession(sessionId) {
                    it.copy(
                        status = SubAgentStatus.VERIFYING,
                        currentStep = "Verificando resultado (${currentAttempt}/$maxAttempts)…",
                    )
                }
                persistSessions()

                val verifyIssue = verifyAttempt(
                    output = candidateSummary,
                    toolErrors = toolErrors,
                    toolsUsed = toolsUsed,
                    enableLoop = enableVerificationLoop,
                    goal = initial.goal,
                    role = initial.role,
                )

                if (verifyIssue == null) {
                    finalSummary = candidateSummary
                    finalVerified = true
                    break
                } else {
                    lastVerificationNote = verifyIssue
                    stepHistory += "Verificación falló ($currentAttempt/$maxAttempts): ${verifyIssue.take(80)}"
                    if (currentAttempt < maxAttempts && enableVerificationLoop) {
                        mailbox.send(
                            missionId = initial.clusterId ?: sessionId,
                            fromId = MAILBOX_RECIPIENT_SUPERVISOR,
                            toId = sessionId,
                            type = AgentMessageType.REVIEW_REQUEST,
                            payload = "La verificación detectó un problema: $verifyIssue. Corrige y reintenta.",
                            evidence = toolErrors.take(4),
                        ).let { mailbox.markProcessed(it.id) }
                        pendingFeedback = "La entrega anterior NO pasó verificación: $verifyIssue. Corrige el error y entrega evidencia verificada."
                        currentAttempt++
                        continue
                    } else {
                        finalSummary = candidateSummary
                        finalVerified = false
                        break
                    }
                }
            }

            if (!finalVerified) {
                throw IllegalStateException(
                    "Resultado no pasó verificación tras $currentAttempt/$maxAttempts intentos: $lastVerificationNote",
                )
            }

            val existingReport = _sessions.value.firstOrNull { it.id == sessionId }?.lastReport
            val report = existingReport ?: AgentReport(
                agentId = sessionId,
                missionId = initial.clusterId ?: sessionId,
                summary = finalSummary,
                verifiedOk = true,
                evidence = buildList {
                    if (toolsUsed.isNotEmpty()) add("Herramientas: ${toolsUsed.joinToString(", ")}")
                    if (artifacts.isNotEmpty()) add("Artefactos: ${artifacts.joinToString(", ")}")
                },
                artifacts = artifacts.toList(),
            )

            // Cerrar con evidencia real las subtareas esenciales restantes que hayan sido satisfechas por la entrega verificada
            val closingEvidence = buildString {
                if (toolsUsed.isNotEmpty()) append("tools=[${toolsUsed.joinToString(",")}] ")
                if (artifacts.isNotEmpty()) append("artefactos=[${artifacts.joinToString(",")}] ")
                append(finalSummary.lineSequence().firstOrNull().orEmpty().take(120))
            }.trim().ifBlank { "Entrega verificada" }
            activePlan.subtasks.filter { it.essential && it.status != SubtaskStatus.DONE && it.status != SubtaskStatus.BLOCKED }.forEach { st ->
                activePlan = AutonomousTaskPlanner.updateSubtask(
                    plan = activePlan,
                    subtaskId = st.id,
                    status = SubtaskStatus.DONE,
                    evidence = closingEvidence,
                    summary = "Verificado en cierre de intento $currentAttempt",
                )
            }
            val planReport = AutonomousTaskPlanner.verifyCompletion(activePlan)
            if (!planReport.verified) {
                throw IllegalStateException(planReport.summary)
            }
            activePlan = activePlan.copy(verified = true, blockerSummary = "")

            stepHistory += "Verificado y completado ($chosenProvider)"
            val completed = updateSession(sessionId) {
                it.copy(
                    status = SubAgentStatus.COMPLETED,
                    attemptCount = currentAttempt,
                    modelUsed = chosenModel.ifBlank { it.modelUsed },
                    providerUsed = chosenProvider.ifBlank { it.providerUsed },
                    routeReason = chosenReason.ifBlank { it.routeReason },
                    currentStep = "Completado y verificado (${planReport.completedEssential}/${planReport.totalEssential})",
                    steps = stepHistory.takeLast(16),
                    toolsUsed = toolsUsed.toList(),
                    artifacts = artifacts.toList(),
                    resultSummary = finalSummary,
                    lastReport = report,
                    completedCheckpoints = it.acceptanceCheckpoints,
                    checkpointNote = "Completado y verificado (${planReport.completedEssential}/${planReport.totalEssential} esenciales)",
                    planJson = AutonomousTaskPlanner.encode(activePlan),
                    blockerReason = "",
                    verified = true,
                    finishedAtMs = System.currentTimeMillis(),
                )
            }
            initial.taskId?.let { tid ->
                runCatching { taskUpdater(tid, "done", finalSummary.take(320)) }
            }
            runCatching {
                memoryAppender(
                    "Sub-agente ${initial.role.labelEs} [$chosenProvider] (${initial.goal.take(60)}): ${finalSummary.take(240)}",
                    "sub_agente_pc",
                )
            }
            hologramPoster(
                "[$sessionId] ${initial.role.labelEs} verificado",
                HoloLineKind.SUCCESS,
                null,
                finalSummary.lineSequence().firstOrNull()?.take(120),
            )
            // Solo emitir reporte directo a MUR si no pertenece a un clúster (el supervisor consolida el clúster)
            if (initial.clusterId == null && existingReport == null) {
                mailbox.send(
                    missionId = sessionId,
                    fromId = sessionId,
                    toId = MAILBOX_RECIPIENT_MUR,
                    type = AgentMessageType.REPORT,
                    payload = "[${initial.role.labelEs} completado] ${finalSummary.take(1200)}",
                    evidence = report.evidence,
                )
            }
            if (completed != null) onSessionFinished(completed)
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                stepHistory += "Cancelado"
                val cancelled = updateSession(sessionId) {
                    if (it.status == SubAgentStatus.CANCELLED) it
                    else it.copy(
                        status = SubAgentStatus.CANCELLED,
                        currentStep = "Cancelado",
                        steps = stepHistory.takeLast(16),
                        toolsUsed = toolsUsed.toList(),
                        artifacts = artifacts.toList(),
                        finishedAtMs = System.currentTimeMillis(),
                    )
                }
                initial.taskId?.let { tid ->
                    runCatching { taskUpdater(tid, "todo", "Sub-agente cancelado por el usuario o sistema.") }
                }
                hologramPoster("[$sessionId] Sub-agente cancelado", HoloLineKind.INFO, null, null)
                if (cancelled != null) onSessionFinished(cancelled)
            }
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Sub-agent $sessionId failed", e)
            val errMsg = e.message?.take(320).orEmpty().ifBlank { "Error inesperado en el sub-agente" }
            stepHistory += "Error: ${errMsg.take(80)}"
            val currentSession = _sessions.value.firstOrNull { it.id == sessionId }
            val totalCps = currentSession?.acceptanceCheckpoints.orEmpty()
            val completedCps = buildList {
                if (accumulatedToolErrors.isEmpty() && toolsUsed.isNotEmpty()) {
                    totalCps.firstOrNull()?.let { add(it) }
                }
                if (artifacts.isNotEmpty()) {
                    totalCps.filter { cp ->
                        val lower = cp.lowercase()
                        "archivo" in lower || "artefacto" in lower || "código" in lower
                    }.forEach { add(it) }
                }
                if (toolsUsed.any { it == "web_search" || it == "web_fetch" }) {
                    totalCps.filter { cp ->
                        val lower = cp.lowercase()
                        "datos" in lower || "fuente" in lower || "extracción" in lower
                    }.forEach { add(it) }
                }
            }.distinct()
            val remainingCps = totalCps - completedCps.toSet()
            // Registrar el bloqueo en la primera subtarea esencial pendiente sin perder las ya completadas
            val blockedTarget = AutonomousTaskPlanner.nextRunnableSubtasks(activePlan)
                .firstOrNull { it.essential }
                ?: activePlan.subtasks.firstOrNull { it.essential && it.status != SubtaskStatus.DONE }
            if (blockedTarget != null) {
                activePlan = AutonomousTaskPlanner.updateSubtask(
                    plan = activePlan,
                    subtaskId = blockedTarget.id,
                    status = SubtaskStatus.BLOCKED,
                    blockerReason = errMsg,
                )
            }
            activePlan = activePlan.copy(verified = false)
            val planReport = AutonomousTaskPlanner.verifyCompletion(activePlan)

            val failed = updateSession(sessionId) {
                it.copy(
                    status = SubAgentStatus.FAILED,
                    attemptCount = currentAttempt,
                    modelUsed = chosenModel.ifBlank { it.modelUsed },
                    providerUsed = chosenProvider.ifBlank { it.providerUsed },
                    currentStep = if (remainingCps.isNotEmpty()) {
                        "Bloqueada (${planReport.completedEssential}/${planReport.totalEssential} esenciales). Listo para reanudar."
                    } else "Bloqueada: ${errMsg.take(60)}",
                    steps = stepHistory.takeLast(16),
                    toolsUsed = toolsUsed.toList(),
                    artifacts = artifacts.toList(),
                    errorMessage = errMsg,
                    completedCheckpoints = completedCps,
                    checkpointNote = "Esenciales listos: ${planReport.completedEssential}/${planReport.totalEssential}. Bloqueo: ${errMsg.take(120)}",
                    planJson = AutonomousTaskPlanner.encode(activePlan),
                    blockerReason = errMsg,
                    verified = false,
                    finishedAtMs = System.currentTimeMillis(),
                )
            }
            initial.taskId?.let { tid ->
                // Mantenemos la tarea viva en progreso con puntos completados y restantes
                val taskNote = if (completedCps.isNotEmpty()) {
                    "[Progreso: ${completedCps.size}/${totalCps.size}] Restante: ${remainingCps.take(2).joinToString("; ")}. Pausa por: ${errMsg.take(100)}"
                } else {
                    "Sub-agente en pausa: ${errMsg.take(100)}. Listo para reanudar."
                }
                runCatching { taskUpdater(tid, "in_progress", taskNote) }
            }
            hologramPoster("[$sessionId] Tarea en pausa con puntos guardados", HoloLineKind.ERROR, null, errMsg.take(120))
            mailbox.send(
                missionId = initial.clusterId ?: sessionId,
                fromId = sessionId,
                toId = MAILBOX_RECIPIENT_MUR,
                type = AgentMessageType.ERROR,
                payload = "[${initial.role.labelEs} en pausa] ${initial.goal.take(90)} → $errMsg. ${completedCps.size}/${totalCps.size} hitos guardados.",
                evidence = listOf("Hitos guardados: ${completedCps.size}/${totalCps.size}", "Error: ${errMsg.take(100)}"),
            )
            if (failed != null) onSessionFinished(failed)
        } finally {
            activeJobs.remove(sessionId)
            persistSessions()
        }
    }

    /**
     * Verificador determinista de calidad, causalidad y errores antes de cerrar una sesión.
     * Retorna `null` si aprueba o el motivo exacto si debe reintentarse.
     */
    internal fun verifyAttempt(
        output: String,
        toolErrors: List<String>,
        toolsUsed: Set<String>,
        enableLoop: Boolean,
        goal: String = "",
        role: SubAgentRole = SubAgentRole.GENERAL,
    ): String? {
        if (!enableLoop) return null
        if (output.isBlank()) {
            return "El agente terminó sin contenido ni evidencia."
        }
        if (toolsUsed.isEmpty() && (
                role == SubAgentRole.CODER ||
                    role == SubAgentRole.WRITER ||
                    role == SubAgentRole.RESEARCHER ||
                    ActionGroundingVerifier.looksLikeActionRequest(goal) ||
                    ActionGroundingVerifier.containsActionClaim(output)
                )
        ) {
            return "Sin efecto no hay causa: anunciaste o cerraste la tarea sin ejecutar ninguna herramienta ni producir evidencia verificable."
        }
        val lower = output.lowercase()
        val hasResolvedMarker = "corregido" in lower || "resuelto" in lower || "funcionando" in lower || "exitoso" in lower || "sin error" in lower
        val rawUnresolvedError = toolErrors.isNotEmpty() && !hasResolvedMarker
        if (rawUnresolvedError) {
            return "Quedaron errores técnicos sin resolver: ${toolErrors.last().take(160)}"
        }
        if (ComplexityClassifier.looksLikeTechnicalError(output) && !hasResolvedMarker) {
            return "La salida contiene indicadores de error técnico sin resolver."
        }
        return null
    }

    fun markSessionEvaluated(sessionId: String) {
        updateSession(sessionId) { it.copy(evaluatedByMur = true) }
        persistSessions()
    }

    fun markClusterEvaluated(clusterId: String) {
        _sessions.update { list ->
            list.map { s -> if (s.clusterId == clusterId) s.copy(evaluatedByMur = true) else s }
        }
        persistSessions()
    }

    fun cancel(idOrQuery: String): String {
        val query = idOrQuery.trim()
        val live = _sessions.value.filter { it.status.isLive }
        if (live.isEmpty()) return "No hay sub-agentes activos en ejecución."

        val target = if (query.isEmpty()) {
            live.lastOrNull()
        } else {
            live.firstOrNull { it.id.equals(query, ignoreCase = true) }
                ?: live.firstOrNull { it.goal.contains(query, ignoreCase = true) }
        } ?: return "No encontré un sub-agente activo que coincida con \"$query\"."

        activeJobs[target.id]?.cancel(CancellationException("Cancelado a petición"))
        updateSession(target.id) {
            it.copy(
                status = SubAgentStatus.CANCELLED,
                currentStep = "Cancelado",
                finishedAtMs = System.currentTimeMillis(),
            )
        }
        persistSessions()
        return "Sub-agente ${target.id} (${target.role.labelEs}) cancelado."
    }

    fun status(idOrQuery: String = ""): String {
        val list = _sessions.value
        if (list.isEmpty()) return "No hay sub-agentes registrados todavía."
        val query = idOrQuery.trim()
        val target = if (query.isEmpty()) {
            list.lastOrNull { it.status.isLive } ?: list.last()
        } else {
            list.firstOrNull { it.id.equals(query, ignoreCase = true) }
                ?: list.lastOrNull { it.goal.contains(query, ignoreCase = true) }
        } ?: return "No encontré ningún sub-agente con \"$query\"."

        return buildString {
            appendLine("Sub-agente ${target.id} · ${target.role.labelEs} · ${target.complexityTier.labelEs} · Estado: ${target.status.labelEs} (intento ${target.attemptCount}/${target.maxAttempts})")
            appendLine("Objetivo: ${target.goal}")
            if (target.modelUsed.isNotBlank()) {
                val prov = target.providerUsed.ifBlank { "Clúster" }
                appendLine("Modelo asignado: [$prov] ${target.modelUsed} (${target.routeReason})")
            }
            appendLine("Paso actual: ${target.currentStep}")
            if (target.artifacts.isNotEmpty()) {
                appendLine("Artefactos: ${target.artifacts.joinToString(", ")}")
            }
            if (target.toolsUsed.isNotEmpty()) {
                appendLine("Herramientas usadas: ${target.toolsUsed.joinToString(", ")}")
            }
            if (target.resultSummary.isNotBlank()) {
                appendLine("Resultado:")
                appendLine(target.resultSummary.take(1800))
            }
            if (target.errorMessage.isNotBlank()) {
                appendLine("Error: ${target.errorMessage}")
            }
        }.trim()
    }

    fun listDigest(includeCompleted: Boolean = true): String {
        val list = _sessions.value.let { all ->
            if (includeCompleted) all else all.filter { it.status.isLive }
        }
        if (list.isEmpty()) {
            return if (includeCompleted) "No hay sub-agentes registrados." else "No hay sub-agentes corriendo ahora."
        }
        return buildString {
            appendLine("Sub-agentes en tu PC (${list.size}):")
            list.asReversed().take(10).forEach { s ->
                val detail = when (s.status) {
                    SubAgentStatus.COMPLETED -> s.resultSummary.lineSequence().firstOrNull().orEmpty().take(90)
                    SubAgentStatus.FAILED -> s.errorMessage.take(90)
                    SubAgentStatus.CANCELLED -> "cancelado"
                    else -> s.currentStep
                }
                val prov = if (s.providerUsed.isNotBlank()) "[${s.providerUsed}] " else ""
                appendLine("- [${s.id}] $prov${s.role.labelEs} · ${s.complexityTier.labelEs} (${s.status.labelEs} ${s.attemptCount}/${s.maxAttempts}): \"${s.goal.take(60)}\" → $detail")
            }
        }.trim()
    }

    /** Resumen compacto para el system prompt de MUR (sabe qué corre, espera o terminó). */
    fun activeSummaryForPrompt(): String {
        val all = _sessions.value
        val live = all.filter { it.status.isLive }
        val recentDone = all.filter {
            !it.status.isLive &&
                (System.currentTimeMillis() - (it.finishedAtMs ?: it.startedAtMs)) <= 15 * 60_000L
        }.takeLast(3)
        val unread = mailbox.unreadReportsForMur(limit = 5)

        if (live.isEmpty() && recentDone.isEmpty() && unread.isEmpty()) return ""
        return buildString {
            if (live.isNotEmpty()) {
                append("- Sub-agentes vivos en tu PC (${live.size}): ")
                append(live.joinToString("; ") { "${it.id} (${it.role.labelEs}, ${it.status.labelEs}): \"${it.goal.take(45)}\" [${it.currentStep}]" })
                append(".")
            }
            if (recentDone.isNotEmpty()) {
                if (isNotEmpty()) append("\n")
                append("- Sub-agentes recién cerrados: ")
                append(recentDone.joinToString("; ") { "${it.id} (${it.status.labelEs}): \"${it.goal.take(45)}\"" })
                append(" (usa agent_status si necesitas el detalle).")
            }
            if (unread.isNotEmpty()) {
                if (isNotEmpty()) append("\n")
                append("- Buzón pendiente para MUR (${unread.size} reportes/avisos): ")
                append(unread.joinToString("; ") { "${it.fromId} (${it.type.labelEs}): ${it.payload.take(60)}" })
            }
        }
    }

    fun clearFinished() {
        _sessions.update { list -> list.filter { it.status.isLive } }
        persistSessions()
    }

    fun pruneFinishedSessions(maxFinishedKept: Int): Int {
        var removed = 0
        _sessions.update { current ->
            val live = current.filter { it.status.isLive }
            val finished = current.filterNot { it.status.isLive }
            val keptFinished = finished.takeLast(maxFinishedKept.coerceAtLeast(0))
            val keptIds = (live + keptFinished).mapTo(HashSet()) { it.id }
            val result = current.filter { it.id in keptIds }
            removed = current.size - result.size
            result
        }
        if (removed > 0) persistSessions()
        return removed
    }

    fun shutdown() {
        persistSessions()
        scope.cancel()
    }

    private fun generateId(): String {
        val seq = idCounter.incrementAndGet()
        val stamp = java.lang.Long.toString(System.currentTimeMillis() and 0xFFFFF, 36)
        return "ag_${stamp}_$seq"
    }

    private fun upsertSession(session: SubAgentSession) {
        _sessions.update { current ->
            (current.filterNot { it.id == session.id } + session).takeLast(MAX_PERSISTED_SESSIONS)
        }
        persistSessions()
    }

    private fun updateSession(id: String, transform: (SubAgentSession) -> SubAgentSession): SubAgentSession? {
        var updated: SubAgentSession? = null
        _sessions.update { list ->
            list.map { s ->
                if (s.id == id) transform(s).also { updated = it } else s
            }
        }
        return updated
    }

    private fun persistSessions() {
        synchronized(persistLock) {
            runCatching {
                storageDir.mkdirs()
                val snapshot = _sessions.value.takeLast(MAX_PERSISTED_SESSIONS)
                val tmpFile = File(storageDir, "sub_agents.json.tmp")
                val payload = json.encodeToString(SubAgentSessionsWrapper(snapshot))
                tmpFile.writeText(payload)
                if (!tmpFile.renameTo(storageFile)) {
                    storageFile.writeText(payload)
                    tmpFile.delete()
                }
            }.onFailure { err ->
                Log.w(TAG, "Failed to persist sub-agent sessions", err)
            }
        }
    }

    private fun loadPersistedSessions(): List<SubAgentSession> {
        if (!storageFile.exists()) return emptyList()
        return runCatching {
            val loaded = json.decodeFromString<SubAgentSessionsWrapper>(storageFile.readText()).sessions
            loaded.map { s ->
                if (s.status == SubAgentStatus.RUNNING || s.status == SubAgentStatus.VERIFYING || s.status == SubAgentStatus.RETRYING) {
                    s.copy(
                        status = SubAgentStatus.QUEUED,
                        currentStep = "En cola para reanudar desde checkpoint",
                        checkpointNote = s.checkpointNote.ifBlank { "Interrumpido al cerrar la app; listo para reanudar." },
                    )
                } else s
            }
        }.getOrDefault(emptyList())
    }

    private fun describeStep(toolName: String, args: Map<String, JsonElement>): String {
        fun str(k: String) = (args[k] as? JsonPrimitive)?.content?.trim().orEmpty()
        return when (toolName) {
            "web_search" -> "Buscando: ${str("query").take(50)}"
            "web_fetch" -> "Leyendo web: ${str("url").take(50)}"
            "pc_file" -> "PC ${str("action")}: ${str("path").ifBlank { "disco" }}"
            "pc_run" -> "Ejecutando ${str("path")} en PC"
            "pc_doc" -> "Creando ${str("filename")}.${str("format").ifBlank { "docx" }}"
            "pc_ssh" -> "SSH ${str("target").ifBlank { "Linux" }}: ${str("command").take(40)}"
            "pc_machines" -> "Consultando máquinas Linux"
            "tasks_create", "tasks_update" -> "Actualizando tareas"
            "memory_write", "memory_doc" -> "Guardando en memoria"
            else -> "Ejecutando $toolName"
        }
    }

    private fun kindForTool(toolName: String): HoloLineKind = when (toolName) {
        "pc_file" -> HoloLineKind.FILE
        "pc_run", "pc_ssh" -> HoloLineKind.COMMAND
        "pc_doc" -> HoloLineKind.DOC
        else -> HoloLineKind.INFO
    }

    private fun buildRoleSystemPrompt(
        role: SubAgentRole,
        modelId: String,
        providerLabel: String,
        agentId: String,
        clusterId: String?,
    ): String {
        val roleInstructions = when (role) {
            SubAgentRole.RESEARCHER -> """
                Eres el sub-agente de INVESTIGACIÓN de MUR trabajando en segundo plano en su PC.
                - Usa `web_search` y `web_fetch` en varias pasadas si hace falta para contrastar datos, fechas, precios o documentación técnica.
                - Si la investigación produce un resumen largo o comparativa útil, guárdala también en un archivo Markdown con `pc_file(action="write", path=...)`.
            """.trimIndent()

            SubAgentRole.CODER -> """
                Eres el sub-agente PROGRAMADOR de MUR operando directamente en su PC (`pc_file`, `pc_run`, `pc_machines`, `pc_ssh`, `pc_install`).
                - Sigue siempre el ciclo real de ingeniería: escribe el código con `pc_file`, ejecútalo con `pc_run` (`.js` o `.sh` localmente, o `.py` con `machine=` si hay Linux conectado), lee la salida completa buscando `[error]` o `[código de salida: ...]`, corrige los fallos y vuelve a ejecutar hasta que funcione limpio.
                - En JavaScript de tu PC tienes `console.log`, `readFile`, `writeFile`, `listFiles`, `sleep`.
                - Si algo requiere Linux real y existe máquina configurada, verifica con `pc_machines` y usa `pc_ssh` o `pc_run(machine=...)`.
            """.trimIndent()

            SubAgentRole.WRITER -> """
                Eres el sub-agente REDACTOR DE DOCUMENTOS de MUR operando en su PC (`pc_file`, `pc_doc`, `web_search`).
                - Recopila o lee los datos necesarios desde la web o archivos del disco (`pc_file(action="read")`).
                - Estructura el contenido con títulos, subtítulos, listas y tablas limpias en Markdown y genera el documento final real con `pc_doc` (`.docx` o `.pdf`).
            """.trimIndent()

            SubAgentRole.MESSAGING -> """
                Eres el especialista de MENSAJERÍA de MUR.
                - Consulta `notifications_list` cuando falte el contexto y usa `notifications_reply` o `email_action` con honestidad. Nunca envíes a terceros sin instrucción explícita.
            """.trimIndent()

            SubAgentRole.MEDIA -> """
                Eres el especialista de NAVEGADOR Y MULTIMEDIA de MUR.
                - Usa `video_play` en una sola llamada para video/música y `browser_open`/`browser_interact` para páginas generales.
            """.trimIndent()

            SubAgentRole.PRESENTER -> """
                Eres el especialista de PRESENTACIONES de MUR.
                - Usa `presentation_generate` con diapositivas separadas por `---` e imágenes incrustadas offline verificadas antes de finalizar.
            """.trimIndent()

            SubAgentRole.SWARM -> """
                Eres el especialista de ENJAMBRE Y RED de MUR.
                - Usa `swarm_peers`, `swarm_peer_action` (`send`, `introduce`, `relationships`, etc.) y `circle_board` (`publish_directory`/`discover_directory`). Protege credenciales y datos privados, respeta la verificación SAS de nuevos pares y atribuye siempre al remitente real.
            """.trimIndent()

            SubAgentRole.SYSTEM -> """
                Eres el especialista de DISPOSITIVO Y AUTOGESTIÓN de MUR.
                - Usa `device_action`, `system_info`, `mur_settings` o `avatar_*`/`pose_*` sin desactivar Sentinel ni alterar permisos sin autorización.
            """.trimIndent()

            SubAgentRole.GENERAL -> """
                Eres un sub-agente autónomo de MUR trabajando en segundo plano sobre su PC.
                - Combina investigación web, archivos/programas en la PC (`pc_file`, `pc_run`, `pc_ssh`), documentos (`pc_doc`) y notas (`memory_write`) hasta completar el encargo de principio a fin.
            """.trimIndent()
        }

        val missionLabel = clusterId?.let { "Misión enjambre: $it." } ?: "Misión individual."
        return """
            $roleInstructions
            Identificador: $agentId · $missionLabel · Nodo asignado: [$providerLabel] ${modelId.ifBlank { "activo" }}.
            REGLAS OPERATIVAS Y DE COORDINACIÓN:
            - Trabajas en segundo plano sin bloquear la conversación principal de MUR con la persona.
            - Si necesitas datos de otro agente de tu misión, usa `agent_send(to_id=..., type="question", payload=...)`; al recibir respuesta te despertarás automáticamente.
            - Revisa mensajes dirigidos a ti con `agent_mailbox(mission_id="${clusterId ?: agentId}")`.
            - Al terminar, usa `agent_report(agent_id="$agentId", summary=..., verified_ok=true|false, evidence=..., artifacts=...)` para entregar reporte verificable que despierte a MUR.
            - NO pidas contraseñas ni inventes resultados: usa tus herramientas reales y reporta únicamente hechos verificados, rutas exactas de archivos creados y salidas reales de ejecución.
            - Tu respuesta final debe ser un resumen claro y directo en español (sin JSON de Director).
        """.trimIndent()
    }

    internal fun parseDecomposedSubtasks(raw: String, maxAgents: Int): List<Pair<SubAgentRole, String>> {
        val cleaned = raw.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val start = cleaned.indexOf('[')
        val end = cleaned.lastIndexOf(']')
        if (start < 0 || end <= start) return emptyList()
        return runCatching {
            val arr = JSONArray(cleaned.substring(start, end + 1))
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val role = SubAgentRole.fromId(obj.optString("role", "general"))
                    val subGoal = obj.optString("goal", "").trim()
                    if (subGoal.isNotEmpty()) add(role to subGoal)
                    if (size >= maxAgents) break
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun fallbackDecompose(goal: String, maxAgents: Int): List<Pair<SubAgentRole, String>> {
        val base = listOf(
            SubAgentRole.RESEARCHER to "Investiga información técnica, requisitos y mejores prácticas para: $goal",
            SubAgentRole.CODER to "Implementa, ejecuta y verifica en la PC las partes prácticas o scripts necesarios para: $goal",
            SubAgentRole.WRITER to "Sintetiza y documenta el resultado final estructurado para: $goal",
        )
        return base.take(maxAgents.coerceIn(2, 3))
    }

    companion object {
        private fun createContextHealthManager(
            context: Context,
            store: MurLocalStore,
        ): ModelClusterHealthManager {
            val registry = ModelRegistry(context)
            return ModelClusterHealthManager(
                storageDir = File(context.filesDir, "data"),
                onCatalogSynced = { mode, models ->
                    val currentPrefs = store.userPrefsFlow.first()
                    when (mode) {
                        BrainMode.GEMINI -> {
                            val selected = currentPrefs.geminiConfig.selectedModel
                                .takeIf { it in models }
                                ?: models.firstOrNull { "flash" in it.lowercase() }
                                ?: models.firstOrNull().orEmpty()
                            store.saveGeminiModels(models, selected)
                        }

                        BrainMode.OPENAI_COMPATIBLE -> {
                            val prioritized = ModelClusterHealthManager.prioritizeModelsForChat(
                                BrainMode.OPENAI_COMPATIBLE,
                                models,
                            )
                            val currentSelected = currentPrefs.openAiConfig.selectedModel
                            val selected = currentSelected
                                .takeIf {
                                    it.isNotBlank() &&
                                        it in prioritized &&
                                        !ModelClusterHealthManager.looksLikeImageOrNonChatModel(it)
                                }
                                ?: prioritized.firstOrNull { !ModelClusterHealthManager.looksLikeImageOrNonChatModel(it) }
                                ?: prioritized.firstOrNull().orEmpty()
                            store.saveOpenAiModels(prioritized, selected)
                        }

                        BrainMode.LOCAL -> Unit
                    }
                },
                onModelDeprecated = { mode, modelId ->
                    val currentPrefs = store.userPrefsFlow.first()
                    when (mode) {
                        BrainMode.GEMINI -> {
                            val remaining = currentPrefs.geminiConfig.availableModels
                                .filterNot { it.equals(modelId, ignoreCase = true) }
                            val nextSelected = if (currentPrefs.geminiConfig.selectedModel.equals(modelId, ignoreCase = true)) {
                                remaining.firstOrNull { "flash" in it.lowercase() }
                                    ?: remaining.firstOrNull()
                                    ?: GeminiApiConfig.DEFAULT_GEMINI_MODEL
                            } else {
                                currentPrefs.geminiConfig.selectedModel
                            }
                            store.saveGeminiModels(remaining, nextSelected)
                        }

                        BrainMode.OPENAI_COMPATIBLE -> {
                            registry.find(modelId)?.let { registry.remove(it.id) }
                            val remaining = currentPrefs.openAiConfig.availableModels
                                .filterNot { it.equals(modelId, ignoreCase = true) }
                            val nextSelected = if (currentPrefs.openAiConfig.selectedModel.equals(modelId, ignoreCase = true)) {
                                remaining.firstOrNull().orEmpty()
                            } else {
                                currentPrefs.openAiConfig.selectedModel
                            }
                            store.saveOpenAiModels(remaining, nextSelected)
                        }

                        BrainMode.LOCAL -> Unit
                    }
                },
            )
        }
    }
}
