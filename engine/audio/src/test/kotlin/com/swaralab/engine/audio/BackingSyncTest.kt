package com.swaralab.engine.audio

import com.swaralab.engine.audio.BackingSync.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackingSyncTest {
    @Test
    fun holdsInsideDeadbandAndIgnoresSingleJitterSpikes() {
        val sync = BackingSync()
        val samples = listOf(5L, -12L, 90L, 3L, -20L, 15L, 120L, 0L)
        for (sample in samples) assertEquals(Action.Hold, sync.observe(sample))
        assertEquals(1f, sync.speed)
    }

    @Test
    fun slowsAheadBackingUntilAlignedThenRestoresNormalSpeed() {
        val sync = BackingSync()
        sync.observe(60L)
        sync.observe(60L)
        assertEquals(Action.SetSpeed(1f - BackingSync.NUDGE), sync.observe(60L))
        assertEquals(Action.Hold, sync.observe(40L))
        assertEquals(Action.Hold, sync.observe(20L))
        sync.observe(5L)
        assertEquals(Action.SetSpeed(1f), sync.observe(5L))
    }

    @Test
    fun speedsUpLaggingBacking() {
        val sync = BackingSync()
        sync.observe(-70L)
        sync.observe(-70L)
        assertEquals(Action.SetSpeed(1f + BackingSync.NUDGE), sync.observe(-70L))
    }

    @Test
    fun largeOffsetSeeksAndStartsOver() {
        val sync = BackingSync()
        sync.observe(-500L)
        sync.observe(-480L)
        val action = sync.observe(-520L)
        assertTrue(action is Action.Seek)
        assertEquals(-500L, (action as Action.Seek).driftMs)
        assertEquals(1f, sync.speed)
        assertEquals(Action.Hold, sync.observe(-500L))
    }

    @Test
    fun simulatedDriftConvergesWithoutOscillating() {
        val sync = BackingSync()
        var drift = 0.0
        var changes = 0
        repeat(600) {
            // Backing clock runs 0.2% fast: ~1 ms of drift per tick.
            drift += BackingSync.TICK_MS * (0.002 + (sync.speed - 1f))
            if (sync.observe(drift.toLong()) is Action.SetSpeed) changes++
            assertTrue("drift $drift escaped", kotlin.math.abs(drift) < BackingSync.DEADBAND_MS + 25)
        }
        assertTrue("speed flipped $changes times in 5 minutes", changes < 40)
    }
}
