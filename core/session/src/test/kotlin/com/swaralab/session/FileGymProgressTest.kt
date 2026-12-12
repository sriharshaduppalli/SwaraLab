package com.swaralab.session

import com.swaralab.domain.learn.GymProgress
import com.swaralab.domain.learn.GymProgressBook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class FileGymProgressTest {
    @Test
    fun persistsProgressAcrossReloadsAndSurvivesCorruption() {
        val dir = Files.createTempDirectory("gym-progress").toFile()
        try {
            val store = FileGymProgress(File(dir, "gym.json"))
            assertEquals(GymProgress(), store.load())
            store.update { GymProgressBook.withQuickMatch(it, todayEpochDay = 900, score = 8) }
            val reloaded = FileGymProgress(File(dir, "gym.json")).load()
            assertEquals(8, reloaded.quickMatchBest)
            assertEquals(1, reloaded.totalExercises)
            // Corrupt the file: the store must fall back to a clean slate.
            File(dir, "gym.json").writeText("{broken")
            assertEquals(GymProgress(), FileGymProgress(File(dir, "gym.json")).load())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun updateAppliesTheTransformAndSaves() {
        val dir = Files.createTempDirectory("gym-progress-2").toFile()
        try {
            val store = FileGymProgress(File(dir, "gym.json"))
            val returned = store.update { GymProgressBook.withSlide(it, todayEpochDay = 5, reps = 3) }
            assertEquals(3, returned.slideBestReps)
            assertEquals(3, store.load().slideBestReps)
            assertTrue(File(dir, "gym.json").isFile)
        } finally {
            dir.deleteRecursively()
        }
    }
}
