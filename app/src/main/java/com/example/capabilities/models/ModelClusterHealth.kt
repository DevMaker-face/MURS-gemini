package com.example.capabilities.models

import android.util.Log
import com.example.data.GeminiRestClient
import com.example.data.MurUserPrefs
import com.example.data.OpenAiCompatibleClient
import com.example.domain.BrainMode
import com.example.domain.GeminiApiConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.net.URI

private const val TAG = "ModelClusterHealth"

@Serializable
enum class ModelHealthStatus(val labelEs: String) {
    HEALTHY("Activo"),
    DEGRADED("Lento / Fallo leve"),
    COOLDOWN("En pausa"),
    DEPRECATED("Obsoleto"),
    UNKNOWN("Sin verificar"),
}

@Serializable
data class ModelHealthRecord(
    val key: String,
    val mode: BrainMode,
    val provider: String,
    val modelId: String,
    val status: ModelHealthStatus = ModelHealthStatus.UNKNOWN,
    val latencyMs: Long = 0L,
    val consecutiveFailures: Int = 0,
    val cooldownUntilMs: Long = 0L,
    val lastCheckedAtMs: Long = 0L,
    val lastError: String = "",
    val supportsTools: Boolean = true,
    val accessRestricted: Boolean = false,
)

@Serializable
data class CatalogSyncMeta(
    val geminiLastSyncMs: Long = 0L,
    val openAiLastSyncMs: Long = 0L,
    val openAiBaseUrl: String = "",
)

@Serializable
private data class ClusterHealthStorage(
    val records: List<ModelHealthRecord> = emptyList(),
    val syncMeta: CatalogSyncMeta = CatalogSyncMeta(),
)

data class PingSweepReport(
    val probedCount: Int,
    val healthyCount: Int,
    val deprecatedPurged: List<String>,
    val cooldownCount: Int,
    val durationMs: Long,
) {
    fun toDigest(): String = buildString {
        append("Ping-pong completado en ${durationMs}ms: $healthyCount/$probedCount modelos vivos")
        if (cooldownCount > 0) append(", $cooldownCount en pausa temporal")
        if (deprecatedPurged.isNotEmpty()) {
            append(", ${deprecatedPurged.size} obsoletos eliminados (${deprecatedPurged.joinToString(", ")})")
        }
        append(".")
    }
}

interface ModelProbeGateway {
    suspend fun listGeminiModels(apiKey: String): Result<List<String>>
    suspend fun pingGeminiModel(apiKey: String, modelId: String): GeminiRestClient.PingOutcome
    suspend fun listOpenAiModels(baseUrl: String, apiKey: String): Result<List<String>>
    suspend fun pingOpenAiModel(baseUrl: String, apiKey: String, modelId: String): OpenAiCompatibleClient.PingOutcome
}

class DefaultModelProbeGateway(
    private val geminiClient: GeminiRestClient = GeminiRestClient(
        connectTimeoutMs = 8_000,
        readTimeoutMs = 10_000,
        turnTimeoutMs = 10_000L,
    ),
    private val openAiClient: OpenAiCompatibleClient = OpenAiCompatibleClient(
        connectTimeoutMs = 10_000,
        readTimeoutMs = 15_000,
        turnTimeoutMs = 15_000L,
    ),
) : ModelProbeGateway {
    override suspend fun listGeminiModels(apiKey: String): Result<List<String>> =
        geminiClient.fetchModels(apiKey)

    override suspend fun pingGeminiModel(apiKey: String, modelId: String): GeminiRestClient.PingOutcome =
        geminiClient.pingModel(apiKey = apiKey, modelId = modelId, timeoutMs = 6_000L)

    override suspend fun listOpenAiModels(baseUrl: String, apiKey: String): Result<List<String>> =
        openAiClient.fetchModels(baseUrl = baseUrl, apiKey = apiKey)

    override suspend fun pingOpenAiModel(
        baseUrl: String,
        apiKey: String,
        modelId: String,
    ): OpenAiCompatibleClient.PingOutcome =
        openAiClient.pingModel(baseUrl = baseUrl, apiKey = apiKey, modelId = modelId, timeoutMs = 12_000L)
}

/**
 * Gestor dinámico de salud del clúster de modelos (Gemini + NVIDIA / OpenAI-compatible):
 * - Sincroniza catálogos con TTL de 24 horas para mantener listas reales y actuales.
 * - Ejecuta sondeos ligeros ("ping-pong" de 1 token) antes o bajo demanda.
 * - Aplica Circuit Breaker con cooldown exponencial ante 429/5xx/timeouts.
 * - Marca como DEPRECATED y purga automáticamente modelos que devuelven 404/410 u obsoletos.
 */
