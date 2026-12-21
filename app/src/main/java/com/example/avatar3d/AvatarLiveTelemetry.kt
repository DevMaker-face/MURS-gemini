package com.example.avatar3d

import com.example.domain.LipsyncEs
import kotlin.math.abs

/**
 * Canal lock-free de telemetría de voz y lip-sync acústico+fonémico a 60 Hz para el renderizador 3D,
 * sincronizado directamente con AudioTrack.playbackHeadPosition para evitar desfase por búfer de red.
 */
class AvatarLiveTelemetry {

    data class MouthFrame(
        val primaryViseme: String = "sil",
        val primaryWeight: Float = 0f,
        val secondaryViseme: String = "sil",
        val secondaryWeight: Float = 0f,
        val amplitude: Float = 0f,
        val jawSupplement: Float = 0f,
        val lipSpread: Float = 0f,
        val lipFunnel: Float = 0f,
    )

    private data class AcousticFrame(
        val rms: Float,
        val zcr: Float,
    )

    @Volatile
    var currentViseme: String = "sil"

    @Volatile
    var voiceAmplitude: Float = 0f

    @Volatile
    var isAudioActive: Boolean = false

    @Volatile
    private var playbackMsProvider: (() -> Long)? = null

    @Volatile
    private var estimatedTextDurationMs: Long = 1200L

    @Volatile
    private var streamComplete: Boolean = false

    @Volatile
    private var totalStreamedMs: Long = 0L

    @Volatile
    private var fixedTotalDurationMs: Long = 0L

    private val frameLock = Any()
    private val acousticFrames = ArrayList<AcousticFrame>(512)
    private var track: LipsyncEs.VisemeTrack? = null

    fun prepareSpeech(visemeTrack: LipsyncEs.VisemeTrack) {
        synchronized(frameLock) {
            acousticFrames.clear()
            track = visemeTrack
            estimatedTextDurationMs = visemeTrack.totalDurationMs.coerceAtLeast(600L)
            streamComplete = false
            totalStreamedMs = 0L
            fixedTotalDurationMs = 0L
        }
        playbackMsProvider = null
        currentViseme = "sil"
        voiceAmplitude = 0f
        isAudioActive = false
    }

    fun attachAudioClock(fixedDurationMs: Long = 0L, provider: () -> Long) {
        fixedTotalDurationMs = fixedDurationMs.coerceAtLeast(0L)
        playbackMsProvider = provider
        isAudioActive = true
    }

    fun appendAudioFrame(rms: Float, zcr: Float) {
        synchronized(frameLock) {
            acousticFrames += AcousticFrame(rms = rms, zcr = zcr)
            totalStreamedMs = acousticFrames.size * FRAME_MS
        }
    }

    fun markAudioStreamComplete() {
        synchronized(frameLock) {
            streamComplete = true
            totalStreamedMs = acousticFrames.size * FRAME_MS
        }
    }

    fun speechProgress(): Float? {
        val provider = playbackMsProvider ?: return null
        val playedMs = provider().coerceAtLeast(0L)
        val totalRefMs = synchronized(frameLock) {
            val fixed = fixedTotalDurationMs
            val streamed = totalStreamedMs
            when {
                fixed > 200L -> fixed
                streamComplete && streamed > 250L -> streamed
                streamed > estimatedTextDurationMs -> streamed + 350L
                else -> estimatedTextDurationMs
            }.coerceAtLeast(600L)
        }
        return (playedMs.toFloat() / totalRefMs.toFloat()).coerceIn(0f, 1f)
    }

