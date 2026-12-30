package com.swaralab.app.play

import android.app.Activity
import android.content.Context
import androidx.core.content.edit
import com.google.android.play.core.review.ReviewManagerFactory

/**
 * Gently triggers Google Play's native In-App Review sheet after a happy moment
 * (successful exports), with strict cooldowns so singers are never nagged.
 */
object PlayReviewPrompt {
    private const val PREFS = "swaralab_play_review"
    private const val KEY_EXPORT_COUNT = "export_count"
    private const val KEY_LAST_PROMPT_MS = "last_prompt_ms"
    internal const val MIN_EXPORTS_BEFORE_PROMPT = 2
    internal const val COOLDOWN_MS = 30L * 24L * 60L * 60L * 1_000L

    internal fun shouldRequestReview(
        exportCount: Int,
        lastPromptMs: Long,
        nowMs: Long,
    ): Boolean {
        if (exportCount < MIN_EXPORTS_BEFORE_PROMPT) return false
        if (lastPromptMs <= 0L) return true
        return (nowMs - lastPromptMs) >= COOLDOWN_MS
    }

    /** Records a successful export and requests Play In-App Review if cooldown allows. */
    fun recordHappyMoment(activity: Activity, nowMs: Long = System.currentTimeMillis()) {
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val count = prefs.getInt(KEY_EXPORT_COUNT, 0) + 1
        val lastPromptMs = prefs.getLong(KEY_LAST_PROMPT_MS, 0L)
        prefs.edit { putInt(KEY_EXPORT_COUNT, count) }
        if (!shouldRequestReview(count, lastPromptMs, nowMs)) return

        runCatching {
            val manager = ReviewManagerFactory.create(activity)
            manager.requestReviewFlow().addOnSuccessListener { reviewInfo ->
                if (!activity.isFinishing && !activity.isDestroyed) {
                    prefs.edit { putLong(KEY_LAST_PROMPT_MS, nowMs) }
                    manager.launchReviewFlow(activity, reviewInfo)
                }
            }
        }
    }
}
