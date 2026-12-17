package com.swaralab.domain

import com.swaralab.domain.command.SessionCommand
import com.swaralab.domain.command.SessionEdit
import com.swaralab.domain.model.ClipState
import com.swaralab.domain.model.ConversionStatus
import com.swaralab.domain.model.ImportedTrackRecord
import com.swaralab.domain.model.SessionDocument
import com.swaralab.domain.model.SessionKind
import com.swaralab.domain.model.TakeNote
import com.swaralab.domain.model.TakeRecord
import com.swaralab.domain.model.TrackRole
import com.swaralab.domain.port.FinishedTake
import com.swaralab.domain.port.SessionRepository
import com.swaralab.domain.port.TakeCatalog
import com.swaralab.domain.port.TakeConversion
import com.swaralab.domain.usecase.CommitRecordedTake
import com.swaralab.domain.usecase.SaveTake
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

class TakePersistenceRegressionTest {
    @Test
    fun zeroStartPunchKeepsTailAndOriginalVideoAndSourceExtent() = runBlocking {
        val f = fixture()
        f.commit(take("original", 3000L).copy(videoRelativePath = "media/video/original.mp4"))
        f.commit(take("first-line", 1000L), 0L, 1000L)
        val clips = f.clips()
        assertFalse(clips.first().active)
        assertEquals(3000L, clips.first().durationMs)
        val audible = f.audible()
        assertEquals(listOf(0L, 1000L), audible.map { it.timelineStartMs })
        assertEquals(listOf(1000L, 2000L), audible.map { it.durationMs })
        assertEquals(1000L, audible.last().sourceInMs)
        assertEquals(3000L, audible.last().sourceDurationMs)
        assertEquals("media/video/original.mp4", audible.last().videoRelativePath)
    }

    @Test
    fun repeatedPunchesSplitEveryIntersectingAudibleClipWithoutOverlaps() = runBlocking {
        val f = fixture()
        f.commit(take("original", 8000L))
        f.commit(take("middle", 2000L), 2000L, 4000L)
        f.commit(take("earlier", 1000L), 500L, 1500L)
        f.commit(take("crossing", 2000L), 3000L, 5000L)
        val audible = f.audible()
        assertEquals(listOf(0L, 500L, 1500L, 2000L, 3000L, 5000L), audible.map { it.timelineStartMs })
        assertEquals(listOf(500L, 1000L, 500L, 1000L, 2000L, 3000L), audible.map { it.durationMs })
        assertEquals(listOf(0L, 0L, 1500L, 0L, 0L, 5000L), audible.map { it.sourceInMs })
        assertEquals(8000L, audible.sumOf { it.durationMs })
        assertTrue(audible.zipWithNext().all { (a, b) -> a.timelineStartMs + a.durationMs == b.timelineStartMs })
    }

    @Test
    fun fragmentsUnderQuarterSecondAreNotDiscarded() = runBlocking {
        val f = fixture()
        f.commit(take("original", 1000L))
        f.commit(take("punch", 850L), 100L, 950L)
        assertEquals(listOf(100L, 850L, 50L), f.audible().map { it.durationMs })
        assertEquals(950L, f.audible().last().sourceInMs)
    }

    @Test
    fun boundedPunchClipsLongRecordingButRetainsItsFullSourceDuration() = runBlocking {
        val f = fixture()
        f.commit(take("original", 4000L))
        f.commit(take("punch", 5000L), 1000L, 2000L)
        val replacement = f.audible().single { it.sourceRelativePath == take("punch", 0L).relativePath }
        assertEquals(1000L, replacement.durationMs)
        assertEquals(5000L, replacement.sourceDurationMs)
        assertEquals(listOf(1000L, 1000L, 2000L), f.audible().map { it.durationMs })
    }

    @Test
    fun boundedPunchStoppedEarlyPreservesUnrecordedRemainder() = runBlocking {
        val f = fixture()
        f.commit(take("original", 4000L))
        f.commit(take("short", 300L), 1000L, 3000L)
        assertEquals(listOf(0L, 1000L, 1300L), f.audible().map { it.timelineStartMs })
        assertEquals(listOf(1000L, 300L, 2700L), f.audible().map { it.durationMs })
        assertEquals(1300L, f.audible().last().sourceInMs)
    }

