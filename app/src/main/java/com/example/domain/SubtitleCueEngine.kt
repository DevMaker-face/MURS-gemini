package com.example.domain

/**
 * Splits spoken text into dynamic 2-line caption cues and maps character indices or
 * normalized audio playback progress [0..1] to the active caption chunk.
 */
object SubtitleCueEngine {

    data class SubtitleCue(
        val text: String,
        val startChar: Int,
        val endChar: Int,
        val startFraction: Float,
        val endFraction: Float,
    )

    fun buildCues(
        fullText: String,
        maxCharsPerCue: Int = 78,
    ): List<SubtitleCue> {
        val clean = fullText.replace(Regex("\\s+"), " ").trim()
        if (clean.isEmpty()) return emptyList()

        val limit = maxCharsPerCue.coerceIn(36, 120)
        val rawSegments = mutableListOf<Triple<String, Int, Int>>()
        var cursor = 0
        val n = clean.length

        while (cursor < n) {
            while (cursor < n && clean[cursor] == ' ') cursor++
            if (cursor >= n) break

            val maxEnd = (cursor + limit).coerceAtMost(n)
            val splitEnd = if (maxEnd == n) {
                n
            } else {
                val window = clean.substring(cursor, maxEnd)
                val minSentenceOffset = (limit * 0.42f).toInt()
                val sentenceIdx = findLastSentenceBreak(window, minSentenceOffset)
                val commaIdx = findLastClauseBreak(window, (limit * 0.50f).toInt())
                val spaceIdx = window.lastIndexOf(' ')

                when {
                    sentenceIdx > 0 -> cursor + sentenceIdx + 1
                    commaIdx > 0 -> cursor + commaIdx + 1
                    spaceIdx > 6 -> cursor + spaceIdx
                    else -> {
                        val nextSpace = clean.indexOf(' ', cursor)
                        if (nextSpace in (cursor + 1)..(cursor + limit + 16)) nextSpace else maxEnd
                    }
                }
            }

            val segmentText = clean.substring(cursor, splitEnd).trim()
            if (segmentText.isNotEmpty()) {
                rawSegments += Triple(segmentText, cursor, splitEnd)
            }
            cursor = splitEnd
        }

        if (rawSegments.isEmpty()) return emptyList()

        val weights = rawSegments.map { (seg, _, _) -> estimateSegmentWeight(seg) }
        val totalWeight = weights.sum().coerceAtLeast(1f)
        var acc = 0f

        return rawSegments.mapIndexed { idx, (seg, start, end) ->
            val w = weights[idx]
            val startFrac = (acc / totalWeight).coerceIn(0f, 1f)
            acc += w
            val endFrac = if (idx == rawSegments.lastIndex) 1f else (acc / totalWeight).coerceIn(startFrac, 1f)
            SubtitleCue(
                text = seg,
                startChar = start,
                endChar = end,
                startFraction = startFrac,
                endFraction = endFrac,
            )
        }
    }

    fun cueForProgress(cues: List<SubtitleCue>, progress: Float): SubtitleCue? {
        if (cues.isEmpty()) return null
        val p = progress.coerceIn(0f, 1f)
        return cues.firstOrNull { p >= it.startFraction && p < it.endFraction } ?: cues.last()
    }

    fun cueForCharIndex(cues: List<SubtitleCue>, charIndex: Int): SubtitleCue? {
        if (cues.isEmpty()) return null
        val idx = charIndex.coerceAtLeast(0)
        return cues.firstOrNull { idx in it.startChar until it.endChar }
            ?: cues.lastOrNull { idx >= it.startChar }
            ?: cues.first()
    }

    /**
     * For live speech recognition interim transcripts, keeps only the trailing 2-line window
     * at clean word boundaries so live dictation remains readable.
     */
    fun tailWindow(text: String, maxChars: Int = 78): String {
        val clean = text.replace(Regex("\\s+"), " ").trim()
        if (clean.length <= maxChars) return clean
        val start = clean.length - maxChars
        val firstSpace = clean.indexOf(' ', start)
        return if (firstSpace in (start + 1) until clean.length - 8) {
            "…" + clean.substring(firstSpace + 1).trimStart()
        } else {
            "…" + clean.substring(start).trimStart()
        }
    }

    private fun findLastSentenceBreak(window: String, minOffset: Int): Int {
        for (i in window.lastIndex downTo minOffset.coerceAtLeast(0)) {
            val c = window[i]
            if ((c == '.' || c == '!' || c == '?') && (i == window.lastIndex || window[i + 1] == ' ')) {
                return i
            }
        }
        return -1
    }

    private fun findLastClauseBreak(window: String, minOffset: Int): Int {
        for (i in window.lastIndex downTo minOffset.coerceAtLeast(0)) {
            val c = window[i]
            if ((c == ',' || c == ';' || c == ':') && (i == window.lastIndex || window[i + 1] == ' ')) {
                return i
            }
        }
        return -1
    }

    private fun estimateSegmentWeight(segment: String): Float {
        var w = 3f
        for (ch in segment) {
            w += when (ch) {
                ' ' -> 0.45f
                ',', ';', ':' -> 3.0f
                '.', '!', '?' -> 5.2f
                else -> 1.0f
            }
        }
        return w
    }
}
