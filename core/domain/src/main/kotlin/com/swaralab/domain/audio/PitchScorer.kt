package com.swaralab.domain.audio

import com.swaralab.domain.model.LyricLine
import com.swaralab.domain.model.ScaleMode
import java.io.File
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round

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
    /**
     * Legacy API name. With [scaleAware] true this is proximity to the session
     * key/raga scale; otherwise nearest equal-tempered semitone. Never a full
     * licensed-melody match without a reference track.
     */
    val pitchAccuracy: Float,
    val timing: Float,
    val stability: Float,
    val sections: List<SectionScore> = emptyList(),
    val lines: List<LineScore> = emptyList(),
    val observedFrames: Int = 0,
    val voicedFrames: Int = 0,
    val timingUsesLyrics: Boolean = false,
    /** True when pitchAccuracy was judged against the song's key/scale. */
    val scaleAware: Boolean = false,
    val keyName: String? = null,
)

/** Observed portion of a timed lyric line, clipped to the take; indices refer to the original lyrics. */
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
 * Vocal indicators for a take. Prefer [keyName]/[scaleMode] so pitch is judged
 * against the song's scale (Sa–Ni of that raga/key), not an arbitrary nearby
 * piano key. Still cannot prove the singer sang the licensed commercial melody
 * without a reference track — that remains out of scope.
 *
 * Weights: scale/semitone fit 40, local steadiness 30, lyric-onset timing 30.
 */
object PitchScorer {
    private val detector = AutocorrelationPitchDetector()

    fun score(
        dryVocal: File,
        lyrics: List<LyricLine> = emptyList(),
        punchStartMs: Long = 0L,
        keyName: String? = null,
        scaleMode: ScaleMode? = null,
    ): Float = detailed(dryVocal, lyrics, punchStartMs, keyName = keyName, scaleMode = scaleMode).overall

    fun detailed(
        dryVocal: File,
        lyrics: List<LyricLine> = emptyList(),
        punchStartMs: Long = 0L,
        hopMs: Int = 30,
        keyName: String? = null,
        scaleMode: ScaleMode? = null,
    ): DetailedScore {
        val pcm = WavPcm.readMono(dryVocal) ?: return DetailedScore(0f, 0f, 0f, 0f)
        return detailedFromSamples(
            contourSamples(pcm, hopMs),
            lyrics,
            punchStartMs,
            hopMs,
            keyName = keyName,
            scaleMode = scaleMode,
        )
    }

