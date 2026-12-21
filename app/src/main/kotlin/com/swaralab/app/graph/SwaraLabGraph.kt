package com.swaralab.app.graph

import android.content.Context
import com.swaralab.app.media.PlaybackManager
import com.swaralab.app.work.CoroutineTakeConversion
import com.swaralab.domain.codec.SessionCodec
import com.swaralab.domain.command.SessionReducer
import com.swaralab.domain.identity.UuidIdGenerator
import com.swaralab.domain.layout.AppStorage
import com.swaralab.domain.port.AccountRepository
import com.swaralab.domain.port.Analytics
import com.swaralab.domain.port.AnalyticsEvent
import com.swaralab.domain.port.AudioEngine
import com.swaralab.domain.port.RenderEngine
import com.swaralab.domain.port.SessionRepository
import com.swaralab.domain.time.SystemClock
import com.swaralab.domain.usecase.AddVoicePart
import com.swaralab.domain.usecase.CleanUnusedTakes
import com.swaralab.domain.usecase.CommitRecordedTake
import com.swaralab.domain.usecase.CreateSession
import com.swaralab.domain.usecase.CurrentAccount
import com.swaralab.domain.usecase.DeleteRecordedClip
import com.swaralab.domain.usecase.DeleteSession
import com.swaralab.domain.usecase.ImportBackingTrack
import com.swaralab.domain.usecase.ListSessions
import com.swaralab.domain.usecase.LoadSession
import com.swaralab.domain.usecase.PreferRecordedClip
import com.swaralab.domain.usecase.RegisterAccount
import com.swaralab.domain.usecase.RenameSession
import com.swaralab.domain.usecase.RestoreSession
import com.swaralab.domain.usecase.SaveTake
import com.swaralab.domain.usecase.SessionAutoSave
import com.swaralab.domain.usecase.SignIn
import com.swaralab.domain.usecase.SignOut
import com.swaralab.domain.usecase.SplitRecordedClip
import com.swaralab.domain.usecase.StartSession
import com.swaralab.domain.usecase.TrimRecordedClip
import com.swaralab.domain.usecase.UpdateGear
import com.swaralab.domain.usecase.UpdateLyrics
import com.swaralab.domain.usecase.UpdateMusicalSettings
import com.swaralab.domain.usecase.UpdatePracticeStats
import com.swaralab.domain.usecase.UpdatePublishSettings
import com.swaralab.domain.usecase.UpdateRecordedClip
import com.swaralab.domain.usecase.UpdateTrackChain
import com.swaralab.domain.usecase.UpdateTrackMix
import com.swaralab.domain.usecase.UpdateVocalChain
import com.swaralab.domain.usecase.UpdateVocalPreset
import com.swaralab.domain.usecase.UpdateVocalSyncOffset
import com.swaralab.engine.audio.AndroidAudioEngine
import com.swaralab.engine.render.WavMixRenderEngine
import com.swaralab.session.FileAccountRepository
import com.swaralab.session.FileAnalytics
import com.swaralab.session.FileAppSettings
import com.swaralab.session.FileGymProgress
import com.swaralab.session.FileSessionRepository
import com.swaralab.session.FileTakeCatalog
import com.swaralab.session.SessionInvitePack
import java.io.File

/**
 * Composition root. Heavy media/render/account subgraphs initialize lazily so
 * Application.onCreate() completes in <2 ms before the first Compose frame.
 * The audio callback, once connected, never resolves dependencies on its thread.
 */
class SwaraLabGraph(context: Context) {
    private val appContext = context.applicationContext
    private val filesDir = appContext.filesDir
    private val clock = SystemClock()
    private val ids = UuidIdGenerator()
    private val sessionCodec by lazy { SessionCodec() }
    private val reducer by lazy { SessionReducer(ids, clock) }

