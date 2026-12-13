package com.swaralab.domain.audio

import com.swaralab.domain.model.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PitchScorerLineScoreTest {

    private fun sample(ms: Long, hz: Float, cents: Float = 5f, confidence: Float = 0.9f) =
        PitchSample(timestampMs = ms, frequencyHz = hz, confidence = confidence, centsOffset = cents)

    private fun lyric(id: String, text: String, startMs: Long?, endMs: Long? = null) =
        LyricLine(id = id, text = text, startMs = startMs, endMs = endMs)

    @Test
    fun inTuneLineOutscoresOutOfTuneLine() {
        val lyrics = listOf(
            lyric("l0", "Sa Ni Dha Pa", 0L, 2000L),
            lyric("l1", "Ma Ga Re Sa", 2000L, 4000L),
        )
        // Line 1: steady, in tune. Line 2: same energy but 40+ cents flat.
        val samples = buildList {
            for (t in 0 until 2000 step 30) add(sample(t.toLong(), 220f, cents = 4f))
            for (t in 2000 until 4000 step 30) add(sample(t.toLong(), 214f, cents = 50f))
        }
        val lines = PitchScorer.lineScores(samples, lyrics)
        assertEquals(2, lines.size)
        assertTrue(
            "in-tune line must score higher",
            lines[0].overall > lines[1].overall,
        )
        assertTrue("in-tune line should be high", lines[0].overall >= 85f)
        assertTrue("flat line should land in re-sing territory", lines[1].overall < 65f)
    }

    @Test
    fun silentLineScoresNearZero() {
        val lyrics = listOf(lyric("l0", "Aa ha aha", 0L, 2000L))
        // All frames unvoiced noise under the detector's thresholds.
        val samples = (0 until 2000 step 30).map { sample(it.toLong(), 0f, confidence = 0.1f) }
        val lines = PitchScorer.lineScores(samples, lyrics)
        assertEquals(1, lines.size)
        assertEquals(0f, lines[0].voicedRatio, 0.001f)
        assertTrue("silence must not score well", lines[0].overall < 40f)
    }

    @Test
    fun punchOffsetShiftsWindowsRelativeToTakeStart() {
        val lyrics = listOf(lyric("l0", "Second line", 1500L, 3000L))
        val samples = (1000 until 3500 step 30).map { sample(it.toLong(), 220f, cents = 6f) }
        val lines = PitchScorer.lineScores(samples, lyrics, punchStartMs = 1000L)
        assertEquals(1, lines.size)
        // Window is in WAV time: 1500-1000=500ms in, padded.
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
    fun lineEndFallsBackToNextLineStartThenFourSeconds() {
        // No endMs: line 0 ends where line 1 begins.
        val lyrics = listOf(
            lyric("l0", "one", 0L),
            lyric("l1", "two", 2000L),
        )
        val samples = (0 until 3000 step 30).map { sample(it.toLong(), 220f) }
        val lines = PitchScorer.lineScores(samples, lyrics)
        assertEquals(2000L, lines[0].endMs)
        // Last line with no endMs and no next line: start + 4s.
        assertEquals(6000L, lines[1].endMs)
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
}
