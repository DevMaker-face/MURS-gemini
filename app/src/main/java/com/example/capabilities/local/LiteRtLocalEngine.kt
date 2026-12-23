package com.example.capabilities.local

import android.content.ComponentCallbacks2
import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.SamplerConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "LiteRtLocalEngine"
private const val CONFIG_FILE_NAME = "litert_local_config.json"
private const val MAX_REDIRECTS = 6
private const val DEFAULT_SYSTEM_PROMPT =
    "Eres MUR, un asistente personal cercano y útil que ahora funciona en modo local sin conexión dentro del teléfono. " +
        "Responde siempre en español claro, breve y natural (máximo 3 frases salvo que pidan más detalle). " +
        "No inventes resultados de búsquedas en internet ni digas que ejecutaste acciones externas si no hay red."

/** Catálogo oficial de modelos LiteRT-LM (.litertlm) verificados para CPU y GPU en 0.20.1. */
@Serializable
data class LocalLlmModelSpec(
    val id: String,
    val displayName: String,
    val fileName: String,
    val downloadUrl: String,
    val fallbackUrls: List<String> = emptyList(),
    val approxSizeLabel: String,
    val minExpectedBytes: Long,
    val recommendedRamNote: String,
    val summary: String,
)

object LocalLlmCatalog {
    const val ID_QWEN3_06B = "qwen3_0_6b"
    const val ID_QWEN25_15B = "qwen2_5_1_5b"
    const val ID_GEMMA4_E2B = "gemma_4_e2b"
    const val ID_CUSTOM = "custom_local"

    val models: List<LocalLlmModelSpec> = listOf(
        LocalLlmModelSpec(
            id = ID_QWEN3_06B,
            displayName = "Qwen3 0.6B (Rápido)",
            fileName = "Qwen3-0.6B.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/Qwen3-0.6B/resolve/main/Qwen3-0.6B.litertlm",
            fallbackUrls = listOf(
                "https://hf.co/litert-community/Qwen3-0.6B/resolve/main/Qwen3-0.6B.litertlm",
            ),
            approxSizeLabel = "~614 MB",
            minExpectedBytes = 100L * 1024L * 1024L,
            recommendedRamNote = "RAM mínima ~1.5 GB libre",
            summary = "Ultra ligero y veloz en CPU/GPU para respuestas breves e intenciones sin saturar memoria.",
        ),
        LocalLlmModelSpec(
            id = ID_QWEN25_15B,
            displayName = "Qwen2.5 1.5B (Equilibrado)",
            fileName = "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm",
            fallbackUrls = listOf(
                "https://hf.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm",
            ),
            approxSizeLabel = "~1.6 GB",
            minExpectedBytes = 1_100L * 1024L * 1024L,
            recommendedRamNote = "RAM recomendada ~2.5+ GB libre",
            summary = "Mejor equilibrio coherencia/recursos en 8 GB RAM: español sólido, contexto 4K y buen seguimiento de acciones.",
        ),
        LocalLlmModelSpec(
            id = ID_GEMMA4_E2B,
            displayName = "Gemma 4 E2B IT",
            fileName = "gemma-4-E2B-it.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
            fallbackUrls = listOf(
                "https://hf.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
            ),
            approxSizeLabel = "~2.6 GB",
            minExpectedBytes = 500L * 1024L * 1024L,
            recommendedRamNote = "RAM recomendada ~3.5+ GB libre",
            summary = "Máxima calidad conversacional local (requiere LiteRT-LM 0.20+ y mayor espacio libre).",
        ),
    )

    fun byId(id: String): LocalLlmModelSpec? = models.firstOrNull { it.id == id }

    /** Huella estimada en RAM (MB) para respetar el presupuesto de < 2.5 GB en dispositivos de 8 GB. */
    fun estimatedRamMb(modelId: String): Long = when (modelId) {
        ID_QWEN3_06B -> 750L
        ID_QWEN25_15B -> 1_800L
        ID_GEMMA4_E2B -> 1_850L
        else -> 1_800L
    }
}

