package com.swaralab.session

import com.swaralab.domain.learn.GymProgress
import com.swaralab.domain.learn.GymProgressBook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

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

    @Test
    fun legacyJsonAndUnknownFieldsRemainCompatible() {
        val dir = Files.createTempDirectory("gym-legacy").toFile()
        try {
            val file = File(dir, "gym.json")
            file.writeText("""{"totalExercises":7,"tuneSaHolds":3,"futureField":true}""")
            val store = FileGymProgress(file)
            assertEquals(7, store.loadChecked().totalExercises)
            assertEquals(emptyList<Int>(), store.loadChecked().levelsDone)
            val updated = store.update { GymProgressBook.completeLevel(it, 100, 1) }
            assertEquals(8, updated.totalExercises)
            assertEquals(3, updated.tuneSaHolds)
            assertEquals(updated, FileGymProgress(file).loadChecked())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun failedReplacementPreservesOldBytesAndPropagatesFailure() {
        val dir = Files.createTempDirectory("gym-atomic").toFile()
        try {
            val file = File(dir, "gym.json")
            val original = GymProgress(totalExercises = 9, tuneSaHolds = 4)
            FileGymProgress(file).save(original)
            val previousBytes = file.readText()
            val failing = FileGymProgress(file) { temporary, _ ->
                assertTrue(temporary.length() > 0L)
                throw IOException("Injected replacement failure")
            }
            assertThrows(IOException::class.java) {
                failing.update { GymProgressBook.withTuneSa(it, 10) }
            }
            assertEquals(previousBytes, file.readText())
            assertEquals(original, FileGymProgress(file).loadChecked())
            assertTrue(dir.listFiles()!!.none { it.name.endsWith(".pending") })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun corruptHistoryCannotBeSilentlyOverwrittenByAnUpdate() {
        val dir = Files.createTempDirectory("gym-corrupt").toFile()
        try {
            val file = File(dir, "gym.json")
            file.writeText("{broken")
            val store = FileGymProgress(file)
            assertEquals(GymProgress(), store.load()) // Existing dashboard compatibility.
            assertThrows(Exception::class.java) { store.loadChecked() }
            var transformCalled = false
            assertThrows(Exception::class.java) {
                store.update {
                    transformCalled = true
                    GymProgressBook.withTuneSa(it, 10)
                }
            }
            assertFalse(transformCalled)
            assertEquals("{broken", file.readText())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun unavailableParentAndThrowingTransformAreReported() {
        val dir = Files.createTempDirectory("gym-errors").toFile()
        try {
            val parentFile = File(dir, "not-a-directory").apply { writeText("keep me") }
            val blocked = FileGymProgress(File(parentFile, "gym.json"))
            assertThrows(IOException::class.java) { blocked.save(GymProgress(totalExercises = 1)) }
            assertEquals("keep me", parentFile.readText())

            val store = FileGymProgress(File(dir, "gym.json"))
            val original = GymProgress(totalExercises = 2)
            store.save(original)
            assertThrows(IllegalStateException::class.java) {
                store.update { error("transform failed") }
            }
            assertEquals(original, store.loadChecked())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun separateStoreInstancesDoNotLoseConcurrentUpdates() {
        val dir = Files.createTempDirectory("gym-concurrent").toFile()
        val executor = Executors.newFixedThreadPool(2)
        try {
            val file = File(dir, "gym.json")
            val start = CountDownLatch(1)
            val futures = List(2) {
                val store = FileGymProgress(file)
                executor.submit {
                    start.await()
                    repeat(10) { store.update { GymProgressBook.withTuneSa(it, 100) } }
                }
            }
            start.countDown()
            futures.forEach { it.get(30, TimeUnit.SECONDS) }
            val saved = FileGymProgress(file).loadChecked()
            assertEquals(20, saved.totalExercises)
            assertEquals(20, saved.tuneSaHolds)
            assertEquals(1, saved.streakDays)
        } finally {
            executor.shutdownNow()
            dir.deleteRecursively()
        }
    }

    @Test
    fun failedQueueRetainsUnsavedWorkWithoutReplayingCommittedUpdates() {
        val dir = Files.createTempDirectory("gym-retry").toFile()
        try {
            val file = File(dir, "gym.json")
            var replacements = 0
            val store = FileGymProgress(file) { source, target ->
                replacements++
                if (replacements == 2) throw IOException("Injected second-write failure")
                Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                Unit
            }
            val queue = GymProgressSaveQueue(store)
            queue.enqueue { GymProgressBook.withTuneSa(it, 100) }
            queue.enqueue { GymProgressBook.withSargam(it, 100) }
            queue.enqueue { GymProgressBook.completeLevel(it, 100, 1) }
            assertFalse(queue.snapshot().saved)
            assertTrue(queue.snapshot().progress.levelsDone.isEmpty())

            val failed = queue.flush()
            assertFalse(failed.saved)
            assertTrue(failed.failure is IOException)
            assertEquals(2, failed.pendingWrites)
            assertEquals(1, failed.progress.totalExercises)
            assertTrue(failed.progress.levelsDone.isEmpty())

            val retried = queue.flush()
            assertTrue(retried.saved)
            assertEquals(0, retried.pendingWrites)
            assertEquals(3, retried.progress.totalExercises)
            assertEquals(1, retried.progress.tuneSaHolds)
            assertEquals(1, retried.progress.sargamCompletions)
            assertEquals(listOf(1), retried.progress.levelsDone)
            assertEquals(retried, queue.flush())
            assertEquals(retried.progress, FileGymProgress(file).loadChecked())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun queueShowsReadFailuresAndKeepsResultsUntilHistoryIsReadable() {
        val dir = Files.createTempDirectory("gym-read-retry").toFile()
        try {
            val file = File(dir, "gym.json").apply { writeText("{broken") }
            val queue = GymProgressSaveQueue(FileGymProgress(file))
            assertTrue(queue.snapshot().failure != null)
            queue.enqueue { GymProgressBook.withTuneSa(it, 100) }
            assertFalse(queue.flush().saved)
            assertEquals("{broken", file.readText())
            assertEquals(1, queue.snapshot().pendingWrites)

            // Simulate restoring valid legacy history, then retry the pending result.
            file.writeText("""{"totalExercises":4,"tuneSaHolds":2}""")
            val recovered = queue.flush()
            assertTrue(recovered.saved)
            assertEquals(5, recovered.progress.totalExercises)
            assertEquals(3, recovered.progress.tuneSaHolds)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun sessionOnlyProgressIsNeverReportedAsSaved() {
        val queue = GymProgressSaveQueue(null)
        queue.enqueue { GymProgressBook.completeLevel(it, 100, 1) }
        val session = queue.flush()
        assertEquals(listOf(1), session.progress.levelsDone)
        assertFalse(session.hasStore)
        assertFalse(session.saved)
        assertEquals(0, session.pendingWrites)
    }
}
