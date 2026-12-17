package com.swaralab.domain.learn

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Persisted Voice Gym progress: totals, per-exercise bests, and the daily
 * practice streak that keeps beginners coming back.
 */
@Serializable
data class GymProgress(
    val totalExercises: Int = 0,
    val streakDays: Int = 0,
    val bestStreakDays: Int = 0,
    val lastActiveEpochDay: Long = -1L,
    val practiceMs: Long = 0,
    val tuneSaHolds: Int = 0,
    val sargamCompletions: Int = 0,
    val quickMatchBest: Int = 0,
    val beatBestAccuracy: Float = 0f,
    val slideBestReps: Int = 0,
    val sustainBestMs: Long = 0,
    val levelsDone: List<Int> = emptyList(),
) {
    val hasAnyActivity: Boolean get() = totalExercises > 0
}

/**
 * Pure book-keeping for gym progress: every completed exercise flows through
 * [record], which maintains the daily streak (consecutive days with at least
 * one completed exercise).
 */
object GymProgressBook {
    fun record(progress: GymProgress, todayEpochDay: Long): GymProgress {
        val streak = when (progress.lastActiveEpochDay) {
            todayEpochDay -> progress.streakDays.coerceAtLeast(1)
            todayEpochDay - 1 -> progress.streakDays + 1
            else -> 1
        }
        return progress.copy(
            totalExercises = progress.totalExercises + 1,
            streakDays = streak,
            bestStreakDays = maxOf(progress.bestStreakDays, streak),
            lastActiveEpochDay = todayEpochDay,
        )
    }

    fun withTuneSa(progress: GymProgress, todayEpochDay: Long): GymProgress =
        record(progress.copy(tuneSaHolds = progress.tuneSaHolds + 1), todayEpochDay)

    fun withSargam(progress: GymProgress, todayEpochDay: Long): GymProgress =
        record(progress.copy(sargamCompletions = progress.sargamCompletions + 1), todayEpochDay)

    fun withQuickMatch(progress: GymProgress, todayEpochDay: Long, score: Int): GymProgress =
        record(progress.copy(quickMatchBest = maxOf(progress.quickMatchBest, score.coerceAtLeast(0))), todayEpochDay)

    fun withBeat(progress: GymProgress, todayEpochDay: Long, accuracy: Float): GymProgress =
        record(progress.copy(beatBestAccuracy = maxOf(progress.beatBestAccuracy, accuracy.coerceIn(0f, 1f))), todayEpochDay)

    fun withSlide(progress: GymProgress, todayEpochDay: Long, reps: Int): GymProgress =
        record(progress.copy(slideBestReps = maxOf(progress.slideBestReps, reps.coerceAtLeast(0))), todayEpochDay)

    fun withSustain(progress: GymProgress, todayEpochDay: Long, steadyMs: Long): GymProgress =
        record(progress.copy(sustainBestMs = maxOf(progress.sustainBestMs, steadyMs.coerceAtLeast(0L))), todayEpochDay)

    /** Records a coaching milestone, not a certification; retries are idempotent. */
    fun completeLevel(progress: GymProgress, todayEpochDay: Long, level: Int): GymProgress {
        if (level in progress.levelsDone || !GymCurriculum.isLevelUnlocked(level, progress.levelsDone.toSet())) {
            return progress
        }
        return record(progress.copy(levelsDone = (progress.levelsDone + level).sorted()), todayEpochDay)
    }
}

/** JSON codec so the file store can live in core/session without new plugins. */
class GymProgressCodec {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun encode(progress: GymProgress): String =
        json.encodeToString(GymProgress.serializer(), progress)

    /** Strict reads let writers distinguish a missing history from a damaged one. */
    fun decodeChecked(raw: String): GymProgress =
        json.decodeFromString(GymProgress.serializer(), raw)

    fun decode(raw: String): GymProgress =
        runCatching { decodeChecked(raw) }.getOrDefault(GymProgress())
}