    fun contourSamples(pcm: MonoPcm, hopMs: Int = 30): List<PitchSample> {
        require(hopMs > 0) { "hopMs must be positive" }
        if (pcm.sampleRate <= 0) return emptyList()
        val hop = ((pcm.sampleRate.toLong() * hopMs) / 1000).coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
        val window = (pcm.sampleRate.toLong() * 40 / 1000).coerceIn(hop.toLong(), Int.MAX_VALUE.toLong()).toInt()
        val out = ArrayList<PitchSample>(pcm.samples.size / hop + 1)
        var i = 0
        while (i <= pcm.samples.size - window) {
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

    private fun isVoiced(sample: PitchSample): Boolean =
        sample.frequencyHz.isFinite() && sample.frequencyHz > 70f &&
            sample.confidence.isFinite() && sample.confidence > 0.55f

    private fun ordered(samples: List<PitchSample>): List<PitchSample> =
        samples.filter { it.timestampMs >= 0L && it.timestampMs < Long.MAX_VALUE }
            .sortedBy { it.timestampMs }
            .distinctBy { it.timestampMs }

    private fun endOf(samples: List<PitchSample>, hopMs: Int): Long {
        require(hopMs > 0) { "hopMs must be positive" }
        return samples.last().timestampMs.coerceAtMost(Long.MAX_VALUE - hopMs) + hopMs
    }

    /** Legacy nearest-semitone score; prefer [pitchFit] with a key when available. */
    fun pitchAccuracy(samples: List<PitchSample>): Float = pitchFit(samples, keyName = null, scaleMode = null)

    /**
     * Pitch fit: when [keyName] is set, cents to the nearest degree of that
     * key/raga scale (any octave). Without a key, cents to the nearest piano
     * semitone. Out-of-scale notes are penalized hard so wrong-raga singing
     * cannot look "in tune" just by sitting near some random semitone.
     */
    fun pitchFit(
        samples: List<PitchSample>,
        keyName: String? = null,
        scaleMode: ScaleMode? = null,
    ): Float {
        val voiced = samples.filter(::isVoiced)
        if (voiced.isEmpty()) return 0f
        val targets = scaleTargetHz(keyName, scaleMode)
        var total = 0f
        for (s in voiced) {
            val cents = if (targets != null) {
                centsToNearest(s.frequencyHz, targets).coerceIn(0f, 50f)
            } else {
                val midi = 69.0 + 12.0 * ln(s.frequencyHz / 440.0) / ln(2.0)
                abs(s.centsOffset?.takeIf { it.isFinite() }
                    ?: ((midi - round(midi)) * 100.0).toFloat()).coerceIn(0f, 50f)
            }
            val frameScore = when {
                cents <= 24f -> 1f - (cents / 24f) * 0.08f
                else -> 0.92f - ((cents - 24f) / 26f) * 0.42f
            }
            total += frameScore
        }
        return (total / voiced.size * 100f).coerceIn(0f, 100f)
    }

    /** Absolute cents from [hz] to the closest target frequency. */
    fun centsToNearest(hz: Float, targetsHz: FloatArray): Float {
        if (!hz.isFinite() || hz <= 0f || targetsHz.isEmpty()) return 50f
        var best = Float.MAX_VALUE
        for (target in targetsHz) {
            if (!target.isFinite() || target <= 0f) continue
            val cents = abs(1200.0 * ln(hz.toDouble() / target) / ln(2.0)).toFloat()
            if (cents < best) best = cents
        }
        return if (best.isFinite()) best else 50f
    }

    /**
     * Scale pitches spanning singer range (~C2–C6). Null when no key is given.
     */
    fun scaleTargetHz(keyName: String?, scaleMode: ScaleMode? = null): FloatArray? {
        if (keyName.isNullOrBlank()) return null
        val degrees = MusicalKeys.scaleForKey(keyName, scaleMode)
        if (degrees.isEmpty()) return null
        // Drop the octave Sa' duplicate in the base list; we expand octaves below.
        val base = degrees.dropLast(1).ifEmpty { degrees }
        val out = ArrayList<Float>(base.size * 5)
        for (octave in -2..2) {
            val factor = 2.0.pow(octave).toFloat()
            for (note in base) {
                val hz = note.hz * factor
                if (hz in 65f..1100f) out += hz
            }
        }
        return out.toFloatArray().takeIf { it.isNotEmpty() }
    }

    fun stabilityFromSamples(samples: List<PitchSample>): Float {
        // Keep unvoiced frames so a breath cannot join two unrelated held notes.
        val frames = ordered(samples)
        if (frames.count(::isVoiced) < 8) return 0f
        val jitter = frames.zipWithNext().mapNotNull { (previous, current) ->
            if (!isVoiced(previous) || !isVoiced(current) ||
                current.timestampMs - previous.timestampMs > 300L
            ) return@mapNotNull null
            val cents = abs(1200.0 * ln(current.frequencyHz.toDouble() / previous.frequencyHz) / ln(2.0)).toFloat()
            cents.takeIf { it <= 150f }
        }
        if (jitter.isEmpty()) return 0f
        return (steadiness(jitter.average().toFloat()) / 40f * 100f).coerceIn(0f, 100f)
    }

    fun timingFromSamples(
        samples: List<PitchSample>,
        lyrics: List<LyricLine>,
        punchStartMs: Long,
        hopMs: Int = 30,
    ): Float {
        val frames = ordered(samples)
        if (frames.isEmpty()) return 0f
        return timingInWindow(frames, lyrics, punchStartMs, frames.first().timestampMs, endOf(frames, hopMs))
    }

    private fun timingInWindow(
        frames: List<PitchSample>,
        lyrics: List<LyricLine>,
        punchStartMs: Long,
        startMs: Long,
        endMs: Long,
    ): Float {
        if (frames.isEmpty()) return 0f
        val offset = punchStartMs.coerceAtLeast(0L)
        val timed = lyrics.mapNotNull { it.startMs?.takeIf { start -> start >= 0L } }.distinct()
        if (timed.isEmpty()) {
            return frames.count(::isVoiced).toFloat() / frames.size * 100f
        }
        var hits = 0
        var attempts = 0
        timed.forEach { absoluteStart ->
            val start = absoluteStart - offset
            // A punch or section must not be penalized for lyrics it never observed.
            if (start !in startMs until endMs) return@forEach
            attempts += 1
            val hit = frames.any { sample ->
                val dt = abs(sample.timestampMs - start)
                dt <= 300L && isVoiced(sample)
            }
            if (hit) hits += 1
        }
        if (attempts == 0) return 0f
        return (hits.toFloat() / attempts * 100f).coerceIn(0f, 100f)
    }

    fun sectionScores(
        samples: List<PitchSample>,
        lyrics: List<LyricLine> = emptyList(),
        punchStartMs: Long = 0L,
        hopMs: Int = 30,
        keyName: String? = null,
        scaleMode: ScaleMode? = null,
    ): List<SectionScore> {
        val frames = ordered(samples)
        if (frames.isEmpty()) return emptyList()
        val windowMs = 20_000L
        val out = ArrayList<SectionScore>()
        val endAll = endOf(frames, hopMs)
        for ((part, slice) in frames.groupBy { it.timestampMs / windowMs }) {
            val bucketStart = part * windowMs
            val startMs = maxOf(bucketStart, frames.first().timestampMs)
            val endMs = bucketStart + minOf(windowMs, endAll - bucketStart)
            val lyric = lyrics.sortedBy { it.startMs }.firstOrNull { line ->
                val ls = (line.startMs ?: return@firstOrNull false) - punchStartMs.coerceAtLeast(0L)
                ls in startMs until endMs
            }
            val name = lyric?.text?.take(28)?.ifBlank { null } ?: "Part ${part + 1}"
            out += SectionScore(
                name = name,
                startMs = startMs,
                endMs = endMs,
                pitch = pitchFit(slice, keyName, scaleMode),
                timing = timingInWindow(slice, lyrics, punchStartMs, startMs, endMs),
            )
        }
        return out
    }

    /**
     * Per-lyric-line scores for takes with timed lyrics (LRC). Each timed line is
     * scored over a half-open window, without borrowing voice from adjacent lines.
     * Untimed/invalid and wholly unobserved lines are skipped. Windows are ordered
     * chronologically and clipped to observed audio, relative to the take start.
     */
    fun lineScores(
        samples: List<PitchSample>,
        lyrics: List<LyricLine>,
        punchStartMs: Long = 0L,
        hopMs: Int = 30,
        keyName: String? = null,
        scaleMode: ScaleMode? = null,
    ): List<LineScore> {
        val frames = ordered(samples)
        if (frames.isEmpty()) return emptyList()
        val observedEnd = endOf(frames, hopMs)
        val offset = punchStartMs.coerceAtLeast(0L)
        val timed = lyrics.withIndex().filter { (it.value.startMs ?: -1L) >= 0L }
            .sortedBy { it.value.startMs }
        if (timed.isEmpty()) return emptyList()
        val out = ArrayList<LineScore>(timed.size)
        for (pos in timed.indices) {
            val index = timed[pos].index
            val line = timed[pos].value
            val lineStartAbs = line.startMs ?: 0L
            val nextStart = timed.asSequence().drop(pos + 1).mapNotNull { it.value.startMs }
                .firstOrNull { it > lineStartAbs }
            val rawEnd = minOf(
                line.endMs?.takeIf { it > lineStartAbs }
                    ?: nextStart ?: (lineStartAbs.coerceAtMost(Long.MAX_VALUE - 4_000L) + 4_000L),
                nextStart ?: Long.MAX_VALUE,
            )
            val start = (lineStartAbs - offset).coerceAtLeast(frames.first().timestampMs)
            val end = (rawEnd - offset).coerceAtMost(observedEnd)
            if (end <= start) continue
            val slice = frames.filter { it.timestampMs in start until end }
            if (slice.isEmpty()) continue
            val pitch = pitchFit(slice, keyName, scaleMode)
            val voicedRatio = slice.count(::isVoiced).toFloat() / slice.size
            val overall = ((pitch * 0.85f + 15f) * voicedRatio).coerceIn(0f, 100f)
            out += LineScore(
                lineIndex = index,
                text = line.text,
                startMs = start,
                endMs = end,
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
        keyName: String? = null,
        scaleMode: ScaleMode? = null,
    ): DetailedScore {
        val frames = ordered(samples)
        val scaleAware = !keyName.isNullOrBlank()
        val pitch = pitchFit(frames, keyName, scaleMode)
        val stability = stabilityFromSamples(frames)
        val timing = timingFromSamples(frames, lyrics, punchStartMs, hopMs)
        val voicedFrames = frames.count(::isVoiced)
        val coverage = if (frames.isEmpty()) 0f else voicedFrames.toFloat() / frames.size
        return DetailedScore(
            overall = ((pitch * 0.4f + stability * 0.3f) * coverage + timing * 0.3f).coerceIn(0f, 100f),
            pitchAccuracy = pitch,
            timing = timing,
            stability = stability,
            sections = sectionScores(frames, lyrics, punchStartMs, hopMs, keyName, scaleMode),
            lines = lineScores(frames, lyrics, punchStartMs, hopMs, keyName, scaleMode),
            observedFrames = frames.size,
            voicedFrames = voicedFrames,
            timingUsesLyrics = lyrics.any { (it.startMs ?: -1L) >= 0L },
            scaleAware = scaleAware,
            keyName = keyName?.takeIf { it.isNotBlank() },
        )
    }

    fun stabilityScore(pitches: List<Float>): Float {
        val voiced = pitches.filter { it.isFinite() && it > 70f }
        if (voiced.size < 8) return 0f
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
        if (sustainedPairs == 0) return 0f
        val avgJitterCents = sustainedJitterCents / sustainedPairs
        return steadiness(avgJitterCents)
    }

    private fun steadiness(avgJitterCents: Float): Float =
        (40f - (avgJitterCents - 8f).coerceAtLeast(0f) * 0.45f).coerceIn(14f, 40f)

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
        return timingFromSamples(samples, lyrics, punchStartMs, hopMs) * 0.3f
    }
}
