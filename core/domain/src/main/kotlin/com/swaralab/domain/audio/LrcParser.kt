package com.swaralab.domain.audio

import com.swaralab.domain.model.LyricAlignment
import com.swaralab.domain.model.LyricLine
import com.swaralab.domain.model.LyricSheet

/**
 * Parses standard `.lrc` karaoke lyric files into timed [LyricLine] entries.
 *
 * Supports:
 * - `[mm:ss.xx]` (centiseconds), `[mm:ss.xxx]` (milliseconds), and `[mm:ss]`
 * - Multiple timestamps on the same line (repeated chorus lines)
 * - Ignores metadata tags like `[ti:...]`, `[ar:...]`, `[al:...]`, `[by:...]`
 * - Automatically fills `endMs` from the next line's `startMs`
 */
object LrcParser {
    private val timeTag = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")
    private val metaTag = Regex("""^\[[a-zA-Z]{2,}:.*]$""")

    /** True when [raw] contains at least one valid LRC timestamp tag. */
    fun looksLikeLrc(raw: String): Boolean = timeTag.containsMatchIn(raw)

    /** Parses [raw] into a sorted, timed [LyricSheet]. */
    fun parseToSheet(raw: String): LyricSheet {
        val entries = mutableListOf<Pair<Long, String>>()
        for (rawLine in raw.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || metaTag.matches(line)) continue
            val matches = timeTag.findAll(line).toList()
            if (matches.isEmpty()) continue
            val text = line.replace(timeTag, "").trim()
            if (text.isEmpty()) continue
            for (match in matches) {
                val ms = toMillis(
                    minutes = match.groupValues[1].toLongOrNull() ?: continue,
                    seconds = match.groupValues[2].toLongOrNull() ?: continue,
                    fraction = match.groupValues[3],
                )
                entries += ms to text
            }
        }
        val sorted = entries.sortedBy { it.first }
        val lines = sorted.mapIndexed { index, (startMs, text) ->
            val endMs = sorted.getOrNull(index + 1)?.first?.takeIf { it > startMs }
            LyricLine(
                id = "lrc-$index",
                text = text,
                startMs = startMs,
                endMs = endMs,
            )
        }
        return LyricSheet(
            rawText = lines.joinToString("\n") { it.text },
            lines = lines,
            alignment = if (lines.isNotEmpty()) LyricAlignment.USER_SYNCED else LyricAlignment.NONE,
        )
    }

    private fun toMillis(minutes: Long, seconds: Long, fraction: String): Long {
        val fracMs = when (fraction.length) {
            0 -> 0L
            1 -> (fraction.toLongOrNull() ?: 0L) * 100L
            2 -> (fraction.toLongOrNull() ?: 0L) * 10L
            else -> fraction.take(3).toLongOrNull() ?: 0L
        }
        return (minutes * 60_000L) + (seconds * 1_000L) + fracMs
    }
}
