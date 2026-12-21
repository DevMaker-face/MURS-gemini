package com.example.domain

import java.text.Normalizer

/**
 * Procesador regla-a-visema para español neutro (portado y refinado de public/lipsync-es.mjs).
 * Genera secuencias de visemas Oculus con offsets normalizados [0..1] para co-articulación fluida
 * acoplada a la envolvente acústica real del audio.
 */
object LipsyncEs {

    data class VisemeTrack(
        val visemes: List<String>,
        val startOffsetsMs: List<Long>,
        val durationsMs: List<Long>,
        val normStarts: List<Float>,
        val normDurations: List<Float>,
        val totalDurationMs: Long,
    )

    private val charVisemes = mapOf(
        'a' to "aa", 'á' to "aa", 'à' to "aa", 'ä' to "aa",
        'e' to "E", 'é' to "E", 'è' to "E",
        'i' to "I", 'í' to "I", 'ì' to "I",
        'o' to "O", 'ó' to "O", 'ò' to "O",
        'u' to "U", 'ú' to "U", 'ù' to "U", 'ü' to "U", 'w' to "U",
        'b' to "PP", 'p' to "PP", 'm' to "PP",
        'f' to "FF", 'v' to "PP",
        'd' to "DD", 't' to "DD",
        'c' to "kk", 'k' to "kk", 'g' to "kk", 'q' to "kk",
        'j' to "CH", 'x' to "SS",
        's' to "SS", 'z' to "SS",
        'ñ' to "nn", 'n' to "nn", 'l' to "nn",
        'y' to "I",
        'r' to "RR",
    )

    private const val FRONT_VOWELS = "eéèiíìü"

    private val visemeDurations = mapOf(
        "aa" to 1.25f, "E" to 1.15f, "I" to 1.10f, "O" to 1.25f, "U" to 1.18f,
        "PP" to 0.72f, "SS" to 0.92f, "DD" to 0.75f, "FF" to 0.85f,
        "kk" to 0.78f, "nn" to 0.78f, "RR" to 0.78f, "CH" to 0.95f, "sil" to 0.85f,
    )

    private val specialDurations = mapOf(
        ' ' to 0.35f, ',' to 2.2f, '-' to 0.4f, ';' to 1.8f, ':' to 1.8f, '.' to 2.8f, '!' to 2.5f, '?' to 2.5f,
    )

    fun estimateTotalSpeechMs(text: String, rateMultiplier: Float = 1f): Long {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return 800L
        val rate = rateMultiplier.coerceIn(0.65f, 1.45f)
        var ms = 220f
        for (ch in trimmed) {
            ms += when (ch) {
                ' ' -> 28f
                ',' , ';' , ':' -> 185f
                '.' , '!' , '?' -> 330f
                else -> 58f
            } / rate
        }
        return ms.toLong().coerceAtLeast(900L)
    }

    fun textToVisemes(text: String, estimatedTotalMs: Long): VisemeTrack {
        val clean = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFC)
        val visemes = mutableListOf<String>()
        val relStarts = mutableListOf<Float>()
        val relDurs = mutableListOf<Float>()
        var relTime = 0f

        fun push(viseme: String) {
            if (visemes.isNotEmpty() && visemes.last() == viseme) {
                val d = 0.65f * (visemeDurations[viseme] ?: 1f)
                relDurs[relDurs.lastIndex] += d
                relTime += d
            } else {
                val d = visemeDurations[viseme] ?: 1f
                visemes += viseme
                relStarts += relTime
                relDurs += d
                relTime += d
            }
        }

