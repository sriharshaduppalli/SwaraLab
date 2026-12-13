package com.swaralab.domain.audio

import com.swaralab.domain.model.LyricLine
import java.io.File
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class PitchSample(
    val timestampMs: Long,
    val frequencyHz: Float,
    val confidence: Float,
    val midiNote: Int? = null,
    val centsOffset: Float? = null,
)

data class SectionScore(
    val name: String,
    val startMs: Long,
    val endMs: Long,
    val pitch: Float,
    val timing: Float,
)

data class DetailedScore(
    val overall: Float,
    val pitchAccuracy: Float,
    val timing: Float,
    val stability: Float,
    val sections: List<SectionScore> = emptyList(),
    val lines: List<LineScore> = emptyList(),
)

/** Score of one timed lyric line. startMs/endMs are relative to the take start. */
data class LineScore(
    val lineIndex: Int,
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val pitch: Float,
    val voicedRatio: Float,
    val overall: Float,
)

/**
 * On-device take score. Pitch accuracy 40, stability 30, lyric timing 30.
 */
object PitchScorer {
    private val detector = AutocorrelationPitchDetector()

    fun score(
        dryVocal: File,
        lyrics: List<LyricLine> = emptyList(),
        punchStartMs: Long = 0L,
    ): Float = detailed(dryVocal, lyrics, punchStartMs).overall

    fun detailed(
        dryVocal: File,
        lyrics: List<LyricLine> = emptyList(),
        punchStartMs: Long = 0L,
        hopMs: Int = 30,
    ): DetailedScore {
        val pcm = WavPcm.readMono(dryVocal) ?: return DetailedScore(0f, 0f, 0f, 0f)
        val contour = contourSamples(pcm, hopMs)
        val pitch = pitchAccuracy(contour)
        val stability = stabilityFromSamples(contour)
        val timing = timingFromSamples(contour, lyrics, punchStartMs)
        return DetailedScore(
            overall = (pitch * 0.4f + stability * 0.3f + timing * 0.3f).coerceIn(0f, 100f),
            pitchAccuracy = pitch,
            timing = timing,
            stability = stability,
            sections = sectionScores(contour, lyrics, punchStartMs, hopMs),
            lines = lineScores(contour, lyrics, punchStartMs, hopMs),
        )
    }

    fun contourSamples(pcm: MonoPcm, hopMs: Int = 30): List<PitchSample> {
        val hop = ((pcm.sampleRate * hopMs) / 1000).coerceAtLeast(1)
        val window = (pcm.sampleRate * 40 / 1000).coerceAtLeast(hop)
        val out = ArrayList<PitchSample>(pcm.samples.size / hop + 1)
        var i = 0
        while (i + window <= pcm.samples.size) {
            val slice = pcm.samples.copyOfRange(i, i + window)
            val ts = (i * 1000L) / pcm.sampleRate
            val sample = detector.process(slice, pcm.sampleRate, ts)
            out += sample ?: PitchSample(timestampMs = ts, frequencyHz = 0f, confidence = 0f)
            i += hop
        }
        return out
    }

    fun contour(pcm: MonoPcm, hopMs: Int = 30): List<Float> =
        contourSamples(pcm, hopMs).map { it.frequencyHz }

    fun pitchAccuracy(samples: List<PitchSample>): Float {
        val voiced = samples.filter { it.frequencyHz > 70f && it.confidence > 0.55f }
        if (voiced.isEmpty()) return 40f
        var total = 0f
        for (s in voiced) {
            val cents = abs(s.centsOffset ?: 35f).coerceIn(0f, 50f)
            val frameScore = when {
                cents <= 24f -> 1f - (cents / 24f) * 0.08f
                else -> 0.92f - ((cents - 24f) / 26f) * 0.42f
            }
            total += frameScore
        }
        return (total / voiced.size * 100f).coerceIn(0f, 100f)
    }

    fun stabilityFromSamples(samples: List<PitchSample>): Float {
        val voiced = samples.map { it.frequencyHz }.filter { it > 70f }
        return (stabilityScore(voiced) / 40f * 100f).coerceIn(0f, 100f)
    }

    fun timingFromSamples(
        samples: List<PitchSample>,
        lyrics: List<LyricLine>,
        punchStartMs: Long,
    ): Float {
        val timed = lyrics.filter { it.startMs != null }
        if (timed.isEmpty()) {
            if (samples.isEmpty()) return 40f
            val voiced = samples.count { it.frequencyHz > 70f }
            return (voiced.toFloat() / samples.size * 100f).coerceIn(0f, 100f)
        }
        var hits = 0
        var attempts = 0
        timed.forEach { line ->
            val start = ((line.startMs ?: 0L) - punchStartMs).coerceAtLeast(0L)
            attempts += 1
            val hit = samples.any { sample ->
                val dt = abs(sample.timestampMs - start)
                dt <= 300L && sample.frequencyHz > 70f
            }
            if (hit) hits += 1
        }
        if (attempts == 0) return 40f
        return (hits.toFloat() / attempts * 100f).coerceIn(0f, 100f)
    }