    /**
     * Calcula la forma labial exacta para el milisegundo real que está sonando en el altavoz.
     */
    fun sampleMouthFrame(): MouthFrame {
        val provider = playbackMsProvider
        if (provider == null) {
            // Modo fallback sin reloj PCM directo (TTS local del sistema)
            val amp = voiceAmplitude.coerceIn(0f, 1f)
            val v = currentViseme
            if (v == "sil" && amp < 0.03f) return MouthFrame()
            val jaw = when (v) {
                "aa" -> 0.14f
                "O" -> 0.10f
                "E" -> 0.08f
                else -> 0.04f
            } * (0.4f + amp * 0.6f)
            return MouthFrame(
                primaryViseme = v,
                primaryWeight = (0.45f + amp * 0.42f).coerceIn(0f, 0.85f),
                amplitude = amp,
                jawSupplement = jaw,
            )
        }

        val playedMs = provider().coerceAtLeast(0L)
        val acoustic = sampleAcousticAt(playedMs)
        val rawRms = acoustic.rms
        val zcr = acoustic.zcr

        // Puerta de ruido suave: cierra la boca en pausas respiratorias reales entre palabras
        val env = ((rawRms - 0.025f) / 0.55f).coerceIn(0f, 1f)
        voiceAmplitude = env
        if (env <= 0.015f) {
            currentViseme = "sil"
            return MouthFrame(
                primaryViseme = "sil",
                primaryWeight = 0.25f,
                amplitude = 0f,
            )
        }

        val localTrack: LipsyncEs.VisemeTrack?
        val totalRefMs: Long
        synchronized(frameLock) {
            localTrack = track
            val streamed = totalStreamedMs
            totalRefMs = when {
                streamComplete && streamed > 250L -> streamed
                streamed > estimatedTextDurationMs -> streamed + 350L
                else -> estimatedTextDurationMs
            }.coerceAtLeast(600L)
        }

        val progress = (playedMs.toFloat() / totalRefMs.toFloat()).coerceIn(0f, 0.999f)
        val pair = resolveVisemePair(localTrack, progress)
        var primary = pair.first
        var secondary = pair.second
        var blend = pair.third

        // Clasificador acústico en tiempo real:
        // Si hay sibilancia / fricción clara (ZCR alto), prioriza SS / FF aunque el texto vaya ±50 ms
        if (zcr > 0.30f && env < 0.72f) {
            if (primary != "SS" && primary != "FF" && primary != "CH") {
                secondary = primary
                primary = if (zcr > 0.38f) "SS" else "FF"
                blend = 0.35f
            }
        } else if (zcr < 0.14f && env > 0.42f && primary in CONSONANT_CLOSURES) {
            // Si el sonido actual es una vocal sonora intensa, co-articula hacia la vocal vecina
            if (secondary in OPEN_VOWELS) {
                val tmp = primary
                primary = secondary
                secondary = tmp
                blend = 0.28f
            } else {
                primary = "aa"
                blend = 0.25f
            }
        }

        currentViseme = primary

        // Modulación natural sin doble apertura excesiva (los viseme_* ya abren mandíbula)
        val baseWeight = (0.36f + env * 0.50f).coerceIn(0f, 0.84f)
        val primaryW = baseWeight * (1f - blend * 0.35f)
        val secondaryW = if (secondary != "sil" && secondary != primary) {
            baseWeight * blend * 0.55f
        } else 0f

        val jawSupp = when (primary) {
            "aa" -> env * 0.14f
            "O" -> env * 0.09f
            "E" -> env * 0.06f
            "U", "I" -> env * 0.03f
            "PP", "SS", "FF" -> 0f
            else -> env * 0.04f
        }
        val lipSpread = if ((primary == "E" || primary == "I") && env > 0.1f) env * 0.18f else 0f
        val lipFunnel = if ((primary == "O" || primary == "U") && env > 0.1f) env * 0.20f else 0f

        return MouthFrame(
            primaryViseme = primary,
            primaryWeight = primaryW,
            secondaryViseme = secondary,
            secondaryWeight = secondaryW,
            amplitude = env,
            jawSupplement = jawSupp,
            lipSpread = lipSpread,
            lipFunnel = lipFunnel,
        )
    }

    private fun sampleAcousticAt(playedMs: Long): AcousticFrame {
        synchronized(frameLock) {
            if (acousticFrames.isEmpty()) return AcousticFrame(0f, 0f)
            val exactIdx = playedMs.toFloat() / FRAME_MS.toFloat()
            val idx0 = exactIdx.toInt().coerceIn(0, acousticFrames.lastIndex)
            val idx1 = (idx0 + 1).coerceIn(0, acousticFrames.lastIndex)
            val frac = (exactIdx - idx0).coerceIn(0f, 1f)
            val f0 = acousticFrames[idx0]
            val f1 = acousticFrames[idx1]
            // Suaviza también con frame previo para evitar saltos bruscos de 1 frame
            val prevRms = if (idx0 > 0) acousticFrames[idx0 - 1].rms else f0.rms
            val rms = (prevRms * 0.2f + (f0.rms + (f1.rms - f0.rms) * frac) * 0.8f)
            val zcr = f0.zcr + (f1.zcr - f0.zcr) * frac
            return AcousticFrame(rms = rms, zcr = zcr)
        }
    }

    private fun resolveVisemePair(
        visemeTrack: LipsyncEs.VisemeTrack?,
        progress: Float,
    ): Triple<String, String, Float> {
        if (visemeTrack == null || visemeTrack.visemes.isEmpty()) {
            return Triple("aa", "O", 0.2f)
        }
        val normStarts = visemeTrack.normStarts
        val normDurs = visemeTrack.normDurations
        val count = visemeTrack.visemes.size

        // Búsqueda binaria sobre inicio normalizado
        var lo = 0
        var hi = count - 1
        var idx = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (normStarts[mid] <= progress) {
                idx = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }

        val current = visemeTrack.visemes[idx]
        val start = normStarts[idx]
        val dur = normDurs[idx].coerceAtLeast(0.002f)
        val localProgress = ((progress - start) / dur).coerceIn(0f, 1f)

        // Co-articulación suave en los bordes de cada fonema (primer/último 35%)
        val neighbor = when {
            localProgress > 0.62f && idx + 1 < count -> visemeTrack.visemes[idx + 1]
            localProgress < 0.32f && idx > 0 -> visemeTrack.visemes[idx - 1]
            else -> current
        }
        val blend = when {
            neighbor == current -> 0f
            localProgress > 0.62f -> ((localProgress - 0.62f) / 0.38f) * 0.75f
            localProgress < 0.32f -> ((0.32f - localProgress) / 0.32f) * 0.65f
            else -> 0f
        }
        return Triple(current, neighbor, abs(blend))
    }

    fun reset() {
        synchronized(frameLock) {
            acousticFrames.clear()
            track = null
            streamComplete = false
            totalStreamedMs = 0L
        }
        playbackMsProvider = null
        currentViseme = "sil"
        voiceAmplitude = 0f
        isAudioActive = false
    }

    private companion object {
        const val FRAME_MS = 20L
        val CONSONANT_CLOSURES = setOf("PP", "FF", "SS", "DD", "kk", "nn", "TH")
        val OPEN_VOWELS = setOf("aa", "E", "I", "O", "U")
    }
}
