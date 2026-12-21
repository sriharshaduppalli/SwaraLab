package com.swaralab.engine.audio

import kotlin.math.abs

/**
 * Keeps a backing player locked to the vocal player during review playback.
 *
 * Drift is the backing's progress minus the vocal's, in ms; positive means the
 * backing is ahead. Small drift is pulled back by nudging the backing's speed
 * with pitch preserved, because seeking mid-song is an audible jump. Only large
 * offsets, such as a stalled resume after an interruption, fall back to a seek.
 */
internal class BackingSync {
    sealed interface Action {
        data object Hold : Action
        data class SetSpeed(val speed: Float) : Action
        data class Seek(val driftMs: Long) : Action
    }

    var speed = 1f
        private set

    private val window = LongArray(WINDOW)
    private var count = 0
    private var next = 0

    /** Feed one drift sample; MediaPlayer positions jitter, so decisions use a running median. */
    fun observe(driftMs: Long): Action {
        window[next] = driftMs
        next = (next + 1) % WINDOW
        if (count < WINDOW) count++
        if (count < WINDOW) return Action.Hold
        val drift = median()
        if (abs(drift) >= RESEEK_MS) {
            count = 0
            next = 0
            speed = 1f
            return Action.Seek(drift)
        }
        val target = when {
            speed < 1f && drift <= SETTLE_MS -> 1f
            speed > 1f && drift >= -SETTLE_MS -> 1f
            speed == 1f && drift >= DEADBAND_MS -> 1f - NUDGE
            speed == 1f && drift <= -DEADBAND_MS -> 1f + NUDGE
            else -> speed
        }
        if (target == speed) return Action.Hold
        speed = target
        return Action.SetSpeed(target)
    }

    private fun median(): Long {
        val a = window[0]
        val b = window[1]
        val c = window[2]
        return maxOf(minOf(a, b), minOf(maxOf(a, b), c))
    }

    companion object {
        const val TICK_MS = 500L
        const val DEADBAND_MS = 40L
        const val SETTLE_MS = 8L
        const val RESEEK_MS = 350L
        const val NUDGE = 0.02f
        private const val WINDOW = 3
    }
}
