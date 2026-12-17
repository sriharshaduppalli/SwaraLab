package com.swaralab.domain

import com.swaralab.domain.audio.VoiceGym
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.pow

class VoiceGymTest {
    @Test
    fun sargamTargetsWalkTheMajorScale() {
        val targets = VoiceGym.sargamTargets(261.626)
        assertEquals(5, targets.size)
        assertEquals(261.626, targets[0], 0.01)
        assertEquals("Re = 2 semitones", 261.626 * 2.0.pow(2 / 12.0), targets[1], 0.01)
        assertEquals("Ga = 4 semitones", 261.626 * 2.0.pow(4 / 12.0), targets[2], 0.01)
        assertEquals("Ma = 5 semitones", 261.626 * 2.0.pow(5 / 12.0), targets[3], 0.01)
        assertEquals("Pa = 7 semitones (equal temperament)", 261.626 * 2.0.pow(7 / 12.0), targets[4], 0.01)
    }

    @Test
    fun fullLadderAcceptsSaReGaMaPaAtEveryOfferedTonic() {
        listOf(220.0, 261.626, 293.665).forEach { tonic ->
            val coach = VoiceGym.SargamCoach(VoiceGym.sargamTargets(tonic), holdMsPerNote = 400L)
            listOf(0, 2, 4, 5, 7).forEachIndexed { index, semitones ->
                val pitch = tonic * 2.0.pow(semitones / 12.0)
                repeat(10) { coach.onSample(voiced = true, pitchHz = pitch, dtMs = 40L) }
                assertEquals(index + 1, coach.noteIndex)
            }
            assertTrue(coach.finished)
        }
    }

    @Test
    fun centsOffMeasuresSharpAndFlat() {
        assertEquals(0.0, VoiceGym.centsOff(440.0, 440.0), 0.01)
        assertEquals(100.0, VoiceGym.centsOff(466.16, 440.0), 1.0)
        assertEquals(-100.0, VoiceGym.centsOff(415.3, 440.0), 1.0)
    }

    @Test
    fun holdTrackerPassesOnlyAfterSustainedInTuneSinging() {
        val tracker = VoiceGym.TuningHoldTracker(toleranceCents = 35, holdTargetMs = 1_000L)
        // 10 in-tune samples of 50ms = 500ms -> not yet.
        repeat(10) { assertFalse(tracker.onSample(voiced = true, centsOff = 10.0, dtMs = 50).passed) }
        // Drift out resets the streak.
        assertFalse(tracker.onSample(voiced = true, centsOff = 80.0, dtMs = 50).passed)
        // 19 more in-tune samples = 950ms < 1000ms still.
        repeat(19) { assertFalse(tracker.onSample(voiced = true, centsOff = -20.0, dtMs = 50).passed) }
        // Crossing 1000ms of held in-tune singing passes.
        assertTrue(tracker.onSample(voiced = true, centsOff = -5.0, dtMs = 50).passed)
    }

    @Test
    fun holdTrackerToleratesBriefBreathsButNotDrift() {
        val tracker = VoiceGym.TuningHoldTracker(toleranceCents = 35, holdTargetMs = 500L)
        repeat(10) { tracker.onSample(voiced = true, centsOff = 5.0, dtMs = 50) } // 500ms held
        tracker.onSample(voiced = false, centsOff = 0.0, dtMs = 40) // breath: half-decay to 480
        assertTrue("brief breath should not reset the streak", tracker.onSample(voiced = true, centsOff = 0.0, dtMs = 50).passed)

        val strict = VoiceGym.TuningHoldTracker(toleranceCents = 35, holdTargetMs = 500L)
        repeat(9) { strict.onSample(voiced = true, centsOff = 5.0, dtMs = 50) }
        strict.onSample(voiced = true, centsOff = 90.0, dtMs = 50) // real drift resets
        assertFalse(strict.onSample(voiced = true, centsOff = 5.0, dtMs = 50).passed)
    }

    @Test
    fun sargamCoachAdvancesOnlyWhenEachNoteIsHeld() {
        val coach = VoiceGym.SargamCoach(VoiceGym.sargamTargets(220.0), toleranceCents = 35, holdMsPerNote = 500L)
        val firstTarget = coach.currentTargetHz!!
        // Sing the tonic in tune long enough to pass note 1.
        repeat(11) { coach.onSample(voiced = true, pitchHz = 220.5, dtMs = 50) }
        assertEquals(1, coach.noteIndex)
        // Singing the wrong note (still the first target's pitch) must not advance.
        repeat(20) { coach.onSample(voiced = true, pitchHz = firstTarget, dtMs = 50) }
        assertEquals("stuck on note 2 until its target is matched", 1, coach.noteIndex)
        // Now match note 2 (Re = +2 semitones).
        val reHz = 220.0 * 2.0.pow(2.0 / 12.0)
        repeat(11) { coach.onSample(voiced = true, pitchHz = reHz, dtMs = 50) }
        assertEquals(2, coach.noteIndex)
        assertFalse(coach.finished)
    }