enum class LocalLlmStatus(val labelEs: String) {
    NOT_INSTALLED("No instalado"),
    DOWNLOADING("Descargando"),
    LOADING("Cargando en RAM"),
    READY("Listo en local"),
    UNLOADED("En disco (RAM libre)"),
    ERROR("Error"),
}

data class LocalLlmState(
    val selectedModelId: String = LocalLlmCatalog.ID_QWEN3_06B,
    val modelLabel: String = LocalLlmCatalog.models.first().displayName,
    val installedFilePath: String = "",
    val installedSizeBytes: Long = 0L,
    val installedModelIds: Set<String> = emptySet(),
    val status: LocalLlmStatus = LocalLlmStatus.NOT_INSTALLED,
    val downloadProgress: Float = 0f,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val backendUsed: String = "",
    val preferGpu: Boolean = true,
    val autoFallbackEnabled: Boolean = true,
    val errorMessage: String? = null,
    val lastLatencyMs: Long = 0L,
) {
    val isInstalled: Boolean get() = installedFilePath.isNotBlank() && status != LocalLlmStatus.NOT_INSTALLED
    val isReady: Boolean get() = status == LocalLlmStatus.READY
    val isBusy: Boolean get() = status == LocalLlmStatus.DOWNLOADING || status == LocalLlmStatus.LOADING
}

@Serializable
private data class LocalLlmConfig(
    val selectedModelId: String = LocalLlmCatalog.ID_QWEN3_06B,
    val customFilePath: String = "",
    val preferGpu: Boolean = true,
    val autoFallbackEnabled: Boolean = true,
)

/**
 * Abstracción ligera sobre la API nativa de LiteRT-LM para permitir pruebas unitarias
 * deterministas sin cargar librerías nativas `.so` en JVM.
 */
interface LiteRtSession {
    val backendLabel: String
    suspend fun generate(prompt: String, systemPrompt: String, freshConversation: Boolean = true): String
    fun resetConversation() = Unit
    fun cancelActiveGeneration()
    fun closeOnce()
}

interface LiteRtRuntimeAdapter {
    fun openSession(
        modelPath: String,
        cacheDir: String,
        systemPrompt: String,
        useGpu: Boolean,
    ): LiteRtSession
}

private fun localSamplerConfig(): SamplerConfig = SamplerConfig(
    topK = 40,
    topP = 0.92,
    temperature = 0.7,
)

class AndroidLiteRtRuntimeAdapter : LiteRtRuntimeAdapter {
    override fun openSession(
        modelPath: String,
        cacheDir: String,
        systemPrompt: String,
        useGpu: Boolean,
    ): LiteRtSession {
        val backend = if (useGpu) Backend.GPU() else Backend.CPU()
        val config = EngineConfig(
            modelPath = modelPath,
            backend = backend,
            cacheDir = cacheDir,
        )
        // Solo guardamos la referencia después de que initialize() retorne con éxito.
        val engine = Engine(config)
        engine.initialize()
        val convConfig = ConversationConfig(
            systemInstruction = Contents.of(systemPrompt),
            samplerConfig = localSamplerConfig(),
        )
        val conversation = try {
            engine.createConversation(convConfig)
        } catch (e: Throwable) {
            runCatching { engine.close() }
            throw e
        }
        return AndroidLiteRtSession(
            engine = engine,
            initialConversation = conversation,
            currentSystemPrompt = systemPrompt,
            backendLabel = if (useGpu) "GPU" else "CPU",
        )
    }
}