    val projectsDir = File(filesDir, AppStorage.PROJECTS)
    val appSettings = FileAppSettings(File(filesDir, AppStorage.SETTINGS))
    val analytics: Analytics = FileAnalytics(File(filesDir, AppStorage.ANALYTICS_LOG)).also {
        it.log(AnalyticsEvent.APP_OPEN)
    }

    val sessions: SessionRepository by lazy { FileSessionRepository(projectsDir, sessionCodec) }
    val takeCatalog by lazy { FileTakeCatalog(projectsDir) }
    val takeConversion by lazy { CoroutineTakeConversion(takeCatalog) }
    val accounts: AccountRepository by lazy { FileAccountRepository(File(filesDir, AppStorage.ACCOUNTS)) }
    val audio: AudioEngine by lazy { AndroidAudioEngine(projectsDir, ids, appContext = appContext) }
    val playback by lazy { PlaybackManager(appContext) }
    private val renderEngine = lazy { WavMixRenderEngine(projectsDir) }
    val render: RenderEngine by renderEngine

    /** Frees rebuildable caches when Android reports memory pressure. */
    fun trimMemory() {
        if (renderEngine.isInitialized()) renderEngine.value.releaseCaches()
    }

    val createSession by lazy { CreateSession(reducer, sessions) }
    val listSessions by lazy { ListSessions(sessions) }
    val startSession by lazy { StartSession(createSession, listSessions) }
    val deleteSession by lazy { DeleteSession(sessions) }
    val loadSession by lazy { LoadSession(sessions) }
    val renameSession by lazy { RenameSession(reducer, sessions) }
    val updateGear by lazy { UpdateGear(reducer, sessions) }
    val updateVocalPreset by lazy { UpdateVocalPreset(reducer, sessions) }
    val updateVocalChain by lazy { UpdateVocalChain(reducer, sessions) }
    val updateTrackMix by lazy { UpdateTrackMix(reducer, sessions) }
    val updateVocalSyncOffset by lazy { UpdateVocalSyncOffset(reducer, sessions) }
    val updateLyrics by lazy { UpdateLyrics(reducer, sessions, ids) }
    val addVoicePart by lazy { AddVoicePart(reducer, sessions) }
    val commitRecordedTake by lazy { CommitRecordedTake(reducer, sessions) }
    val saveTake by lazy { SaveTake(commitRecordedTake, takeCatalog, takeConversion, projectsDir) }
    val deleteRecordedClip by lazy { DeleteRecordedClip(reducer, sessions) }
    val importBackingTrack by lazy { ImportBackingTrack(reducer, sessions) }
    val updatePublish by lazy { UpdatePublishSettings(reducer, sessions) }
    val updateMusical by lazy { UpdateMusicalSettings(reducer, sessions) }
    val trimRecordedClip by lazy { TrimRecordedClip(reducer, sessions) }
    val splitRecordedClip by lazy { SplitRecordedClip(reducer, sessions) }
    val updateRecordedClip by lazy { UpdateRecordedClip(reducer, sessions) }
    val updateTrackChain by lazy { UpdateTrackChain(reducer, sessions) }
    val preferRecordedClip by lazy { PreferRecordedClip(reducer, sessions) }
    val updatePractice by lazy { UpdatePracticeStats(reducer, sessions) }
    val restoreSession by lazy { RestoreSession(sessions) }
    val cleanUnusedTakes by lazy { CleanUnusedTakes(sessions, takeCatalog) }
    val sessionAutoSave by lazy { SessionAutoSave(sessions, appSettings) }
    val gymProgress by lazy { FileGymProgress(File(filesDir, AppStorage.GYM_PROGRESS)) }
    val invitePack by lazy { SessionInvitePack(projectsDir, sessionCodec, ids, clock) }
    val registerAccount by lazy { RegisterAccount(accounts, ids) }
    val signIn by lazy { SignIn(accounts) }
    val signOut by lazy { SignOut(accounts) }
    val currentAccount by lazy { CurrentAccount(accounts) }
}
