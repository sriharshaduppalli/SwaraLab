package com.swaralab.domain.audio

import com.swaralab.domain.model.LyricLine
import com.swaralab.domain.model.ScaleMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PitchScorerLineScoreTest {

    private fun sample(ms: Long, hz: Float, cents: Float = 5f, confidence: Float = 0.9f) =
        PitchSample(timestampMs = ms, frequencyHz = hz, confidence = confidence, centsOffset = cents)

    private fun lyric(id: String, text: String, startMs: Long?, endMs: Long? = null) =
        LyricLine(id = id, text = text, startMs = startMs, endMs = endMs)

    @Test
    fun semitoneCenteredLineOutscoresBetweenSemitoneLine() {
        val lyrics = listOf(
            lyric("l0", "Sa Ni Dha Pa", 0L, 2000L),
            lyric("l1", "Ma Ga Re Sa", 2000L, 4000L),
        )
        // This only measures semitone proximity, not whether either melody matches the song.
        val samples = buildList {
            for (t in 0 until 2000 step 30) add(sample(t.toLong(), 220f, cents = 4f))
            for (t in 2000 until 4000 step 30) add(sample(t.toLong(), 214f, cents = 50f))
        }
        val lines = PitchScorer.lineScores(samples, lyrics)
        assertEquals(2, lines.size)
        assertTrue(
            "semitone-centered line must score higher",
            lines[0].overall > lines[1].overall,
        )
        assertTrue("centered line should be high", lines[0].overall >= 85f)
        assertTrue("between-semitone line should be lower", lines[1].overall < 65f)
    }

    @Test
    fun silentLineScoresNearZero() {
        val lyrics = listOf(lyric("l0", "Aa ha aha", 0L, 2000L))
        // All frames unvoiced noise under the detector's thresholds.
        val samples = (0 until 2000 step 30).map { sample(it.toLong(), 0f, confidence = 0.1f) }
        val lines = PitchScorer.lineScores(samples, lyrics)
        assertEquals(1, lines.size)
        assertEquals(0f, lines[0].voicedRatio, 0.001f)
        assertEquals(0f, lines[0].pitch, 0f)
        assertEquals(0f, lines[0].overall, 0f)
    }

    @Test
    fun punchOffsetShiftsWindowsRelativeToTakeStart() {
        val lyrics = listOf(lyric("l0", "Second line", 1500L, 3000L))
        val samples = (0 until 3500 step 30).map { sample(it.toLong(), 220f, cents = 6f) }
        val lines = PitchScorer.lineScores(samples, lyrics, punchStartMs = 1000L)
        assertEquals(1, lines.size)
        // Window is in WAV time: 1500-1000=500ms in.
        assertEquals(500L, lines[0].startMs)
        assertEquals(2000L, lines[0].endMs)
        assertTrue("window must contain the voiced frames", lines[0].voicedRatio > 0.5f)
    }

    @Test
    fun untimedLyricsProduceNoLineScores() {
        val lyrics = listOf(lyric("l0", "no timing", null))
        val samples = listOf(sample(0L, 220f))
        assertTrue(PitchScorer.lineScores(samples, lyrics).isEmpty())
        assertTrue(PitchScorer.lineScores(emptyList(), emptyList()).isEmpty())
    }

    @Test
    fun lineEndFallsBackToNextLineStartAndClipsToAudio() {
        // No endMs: line 0 ends where line 1 begins.
        val lyrics = listOf(
            lyric("l0", "one", 0L),
            lyric("l1", "two", 2000L),
        )
        val samples = (0 until 3000 step 30).map { sample(it.toLong(), 220f) }
        val lines = PitchScorer.lineScores(samples, lyrics)
        assertEquals(2000L, lines[0].endMs)
        // The four-second fallback cannot extend a retake beyond observed audio.
        assertEquals(3000L, lines[1].endMs)
    }

    @Test
    fun detailedIncludesLineScores() {
        val lyrics = listOf(lyric("l0", "Sa", 0L, 1000L))
        val samples = (0 until 1000 step 30).map { sample(it.toLong(), 220f) }
        val detailed = PitchScorer.detailedFromSamples(samples, lyrics)
        assertEquals(1, detailed.lines.size)
        assertEquals("Sa", detailed.lines[0].text)
        assertEquals(0, detailed.lines[0].lineIndex)
    }

    @Test
    fun silenceAndEmptyAudioReceiveNoInventedCredit() {
        val silence = (0 until 300 step 30).map { sample(it.toLong(), 0f) }
        for (samples in listOf(emptyList(), silence)) {
            val detailed = PitchScorer.detailedFromSamples(samples)
            assertEquals(0f, detailed.overall, 0f)
            assertEquals(0f, detailed.pitchAccuracy, 0f)
            assertEquals(0f, detailed.stability, 0f)
            assertEquals(0f, detailed.timing, 0f)
            assertEquals(0, detailed.voicedFrames)
        }
    }

    @Test
    fun sparseVoiceDoesNotMakeAnAlmostSilentLineLookStrong() {
        val samples = (0 until 3000 step 30).map { sample(it.toLong(), if (it == 1500) 220f else 0f) }
        val line = PitchScorer.lineScores(samples, listOf(lyric("a", "one", 0L, 3000L))).single()
        assertEquals(0.01f, line.voicedRatio, 0.0001f)
        assertTrue(line.overall < 2f)
        assertTrue(PitchScorer.detailedFromSamples(samples).overall < 2f)
    }

    @Test
    fun chronologicalWindowsPreserveOriginalIndicesAndSkipUntimedLines() {
        val lyrics = listOf(
            lyric("late", "late", 2000L),
            lyric("untimed", "untimed", null),
            lyric("early", "early", 0L),
            lyric("middle", "middle", 1000L),
        )
        val samples = (0 until 3000 step 30).map { sample(it.toLong(), 220f) }.reversed()
        val lines = PitchScorer.lineScores(samples, lyrics)
        assertEquals(listOf(2, 3, 0), lines.map { it.lineIndex })
        assertEquals(listOf(0L, 1000L, 2000L), lines.map { it.startMs })
        assertEquals(listOf(1000L, 2000L, 3000L), lines.map { it.endMs })
    }

    @Test
    fun duplicateStartsAndInvalidEndsUseNextDistinctStart() {
        val lyrics = listOf(
            lyric("a", "a", 0L, -10L),
            lyric("b", "b", 0L, 5000L),
            lyric("c", "c", 1000L, 1000L),
            lyric("bad", "bad", -100L),
        )
        val samples = (0 until 2100 step 30).map { sample(it.toLong(), 220f) }
        val lines = PitchScorer.lineScores(samples, lyrics)
        assertEquals(listOf(0, 1, 2), lines.map { it.lineIndex })
        assertEquals(listOf(1000L, 1000L, 2100L), lines.map { it.endMs })
    }

    @Test
    fun whollyUnobservedLinesAreOmittedAndPartialLinesAreClipped() {
        val lyrics = listOf(
            lyric("before", "before", 0L, 1000L),
            lyric("partial", "partial", 1000L, 3000L),
            lyric("after", "after", 3000L, 4000L),
        )
        val samples = (0 until 600 step 30).map { sample(it.toLong(), 220f) }
        val lines = PitchScorer.lineScores(samples, lyrics, punchStartMs = 1500L)
        assertEquals(1, lines.size)
        assertEquals(1, lines.single().lineIndex)
        assertEquals(0L, lines.single().startMs)
        assertEquals(600L, lines.single().endMs)
    }

    @Test
    fun adjacentVoiceCannotGiveSilentLineCredit() {
        val samples = (0 until 600 step 30).map { sample(it.toLong(), if (it < 300) 220f else 0f) }
        val lines = PitchScorer.lineScores(samples, listOf(
            lyric("voice", "voice", 0L, 300L),
            lyric("silent", "silent", 300L, 600L),
        ))
        assertEquals(0f, lines[1].overall, 0f)
        assertEquals(0f, lines[1].pitch, 0f)
    }

    @Test
    fun punchTimingIgnoresLyricStartsOutsideObservedTake() {
        val samples = (0 until 900 step 30).map { sample(it.toLong(), 220f) }
        val lyrics = listOf(
            lyric("before", "before", 0L),
            lyric("now", "now", 2000L),
            lyric("later", "later", 5000L),
        )
        assertEquals(100f, PitchScorer.timingFromSamples(samples, lyrics, 2000L), 0f)
        assertEquals(0f, PitchScorer.timingFromSamples(samples, lyrics.take(1), 2000L), 0f)
    }

    @Test
    fun sectionsOnlyEvaluateOwnLyricStartsAndClipFinalWindow() {
        val samples = (0 until 21000 step 30).map { sample(it.toLong(), 220f) }.reversed()
        val sections = PitchScorer.sectionScores(samples, listOf(
            lyric("one", "one", 0L),
            lyric("two", "two", 20100L),
            lyric("future", "future", 40000L),
        ))
        assertEquals(2, sections.size)
        assertEquals(100f, sections[0].timing, 0f)
        assertEquals(100f, sections[1].timing, 0f)
        assertEquals(21000L, sections[1].endMs)
        assertEquals(30L, PitchScorer.sectionScores(listOf(sample(0L, 220f))).single().endMs)
    }

    @Test
    fun lowConfidenceAndNonFiniteFrequenciesCannotEarnCredit() {
        val samples = (0 until 600 step 30).map {
            when (it % 90) {
                0 -> sample(it.toLong(), 220f, confidence = 0.1f)
                30 -> sample(it.toLong(), Float.NaN)
                else -> sample(it.toLong(), Float.POSITIVE_INFINITY)
            }
        }
        val detailed = PitchScorer.detailedFromSamples(samples)
        assertEquals(0f, detailed.overall, 0f)
        assertEquals(0, detailed.voicedFrames)
    }

    @Test
    fun sectionBoundaryLyricBelongsOnlyToFollowingSectionDespiteHopRounding() {
        val samples = (0 until 21000 step 30).map { sample(it.toLong(), if (it >= 19800) 220f else 0f) }
        val sections = PitchScorer.sectionScores(samples, listOf(
            lyric("silent", "silent", 0L),
            lyric("voiced", "voiced", 20000L),
        ))
        assertEquals(0f, sections[0].timing, 0f)
        assertEquals(100f, sections[1].timing, 0f)
    }

    @Test
    fun missingCentsAreDerivedWithoutPretendingToKnowReferenceNotes() {
        val a = PitchSample(0L, 220f, 0.9f)
        val b = PitchSample(0L, 440f, 0.9f, centsOffset = Float.NaN)
        assertEquals(100f, PitchScorer.pitchAccuracy(listOf(a)), 0.001f)
        assertEquals(PitchScorer.pitchAccuracy(listOf(a)), PitchScorer.pitchAccuracy(listOf(b)), 0.001f)
    }

    @Test
    fun scaleAwareScoringRewardsKeyDegreesAndFlagsScaleFit() {
        // C major Sa (C4 ≈ 261.63) should score high; a strong out-of-scale pitch should not.
        val onScale = (0 until 900 step 30).map { sample(it.toLong(), 261.63f, cents = 2f) }
        val offScale = (0 until 900 step 30).map { sample(it.toLong(), 277.18f, cents = 2f) } // C#
        val on = PitchScorer.detailedFromSamples(onScale, keyName = "C", scaleMode = ScaleMode.MAJOR)
        val off = PitchScorer.detailedFromSamples(offScale, keyName = "C", scaleMode = ScaleMode.MAJOR)
        assertTrue(on.scaleAware)
        assertEquals("C", on.keyName)
        assertTrue("scale degree should score high", on.pitchAccuracy >= 90f)
        assertTrue("out-of-scale pitch should score lower", off.pitchAccuracy < on.pitchAccuracy)
        assertTrue("out-of-scale should not look excellent", off.pitchAccuracy < 85f)
    }

    @Test
    fun withoutKeyScaleAwareRemainsFalseAndUsesSemitoneProximity() {
        val samples = (0 until 600 step 30).map { sample(it.toLong(), 220f, cents = 3f) }
        val detailed = PitchScorer.detailedFromSamples(samples)
        assertFalse(detailed.scaleAware)
        assertEquals(null, detailed.keyName)
        assertTrue(detailed.pitchAccuracy >= 90f)
    }

    @Test
    fun steadinessDoesNotBridgeUnvoicedFramesOrInventShortTakeCredit() {
        val intermittent = (0 until 600 step 30).map { sample(it.toLong(), if (it % 60 == 0) 220f else 0f) }
        assertEquals(0f, PitchScorer.stabilityFromSamples(intermittent), 0f)
        assertEquals(0f, PitchScorer.stabilityFromSamples(listOf(sample(0L, 220f))), 0f)
    }
}