private class AndroidLiteRtSession(
    private val engine: Engine,
    initialConversation: Conversation,
    private var currentSystemPrompt: String,
    override val backendLabel: String,
) : LiteRtSession {
    private var conversation: Conversation? = initialConversation
    private val closed = AtomicBoolean(false)
    private val generating = AtomicBoolean(false)

    private fun recreateConversation(systemPrompt: String): Conversation {
        runCatching { conversation?.close() }
        conversation = null
        val targetSystem = systemPrompt.ifBlank { DEFAULT_SYSTEM_PROMPT }
        val fresh = engine.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(targetSystem),
                samplerConfig = localSamplerConfig(),
            ),
        )
        conversation = fresh
        currentSystemPrompt = targetSystem
        return fresh
    }

    override suspend fun generate(
        prompt: String,
        systemPrompt: String,
        freshConversation: Boolean,
    ): String {
        if (closed.get()) throw IllegalStateException("La sesión LiteRT-LM ya está cerrada.")
        val targetSystem = systemPrompt.ifBlank { DEFAULT_SYSTEM_PROMPT }
        val activeConv = if (freshConversation || conversation == null || targetSystem != currentSystemPrompt) {
            recreateConversation(targetSystem)
        } else {
            checkNotNull(conversation)
        }
        generating.set(true)
        val sb = StringBuilder()
        return try {
            activeConv.sendMessageAsync(prompt).collect { chunk ->
                sb.append(chunk.toString())
            }
            sb.toString()
        } catch (e: CancellationException) {
            runCatching { activeConv.cancelProcess() }
            throw e
        } finally {
            generating.set(false)
        }
    }

    override fun resetConversation() {
        if (closed.get() || generating.get()) return
        runCatching { recreateConversation(currentSystemPrompt) }
    }

    override fun cancelActiveGeneration() {
        if (!closed.get() && generating.get()) {
            runCatching { conversation?.cancelProcess() }
        }
    }

    override fun closeOnce() {
        if (!closed.compareAndSet(false, true)) return
        // Según guía oficial LiteRT-LM: cancelar flujo activo, cerrar conversación y luego motor una sola vez.
        var waitTicks = 0
        while (generating.get() && waitTicks < 15) {
            runCatching { conversation?.cancelProcess() }
            Thread.sleep(60L)
            waitTicks++
        }
        runCatching { conversation?.close() }
        conversation = null
        runCatching { engine.close() }
    }
}

/**
 * Gestor del cerebro local **LiteRT-LM** en dispositivo:
 * - Descarga modelos `.litertlm` bajo demanda (nunca empaquetados en el APK) o importa archivos locales.
 * - Un único hilo dedicado (`mur-litert-lm`) es propietario de `Engine` y `Conversation`.
 * - Fallback automático `GPU -> CPU` si el dispositivo no soporta OpenCL/aceleración GPU.
 * - Libera RAM automáticamente en `onTrimMemory` conservando el archivo en disco.
 * - Actúa como respaldo real del modo `LOCAL` cuando no hay cobertura de red o se agotan las cuotas.
 */