    @Test
    fun sustainTrackerCountsSteadyVoicedTime() {
        val tracker = VoiceGym.SustainTracker(toleranceCents = 35)
        repeat(20) { tracker.onSample(voiced = true, centsOff = 8.0, dtMs = 50) } // 1s steady
        assertEquals(1_000L, tracker.longestSteadyMs)
        tracker.onSample(voiced = true, centsOff = 70.0, dtMs = 50) // drift breaks the steady run
        assertEquals(0L, tracker.currentSteadyMs)
        assertEquals(1_000L, tracker.longestSteadyMs)
        assertEquals(1_050L, tracker.voicedMs)
    }

    @Test
    fun beatJudgeFlagsOnBeatRushedAndLate() {
        val period = 750L
        val judge = VoiceGym.BeatJudge(periodMs = period, startMs = 10_000L)
        assertTrue(judge.verdictFor(10_000L + 10).onBeat)          // on the click
        val rushed = judge.verdictFor(10_000L + period - 200)      // 200ms before the next click
        assertFalse(rushed.onBeat)
        assertTrue("negative offset means rushed", rushed.offsetMs < 0)
        val late = judge.verdictFor(10_000L + period + 180)
        assertFalse(late.onBeat)
        assertTrue("positive offset means late", late.offsetMs > 0)
        assertEquals(3, judge.totalOnsets)
        assertEquals(1f / 3f, judge.accuracy, 0.01f)
    }

    @Test
    fun quickFireCoachScoresAndRotatesTargets() {
        val targets = VoiceGym.sargamTargets(220.0)
        val coach = VoiceGym.QuickFireCoach(targets, toleranceCents = 35, holdTargetMs = 400L)
        // Match the first random target: hold near it for 400ms.
        val first = coach.currentTargetHz
        repeat(9) { assertFalse(coach.onSample(voiced = true, pitchHz = first, dtMs = 40)) }
        assertTrue(coach.onSample(voiced = true, pitchHz = first, dtMs = 40))
        assertEquals(1, coach.score)
        assertEquals(1, coach.streak)
        // The next target differs (sargam notes are distinct); singing the old pitch does not score.
        val second = coach.currentTargetHz
        assertTrue("targets rotate through distinct sargam notes", second != first)
        repeat(10) { coach.onSample(voiced = true, pitchHz = first, dtMs = 40) }
        assertEquals("wrong note does not score", 1, coach.score)
        assertEquals("streak resets when the target changes unmet", 0, coach.streak)
        assertEquals(1, coach.score) // unchanged
    }

    @Test
    fun slideCoachAlternatesUpAndDownAndCountsReps() {
        val coach = VoiceGym.SlideCoach(lowHz = 220.0, highHz = 330.0)
        assertEquals(VoiceGym.SlideCoach.Phase.UP, coach.phase)
        // Reach Pa: 7 quick in-tune samples pass the 250ms hold.
        repeat(7) { coach.onSample(voiced = true, pitchHz = 330.0, dtMs = 40) }
        assertEquals(VoiceGym.SlideCoach.Phase.DOWN, coach.phase)
        assertEquals(0, coach.reps)
        // Return to Sa completes one rep.
        repeat(7) { coach.onSample(voiced = true, pitchHz = 220.0, dtMs = 40) }
        assertEquals(VoiceGym.SlideCoach.Phase.UP, coach.phase)
        assertEquals(1, coach.reps)
    }

    @Test
    fun breathPacerCyclesInhaleHoldExhale() {
        assertEquals("Breathe in… slow and quiet", VoiceGym.BreathPacer.phaseAt(0).label)
        assertEquals(4_000L, VoiceGym.BreathPacer.phaseAt(0).remainingMs)
        assertEquals(1, VoiceGym.BreathPacer.phaseAt(0).cycle)
        assertEquals("Hold… steady and relaxed", VoiceGym.BreathPacer.phaseAt(4_500).label)
        assertEquals("Breathe out… long and smooth", VoiceGym.BreathPacer.phaseAt(9_000).label)
        assertEquals(2, VoiceGym.BreathPacer.phaseAt(12_500).cycle)
        assertTrue(VoiceGym.BreathPacer.phaseAt(48_000).done)
    }
}
