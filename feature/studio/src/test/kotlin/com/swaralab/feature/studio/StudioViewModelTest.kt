package com.swaralab.feature.studio

import com.swaralab.domain.command.SessionReducer
import com.swaralab.domain.identity.UuidIdGenerator
import com.swaralab.domain.model.GearRoute
import com.swaralab.domain.model.SessionDocument
import com.swaralab.domain.model.SessionKind
import com.swaralab.domain.model.SingMode
import com.swaralab.domain.model.TrackRole
import com.swaralab.domain.model.VocalPreset
import com.swaralab.domain.policy.MonitorDecision
import com.swaralab.domain.port.ArmRequest
import com.swaralab.domain.port.AudioEngine
import com.swaralab.domain.port.AudioEngineError
import com.swaralab.domain.port.AudioEngineState
import com.swaralab.domain.port.EngineStatus
import com.swaralab.domain.port.ExportRequest
import com.swaralab.domain.port.ExportResult
import com.swaralab.domain.port.FinishedTake
import com.swaralab.domain.port.InstrumentalResult
import com.swaralab.domain.port.MixPreview
import com.swaralab.domain.port.RenderEngine
import com.swaralab.domain.port.SessionRepository
import com.swaralab.domain.port.SessionSummary
import com.swaralab.domain.port.TakeControl
import com.swaralab.domain.port.TakeConversion
import com.swaralab.domain.time.SystemClock
import com.swaralab.domain.usecase.AddVoicePart
import com.swaralab.domain.usecase.CommitRecordedTake
import com.swaralab.domain.usecase.DeleteRecordedClip
import com.swaralab.domain.usecase.ImportBackingTrack
import com.swaralab.domain.usecase.LoadSession
import com.swaralab.domain.usecase.PreferRecordedClip
import com.swaralab.domain.usecase.RenameSession
import com.swaralab.domain.usecase.RestoreSession
import com.swaralab.domain.usecase.SaveTake
import com.swaralab.domain.usecase.SplitRecordedClip
import com.swaralab.domain.usecase.TrimRecordedClip
import com.swaralab.domain.usecase.UpdateGear
import com.swaralab.domain.usecase.UpdateLyrics
import com.swaralab.domain.usecase.UpdateMusicalSettings
import com.swaralab.domain.usecase.UpdatePracticeStats
import com.swaralab.domain.usecase.UpdatePublishSettings
import com.swaralab.domain.usecase.UpdateRecordedClip
import com.swaralab.domain.usecase.UpdateTrackChain
import com.swaralab.domain.usecase.UpdateTrackMix
import com.swaralab.domain.usecase.UpdateVocalPreset
import com.swaralab.domain.usecase.UpdateVocalSyncOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class StudioViewModelTest {
    private lateinit var projectsDir: File
    private lateinit var repo: InMemorySessionRepository
    private lateinit var reducer: SessionReducer
    private lateinit var session: SessionDocument
    private lateinit var audio: FakeAudioEngine
    private lateinit var render: FakeRenderEngine

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        runBlocking {
            projectsDir = Files.createTempDirectory("swaralab-studio-vm-test").toFile()
            reducer = SessionReducer(UuidIdGenerator(), SystemClock())
            repo = InMemorySessionRepository()
            session = reducer.create(SessionKind.SONG, "Test Booth Song")
            repo.save(session)
            audio = FakeAudioEngine()
            render = FakeRenderEngine()
        }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        if (::projectsDir.isInitialized) {
            projectsDir.deleteRecursively()
        }
    }

    @Test
    fun renameLyricsLayersAndUndoUpdateSessionState() {
        runBlocking {
            val vm = createViewModel()
            val initial = awaitUi(vm) { it != null }!!
            assertEquals("Test Booth Song", initial.title)

            vm.rename("Raga Yaman Live")
            val renamed = awaitUi(vm) { it?.title == "Raga Yaman Live" }!!
            assertEquals("Raga Yaman Live", renamed.title)

            vm.saveLyrics("[00:02.00] First line\n[00:06.50] Second line")
            val withLyrics = awaitUi(vm) { it?.lines?.size == 2 }!!
            assertEquals(2_000L, withLyrics.lines[0].startMs)
            assertEquals(6_500L, withLyrics.lines[1].startMs)

            vm.seekToLyricLine(1)
            val sought = awaitUi(vm) { it?.activeLine == 1 }!!
            assertEquals(6_500L, sought.punchStartMs)

            vm.addLayer(TrackRole.HARMONY)
            val withHarmony = awaitUi(vm) { it?.parts?.size == 2 }!!
            assertEquals("Harmony", withHarmony.parts.last().label)
            assertTrue(vm.canUndo.value)

            vm.undoEdit()
            val undone = awaitUi(vm) { it?.parts?.size == 1 }!!
            assertEquals(1, undone.parts.size)
            assertTrue(vm.canRedo.value)

            vm.redoEdit()
            val redone = awaitUi(vm) { it?.parts?.size == 2 }!!
            assertEquals(2, redone.parts.size)
            projectsDir.deleteRecursively()
        }
    }

    @Test
    fun prepareSingModeDuetEnsuresTwoPartsAndSelectsSecond() {
        runBlocking {
            val vm = createViewModel()
            awaitUi(vm) { it != null }
            var readyCalled = false
            vm.prepareSingMode(
                mode = SingMode.DUET,
                onNeedSongFromPhone = {},
                onReadyToRecord = { readyCalled = true },
            )
            val duetUi = awaitUi(vm) {
                val p = it?.parts.orEmpty()
                p.size >= 2 && it?.selectedPartId == p[1].id
            }!!
            assertTrue(readyCalled)
            assertEquals(duetUi.parts[1].id, duetUi.selectedPartId)
            projectsDir.deleteRecursively()
        }
    }

    private fun createViewModel(conversion: TakeConversion? = null): StudioViewModel {
        return StudioViewModel(
            sessionId = session.id,
            projectsDir = projectsDir,
            loadSession = LoadSession(repo),
            renameSession = RenameSession(reducer, repo),
            updateGear = UpdateGear(reducer, repo),
            updateVocalPreset = UpdateVocalPreset(reducer, repo),
            updateLyrics = UpdateLyrics(reducer, repo, UuidIdGenerator()),
            addVoicePart = AddVoicePart(reducer, repo),
            commitRecordedTake = CommitRecordedTake(reducer, repo),
            saveTake = SaveTake(CommitRecordedTake(reducer, repo), conversion = conversion, projectsRoot = projectsDir),
            deleteRecordedClip = DeleteRecordedClip(reducer, repo),
            importBackingTrack = ImportBackingTrack(reducer, repo),
            updatePublish = UpdatePublishSettings(reducer, repo),
            updateMusical = UpdateMusicalSettings(reducer, repo),
            updateVocalSyncOffset = UpdateVocalSyncOffset(reducer, repo),
            trimRecordedClip = TrimRecordedClip(reducer, repo),
            splitRecordedClip = SplitRecordedClip(reducer, repo),
            updateRecordedClip = UpdateRecordedClip(reducer, repo),
            updateTrackChain = UpdateTrackChain(reducer, repo),
            updateTrackMix = UpdateTrackMix(reducer, repo),
            preferRecordedClip = PreferRecordedClip(reducer, repo),
            updatePractice = UpdatePracticeStats(reducer, repo),
            restoreSession = RestoreSession(repo),
            audio = audio,
            render = render,
        )
    }

    private fun createViewModelWithRoute(route: GearRoute): StudioViewModel {
        return StudioViewModel(
            sessionId = session.id,
            projectsDir = projectsDir,
            loadSession = LoadSession(repo),
            renameSession = RenameSession(reducer, repo),
            updateGear = UpdateGear(reducer, repo),
            updateVocalPreset = UpdateVocalPreset(reducer, repo),
            updateLyrics = UpdateLyrics(reducer, repo, UuidIdGenerator()),
            addVoicePart = AddVoicePart(reducer, repo),
            commitRecordedTake = CommitRecordedTake(reducer, repo),
            deleteRecordedClip = DeleteRecordedClip(reducer, repo),
            importBackingTrack = ImportBackingTrack(reducer, repo),
            updatePublish = UpdatePublishSettings(reducer, repo),
            updateMusical = UpdateMusicalSettings(reducer, repo),
            updateVocalSyncOffset = UpdateVocalSyncOffset(reducer, repo),
            trimRecordedClip = TrimRecordedClip(reducer, repo),
            splitRecordedClip = SplitRecordedClip(reducer, repo),
            updateRecordedClip = UpdateRecordedClip(reducer, repo),
            updateTrackChain = UpdateTrackChain(reducer, repo),
            updateTrackMix = UpdateTrackMix(reducer, repo),
            preferRecordedClip = PreferRecordedClip(reducer, repo),
            updatePractice = UpdatePracticeStats(reducer, repo),
            restoreSession = RestoreSession(repo),
            audio = audio,
            render = render,
            detectRoute = { route },
        )
    }

    @Test
    fun connectedWirelessHeadphonesAreDetectedInsteadOfSpeakerBlock() {
        runBlocking {
            val vm = createViewModelWithRoute(GearRoute.BLUETOOTH)
            val detected = awaitUi(vm) { it != null }!!
            assertEquals("Bluetooth headphones should be detected, not assumed speaker", GearRoute.BLUETOOTH, detected.route)

            vm.recheckAudioRoute()
            val afterRecheck = awaitUi(vm) { it?.route == GearRoute.BLUETOOTH }!!
            assertEquals(GearRoute.BLUETOOTH, afterRecheck.route)
            projectsDir.deleteRecursively()
        }
    }

    @Test
    fun recheckAudioRouteFollowsUnpluggedHeadphonesLive() {
        runBlocking {
            var connected = GearRoute.WIRED
            val vm = StudioViewModel(
                sessionId = session.id,
                projectsDir = projectsDir,
                loadSession = LoadSession(repo),
                renameSession = RenameSession(reducer, repo),
                updateGear = UpdateGear(reducer, repo),
                updateVocalPreset = UpdateVocalPreset(reducer, repo),
                updateLyrics = UpdateLyrics(reducer, repo, UuidIdGenerator()),
                addVoicePart = AddVoicePart(reducer, repo),
                commitRecordedTake = CommitRecordedTake(reducer, repo),
                deleteRecordedClip = DeleteRecordedClip(reducer, repo),
                importBackingTrack = ImportBackingTrack(reducer, repo),
                updatePublish = UpdatePublishSettings(reducer, repo),
                updateMusical = UpdateMusicalSettings(reducer, repo),
                updateVocalSyncOffset = UpdateVocalSyncOffset(reducer, repo),
                trimRecordedClip = TrimRecordedClip(reducer, repo),
                splitRecordedClip = SplitRecordedClip(reducer, repo),
                updateRecordedClip = UpdateRecordedClip(reducer, repo),
                updateTrackChain = UpdateTrackChain(reducer, repo),
                updateTrackMix = UpdateTrackMix(reducer, repo),
                preferRecordedClip = PreferRecordedClip(reducer, repo),
                updatePractice = UpdatePracticeStats(reducer, repo),
                restoreSession = RestoreSession(repo),
                audio = audio,
                render = render,
                detectRoute = { connected },
            )
            awaitUi(vm) { it != null }
            connected = GearRoute.SPEAKER
            vm.recheckAudioRoute()
            val unplugged = awaitUi(vm) { it?.route == GearRoute.SPEAKER }!!
            assertEquals(GearRoute.SPEAKER, unplugged.route)
            projectsDir.deleteRecursively()
        }
    }

    @Test
    fun retakeSavesOriginalThroughKeepPathBeforeRecoverAndRearmsAtLine() = runBlocking {
        val converted = mutableListOf<String>()
        val vm = createViewModel(object : TakeConversion {
            override fun enqueueDryAac(sessionId: String, takeId: String, wavAbsolutePath: String, aacAbsolutePath: String) {
                converted += takeId
            }
        })
        awaitUi(vm) { it != null }
        val pending = recordForReview(vm)
        audio.onRecover = {
            assertEquals(listOf(pending.finished.takeId), converted)
            assertNull(vm.pendingKeep.value)
        }
        vm.retakeLine(600L, 1200L)
        val ready = awaitUi(vm) { it?.punchStartMs == 600L && vm.pendingKeep.value == null }!!
        assertEquals(1200L, ready.punchEndMs)
        assertEquals(600L, audio.state.value.positionMs)
        assertEquals(600L, audio.lastArm?.punchStartMs)
        assertEquals(1200L, audio.lastArm?.punchEndMs)
        val original = repo.load(session.id)!!.tracks.flatMap { it.clips }.single()
        assertEquals(pending.finished.relativePath, original.sourceRelativePath)
        assertEquals(2400L, original.durationMs)
        assertTrue(original.active)
        assertEquals(1, audio.recoverCount)
    }

    @Test
    fun retakeAddsOriginalPunchOffsetOnceAndClipsToRecordedDuration() = runBlocking {
        val vm = createViewModel()
        awaitUi(vm) { it != null }
        vm.seekReady(5000L)
        recordForReview(vm)
        // Even if transport moved during review, the pending take owns its timeline offset.
        vm.seekReady(9000L)
        vm.retakeLine(300L, 9000L)
        val ready = awaitUi(vm) { it?.punchStartMs == 5300L && vm.pendingKeep.value == null }!!
        assertEquals(7400L, ready.punchEndMs)
        assertEquals(5300L, audio.state.value.positionMs)
        assertEquals(5300L, audio.lastArm?.punchStartMs)
        assertEquals(5000L, repo.load(session.id)!!.tracks.flatMap { it.clips }.single().timelineStartMs)
    }

    @Test
    fun savedReplacementPreservesOriginalHeadAndTail() = runBlocking {
        val vm = createViewModel()
        awaitUi(vm) { it != null }
        val original = recordForReview(vm)
        vm.retakeLine(600L, 1200L)
        awaitUi(vm) { it?.punchStartMs == 600L && vm.pendingKeep.value == null }
        audio.nextTake = FinishedTake("media/takes/replacement.wav", 600L, 0.42f, takeId = "replacement")
        recordForReview(vm)
        vm.keepPendingTake()
        awaitUi(vm) { vm.pendingKeep.value == null && it?.takes?.size == 4 }
        val active = repo.load(session.id)!!.tracks.flatMap { it.clips }.filter { it.active }.sortedBy { it.timelineStartMs }
        assertEquals(listOf(0L, 600L, 1200L), active.map { it.timelineStartMs })
        assertEquals(listOf(600L, 600L, 1200L), active.map { it.durationMs })
        assertEquals(listOf(original.finished.relativePath, audio.nextTake.relativePath, original.finished.relativePath), active.map { it.sourceRelativePath })
        assertEquals(1200L, active.last().sourceInMs)
    }

    @Test
    fun firstLineReplacementPreservesTailAndRepeatedRetakePreservesEarlierAudio() = runBlocking {
        val vm = createViewModel()
        awaitUi(vm) { it != null }
        val original = recordForReview(vm)
        vm.retakeLine(0L, 600L)
        awaitUi(vm) { vm.pendingKeep.value == null && it?.punchEndMs == 600L }
        audio.nextTake = FinishedTake("media/takes/first.wav", 900L, 0.42f, takeId = "first")
        val first = recordForReview(vm)
        // Auto-stop overshoot is retained in the source, not used as a replacement window.
        vm.retakeLine(700L, 900L)
        assertSame(first, vm.pendingKeep.value)
        vm.retakeLine(200L, 900L)
        awaitUi(vm) { vm.pendingKeep.value == null && it?.punchStartMs == 200L }
        assertEquals(600L, vm.ui.value!!.punchEndMs)
        audio.nextTake = FinishedTake("media/takes/second.wav", 400L, 0.42f, takeId = "second")
        recordForReview(vm)
        vm.keepPendingTake()
        awaitUi(vm) { vm.pendingKeep.value == null && it?.punchEndMs == 0L }
        val audible = repo.load(session.id)!!.tracks.flatMap { it.clips }
            .filter { it.active && it.preferred }.sortedBy { it.timelineStartMs }
        assertEquals(listOf(0L, 200L, 600L), audible.map { it.timelineStartMs })
        assertEquals(listOf(200L, 400L, 1800L), audible.map { it.durationMs })
        assertEquals(listOf("media/takes/first.wav", "media/takes/second.wav", original.finished.relativePath), audible.map { it.sourceRelativePath })
        assertEquals(600L, audible.last().sourceInMs)
    }

    @Test
    fun failedConversionDuringRetakeCanRetryWithoutDuplicatingOriginalClip() = runBlocking {
        var fail = true
        val vm = createViewModel(object : TakeConversion {
            override fun enqueueDryAac(sessionId: String, takeId: String, wavAbsolutePath: String, aacAbsolutePath: String) {
                if (fail) throw java.io.IOException("Injected enqueue failure")
            }
        })
        awaitUi(vm) { it != null }
        val pending = recordForReview(vm)
        vm.retakeLine(600L, 1200L)
        assertSame(pending, vm.pendingKeep.value)
        assertEquals(1, repo.load(session.id)!!.tracks.flatMap { it.clips }.size)
        assertEquals(0, audio.recoverCount)
        fail = false
        vm.retakeLine(600L, 1200L)
        awaitUi(vm) { vm.pendingKeep.value == null && it?.punchStartMs == 600L }
        assertEquals(1, repo.load(session.id)!!.tracks.flatMap { it.clips }.size)
        assertEquals(1, audio.recoverCount)
    }

    @Test
    fun rejectedSaveLeavesOriginalPendingAndDoesNotRecover() = runBlocking {
        val vm = createViewModel()
        awaitUi(vm) { it != null }
        val pending = recordForReview(vm)
        repo.delete(session.id)
        vm.retakeLine(600L, 1200L)
        assertSame(pending, vm.pendingKeep.value)
        assertEquals(0, audio.recoverCount)
        assertTrue(vm.ui.value!!.stageNote!!.contains("Could not save"))
    }

    @Test
    fun failedSaveCanBeRetriedWithoutDiscardingReview() = runBlocking {
        val vm = createViewModel()
        awaitUi(vm) { it != null }
        val pending = recordForReview(vm)
        repo.failSaves = true
        vm.retakeLine(600L, 1200L)
        assertSame(pending, vm.pendingKeep.value)
        assertEquals(0, audio.recoverCount)
        repo.failSaves = false
        vm.retakeLine(600L, 1200L)
        awaitUi(vm) { vm.pendingKeep.value == null && it?.punchStartMs == 600L }
        assertEquals(1, repo.load(session.id)!!.tracks.flatMap { it.clips }.size)
    }

    @Test
    fun invalidOrRepeatedRetakeDoesNotLoseOrResaveOriginal() = runBlocking {
        val vm = createViewModel()
        awaitUi(vm) { it != null }
        val pending = recordForReview(vm)
        vm.retakeLine(3000L, 4000L)
        assertSame(pending, vm.pendingKeep.value)
        assertEquals(0, audio.recoverCount)
        vm.retakeLine(0L, 600L)
        awaitUi(vm) { vm.pendingKeep.value == null && it?.punchEndMs == 600L }
        vm.retakeLine(0L, 600L)
        assertEquals(1, audio.recoverCount)
        assertEquals(1, repo.load(session.id)!!.tracks.flatMap { it.clips }.size)
    }

    @Test
    fun repeatedRetakeAndDiscardCannotRaceAnInFlightSave() = runBlocking {
        val vm = createViewModel()
        awaitUi(vm) { it != null }
        val pending = recordForReview(vm)
        val gate = CompletableDeferred<Unit>()
        repo.saveGate = gate
        vm.retakeLine(600L, 1200L)
        vm.retakeLine(1200L, 1800L)
        vm.discardPendingTake()
        vm.retryPendingTake()
        assertSame(pending, vm.pendingKeep.value)
        assertEquals(0, audio.recoverCount)
        gate.complete(Unit)
        awaitUi(vm) { vm.pendingKeep.value == null && it?.punchStartMs == 600L }
        assertEquals(1, audio.recoverCount)
        assertEquals(1, repo.load(session.id)!!.tracks.flatMap { it.clips }.size)
    }

    @Test
    fun notificationStopFinishesALiveTakeButNeverStartsOne() = runBlocking {
        val vm = createViewModel()
        awaitUi(vm) { it != null }
        vm.stopLiveTake()
        kotlinx.coroutines.delay(200L)
        assertEquals(EngineStatus.ARMED, audio.state.value.status)
        assertEquals(null, vm.pendingKeep.value)

        vm.toggleRecording()
        withTimeout(3_000L) {
            while (audio.state.value.status != EngineStatus.RECORDING) kotlinx.coroutines.delay(20L)
        }
        vm.stopLiveTake()
        withTimeout(3_000L) {
            while (vm.pendingKeep.value == null) kotlinx.coroutines.delay(20L)
        }
        assertEquals(EngineStatus.ARMED, audio.state.value.status)
    }

    private suspend fun recordForReview(vm: StudioViewModel): PendingKeepTake {
        vm.toggleRecording()
        withTimeout(3_000L) {
            while (audio.state.value.status != EngineStatus.RECORDING) kotlinx.coroutines.delay(20L)
        }
        vm.toggleRecording()
        return withTimeout(3_000L) {
            while (vm.pendingKeep.value == null || vm.pendingKeep.value!!.analyzing) kotlinx.coroutines.delay(20L)
            vm.pendingKeep.value!!
        }
    }

    private suspend fun awaitUi(vm: StudioViewModel, predicate: (StudioUi?) -> Boolean): StudioUi? {
        return withTimeout(3_000L) {
            while (!predicate(vm.ui.value)) {
                kotlinx.coroutines.delay(20L)
            }
            vm.ui.value
        }
    }

    private class InMemorySessionRepository : SessionRepository {
        private val map = LinkedHashMap<String, SessionDocument>()
        var failSaves = false
        var saveGate: CompletableDeferred<Unit>? = null
        override suspend fun save(document: SessionDocument) {
            check(!failSaves) { "Injected save failure" }
            saveGate?.await()
            map[document.id] = document
        }

        override suspend fun load(id: String): SessionDocument? = map[id]

        override suspend fun list(): List<SessionSummary> = map.values.map {
            SessionSummary(
                id = it.id,
                title = it.title,
                kind = it.kind,
                updatedAtEpochMs = it.updatedAtEpochMs,
                takeCount = it.tracks.filter { t -> t.role != TrackRole.BACKING }.sumOf { t -> t.clips.size },
                hasBacking = it.tracks.any { t -> t.role == TrackRole.BACKING && t.clips.isNotEmpty() },
            )
        }

        override suspend fun delete(id: String) {
            map.remove(id)
        }
    }

    private class FakeAudioEngine : AudioEngine {
        private val states = MutableStateFlow(AudioEngineState(status = EngineStatus.ARMED, output = GearRoute.WIRED))
        private val errs = MutableSharedFlow<AudioEngineError>(extraBufferCapacity = 4)
        override val state: StateFlow<AudioEngineState> = states.asStateFlow()
        override val errors: SharedFlow<AudioEngineError> = errs.asSharedFlow()
        var nextTake = FinishedTake(relativePath = "media/takes/take-1.wav", durationMs = 2_400L, peak = 0.42f, takeId = "take-1")
        var lastArm: ArmRequest? = null
        var recoverCount = 0
        var onRecover: (() -> Unit)? = null

        override suspend fun arm(request: ArmRequest): MonitorDecision {
            lastArm = request
            states.value = states.value.copy(
                status = EngineStatus.ARMED,
                sessionId = request.sessionId,
                output = request.output,
                decision = MonitorDecision.ALLOW,
            )
            return MonitorDecision.ALLOW
        }

        override suspend fun startTake(): TakeControl {
            states.value = states.value.copy(status = EngineStatus.RECORDING, liveTakeId = "take-1")
            return TakeControl.Started("take-1")
        }

        override suspend fun stopTake(): FinishedTake? {
            states.value = states.value.copy(status = EngineStatus.ARMED, liveTakeId = null)
            return nextTake
        }

        override fun recover() {
            recoverCount += 1
            onRecover?.invoke()
            disarm() // Real recover may reset the transport to zero.
        }

        override fun seekTake(positionMs: Long) {
            states.value = states.value.copy(positionMs = positionMs)
        }

        override fun disarm() {
            states.value = AudioEngineState()
        }
    }

    private class FakeRenderEngine : RenderEngine {
        override suspend fun export(
            document: SessionDocument,
            request: ExportRequest,
            onProgress: (Float) -> Unit,
        ): ExportResult = ExportResult.Written("exports/mix.wav", 2_400L)

        override suspend fun preview(document: SessionDocument, maxDurationMs: Long): MixPreview =
            MixPreview(FloatArray(480), FloatArray(480), 48_000)

        override suspend fun writeMonitorBed(document: SessionDocument, destination: File): Boolean = true

        override suspend fun writeInstrumental(source: File, destination: File): InstrumentalResult =
            InstrumentalResult.Written(durationMs = 2_400L, mostlyMono = false)

        override suspend fun encodeCompanionAac(wav: File, destination: File): Boolean = true
    }
}