class LiteRtLocalEngine(
    private val modelsDir: File,
    private val cacheDirPath: String,
    private val adapter: LiteRtRuntimeAdapter = AndroidLiteRtRuntimeAdapter(),
    private val appContext: Context? = null,
) {
    constructor(context: Context) : this(
        modelsDir = File(context.filesDir, "litertlm_models").apply { mkdirs() },
        cacheDirPath = context.cacheDir.absolutePath,
        adapter = AndroidLiteRtRuntimeAdapter(),
        appContext = context.applicationContext,
    )

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val configFile = File(modelsDir, CONFIG_FILE_NAME)
    private val engineStarted = AtomicBoolean(false)
    private val downloadStarted = AtomicBoolean(false)
    private val executor by lazy {
        engineStarted.set(true)
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "mur-litert-lm").apply { isDaemon = true }
        }
    }
    private val engineDispatcher by lazy { executor.asCoroutineDispatcher() }
    private val engineScope by lazy { CoroutineScope(SupervisorJob() + engineDispatcher) }
    private val downloadScope by lazy {
        downloadStarted.set(true)
        CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
    private val mutex = Mutex()

    @Volatile
    private var activeSession: LiteRtSession? = null

    @Volatile
    private var activeModelPath: String = ""

    @Volatile
    private var downloadJob: Job? = null

    @Volatile
    private var lastInteractionAtMs: Long = 0L

    @Volatile
    private var config: LocalLlmConfig = loadConfig()

    private val _state = MutableStateFlow(buildInitialState())
    val state: StateFlow<LocalLlmState> = _state.asStateFlow()

    fun lastUsedAtMs(): Long = lastInteractionAtMs

    init {
        modelsDir.mkdirs()
        refreshInstalledState()
    }

    /** Indica si hay un archivo de modelo válido disponible en disco (cargado o listo para cargar). */
    fun hasInstalledModel(): Boolean {
        val file = resolveSelectedModelFile()
        return file != null && file.isFile && file.length() > 1024L
    }

    /** Indica si el respaldo automático ante sin red / cuota agotada está habilitado y hay modelo instalado. */
    fun canServeAutoFallback(): Boolean = config.autoFallbackEnabled && hasInstalledModel()

    fun selectModel(modelId: String) {
        val normalized = if (LocalLlmCatalog.byId(modelId) != null || modelId == LocalLlmCatalog.ID_CUSTOM) {
            modelId
        } else {
            LocalLlmCatalog.ID_QWEN3_06B
        }
        config = config.copy(selectedModelId = normalized)
        saveConfig(config)
        refreshInstalledState()
    }

    fun setPreferGpu(preferGpu: Boolean) {
        if (config.preferGpu == preferGpu) return
        config = config.copy(preferGpu = preferGpu)
        saveConfig(config)
        _state.update { it.copy(preferGpu = preferGpu) }
    }

    fun setAutoFallbackEnabled(enabled: Boolean) {
        config = config.copy(autoFallbackEnabled = enabled)
        saveConfig(config)
        _state.update { it.copy(autoFallbackEnabled = enabled) }
    }

    /** Descarga un modelo del catálogo oficial a `filesDir/litertlm_models` con progreso y verificación. */
    fun downloadModel(modelId: String = config.selectedModelId) {
        val spec = LocalLlmCatalog.byId(modelId) ?: run {
            _state.update { it.copy(status = LocalLlmStatus.ERROR, errorMessage = "Modelo desconocido: $modelId") }
            return
        }
        if (downloadJob?.isActive == true) return

        config = config.copy(selectedModelId = spec.id)
        saveConfig(config)

        val targetFile = File(modelsDir, spec.fileName)
        if (targetFile.isFile && targetFile.length() >= spec.minExpectedBytes) {
            refreshInstalledState()
            return
        }

        // Comprobar espacio libre antes de iniciar descarga grande
        val freeBytes = runCatching { StatFs(modelsDir.absolutePath).availableBytes }.getOrDefault(Long.MAX_VALUE)
        if (freeBytes < spec.minExpectedBytes) {
            _state.update {
                it.copy(
                    selectedModelId = spec.id,
                    modelLabel = spec.displayName,
                    status = LocalLlmStatus.ERROR,
                    errorMessage = "Espacio insuficiente en el dispositivo para ${spec.displayName} (${spec.approxSizeLabel}).",
                )
            }
            return
        }

        val partFile = File(modelsDir, "${spec.fileName}.part")
        _state.update {
            it.copy(
                selectedModelId = spec.id,
                modelLabel = spec.displayName,
                status = LocalLlmStatus.DOWNLOADING,
                downloadProgress = 0f,
                downloadedBytes = 0L,
                totalBytes = spec.minExpectedBytes,
                errorMessage = null,
            )
        }

        downloadJob = downloadScope.launch {
            try {
                downloadWithRedirects(
                    urlStr = spec.downloadUrl,
                    destPart = partFile,
                ) { downloaded, total ->
                    val effectiveTotal = if (total > 0L) total else spec.minExpectedBytes
                    val ratio = (downloaded.toFloat() / effectiveTotal.toFloat()).coerceIn(0f, 0.99f)
                    _state.update {
                        it.copy(
                            status = LocalLlmStatus.DOWNLOADING,
                            downloadProgress = ratio,
                            downloadedBytes = downloaded,
                            totalBytes = total.coerceAtLeast(downloaded),
                        )
                    }
                }
                if (partFile.length() < spec.minExpectedBytes) {
                    val actualMb = partFile.length() / (1024L * 1024L)
                    partFile.delete()
                    throw IllegalStateException("La descarga quedó incompleta ($actualMb MB). Reintenta con Wi-Fi estable.")
                }
                if (!partFile.renameTo(targetFile)) {
                    partFile.copyTo(targetFile, overwrite = true)
                    partFile.delete()
                }
                refreshInstalledState()
                Log.i(TAG, "LiteRT-LM model downloaded: ${targetFile.name} (${targetFile.length()} bytes)")
            } catch (e: CancellationException) {
                runCatching { partFile.delete() }
                refreshInstalledState()
                throw e
            } catch (e: Exception) {
                runCatching { partFile.delete() }
                Log.w(TAG, "LiteRT-LM download failed", e)
                val rawMsg = e.message.orEmpty()
                val friendly = if (e is java.net.UnknownHostException || rawMsg.contains("Unable to resolve host", ignoreCase = true)) {
                    "No se pudo conectar con Hugging Face (error DNS de red). Verifica tu conexión o usa 'Importar' para cargar el archivo .litertlm."
                } else {
                    rawMsg.take(180).ifBlank { "No se pudo descargar el modelo local." }
                }
                _state.update {
                    it.copy(
                        status = LocalLlmStatus.ERROR,
                        downloadProgress = 0f,
                        errorMessage = friendly,
                    )
                }
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
    }

    /** Importa un archivo `.litertlm` elegido por el usuario mediante Storage Access Framework (cero permisos amplios). */
    suspend fun importFromUri(uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        val ctx = appContext ?: return@withContext Result.failure(IllegalStateException("Contexto no disponible."))
        runCatching {
            val rawName = resolveDisplayName(ctx, uri) ?: "imported_model.litertlm"
            val safeName = rawName.replace(Regex("[^a-zA-Z0-9._-]"), "_").let {
                if (it.endsWith(".litertlm", ignoreCase = true)) it else "$it.litertlm"
            }
            val destFile = safeChildFile(safeName)
            val partFile = safeChildFile("$safeName.part")
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(partFile).use { output ->
                    val buf = ByteArray(64 * 1024)
                    var read: Int
                    while (input.read(buf).also { read = it } != -1) {
                        output.write(buf, 0, read)
                    }
                    output.flush()
                }
            } ?: throw IllegalStateException("No se pudo abrir el archivo seleccionado.")

            if (partFile.length() < 1024L * 1024L) {
                partFile.delete()
                throw IllegalStateException("El archivo es demasiado pequeño para ser un modelo .litertlm válido.")
            }
            if (!partFile.renameTo(destFile)) {
                partFile.copyTo(destFile, overwrite = true)
                partFile.delete()
            }
            config = config.copy(
                selectedModelId = LocalLlmCatalog.ID_CUSTOM,
                customFilePath = destFile.absolutePath,
            )
            saveConfig(config)
            refreshInstalledState()
            "Modelo importado: ${destFile.name} (${destFile.length() / (1024L * 1024L)} MB)"
        }.onFailure { err ->
            _state.update { it.copy(status = LocalLlmStatus.ERROR, errorMessage = err.message) }
        }
    }

    /** Carga el modelo seleccionado en RAM sobre el hilo dedicado (con fallback GPU → CPU automático). */
    suspend fun ensureLoaded(systemPrompt: String = DEFAULT_SYSTEM_PROMPT): Result<String> {
        val precheckFile = resolveSelectedModelFile()
            ?: return Result.failure(
                IllegalStateException("No hay ningún modelo .litertlm instalado en el teléfono."),
            )
        if (!precheckFile.isFile || precheckFile.length() < 1024L) {
            return Result.failure(
                IllegalStateException("El archivo de modelo local no existe o está vacío."),
            )
        }
        return withContext(engineDispatcher) {
            mutex.withLock {
                val modelFile = resolveSelectedModelFile()
                    ?: return@withLock Result.failure(
                        IllegalStateException("No hay ningún modelo .litertlm instalado en el teléfono."),
                    )
                if (!modelFile.isFile || modelFile.length() < 1024L) {
                    return@withLock Result.failure(
                        IllegalStateException("El archivo de modelo local no existe o está vacío."),
                    )
                }
                if (activeSession != null && activeModelPath == modelFile.absolutePath) {
                    lastInteractionAtMs = System.currentTimeMillis()
                    return@withLock Result.success(activeSession!!.backendLabel)
                }

                if (appContext != null) {
                    val devState = com.example.capabilities.config.DeviceResourceProbe.sample(appContext)
                    val estRamMb = LocalLlmCatalog.estimatedRamMb(config.selectedModelId)
                    if (!com.example.capabilities.config.ResourcePolicyEngine.canLoadLocalModel(devState, estRamMb)) {
                        val msg = "RAM libre justa (${devState.availRamMb} MB) para ${activeModelLabel()} (~${estRamMb} MB); usa modo ligero o Qwen3 0.6B."
                        _state.update { it.copy(status = LocalLlmStatus.UNLOADED, errorMessage = msg) }
                        return@withLock Result.failure(IllegalStateException(msg))
                    }
                }

                releaseLocked()
                _state.update {
                    it.copy(
                        status = LocalLlmStatus.LOADING,
                        installedFilePath = modelFile.absolutePath,
                        installedSizeBytes = modelFile.length(),
                        errorMessage = null,
                    )
                }

                val attempts = if (config.preferGpu) listOf(true, false) else listOf(false)
                var lastErr: Exception? = null
                for (tryGpu in attempts) {
                    try {
                        val session = adapter.openSession(
                            modelPath = modelFile.absolutePath,
                            cacheDir = cacheDirPath,
                            systemPrompt = systemPrompt.ifBlank { DEFAULT_SYSTEM_PROMPT },
                            useGpu = tryGpu,
                        )
                        activeSession = session
                        activeModelPath = modelFile.absolutePath
                        lastInteractionAtMs = System.currentTimeMillis()
                        _state.update {
                            it.copy(
                                status = LocalLlmStatus.READY,
                                backendUsed = session.backendLabel,
                                errorMessage = null,
                            )
                        }
                        return@withLock Result.success(session.backendLabel)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        lastErr = e
                        Log.w(TAG, "LiteRT-LM init failed with useGpu=$tryGpu: ${e.message}")
                    }
                }
                _state.update {
                    it.copy(
                        status = LocalLlmStatus.ERROR,
                        backendUsed = "",
                        errorMessage = lastErr?.message?.take(180) ?: "No se pudo inicializar LiteRT-LM.",
                    )
                }
                Result.failure(lastErr ?: IllegalStateException("No se pudo inicializar LiteRT-LM."))
            }
        }
    }

    /**
     * Genera una respuesta en local usando el modelo LiteRT-LM cargado (lo carga automáticamente
     * si está en disco). Limpia etiquetas de razonamiento (`<think>...</think>`) y tokens de control.
     *
     * Por defecto `freshConversation = true` reinicia la `Conversation` (manteniendo los pesos del
     * `Engine` calientes en RAM) para evitar duplicación de contexto y bucles en modelos pequeños.
     */
    suspend fun generate(
        prompt: String,
        systemPrompt: String = DEFAULT_SYSTEM_PROMPT,
        freshConversation: Boolean = true,
    ): Result<String> {
        val loaded = ensureLoaded(systemPrompt)
        if (loaded.isFailure) {
            return Result.failure(loaded.exceptionOrNull() ?: IllegalStateException("Motor local no disponible."))
        }
        return withContext(engineDispatcher) {
            mutex.withLock {
                val session = activeSession
                    ?: return@withLock Result.failure(IllegalStateException("Sesión LiteRT-LM no inicializada."))
                val started = System.currentTimeMillis()
                try {
                    val raw = session.generate(
                        prompt = prompt,
                        systemPrompt = systemPrompt.ifBlank { DEFAULT_SYSTEM_PROMPT },
                        freshConversation = freshConversation,
                    )
                    val cleaned = LocalLlmPromptGuard.sanitizeReply(raw)
                    val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
                    lastInteractionAtMs = System.currentTimeMillis()
                    _state.update { it.copy(lastLatencyMs = elapsed, status = LocalLlmStatus.READY, errorMessage = null) }
                    if (cleaned.isBlank()) {
                        Result.failure(IllegalStateException("El modelo local devolvió una respuesta vacía."))
                    } else {
                        Result.success(cleaned)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "LiteRT-LM generation failed", e)
                    _state.update { it.copy(errorMessage = e.message?.take(180)) }
                    Result.failure(e)
                }
            }
        }
    }

    /** Reinicia el historial nativo de conversación conservando el modelo cargado en RAM. */
    suspend fun resetConversation() = withContext(engineDispatcher) {
        mutex.withLock {
            activeSession?.resetConversation()
        }
    }

    /** Libera el modelo de la RAM conservando el archivo descargado en disco. */
    fun unloadAsync() {
        if (!engineStarted.get() && activeSession == null) return
        engineScope.launch {
            mutex.withLock { releaseLocked() }
        }
    }

    suspend fun unload() {
        if (!engineStarted.get() && activeSession == null) return
        withContext(engineDispatcher) {
            mutex.withLock { releaseLocked() }
        }
    }

    /**
     * Responde a señales de presión de memoria de `MurMemoryManager`.
     * `TRIM_MEMORY_UI_HIDDEN` se difiere al temporizador de 15 minutos en segundo plano
     * salvo presión real de RAM (`TRIM_MEMORY_RUNNING_CRITICAL` o `>= TRIM_MEMORY_BACKGROUND`).
     */
    fun onTrimMemory(level: Int) {
        if (activeSession == null) return
        val realMemoryPressure = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        if (realMemoryPressure) {
            Log.i(TAG, "Unloading LiteRT-LM weights due to memory trim level=$level")
            unloadAsync()
        }
    }

    /** Borra el archivo descargado o importado de un modelo para liberar almacenamiento. */
    suspend fun deleteModel(modelId: String = config.selectedModelId) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val target = when (modelId) {
                LocalLlmCatalog.ID_CUSTOM -> config.customFilePath.takeIf { it.isNotBlank() }?.let(::File)
                else -> LocalLlmCatalog.byId(modelId)?.let { File(modelsDir, it.fileName) }
            }
            if (target != null && target.absolutePath == activeModelPath && engineStarted.get()) {
                withContext(engineDispatcher) { releaseLocked() }
            }
            runCatching { target?.delete() }
            if (modelId == LocalLlmCatalog.ID_CUSTOM) {
                config = config.copy(customFilePath = "", selectedModelId = LocalLlmCatalog.ID_QWEN3_06B)
                saveConfig(config)
            }
            refreshInstalledState()
        }
    }

    /** Cierre definitivo desde `onCleared()` (no usa `viewModelScope`). */
    fun shutdown() {
        if (downloadStarted.get()) {
            downloadScope.cancel()
        }
        if (!engineStarted.get()) return
        engineScope.launch {
            mutex.withLock { releaseLocked() }
        }.invokeOnCompletion {
            engineScope.cancel()
            runCatching { executor.shutdown() }
        }
    }

    private fun releaseLocked() {
        activeSession?.let { session ->
            runCatching { session.cancelActiveGeneration() }
            runCatching { session.closeOnce() }
        }
        activeSession = null
        activeModelPath = ""
        refreshInstalledState()
    }

    internal fun activeModelLabel(): String = when (config.selectedModelId) {
        LocalLlmCatalog.ID_CUSTOM -> config.customFilePath.substringAfterLast('/').ifBlank { "Modelo local" }
        else -> LocalLlmCatalog.byId(config.selectedModelId)?.displayName ?: "Qwen3 0.6B"
    }

    private fun resolveSelectedModelFile(): File? = when (config.selectedModelId) {
        LocalLlmCatalog.ID_CUSTOM -> config.customFilePath.takeIf { it.isNotBlank() }?.let(::File)
        else -> LocalLlmCatalog.byId(config.selectedModelId)?.let { File(modelsDir, it.fileName) }
    }

    private fun buildInitialState(): LocalLlmState {
        val file = resolveSelectedModelFile()
        val installed = file != null && file.isFile && file.length() > 1024L
        return LocalLlmState(
            selectedModelId = config.selectedModelId,
            modelLabel = activeModelLabel(),
            installedFilePath = if (installed) file!!.absolutePath else "",
            installedSizeBytes = if (installed) file!!.length() else 0L,
            status = if (installed) LocalLlmStatus.UNLOADED else LocalLlmStatus.NOT_INSTALLED,
            preferGpu = config.preferGpu,
            autoFallbackEnabled = config.autoFallbackEnabled,
        )
    }

    private fun refreshInstalledState() {
        val installedIds = buildSet {
            LocalLlmCatalog.models.forEach { spec ->
                val f = File(modelsDir, spec.fileName)
                if (f.isFile && f.length() >= 1024L) add(spec.id)
            }
            if (config.customFilePath.isNotBlank() && File(config.customFilePath).isFile) {
                add(LocalLlmCatalog.ID_CUSTOM)
            }
        }
        val selectedFile = resolveSelectedModelFile()
        val isSelectedInstalled = selectedFile != null && selectedFile.isFile && selectedFile.length() > 1024L
        val isCurrentlyLoaded = activeSession != null && selectedFile?.absolutePath == activeModelPath
        _state.update { prev ->
            prev.copy(
                selectedModelId = config.selectedModelId,
                modelLabel = activeModelLabel(),
                installedFilePath = if (isSelectedInstalled) selectedFile!!.absolutePath else "",
                installedSizeBytes = if (isSelectedInstalled) selectedFile!!.length() else 0L,
                installedModelIds = installedIds,
                status = when {
                    isCurrentlyLoaded -> LocalLlmStatus.READY
                    isSelectedInstalled -> LocalLlmStatus.UNLOADED
                    else -> LocalLlmStatus.NOT_INSTALLED
                },
                backendUsed = if (isCurrentlyLoaded) prev.backendUsed else "",
                preferGpu = config.preferGpu,
                autoFallbackEnabled = config.autoFallbackEnabled,
                downloadProgress = if (isSelectedInstalled) 1f else 0f,
                errorMessage = if (isSelectedInstalled || isCurrentlyLoaded) null else prev.errorMessage,
            )
        }
    }

    private fun safeChildFile(fileName: String): File {
        val rootCanon = modelsDir.canonicalFile
        val candidate = File(modelsDir, fileName).canonicalFile
        require(candidate.path.startsWith(rootCanon.path + File.separator)) {
            "Ruta de modelo inválida."
        }
        return candidate
    }

    private fun downloadWithRedirects(
        urlStr: String,
        destPart: File,
        onProgress: (downloaded: Long, total: Long) -> Unit,
    ) {
        var currentUrl = urlStr
        var redirects = 0
        while (redirects <= MAX_REDIRECTS) {
            require(currentUrl.startsWith("https://", ignoreCase = true)) {
                "Solo se permiten descargas HTTPS seguras."
            }
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 25_000
                readTimeout = 45_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "MUR-Android-LiteRT-LM/2.3")
                setRequestProperty("Accept", "*/*")
            }
            try {
                val code = conn.responseCode
                if (code in 301..308) {
                    val loc = conn.getHeaderField("Location").orEmpty()
                    if (loc.isBlank()) throw IllegalStateException("Redirección sin destino (HTTP $code).")
                    currentUrl = URL(URL(currentUrl), loc).toString()
                    redirects++
                    continue
                }
                if (code !in 200..299) {
                    throw IllegalStateException("Error de descarga HTTP $code.")
                }
                val total = conn.contentLengthLong
                var downloaded = 0L
                var lastReportMs = 0L
                conn.inputStream.use { input ->
                    FileOutputStream(destPart).use { output ->
                        val buf = ByteArray(64 * 1024)
                        var read: Int
                        while (input.read(buf).also { read = it } != -1) {
                            output.write(buf, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (now - lastReportMs >= 200L) {
                                lastReportMs = now
                                onProgress(downloaded, total)
                            }
                        }
                        output.flush()
                    }
                }
                onProgress(downloaded, total)
                return
            } finally {
                conn.disconnect()
            }
        }
        throw IllegalStateException("Demasiadas redirecciones al descargar el modelo.")
    }

    private fun resolveDisplayName(ctx: Context, uri: Uri): String? = runCatching {
        ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull()

    private fun loadConfig(): LocalLlmConfig = runCatching {
        if (configFile.isFile) json.decodeFromString<LocalLlmConfig>(configFile.readText())
        else LocalLlmConfig()
    }.getOrDefault(LocalLlmConfig())

    private fun saveConfig(cfg: LocalLlmConfig) {
        runCatching {
            modelsDir.mkdirs()
            configFile.writeText(json.encodeToString(cfg))
        }
    }
}

