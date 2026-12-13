package com.swaralab.domain.learn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GymProgressTest {
    private val codec = GymProgressCodec()

    @Test
    fun streakGrowsOnConsecutiveDaysAndResetsAfterAGap() {
        var progress = GymProgress()
        progress = GymProgressBook.record(progress, todayEpochDay = 100)
        assertEquals(1, progress.streakDays)
        progress = GymProgressBook.record(progress, todayEpochDay = 101)
        assertEquals(2, progress.streakDays)
        assertEquals(2, progress.bestStreakDays)
        assertEquals(2, progress.totalExercises)
        // Skip three days: the streak restarts at 1 but the best is kept.
        progress = GymProgressBook.record(progress, todayEpochDay = 105)
        assertEquals(1, progress.streakDays)
        assertEquals(2, progress.bestStreakDays)
        assertEquals(3, progress.totalExercises)
    }

    @Test
    fun sameDayExercisesKeepTheStreakStable() {
        var progress = GymProgress()
        progress = GymProgressBook.record(progress, todayEpochDay = 50)
        progress = GymProgressBook.record(progress, todayEpochDay = 50)
        assertEquals(1, progress.streakDays)
        assertEquals(2, progress.totalExercises)
    }

    @Test
    fun exerciseHelpersTrackBestsAndCountActivity() {
        var progress = GymProgress()
        progress = GymProgressBook.withTuneSa(progress, 10)
        progress = GymProgressBook.withSargam(progress, 10)
        progress = GymProgressBook.withQuickMatch(progress, 10, score = 7)
        progress = GymProgressBook.withQuickMatch(progress, 10, score = 4)
        progress = GymProgressBook.withBeat(progress, 10, accuracy = 0.85f)
        progress = GymProgressBook.withBeat(progress, 10, accuracy = 0.60f)
        progress = GymProgressBook.withSlide(progress, 10, reps = 5)
        progress = GymProgressBook.withSustain(progress, 10, steadyMs = 2_400L)
        progress = GymProgressBook.withSustain(progress, 10, steadyMs = 1_800L)
        assertEquals(1, progress.tuneSaHolds)
        assertEquals(1, progress.sargamCompletions)
        assertEquals(7, progress.quickMatchBest)
        assertEquals(0.85f, progress.beatBestAccuracy, 0.001f)
        assertEquals(5, progress.slideBestReps)
        assertEquals(2_400L, progress.sustainBestMs)
        assertEquals(9, progress.totalExercises)
        assertEquals(1, progress.streakDays)
        // Completing a curriculum level counts once, and is idempotent per level.
        progress = GymProgressBook.completeLevel(progress, 10, level = 1)
        assertEquals(listOf(1), progress.levelsDone)
        assertEquals(10, progress.totalExercises)
        progress = GymProgressBook.completeLevel(progress, 11, level = 1)
        assertEquals(listOf(1), progress.levelsDone)
        assertEquals(11, progress.totalExercises)
        assertEquals(2, progress.streakDays)
        assertTrue(progress.hasAnyActivity)
    }

    @Test
    fun codecRoundTripsAndToleratesGarbage() {
        val progress = GymProgressBook.withQuickMatch(GymProgress(), 7, score = 12)
        val decoded = codec.decode(codec.encode(progress))
        assertEquals(progress, decoded)
        assertEquals(GymProgress(), codec.decode("not json"))
        assertEquals(GymProgress(), codec.decode(""))
        assertFalse(codec.decode("{}").hasAnyActivity)
    }
}