    fun sectionScores(
        samples: List<PitchSample>,
        lyrics: List<LyricLine> = emptyList(),
        punchStartMs: Long = 0L,
        hopMs: Int = 30,
    ): List<SectionScore> {
        if (samples.isEmpty()) return emptyList()
        val windowMs = 20_000L
        val out = ArrayList<SectionScore>()
        var startMs = 0L
        val endAll = samples.last().timestampMs.coerceAtLeast(windowMs)
        var part = 1
        while (startMs < endAll) {
            val endMs = (startMs + windowMs).coerceAtMost(endAll + hopMs)
            val slice = samples.filter { it.timestampMs in startMs until endMs }
            val lyric = lyrics.firstOrNull { line ->
                val ls = (line.startMs ?: 0L) - punchStartMs
                ls in startMs until endMs
            }
            val name = lyric?.text?.take(28)?.ifBlank { null } ?: "Part $part"
            out += SectionScore(
                name = name,
                startMs = startMs,
                endMs = endMs,
                pitch = pitchAccuracy(slice),
                timing = timingFromSamples(slice, lyrics, punchStartMs),
            )
            startMs = endMs
            part += 1
        }
        return out
    }

    /**
     * Per-lyric-line scores for takes with timed lyrics (LRC). Each timed line is
     * scored over its own window (padded ±150 ms). Untimed lines are skipped.
     * Windows are relative to the take start; add punchStartMs for timeline time.
     */
    fun lineScores(
        samples: List<PitchSample>,
        lyrics: List<LyricLine>,
        punchStartMs: Long = 0L,
        hopMs: Int = 30,
    ): List<LineScore> {
        if (samples.isEmpty()) return emptyList()
        val timed = lyrics.withIndex().filter { it.value.startMs != null }
        if (timed.isEmpty()) return emptyList()
        val padMs = 150L
        val out = ArrayList<LineScore>(timed.size)
        for (pos in timed.indices) {
            val index = timed[pos].index
            val line = timed[pos].value
            val lineStartAbs = line.startMs ?: 0L
            val nextStart = timed.getOrNull(pos + 1)?.value?.startMs
            val rawEnd = line.endMs ?: nextStart ?: (lineStartAbs + 4_000L)
            val start = (lineStartAbs - punchStartMs - padMs).coerceAtLeast(0L)
            val end = ((rawEnd - punchStartMs) + padMs).coerceAtLeast(start + hopMs)
            val slice = samples.filter { it.timestampMs in start until end }
            val pitch = pitchAccuracy(slice)
            val voicedRatio = if (slice.isEmpty()) {
                0f
            } else {
                slice.count { it.frequencyHz > 70f && it.confidence > 0.55f }.toFloat() / slice.size
            }
            val overall = if (slice.isEmpty()) {
                0f
            } else {
                (pitch * 0.85f + voicedRatio * 100f * 0.15f).coerceIn(0f, 100f)
            }
            out += LineScore(
                lineIndex = index,
                text = line.text,
                startMs = lineStartAbs - punchStartMs,
                endMs = rawEnd - punchStartMs,
                pitch = pitch,
                voicedRatio = voicedRatio,
                overall = overall,
            )
        }
        return out
    }

    /** Same scoring pipeline as [detailed], but from pre-computed contour samples (test and caller seam). */
    fun detailedFromSamples(
        samples: List<PitchSample>,
        lyrics: List<LyricLine> = emptyList(),
        punchStartMs: Long = 0L,
        hopMs: Int = 30,
    ): DetailedScore {
        val pitch = pitchAccuracy(samples)
        val stability = stabilityFromSamples(samples)
        val timing = timingFromSamples(samples, lyrics, punchStartMs)
        return DetailedScore(
            overall = (pitch * 0.4f + stability * 0.3f + timing * 0.3f).coerceIn(0f, 100f),
            pitchAccuracy = pitch,
            timing = timing,
            stability = stability,
            sections = sectionScores(samples, lyrics, punchStartMs, hopMs),
            lines = lineScores(samples, lyrics, punchStartMs, hopMs),
        )
    }

    fun stabilityScore(pitches: List<Float>): Float {
        val voiced = pitches.filter { it > 50f }
        if (voiced.size < 8) return 24f
        var sustainedJitterCents = 0f
        var sustainedPairs = 0
        for (i in 1 until voiced.size) {
            val prev = voiced[i - 1]
            val curr = voiced[i]
            val semitones = abs(12.0 * ln((curr / prev).toDouble()) / ln(2.0)).toFloat()
            if (semitones <= 1.5f) {
                sustainedJitterCents += semitones * 100f
                sustainedPairs += 1
            }
        }
        if (sustainedPairs == 0) return 28f
        val avgJitterCents = sustainedJitterCents / sustainedPairs
        return (40f - (avgJitterCents - 8f).coerceAtLeast(0f) * 0.45f).coerceIn(14f, 40f)
    }

    fun rangeScore(pitches: List<Float>): Float {
        val voiced = pitches.filter { it > 50f }
        if (voiced.size < 8) return 6f
        val low = voiced.min()
        val high = voiced.max()
        val semitones = (12f * (ln((high / low).toDouble()) / ln(2.0))).toFloat()
        return min(30f, max(6f, semitones * 3.2f))
    }

    fun timingScore(
        pitches: List<Float>,
        sampleRate: Int,
        lyrics: List<LyricLine>,
        punchStartMs: Long,
        hopMs: Int = 30,
    ): Float {
        val samples = pitches.mapIndexed { index, hz ->
            PitchSample(timestampMs = index * hopMs.toLong(), frequencyHz = hz, confidence = if (hz > 50f) 0.8f else 0f)
        }
        return timingFromSamples(samples, lyrics, punchStartMs) * 0.3f
    }
}