class ModelClusterHealthManager(
    private val storageDir: File,
    private val gateway: ModelProbeGateway = DefaultModelProbeGateway(),
    private val onCatalogSynced: suspend (mode: BrainMode, models: List<String>) -> Unit = { _, _ -> },
    private val onModelDeprecated: suspend (mode: BrainMode, modelId: String) -> Unit = { _, _ -> },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }
    private val storageFile = File(storageDir, "model_cluster_health.json")
    private val fileLock = Any()

    /** Pool centralizado de credenciales múltiples por proveedor (rotación LRU + enfriamiento por cuota). */
    val keyPool = ApiKeyPoolManager(storageDir = storageDir, clockMs = clockMs)

    private var syncMeta: CatalogSyncMeta = CatalogSyncMeta()
    private val _records = MutableStateFlow<List<ModelHealthRecord>>(emptyList())
    val records: StateFlow<List<ModelHealthRecord>> = _records.asStateFlow()

    private val _isProbing = MutableStateFlow(false)
    val isProbing: StateFlow<Boolean> = _isProbing.asStateFlow()

    init {
        loadFromDisk()
    }

    fun snapshotMap(): Map<String, ModelHealthRecord> =
        _records.value.associateBy { it.key }

    fun recordFor(mode: BrainMode, modelId: String): ModelHealthRecord? {
        val k = keyFor(mode, modelId)
        return _records.value.firstOrNull { it.key == k }
    }

    fun isUsable(mode: BrainMode, modelId: String, nowMs: Long = clockMs()): Boolean {
        val rec = recordFor(mode, modelId) ?: return true
        return when (rec.status) {
            ModelHealthStatus.DEPRECATED -> false
            ModelHealthStatus.COOLDOWN -> nowMs >= rec.cooldownUntilMs
            else -> true
        }
    }

    fun needsPreFlightPing(mode: BrainMode, modelId: String, nowMs: Long = clockMs()): Boolean {
        val rec = recordFor(mode, modelId) ?: return true
        if (rec.status == ModelHealthStatus.UNKNOWN) return true
        if (rec.status == ModelHealthStatus.COOLDOWN && nowMs >= rec.cooldownUntilMs) return true
        return (nowMs - rec.lastCheckedAtMs) > PROBE_FRESH_TTL_MS
    }

    fun recordSuccess(
        mode: BrainMode,
        modelId: String,
        provider: String,
        latencyMs: Long,
        nowMs: Long = clockMs(),
    ): ModelHealthRecord {
        val cleanId = modelId.trim()
        val k = keyFor(mode, cleanId)
        val prev = recordFor(mode, cleanId)
        val updated = ModelHealthRecord(
            key = k,
            mode = mode,
            provider = provider,
            modelId = cleanId,
            status = ModelHealthStatus.HEALTHY,
            latencyMs = latencyMs.coerceAtLeast(1L),
            consecutiveFailures = 0,
            cooldownUntilMs = 0L,
            lastCheckedAtMs = nowMs,
            lastError = "",
            supportsTools = prev?.supportsTools ?: true,
            accessRestricted = false,
        )
        upsertRecord(updated)
        return updated
    }

    fun recordToolsUnsupported(
        mode: BrainMode,
        modelId: String,
        provider: String,
        nowMs: Long = clockMs(),
    ): ModelHealthRecord {
        val cleanId = modelId.trim()
        val k = keyFor(mode, cleanId)
        val prev = recordFor(mode, cleanId)
        val updated = (prev ?: ModelHealthRecord(
            key = k,
            mode = mode,
            provider = provider,
            modelId = cleanId,
            status = ModelHealthStatus.HEALTHY,
            lastCheckedAtMs = nowMs,
        )).copy(
            supportsTools = false,
            lastCheckedAtMs = nowMs,
        )
        upsertRecord(updated)
        return updated
    }

    fun rankedCandidates(
        mode: BrainMode,
        candidates: List<String>,
        requireTools: Boolean = false,
        nowMs: Long = clockMs(),
    ): List<String> {
        val distinct = candidates.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        return distinct
            .mapNotNull { modelId ->
                val rec = recordFor(mode, modelId)
                if (rec != null && rec.status == ModelHealthStatus.DEPRECATED) return@mapNotNull null
                val unusableNow = rec != null && rec.status == ModelHealthStatus.COOLDOWN && nowMs < rec.cooldownUntilMs
                val tierScore = when {
                    unusableNow -> -100
                    rec?.accessRestricted == true -> -80
                    requireTools && rec?.supportsTools == false -> -40
                    rec?.status == ModelHealthStatus.HEALTHY -> 50
                    rec == null || rec.status == ModelHealthStatus.UNKNOWN -> 20
                    else -> 5
                }
                val chatFitScore = chatModelSuitabilityScore(mode, modelId)
                val latencyBonus = rec?.latencyMs?.takeIf { it > 0L }?.let { ((5_000L - it).coerceAtLeast(0L) / 500L).toInt() } ?: 0
                Triple(modelId, tierScore * 10 + chatFitScore + latencyBonus, unusableNow)
            }
            .sortedByDescending { it.second }
            .map { it.first }
    }

    suspend fun recordFailure(
        mode: BrainMode,
        modelId: String,
        provider: String,
        httpCode: Int = 0,
        errorMessage: String = "",
        nowMs: Long = clockMs(),
    ): ModelHealthRecord {
        val cleanId = modelId.trim()
        val k = keyFor(mode, cleanId)
        val prev = recordFor(mode, cleanId)
        val nextFailures = (prev?.consecutiveFailures ?: 0) + 1
        val prevTools = prev?.supportsTools ?: true

        val updated = when {
            isPlanOrTierRestriction(httpCode, errorMessage) -> ModelHealthRecord(
                key = k,
                mode = mode,
                provider = provider,
                modelId = cleanId,
                status = ModelHealthStatus.COOLDOWN,
                latencyMs = prev?.latencyMs ?: 0L,
                consecutiveFailures = nextFailures,
                cooldownUntilMs = nowMs + TIER_COOLDOWN_MS,
                lastCheckedAtMs = nowMs,
                lastError = errorMessage.ifBlank { "No habilitado en el plan actual ($httpCode)" }.take(180),
                supportsTools = prevTools,
                accessRestricted = true,
            )

            isDeprecationFailure(httpCode, errorMessage) -> ModelHealthRecord(
                key = k,
                mode = mode,
                provider = provider,
                modelId = cleanId,
                status = ModelHealthStatus.DEPRECATED,
                latencyMs = prev?.latencyMs ?: 0L,
                consecutiveFailures = nextFailures,
                cooldownUntilMs = Long.MAX_VALUE,
                lastCheckedAtMs = nowMs,
                lastError = errorMessage.ifBlank { "HTTP $httpCode (obsoleto)" }.take(180),
                supportsTools = prevTools,
                accessRestricted = false,
            )

            isAuthFailure(httpCode, errorMessage) -> ModelHealthRecord(
                key = k,
                mode = mode,
                provider = provider,
                modelId = cleanId,
                status = ModelHealthStatus.COOLDOWN,
                latencyMs = prev?.latencyMs ?: 0L,
                consecutiveFailures = nextFailures,
                cooldownUntilMs = nowMs + AUTH_COOLDOWN_MS,
                lastCheckedAtMs = nowMs,
                lastError = errorMessage.ifBlank { "Error de autenticación ($httpCode)" }.take(180),
                supportsTools = prevTools,
                accessRestricted = prev?.accessRestricted ?: false,
            )

            isTransientFailure(httpCode, errorMessage) || nextFailures >= CIRCUIT_TRIP_THRESHOLD -> {
                val backoffShift = (nextFailures - 1).coerceIn(0, 3)
                val cooldownMs = (BASE_COOLDOWN_MS * (1L shl backoffShift)).coerceAtMost(MAX_COOLDOWN_MS)
                val tripNow = httpCode == 429 || nextFailures >= CIRCUIT_TRIP_THRESHOLD
                ModelHealthRecord(
                    key = k,
                    mode = mode,
                    provider = provider,
                    modelId = cleanId,
                    status = if (tripNow) ModelHealthStatus.COOLDOWN else ModelHealthStatus.DEGRADED,
                    latencyMs = prev?.latencyMs ?: 0L,
                    consecutiveFailures = nextFailures,
                    cooldownUntilMs = if (tripNow) nowMs + cooldownMs else 0L,
                    lastCheckedAtMs = nowMs,
                    lastError = errorMessage.ifBlank { "Fallo temporal ($httpCode)" }.take(180),
                    supportsTools = prevTools,
                    accessRestricted = false,
                )
            }

            else -> ModelHealthRecord(
                key = k,
                mode = mode,
                provider = provider,
                modelId = cleanId,
                status = ModelHealthStatus.DEGRADED,
                latencyMs = prev?.latencyMs ?: 0L,
                consecutiveFailures = nextFailures,
                cooldownUntilMs = 0L,
                lastCheckedAtMs = nowMs,
                lastError = errorMessage.take(180),
                supportsTools = prevTools,
                accessRestricted = false,
            )
        }

        upsertRecord(updated)
        if (updated.status == ModelHealthStatus.DEPRECATED) {
            runCatching { onModelDeprecated(mode, cleanId) }
                .onFailure { Log.w(TAG, "Failed deprecation purge callback for $cleanId", it) }
        }
        return updated
    }

    /**
     * Refresca dinámicamente el catálogo de Gemini y/o OpenAI/NVIDIA si el caché superó
     * el TTL de 24h, está vacío o cambió la URL base. Prioriza modelos activos de chat
     * y filtra solo modelos ya marcados obsoletos para la clave actual.
     */
    suspend fun syncCatalogIfStale(
        prefs: MurUserPrefs,
        force: Boolean = false,
        nowMs: Long = clockMs(),
    ) {
        syncCatalogAndReturnPrefs(prefs = prefs, force = force, nowMs = nowMs)
    }

    suspend fun syncCatalogAndReturnPrefs(
        prefs: MurUserPrefs,
        force: Boolean = false,
        nowMs: Long = clockMs(),
    ): MurUserPrefs {
        var effectivePrefs = prefs
        val deprecatedByKey = _records.value
            .filter { it.status == ModelHealthStatus.DEPRECATED }
            .map { it.key }
            .toSet()

        if (prefs.geminiConfig.apiKey.isNotBlank()) {
            val stale = force ||
                prefs.geminiConfig.availableModels.isEmpty() ||
                (nowMs - syncMeta.geminiLastSyncMs) >= CATALOG_TTL_MS
            if (stale) {
                gateway.listGeminiModels(prefs.geminiConfig.apiKey).onSuccess { fetched ->
                    val filtered = fetched.filterNot { keyFor(BrainMode.GEMINI, it) in deprecatedByKey }
                    val prioritized = if (filtered.isNotEmpty()) filtered else fetched
                    syncMeta = syncMeta.copy(geminiLastSyncMs = nowMs)
                    persist()
                    if (prioritized.isNotEmpty()) {
                        val chosen = effectivePrefs.geminiConfig.selectedModel
                            .takeIf { it in prioritized }
                            ?: prioritized.firstOrNull { "flash" in it.lowercase() }
                            ?: prioritized.first()
                        effectivePrefs = effectivePrefs.copy(
                            geminiConfig = effectivePrefs.geminiConfig.copy(
                                availableModels = prioritized,
                                selectedModel = chosen,
                            ),
                        )
                        runCatching { onCatalogSynced(BrainMode.GEMINI, prioritized) }
                    }
                }
            }
        }

        val normalizedBase = normalizeBaseUrl(prefs.openAiConfig.baseUrl)
        val hasOpenAiCreds = normalizedBase.isNotBlank() &&
            (prefs.openAiConfig.apiKey.isNotBlank() || isLocalUrl(normalizedBase))
        if (hasOpenAiCreds) {
            val baseChanged = syncMeta.openAiBaseUrl != normalizedBase
            val stale = force ||
                baseChanged ||
                prefs.openAiConfig.availableModels.isEmpty() ||
                (nowMs - syncMeta.openAiLastSyncMs) >= CATALOG_TTL_MS
            if (stale) {
                gateway.listOpenAiModels(normalizedBase, prefs.openAiConfig.apiKey).onSuccess { fetched ->
                    val prioritized = prioritizeModelsForChat(BrainMode.OPENAI_COMPATIBLE, fetched)
                    val filtered = prioritized.filterNot { keyFor(BrainMode.OPENAI_COMPATIBLE, it) in deprecatedByKey }
                    val finalModels = if (filtered.isNotEmpty()) filtered else prioritized
                    syncMeta = syncMeta.copy(
                        openAiLastSyncMs = nowMs,
                        openAiBaseUrl = normalizedBase,
                    )
                    persist()
                    if (finalModels.isNotEmpty()) {
                        val currentSel = effectivePrefs.openAiConfig.selectedModel
                        val chosen = when {
                            currentSel.isNotBlank() &&
                                currentSel in finalModels &&
                                !looksLikeImageOrNonChatModel(currentSel) -> currentSel
                            else -> finalModels.firstOrNull { !looksLikeImageOrNonChatModel(it) }
                                ?: finalModels.first()
                        }
                        effectivePrefs = effectivePrefs.copy(
                            openAiConfig = effectivePrefs.openAiConfig.copy(
                                availableModels = finalModels,
                                selectedModel = chosen,
                            ),
                        )
                        runCatching { onCatalogSynced(BrainMode.OPENAI_COMPATIBLE, finalModels) }
                    }
                }
            }
        }
        return effectivePrefs
    }

    /**
     * Sondeo puntual ("ping-pong") de un modelo antes de lanzarle una tarea pesada.
     */
    suspend fun probeCandidate(
        mode: BrainMode,
        modelId: String,
        prefs: MurUserPrefs,
    ): ModelHealthRecord {
        val cleanId = modelId.trim()
        val provider = providerLabelFor(mode, prefs.openAiConfig.baseUrl)
        return when (mode) {
            BrainMode.LOCAL -> recordSuccess(mode, cleanId, "Local", 1L)
            BrainMode.GEMINI -> {
                val outcome = gateway.pingGeminiModel(prefs.geminiConfig.apiKey, cleanId)
                if (outcome.healthy) {
                    recordSuccess(mode, cleanId, provider, outcome.latencyMs)
                } else {
                    recordFailure(mode, cleanId, provider, outcome.httpCode, outcome.message)
                }
            }

            BrainMode.OPENAI_COMPATIBLE -> {
                val outcome = gateway.pingOpenAiModel(
                    baseUrl = prefs.openAiConfig.baseUrl,
                    apiKey = prefs.openAiConfig.apiKey,
                    modelId = cleanId,
                )
                if (outcome.healthy) {
                    recordSuccess(mode, cleanId, provider, outcome.latencyMs)
                } else {
                    recordFailure(mode, cleanId, provider, outcome.httpCode, outcome.message)
                }
            }
        }
    }

    /**
     * Barrido "ping-pong" en paralelo (con concurrencia limitada para no afectar rendimiento móvil)
     * sobre los modelos principales de Gemini y NVIDIA/OpenAI para detectar modelos obsoletos (404/410)
     * o caídos y medir latencias reales.
     */
    suspend fun runPingPongSweep(
        prefs: MurUserPrefs,
        registeredModels: List<RegisteredModel> = emptyList(),
        forceCatalogRefresh: Boolean = false,
        maxModelsPerProvider: Int = DEFAULT_MAX_PROBE_PER_PROVIDER,
    ): PingSweepReport {
        val started = clockMs()
        _isProbing.value = true
        return try {
            val effectivePrefs = if (forceCatalogRefresh || prefs.openAiConfig.availableModels.isEmpty()) {
                syncCatalogAndReturnPrefs(prefs, force = forceCatalogRefresh, nowMs = started)
            } else {
                prefs
            }

            val targets = buildProbeTargets(effectivePrefs, registeredModels, maxModelsPerProvider)
            if (targets.isEmpty()) {
                return PingSweepReport(0, 0, emptyList(), 0, (clockMs() - started).coerceAtLeast(1L))
            }

            val semaphore = Semaphore(4)
            val results = coroutineScope {
                targets.map { (mode, modelId) ->
                    async {
                        semaphore.withPermit {
                            try {
                                probeCandidate(mode, modelId, prefs)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                recordFailure(
                                    mode = mode,
                                    modelId = modelId,
                                    provider = providerLabelFor(mode, prefs.openAiConfig.baseUrl),
                                    httpCode = 0,
                                    errorMessage = e.message ?: "Error de sondeo",
                                )
                            }
                        }
                    }
                }.awaitAll()
            }

            val deprecated = results
                .filter { it.status == ModelHealthStatus.DEPRECATED }
                .map { it.modelId }
            val healthy = results.count { it.status == ModelHealthStatus.HEALTHY }
            val cooldown = results.count { it.status == ModelHealthStatus.COOLDOWN }

            PingSweepReport(
                probedCount = results.size,
                healthyCount = healthy,
                deprecatedPurged = deprecated,
                cooldownCount = cooldown,
                durationMs = (clockMs() - started).coerceAtLeast(1L),
            )
        } finally {
            _isProbing.value = false
        }
    }

    fun resetCooldowns() {
        val now = clockMs()
        _records.update { list ->
            list.map { rec ->
                if (rec.status == ModelHealthStatus.COOLDOWN || rec.status == ModelHealthStatus.DEGRADED) {
                    rec.copy(
                        status = ModelHealthStatus.UNKNOWN,
                        consecutiveFailures = 0,
                        cooldownUntilMs = 0L,
                        lastCheckedAtMs = now,
                    )
                } else {
                    rec
                }
            }
        }
        persist()
    }

    fun clearDeprecated() {
        _records.update { list -> list.filterNot { it.status == ModelHealthStatus.DEPRECATED } }
        persist()
    }

    /**
     * Limpia el historial de salud y TTL de sincronización de un proveedor cuando
     * el usuario cambia su API Key o URL base, evitando que antiguos 404/obsoletos
     * bloqueen modelos válidos de la nueva cuenta.
     */
    fun clearProviderHealth(mode: BrainMode) {
        _records.update { list -> list.filterNot { it.mode == mode } }
        syncMeta = when (mode) {
            BrainMode.GEMINI -> syncMeta.copy(geminiLastSyncMs = 0L)
            BrainMode.OPENAI_COMPATIBLE -> syncMeta.copy(openAiLastSyncMs = 0L, openAiBaseUrl = "")
            BrainMode.LOCAL -> syncMeta
        }
        persist()
    }

    private fun buildProbeTargets(
        prefs: MurUserPrefs,
        registeredModels: List<RegisteredModel>,
        maxPerProvider: Int,
    ): List<Pair<BrainMode, String>> {
        val deprecatedKeys = _records.value
            .filter { it.status == ModelHealthStatus.DEPRECATED }
            .map { it.key }
            .toSet()

        val targets = linkedSetOf<Pair<BrainMode, String>>()

        if (prefs.geminiConfig.apiKey.isNotBlank()) {
            val geminiPool = buildList {
                prefs.geminiConfig.selectedModel.trim().takeIf { it.isNotBlank() }?.let(::add)
                addAll(prefs.geminiConfig.availableModels)
                add(GeminiApiConfig.DEFAULT_GEMINI_MODEL)
                add(GeminiApiConfig.FALLBACK_GEMINI_MODEL)
            }
                .map { it.trim().removePrefix("models/") }
                .filter { it.isNotBlank() && keyFor(BrainMode.GEMINI, it) !in deprecatedKeys }
                .distinct()
                .take(maxPerProvider)
            geminiPool.forEach { targets += BrainMode.GEMINI to it }
        }

        val normalizedBase = normalizeBaseUrl(prefs.openAiConfig.baseUrl)
        val hasOpenAiCreds = normalizedBase.isNotBlank() &&
            (prefs.openAiConfig.apiKey.isNotBlank() || isLocalUrl(normalizedBase))
        if (hasOpenAiCreds) {
            val regForProvider = registeredModels.filter {
                normalizeBaseUrl(it.baseUrl) == normalizedBase &&
                    !(it.capabilities.image && !it.capabilities.coding && !it.capabilities.text)
            }
            val rawOpenAiPool = buildList {
                prefs.openAiConfig.selectedModel.trim()
                    .takeIf { it.isNotBlank() && !looksLikeImageOrNonChatModel(it) }
                    ?.let(::add)
                regForProvider
                    .sortedByDescending { it.capabilities.codingScore }
                    .map { it.model }
                    .filterNot(::looksLikeImageOrNonChatModel)
                    .forEach(::add)
                addAll(prefs.openAiConfig.availableModels.filterNot(::looksLikeImageOrNonChatModel))
            }
                .map { it.trim() }
                .filter { it.isNotBlank() && keyFor(BrainMode.OPENAI_COMPATIBLE, it) !in deprecatedKeys }
                .distinct()

            val diversified = diversifyOpenAiProbeCandidates(rawOpenAiPool, maxPerProvider)
            diversified.forEach { targets += BrainMode.OPENAI_COMPATIBLE to it }
        }

        return targets.toList()
    }

    /**
     * Ordena por aptitud de chat y reparte las sondas entre distintas familias/publicadores
     * (meta, nvidia, deepseek-ai, qwen, mistralai, google, etc.) para descubrir múltiples
     * modelos reales activos en lugar de consumir todos los slots en los primeros alfabéticos.
     */
    internal fun diversifyOpenAiProbeCandidates(pool: List<String>, limit: Int): List<String> {
        if (pool.isEmpty() || limit <= 0) return emptyList()
        val scored = pool.map { modelId ->
            modelId to chatModelSuitabilityScore(BrainMode.OPENAI_COMPATIBLE, modelId)
        }.sortedByDescending { it.second }

        val active = scored.filter { it.second >= 0 }.map { it.first }
        val legacy = scored.filter { it.second < 0 }.map { it.first }

        fun roundRobinPick(items: List<String>, maxCount: Int): List<String> {
            if (items.isEmpty() || maxCount <= 0) return emptyList()
            val byVendor = LinkedHashMap<String, ArrayDeque<String>>()
            items.forEach { modelId ->
                val vendor = modelId.substringBefore('/', missingDelimiterValue = "default").lowercase()
                byVendor.getOrPut(vendor) { ArrayDeque() }.addLast(modelId)
            }
            val picked = ArrayList<String>(minOf(maxCount, items.size))
            while (picked.size < maxCount && byVendor.values.any { it.isNotEmpty() }) {
                for (queue in byVendor.values) {
                    if (picked.size >= maxCount) break
                    queue.removeFirstOrNull()?.let { picked += it }
                }
            }
            return picked
        }

        val activePicked = roundRobinPick(active, limit)
        return if (activePicked.size >= limit) {
            activePicked
        } else {
            activePicked + roundRobinPick(legacy, limit - activePicked.size)
        }
    }

    private fun upsertRecord(record: ModelHealthRecord) {
        _records.update { current ->
            (current.filterNot { it.key == record.key } + record).takeLast(MAX_HEALTH_RECORDS)
        }
        persist()
    }

    private fun persist() {
        synchronized(fileLock) {
            runCatching {
                storageDir.mkdirs()
                val snapshot = ClusterHealthStorage(
                    records = _records.value.takeLast(MAX_HEALTH_RECORDS),
                    syncMeta = syncMeta,
                )
                storageFile.writeText(json.encodeToString(snapshot))
            }.onFailure { err ->
                Log.w(TAG, "Failed to persist cluster health", err)
            }
        }
    }

    private fun loadFromDisk() {
        if (!storageFile.exists()) return
        runCatching {
            val loaded = json.decodeFromString<ClusterHealthStorage>(storageFile.readText())
            _records.value = loaded.records
            syncMeta = loaded.syncMeta
        }.onFailure { err ->
            Log.w(TAG, "Failed to read cluster health from disk", err)
        }
    }

    companion object {
        const val CATALOG_TTL_MS = 24 * 60 * 60 * 1000L
        const val PROBE_FRESH_TTL_MS = 10 * 60 * 1000L
        const val BASE_COOLDOWN_MS = 30_000L
        const val MAX_COOLDOWN_MS = 240_000L
        const val AUTH_COOLDOWN_MS = 60_000L
        const val TIER_COOLDOWN_MS = 60 * 60 * 1000L
        const val CIRCUIT_TRIP_THRESHOLD = 3
        const val DEFAULT_MAX_PROBE_PER_PROVIDER = 12
        private const val MAX_HEALTH_RECORDS = 160
        private val DEPRECATION_CODE_REGEX = Regex("\\b(404|410)\\b")

        fun keyFor(mode: BrainMode, modelId: String): String =
            "${mode.id}::${modelId.trim()}"

        fun providerLabelFor(mode: BrainMode, openAiBaseUrl: String): String = when (mode) {
            BrainMode.GEMINI -> "Gemini"
            BrainMode.LOCAL -> "Local"
            BrainMode.OPENAI_COMPATIBLE -> {
                val host = runCatching { URI(normalizeBaseUrl(openAiBaseUrl)).host }.getOrNull().orEmpty().lowercase()
                when {
                    "nvidia" in host -> "NVIDIA"
                    "openai.com" in host -> "OpenAI"
                    "openrouter" in host -> "OpenRouter"
                    "groq" in host -> "Groq"
                    "localhost" in host || "127.0.0.1" in host -> "Local"
                    host.isNotBlank() -> host
                    else -> "OpenAI-API"
                }
            }
        }

        fun isPlanOrTierRestriction(httpCode: Int, message: String): Boolean {
            val lower = message.lowercase()
            if (httpCode == 403 && ("model" in lower || "tier" in lower || "access" in lower || "enable" in lower || "billing" in lower || "public api" in lower)) {
                return true
            }
            if (httpCode == 404 && (
                    "not found for account" in lower ||
                        "function not found" in lower ||
                        "not enabled" in lower ||
                        "does not have access" in lower ||
                        "public api" in lower
                    )
            ) {
                return true
            }
            return listOf(
                "free_tier",
                "free tier",
                "limit: 0",
                "limit=0",
                "billing",
                "insufficient_quota",
                "requires a paid",
                "not enabled",
                "does not have access",
                "not found for account",
                "public api endpoints",
                "model is currently disabled",
                "quota exceeded for metric",
            ).any { it in lower }
        }

        fun isDeprecationFailure(httpCode: Int, message: String): Boolean {
            if (isPlanOrTierRestriction(httpCode, message)) return false
            if (httpCode == 410 || httpCode == 404) return true
            val lower = message.lowercase()
            if (DEPRECATION_CODE_REGEX.containsMatchIn(lower) || "model_not_found" in lower) return true
            if ("deprecated" in lower || "decommissioned" in lower || "retired" in lower ||
                "end of life" in lower || "no longer supported" in lower || "no longer available" in lower
            ) {
                return true
            }
            if ("does not exist" in lower || "not found" in lower || "not_found" in lower || "no encontrado" in lower) {
                return "model" in lower || "modelo" in lower || "endpoint" in lower
            }
            return false
        }

        fun isTransientFailure(httpCode: Int, message: String): Boolean {
            if (httpCode == 429 || httpCode in 500..599) return true
            val lower = message.lowercase()
            return "429" in lower || "500" in lower || "502" in lower || "503" in lower || "504" in lower ||
                "timeout" in lower || "timed out" in lower || "overloaded" in lower ||
                "rate limit" in lower || "quota" in lower || "unavailable" in lower || "connection" in lower
        }

        fun isAuthFailure(httpCode: Int, message: String): Boolean {
            if (httpCode == 401 || httpCode == 403) return true
            val lower = message.lowercase()
            return "401" in lower || "403" in lower || "unauthorized" in lower || "api key inválida" in lower
        }

        fun extractHttpCodeFromException(err: Throwable): Int {
            val msg = err.message.orEmpty()
            val match = Regex("\\b(400|401|403|404|410|422|429|500|502|503|504)\\b").find(msg)
            return match?.value?.toIntOrNull() ?: 0
        }

        fun prioritizeModelsForChat(mode: BrainMode, models: List<String>): List<String> {
            val distinct = models.map { it.trim() }.filter { it.isNotBlank() }.distinct()
            val chatOnly = distinct.filterNot(::looksLikeImageOrNonChatModel)
            val base = if (chatOnly.isNotEmpty()) chatOnly else distinct
            return base.sortedWith(
                compareByDescending<String> { chatModelSuitabilityScore(mode, it) }
                    .thenBy { it.lowercase() },
            )
        }

        fun chatModelSuitabilityScore(mode: BrainMode, modelId: String): Int {
            val lower = modelId.lowercase()
            if (looksLikeImageOrNonChatModel(lower)) return -100
            return when (mode) {
                BrainMode.GEMINI -> when {
                    "flash-lite" in lower && "-exp" !in lower && "preview" !in lower -> 40
                    "flash" in lower && "-exp" !in lower && "preview" !in lower -> 32
                    "flash" in lower -> 20
                    "pro" in lower && "-exp" !in lower && "preview" !in lower -> 10
                    else -> 2
                }
                BrainMode.OPENAI_COMPATIBLE -> when {
                    looksLikeLegacyRetiredNvidiaModel(lower) -> -25
                    "llama-4" in lower || "llama-3.3-70b" in lower -> 42
                    "nemotron" in lower && ("ultra" in lower || "super" in lower || "70b" in lower || "49b" in lower || "nano" in lower) -> 40
                    "deepseek-v3" in lower || "deepseek-v4" in lower || "deepseek-r1" in lower -> 38
                    "qwen3" in lower || "qwen2.5" in lower || "qwen-2.5" in lower -> 36
                    "llama-3.1-70b" in lower || "llama-3.1-405b" in lower -> 34
                    "mistral-small" in lower || "mistral-large" in lower || "devstral" in lower || "codestral" in lower -> 33
                    "kimi" in lower || "glm-4" in lower || "glm-5" in lower || "minimax" in lower || "gpt-oss" in lower -> 32
                    "gemma-3" in lower || "gemma-2" in lower -> 30
                    "llama-3.1-8b" in lower || "llama-3.2" in lower || "mistral" in lower || "phi-4" in lower -> 26
                    "instruct" in lower || "chat" in lower -> 18
                    "-exp" in lower || "preview" in lower -> 6
                    else -> 10
                }
                BrainMode.LOCAL -> 10
            }
        }

        private fun looksLikeLegacyRetiredNvidiaModel(lower: String): Boolean = listOf(
            "01-ai/yi-large",
            "adept/fuyu",
            "aisingapore/",
            "baichuan",
            "bigcode/starcoder",
            "databricks/dbrx",
            "upstage/solar-10.7b",
            "writer/palmyra-med",
        ).any { it in lower }

        private fun normalizeBaseUrl(rawUrl: String): String {
            var trimmed = rawUrl.trim().trimEnd('/')
            if (trimmed.isEmpty()) return ""
            if (!trimmed.startsWith("http://", true) && !trimmed.startsWith("https://", true)) {
                trimmed = (if (isLocalUrl(trimmed)) "http://" else "https://") + trimmed
            }
            val path = runCatching { URI(trimmed).path }.getOrNull().orEmpty()
            if (path.isBlank() || path == "/") trimmed = "$trimmed/v1"
            return trimmed.trimEnd('/')
        }

        private fun isLocalUrl(url: String): Boolean {
            val lower = url.lowercase()
            return "localhost" in lower || "127.0.0.1" in lower || "192.168." in lower || "10." in lower
        }

        fun looksLikeImageOrNonChatModel(name: String): Boolean {
            val lower = name.lowercase()
            return listOf(
                "embed", "flux", "sdxl", "stable-diffusion", "dall-e", "imagen",
                "rerank", "bge-", "whisper", "tts", "asr", "guard", "shield", "reward",
                "nemoguard", "deplot", "kosmos", "paligemma", "parse", "retriever",
                "correx", "nvclip", "e5-", "moderation", "canary", "parakeet", "riva",
                "neva", "fuyu", "starcoder", "native-audio",
            ).any { it in lower }
        }
    }
}
