package com.swaralab.app.play

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayReviewPromptTest {
    @Test
    fun waitsUntilMinimumExports() {
        assertFalse(PlayReviewPrompt.shouldRequestReview(exportCount = 0, lastPromptMs = 0L, nowMs = 1_000L))
        assertFalse(PlayReviewPrompt.shouldRequestReview(exportCount = 1, lastPromptMs = 0L, nowMs = 1_000L))
        assertTrue(PlayReviewPrompt.shouldRequestReview(exportCount = 2, lastPromptMs = 0L, nowMs = 1_000L))
    }

    @Test
    fun enforcesThirtyDayCooldown() {
        val t0 = 1_700_000_000_000L
        assertFalse(
            PlayReviewPrompt.shouldRequestReview(
                exportCount = 5,
                lastPromptMs = t0,
                nowMs = t0 + PlayReviewPrompt.COOLDOWN_MS - 1L,
            ),
        )
        assertTrue(
            PlayReviewPrompt.shouldRequestReview(
                exportCount = 5,
                lastPromptMs = t0,
                nowMs = t0 + PlayReviewPrompt.COOLDOWN_MS,
            ),
        )
    }
}
