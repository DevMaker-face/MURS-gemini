package com.example.capabilities.vision

import android.content.Context
import android.util.Log
import com.example.capabilities.background.QuietHours
import com.example.capabilities.config.MurCapabilitiesConfig
import com.example.capabilities.context.ContextAwarenessHub
import com.example.capabilities.memory.MemoryDocKind
import com.example.capabilities.models.ModelClusterHealthManager
import com.example.data.GeminiRestClient
import com.example.data.MurLocalStore
import com.example.data.OpenAiCompatibleClient
import com.example.domain.BrainMode
import com.example.domain.GeminiApiConfig
import com.example.domain.LearningCategory
import com.example.domain.OpenAiApiConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.LocalTime

private const val TAG = "CameraAwarenessMgr"

data class VisualCheckOutcome(
    val observation: VisualObservation?,
    val state: VisualAwarenessState,
    val trigger: CameraAttentionTrigger = CameraAttentionTrigger.None,
    val error: String? = null,
)

/**
 * Orquestador de conciencia visual periódica y bajo demanda:
 * - Captura 1 fotograma comprimido sin vista previa en pantalla y sin guardar imágenes en disco.
 * - Analiza entorno, situación, presencia humana e indicios del usuario habitual con modelos multimodales.
 * - Mantiene tiempo sola, evalúa cuándo pedir atención de forma natural (respetando horas de silencio)
 *   y detecta cuando la persona regresa.
 */
