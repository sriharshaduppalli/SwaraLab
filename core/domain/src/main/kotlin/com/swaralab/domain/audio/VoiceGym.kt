package com.swaralab.domain.audio

import kotlin.math.abs
import kotlin.math.pow

/**
 * Pure coaching logic for the Voice Gym — beginner voice exercises that teach
 * singing in tune and singing in beat. No Android dependencies: the app module
 * feeds samples in, these objects hand back verdicts.
 */
object VoiceGym {
    const val DEFAULT_TOLERANCE_CENTS = 35

    /** Ascending Sa Re Ga Ma Pa from [tonicHz] (major scale degrees). */
    fun sargamTargets(tonicHz: Double): List<Double> =
        listOf(0, 2, 4, 7, 9).map { tonicHz * 2.0.pow(it / 12.0) }

    /** Interval helper for arbitrary target notes. */
    fun noteHz(tonicHz: Double, semitones: Int): Double =
        tonicHz * 2.0.pow(semitones / 12.0)

    /** How far [pitchHz] sits from [targetHz], in cents (+sharp / −flat). */
    fun centsOff(pitchHz: Double, targetHz: Double): Double =
        1200.0 * kotlin.math.ln((pitchHz.coerceAtLeast(1e-6) / targetHz.coerceAtLeast(1e-6))) / kotlin.math.ln(2.0)

    /**
     * Accumulates in-tune time: the streak grows while the voice sits inside
     * the tolerance band and resets the moment it drifts out. Passes when the
     * streak reaches [holdTargetMs] — beginners must *hold* the note, not
     * flick past it.
     */
    class TuningHoldTracker(
        private val toleranceCents: Int = DEFAULT_TOLERANCE_CENTS,
        private val holdTargetMs: Long = 1_500L,
    ) {
        private var holdMs = 0L
        private var bestAbsCents = Double.MAX_VALUE

        fun reset() {
            holdMs = 0L
            bestAbsCents = Double.MAX_VALUE
        }

        fun onSample(voiced: Boolean, centsOff: Double, dtMs: Long): TuningVerdict {
            if (!voiced) {
                holdMs = (holdMs - dtMs / 2).coerceAtLeast(0L) // brief breaths don't kill the streak
                return verdict()
            }
            val inTune = abs(centsOff) <= toleranceCents
            bestAbsCents = minOf(bestAbsCents, abs(centsOff))
            holdMs = if (inTune) holdMs + dtMs else 0L
            return verdict()
        }

        private fun verdict() = TuningVerdict(
            passed = holdMs >= holdTargetMs,
            holdMs = holdMs,
            holdTargetMs = holdTargetMs,
            bestAbsCents = if (bestAbsCents == Double.MAX_VALUE) null else bestAbsCents,
        )
    }

    data class TuningVerdict(
        val passed: Boolean,
        val holdMs: Long,
        val holdTargetMs: Long,
        val bestAbsCents: Double?,
    )

    /**
     * Sargam ladder coach: one target note at a time. A note is passed when
     * the hold tracker succeeds; the ladder advances automatically.
     */
    class SargamCoach(
        targets: List<Double>,
        toleranceCents: Int = DEFAULT_TOLERANCE_CENTS,
        holdMsPerNote: Long = 1_200L,
    ) {
        val targets: List<Double> = targets
        private val tracker = TuningHoldTracker(toleranceCents, holdMsPerNote)
        var noteIndex = 0
            private set

        val finished: Boolean get() = noteIndex >= targets.size
        val currentTargetHz: Double? get() = targets.getOrNull(noteIndex)

        fun reset() {
            noteIndex = 0
            tracker.reset()
        }

        fun onSample(voiced: Boolean, pitchHz: Double, dtMs: Long): SargamStep {
            val target = currentTargetHz
            if (target == null || finished) return SargamStep(noteIndex, targets.size, passed = true, done = true)
            val cents = if (voiced) centsOff(pitchHz, target) else 0.0
            val verdict = tracker.onSample(voiced, cents, dtMs)
            if (verdict.passed) {
                tracker.reset()
                noteIndex++
                return SargamStep(noteIndex, targets.size, passed = true, done = noteIndex >= targets.size)
            }
            return SargamStep(noteIndex, targets.size, passed = false, done = false)
        }
    }

    data class SargamStep(val noteIndex: Int, val totalNotes: Int, val passed: Boolean, val done: Boolean)

    /** Sustain exercise: how long the voice holds one note steadily. */
    class SustainTracker(private val toleranceCents: Int = DEFAULT_TOLERANCE_CENTS) {
        var voicedMs = 0L
            private set
        var currentSteadyMs = 0L
            private set
        var longestSteadyMs = 0L
            private set

        fun reset() {
            voicedMs = 0L
            currentSteadyMs = 0L
            longestSteadyMs = 0L
        }

        fun onSample(voiced: Boolean, centsOff: Double, dtMs: Long) {
            if (!voiced) {
                currentSteadyMs = 0L
                return
            }
            voicedMs += dtMs
            currentSteadyMs = if (abs(centsOff) <= toleranceCents) currentSteadyMs + dtMs else 0L
            if (currentSteadyMs > longestSteadyMs) longestSteadyMs = currentSteadyMs
        }
    }

