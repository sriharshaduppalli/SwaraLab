package com.swaralab.feature.publish

import androidx.lifecycle.ViewModelStore
import com.swaralab.domain.command.SessionReducer
import com.swaralab.domain.identity.UuidIdGenerator
import com.swaralab.domain.model.*
import com.swaralab.domain.policy.MonitorDecision
import com.swaralab.domain.port.*
import com.swaralab.domain.time.SystemClock
import com.swaralab.domain.usecase.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class PublishViewModelTest {
    private lateinit var directory: File
    private lateinit var repo: Repository
    private lateinit var audio: Audio
    private lateinit var render: Renderer
    private lateinit var vm: PublishViewModel
    private lateinit var store: ViewModelStore

    @Before
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
        directory = Files.createTempDirectory("publish-test").toFile()
        val reducer = SessionReducer(UuidIdGenerator(), SystemClock())
        val document = reducer.create(SessionKind.SONG, "My take")
        repo = Repository(document.copy(tracks = document.tracks.map { track ->
            if (track.role == TrackRole.LEAD) track.copy(clips = listOf(
                ClipState("take", "media/takes/take.wav", 0, 0, 120_000),
            )) else track
        }))
        audio = Audio()
        render = Renderer()
        vm = PublishViewModel(
            document.id, directory, LoadSession(repo), UpdatePublishSettings(reducer, repo),
            UpdateTrackMix(reducer, repo), UpdateVocalChain(reducer, repo),
            UpdateVocalSyncOffset(reducer, repo), render, audio,
            object : InvitePack {
                override fun exportZip(sessionId: String, destination: File) = false
                override fun importZip(source: File): SessionDocument? = null
            },
        )
        store = ViewModelStore().apply { put("publish", vm) }
    }

    @After
    fun tearDown() {
        store.clear()
        Dispatchers.resetMain()
        directory.deleteRecursively()
    }

    @Test
    fun stopWhileMixIsRenderingPreventsLatePlayback() = runTest {
        runCurrent()
        val gate = CompletableDeferred<Unit>()
        render.previewGate = gate
        vm.togglePreviewPlayback()
        runCurrent()
        assertTrue(vm.ui.value!!.previewLoading)
        assertNull(audio.state.value.playingRelativePath)
        vm.togglePreviewPlayback()
        assertFalse(vm.ui.value!!.previewLoading)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(0, audio.pcmStarts)
        assertEquals(1, render.previews.size)
    }

    @Test
    fun stopCancelsDryLoadingBeforeItCanStart() = runTest {
        runCurrent()
        audio.loadGate = CompletableDeferred()
        vm.setPreviewDry(true)
        runCurrent()
        assertTrue(vm.ui.value!!.previewLoading)
        vm.togglePreviewPlayback()
        audio.loadGate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(0, audio.dryStarts)
        assertNull(audio.state.value.playingRelativePath)
        assertFalse(vm.ui.value!!.previewLoading)
    }

    @Test
    fun disposalInvalidatesUncancellableRenderAndClearStopsAudio() = runTest {
        runCurrent()
        val gate = CompletableDeferred<Unit>()
        render.previewGate = gate
        vm.playCurrentPreview()
        runCurrent()
        vm.stopAudioOnExit()
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(0, audio.pcmStarts)
        vm.playCurrentPreview()
        advanceUntilIdle()
        assertEquals(1, audio.pcmStarts)
        store.clear()
        assertNull(audio.state.value.playingRelativePath)
    }

    @Test
    fun switchingToDryInvalidatesOlderMixWithoutStoppingNewAudio() = runTest {
        runCurrent()
        val gate = CompletableDeferred<Unit>()
        render.previewGate = gate
        vm.playCurrentPreview()
        runCurrent()
        vm.setPreviewDry(true)
        runCurrent()
        assertEquals(1, audio.dryStarts)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(0, audio.pcmStarts)
        assertEquals("media/takes/take.wav", audio.state.value.playingRelativePath)
    }

    @Test
    fun clearingViewModelCancelsDryLoading() = runTest {
        runCurrent()
        audio.loadGate = CompletableDeferred()
        vm.setPreviewDry(true)
        runCurrent()
        store.clear()
        audio.loadGate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(0, audio.dryStarts)
        assertNull(audio.state.value.playingRelativePath)
    }

    @Test
    fun newerPreviewWinsEvenIfOldRenderCompletesLast() = runTest {
        runCurrent()
        val oldGate = CompletableDeferred<Unit>()
        render.previewGate = oldGate
        vm.playCurrentPreview()
        runCurrent()
        render.previewGate = null
        vm.playCurrentPreview()
        runCurrent()
        assertEquals(1, audio.pcmStarts)
        oldGate.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, audio.pcmStarts)
        assertFalse(vm.ui.value!!.previewLoading)
    }

    @Test
    fun stopAlsoCancelsExportFileLoading() = runTest {
        runCurrent()
        vm.prepare()
        advanceUntilIdle()
        audio.loadGate = CompletableDeferred()
        vm.togglePlayExport()
        runCurrent()
        assertTrue(vm.ui.value!!.previewLoading)
        vm.togglePlayExport()
        audio.loadGate!!.complete(Unit)
        advanceUntilIdle()
        assertEquals(0, audio.fileStarts)
        assertNull(audio.state.value.playingRelativePath)
    }

    @Test
    fun slidersStillRefreshLiveMixButNeverRestartAfterStop() = runTest {
        runCurrent()
        vm.playCurrentPreview()
        advanceUntilIdle()
        vm.updateChainSliders(reverb = 0.73f)
        advanceUntilIdle()
        assertEquals(2, audio.pcmStarts)
        assertEquals(0.73f, render.previews.last().chain.reverb, 0.001f)
        vm.updateChainSliders(reverb = 0.25f)
        vm.togglePreviewPlayback()
        advanceUntilIdle()
        assertEquals(2, audio.pcmStarts)
        assertEquals(0.25f, repo.document!!.chain.reverb, 0.001f)
    }

    @Test
    fun stopDuringPreviewSavePersistsAllRemainingSliderEdits() = runTest {
        runCurrent()
        editMix(gain = -6f, offset = 37f, reverb = 0.73f)
        val gate = CompletableDeferred<Unit>()
        repo.nextSaveGate = gate
        vm.playCurrentPreview()
        runCurrent()
        assertEquals(1, repo.activeSaves)
        assertTrue(vm.ui.value!!.previewLoading)

        vm.togglePreviewPlayback()
        runCurrent()
        assertFalse(vm.ui.value!!.previewLoading)
        assertEquals(0, repo.cancelledSaves)
        assertEquals(1, repo.activeSaves)
        gate.complete(Unit)
        advanceUntilIdle()

        assertSavedMix(gain = -6f, offset = 37.0, reverb = 0.73f)
        assertEquals(0, repo.activeSaves)
        assertTrue(render.previews.isEmpty())
        assertEquals(0, audio.pcmStarts)
    }

    @Test
    fun backgroundDuringSaveKeepsNewerEditsAndTargetInOrder() = runTest {
        runCurrent()
        editMix(gain = -6f, offset = 37f, reverb = 0.73f)
        val gate = CompletableDeferred<Unit>()
        repo.nextSaveGate = gate
        vm.playCurrentPreview()
        runCurrent()
        assertEquals(1, repo.activeSaves)

        // Same entry point used by ON_STOP and route disposal.
        vm.stopAudioOnExit()
        runCurrent()
        editMix(gain = -2f, offset = -21f, reverb = 0.82f)
        advanceTimeBy(321L)
        runCurrent()
        vm.select(PublishTarget.SHORTS)
        runCurrent()
        assertEquals(1, repo.activeSaves)
        assertEquals(0, repo.cancelledSaves)
        gate.complete(Unit)
        advanceUntilIdle()

        assertSavedMix(gain = -2f, offset = -21.0, reverb = 0.82f)
        assertEquals(PublishTarget.SHORTS, repo.document!!.publish.target)
        assertEquals(1, repo.maxConcurrentSaves)
        assertFalse(vm.ui.value!!.previewLoading)
        assertTrue(render.previews.isEmpty())
        assertEquals(0, audio.pcmStarts)
    }

    @Test
    fun replacingDebounceDoesNotCancelAnAlreadyStartedSave() = runTest {
        runCurrent()
        editMix(gain = -6f, offset = 37f, reverb = 0.73f)
        val gate = CompletableDeferred<Unit>()
        repo.nextSaveGate = gate
        advanceTimeBy(321L)
        runCurrent()
        assertEquals(1, repo.activeSaves)

        editMix(gain = -3f, offset = 11f, reverb = 0.36f)
        advanceTimeBy(321L)
        runCurrent()
        assertEquals(1, repo.activeSaves)
        assertEquals(0, repo.cancelledSaves)
        gate.complete(Unit)
        advanceUntilIdle()

        assertSavedMix(gain = -3f, offset = 11.0, reverb = 0.36f)
        assertEquals(1, repo.maxConcurrentSaves)
        assertEquals(0, audio.pcmStarts)
    }

    @Test
    fun exportKeepsExplicitKindWindowAndCurrentTarget() = runTest {
        runCurrent()
        vm.select(PublishTarget.SHORTS)
        vm.setClipWindow(30, 42)
        vm.setStemFlag(backing = false)
        for (kind in ExportKind.entries) {
            vm.exportKind(kind)
            advanceUntilIdle()
            val (document, request) = render.exports.last()
            assertEquals(kind, request.kind)
            assertEquals(PublishTarget.SHORTS, request.target)
            assertEquals(PublishTarget.SHORTS, document.publish.target)
            assertEquals(42_000L, request.clipStartMs)
            assertEquals(30_000L, request.clipDurationMs)
            assertFalse(request.stems.backing)
            assertFalse(vm.ui.value!!.busy)
            assertEquals(30, vm.ui.value!!.clipDurationSec)
            assertEquals(42, vm.ui.value!!.clipStartSec)
        }
        assertEquals(ExportKind.entries.size, render.exports.size)
    }

    @Test
    fun missingSessionAndRenderFailureReleaseBusyAndAllowRetry() = runTest {
        runCurrent()
        val original = repo.document
        repo.document = null
        vm.prepare()
        advanceUntilIdle()
        assertFalse(vm.ui.value!!.busy)
        assertTrue(vm.ui.value!!.status!!.contains("Open the song"))
        repo.document = original
        render.failExport = true
        vm.prepare()
        advanceUntilIdle()
        assertFalse(vm.ui.value!!.busy)
        assertTrue(vm.ui.value!!.status!!.contains("Could not export"))
        render.failExport = false
        vm.prepare()
        advanceUntilIdle()
        assertEquals("exports/mix.wav", vm.ui.value!!.exportedRelativePath)
    }

    @Test
    fun exportStopsPendingPreviewAndBlocksDuplicateSubmission() = runTest {
        runCurrent()
        val gate = CompletableDeferred<Unit>()
        render.previewGate = gate
        vm.playCurrentPreview()
        runCurrent()
        vm.exportKind(ExportKind.VIDEO)
        vm.exportKind(ExportKind.COMPACT)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(ExportKind.VIDEO), render.exports.map { it.second.kind })
        assertEquals(0, audio.pcmStarts)
        assertEquals("video/mp4", vm.ui.value!!.exportedMime)
    }

    private fun editMix(gain: Float, offset: Float, reverb: Float) {
        val lead = vm.ui.value!!.tracks.first { !it.isBacking }
        vm.setTrackGain(lead.id, gain)
        vm.setSyncOffset(offset)
        vm.updateChainSliders(reverb = reverb)
    }

    private fun assertSavedMix(gain: Float, offset: Double, reverb: Float) {
        val document = repo.document!!
        assertEquals(gain, document.tracks.first { it.role == TrackRole.LEAD }.gainDb, 0.001f)
        assertEquals(offset, document.latency.compensationMs, 0.001)
        assertEquals(reverb, document.chain.reverb, 0.001f)
    }

    private class Repository(var document: SessionDocument?) : SessionRepository {
        var nextSaveGate: CompletableDeferred<Unit>? = null
        var activeSaves = 0
        var maxConcurrentSaves = 0
        var cancelledSaves = 0
        override suspend fun save(document: SessionDocument) {
            activeSaves++
            maxConcurrentSaves = maxOf(maxConcurrentSaves, activeSaves)
            val gate = nextSaveGate
            nextSaveGate = null
            try {
                gate?.await()
                this.document = document
            } catch (cancelled: CancellationException) {
                cancelledSaves++
                throw cancelled
            } finally {
                activeSaves--
            }
        }
        override suspend fun load(id: String) = document
        override suspend fun list() = emptyList<SessionSummary>()
        override suspend fun delete(id: String) { document = null }
    }

    private class Renderer : RenderEngine {
        val previews = mutableListOf<SessionDocument>()
        val exports = mutableListOf<Pair<SessionDocument, ExportRequest>>()
        var previewGate: CompletableDeferred<Unit>? = null
        var failExport = false
        override suspend fun preview(document: SessionDocument, maxDurationMs: Long): MixPreview {
            previews += document
            // Deliberately ignore cancellation, as a native render may do.
            withContext(NonCancellable) { previewGate?.await() }
            return MixPreview(FloatArray(10), FloatArray(10))
        }
        override suspend fun export(
            document: SessionDocument, request: ExportRequest, onProgress: (Float) -> Unit,
        ): ExportResult {
            exports += document to request
            if (failExport) error("Disk full")
            val path = when (request.kind) {
                ExportKind.VIDEO, ExportKind.LYRIC_VIDEO -> "exports/video.mp4"
                ExportKind.COMPACT -> "exports/compact.m4a"
                ExportKind.STEMS -> "exports/stems.zip"
                else -> "exports/mix.wav"
            }
            return ExportResult.Written(path, request.clipDurationMs)
        }
    }

    private class Audio : AudioEngine {
        override val state = MutableStateFlow(AudioEngineState())
        override val errors = MutableSharedFlow<AudioEngineError>()
        var loadGate: CompletableDeferred<Unit>? = null
        var pcmStarts = 0
        var dryStarts = 0
        var fileStarts = 0
        override suspend fun arm(request: ArmRequest) = MonitorDecision.ALLOW
        override suspend fun startTake() = TakeControl.TransportUnavailable
        override suspend fun stopTake(): FinishedTake? = null
        override fun disarm() = Unit
        override fun stopPlayback() { state.value = state.value.copy(playingRelativePath = null) }
        override suspend fun playClip(
            sessionId: String, relativePath: String, loop: Boolean, startMs: Long, durationMs: Long,
        ) {
            loadGate?.await()
            fileStarts++
            state.value = state.value.copy(playingRelativePath = relativePath)
        }
        override suspend fun playPcm(
            sessionId: String, left: FloatArray, right: FloatArray,
            sampleRate: Int, loop: Boolean, replace: Boolean,
        ) {
            check(replace) { "Live mix refresh must replace playback, not toggle it off" }
            pcmStarts++
            state.value = state.value.copy(playingRelativePath = "preview-mix")
        }
        override suspend fun playWithBacking(
            sessionId: String, vocalRelativePath: String, vocalStartMs: Long, vocalDurationMs: Long,
            backingRelativePath: String?, backingStartMs: Long, loopBacking: Boolean,
        ) {
            loadGate?.await()
            currentCoroutineContext().ensureActive()
            dryStarts++
            state.value = state.value.copy(playingRelativePath = vocalRelativePath)
        }
    }
}