class CameraAwarenessManager(
    private val context: Context,
    private val store: MurLocalStore,
    private val contextHub: ContextAwarenessHub? = null,
    private val healthManager: ModelClusterHealthManager? = null,
    private val geminiClient: GeminiRestClient = GeminiRestClient(),
    private val openAiClient: OpenAiCompatibleClient = OpenAiCompatibleClient(),
    private val capturer: CameraFrameCapturer = CameraFrameCapturer(context),
    storageDir: File = File(context.filesDir, "data"),
) {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }
    private val storageFile = File(storageDir.apply { mkdirs() }, "visual_awareness.json")
    private val mutex = Mutex()
    private val faceGazeTracker = FaceGazeTracker(capturer)

    private val _state = MutableStateFlow(loadInitialState())
    val state: StateFlow<VisualAwarenessState> = _state.asStateFlow()

    fun refreshPermissionAndConfig(cfg: MurCapabilitiesConfig) {
        val hasPerm = capturer.hasCameraPermission()
        _state.update { cur ->
            cur.copy(
                hasPermission = hasPerm,
                enabled = cfg.cameraAwarenessEnabled && hasPerm,
                intervalMinutes = CameraAttentionPolicy.normalizeIntervalMinutes(cfg.cameraIntervalMinutes),
                gazeIntervalSeconds = CameraAttentionPolicy.normalizeGazeIntervalSeconds(cfg.cameraGazeIntervalSec),
                lensPreference = CameraLensPreference.fromId(cfg.cameraLensPreference),
            )
        }
    }

    fun isPeriodicCheckDue(nowMs: Long = System.currentTimeMillis()): Boolean {
        val st = _state.value
        if (!st.enabled || !st.hasPermission || st.isChecking) return false
        if (st.lastCheckAtMs <= 0L) return true
        val intervalMs = st.intervalMinutes.coerceAtLeast(5) * 60_000L
        return (nowMs - st.lastCheckAtMs) >= intervalMs
    }

    /**
     * Lectura rápida y puntual de la posición del rostro en cámara frontal para orientar
     * ojos y cabeza del avatar. Usa `mutex.tryLock()` para no competir jamás con una captura
     * visual periódica o manual en curso.
     */
    suspend fun sampleFrontFaceGaze(): FaceGazeSample {
        val st = _state.value
        if (!st.enabled || !st.hasPermission || st.isChecking) {
            return FaceGazeSample.Skipped("Cámara desactivada o ocupada")
        }
        if (!mutex.tryLock()) {
            return FaceGazeSample.Skipped("Cámara en uso por análisis visual")
        }
        return try {
            faceGazeTracker.sampleFaceGaze()
        } finally {
            mutex.unlock()
        }
    }

    suspend fun captureAndAnalyze(
        geminiConfig: GeminiApiConfig,
        openAiConfig: OpenAiApiConfig,
        preferredMode: BrainMode,
        proactiveLevel: String,
        quietStartRaw: String,
        quietEndRaw: String,
        lensOverride: CameraLensPreference? = null,
        focusHint: String = "todo",
        isManualTrigger: Boolean = false,
    ): VisualCheckOutcome = withContext(Dispatchers.IO) {
        mutex.withLock {
            val hasPerm = capturer.hasCameraPermission()
            if (!hasPerm) {
                _state.update { it.copy(hasPermission = false, enabled = false, isChecking = false, lastError = "Falta permiso de cámara.") }
                return@withLock VisualCheckOutcome(
                    observation = null,
                    state = _state.value,
                    error = "Falta permiso de cámara en Android.",
                )
            }

            val previousState = _state.value
            val requestedLens = lensOverride ?: previousState.lensPreference
            _state.update { it.copy(hasPermission = true, isChecking = true, lastError = "") }

            try {
                val frameResult = capturer.captureSingleFrame(requestedLens)
                val primaryFrame = frameResult.getOrElse { err ->
                    val errMsg = err.message ?: "No se pudo capturar imagen."
                    _state.update { it.copy(isChecking = false, lastError = errMsg) }
                    persistState(_state.value)
                    return@withLock VisualCheckOutcome(observation = null, state = _state.value, error = errMsg)
                }

                val prompt = buildVisionPrompt(previousState, focusHint)
                var analysis = analyzeFrameResilient(
                    jpegBytes = primaryFrame.jpegBytes,
                    prompt = prompt,
                    geminiConfig = geminiConfig,
                    openAiConfig = openAiConfig,
                    preferredMode = preferredMode,
                )

                var obs = CameraAttentionPolicy.parseObservationJson(
                    rawText = analysis.first,
                    lensUsed = primaryFrame.lensLabel,
                    modelUsed = analysis.second,
                )

                // En modo AUTO, si el lente frontal no ve a nadie y el foco pide entorno/lugar o quedó muy oscuro/tapado,
                // probamos una segunda toma rápida con la cámara trasera si existe.
                val shouldCheckBackInAuto = requestedLens == CameraLensPreference.AUTO &&
                    primaryFrame.lensLabel == "FRONT" &&
                    !obs.personPresent &&
                    capturer.availableLenses().contains("BACK") &&
                    (isManualTrigger || focusHint.lowercase() in setOf("lugar", "entorno", "todo") ||
                        "oscur" in obs.lighting.lowercase() || "tapad" in obs.environment.lowercase())

                if (shouldCheckBackInAuto) {
                    val backRes = capturer.captureSingleFrame(CameraLensPreference.BACK)
                    backRes.getOrNull()?.let { backFrame ->
                        runCatching {
                            val backAnalysis = analyzeFrameResilient(
                                jpegBytes = backFrame.jpegBytes,
                                prompt = buildVisionPrompt(previousState, "lugar"),
                                geminiConfig = geminiConfig,
                                openAiConfig = openAiConfig,
                                preferredMode = preferredMode,
                            )
                            val backObs = CameraAttentionPolicy.parseObservationJson(
                                rawText = backAnalysis.first,
                                lensUsed = "BACK (trasera)",
                                modelUsed = backAnalysis.second,
                            )
                            obs = mergeObservations(front = obs, back = backObs)
                        }
                    }
                }

                val nowMs = obs.timestampMs
                val updated = applyObservationToState(previousState, obs, nowMs)
                learnFromObservation(obs)

                val qStart = QuietHours.parseTime(quietStartRaw)
                val qEnd = QuietHours.parseTime(quietEndRaw)
                val isQuiet = qStart != null && qEnd != null && QuietHours.isQuiet(LocalTime.now(), qStart, qEnd)

                val trigger = if (!isManualTrigger) {
                    CameraAttentionPolicy.evaluateAttention(
                        previousState = previousState,
                        newObservation = obs,
                        updatedState = updated,
                        proactiveLevel = proactiveLevel,
                        isQuietHours = isQuiet,
                        nowMs = nowMs,
                    )
                } else {
                    CameraAttentionTrigger.None
                }

                val finalState = if (trigger is CameraAttentionTrigger.SeekAttention) {
                    updated.copy(lastAttentionPromptAtMs = nowMs)
                } else {
                    updated
                }
                _state.value = finalState
                persistState(finalState)

                VisualCheckOutcome(
                    observation = obs,
                    state = finalState,
                    trigger = trigger,
                )
            } catch (e: CancellationException) {
                _state.update { it.copy(isChecking = false) }
                throw e
            } catch (e: Exception) {
                val errMsg = e.message ?: "Error al analizar lo que ve la cámara."
                Log.w(TAG, "Vision check failed: $errMsg", e)
                _state.update { it.copy(isChecking = false, lastError = errMsg.take(180)) }
                persistState(_state.value)
                VisualCheckOutcome(observation = null, state = _state.value, error = errMsg)
            }
        }
    }

    private fun mergeObservations(front: VisualObservation, back: VisualObservation): VisualObservation {
        val env = back.environment.ifBlank { front.environment }
        val sit = back.situation.ifBlank { front.situation }
        val summary = buildString {
            if (front.summary.isNotBlank()) append("Frontal: ${front.summary} ")
            if (back.summary.isNotBlank()) append("Trasera: ${back.summary}")
        }.trim().take(240)
        return front.copy(
            lensUsed = "AUTO (Frontal + Trasera)",
            personPresent = front.personPresent || back.personPresent,
            personCount = maxOf(front.personCount, back.personCount),
            likelyKnownUser = front.likelyKnownUser || back.likelyKnownUser,
            userIdentityNote = front.userIdentityNote.ifBlank { back.userIdentityNote },
            environment = env,
            situation = sit,
            lighting = back.lighting.ifBlank { front.lighting },
            summary = summary,
            modelUsed = back.modelUsed.ifBlank { front.modelUsed },
        )
    }

    private fun applyObservationToState(
        prev: VisualAwarenessState,
        obs: VisualObservation,
        nowMs: Long,
    ): VisualAwarenessState {
        val nextLastPerson = if (obs.personPresent) nowMs else prev.lastPersonSeenAtMs
        val nextFirstAlone = when {
            obs.personPresent -> 0L
            prev.lastPersonSeenAtMs > 0L -> 0L
            prev.firstAloneObservedAtMs > 0L -> prev.firstAloneObservedAtMs
            else -> nowMs
        }
        val nextConsecutiveAlone = if (obs.personPresent) 0 else prev.consecutiveAloneChecks + 1
        return prev.copy(
            isChecking = false,
            hasPermission = true,
            lastCheckAtMs = nowMs,
            lastPersonSeenAtMs = nextLastPerson,
            firstAloneObservedAtMs = nextFirstAlone,
            consecutiveAloneChecks = nextConsecutiveAlone,
            personPresent = obs.personPresent,
            personCount = obs.personCount,
            likelyKnownUser = obs.likelyKnownUser,
            userIdentityNote = obs.userIdentityNote.ifBlank { prev.userIdentityNote },
            lastLensUsed = obs.lensUsed,
            environment = obs.environment.ifBlank { prev.environment },
            situation = obs.situation,
            lighting = obs.lighting,
            moodOrPostureCue = obs.moodOrPostureCue,
            summary = obs.summary,
            modelUsed = obs.modelUsed,
            lastError = "",
        )
    }

    private fun learnFromObservation(obs: VisualObservation) {
        if (obs.environment.isNotBlank() && obs.environment.length >= 6) {
            store.upsertLearnedTrait(
                category = LearningCategory.CONTEXT_RULE,
                subject = "Entorno visual reciente",
                detail = obs.environment.take(140),
                confidence = 0.65f,
            )
        }
        if (obs.personPresent && obs.likelyKnownUser && obs.userIdentityNote.isNotBlank()) {
            store.upsertLearnedTrait(
                category = LearningCategory.RELATIONSHIP,
                subject = "Aspecto visual del usuario",
                detail = obs.userIdentityNote.take(150),
                confidence = 0.72f,
            )
        }
    }

    private fun buildVisionPrompt(prev: VisualAwarenessState, focusHint: String): String {
        val knownTraits = store.readLearnedTraits()
            .filter {
                it.category == LearningCategory.RELATIONSHIP ||
                    it.category == LearningCategory.PREFERENCE ||
                    "usuario" in it.subject.lowercase() ||
                    "visual" in it.subject.lowercase()
            }
            .take(5)
            .joinToString("; ") { "${it.subject}: ${it.detail}" }

        val userDoc = runCatching { store.memoryDocs.digest(MemoryDocKind.USER, maxLines = 4) }.getOrDefault("")
        val placeHint = contextHub?.snapshot?.value?.shortPlaceLabel().orEmpty()

        return buildString {
            appendLine("Analiza esta foto tomada brevemente por MUR desde la cámara del dispositivo.")
            appendLine("Foco pedido: $focusHint.")
            if (placeHint.isNotBlank()) appendLine("Ubicación GPS conocida ahora: $placeHint.")
            if (knownTraits.isNotBlank()) appendLine("Rasgos/datos aprendidos del usuario habitual: $knownTraits.")
            if (userDoc.isNotBlank()) appendLine("Perfil del usuario: ${userDoc.take(240)}")
            if (prev.userIdentityNote.isNotBlank()) appendLine("Referencia visual previa del usuario: ${prev.userIdentityNote}.")
            if (prev.environment.isNotBlank()) appendLine("Entorno previo observado: ${prev.environment}.")
            appendLine()
            appendLine("Responde ÚNICAMENTE con un objeto JSON válido (sin markdown ni texto extra) con estas claves exactas:")
            appendLine("{")
            appendLine("  \"personPresent\": true o false,")
            appendLine("  \"personCount\": entero (0 si no hay nadie),")
            appendLine("  \"likelyKnownUser\": true si la persona coincide con el usuario habitual/referencia previa o si te mira de cerca en su entorno personal; false si no hay nadie o es claramente otra persona,")
            appendLine("  \"userIdentityNote\": \"rasgos visuales breves y respetuosos si hay persona (ej: cabello, gafas, vestimenta) o vacío\",")
            appendLine("  \"environment\": \"lugar/espacio físico visible (ej: habitación con escritorio, sala iluminada, techo, oficina, calle)\",")
            appendLine("  \"situation\": \"qué está pasando (ej: trabajando en laptop, mirando el móvil, habitación vacía, movimiento)\",")
            appendLine("  \"lighting\": \"iluminación (ej: luz cálida, día natural, tenue, muy oscura)\",")
            appendLine("  \"moodOrPostureCue\": \"expresión/postura de la persona si se ve, o vacío\",")
            appendLine("  \"summary\": \"1 frase breve en español natural describiendo lo observado\"")
            append("}")
        }
    }

    /**
     * Analiza una imagen JPEG en memoria (p. ej. captura de pantalla bajo demanda de Manos)
     * reutilizando exactamente el mismo enrutador multimodal resiliente Gemini / OpenAI-compatible.
     */
    suspend fun analyzeImageBytes(
        jpegBytes: ByteArray,
        prompt: String,
        geminiConfig: GeminiApiConfig,
        openAiConfig: OpenAiApiConfig,
        preferredMode: BrainMode,
    ): Pair<String, String> = withContext(Dispatchers.IO) {
        analyzeFrameResilient(
            jpegBytes = jpegBytes,
            prompt = prompt,
            geminiConfig = geminiConfig,
            openAiConfig = openAiConfig,
            preferredMode = preferredMode,
        )
    }

    private suspend fun analyzeFrameResilient(
        jpegBytes: ByteArray,
        prompt: String,
        geminiConfig: GeminiApiConfig,
        openAiConfig: OpenAiApiConfig,
        preferredMode: BrainMode,
    ): Pair<String, String> {
        val geminiKey = geminiClient.normalizeApiKey(geminiConfig.apiKey)
        val openAiKey = openAiClient.normalizeApiKey(openAiConfig.apiKey)

        val geminiModels = buildList {
            geminiConfig.selectedModel.trim().removePrefix("models/").takeIf { it.isNotBlank() }?.let { add(it) }
            add("gemini-2.5-flash")
            add("gemini-2.5-flash-lite")
            add("gemini-2.0-flash")
            addAll(geminiConfig.availableModels.map { it.trim().removePrefix("models/") })
        }.filter {
            it.isNotBlank() && !ModelClusterHealthManager.looksLikeImageOrNonChatModel(it)
        }.distinct().take(4)

        val openAiVisionModels = buildList {
            val all = (listOf(openAiConfig.selectedModel) + openAiConfig.availableModels)
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinct()
            val prioritized = all.filter { m ->
                val l = m.lowercase()
                "vision" in l || "-vl" in l || "vl-" in l || "4o" in l || "gemma-3" in l || "pixtral" in l || "phi-3.5-vision" in l
            }
            addAll(prioritized)
            if (prioritized.isEmpty() && openAiConfig.selectedModel.isNotBlank()) {
                add(openAiConfig.selectedModel.trim())
            }
        }.distinct().take(3)

        val tryGeminiFirst = preferredMode != BrainMode.OPENAI_COMPATIBLE || openAiKey.isBlank()
        var lastErr: Exception? = null

        suspend fun runGemini(): Pair<String, String>? {
            if (geminiKey.isBlank()) return null
            for (model in geminiModels) {
                if (healthManager != null && !healthManager.isUsable(BrainMode.GEMINI, model)) continue
                val started = System.currentTimeMillis()
                try {
                    val out = geminiClient.analyzeImage(
                        apiKey = geminiKey,
                        imageBytes = jpegBytes,
                        prompt = prompt,
                        modelId = model,
                    )
                    if (out.isNotBlank()) {
                        healthManager?.recordSuccess(BrainMode.GEMINI, model, "Gemini", System.currentTimeMillis() - started)
                        return out to model
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastErr = e
                    val code = ModelClusterHealthManager.extractHttpCodeFromException(e)
                    healthManager?.recordFailure(BrainMode.GEMINI, model, "Gemini", code, e.message.orEmpty())
                }
            }
            return null
        }

        suspend fun runOpenAi(): Pair<String, String>? {
            if (openAiConfig.baseUrl.isBlank() || (openAiKey.isBlank() && "localhost" !in openAiConfig.baseUrl && "127.0.0.1" !in openAiConfig.baseUrl)) {
                return null
            }
            val provider = ModelClusterHealthManager.providerLabelFor(BrainMode.OPENAI_COMPATIBLE, openAiConfig.baseUrl)
            for (model in openAiVisionModels) {
                if (healthManager != null && !healthManager.isUsable(BrainMode.OPENAI_COMPATIBLE, model)) continue
                val started = System.currentTimeMillis()
                try {
                    val out = openAiClient.analyzeImage(
                        baseUrl = openAiConfig.baseUrl,
                        apiKey = openAiKey,
                        modelId = model,
                        imageBytes = jpegBytes,
                        prompt = prompt,
                    )
                    if (out.isNotBlank()) {
                        healthManager?.recordSuccess(BrainMode.OPENAI_COMPATIBLE, model, provider, System.currentTimeMillis() - started)
                        return out to model
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastErr = e
                    val code = ModelClusterHealthManager.extractHttpCodeFromException(e)
                    healthManager?.recordFailure(BrainMode.OPENAI_COMPATIBLE, model, provider, code, e.message.orEmpty())
                }
            }
            return null
        }

        if (tryGeminiFirst) {
            runGemini()?.let { return it }
            runOpenAi()?.let { return it }
        } else {
            runOpenAi()?.let { return it }
            runGemini()?.let { return it }
        }

        throw (lastErr ?: IllegalStateException("Configura una API Key de Gemini o un modelo multimodal para reconocer la cámara."))
    }

    private fun loadInitialState(): VisualAwarenessState {
        val loaded = if (storageFile.exists()) {
            runCatching { json.decodeFromString<VisualAwarenessState>(storageFile.readText()) }.getOrNull()
        } else {
            null
        }
        return (loaded ?: VisualAwarenessState()).copy(
            hasPermission = capturer.hasCameraPermission(),
            isChecking = false,
        )
    }

    private fun persistState(state: VisualAwarenessState) {
        runCatching {
            val payload = json.encodeToString(state.copy(isChecking = false))
            val tmp = File(storageFile.parentFile, "${storageFile.name}.tmp")
            tmp.writeText(payload)
            if (!tmp.renameTo(storageFile)) {
                storageFile.writeText(payload)
                tmp.delete()
            }
        }
    }
}