        val chars = clean.toCharArray()
        var i = 0
        while (i < chars.size) {
            val c = chars[i]
            val c1 = chars.getOrNull(i + 1)
            val c2 = chars.getOrNull(i + 2)

            if (c == 'c' && c1 == 'h') { push("CH"); i += 2; continue }
            if (c == 'l' && c1 == 'l') { push("I"); i += 2; continue }
            if (c == 'r' && c1 == 'r') { push("RR"); i += 2; continue }
            if (c == 'q') {
                push("kk")
                i += if (c1 == 'u' && c2 != null && c2 in FRONT_VOWELS) 2 else 1
                continue
            }
            if (c == 'g') {
                if ((c1 == 'u' && c2 != null && c2 in FRONT_VOWELS) || c1 == 'ü') {
                    push("kk"); i += 2
                } else {
                    push(if (c1 != null && c1 in FRONT_VOWELS) "CH" else "kk"); i++
                }
                continue
            }
            if (c == 'c') {
                if (c1 == 'ü') {
                    push("SS"); i += 2
                } else {
                    push(if (c1 != null && c1 in FRONT_VOWELS) "SS" else "kk"); i++
                }
                continue
            }
            if (c == 'h') { i++; continue }
            if (c == 'y') {
                val prevLetter = chars.getOrNull(i - 1)?.isLetter() == true
                val nextLetter = c1?.isLetter() == true
                if (!prevLetter && !nextLetter) { push("I"); i++; continue }
                push("I"); i++; continue
            }
            if (c == 'x') {
                push("kk"); push("SS"); i++; continue
            }
            if (c == 'r') {
                val prevLetter = chars.getOrNull(i - 1)?.isLetter() == true
                push(if (!prevLetter) "RR" else "DD"); i++; continue
            }

            val mapped = charVisemes[c] ?: if (c.isLetter()) {
                val base = Normalizer.normalize(c.toString(), Normalizer.Form.NFD).firstOrNull()
                base?.let { charVisemes[it] }
            } else null

            if (mapped != null) {
                push(mapped)
            } else {
                val pause = specialDurations[c] ?: 0f
                if (pause > 0.5f) {
                    push("sil")
                } else if (pause > 0f && visemes.isNotEmpty()) {
                    relDurs[relDurs.lastIndex] += pause
                    relTime += pause
                }
            }
            i++
        }

        if (visemes.isEmpty() || relTime <= 0f) {
            return VisemeTrack(
                visemes = listOf("sil"),
                startOffsetsMs = listOf(0L),
                durationsMs = listOf(estimatedTotalMs),
                normStarts = listOf(0f),
                normDurations = listOf(1f),
                totalDurationMs = estimatedTotalMs,
            )
        }

        val scale = estimatedTotalMs.toFloat() / relTime
        return VisemeTrack(
            visemes = visemes,
            startOffsetsMs = relStarts.map { (it * scale).toLong() },
            durationsMs = relDurs.map { (it * scale).toLong().coerceAtLeast(35L) },
            normStarts = relStarts.map { (it / relTime).coerceIn(0f, 1f) },
            normDurations = relDurs.map { (it / relTime).coerceAtLeast(0.002f) },
            totalDurationMs = estimatedTotalMs,
        )
    }

    /**
     * Calcula qué palabra ocurre en qué milisegundo aproximado para sincronizar gestos.
     */
    fun estimateWordTimings(text: String, rateMultiplier: Float = 1f): List<Pair<String, Long>> {
        val words = text.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.isEmpty()) return emptyList()
        val msPerChar = (62f / rateMultiplier.coerceIn(0.6f, 1.5f))
        var cursorMs = 110L
        return words.map { raw ->
            val normalized = Normalizer.normalize(raw.lowercase(), Normalizer.Form.NFD)
                .replace(Regex("[\\u0300-\\u036f]"), "")
                .replace(Regex("[^\\p{L}\\p{N}]"), "")
            val start = cursorMs
            val punctPause = if (raw.endsWith('.') || raw.endsWith('!') || raw.endsWith('?')) 240L else if (raw.endsWith(',')) 140L else 48L
            cursorMs += (raw.length * msPerChar).toLong().coerceAtLeast(140L) + punctPause
            normalized to start
        }
    }
}