    @Test
    fun trimmedLegacySourcePreservesOffsetsExtentAndFades() = runBlocking {
        val f = fixture()
        f.commit(take("original", 5000L))
        val document = f.document()
        val original = document.tracks.single().clips.single().copy(
            timelineStartMs = 1000L,
            sourceInMs = 2000L,
            durationMs = 3000L,
            sourceDurationMs = 0L, // Older session: source extent must be inferred.
            fadeInMs = 20L,
            fadeOutMs = 30L,
        )
        f.store.save(document.copy(tracks = listOf(document.tracks.single().copy(clips = listOf(original)))))
        f.commit(take("punch", 1000L), 2000L, 3000L)
        val audible = f.audible()
        assertEquals(listOf(2000L, 0L, 4000L), audible.map { it.sourceInMs })
        assertEquals(5000L, audible.first().sourceDurationMs)
        assertEquals(5000L, audible.last().sourceDurationMs)
        assertEquals(20L, audible.first().fadeInMs)
        assertEquals(30L, audible.last().fadeOutMs)
    }

    @Test
    fun unpreferredLegacyClipsOutsidePunchRemainAudible() = runBlocking {
        val f = fixture()
        val document = f.document()
        val clips = listOf(
            ClipState("a", "media/takes/a.wav", 0L, 0L, 1000L),
            ClipState("b", "media/takes/b.wav", 2000L, 0L, 1000L),
        )
        f.store.save(document.copy(tracks = listOf(document.tracks.single().copy(clips = clips))))
        f.commit(take("punch", 200L), 500L, 700L)
        assertEquals(listOf(0L, 500L, 700L, 2000L), f.audible().map { it.timelineStartMs })
        assertTrue(f.clips().single { it.id == "b" }.preferred)
    }

    @Test
    fun alternateUnpreferredTakeIsNotSplicedOrMadeAudible() = runBlocking {
        val f = fixture()
        f.commit(take("alternate", 4000L))
        f.commit(take("chosen", 4000L))
        val alternate = f.clips().first()
        f.commit(take("punch", 1000L), 1000L, 2000L)
        assertEquals(alternate, f.clips().first())
        assertTrue(f.audible().none { it.sourceRelativePath == alternate.sourceRelativePath })
        assertEquals(4000L, f.audible().sumOf { it.durationMs })
    }

    @Test
    fun eachPunchUsesOneSaveAndRejectedInputCannotParkOriginal() = runBlocking {
        val f = fixture()
        f.commit(take("original", 4000L))
        val before = f.document()
        val saves = f.store.saves
        assertTrue(f.commit(take("invalid", 0L), 1000L, 2000L) is SessionEdit.Rejected)
        assertTrue(f.commit(take("invalid", 100L), 1000L, 500L) is SessionEdit.Rejected)
        assertTrue(f.commit(take("invalid", 100L).copy(relativePath = "../unsafe.wav"), 1000L, 2000L) is SessionEdit.Rejected)
        assertEquals(before, f.document())
        assertEquals(saves, f.store.saves)
        f.commit(take("punch", 1000L), 1000L, 2000L)
        assertEquals(saves + 1, f.store.saves)
        assertEquals(3, f.audible().size)
    }

    @Test
    fun failureBeforeSaveLeavesOriginalIntactAndRetryCommitsOnce() = runBlocking {
        val f = fixture()
        f.commit(take("original", 4000L))
        val before = f.document()
        f.store.failBeforeSave = true
        expectIoFailure { f.commit(take("punch", 1000L), 1000L, 2000L) }
        assertEquals(before, f.document())
        f.store.failBeforeSave = false
        f.commit(take("punch", 1000L), 1000L, 2000L)
        assertEquals(4, f.clips().size)
    }

    @Test
    fun failureAfterSaveAndLaterRetriesNeverReapplyPunch() = runBlocking {
        val f = fixture()
        f.commit(take("original", 4000L))
        f.store.failAfterSave = true
        expectIoFailure { f.commit(take("punch", 1000L), 1000L, 2000L) }
        f.store.failAfterSave = false
        val committed = f.document()
        val saves = f.store.saves
        // A fresh use-case instance recognizes the persisted recording without an in-memory marker.
        CommitRecordedTake(f.reducer, f.store)(f.id, f.trackId, take("punch", 1000L), 1000L, 2000L)
        assertEquals(committed, f.document())
        assertEquals(saves, f.store.saves)
        f.commit(take("later", 200L), 1200L, 1400L)
        val later = f.document()
        f.commit(take("punch", 1000L), 1000L, 2000L)
        assertEquals(later, f.document())
    }

    @Test
    fun openEndedPunchAndOrdinaryTakeKeepExistingSelectionBehavior() = runBlocking {
        val f = fixture()
        f.commit(take("original", 4000L))
        f.commit(take("open", 500L), 1000L)
        assertEquals(listOf(1000L, 500L), f.audible().map { it.durationMs })
        f.commit(take("full", 4000L))
        assertEquals(1, f.audible().size)
        assertEquals("media/takes/full.wav", f.audible().single().sourceRelativePath)
    }

