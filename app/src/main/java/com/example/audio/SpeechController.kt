package com.example.audio

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.example.data.GeminiRestClient
import com.example.domain.Emotion
import com.example.domain.VoiceOption
import com.example.domain.VoiceProsody
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "SpeechController"
private const val REC_SAMPLE_RATE = 16_000
private const val MAX_FALLBACK_RECORD_MS = 12_000L

internal data class SystemVoiceDescriptor(
    val name: String,
    val languageTag: String,
    val isNetwork: Boolean,
    val isInstalled: Boolean,
    val quality: Int = 300,
)

class SpeechController(
    private val context: Context,
    private val geminiApiKeyProvider: () -> String = { "" },
) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val geminiRestClient = GeminiRestClient()
    private val geminiSynthesizer = GeminiVoiceSynthesizer(context.cacheDir, geminiRestClient)
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var tts: TextToSpeech? = null
    @Volatile
    private var ttsReady = false
    @Volatile
    private var ttsInitializing = false
    @Volatile
    private var ttsReadyDeferred = CompletableDeferred<Boolean>()
    private var pendingVoiceLocale: VoiceOption = VoiceOption.CATALINA
    private var speechRecognizer: SpeechRecognizer? = null
    private var listeningSessionId = 0L

    private var fallbackRecordJob: Job? = null
    private val fallbackRecordingActive = AtomicBoolean(false)
    private var fallbackOnInterim: ((String) -> Unit)? = null
    private var fallbackOnResult: ((String) -> Unit)? = null
    private var fallbackOnError: ((String) -> Unit)? = null

    private var currentUtteranceId: String? = null
    private var onSpeakStart: (() -> Unit)? = null
    private var onWordRange: ((Int, Int) -> Unit)? = null
    private var onSpeakDone: (() -> Unit)? = null

    init {
        ensureLocalTts()
    }

    private fun ensureLocalTts() {
        if (tts != null || ttsInitializing) return
        ttsInitializing = true
        if (ttsReadyDeferred.isCompleted && !ttsReady) {
            ttsReadyDeferred = CompletableDeferred()
        }
        val createEngine: () -> Unit = {
            if (tts == null) {
                val engine = TextToSpeech(context.applicationContext) { status ->
                    ttsInitializing = false
                    ttsReady = status == TextToSpeech.SUCCESS
                    ttsReadyDeferred.complete(ttsReady)
                    if (ttsReady) {
                        applyVoiceLocale(pendingVoiceLocale)
                    } else {
                        Log.w(TAG, "TextToSpeech init failed with status=$status")
                    }
                }
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        if (utteranceId == currentUtteranceId) {
                            mainHandler.post { onSpeakStart?.invoke() }
                        }
                    }

                    override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                        if (utteranceId == currentUtteranceId) {
                            mainHandler.post { onWordRange?.invoke(start, end) }
                        }
                    }

                    override fun onDone(utteranceId: String?) {
                        if (utteranceId == currentUtteranceId) {
                            mainHandler.post { onSpeakDone?.invoke() }
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        if (utteranceId == currentUtteranceId) {
                            mainHandler.post { onSpeakDone?.invoke() }
                        }
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        if (utteranceId == currentUtteranceId) {
                            mainHandler.post { onSpeakDone?.invoke() }
                        }
                    }
                })
                tts = engine
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            createEngine()
        } else {
            mainHandler.post(createEngine)
        }
    }

    suspend fun awaitLocalTtsReady(timeoutMs: Long = 2500L): Boolean {
        if (ttsReady) return true
        ensureLocalTts()
        return withTimeoutOrNull(timeoutMs) {
            ttsReadyDeferred.await()
        } == true
    }

    fun applyVoiceLocale(voice: VoiceOption) {
        if (voice.isGeminiNative) return
        pendingVoiceLocale = voice
        ensureLocalTts()
        val engine = tts ?: return
        if (!ttsReady) return

        val availableVoices = runCatching { engine.voices.orEmpty() }.getOrDefault(emptySet())
        val descriptors = availableVoices.map { v ->
            val notInstalled = v.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
            SystemVoiceDescriptor(
                name = v.name,
                languageTag = v.locale?.toLanguageTag().orEmpty(),
                isNetwork = v.isNetworkConnectionRequired,
                isInstalled = !notInstalled,
                quality = v.quality,
            )
        }
        val pickedName = pickBestSystemVoiceName(descriptors, voice)
        val pickedVoice = pickedName?.let { name -> availableVoices.firstOrNull { it.name == name } }
        if (pickedVoice != null) {
            val res = engine.setVoice(pickedVoice)
            if (res == TextToSpeech.SUCCESS) return
        }

        val locale = Locale.forLanguageTag(voice.languageTag)
        val res = engine.setLanguage(locale)
        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
            val esUs = engine.setLanguage(Locale.forLanguageTag("es-US"))
            if (esUs == TextToSpeech.LANG_MISSING_DATA || esUs == TextToSpeech.LANG_NOT_SUPPORTED) {
                engine.setLanguage(Locale.forLanguageTag("es-ES"))
            }
        }
    }

    /**
     * Speaks text with prosody applied. Returns true if native TTS engine accepted playback,
     * false if TTS is unavailable so the caller can drive timed visual fallback.
     */
    fun speak(
        text: String,
        voice: VoiceOption,
        prosody: VoiceProsody,
        onStart: () -> Unit,
        onRange: (Int, Int) -> Unit,
        onDone: () -> Unit,
        rateScale: Float = 1.0f,
    ): Boolean {
        ensureLocalTts()
        val engine = tts
        if (engine == null || !ttsReady) {
            return false
        }
        applyVoiceLocale(voice)
        val voiceRateBias = when (voice) {
            VoiceOption.CATALINA -> 1.01f
            VoiceOption.ELENA -> 0.96f
            VoiceOption.ELVIRA -> 1.0f
            VoiceOption.DALIA -> 1.04f
            else -> 1.0f
        }
        engine.setSpeechRate((prosody.rateMultiplier * voiceRateBias * rateScale).coerceIn(0.6f, 1.5f))
        engine.setPitch((voice.pitchBias * prosody.pitchMultiplier).coerceIn(0.65f, 1.45f))

        val id = UUID.randomUUID().toString()
        currentUtteranceId = id
        onSpeakStart = onStart
        onWordRange = onRange
        onSpeakDone = onDone

        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, prosody.volumeMultiplier.coerceIn(0.3f, 1.0f))
        }
        val status = engine.speak(text, TextToSpeech.QUEUE_FLUSH, params, id)
        return status == TextToSpeech.SUCCESS
    }

    suspend fun speakWithGemini(
        text: String,
        voice: VoiceOption,
        emotion: Emotion,
        prosody: VoiceProsody,
        telemetry: com.example.avatar3d.AvatarLiveTelemetry,
        onAudioStart: () -> Unit,
        apiKey: String = geminiApiKeyProvider(),
    ) {
        val voiceName = voice.geminiVoiceName ?: VoiceOption.GEMINI_AOEDE.geminiVoiceName!!
        geminiSynthesizer.speakStreaming(
            text = text,
            voiceName = voiceName,
            languageCode = voice.languageTag,
            emotion = emotion,
            volume = prosody.volumeMultiplier,
            telemetry = telemetry,
            onAudioStart = onAudioStart,
            apiKey = apiKey,
        )
    }

    fun stopSpeaking() {
        currentUtteranceId = null
        onSpeakStart = null
        onWordRange = null
        onSpeakDone = null
        geminiSynthesizer.stop()
        runCatching { tts?.stop() }
    }

    fun isRecognitionAvailable(): Boolean = SpeechRecognizer.isRecognitionAvailable(context)

    fun isFallbackRecordingActive(): Boolean = fallbackRecordingActive.get()

    private fun cleanupRecognizerImmediate() {
        runCatching {
            speechRecognizer?.stopListening()
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        }
        speechRecognizer = null
    }

    fun startListening(
        voice: VoiceOption,
        onInterim: (String) -> Unit,
        onResult: (String) -> Unit,
        onError: (String) -> Unit,
    ) {
        val appCtx = context.applicationContext
        val runStart: () -> Unit = {
            val sessionId = ++listeningSessionId
            // Synchronous cleanup on Main thread so we never schedule a delayed destroy that kills the new recognizer!
            cleanupRecognizerImmediate()
            cancelFallbackRecording()

            fallbackOnInterim = onInterim
            fallbackOnResult = onResult
            fallbackOnError = onError

            if (!SpeechRecognizer.isRecognitionAvailable(appCtx)) {
                Log.w(TAG, "SpeechRecognizer unavailable; starting Gemini audio capture fallback")
                startFallbackAudioCapture(sessionId, onInterim, onResult, onError)
            } else {
                val startEpoch = SystemClock.elapsedRealtime()
                var heardSpeech = false
                val recognizer = SpeechRecognizer.createSpeechRecognizer(appCtx)
                speechRecognizer = recognizer

                recognizer.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        if (sessionId != listeningSessionId) return
                        onInterim("Escuchando tu voz…")
                    }

                    override fun onBeginningOfSpeech() {
                        if (sessionId != listeningSessionId) return
                        heardSpeech = true
                    }

                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}

                    override fun onError(error: Int) {
                        if (sessionId != listeningSessionId) return
                        val elapsed = SystemClock.elapsedRealtime() - startEpoch
                        cleanupRecognizerImmediate()

                        val serviceFailure = !heardSpeech && (
                            error == SpeechRecognizer.ERROR_CLIENT ||
                                error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                                error == SpeechRecognizer.ERROR_SERVER ||
                                (error == SpeechRecognizer.ERROR_AUDIO && elapsed < 700L) ||
                                (error == SpeechRecognizer.ERROR_NO_MATCH && elapsed < 500L)
                            )

                        if (serviceFailure) {
                            Log.w(TAG, "SpeechRecognizer failed fast (code=$error, elapsed=$elapsed); falling back to AudioRecord + Gemini")
                            startFallbackAudioCapture(sessionId, onInterim, onResult, onError)
                            return
                        }

                        val msg = when (error) {
                            SpeechRecognizer.ERROR_AUDIO -> "No pude capturar audio del micrófono."
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Falta permiso de micrófono."
                            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Error de red al reconocer voz."
                            SpeechRecognizer.ERROR_NO_MATCH -> "No alcancé a entender lo que dijiste."
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No escuché voz."
                            else -> "No se pudo iniciar el reconocimiento de voz."
                        }
                        onError(msg)
                    }

                    override fun onResults(results: Bundle?) {
                        if (sessionId != listeningSessionId) return
                        cleanupRecognizerImmediate()
                        val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
                        if (text.isNotEmpty()) onResult(text) else onError("No alcancé a entender lo que dijiste.")
                    }

                    override fun onPartialResults(partialResults: Bundle?) {
                        if (sessionId != listeningSessionId) return
                        val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
                        if (partial.isNotEmpty()) onInterim(partial)
                    }

                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })

                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, voice.languageTag)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, voice.languageTag)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                }
                runCatching {
                    recognizer.startListening(intent)
                }.onFailure { e ->
                    Log.e(TAG, "Failed to start SpeechRecognizer; falling back to AudioRecord", e)
                    cleanupRecognizerImmediate()
                    startFallbackAudioCapture(sessionId, onInterim, onResult, onError)
                }
            }
        }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            runStart()
        } else {
            mainHandler.post(runStart)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startFallbackAudioCapture(
        sessionId: Long,
        onInterim: (String) -> Unit,
        onResult: (String) -> Unit,
        onError: (String) -> Unit,
    ) {
        if (sessionId != listeningSessionId) return
        fallbackRecordJob?.cancel()
        fallbackRecordingActive.set(true)
        onInterim("Grabando audio… toca el micrófono para enviar.")

        fallbackRecordJob = ioScope.launch {
            val minBuf = AudioRecord.getMinBufferSize(
                REC_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(3200)

            var recorder: AudioRecord? = null
            val pcmBuffer = ByteArrayOutputStream()
            try {
                recorder = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    REC_SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2,
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    withContext(Dispatchers.Main) {
                        if (sessionId == listeningSessionId) {
                            fallbackRecordingActive.set(false)
                            onError("No se pudo abrir el micrófono en este dispositivo.")
                        }
                    }
                    return@launch
                }

                recorder.startRecording()
                val readBuf = ByteArray(minBuf)
                val startMs = SystemClock.elapsedRealtime()
                while (isActive && fallbackRecordingActive.get() && sessionId == listeningSessionId) {
                    val n = recorder.read(readBuf, 0, readBuf.size)
                    if (n > 0) {
                        pcmBuffer.write(readBuf, 0, n)
                    }
                    if (SystemClock.elapsedRealtime() - startMs >= MAX_FALLBACK_RECORD_MS) {
                        break
                    }
                }
            } catch (e: SecurityException) {
                Log.e(TAG, "Missing RECORD_AUDIO permission", e)
                withContext(Dispatchers.Main) {
                    if (sessionId == listeningSessionId) {
                        fallbackRecordingActive.set(false)
                        onError("Falta permiso de micrófono.")
                    }
                }
                return@launch
            } catch (e: Exception) {
                Log.e(TAG, "AudioRecord capture error", e)
                withContext(Dispatchers.Main) {
                    if (sessionId == listeningSessionId) {
                        fallbackRecordingActive.set(false)
                        onError("No pude capturar audio del micrófono.")
                    }
                }
                return@launch
            } finally {
                fallbackRecordingActive.set(false)
                runCatching { recorder?.stop() }
                runCatching { recorder?.release() }
            }

            if (sessionId != listeningSessionId) return@launch
            val pcmBytes = pcmBuffer.toByteArray()
            if (pcmBytes.size < REC_SAMPLE_RATE) { // < 0.5s
                withContext(Dispatchers.Main) {
                    if (sessionId == listeningSessionId) onError("Grabación muy corta, intenta hablar más tiempo.")
                }
                return@launch
            }

            withContext(Dispatchers.Main) {
                if (sessionId == listeningSessionId) onInterim("Transcribiendo tu voz…")
            }

            val wavBytes = encodePcmToWav(pcmBytes, REC_SAMPLE_RATE)
            val userKey = geminiApiKeyProvider()
            val transcript = if (userKey.isBlank()) {
                ""
            } else {
                runCatching {
                    withTimeout(20_000L) {
                        geminiRestClient.transcribeAudio(
                            apiKey = userKey,
                            wavBytes = wavBytes,
                            prompt = "Transcribe exactamente lo que dice la persona en español. Responde solo con el texto transcrito, sin comillas ni notas. Si no hay voz clara, responde exactamente: VACIO",
                        )
                    }
                }.getOrElse { e ->
                    Log.e(TAG, "Gemini audio transcription failed", e)
                    ""
                }
            }

            withContext(Dispatchers.Main) {
                if (sessionId != listeningSessionId) return@withContext
                if (transcript.isBlank() || transcript.equals("VACIO", ignoreCase = true)) {
                    onError("No alcancé a entender lo que dijiste.")
                } else {
                    onResult(transcript)
                }
            }
        }
    }

    fun finishFallbackRecording() {
        fallbackRecordingActive.set(false)
    }

    private fun cancelFallbackRecording() {
        fallbackRecordingActive.set(false)
        fallbackRecordJob?.cancel()
        fallbackRecordJob = null
    }

    fun stopListening() {
        val runStop = {
            listeningSessionId++
            cleanupRecognizerImmediate()
            cancelFallbackRecording()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runStop()
        } else {
            mainHandler.post(runStop)
        }
    }

    private fun encodePcmToWav(pcm: ByteArray, sampleRate: Int): ByteArray {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        val byteRate = sampleRate * 2 // 16-bit mono
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + pcm.size)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16) // PCM chunk size
        header.putShort(1) // PCM format
        header.putShort(1) // mono
        header.putInt(sampleRate)
        header.putInt(byteRate)
        header.putShort(2) // block align
        header.putShort(16) // bits per sample
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(pcm.size)
        return header.array() + pcm
    }

    fun release() {
        stopSpeaking()
        stopListening()
        ioScope.cancel()
        runCatching { tts?.shutdown() }
        tts = null
    }

    companion object {
        internal fun pickBestSystemVoiceName(
            available: List<SystemVoiceDescriptor>,
            voice: VoiceOption,
        ): String? {
            if (available.isEmpty() || voice.isGeminiNative) return null
            val spanish = available.filter { v ->
                v.isInstalled && (
                    v.languageTag.equals("es", ignoreCase = true) ||
                        v.languageTag.startsWith("es-", ignoreCase = true) ||
                        v.languageTag.startsWith("es_", ignoreCase = true)
                    )
            }
            if (spanish.isEmpty()) return null

            val preferLocal = spanish.filter { !it.isNetwork }.ifEmpty { spanish }
            val targetTag = voice.languageTag.replace('_', '-').lowercase()
            val exactLocaleMatches = preferLocal.filter {
                it.languageTag.replace('_', '-').lowercase() == targetTag
            }

            val pool = exactLocaleMatches.ifEmpty { preferLocal }
                .sortedWith(
                    compareByDescending<SystemVoiceDescriptor> { it.quality }
                        .thenByDescending { desc ->
                            val l = desc.name.lowercase()
                            if ("neural" in l || "natural" in l || "wavenet" in l || "hq" in l) 1 else 0
                        }
                        .thenBy { it.name.lowercase() },
                )

            val localVoiceOptions = VoiceOption.entries.filter { !it.isGeminiNative }
            val slot = localVoiceOptions.indexOf(voice).coerceAtLeast(0)
            return pool[slot % pool.size].name
        }
    }
}
