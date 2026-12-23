package com.example.capabilities.models

import com.example.domain.BrainMode
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

@Serializable
enum class CredentialStatus(val labelEs: String) {
    HEALTHY("Disponible"),
    DEGRADED("Lenta / Fallo leve"),
    COOLDOWN("Cuota en pausa"),
    INVALID("Credencial inválida"),
}

@Serializable
data class CredentialHealthRecord(
    val keyId: String,
    val mode: BrainMode,
    val label: String,
    val maskedPreview: String,
    val status: CredentialStatus = CredentialStatus.HEALTHY,
    val cooldownUntilMs: Long = 0L,
    val consecutiveFailures: Int = 0,
    val requestCount: Int = 0,
    val successCount: Int = 0,
    val quotaHitCount: Int = 0,
    val lastUsedAtMs: Long = 0L,
    val lastError: String = "",
)

data class SelectedCredential(
    val keyId: String,
    val key: String,
    val label: String,
    val maskedPreview: String,
)

@Serializable
private data class PoolPersistenceWrapper(
    val records: List<CredentialHealthRecord> = emptyList(),
)

/**
 * Administrador inteligente de múltiples API keys y cuotas por proveedor.
 *
 * Características:
 * - Soporta múltiples credenciales por proveedor (incluyendo Gemini y proveedores OpenAI-compatible)
 *   sin guardar claves en texto plano en los logs ni en el archivo de telemetría (solo hash corto).
 * - Distribuye carga (LRU) entre credenciales válidas para evitar saturar una sola cuota.
 * - Detecta anticipadamente agotamiento de cuota (HTTP 429, RESOURCE_EXHAUSTED, quota exceeded,
 *   Retry-After), errores de servicio (5xx) y claves inválidas (401/403).
 * - Aplica backoff exponencial con enfriamiento independiente por credencial: una key agotada
 *   NO bloquea al resto del pool ni al proveedor.
 */