    @Test
    fun reducerCommitWithoutReplacementStillAllowsMultipleSlicesOfSameSource() {
        val (_, reducer) = testReducer()
        val empty = reducer.create(SessionKind.PRACTICE, "Song")
        val track = empty.tracks.single().id
        val first = reducer.apply(empty, SessionCommand.CommitTake(
            track, "media/takes/source.wav", 1000L, sourceDurationMs = 3000L,
        )) as SessionEdit.Applied
        val second = reducer.apply(first.document, SessionCommand.CommitTake(
            track, "media/takes/source.wav", 1000L,
            timelineStartMs = 2000L, sourceInMs = 2000L, sourceDurationMs = 3000L,
            keepPreviousPreferred = true,
        )) as SessionEdit.Applied
        assertEquals(2, second.document.tracks.single().clips.size)
        assertTrue(second.document.tracks.single().clips.all { it.active && it.preferred })
        val invalid = reducer.apply(second.document, SessionCommand.CommitTake(
            track, "media/takes/punch.wav", 100L, timelineStartMs = 1000L, replaceUntilMs = 1000L,
        ))
        assertTrue(invalid is SessionEdit.Rejected)
    }

    @Test
    fun punchOnlyChangesSelectedVoiceTrackAndMissingSelectionStillFallsBack() = runBlocking {
        val f = fixture()
        val added = f.reducer.apply(f.document(), SessionCommand.AddTrack(TrackRole.HARMONY, "Harmony")) as SessionEdit.Applied
        f.store.save(added.document)
        val harmonyId = added.document.tracks.last().id
        f.committer(f.id, "missing-selection", take("lead", 3000L))
        f.committer(f.id, harmonyId, take("harmony", 3000L))
        val harmonyBefore = f.document().tracks.last()
        f.committer(f.id, f.trackId, take("punch", 1000L), 0L, 1000L)
        val document = f.document()
        assertEquals(harmonyBefore, document.tracks.last())
        val lead = document.tracks.first().clips.filter { it.active && it.preferred }
        assertEquals(3000L, lead.sumOf { it.durationMs })
        assertEquals(2, lead.size)
    }

    @Test
    fun catalogFailureCanResumeWithoutDuplicatingCommittedAudio() = runBlocking {
        val f = fixture()
        val catalog = MemoryCatalog()
        val conversion = RecordingConversion()
        val save = SaveTake(f.committer, catalog, conversion, File("projects"))
        catalog.failUpsert = true
        expectIoFailure { save(f.id, f.trackId, take("one", 2000L)) }
        assertEquals(1, f.clips().size)
        assertEquals(0, conversion.successes)
        catalog.failUpsert = false
        save(f.id, f.trackId, take("one", 2000L))
        assertEquals(1, f.clips().size)
        assertEquals(1, catalog.records.size)
        assertEquals(1, conversion.successes)
    }

    @Test
    fun enqueueFailureRetriesAndSuccessfulRepeatsDoNotEnqueueTwice() = runBlocking {
        val f = fixture()
        val catalog = MemoryCatalog()
        val conversion = RecordingConversion()
        val save = SaveTake(f.committer, catalog, conversion, File("projects"))
        conversion.fail = true
        expectIoFailure { save(f.id, f.trackId, take("one", 2000L)) }
        val record = catalog.records.single()
        conversion.fail = false
        save(f.id, f.trackId, take("one", 2000L))
        save(f.id, f.trackId, take("one", 2000L))
        assertEquals(1, f.clips().size)
        assertEquals(record, catalog.records.single())
        assertEquals(1, conversion.successes)
        assertEquals(2, conversion.attempts)
        catalog.markConversion(f.id, "one", ConversionStatus.FAILED)
        save(f.id, f.trackId, take("one", 2000L))
        assertEquals(2, conversion.successes)
        assertEquals(ConversionStatus.PENDING, catalog.records.single().conversion)
    }