    /**
     * Beat coach: measures voice onsets ("ta" syllables) against the
     * metronome grid. Signed offset is negative when the singer rushes.
     */
    class BeatJudge(private val periodMs: Long, private val startMs: Long, private val toleranceMs: Long = 140L) {
        private var onsets = 0
        private var onBeatCount = 0
        private var lastOffsetMs = 0L

        fun verdictFor(onsetMs: Long): BeatVerdict {
            val elapsed = (onsetMs - startMs).coerceAtLeast(0L)
            val raw = elapsed % periodMs
            val signed = if (raw > periodMs / 2) raw - periodMs else raw
            lastOffsetMs = signed
            onsets++
            val onBeat = abs(signed) <= toleranceMs
            if (onBeat) onBeatCount++
            return BeatVerdict(offsetMs = signed, onBeat = onBeat)
        }

        val lastOffset: Long get() = lastOffsetMs
        val totalOnsets: Int get() = onsets
        val accuracy: Float get() = if (onsets == 0) 0f else onBeatCount.toFloat() / onsets
    }

    data class BeatVerdict(val offsetMs: Long, val onBeat: Boolean) {
        fun describe(): String = when {
            onBeat && abs(offsetMs) <= 40 -> "Right on the beat!"
            offsetMs < 0 -> "Rushed ${abs(offsetMs)}ms early"
            else -> "Late ${offsetMs}ms"
        }
    }

    /**
     * Quick-fire pitch matching: a random target from [targets] is announced,
     * the singer matches it, the coach scores and jumps to the next target.
     * Built for short gamified rounds (60 seconds).
     */
    class QuickFireCoach(
        targets: List<Double>,
        private val toleranceCents: Int = DEFAULT_TOLERANCE_CENTS,
        private val holdTargetMs: Long = 400L,
        random: kotlin.random.Random = kotlin.random.Random(1),
    ) {
        private val order: List<Double> = targets.shuffled(random)
        private val tracker = TuningHoldTracker(toleranceCents, holdTargetMs)
        private var index = 0
        var score = 0
            private set
        var streak = 0
            private set

        val currentTargetHz: Double get() = order[index % order.size]

        /** Returns true when the current target was just matched and we advanced. */
        fun onSample(voiced: Boolean, pitchHz: Double, dtMs: Long): Boolean {
            val cents = if (voiced) centsOff(pitchHz, currentTargetHz) else 0.0
            // Singing a clearly different note (well past the band) breaks the streak.
            if (voiced && abs(cents) > 150.0) streak = 0
            val verdict = tracker.onSample(voiced, cents, dtMs)
            if (verdict.passed) {
                score++
                streak++
                tracker.reset()
                index++
                return true
            }
            return false
        }

        fun reset() {
            index = 0
            score = 0
            streak = 0
            tracker.reset()
        }
    }

    /** Sa → Pa → Sa glide coach: smooth connection beats hitting the note hard. */
    class SlideCoach(
        private val lowHz: Double,
        private val highHz: Double,
        toleranceCents: Int = DEFAULT_TOLERANCE_CENTS,
    ) {
        enum class Phase(val instruction: String) {
            UP("Glide smoothly up to Pa"),
            DOWN("Glide smoothly back down to Sa"),
        }

        var phase = Phase.UP
            private set
        var reps = 0
            private set
        private val tracker = TuningHoldTracker(toleranceCents, holdTargetMs = 250L)

        fun reset() {
            phase = Phase.UP
            reps = 0
            tracker.reset()
        }

        fun onSample(voiced: Boolean, pitchHz: Double, dtMs: Long): SlideStep {
            val target = if (phase == Phase.UP) highHz else lowHz
            val cents = if (voiced) centsOff(pitchHz, target) else 0.0
            val verdict = tracker.onSample(voiced, cents, dtMs)
            if (verdict.passed) {
                tracker.reset()
                if (phase == Phase.UP) {
                    phase = Phase.DOWN
                } else {
                    phase = Phase.UP
                    reps++
                }
            }
            return SlideStep(phase, reps)
        }

        val currentTargetHz: Double get() = if (phase == Phase.UP) highHz else lowHz
    }

    data class SlideStep(val phase: SlideCoach.Phase, val reps: Int)

    /** 4-4-4 guided breathing: inhale 4s, hold 4s, exhale 4s, repeated. */
    object BreathPacer {
        const val PHASE_MS = 4_000L
        const val CYCLES = 3

        data class BreathPhase(val label: String, val remainingMs: Long, val cycle: Int, val done: Boolean)

        fun phaseAt(elapsedMs: Long): BreathPhase {
            val totalMs = PHASE_MS * 3 * CYCLES
            if (elapsedMs >= totalMs) return BreathPhase("Done", 0L, CYCLES, done = true)
            val within = elapsedMs % (PHASE_MS * 3)
            val cycle = (elapsedMs / (PHASE_MS * 3)).toInt() + 1
            val remaining = PHASE_MS - (within % PHASE_MS)
            val label = when {
                within < PHASE_MS -> "Breathe in… slow and quiet"
                within < PHASE_MS * 2 -> "Hold… steady and relaxed"
                else -> "Breathe out… long and smooth"
            }
            return BreathPhase(label, remaining, cycle, done = false)
        }
    }
}
