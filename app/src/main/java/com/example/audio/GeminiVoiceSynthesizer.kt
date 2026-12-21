package com.example.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.util.Log
import com.example.avatar3d.AvatarLiveTelemetry
import com.example.data.GeminiRestClient
import com.example.domain.Emotion
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.InlineDataPart
import com.google.firebase.ai.type.PublicPreviewAPI
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.SpeechConfig
import com.google.firebase.ai.type.SpeechMetadata
import com.google.firebase.ai.type.TextPart
import com.google.firebase.ai.type.Voice
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.sqrt

private const val TAG = "GeminiVoiceSynthesizer"
private const val DEFAULT_SAMPLE_RATE_HZ = 24_000
private const val ANALYSIS_FRAME_BYTES = 960 // 20ms of 24kHz 16-bit mono PCM (480 samples)
private const val WRITE_SLICE_BYTES = 1920   // 40ms write slice
private const val HARDWARE_OUTPUT_LATENCY_MS = 32L
private const val PRIMARY_TTS_TIMEOUT_MS = 18_000L
private const val FALLBACK_TTS_TIMEOUT_MS = 14_000L
private const val TOTAL_TTS_BUDGET_MS = 45_000L

private val TRANSIENT_HTTP_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_REGEX = Regex("\\b(?:401|403)\\b")
private val MODEL_UNAVAILABLE_REGEX = Regex("\\b(?:404|not found|not supported|deprecated|sunset|retired|no longer available)\\b", RegexOption.IGNORE_CASE)
private val RATE_MIME_REGEX = Regex("rate\\s*=\\s*(\\d{4,6})", RegexOption.IGNORE_CASE)
private val TRANSIENT_PHRASES = listOf(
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

internal data class WavHeaderInfo(
    val sampleRateHz: Int,
    val channels: Int,
    val bitsPerSample: Int,
    val dataOffset: Int,
    val dataSize: Int = -1,
)

internal data class ExtractedPcmPayload(
    val pcm: ByteArray,
    val sampleRateHz: Int,
    val channelCount: Int,
)

@OptIn(PublicPreviewAPI::class)
class GeminiVoiceSynthesizer(
    private val cacheDir: File? = null,
    private val geminiRestClient: GeminiRestClient = GeminiRestClient(),
) {

    private val activeTrack = AtomicReference<AudioTrack?>(null)
    private val activePlayer = AtomicReference<MediaPlayer?>(null)

    private fun createTtsModel(
        modelName: String,
        voiceName: String,
        languageCode: String?,
    ): GenerativeModel = Firebase.ai.generativeModel(
        modelName = modelName,
        generationConfig = generationConfig {
            responseModalities = listOf(ResponseModality.AUDIO)
            speechConfig = if (!languageCode.isNullOrBlank()) {
                SpeechConfig(
                    voice = Voice(voiceName),
                    languageCode = languageCode,
                )
            } else {
                SpeechConfig(voice = Voice(voiceName))
            }
        },
    )

    internal data class TtsAttempt(
        val modelName: String,
        val useLanguageCode: Boolean,
        val useStyleMetadata: Boolean,
        val unaryFallback: Boolean,
        val timeoutMs: Long,
    )

    private fun isTransientFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        if (e is ServerException) {
            val msg = e.message.orEmpty().lowercase()
            if ("app check" in msg || NON_TRANSIENT_HTTP_REGEX.containsMatchIn(msg)) return false
            return TRANSIENT_HTTP_REGEX.containsMatchIn(msg) ||
                TRANSIENT_PHRASES.any { it in msg }
        }
        return false
    }

    private fun isConfigOrEmptyRetryable(e: Exception): Boolean {
        val msg = e.message.orEmpty()
        val lower = msg.lowercase()
        if ("app check" in lower || "401" in lower || "403" in lower) return false
        return e is IllegalStateException || shouldRetryTtsMessage(msg)
    }

    private fun styleForEmotion(emotion: Emotion): String = when (emotion) {
        Emotion.HAPPY -> "warm, cheerful, bright, natural female Latin American Spanish voice"
        Emotion.LOVE, Emotion.TIERNA -> "soft, affectionate, warm, empathetic female Latin American Spanish voice"
        Emotion.SAD, Emotion.AGOTADA -> "gentle, softly subdued, empathetic female Latin American Spanish voice"
        Emotion.ANGRY, Emotion.ESTRESADA -> "firm, tense, concise, expressive female Latin American Spanish voice"
        Emotion.SLEEP -> "calm, relaxed, unhurried, quiet female Latin American Spanish voice"
        Emotion.NEUTRAL -> "natural, warm, conversational, clear female Latin American Spanish voice"
    }

    suspend fun speakStreaming(
        text: String,
        voiceName: String,
        languageCode: String,
        emotion: Emotion,
        volume: Float,
        telemetry: AvatarLiveTelemetry,
        onAudioStart: () -> Unit,
        apiKey: String = "",
    ) = withContext(Dispatchers.IO) {
        val cleanText = text.trim()
        if (cleanText.isEmpty()) return@withContext
        val key = geminiRestClient.normalizeApiKey(apiKey)
        if (key.isBlank()) {
            throw IllegalArgumentException("Configura tu API Key de Gemini para usar voces naturales.")
        }

        val attempts = buildTtsAttemptChain()
        val deadlineMs = System.currentTimeMillis() + TOTAL_TTS_BUDGET_MS
        var lastError: Exception? = null
        val style = styleForEmotion(emotion)

        for ((index, attempt) in attempts.withIndex()) {
            val remainingMs = deadlineMs - System.currentTimeMillis()
            if (remainingMs < 2_500L) break
            val isLast = index == attempts.lastIndex
            val attemptTimeoutMs = minOf(attempt.timeoutMs, remainingMs)
            try {
                val audio = geminiRestClient.synthesizeAudio(
                    apiKey = key,
                    modelName = attempt.modelName,
                    text = cleanText,
                    voiceName = voiceName,
                    stylePrompt = if (attempt.useStyleMetadata) style else null,
                    languageCode = if (attempt.useLanguageCode) languageCode else null,
                    timeoutMs = attemptTimeoutMs,
                )
                playInlineAudio(
                    rawBytes = audio.bytes,
                    mimeType = audio.mimeType,
                    volume = volume,
                    telemetry = telemetry,
                    onAudioStart = onAudioStart,
                )
                return@withContext
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                lastError = e
                if (isLast) throw e
                Log.w(TAG, "Gemini TTS attempt ${attempt.modelName} timed out; trying next fallback", e)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                if (isLast || (!isTransientFailure(e) && !isConfigOrEmptyRetryable(e))) throw e
                Log.w(TAG, "Gemini TTS attempt ${attempt.modelName} failed (${e.message}); trying next fallback")
            }
        }
        throw lastError ?: IllegalStateException("No se pudo sintetizar audio con Gemini.")
    }

    private suspend fun playInlineAudio(
        rawBytes: ByteArray,
        mimeType: String,
        volume: Float,
        telemetry: AvatarLiveTelemetry,
        onAudioStart: () -> Unit,
    ) {
        stop()
        if (rawBytes.isEmpty()) throw IllegalStateException("Gemini TTS devolvió audio vacío.")
        val lowerMime = mimeType.lowercase()
        if (isEncodedNonPcmMime(lowerMime)) {
            playEncodedAudioBytes(
                bytes = rawBytes,
                mimeType = lowerMime,
                volume = volume,
                telemetry = telemetry,
                onAudioStart = onAudioStart,
            )
            return
        }

        val extracted = extractPcmPayload(rawBytes, lowerMime)
        val sampleRateHz = extracted.sampleRateHz
        val channelCount = extracted.channelCount
        val pcm = extracted.pcm
        val evenLen = pcm.size and 1.inv()
        if (evenLen <= 0) throw IllegalStateException("Gemini TTS no devolvió muestras PCM válidas.")
        applyEdgeFade(pcm, evenLen, sampleRateHz, channelCount)

        val channelMask = if (channelCount >= 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        val minBuf = AudioTrack.getMinBufferSize(sampleRateHz, channelMask, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(8192)
        val built = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRateHz)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(channelMask)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(minBuf * 2, 16_384))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        if (built.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { built.release() }
            throw IllegalStateException("AudioTrack no se pudo inicializar (${sampleRateHz}Hz).")
        }
        built.setVolume(volume.coerceIn(0.3f, 1.0f))
        activeTrack.set(built)

        var framesWritten = 0L
        try {
            // Feed acoustic analysis frames for real-time lip-sync
            var pos = 0
            while (pos + ANALYSIS_FRAME_BYTES <= evenLen) {
                val frame = pcm.copyOfRange(pos, pos + ANALYSIS_FRAME_BYTES)
                val (rms, zcr) = analyzePcmFrame(frame, ANALYSIS_FRAME_BYTES)
                telemetry.appendAudioFrame(rms, zcr)
                pos += ANALYSIS_FRAME_BYTES
            }
            telemetry.markAudioStreamComplete()
            telemetry.attachAudioClock {
                val frames = runCatching { built.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(0L)
                ((frames * 1000L / sampleRateHz) - HARDWARE_OUTPUT_LATENCY_MS).coerceAtLeast(0L)
            }
            built.play()
            withContext(Dispatchers.Main) { onAudioStart() }

            var offset = 0
            while (offset < evenLen) {
                currentCoroutineContext().ensureActive()
                val slice = minOf(WRITE_SLICE_BYTES, evenLen - offset)
                val written = built.write(pcm, offset, slice)
                if (written <= 0) break
                framesWritten += written / (2 * channelCount)
                offset += written
            }
            if (framesWritten > 0L) {
                var lastPlayed = -1L
                var lastProgressMs = System.currentTimeMillis()
                val totalDurationMs = (framesWritten * 1000L / sampleRateHz)
                val drainDeadlineMs = lastProgressMs + totalDurationMs + 3_000L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val played = runCatching { built.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(0L)
                    val remainingFrames = framesWritten - played
                    if (remainingFrames <= 0L) break
                    val now = System.currentTimeMillis()
                    if (played != lastPlayed) {
                        lastPlayed = played
                        lastProgressMs = now
                    } else if (now - lastProgressMs > 2_200L || now > drainDeadlineMs) {
                        break
                    }
                    delay((remainingFrames * 1000L / sampleRateHz).coerceIn(20L, 100L))
                }
                delay(45L)
            }
        } finally {
            telemetry.reset()
            releaseTrack(built)
        }
    }

    private suspend fun streamAndPlay(
        model: GenerativeModel,
        prompt: Content,
        volume: Float,
        telemetry: AvatarLiveTelemetry,
        onAudioStart: () -> Unit,
        unaryFallback: Boolean,
    ) {
        stop()

        var track: AudioTrack? = null
        var sampleRateHz = DEFAULT_SAMPLE_RATE_HZ
        var channelCount = 1
        var headerChecked = false
        var startedPlayback = false
        var totalFramesWritten = 0L
        var leftoverByte: Byte? = null

        val analysisAccum = ByteArray(ANALYSIS_FRAME_BYTES)
        var analysisAccumLen = 0
        var encodedBuffer: ByteArrayOutputStream? = null
        var encodedMime = ""

        fun feedAcousticAnalysis(pcm: ByteArray, length: Int) {
            var pos = 0
            while (pos < length) {
                val need = ANALYSIS_FRAME_BYTES - analysisAccumLen
                val take = minOf(need, length - pos)
                System.arraycopy(pcm, pos, analysisAccum, analysisAccumLen, take)
                analysisAccumLen += take
                pos += take
                if (analysisAccumLen == ANALYSIS_FRAME_BYTES) {
                    val (rms, zcr) = analyzePcmFrame(analysisAccum, ANALYSIS_FRAME_BYTES)
                    telemetry.appendAudioFrame(rms, zcr)
                    analysisAccumLen = 0
                }
            }
        }

        fun ensureTrack(rateHz: Int, channels: Int): AudioTrack {
            track?.let { return it }
            val channelMask = if (channels >= 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
            val minBuf = AudioTrack.getMinBufferSize(
                rateHz,
                channelMask,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(8192)
            val bufferSize = maxOf(minBuf * 2, 16_384)

            val built = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(rateHz)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(channelMask)
                        .build()
                )
                .setBufferSizeInBytes(bufferSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            if (built.state != AudioTrack.STATE_INITIALIZED) {
                runCatching { built.release() }
                throw IllegalStateException("AudioTrack no se pudo inicializar (${rateHz}Hz).")
            }
            built.setVolume(volume.coerceIn(0.3f, 1.0f))
            activeTrack.set(built)
            track = built
            return built
        }

        suspend fun processPart(part: InlineDataPart) {
            var bytes = part.inlineData
            if (bytes.isEmpty()) return

            val mime = part.mimeType.lowercase()
            if (encodedBuffer != null || isEncodedNonPcmMime(mime)) {
                if (encodedBuffer == null) {
                    encodedBuffer = ByteArrayOutputStream()
                    encodedMime = mime
                }
                encodedBuffer!!.write(bytes)
                return
            }

            if (!headerChecked) {
                headerChecked = true
                parseSampleRateFromMime(mime)?.let { sampleRateHz = it }
                val wav = parseWavHeader(bytes)
                if (wav != null) {
                    sampleRateHz = wav.sampleRateHz
                    channelCount = wav.channels.coerceIn(1, 2)
                    bytes = sliceWavData(bytes, wav)
                }
            }
            if (bytes.isEmpty()) return

            // Preserve odd-byte chunk alignment so 16-bit PCM samples never byte-swap into static
            val aligned = if (leftoverByte != null) {
                ByteArray(bytes.size + 1).also {
                    it[0] = leftoverByte!!
                    System.arraycopy(bytes, 0, it, 1, bytes.size)
                    leftoverByte = null
                }
            } else {
                bytes
            }
            val evenLen = aligned.size and 1.inv()
            if (aligned.size > evenLen) {
                leftoverByte = aligned[aligned.lastIndex]
            }
            if (evenLen <= 0) return

            feedAcousticAnalysis(aligned, evenLen)

            val active = ensureTrack(sampleRateHz, channelCount)
            if (!startedPlayback) {
                telemetry.attachAudioClock {
                    val frames = runCatching { active.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(0L)
                    ((frames * 1000L / sampleRateHz) - HARDWARE_OUTPUT_LATENCY_MS).coerceAtLeast(0L)
                }
                active.play()
                startedPlayback = true
                withContext(Dispatchers.Main) { onAudioStart() }
            }

            val bytesPerFrame = 2 * channelCount
            var offset = 0
            while (offset < evenLen) {
                currentCoroutineContext().ensureActive()
                val sliceLen = minOf(WRITE_SLICE_BYTES, evenLen - offset)
                val written = active.write(aligned, offset, sliceLen)
                if (written <= 0) break
                totalFramesWritten += written / bytesPerFrame
                offset += written
            }
        }

        try {
            model.generateContentStream(prompt).collect { response ->
                currentCoroutineContext().ensureActive()
                val inlineParts = collectAudioParts(response)
                for (part in inlineParts) {
                    processPart(part)
                }
            }

            // If streaming yielded no audio parts at all and unaryFallback is enabled, try unary generateContent once
            if (totalFramesWritten == 0L && encodedBuffer == null && unaryFallback) {
                currentCoroutineContext().ensureActive()
                val unaryResp = model.generateContent(prompt)
                for (part in collectAudioParts(unaryResp)) {
                    processPart(part)
                }
            }

            if (encodedBuffer != null && encodedBuffer!!.size() > 0) {
                playEncodedAudioBytes(
                    bytes = encodedBuffer!!.toByteArray(),
                    mimeType = encodedMime,
                    volume = volume,
                    telemetry = telemetry,
                    onAudioStart = onAudioStart,
                )
                return
            }

            if (analysisAccumLen >= 2) {
                val (rms, zcr) = analyzePcmFrame(analysisAccum, analysisAccumLen and 1.inv())
                telemetry.appendAudioFrame(rms, zcr)
            }
            telemetry.markAudioStreamComplete()

            val active = track
            if (!startedPlayback || active == null || totalFramesWritten == 0L) {
                throw IllegalStateException("Gemini no devolvió audio para reproducir.")
            }

            // Drain AudioTrack accurately with stall guard for virtual/emulator audio sinks
            var lastPlayed = -1L
            var lastProgressMs = System.currentTimeMillis()
            val expectedDurationMs = (totalFramesWritten * 1000L / sampleRateHz).coerceAtLeast(150L)
            val drainDeadlineMs = System.currentTimeMillis() + expectedDurationMs + 1600L

            while (true) {
                currentCoroutineContext().ensureActive()
                val played = runCatching { active.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(0L)
                val remainingFrames = totalFramesWritten - played
                if (remainingFrames <= 0L) break

                val now = System.currentTimeMillis()
                if (played != lastPlayed) {
                    lastPlayed = played
                    lastProgressMs = now
                } else if (now - lastProgressMs > 2200L || now > drainDeadlineMs) {
                    Log.w(TAG, "AudioTrack drain reached deadline/stall; releasing cleanly")
                    break
                }

                val stepMs = (remainingFrames * 1000L / sampleRateHz).coerceIn(20L, 100L)
                delay(stepMs)
            }
            delay(45L)
        } finally {
            telemetry.reset()
            track?.let { releaseTrack(it) }
        }
    }

    private suspend fun playEncodedAudioBytes(
        bytes: ByteArray,
        mimeType: String,
        volume: Float,
        telemetry: AvatarLiveTelemetry,
        onAudioStart: () -> Unit,
    ) {
        val dir = cacheDir?.takeIf { it.exists() || it.mkdirs() }
            ?: runCatching { File.createTempFile("mur_tts", ".tmp").parentFile }.getOrNull()
        val ext = when {
            "mp3" in mimeType || "mpeg" in mimeType -> ".mp3"
            "ogg" in mimeType -> ".ogg"
            "aac" in mimeType || "mp4" in mimeType || "m4a" in mimeType -> ".m4a"
            "wav" in mimeType -> ".wav"
            else -> ".audio"
        }
        val tmpFile = File.createTempFile("mur_gemini_tts_", ext, dir)
        tmpFile.writeBytes(bytes)

        val done = CompletableDeferred<Unit>()
        val player = MediaPlayer()
        activePlayer.set(player)
        try {
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            val vol = volume.coerceIn(0.3f, 1.0f)
            player.setVolume(vol, vol)
            player.setDataSource(tmpFile.absolutePath)
            player.setOnCompletionListener { done.complete(Unit) }
            player.setOnErrorListener { _, what, extra ->
                done.completeExceptionally(IllegalStateException("MediaPlayer error $what/$extra"))
                true
            }
            player.prepare()
            val durationMs = runCatching { player.duration.toLong() }.getOrDefault(0L)
            telemetry.markAudioStreamComplete()
            telemetry.attachAudioClock(fixedDurationMs = durationMs) {
                runCatching { player.currentPosition.toLong() }.getOrDefault(0L)
            }
            player.start()
            withContext(Dispatchers.Main) { onAudioStart() }

            while (!done.isCompleted) {
                currentCoroutineContext().ensureActive()
                val playing = runCatching { player.isPlaying }.getOrDefault(false)
                telemetry.voiceAmplitude = if (playing) 0.58f else 0f
                delay(60L)
            }
            done.await()
        } finally {
            releasePlayer(player)
            runCatching { tmpFile.delete() }
        }
    }

    private fun collectAudioParts(response: com.google.firebase.ai.type.GenerateContentResponse): List<InlineDataPart> {
        val direct = response.inlineDataParts.filter { it.mimeType.startsWith("audio/") || it.inlineData.isNotEmpty() }
        if (direct.isNotEmpty()) return direct
        return response.candidates
            .flatMap { it.content.parts }
            .filterIsInstance<InlineDataPart>()
    }

    private fun analyzePcmFrame(pcm: ByteArray, length: Int): Pair<Float, Float> {
        val samples = length / 2
        if (samples <= 1) return 0f to 0f
        var sumSq = 0.0
        var zeroCrossings = 0
        var prevSign = 0
        var idx = 0
        while (idx + 1 < length) {
            val lo = pcm[idx].toInt() and 0xFF
            val hi = pcm[idx + 1].toInt()
            val sample = (hi shl 8) or lo
            val norm = sample / 32768.0
            sumSq += norm * norm
            val sign = if (sample >= 0) 1 else -1
            if (prevSign != 0 && sign != prevSign) zeroCrossings++
            prevSign = sign
            idx += 2
        }
        val rms = sqrt(sumSq / samples).toFloat()
        val zcr = (zeroCrossings.toFloat() / (samples - 1).toFloat()).coerceIn(0f, 1f)
        return (rms * 3.8f).coerceIn(0f, 1f) to zcr
    }

    fun stop() {
        activeTrack.getAndSet(null)?.let { releaseTrack(it) }
        activePlayer.getAndSet(null)?.let { releasePlayer(it) }
    }

    private fun releaseTrack(track: AudioTrack) {
        activeTrack.compareAndSet(track, null)
        runCatching {
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                track.pause()
            }
            track.flush()
            track.release()
        }
    }

    private fun releasePlayer(player: MediaPlayer) {
        activePlayer.compareAndSet(player, null)
        runCatching {
            if (player.isPlaying) {
                player.stop()
            }
            player.reset()
            player.release()
        }
    }

    companion object {
        const val PRIMARY_TTS_MODEL = "gemini-3.8-flash-tts"
        const val FALLBACK_TTS_MODEL = "gemini-3.8-flash-lite-tts"
        const val LEGACY_TTS_MODEL = "gemini-3.1-flash-tts-preview"

        /** Cadena ordenada de intentos TTS: modelo vigente con estilo -> lite simple -> sin idioma -> legado. */
        internal fun buildTtsAttemptChain(): List<TtsAttempt> = listOf(
            TtsAttempt(
                modelName = PRIMARY_TTS_MODEL,
                useLanguageCode = true,
                useStyleMetadata = true,
                unaryFallback = false,
                timeoutMs = PRIMARY_TTS_TIMEOUT_MS,
            ),
            TtsAttempt(
                modelName = PRIMARY_TTS_MODEL,
                useLanguageCode = false,
                useStyleMetadata = false,
                unaryFallback = true,
                timeoutMs = FALLBACK_TTS_TIMEOUT_MS,
            ),
            TtsAttempt(
                modelName = FALLBACK_TTS_MODEL,
                useLanguageCode = true,
                useStyleMetadata = false,
                unaryFallback = true,
                timeoutMs = FALLBACK_TTS_TIMEOUT_MS,
            ),
            TtsAttempt(
                modelName = FALLBACK_TTS_MODEL,
                useLanguageCode = false,
                useStyleMetadata = false,
                unaryFallback = true,
                timeoutMs = FALLBACK_TTS_TIMEOUT_MS,
            ),
            TtsAttempt(
                modelName = LEGACY_TTS_MODEL,
                useLanguageCode = false,
                useStyleMetadata = false,
                unaryFallback = true,
                timeoutMs = FALLBACK_TTS_TIMEOUT_MS,
            ),
        )

        internal fun shouldRetryTtsMessage(message: String): Boolean {
            val lower = message.lowercase()
            if ("app check" in lower || NON_TRANSIENT_HTTP_REGEX.containsMatchIn(lower)) return false
            return MODEL_UNAVAILABLE_REGEX.containsMatchIn(lower) ||
                TRANSIENT_HTTP_REGEX.containsMatchIn(lower) ||
                TRANSIENT_PHRASES.any { it in lower } ||
                "400" in lower ||
                "speechmetadata" in lower ||
                "language" in lower ||
                "invalid argument" in lower ||
                "serialization" in lower
        }

        internal fun parseSampleRateFromMime(mimeType: String): Int? {
            val m = RATE_MIME_REGEX.find(mimeType) ?: return null
            return m.groupValues[1].toIntOrNull()?.takeIf { it in 8_000..96_000 }
        }

        internal fun isEncodedNonPcmMime(mimeType: String): Boolean {
            val lower = mimeType.lowercase()
            return "mp3" in lower || "mpeg" in lower || "ogg" in lower || "aac" in lower || "mp4" in lower || "webm" in lower
        }

        internal fun parseWavHeader(bytes: ByteArray): WavHeaderInfo? {
            if (bytes.size < 44) return null
            if (bytes[0] != 'R'.code.toByte() ||
                bytes[1] != 'I'.code.toByte() ||
                bytes[2] != 'F'.code.toByte() ||
                bytes[3] != 'F'.code.toByte() ||
                bytes[8] != 'W'.code.toByte() ||
                bytes[9] != 'A'.code.toByte() ||
                bytes[10] != 'V'.code.toByte() ||
                bytes[11] != 'E'.code.toByte()
            ) {
                return null
            }

            fun u16(off: Int): Int =
                (bytes[off].toInt() and 0xFF) or ((bytes[off + 1].toInt() and 0xFF) shl 8)

            fun u32(off: Int): Int =
                (bytes[off].toInt() and 0xFF) or
                    ((bytes[off + 1].toInt() and 0xFF) shl 8) or
                    ((bytes[off + 2].toInt() and 0xFF) shl 16) or
                    ((bytes[off + 3].toInt() and 0xFF) shl 24)

            val channels = u16(22).coerceIn(1, 2)
            val sampleRate = u32(24).takeIf { it in 8_000..96_000 } ?: DEFAULT_SAMPLE_RATE_HZ
            val bits = u16(34).takeIf { it in listOf(8, 16, 24, 32) } ?: 16

            var offset = 12L
            var dataOffset = 44
            var dataSize = -1
            while (offset + 8L <= bytes.size.toLong()) {
                val off = offset.toInt()
                val id0 = bytes[off].toInt().toChar()
                val id1 = bytes[off + 1].toInt().toChar()
                val id2 = bytes[off + 2].toInt().toChar()
                val id3 = bytes[off + 3].toInt().toChar()
                val chunkSize = u32(off + 4).toLong() and 0xFFFFFFFFL
                if (id0 == 'd' && id1 == 'a' && id2 == 't' && id3 == 'a') {
                    dataOffset = off + 8
                    // Only trust explicit non-sentinel data sizes that fit inside the buffer.
                    dataSize = if (chunkSize in 1L..Int.MAX_VALUE.toLong() && chunkSize != 0xFFFFFFFFL) {
                        minOf(chunkSize, (bytes.size - dataOffset).coerceAtLeast(0).toLong()).toInt()
                    } else {
                        -1
                    }
                    break
                }
                val step = 8L + chunkSize + (chunkSize and 1L)
                if (step <= 8L || offset + step > bytes.size.toLong()) break
                offset += step
            }
            return WavHeaderInfo(
                sampleRateHz = sampleRate,
                channels = channels,
                bitsPerSample = bits,
                dataOffset = dataOffset.coerceAtMost(bytes.size),
                dataSize = dataSize,
            )
        }

        internal fun sliceWavData(rawBytes: ByteArray, wav: WavHeaderInfo): ByteArray {
            if (wav.dataOffset >= rawBytes.size) return ByteArray(0)
            val end = if (wav.dataSize >= 0) {
                (wav.dataOffset + wav.dataSize).coerceAtMost(rawBytes.size)
            } else {
                rawBytes.size
            }
            return if (end > wav.dataOffset) rawBytes.copyOfRange(wav.dataOffset, end) else ByteArray(0)
        }

        internal fun extractPcmPayload(rawBytes: ByteArray, mimeType: String): ExtractedPcmPayload {
            val wav = parseWavHeader(rawBytes)
            if (wav != null) {
                return ExtractedPcmPayload(
                    pcm = sliceWavData(rawBytes, wav),
                    sampleRateHz = wav.sampleRateHz,
                    channelCount = wav.channels.coerceIn(1, 2),
                )
            }
            return ExtractedPcmPayload(
                pcm = rawBytes.copyOf(),
                sampleRateHz = parseSampleRateFromMime(mimeType) ?: DEFAULT_SAMPLE_RATE_HZ,
                channelCount = 1,
            )
        }

        /** Applies a tiny 3ms linear fade-in/out on 16-bit PCM to eliminate click/pop transients on track start/stop. */
        internal fun applyEdgeFade(pcm: ByteArray, evenLen: Int, sampleRateHz: Int, channelCount: Int) {
            val chCount = channelCount.coerceIn(1, 2)
            val bytesPerFrame = 2 * chCount
            val totalFrames = evenLen / bytesPerFrame
            val maxFade = totalFrames / 4
            if (maxFade < 2) return
            val fadeFrames = ((sampleRateHz * 3) / 1000).coerceIn(2, maxFade)
            for (f in 0 until fadeFrames) {
                val gain = f.toFloat() / fadeFrames.toFloat()
                val startFrameOffset = f * bytesPerFrame
                val endFrameOffset = (totalFrames - 1 - f) * bytesPerFrame
                for (ch in 0 until chCount) {
                    scalePcm16Sample(pcm, startFrameOffset + ch * 2, gain)
                    scalePcm16Sample(pcm, endFrameOffset + ch * 2, gain)
                }
            }
        }

        private fun scalePcm16Sample(pcm: ByteArray, offset: Int, gain: Float) {
            val lo = pcm[offset].toInt() and 0xFF
            val hi = pcm[offset + 1].toInt()
            val sample = (hi shl 8) or lo
            val scaled = (sample * gain).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            pcm[offset] = (scaled and 0xFF).toByte()
            pcm[offset + 1] = ((scaled ushr 8) and 0xFF).toByte()
        }
    }
}