    @Test
    fun completedCatalogMetadataSurvivesRetryAndPendingWorkCanResumeAfterRestart() = runBlocking {
        val f = fixture()
        val catalog = MemoryCatalog()
        val conversion = RecordingConversion()
        SaveTake(f.committer, catalog, conversion, File("projects"))(f.id, f.trackId, take("one", 2000L))
        // A fresh use case may resume PENDING work after the old process/scope is gone.
        val restarted = SaveTake(CommitRecordedTake(f.reducer, f.store), catalog, conversion, File("projects"))
        restarted(f.id, f.trackId, take("one", 2000L))
        assertEquals(2, conversion.successes)
        val completed = catalog.records.single().copy(
            conversion = ConversionStatus.DONE,
            createdAt = 123L,
            favorite = true,
            notes = listOf(TakeNote("note", "keep this", 456L)),
            title = "My saved title",
        )
        catalog.records[0] = completed
        restarted(f.id, f.trackId, take("one", 2000L), title = "Should not overwrite")
        assertEquals(completed, catalog.records.single())
        assertEquals(2, conversion.successes)
        assertEquals(1, f.clips().size)
    }

    @Test
    fun concurrentSaveRetriesShareOneCommitAndOneEnqueue() = runBlocking {
        val f = fixture()
        f.store.yieldBeforeSave = true
        val catalog = MemoryCatalog()
        val conversion = RecordingConversion()
        val save = SaveTake(f.committer, catalog, conversion, File("projects"))
        val saves = f.store.saves
        coroutineScope {
            List(3) { async { save(f.id, f.trackId, take("one", 2000L)) } }.awaitAll()
        }
        assertEquals(saves + 1, f.store.saves)
        assertEquals(1, f.clips().size)
        assertEquals(1, catalog.records.size)
        assertEquals(1, conversion.successes)
    }

    private fun take(id: String, duration: Long) = FinishedTake("media/takes/$id.wav", duration, 0.5f, takeId = id)

    private suspend fun fixture(): Fixture = Fixture().also { it.store.save(it.initial) }

    private class Fixture {
        val reducer = testReducer().second
        val store = FaultRepository()
        val initial = reducer.create(SessionKind.PRACTICE, "Song")
        val id = initial.id
        val trackId = initial.tracks.single().id
        val committer = CommitRecordedTake(reducer, store)
        suspend fun commit(take: FinishedTake, start: Long = 0L, end: Long = 0L) =
            committer(id, trackId, take, start, end)
        suspend fun document() = store.load(id)!!
        suspend fun clips() = document().tracks.single().clips
        suspend fun audible() = clips().filter { it.active && it.preferred }.sortedBy { it.timelineStartMs }
    }

    private class FaultRepository(private val delegate: SessionRepository = InMemorySessions()) : SessionRepository by delegate {
        var saves = 0
        var failBeforeSave = false
        var failAfterSave = false
        var yieldBeforeSave = false
        override suspend fun save(document: SessionDocument) {
            saves += 1
            if (yieldBeforeSave) yield()
            if (failBeforeSave) throw IOException("before persistence")
            delegate.save(document)
            if (failAfterSave) throw IOException("after persistence")
        }
    }

    private class RecordingConversion : TakeConversion {
        var fail = false
        var attempts = 0
        var successes = 0
        override fun enqueueDryAac(sessionId: String, takeId: String, wavAbsolutePath: String, aacAbsolutePath: String) {
            attempts += 1
            if (fail) throw IOException("enqueue failed")
            successes += 1
        }
    }

    private class MemoryCatalog : TakeCatalog {
        val records = mutableListOf<TakeRecord>()
        var failUpsert = false
        override suspend fun listTracks(sessionId: String): List<ImportedTrackRecord> = emptyList()
        override suspend fun upsertTrack(sessionId: String, track: ImportedTrackRecord) = Unit
        override suspend fun listTakes(sessionId: String): List<TakeRecord> = records.toList()
        override suspend fun upsertTake(sessionId: String, take: TakeRecord) {
            if (failUpsert) throw IOException("catalog unavailable")
            records.removeAll { it.id == take.id }
            records += take
        }
        override suspend fun markConversion(sessionId: String, takeId: String, status: ConversionStatus, aacPath: String?) {
            val index = records.indexOfFirst { it.id == takeId }
            records[index] = records[index].copy(conversion = status, aacRelativePath = aacPath ?: records[index].aacRelativePath)
        }
        override suspend fun pendingConversions(sessionId: String) = records.filter { it.conversion == ConversionStatus.PENDING }
        override suspend fun toggleFavorite(sessionId: String, takeId: String) = false
        override suspend fun addNote(sessionId: String, takeId: String, text: String): TakeNote? = null
        override suspend fun deleteNote(sessionId: String, takeId: String, noteId: String) = Unit
    }

    private suspend fun expectIoFailure(block: suspend () -> Unit) {
        try {
            block()
            throw AssertionError("Expected IOException")
        } catch (_: IOException) {
            // The caller can retry with the same finished recording.
        }
    }
}
