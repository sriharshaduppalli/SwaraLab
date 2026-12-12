package com.swaralab.domain.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceGateTest {
    private val noisePitch = 137.0 // the pitch a detector invents from room noise

    @Test
    fun strayNoiseFramesNeverOpenTheGate() {
        val gate = VoiceGate()
        // Loud-ish room noise with a spurious pitch, isolated frames.
        repeat(10) { frame ->
            val voiced = if (frame % 3 == 0) gate.onFrame(noisePitch, rms = 0.02, voicedCandidate = true) else gate.onFrame(noisePitch, rms = 0.02, voicedCandidate = false)
            assertFalse("isolated noise frames must stay unvoiced", voiced)
        }
        assertEquals(0.0, gate.stableHz, 0.001)
        assertFalse(gate.holdsDisplay())
    }

    @Test
    fun quietRoomNoiseNeverOpensTheGateEvenWhenContinuous() {
        val gate = VoiceGate()
        repeat(50) { frame ->
            val voiced = gate.onFrame(noisePitch, rms = 0.015, voicedCandidate = true)
            assertFalse("below entry level must stay unvoiced", voiced)
        }
    }

    @Test
    fun sustainedSingingOpensTheGateAndSmoothsJitter() {
        val gate = VoiceGate()
        // Three consecutive confident frames open the gate.
        assertFalse(gate.onFrame(261.6, rms = 0.10, voicedCandidate = true))
        assertFalse(gate.onFrame(263.0, rms = 0.10, voicedCandidate = true))
        assertTrue(gate.onFrame(260.5, rms = 0.10, voicedCandidate = true))
        // Jittery pitch samples around the note: the meter shows the median.
        gate.onFrame(255.0, rms = 0.10, voicedCandidate = true)
        gate.onFrame(268.0, rms = 0.10, voicedCandidate = true)
        val stable = gate.stableHz
        assertTrue("median should sit near the sung note, got $stable", stable in 258.0..264.0)
    }

    @Test
    fun releaseNeedsAHangoverAndDisplayHoldsBriefly() {
        val gate = VoiceGate()
        repeat(4) { gate.onFrame(261.6, rms = 0.10, voicedCandidate = true) }
        assertTrue(gate.stableHz > 0.0)
        // Unvoiced frames never report voiced, but the gate stays open ~300ms.
        repeat(5) { assertFalse(gate.onFrame(0.0, rms = 0.002, voicedCandidate = false)) }
        assertTrue("display should hold through the grace window", gate.holdsDisplay())
        // A voice returning inside the hangover is voiced immediately.
        assertTrue(gate.onFrame(261.6, rms = 0.10, voicedCandidate = true))
        // Seven consecutive unvoiced frames close the gate and settle the display.
        repeat(7) { assertFalse(gate.onFrame(0.0, rms = 0.002, voicedCandidate = false)) }
        assertFalse(gate.holdsDisplay())
        // After closing, a single voiced frame is not enough — hysteresis again.
        assertFalse(gate.onFrame(261.6, rms = 0.10, voicedCandidate = true))
    }

    @Test
    fun resetClearsEverything() {
        val gate = VoiceGate()
        repeat(4) { gate.onFrame(261.6, rms = 0.10, voicedCandidate = true) }
        gate.reset()
        assertEquals(0.0, gate.stableHz, 0.001)
        assertFalse(gate.holdsDisplay())
        assertFalse(gate.onFrame(261.6, rms = 0.10, voicedCandidate = true))
    }
}
