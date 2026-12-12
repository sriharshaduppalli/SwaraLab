package com.swaralab.domain.audio

import kotlin.math.abs

/**
 * Voice-activity gate with hysteresis and pitch median smoothing for live
 * meters. Raw per-frame voiced decisions flicker on room noise (a fan or
 * traffic crosses any fixed low threshold), which makes tuning meters blink
 * between "Listening…" and junk values. This gate:
 *
 *  - needs [entryFrames] consecutive voiced candidates at or above
 *    [entryRms] to open,
 *  - stays open through [releaseFrames] unvoiced frames (~300 ms hangover),
 *  - reports a median-smoothed pitch so octave jumps and detector noise
 *    cannot swing the meter,
 *  - keeps the last stable pitch readable for a short grace period after
 *    the voice stops, so displays settle instead of blinking.
 */
class VoiceGate(
    private val entryRms: Double = 0.03,
    private val entryFrames: Int = 3,
    private val releaseFrames: Int = 7,
    private val medianWindow: Int = 5,
) {
    private var voicedStreak = 0
    private var unvoicedStreak = 0
    private var gate = false
    private val ring = ArrayDeque<Double>()

    /** Last median-smoothed voiced pitch (0 until the first stable frame). */
    var stableHz = 0.0
        private set

    /** Feed one analysis frame; returns the gated voiced decision. */
    fun onFrame(pitchHz: Double, rms: Double, voicedCandidate: Boolean): Boolean {
        if (voicedCandidate) {
            voicedStreak++
            unvoicedStreak = 0
        } else {
            unvoicedStreak++
            voicedStreak = 0
        }
        if (!gate && voicedStreak >= entryFrames && rms >= entryRms) gate = true
        if (gate && unvoicedStreak >= releaseFrames) gate = false
        val voiced = voicedCandidate && gate
        if (voiced) {
            ring.addLast(pitchHz)
            while (ring.size > medianWindow) ring.removeFirst()
            stableHz = ring.sorted()[ring.size / 2]
        }
        return voiced
    }

    /** True while the last stable pitch may still be displayed (short grace). */
    fun holdsDisplay(graceFrames: Int = 6): Boolean =
        stableHz > 0.0 && unvoicedStreak < graceFrames

    fun reset() {
        voicedStreak = 0
        unvoicedStreak = 0
        gate = false
        ring.clear()
        stableHz = 0.0
    }

    /** Sanity helper: how far a candidate pitch is from the stable pitch. */
    fun centsFromStable(pitchHz: Double): Double? =
        if (stableHz > 0.0) 1200.0 * kotlin.math.ln(pitchHz / stableHz) / kotlin.math.ln(2.0) else null

    /** Rejects wild octave jumps from the stable pitch (more than ~2× / ÷2). */
    fun isPlausibleJump(pitchHz: Double): Boolean {
        val cents = centsFromStable(pitchHz) ?: return true
        return abs(cents) <= 1_300.0
    }
}