class ApiKeyPoolManager(
    storageDir: File? = null,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = ReentrantReadWriteLock()
    private val stateFile: File? = storageDir?.let { File(it, "api_key_pool_health.json") }
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val records = LinkedHashMap<String, CredentialHealthRecord>()

    init {
        loadFromDisk()
    }

    private fun loadFromDisk() {
        val f = stateFile ?: return
        if (!f.isFile) return
        val loaded = runCatching {
            json.decodeFromString<PoolPersistenceWrapper>(f.readText()).records
        }.getOrDefault(emptyList())
        lock.write {
            val now = clockMs()
            loaded.forEach { rec ->
                // Auto-liberar enfriamientos expirados al arrancar
                val normalized = if (rec.status == CredentialStatus.COOLDOWN && rec.cooldownUntilMs <= now) {
                    rec.copy(status = CredentialStatus.HEALTHY, consecutiveFailures = 0, cooldownUntilMs = 0L)
                } else rec
                records[rec.keyId] = normalized
            }
        }
    }

    private fun persistLocked() {
        val f = stateFile ?: return
        runCatching {
            f.parentFile?.mkdirs()
            val payload = json.encodeToString(PoolPersistenceWrapper(records.values.toList()))
            val tmp = File(f.parentFile, "${f.name}.tmp")
            tmp.writeText(payload)
            if (!tmp.renameTo(f)) {
                f.writeText(payload)
                tmp.delete()
            }
        }
    }

    /**
     * Selecciona la mejor credencial válida para [mode] entre [configuredKeys].
     * Prioriza:
     * 1. Credenciales `HEALTHY` o `DEGRADED` cuyo `cooldownUntilMs <= now`.
     * 2. Excluye las que estén en [excludeKeyIds] o marcadas `INVALID`.
     * 3. Ordena por menor uso reciente (LRU) y menor tasa de fallos recientes para equilibrar cuota.
     */
    fun selectBestCredential(
        mode: BrainMode,
        configuredKeys: List<String>,
        excludeKeyIds: Set<String> = emptySet(),
    ): SelectedCredential? {
        val cleanKeys = normalizeKeyList(configuredKeys)
        if (cleanKeys.isEmpty()) return null
        val now = clockMs()

        return lock.write {
            val candidates = cleanKeys.mapIndexed { idx, rawKey ->
                val id = computeKeyId(mode, rawKey)
                val existing = records[id]
                val label = "Key #${idx + 1}"
                val masked = maskKey(rawKey)
                val rec = when {
                    existing == null -> CredentialHealthRecord(
                        keyId = id,
                        mode = mode,
                        label = label,
                        maskedPreview = masked,
                    ).also { records[id] = it }

                    existing.status == CredentialStatus.COOLDOWN && existing.cooldownUntilMs <= now -> {
                        existing.copy(
                            status = CredentialStatus.DEGRADED,
                            cooldownUntilMs = 0L,
                            label = label,
                            maskedPreview = masked,
                        ).also { records[id] = it }
                    }

                    else -> existing.copy(label = label, maskedPreview = masked).also { records[id] = it }
                }
                Triple(rawKey, rec, idx)
            }

            val usable = candidates.filter { (_, rec, _) ->
                rec.keyId !in excludeKeyIds &&
                    rec.status != CredentialStatus.INVALID &&
                    !(rec.status == CredentialStatus.COOLDOWN && rec.cooldownUntilMs > now)
            }

            val picked = usable.minWithOrNull(
                compareBy<Triple<String, CredentialHealthRecord, Int>>(
                    { statusRank(it.second.status) },
                    { it.second.consecutiveFailures },
                    { it.second.lastUsedAtMs },
                    { it.third },
                ),
            ) ?: return@write null

            val updatedRec = picked.second.copy(
                requestCount = picked.second.requestCount + 1,
                lastUsedAtMs = now,
            )
            records[updatedRec.keyId] = updatedRec
            persistLocked()

            SelectedCredential(
                keyId = updatedRec.keyId,
                key = picked.first,
                label = updatedRec.label,
                maskedPreview = updatedRec.maskedPreview,
            )
        }
    }

    /** Devuelve cuántos candidatos saludables/no-enfriados quedan disponibles en el pool. */
    fun availableCount(mode: BrainMode, configuredKeys: List<String>, excludeKeyIds: Set<String> = emptySet()): Int {
        val cleanKeys = normalizeKeyList(configuredKeys)
        if (cleanKeys.isEmpty()) return 0
        val now = clockMs()
        return lock.read {
            cleanKeys.count { rawKey ->
                val id = computeKeyId(mode, rawKey)
                if (id in excludeKeyIds) return@count false
                val rec = records[id] ?: return@count true
                rec.status != CredentialStatus.INVALID &&
                    !(rec.status == CredentialStatus.COOLDOWN && rec.cooldownUntilMs > now)
            }
        }
    }

    /** Registra un uso exitoso y rehabilita la credencial si estaba degradada. */
    fun recordSuccess(mode: BrainMode, rawKey: String) {
        val clean = rawKey.trim()
        if (clean.isEmpty()) return
        val id = computeKeyId(mode, clean)
        val now = clockMs()
        lock.write {
            val prev = records[id] ?: CredentialHealthRecord(
                keyId = id,
                mode = mode,
                label = "Key",
                maskedPreview = maskKey(clean),
            )
            records[id] = prev.copy(
                status = CredentialStatus.HEALTHY,
                consecutiveFailures = 0,
                cooldownUntilMs = 0L,
                successCount = prev.successCount + 1,
                lastUsedAtMs = now,
                lastError = "",
            )
            persistLocked()
        }
    }

    /**
     * Registra un fallo sobre una credencial específica.
     * Si es 429/cuota agotada, entra en `COOLDOWN` respetando [retryAfterSec] o backoff exponencial.
     * Si es 401/clave revocada, se marca `INVALID` para no volver a perder rondas en ella.
     */
    fun recordFailure(
        mode: BrainMode,
        rawKey: String,
        httpCode: Int,
        errorMessage: String,
        retryAfterSec: Long? = null,
    ): CredentialHealthRecord {
        val clean = rawKey.trim()
        val id = computeKeyId(mode, clean.ifEmpty { "empty" })
        val now = clockMs()
        val lower = errorMessage.lowercase()
        val isQuota = httpCode == 429 ||
            "resource_exhausted" in lower ||
            "quota" in lower ||
            "rate limit" in lower ||
            "rate_limit" in lower ||
            "too many requests" in lower ||
            "cuota" in lower ||
            "exceeded" in lower
        val isAuthInvalid = httpCode == 401 ||
            (httpCode == 400 && ("api_key_invalid" in lower || "api key not valid" in lower)) ||
            "api key inválida" in lower ||
            "invalid api key" in lower ||
            "unauthorized" in lower
        val isServiceDown = httpCode in 500..599 ||
            "overloaded" in lower ||
            "unavailable" in lower ||
            "timeout" in lower

        return lock.write {
            val prev = records[id] ?: CredentialHealthRecord(
                keyId = id,
                mode = mode,
                label = "Key",
                maskedPreview = maskKey(clean),
            )
            val nextFailures = prev.consecutiveFailures + 1
            val updated = when {
                isAuthInvalid -> prev.copy(
                    status = CredentialStatus.INVALID,
                    consecutiveFailures = nextFailures,
                    cooldownUntilMs = now + INVALID_KEY_QUARANTINE_MS,
                    lastError = errorMessage.ifBlank { "Credencial inválida ($httpCode)" }.take(160),
                )

                isQuota -> {
                    val isDaily = "per day" in lower || "daily" in lower || "rpd" in lower || "diaria" in lower
                    val backoffMs = when {
                        retryAfterSec != null && retryAfterSec > 0L ->
                            (retryAfterSec * 1_000L).coerceIn(5_000L, MAX_QUOTA_COOLDOWN_MS)
                        isDaily -> DAILY_QUOTA_COOLDOWN_MS
                        else -> (BASE_QUOTA_COOLDOWN_MS * (1L shl (nextFailures - 1).coerceIn(0, 4)))
                            .coerceAtMost(MAX_QUOTA_COOLDOWN_MS)
                    }
                    prev.copy(
                        status = CredentialStatus.COOLDOWN,
                        consecutiveFailures = nextFailures,
                        quotaHitCount = prev.quotaHitCount + 1,
                        cooldownUntilMs = now + backoffMs,
                        lastError = errorMessage.ifBlank { "Cuota agotada ($httpCode)" }.take(160),
                    )
                }

                isServiceDown || nextFailures >= DEGRADED_TO_COOLDOWN_THRESHOLD -> {
                    val cooldownMs = (SERVICE_COOLDOWN_MS * (1L shl (nextFailures - 1).coerceIn(0, 3)))
                        .coerceAtMost(MAX_SERVICE_COOLDOWN_MS)
                    prev.copy(
                        status = if (nextFailures >= 2) CredentialStatus.COOLDOWN else CredentialStatus.DEGRADED,
                        consecutiveFailures = nextFailures,
                        cooldownUntilMs = if (nextFailures >= 2) now + cooldownMs else 0L,
                        lastError = errorMessage.ifBlank { "Servicio degradado ($httpCode)" }.take(160),
                    )
                }

                else -> prev.copy(
                    status = CredentialStatus.DEGRADED,
                    consecutiveFailures = nextFailures,
                    lastError = errorMessage.take(160),
                )
            }
            records[id] = updated
            persistLocked()
            updated
        }
    }

    /** Reactiva manualmente todas las credenciales de un proveedor (p. ej. tras renovar cuota). */
    fun resetProvider(mode: BrainMode) {
        lock.write {
            val keysToReset = records.filterValues { it.mode == mode }.keys.toList()
            keysToReset.forEach { k ->
                records[k]?.let {
                    records[k] = it.copy(
                        status = CredentialStatus.HEALTHY,
                        consecutiveFailures = 0,
                        cooldownUntilMs = 0L,
                        lastError = "",
                    )
                }
            }
            persistLocked()
        }
    }

    /** Resumen legible de salud de las credenciales para UI o diagnósticos. */
    fun snapshot(mode: BrainMode, configuredKeys: List<String>): List<CredentialHealthRecord> {
        val cleanKeys = normalizeKeyList(configuredKeys)
        val now = clockMs()
        return lock.read {
            cleanKeys.mapIndexed { idx, raw ->
                val id = computeKeyId(mode, raw)
                val existing = records[id]
                if (existing != null) {
                    val effStatus = if (existing.status == CredentialStatus.COOLDOWN && existing.cooldownUntilMs <= now) {
                        CredentialStatus.HEALTHY
                    } else existing.status
                    existing.copy(label = "Key #${idx + 1}", maskedPreview = maskKey(raw), status = effStatus)
                } else {
                    CredentialHealthRecord(
                        keyId = id,
                        mode = mode,
                        label = "Key #${idx + 1}",
                        maskedPreview = maskKey(raw),
                        status = CredentialStatus.HEALTHY,
                    )
                }
            }
        }
    }

    fun digest(mode: BrainMode, configuredKeys: List<String>): String {
        val list = snapshot(mode, configuredKeys)
        if (list.isEmpty()) return "Sin credenciales configuradas"
        val healthy = list.count { it.status == CredentialStatus.HEALTHY || it.status == CredentialStatus.DEGRADED }
        val cooling = list.count { it.status == CredentialStatus.COOLDOWN }
        val invalid = list.count { it.status == CredentialStatus.INVALID }
        return buildString {
            append("${mode.name}: $healthy/${list.size} activas")
            if (cooling > 0) append(", $cooling en pausa de cuota")
            if (invalid > 0) append(", $invalid inválidas")
        }
    }

    private fun statusRank(status: CredentialStatus): Int = when (status) {
        CredentialStatus.HEALTHY -> 0
        CredentialStatus.DEGRADED -> 1
        CredentialStatus.COOLDOWN -> 2
        CredentialStatus.INVALID -> 3
    }

    companion object {
        private const val BASE_QUOTA_COOLDOWN_MS = 35_000L
        private const val MAX_QUOTA_COOLDOWN_MS = 10 * 60_000L
        private const val DAILY_QUOTA_COOLDOWN_MS = 30 * 60_000L
        private const val SERVICE_COOLDOWN_MS = 20_000L
        private const val MAX_SERVICE_COOLDOWN_MS = 3 * 60_000L
        private const val INVALID_KEY_QUARANTINE_MS = 60 * 60_000L
        private const val DEGRADED_TO_COOLDOWN_THRESHOLD = 2

        /** Normaliza y separa múltiples claves (acepta comas, punto y coma, o saltos de línea). */
        fun parseKeys(raw: String, extras: List<String> = emptyList()): List<String> {
            val fromRaw = raw.split(Regex("[,;\\n\\r]+"))
                .map { cleanSingleKey(it) }
            val fromExtras = extras.flatMap { it.split(Regex("[,;\\n\\r]+")) }
                .map { cleanSingleKey(it) }
            return (fromRaw + fromExtras)
                .filter { it.isNotBlank() }
                .distinct()
        }

        fun normalizeKeyList(keys: List<String>): List<String> =
            keys.flatMap { it.split(Regex("[,;\\n\\r]+")) }
                .map { cleanSingleKey(it) }
                .filter { it.isNotBlank() }
                .distinct()

        private fun cleanSingleKey(raw: String): String {
            var s = raw.trim().trim('"', '\'')
            if (s.startsWith("Bearer ", ignoreCase = true)) {
                s = s.substring(7).trim()
            }
            return s
        }

        fun maskKey(raw: String): String {
            val clean = cleanSingleKey(raw)
            return when {
                clean.isEmpty() -> "(vacía)"
                clean.length <= 8 -> "••••"
                else -> "${clean.take(4)}…${clean.takeLast(4)}"
            }
        }

        fun computeKeyId(mode: BrainMode, rawKey: String): String {
            val clean = cleanSingleKey(rawKey)
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("${mode.id}:$clean".toByteArray(Charsets.UTF_8))
            val hex = digest.take(6).joinToString("") { "%02x".format(it) }
            return "${mode.id}_$hex"
        }

        /** Extrae un sugerido `retry after X seconds` o `retryDelay` de un cuerpo de error JSON/HTTP. */
        fun extractRetryAfterSeconds(errorBody: String): Long? {
            val body = errorBody.trim()
            if (body.isEmpty()) return null
            Regex("retry(?:\\s+in|Delay\"?\\s*[:=]\\s*\"?)\\s*(\\d+(?:\\.\\d+)?)\\s*s", RegexOption.IGNORE_CASE)
                .find(body)
                ?.groupValues
                ?.getOrNull(1)
                ?.toDoubleOrNull()
                ?.let { return kotlin.math.ceil(it).toLong().coerceAtLeast(1L) }
            Regex("retry-after\\s*[:=]\\s*(\\d+)", RegexOption.IGNORE_CASE)
                .find(body)
                ?.groupValues
                ?.getOrNull(1)
                ?.toLongOrNull()
                ?.let { return it.coerceAtLeast(1L) }
            return null
        }

        fun isQuotaOrRateLimitError(httpCode: Int, errorMessage: String): Boolean {
            if (httpCode == 429) return true
            val lower = errorMessage.lowercase()
            return "resource_exhausted" in lower ||
                "quota" in lower ||
                "rate limit" in lower ||
                "rate_limit" in lower ||
                "too many requests" in lower ||
                "cuota" in lower
        }
    }
}
