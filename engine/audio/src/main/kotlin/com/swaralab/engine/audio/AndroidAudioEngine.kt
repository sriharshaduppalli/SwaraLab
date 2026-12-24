package com.swaralab.engine.audio

import com.swaralab.domain.config.AudioSpec
import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.PlaybackParams
import android.media.audiofx.AcousticEchoCanceler
import android.os.Build
import com.swaralab.domain.model.GearRoute
import com.swaralab.domain.model.VocalChain
import com.swaralab.domain.model.VocalPreset
import com.swaralab.domain.audio.LiveCaptureCleaner
import com.swaralab.domain.audio.LiveMonitorChain
import com.swaralab.domain.audio.LiveMonitorEffect
import com.swaralab.domain.audio.LoopPlayback
import com.swaralab.domain.audio.LoopRegion
import com.swaralab.domain.audio.PunchWindow
import com.swaralab.domain.audio.MusicalKeys
import com.swaralab.domain.audio.PcmWarp
import com.swaralab.domain.audio.TrackProcessingConfig
import com.swaralab.domain.audio.VocalMetrics
import com.swaralab.domain.audio.VocalSignalAnalyzer
import com.swaralab.domain.identity.IdGenerator
import com.swaralab.domain.identity.UuidIdGenerator
import com.swaralab.domain.layout.SessionLayout
import com.swaralab.domain.policy.MonitorDecision
import com.swaralab.domain.policy.MonitorPolicy
import com.swaralab.domain.policy.MonitorPurpose
import com.swaralab.domain.port.ArmRequest
import com.swaralab.domain.port.AudioEngine
import com.swaralab.domain.port.AudioEngineError
import com.swaralab.domain.port.AudioEngineState
import com.swaralab.domain.port.EngineStatus
import com.swaralab.domain.port.FinishedTake
import com.swaralab.domain.port.TakeControl
import com.swaralab.domain.port.isLive
import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin

/**
 * Live Android microphone capture and take playback.
 * Writes 16-bit mono PCM WAV into the session's `media/takes/{takeId}.wav` folder
 * and streams real-time vocal pitch, note, Swara, and 3-band EQ metrics.
 */
class AndroidAudioEngine(
    private val projectsRoot: File,
    private val ids: IdGenerator = UuidIdGenerator(),
    private val allowEmulatorTestTone: Boolean = false,
    private val appContext: Context? = null,
) : AudioEngine {
    private val trackProcessor = FfmpegTrackProcessor()
    private val pitchPipeline = PitchAnalysisPipeline()
    @Volatile
    private var activeLoop: LoopRegion? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val states = MutableStateFlow(AudioEngineState(transportConnected = true))
    private val errorEvents = MutableSharedFlow<AudioEngineError>(extraBufferCapacity = 8)
    private val transport = Mutex()
    private val playback = PlaybackRequests(::releasePlayback)
    override val state: StateFlow<AudioEngineState> = states.asStateFlow()
    override val errors: SharedFlow<AudioEngineError> = errorEvents.asSharedFlow()

    @Volatile
    private var recordingJob: Job? = null

    @Volatile
    private var playbackMeterJob: Job? = null
    private var playbackTickJob: Job? = null
    private var backingSyncJob: Job? = null

    @Volatile
    private var activeTake: ActiveRecording? = null

    @Volatile
    private var mediaPlayer: MediaPlayer? = null

    @Volatile
    private var backingPlayer: MediaPlayer? = null

    @Volatile
    private var playbackStopJob: Job? = null

    @Volatile
    private var pcmTrack: AudioTrack? = null

    @Volatile
    private var pcmPlayJob: Job? = null

    @Volatile
    private var armedRequest: ArmRequest? = null

    @Volatile
    private var liveChain = LiveMonitorChain()

    @Volatile
    private var capturePaused = false

    @Volatile
    private var pauseStartedMs = 0L

    @Volatile
    private var pauseAccumMs = 0L

    @Volatile
    private var countInJob: Job? = null

    @Volatile
    private var clickTrack: AudioTrack? = null

    @Volatile
    private var monitorTrack: AudioTrack? = null

    @Volatile
    private var echoCanceler: AcousticEchoCanceler? = null

    @Volatile
    private var draftModePath: String? = null

    /** Voice monitor silenced because headphones left mid-take; the dry take keeps recording. */
    @Volatile
    private var monitorMuted = false

    // ---- Audio focus: notifications and other apps kept pausing playback mid-song ----
    private val audioManager: AudioManager? =
        appContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var focusHeld = false
    private var pausedForFocusLoss = false
    private var focusRequest: AudioFocusRequest? = null
    private var playbackVolume = 1f

    private fun gainFocus(playbackRequest: PlaybackRequests.Request): Boolean {
        val manager = audioManager ?: return true
        if (focusHeld) return true
        // Android may already have queued a callback when focus is abandoned.
        // Bind it to this generation so it cannot pause/restart its replacement.
        val listener = AudioManager.OnAudioFocusChangeListener { change ->
            playback.ifCurrent(playbackRequest) {
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS -> playback.stop(playbackRequest)
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> pauseForFocusLoss()
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> setPlaybackVolume(0.3f)
                    AudioManager.AUDIOFOCUS_GAIN -> {
                        setPlaybackVolume(1f)
                        resumeFromFocusLoss()
                    }
                }
            }
        }
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setOnAudioFocusChangeListener(listener)
            .build()
        focusRequest = request
        focusHeld = manager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        return focusHeld
    }

    private fun abandonFocus() {
        val manager = audioManager
        if (manager != null) runCatching {
            focusRequest?.let { manager.abandonAudioFocusRequest(it) }
        }
        focusRequest = null
        focusHeld = false
        pausedForFocusLoss = false
    }

    private fun pauseForFocusLoss() {
        pausedForFocusLoss = true
        runCatching { if (mediaPlayer?.isPlaying == true) mediaPlayer?.pause() }
        runCatching { if (backingPlayer?.isPlaying == true) backingPlayer?.pause() }
        runCatching { pcmTrack?.pause() }
    }

    private fun resumeFromFocusLoss() {
        if (!pausedForFocusLoss || !playback.canResume()) return
        pausedForFocusLoss = false
        runCatching { backingPlayer?.takeIf { !it.isPlaying }?.start() }
        runCatching { mediaPlayer?.takeIf { !it.isPlaying }?.start() }
        runCatching { pcmTrack?.takeIf { it.playState == AudioTrack.PLAYSTATE_PAUSED }?.play() }
    }

    private fun setPlaybackVolume(volume: Float) {
        playbackVolume = volume
        runCatching { mediaPlayer?.setVolume(volume, volume) }
        runCatching { backingPlayer?.setVolume(volume, volume) }
        runCatching { pcmTrack?.setVolume(volume) }
    }

    private data class ActiveRecording(
        val sessionId: String,
        val takeId: String,
        val relativePath: String,
        val wavFile: File,
        val sampleRate: Int,
        var startedAtMs: Long,
        val appendExisting: Boolean = false,
        @Volatile var maxPeak: Float = 0f,
        @Volatile var totalAudioBytes: Long = 0L,
    )

    override suspend fun arm(request: ArmRequest): MonitorDecision {
        armedRequest = request
        liveChain = liveChain.copy(
            voiceGain = request.voiceGain.coerceIn(0f, 2f),
            trackGain = request.trackGain.coerceIn(0f, 2f),
            reverb = request.monitorReverb.coerceIn(0f, 1f),
            delay = request.monitorDelay.coerceIn(0f, 1f),
        )
        val decision = if (request.backingRelativePath != null) {
            MonitorPolicy.evaluate(request.output, MonitorPurpose.RECORD)
        } else {
            val policy = MonitorPolicy.evaluate(request.output, MonitorPurpose.RECORD)
            if (policy == MonitorDecision.BLOCK) MonitorDecision.WARN else policy
        }
        if (states.value.status != EngineStatus.RECORDING) {
            states.update {
                it.copy(
                    status = if (decision == MonitorDecision.BLOCK) EngineStatus.BLOCKED else EngineStatus.ARMED,
                    sessionId = request.sessionId,
                    output = request.output,
                    decision = decision,
                    transportConnected = true,
                    positionMs = request.punchStartMs,
                    voiceGain = liveChain.voiceGain,
                    trackGain = liveChain.trackGain,
                )
            }
        }
        return decision
    }

    @SuppressLint("MissingPermission")
    override suspend fun startTake(): TakeControl = withContext(Dispatchers.IO) {
        transport.withLock {
        val current = states.value
        if (current.status.isLive() || recordingJob?.isActive == true) {
            val runningId = activeTake?.takeId ?: return@withLock TakeControl.Started("counting")
            return@withLock TakeControl.Started(runningId)
        }
        stopPlayback()
        countInJob?.cancel()
        val sessionId = current.sessionId ?: return@withLock TakeControl.TransportUnavailable
        val decision = current.decision ?: MonitorDecision.ALLOW
        if (decision == MonitorDecision.BLOCK) {
            return@withLock TakeControl.Refused(decision)
        }
        val request = armedRequest
        val takeId = ids.newId()
        val relativePath = SessionLayout.draftWav()
        val wavFile = File(File(projectsRoot, sessionId), relativePath)
        wavFile.parentFile?.mkdirs()
        val sampleRate = AudioSpec.SAMPLE_RATE_HZ
        val recover = draftModePath != null
        val append = recover && wavFile.isFile && wavFile.length() > 44L
        val active = ActiveRecording(
            sessionId = sessionId,
            takeId = takeId,
            relativePath = relativePath,
            wavFile = wavFile,
            sampleRate = sampleRate,
            startedAtMs = System.currentTimeMillis(),
            appendExisting = append,
            totalAudioBytes = if (append) (wavFile.length() - 44L).coerceAtLeast(0L) else 0L,
        )
        activeTake = active
        capturePaused = false
        pauseStartedMs = 0L
        pauseAccumMs = 0L

        val countInBeats = if (request?.countInEnabled == true) 4 else 0
        val tempoBpm = (request?.tempoBpm ?: 80.0).coerceIn(40.0, 200.0)
        val beatMs = ((60_000.0 / tempoBpm).toLong()).coerceIn(280L, 1_500L)
        if (countInBeats > 0) {
            states.update {
                it.copy(
                    status = EngineStatus.COUNTING,
                    countInBeat = countInBeats,
                    peak = 0f,
                    elapsedMs = 0L,
                    playingRelativePath = null,
                    metrics = VocalMetrics(),
                    liveTakeId = takeId,
                    captureFailed = false,
                    maxPeak = 0f,
                )
            }
            countInJob = scope.launch {
                val file = backingFileFor(request, sessionId)
                val bedJob = async { loadBackingBed(request, sessionId, sampleRate) }
                val playerJob = async {
                    val streamFile = file ?: return@async null
                    if (!shouldStreamBacking(streamFile, request)) return@async null
                    prepareStreamingPlayer(streamFile, request)
                }
                for (beat in countInBeats downTo 1) {
                    if (!isActive) {
                        playerJob.await()?.let { runCatching { it.release() } }
                        return@launch
                    }
                    states.update { state ->
                        state.copy(
                            status = EngineStatus.COUNTING,
                            countInBeat = beat,
                            positionMs = request?.punchStartMs ?: 0L,
                        )
                    }
                    playClick(sampleRate, accent = beat == countInBeats)
                    delay(beatMs)
                }
                // A streaming click track left playing with nothing to write
                // underruns for the rest of the take and breaks the song.
                if (request?.metronomeEnabled != true) pauseClickTrack()
                if (isActive) {
                    val opened = runCatching { openCapture(sampleRate, request) }.getOrElse { err ->
                        emitError(mapOpenError(err))
                        null
                    }
                    val bed = bedJob.await()
                    val prepared = playerJob.await()
                    if (opened != null) {
                        beginCapture(opened, active, request, bed, prepared)
                    } else {
                        runCatching { prepared?.release() }
                        activeTake = null
                        emitError(AudioEngineError.DeviceBusy)
                        states.update {
                            it.copy(
                                status = EngineStatus.ARMED,
                                countInBeat = 0,
                                liveTakeId = null,
                                captureFailed = true,
                                lastError = AudioEngineError.DeviceBusy,
                            )
                        }
                    }
                } else {
                    playerJob.await()?.let { runCatching { it.release() } }
                }
            }
            return@withLock TakeControl.Started(takeId)
        }

        // Bed decode / MediaPlayer prepare run while the mic opens so Sing
        // starts with music already buffered — no late-join hitch.
        val file = backingFileFor(request, sessionId)
        val bedJob = async { loadBackingBed(request, sessionId, sampleRate) }
        val playerJob = async {
            val streamFile = file ?: return@async null
            if (!shouldStreamBacking(streamFile, request)) return@async null
            prepareStreamingPlayer(streamFile, request)
        }
        val capture = runCatching { openCapture(sampleRate, request) }.getOrElse { err ->
            emitError(mapOpenError(err))
            null
        }
        if (capture == null) {
            bedJob.cancel()
            val prepared = runCatching { playerJob.await() }.getOrNull()
            runCatching { prepared?.release() }
            activeTake = null
            emitError(AudioEngineError.DeviceBusy)
            return@withLock TakeControl.TransportUnavailable
        }
        beginCapture(capture, active, request, bedJob.await(), playerJob.await())
        TakeControl.Started(takeId)
        }
    }

    override fun pauseTake() {
        if (states.value.status != EngineStatus.RECORDING) return
        capturePaused = true
        pauseStartedMs = System.currentTimeMillis()
        OboeMic.setPaused(true)
        runCatching { mediaPlayer?.pause() }
        states.update { it.copy(status = EngineStatus.PAUSED) }
    }

    override fun resumeTake() {
        if (states.value.status != EngineStatus.PAUSED) return
        if (pauseStartedMs > 0L) {
            pauseAccumMs += System.currentTimeMillis() - pauseStartedMs
            pauseStartedMs = 0L
        }
        capturePaused = false
        OboeMic.setPaused(false)
        runCatching { mediaPlayer?.start() }
        states.update { it.copy(status = EngineStatus.RECORDING) }
    }

    override fun recover() {
        OboeMic.stop()
        capturePaused = false
        disarm()
        val request = armedRequest
        if (request != null) {
            states.update {
                it.copy(
                    status = EngineStatus.ARMED,
                    sessionId = request.sessionId,
                    output = request.output,
                    lastError = null,
                    captureFailed = false,
                    transportConnected = true,
                )
            }
        }
    }

    private fun mapOpenError(err: Throwable): AudioEngineError = when {
        err is SecurityException -> AudioEngineError.PermissionDenied
        err.message?.contains("permission", ignoreCase = true) == true -> AudioEngineError.PermissionDenied
        err.message?.contains("busy", ignoreCase = true) == true -> AudioEngineError.DeviceBusy
        else -> AudioEngineError.DeviceBusy
    }

    private fun emitError(error: AudioEngineError) {
        errorEvents.tryEmit(error)
        states.update { it.copy(lastError = error) }
    }

    override fun seekTake(positionMs: Long) {
        val status = states.value.status
        if (status == EngineStatus.COUNTING) return
        val ms = positionMs.coerceAtLeast(0L)
        if (status != EngineStatus.RECORDING && status != EngineStatus.PAUSED) {
            armedRequest = armedRequest?.copy(punchStartMs = ms)
        }
        states.update { it.copy(positionMs = ms) }
        OboeMic.seek(((ms * AudioSpec.SAMPLE_RATE_HZ.toLong()) / 1000L).toInt())
        runCatching { mediaPlayer?.seekTo(ms.toInt()) }
    }

    override fun setLoopRegion(region: LoopRegion?, enabled: Boolean) {
        activeLoop = if (enabled) region else null
        if (region != null && enabled) {
            val start = ((region.startMs * AudioSpec.SAMPLE_RATE_HZ.toLong()) / 1000L).toInt()
            val end = ((region.endMs * AudioSpec.SAMPLE_RATE_HZ.toLong()) / 1000L).toInt()
            OboeMic.setLoopRegion(start, end, true)
        } else {
            OboeMic.setLoopRegion(0, 0, false)
        }
    }

    override fun seekPlayback(positionMs: Long) {
        val ms = positionMs.coerceAtLeast(0L)
        runCatching { mediaPlayer?.seekTo(ms.toInt()) }
        states.update { it.copy(positionMs = ms) }
    }

    override fun setVoiceGain(gain: Float) {
        liveChain = liveChain.copy(voiceGain = gain.coerceIn(0f, 2f))
        pushMonitor()
        states.update { it.copy(voiceGain = liveChain.voiceGain) }
    }

    override fun setTrackGain(gain: Float) {
        liveChain = liveChain.copy(trackGain = gain.coerceIn(0f, 2f))
        pushMonitor()
        // Streamed imports play on MediaPlayer — keep its level in sync with the desk.
        val streamGain = liveChain.trackGain.coerceIn(0f, 1f)
        runCatching { mediaPlayer?.setVolume(streamGain, streamGain) }
        states.update { it.copy(trackGain = liveChain.trackGain) }
    }

    override fun setLiveEffect(effect: LiveMonitorEffect) {
        liveChain = liveChain.apply(effect)
        pushMonitor()
        when (effect) {
            is LiveMonitorEffect.Reverb -> OboeMic.setEffect(2, floatArrayOf(effect.roomSize, effect.damp))
            is LiveMonitorEffect.Eq -> OboeMic.setEffect(3, floatArrayOf(effect.low, effect.mid, effect.high))
            is LiveMonitorEffect.Gate -> OboeMic.setEffect(4, floatArrayOf(effect.threshold))
            is LiveMonitorEffect.Compress -> OboeMic.setEffect(5, floatArrayOf(effect.amount))
            is LiveMonitorEffect.Pitch -> OboeMic.setEffect(3, floatArrayOf(1f, 1.15f, 1.4f))
            LiveMonitorEffect.None -> OboeMic.setEffect(0, floatArrayOf())
        }
    }

    override fun applyVocalChainMonitor(chain: VocalChain, voiceGain: Float, trackGain: Float) {
        liveChain = LiveMonitorChain.fromVocalChain(chain, voiceGain, trackGain)
        pushMonitor()
        val streamGain = liveChain.trackGain.coerceIn(0f, 1f)
        runCatching { mediaPlayer?.setVolume(streamGain, streamGain) }
        OboeMic.setEffect(3, floatArrayOf(liveChain.eqLow, liveChain.eqMid, liveChain.eqHigh))
        if (liveChain.gate > 0.01f) {
            OboeMic.setEffect(4, floatArrayOf(liveChain.gate))
        }
        if (liveChain.compress > 0.02f) {
            OboeMic.setEffect(5, floatArrayOf(liveChain.compress))
        }
    }

    override fun enableDraftMode(draftPath: String) {
        draftModePath = draftPath.ifBlank { SessionLayout.draftWav() }
    }

    override fun getDraftPath(): String? = draftModePath

    override fun setMonitorMuted(muted: Boolean) {
        if (monitorMuted == muted) return
        monitorMuted = muted
        pushMonitor()
    }

    private fun pushMonitor() {
        val voice = if (monitorMuted) 0f else liveChain.voiceGain
        OboeMic.setMonitor(liveChain.reverb, liveChain.delay, voice, liveChain.trackGain)
    }

    override suspend fun prepareProcessedTrack(
        originalAbsolutePath: String,
        outputAbsolutePath: String,
        config: TrackProcessingConfig,
        onProgress: (Float) -> Unit,
    ): Boolean {
        val output = File(outputAbsolutePath)
        if (output.isFile && output.length() > 44L) {
            onProgress(1f)
            return true
        }
        return trackProcessor.process(File(originalAbsolutePath), output, config, onProgress)
    }

    private val streamedBackingExt = setOf("mp3", "m4a", "aac", "ogg", "flac", "opus", "3gp", "wma")

    /**
     * Imported phone songs (MP3/M4A/…) must stream. Decoding them into the Oboe
     * PCM bed caused GC pauses and LowLatency underruns that sound like hiccups
     * while singing. Short looped practice beds stay in-memory for sample sync.
     */
    private fun shouldStreamBacking(file: File, request: ArmRequest?): Boolean {
        if (request?.loopBacking == true) return false
        val ext = file.extension.lowercase()
        if (ext in streamedBackingExt) return true
        // On modern 8 GB+ phones, WAV beds up to 8 min (~28–45 MB mono 48 kHz PCM)
        // stay comfortably in Oboe's single unified clock for sample-accurate sync
        // with zero MediaPlayer dual-clock drift or stutter. Compressed phone imports
        // (MP3/M4A/...) and very long WAVs (> 8 min) continue streaming.
        return durationMsOf(file) > 480_000L
    }

    private fun loadBackingBed(request: ArmRequest?, sessionId: String, sampleRate: Int): ShortArray? {
        val relative = request?.backingRelativePath ?: return null
        val file = File(File(projectsRoot, sessionId), relative)
        if (!file.isFile) return null
        if (shouldStreamBacking(file, request)) return null
        val bed = BackingPcm.loadMono48k(file, sampleRate) ?: return null
        // A song longer than the in-memory bed would stop mid-song inside the
        // Oboe mixer — hand playback to the full-length MediaPlayer path.
        if (bed.truncated && request.loopBacking != true) return null
        val pcm = bed.pcm
        val alreadyWarped = relative.startsWith(SessionLayout.PROCESSED)
        if (alreadyWarped) return pcm
        val config = TrackProcessingConfig(
            semitones = request.keyShiftSemitones,
            tempo = request.playbackRate,
        )
        if (config.isIdentity()) return pcm
        return PcmWarp.toShort(PcmWarp.shiftAndStretch(PcmWarp.toFloat(pcm), config.semitones, config.tempo))
    }

    /** Fast metadata probe — avoids a full decode just to learn the song is long. */
    private fun durationMsOf(file: File): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Throwable) {
            0L
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * Fully prepared, seeked, not yet started. Preparing during count-in / while
     * the mic opens means Sing can [MediaPlayer.start] with the first capture
     * frame — no late-join gap that sounds like a pause.
     */
    private suspend fun prepareStreamingPlayer(file: File, request: ArmRequest?): MediaPlayer? {
        if (!file.isFile) return null
        val player = MediaPlayer()
        return try {
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            player.setDataSource(file.absolutePath)
            player.isLooping = request?.loopBacking == true
            appContext?.let { player.setWakeMode(it, android.os.PowerManager.PARTIAL_WAKE_LOCK) }
            awaitPrepared(player)
            val punch = request?.punchStartMs ?: 0L
            val preRoll = if (punch > 0L) (request?.preRollMs ?: 0L).coerceAtLeast(0L) else 0L
            val bedStart = (punch - preRoll).coerceAtLeast(0L).toInt()
            if (bedStart > 0) awaitSeek(player, bedStart)
            val gain = (request?.trackGain ?: 1f).coerceIn(0f, 1f)
            player.setVolume(gain, gain)
            player
        } catch (_: Exception) {
            runCatching { player.release() }
            null
        }
    }

    /**
     * Apply non-identity pitch/speed only after [MediaPlayer.start]: calling
     * setPlaybackParams on a prepared (stopped) player can auto-start playback
     * while the mic is still opening on Android API 23+.
     */
    private fun startStreamingPlayer(player: MediaPlayer, request: ArmRequest?) {
        runCatching { player.start() }
        val pitch = Math.pow(2.0, (request?.keyShiftSemitones ?: 0) / 12.0).toFloat()
        val speed = (request?.playbackRate ?: 1f).coerceIn(0.5f, 1.5f)
        // Identity PlaybackParams engages Sonic DSP and stutters on some OEMs.
        if (pitch != 1f || speed != 1f) {
            runCatching { player.playbackParams = player.playbackParams.setPitch(pitch).setSpeed(speed) }
        }
    }

    private fun backingFileFor(request: ArmRequest?, sessionId: String): File? {
        val relative = request?.backingRelativePath ?: return null
        val file = File(File(projectsRoot, sessionId), relative)
        return file.takeIf { it.isFile }
    }

    private fun wantsVoicePerformance(request: ArmRequest?): Boolean =
        !request?.backingRelativePath.isNullOrBlank() ||
            request?.metronomeEnabled == true ||
            request?.monitorEnabled == true

    private fun openCapture(sampleRate: Int, request: ArmRequest?): MicCapture? {
        val voice = wantsVoicePerformance(request)
        val mode = OboeMic.start(sampleRate, voice, monitor = request?.monitorEnabled == true)
        if (mode > 0) {
            return object : MicCapture {
                override val liveMix: Boolean = mode == 2
                override fun read(dest: ShortArray, length: Int): Int = OboeMic.read(dest, length)
                override fun release() = OboeMic.stop()
            }
        }
        return openAudioRecordCapture(sampleRate, request)
    }

    @SuppressLint("MissingPermission")
    private fun openAudioRecordCapture(sampleRate: Int, request: ArmRequest?): MicCapture? {
        val channelConfig = AudioFormat.CHANNEL_IN_MONO
        val audioFormat = AudioFormat.ENCODING_PCM_16BIT
        val minBuffer = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat)
        if (minBuffer <= 0) return null
        val bufferSize = max(minBuffer * 2, 8192)
        val wantsEchoCancel = wantsVoicePerformance(request)
        val sources = buildList {
            if (wantsEchoCancel && Build.VERSION.SDK_INT >= 31) {
                add(MediaRecorder.AudioSource.VOICE_PERFORMANCE)
            }
            add(MediaRecorder.AudioSource.MIC)
        }
        for (source in sources) {
            val recorder = try {
                AudioRecord(
                    source,
                    sampleRate,
                    channelConfig,
                    audioFormat,
                    bufferSize,
                )
            } catch (_: Throwable) {
                null
            } ?: continue
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                continue
            }
            val started = try {
                recorder.startRecording()
                attachEchoCancel(recorder, wantsEchoCancel)
                true
            } catch (_: Throwable) {
                releaseCaptureEffects()
                recorder.release()
                false
            }
            if (!started) continue
            return object : MicCapture {
                override val liveMix: Boolean = false
                override fun read(dest: ShortArray, length: Int): Int = recorder.read(dest, 0, length)
                override fun release() {
                    releaseCaptureEffects()
                    runCatching { recorder.stop() }
                    recorder.release()
                }
            }
        }
        return null
    }

    private fun attachEchoCancel(recorder: AudioRecord, enabled: Boolean) {
        releaseCaptureEffects()
        if (!enabled || !AcousticEchoCanceler.isAvailable()) return
        echoCanceler = runCatching {
            AcousticEchoCanceler.create(recorder.audioSessionId)?.also { it.enabled = true }
        }.getOrNull()
    }

    private fun releaseCaptureEffects() {
        val canceler = echoCanceler
        echoCanceler = null
        if (canceler != null) {
            runCatching { canceler.enabled = false }
            runCatching { canceler.release() }
        }
    }

    private fun clicksStayInHeadphones(request: ArmRequest?): Boolean {
        val output = request?.output ?: return false
        return output == GearRoute.WIRED || output == GearRoute.USB
    }

    private fun beginCapture(
        initialCapture: MicCapture,
        active: ActiveRecording,
        request: ArmRequest?,
        preloadedBed: ShortArray? = null,
        preparedPlayer: MediaPlayer? = null,
    ) {
        var capture = initialCapture
        val backingRelative = request?.backingRelativePath
        val backingFile = backingRelative?.let { File(File(projectsRoot, active.sessionId), it) }
        val liveMix = capture.liveMix
        var backingInOboe = false
        val bed = if (liveMix) {
            preloadedBed ?: if (backingFile?.isFile == true && !shouldStreamBacking(backingFile, request)) {
                loadBackingBed(request, active.sessionId, active.sampleRate)
            } else {
                null
            }
        } else {
            null
        }
        if (liveMix && bed != null) {
            val punch = request?.punchStartMs ?: 0L
            val preRoll = if (punch > 0L) (request?.preRollMs ?: 0L).coerceAtLeast(0L) else 0L
            val startFrame = (((punch - preRoll).coerceAtLeast(0L)) * active.sampleRate / 1000L)
                .toInt()
                .coerceAtLeast(0)
            OboeMic.setBacking(bed, request?.loopBacking == true, startFrame)
            backingInOboe = true
            // Oboe owns the song — discard any unused stream player.
            runCatching { preparedPlayer?.release() }
        }
        if (!backingInOboe && preparedPlayer != null) {
            // Pre-buffered during count-in / mic open — start with the take.
            mediaPlayer = preparedPlayer
            if (!capturePaused && !pausedForFocusLoss) {
                startStreamingPlayer(preparedPlayer, request)
            }
        } else if (!backingInOboe && backingFile?.isFile == true) {
            // Last-resort sync prepare when the parallel job failed.
            scope.launch {
                val fallback = prepareStreamingPlayer(backingFile, request) ?: return@launch
                if (activeTake === active && states.value.status.isLive() && mediaPlayer == null) {
                    mediaPlayer = fallback
                    if (!capturePaused && !pausedForFocusLoss) startStreamingPlayer(fallback, request)
                } else {
                    runCatching { fallback.release() }
                }
            }
        } else {
            runCatching { preparedPlayer?.release() }
        }

        states.update {
            it.copy(
                status = EngineStatus.RECORDING,
                countInBeat = 0,
                peak = 0f,
                elapsedMs = 0L,
                playingRelativePath = null,
                metrics = VocalMetrics(),
                liveTakeId = active.takeId,
                captureFailed = false,
                maxPeak = 0f,
            )
        }
        val priorMs = if (active.appendExisting) {
            (active.totalAudioBytes * 1000L) / (active.sampleRate * 2L).coerceAtLeast(1L)
        } else {
            0L
        }
        active.startedAtMs = System.currentTimeMillis() - priorMs

        val metronomeEnabled = request?.metronomeEnabled == true
        val tempoBpm = (request?.tempoBpm ?: 80.0).coerceIn(40.0, 200.0)
        val beatSamples = ((active.sampleRate * 60.0) / tempoBpm).toInt().coerceAtLeast(1)
        val rootSemi = MusicalKeys.semitoneOf(request?.rootKeyName)
        pitchPipeline.setRootSemitone(rootSemi)
        pitchPipeline.start(scope)
        val sampleRate = active.sampleRate
        val wavFile = active.wavFile
        val monitorEnabled = request?.monitorEnabled == true
        val monitorPreset = request?.monitorPreset
        val monitorReverb = ((request?.monitorReverb ?: 0f) + when (monitorPreset) {
            VocalPreset.STAGE -> 0.28f
            VocalPreset.CLOSE -> 0.10f
            VocalPreset.RADIO -> 0.08f
            VocalPreset.BRIGHT -> 0.10f
            else -> 0f
        }).coerceIn(0f, 1f)
        val monitorDelay = ((request?.monitorDelay ?: 0f) + when (monitorPreset) {
            VocalPreset.STAGE -> 0.18f
            VocalPreset.CLOSE -> 0.06f
            VocalPreset.RADIO -> 0.04f
            VocalPreset.BRIGHT -> 0.04f
            else -> 0f
        }).coerceIn(0f, 1f)
        liveChain = liveChain.copy(
            reverb = monitorReverb,
            delay = monitorDelay,
            voiceGain = (request?.voiceGain ?: liveChain.voiceGain).coerceIn(0f, 2f),
            trackGain = (request?.trackGain ?: liveChain.trackGain).coerceIn(0f, 2f),
            gate = when (monitorPreset) {
                VocalPreset.RADIO -> 0.04f
                VocalPreset.CLOSE -> 0.03f
                else -> 0.02f
            },
            compress = when (monitorPreset) {
                VocalPreset.RADIO -> 0.45f
                VocalPreset.CLOSE -> 0.28f
                VocalPreset.STAGE -> 0.16f
                else -> 0f
            },
            eqLow = when (monitorPreset) {
                VocalPreset.RADIO -> 0.75f
                VocalPreset.CLOSE -> 0.9f
                else -> 1f
            },
            eqHigh = when (monitorPreset) {
                VocalPreset.STAGE, VocalPreset.RADIO, VocalPreset.BRIGHT -> 1.25f
                else -> 1f
            },
        )
        if (liveMix) {
            pushMonitor()
            OboeMic.setEffect(4, floatArrayOf(liveChain.gate))
            OboeMic.setEffect(3, floatArrayOf(liveChain.eqLow, liveChain.eqMid, liveChain.eqHigh))
            OboeMic.setEffect(5, floatArrayOf(liveChain.compress))
        } else if (monitorEnabled) {
            openMonitorTrack(sampleRate)
        }

        recordingJob = scope.launch {
            // The capture loop runs per-sample DSP in Kotlin; keep it off the
            // scheduler bus so the Oboe callback never starves (backing
            // playback was dropping out while singing).
            // Urgent priority protects the Oboe mix. When the song is a
            // MediaPlayer, that same priority starves its decoder and the
            // backing drops out in short breaks.
            val capturePriority = if (liveMix) {
                android.os.Process.THREAD_PRIORITY_URGENT_AUDIO
            } else {
                android.os.Process.THREAD_PRIORITY_AUDIO
            }
            runCatching { android.os.Process.setThreadPriority(capturePriority) }
            try {
                recordLoop(active, request, capture, backingInOboe, bed, liveMix, monitorEnabled, monitorReverb, monitorDelay, metronomeEnabled, tempoBpm, beatSamples, sampleRate, wavFile)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                // A capture bug must end the take, not kill the app window.
                android.util.Log.e("SwaraLabAudio", "Capture loop failed", error)
                emitError(AudioEngineError.StreamFailed(-2))
                states.update {
                    it.copy(
                        status = EngineStatus.ARMED,
                        liveTakeId = null,
                        captureFailed = true,
                        lastError = AudioEngineError.StreamFailed(-2),
                    )
                }
            }
        }
    }

    private suspend fun recordLoop(
        active: ActiveRecording,
        request: ArmRequest?,
        initialCapture: MicCapture,
        backingInOboe: Boolean,
        bed: ShortArray?,
        liveMix: Boolean,
        monitorEnabled: Boolean,
        monitorReverb: Float,
        monitorDelay: Float,
        metronomeEnabled: Boolean,
        tempoBpm: Double,
        beatSamples: Int,
        sampleRate: Int,
        wavFile: File,
    ) {
        var capture = initialCapture
        run {
            RandomAccessFile(wavFile, "rw").use { raf ->
                if (active.appendExisting && raf.length() > 44L) {
                    raf.seek(raf.length())
                } else {
                    raf.setLength(0L)
                    writeWavHeader(raf, sampleRate, 0L)
                }
                val shorts = ShortArray(2048)
                val byteBuffer = ByteBuffer.allocate(shorts.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                val delayLine = FloatArray(((sampleRate * 0.18).toInt()).coerceAtLeast(1))
                val monitorState = intArrayOf(0)
                val reverbState = floatArrayOf(0f, 0f, 0f, 0f)
                val liveCleaner = LiveCaptureCleaner(sampleRate)
                val isEmulator = Build.FINGERPRINT.contains("generic", ignoreCase = true) ||
                    Build.MODEL.contains("sdk", ignoreCase = true) ||
                    Build.HARDWARE.contains("ranchu", ignoreCase = true)
                val scaleFreqs = doubleArrayOf(261.63, 293.66, 329.63, 349.23, 392.00, 440.00, 493.88, 523.25)
                var sampleCursor = 0L
                var lastUiUpdateMs = 0L
                var lastHeaderMs = 0L
                var lastPlayerPollMs = 0L
                var lastPlayerPosMs = -1L
                var emptyReads = 0
                var restartedOnce = false
                val punchStartMs = request?.punchStartMs ?: 0L
                val punchEndMs = request?.punchEndMs ?: 0L
                val preRollMs = if (punchStartMs > 0L) (request?.preRollMs ?: 0L).coerceAtLeast(0L) else 0L
                val punchStartFrame = PunchWindow.frames(punchStartMs, sampleRate)
                val punchEndFrame = PunchWindow.frames(punchEndMs, sampleRate)
                val bedStartFrame = PunchWindow.frames((punchStartMs - preRollMs).coerceAtLeast(0L), sampleRate)
                var captureFrames = 0L
                var recordingStarted = punchStartMs <= 0L
                try {
                    if (preRollMs > 0L) {
                        states.update {
                            it.copy(
                                status = EngineStatus.COUNTING,
                                countInBeat = ((preRollMs + 999L) / 1000L).toInt().coerceAtLeast(1),
                                positionMs = (punchStartMs - preRollMs).coerceAtLeast(0L),
                            )
                        }
                    }
                    while (currentCoroutineContext().isActive) {
                        val read = capture.read(shorts, shorts.size)
                        if (read <= 0 && capture.liveMix && !OboeMic.isRunning()) {
                            emptyReads += 1
                            if (emptyReads > 12) {
                                emptyReads = 0
                                if (!restartedOnce) {
                                    restartedOnce = true
                                    emitError(AudioEngineError.StreamFailed(-1))
                                }
                                // Real recovery: reopen the capture streams and
                                // restore the backing bed at the current playhead
                                // so the music continues instead of dying with
                                // the stream. A dead Oboe output used to leave
                                // the rest of the take silent.
                                runCatching {
                                    capture.release()
                                    openCapture(sampleRate, request)?.let { reopened ->
                                        if (reopened.liveMix) {
                                            capture = reopened
                                            val head = OboeMic.playHeadFrames().coerceAtLeast(0)
                                            bed?.let { OboeMic.setBacking(it, request?.loopBacking == true, head) }
                                        } else {
                                            reopened.release()
                                        }
                                    }
                                }
                            }
                        } else if (read > 0) {
                            emptyReads = 0
                        }
                        if (capturePaused) {
                            delay(20)
                            continue
                        }
                        if (read > 0) {
                            byteBuffer.clear()
                            var peakSample = 0
                            for (i in 0 until read) {
                                val mag = abs(shorts[i].toInt())
                                if (mag > peakSample) peakSample = mag
                            }
                            if (allowEmulatorTestTone && isEmulator && peakSample < 1200) {
                                val elapsedSec = (sampleCursor.toDouble() / sampleRate.toDouble())
                                val noteIdx = (elapsedSec.toInt()) % scaleFreqs.size
                                val freq = scaleFreqs[noteIdx]
                                for (i in 0 until read) {
                                    val t = (sampleCursor + i).toDouble() / sampleRate.toDouble()
                                    val vibrato = 1.0 + 0.006 * sin(2.0 * PI * 5.5 * t)
                                    val f = freq * vibrato
                                    val v = (
                                        0.55 * sin(2.0 * PI * f * t) +
                                            0.30 * sin(2.0 * PI * f * 2.0 * t) +
                                            0.15 * sin(2.0 * PI * f * 6.0 * t)
                                        )
                                    shorts[i] = (v * 14_500.0).toInt().coerceIn(-32767, 32767).toShort()
                                }
                                peakSample = 14_500
                            }
                            liveCleaner.process(shorts, read)
                            pitchPipeline.submitBuffer(shorts, read)
                            val previousCursor = sampleCursor
                            sampleCursor += read.toLong()
                            if (
                                metronomeEnabled &&
                                clicksStayInHeadphones(request) &&
                                previousCursor / beatSamples != sampleCursor / beatSamples
                            ) {
                                playClick(sampleRate, accent = (sampleCursor / beatSamples) % 4L == 0L)
                            }
                            // The native playhead only advances while Oboe holds the bed;
                            // streamed songs leave it pinned at 0.
                            val head = if (backingInOboe) OboeMic.playHeadFrames() else -1
                            val timelineFrame = if (head >= 0) {
                                (head.toLong() - read).coerceAtLeast(0L)
                            } else {
                                bedStartFrame + captureFrames
                            }
                            val slice = PunchWindow.slice(timelineFrame, read, punchStartFrame, punchEndFrame)
                            byteBuffer.clear()
                            for (i in slice.writeFrom until slice.writeTo) {
                                val sample = shorts[i]
                                byteBuffer.putShort(sample)
                                val magnitude = abs(sample.toInt())
                                if (magnitude > peakSample) peakSample = magnitude
                            }
                            val writeBytes = slice.writeFrames * 2
                            if (writeBytes > 0) {
                                if (!recordingStarted) {
                                    recordingStarted = true
                                    active.startedAtMs = System.currentTimeMillis()
                                }
                                try {
                                    raf.write(byteBuffer.array(), 0, writeBytes)
                                } catch (io: IOException) {
                                    emitError(AudioEngineError.DiskFull)
                                    break
                                }
                                active.totalAudioBytes += writeBytes.toLong()
                            }
                            captureFrames += read.toLong()
                            if (slice.finished) {
                                states.update { state ->
                                    state.copy(
                                        status = EngineStatus.RECORDING,
                                        countInBeat = 0,
                                        positionMs = punchEndMs.takeIf { it > punchStartMs } ?: state.positionMs,
                                    )
                                }
                                break
                            }
                            if (monitorEnabled && !liveMix) {
                                writeMonitor(
                                    shorts = shorts,
                                    length = read,
                                    delayLine = delayLine,
                                    delayIndex = monitorState,
                                    reverbState = reverbState,
                                    reverb = monitorReverb,
                                    delay = monitorDelay,
                                )
                            }
                            val normalizedPeak = (peakSample / 32768f).coerceIn(0f, 1f)
                            if (normalizedPeak > active.maxPeak) {
                                active.maxPeak = normalizedPeak
                            }
                            val nowMs = System.currentTimeMillis()
                            if (nowMs - lastHeaderMs >= 5_000L) {
                                lastHeaderMs = nowMs
                                val here = raf.filePointer
                                writeWavHeader(raf, sampleRate, active.totalAudioBytes)
                                raf.seek(here)
                            }
                            if (nowMs - lastUiUpdateMs >= 95L) {
                                lastUiUpdateMs = nowMs
                                val extraPause = if (capturePaused && pauseStartedMs > 0L) {
                                    nowMs - pauseStartedMs
                                } else {
                                    0L
                                }
                                val elapsed = if (recordingStarted) {
                                    (nowMs - active.startedAtMs - pauseAccumMs - extraPause).coerceAtLeast(0L)
                                } else {
                                    0L
                                }
                                val head = if (backingInOboe) OboeMic.playHeadFrames() else -1
                                var positionMs = if (head >= 0) {
                                    (head.toLong() * 1000L) / sampleRate
                                } else {
                                    ((bedStartFrame + captureFrames) * 1000L) / sampleRate
                                }
                                // Poll MediaPlayer at 250 ms and read currentPosition once:
                                // polling it too aggressively causes audible stutter on OEM stacks.
                                if (nowMs - lastPlayerPollMs >= 250L) {
                                    lastPlayerPollMs = nowMs
                                    runCatching {
                                        val player = mediaPlayer
                                        if (player != null && player.isPlaying) {
                                            val currentPos = player.currentPosition.toLong()
                                            val wrapped = LoopPlayback.checkLoop(currentPos, activeLoop)
                                            if (wrapped != currentPos) {
                                                player.seekTo(wrapped.toInt())
                                            }
                                            lastPlayerPosMs = wrapped
                                        }
                                    }
                                }
                                if (!backingInOboe && lastPlayerPosMs >= 0L) {
                                    positionMs = lastPlayerPosMs
                                }
                                val remainingPre = ((punchStartMs - positionMs + 999L) / 1000L).toInt()
                                states.update { state ->
                                    state.copy(
                                        status = if (slice.preroll && !recordingStarted) {
                                            EngineStatus.COUNTING
                                        } else {
                                            EngineStatus.RECORDING
                                        },
                                        countInBeat = if (slice.preroll) remainingPre.coerceAtLeast(1) else 0,
                                        peak = normalizedPeak,
                                        elapsedMs = elapsed,
                                        positionMs = positionMs,
                                        metrics = pitchPipeline.metrics.value,
                                        liveTakeId = active.takeId,
                                        maxPeak = active.maxPeak,
                                    )
                                }
                            }
                        }
                    }
                } finally {
                    runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DEFAULT) }
                    pitchPipeline.stop()
                    capture.release()
                    releaseCaptureEffects()
                    writeWavHeader(raf, sampleRate, active.totalAudioBytes)
                }
            }
        }
    }

    override suspend fun stopTake(): FinishedTake? = withContext(Dispatchers.IO) {
        transport.withLock {
        capturePaused = false
        OboeMic.setPaused(false)
        stopPlayback()
        countInJob?.cancelAndJoin()
        countInJob = null
        val job = recordingJob
        val active = activeTake
        recordingJob = null
        activeTake = null
        if (job != null) {
            job.cancelAndJoin()
        }
        releaseClickTrack()
        releaseMonitorTrack()
        releaseCaptureEffects()
        monitorMuted = false
        states.update {
            it.copy(
                status = EngineStatus.ARMED,
                peak = 0f,
                elapsedMs = 0L,
                countInBeat = 0,
                liveTakeId = null,
            )
        }
        if (active == null || !active.wavFile.isFile || active.totalAudioBytes <= 0L) {
            return@withLock null
        }
        val durationMs = ((active.totalAudioBytes * 1000L) / (active.sampleRate * 2L)).coerceAtLeast(1L)
        val destRelative = SessionLayout.takeWav(active.takeId)
        val destFile = File(File(projectsRoot, active.sessionId), destRelative)
        destFile.parentFile?.mkdirs()
        val stored = if (active.wavFile.absolutePath != destFile.absolutePath) {
            val moved = active.wavFile.renameTo(destFile) || runCatching {
                active.wavFile.copyTo(destFile, overwrite = true)
                active.wavFile.delete()
                destFile.isFile
            }.getOrDefault(false)
            if (moved) destRelative else active.relativePath
        } else {
            active.relativePath
        }
        draftModePath = null
        FinishedTake(
            relativePath = stored,
            durationMs = durationMs,
            peak = active.maxPeak,
            takeId = active.takeId,
        )
        }
    }

    override suspend fun playClip(
        sessionId: String,
        relativePath: String,
        loop: Boolean,
        startMs: Long,
        durationMs: Long,
    ): Unit = withPlaybackRequest(sessionId, relativePath, toggle = true, soloOnly = true) { request ->
        openPlayer(
            sessionId = sessionId,
            relativePath = relativePath,
            loop = loop,
            startMs = startMs,
            durationMs = durationMs,
            request = request,
        )
    }

    override suspend fun playWithBacking(
        sessionId: String,
        vocalRelativePath: String,
        vocalStartMs: Long,
        vocalDurationMs: Long,
        backingRelativePath: String?,
        backingStartMs: Long,
        loopBacking: Boolean,
    ): Unit = withPlaybackRequest(
        sessionId, vocalRelativePath, toggle = true, hasBacking = !backingRelativePath.isNullOrBlank(),
    ) { request ->
        val context = currentCoroutineContext()
        val vocalFile = File(File(projectsRoot, sessionId), vocalRelativePath)
        val backingFile = backingRelativePath?.takeIf { it.isNotBlank() }
            ?.let { File(File(projectsRoot, sessionId), it) }
        if (!playback.isCurrent(request)) return@withPlaybackRequest false
        // Both players decode and seek in parallel, then start back-to-back.
        // Starting the vocal before the backing had even prepared left the
        // song 40-180 ms behind the singer on review.
        val (vocal, backing) = coroutineScope {
            val vocalJob = async { preparePlayer(vocalFile, loop = false, startMs = vocalStartMs) }
            val backingJob = async {
                backingFile?.let { preparePlayer(it, loop = loopBacking, startMs = backingStartMs) }
            }
            try {
                vocalJob.await() to backingJob.await()
            } catch (error: Throwable) {
                withContext(NonCancellable) {
                    for (job in listOf(vocalJob, backingJob)) {
                        job.cancel()
                        job.join()
                        releaseQuietly(job)
                    }
                }
                throw error
            }
        }
        if (vocal == null) {
            runCatching { backing?.release() }
            return@withPlaybackRequest false
        }
        var adopted = false
        try {
            playback.commit(request, context) {
                if (!gainFocus(request) || !playback.isCurrent(request)) return@commit
                if (backing != null) adoptBacking(backing, request)
                adoptVocal(vocal, request, vocalRelativePath, vocalFile, false, vocalStartMs, vocalDurationMs)
                adopted = true
                if (!pausedForFocusLoss) {
                    runCatching { backing?.start() }
                    vocal.start()
                }
                if (backing != null && !loopBacking) {
                    startBackingSync(vocal, backing, vocalStartMs, backingStartMs)
                }
            }
            playback.setHasBacking(request, adopted && backing != null)
        } finally {
            if (!adopted) {
                runCatching { vocal.release() }
                runCatching { backing?.release() }
            }
        }
        adopted
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun releaseQuietly(job: Deferred<MediaPlayer?>) {
        if (job.isCompleted && !job.isCancelled) {
            runCatching { job.getCompleted()?.release() }
        }
    }

    /** Prepared and seeked to [startMs], not started. Null when the file cannot play. */
    private suspend fun preparePlayer(file: File, loop: Boolean, startMs: Long): MediaPlayer? {
        if (!file.isFile) return null
        val player = MediaPlayer()
        var ready = false
        try {
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            player.setDataSource(file.absolutePath)
            player.isLooping = loop
            awaitPrepared(player)
            val seek = startMs.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
            if (seek > 0) awaitSeek(player, seek)
            ready = true
            return player
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return null
        } finally {
            if (!ready) runCatching { player.release() }
        }
    }

    private suspend fun awaitSeek(player: MediaPlayer, positionMs: Int) {
        try {
            withTimeoutOrNull(SEEK_TIMEOUT_MS) {
                suspendCancellableCoroutine<Unit> { continuation ->
                    player.setOnSeekCompleteListener {
                        if (continuation.isActive) continuation.resume(Unit)
                    }
                    player.seekTo(positionMs)
                }
            }
        } finally {
            player.setOnSeekCompleteListener(null)
        }
    }

    /** Called under [PlaybackRequests.commit]. */
    private fun adoptBacking(player: MediaPlayer, request: PlaybackRequests.Request) {
        player.setOnErrorListener { _, _, _ ->
            playback.stop(request)
            true
        }
        backingPlayer = player
        player.setVolume(playbackVolume, playbackVolume)
    }

    /** Called under [PlaybackRequests.commit]; the caller starts the player. */
    private fun adoptVocal(
        player: MediaPlayer,
        request: PlaybackRequests.Request,
        relativePath: String,
        file: File,
        loop: Boolean,
        startMs: Long,
        durationMs: Long,
    ) {
        player.setOnErrorListener { _, _, _ ->
            playback.stop(request)
            true
        }
        if (!loop) player.setOnCompletionListener { playback.stop(request) }
        mediaPlayer = player
        player.setVolume(playbackVolume, playbackVolume)
        states.update {
            it.copy(
                playingRelativePath = relativePath,
                metrics = VocalMetrics(),
                positionMs = startMs.coerceAtLeast(0L),
            )
        }
        if (durationMs > 0L && !loop) {
            playbackStopJob = scope.launch {
                delay(durationMs)
                playback.stop(request)
            }
        }
        startPlaybackClock(player, request)
        if (file.extension.equals("wav", ignoreCase = true) && file.length() > 44L) {
            startWavPlaybackMeter(file, player, request)
        }
    }

    private suspend fun withPlaybackRequest(
        sessionId: String,
        path: String,
        toggle: Boolean,
        soloOnly: Boolean = false,
        hasBacking: Boolean = false,
        start: suspend (PlaybackRequests.Request) -> Boolean,
    ) {
        // Reserve before dispatch: a queued older call must not replace a newer
        // one just because the IO dispatcher happened to run it last.
        val request = playback.begin(
            currentCoroutineContext(), sessionId, path, toggle, soloOnly, hasBacking,
        ) ?: return
        try {
            val started = withContext(Dispatchers.IO) {
                playback.attach(request, currentCoroutineContext()[Job]!!)
                try {
                    start(request)
                } finally {
                    playback.finish(request)
                }
            }
            if (!started) playback.stop(request)
        } catch (error: Throwable) {
            // Includes cancellation during preparation and the prompt
            // cancellation check when withContext returns to the caller.
            playback.stop(request)
            throw error
        }
    }

    override suspend fun playPcm(
        sessionId: String,
        left: FloatArray,
        right: FloatArray,
        sampleRate: Int,
        loop: Boolean,
        replace: Boolean,
    ): Unit = withPlaybackRequest(sessionId, "preview-mix", toggle = !replace) { request ->
        val context = currentCoroutineContext()
        val frames = minOf(left.size, right.size)
        if (frames < 64) return@withPlaybackRequest false
        val channelMask = AudioFormat.CHANNEL_OUT_STEREO
        val minBuffer = AudioTrack.getMinBufferSize(
            sampleRate,
            channelMask,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuffer <= 0) return@withPlaybackRequest false
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(channelMask)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(max(minBuffer, sampleRate * 4))
            .build()
        if (track.state != AudioTrack.STATE_INITIALIZED || track.channelCount != 2) {
            track.release()
            return@withPlaybackRequest false
        }
        if (track.sampleRate != sampleRate && track.sampleRate > 0) {
            runCatching {
                track.playbackParams = track.playbackParams.setSpeed(
                    sampleRate.toFloat() / track.sampleRate.toFloat(),
                )
            }
        }
        var adopted = false
        try {
            playback.commit(request, context) {
                if (!gainFocus(request) || !playback.isCurrent(request)) return@commit
                pcmTrack = track
                adopted = true
                track.setVolume(playbackVolume)
                if (!pausedForFocusLoss) track.play()
                states.update { it.copy(playingRelativePath = "preview-mix", metrics = VocalMetrics(), positionMs = 0L) }
                pcmPlayJob = scope.launch {
                    try {
                        val chunk = ShortArray(2048)
                        val meter = ShortArray(1024)
                        var lastMeterNs = 0L
                        do {
                            var offset = 0
                            while (isActive && pcmTrack === track && offset < frames) {
                                val count = minOf(1024, frames - offset)
                                var w = 0
                                for (i in 0 until count) {
                                    chunk[w++] = (left[offset + i].coerceIn(-1f, 1f) * 22000f).toInt()
                                        .coerceIn(-32767, 32767).toShort()
                                    chunk[w++] = (right[offset + i].coerceIn(-1f, 1f) * 22000f).toInt()
                                        .coerceIn(-32767, 32767).toShort()
                                }
                                var written = 0
                                while (isActive && pcmTrack === track && written < w) {
                                    val result = track.write(chunk, written, w - written)
                                    if (result < 0) return@launch
                                    if (result == 0) delay(10L) else written += result
                                }
                                if (!isActive || pcmTrack !== track) return@launch
                                val now = System.nanoTime()
                                if (now - lastMeterNs >= 80_000_000L) {
                                    lastMeterNs = now
                                    for (i in 0 until count) {
                                        val mid = ((left[offset + i] + right[offset + i]) * 0.5f).coerceIn(-1f, 1f)
                                        meter[i] = (mid * 22000f).toInt().coerceIn(-32767, 32767).toShort()
                                    }
                                    val updated = VocalSignalAnalyzer.analyzeFrame(
                                        samples = meter,
                                        length = count,
                                        sampleRate = sampleRate,
                                        previous = states.value.metrics,
                                    )
                                    playback.ifCurrent(request) {
                                        states.update {
                                            it.copy(
                                                metrics = updated,
                                                positionMs = (offset.toLong() * 1000L) / sampleRate,
                                            )
                                        }
                                    }
                                }
                                offset += count
                            }
                        } while (loop && isActive && pcmTrack === track)
                        // Writes enqueue audio ahead of the speaker. Only a
                        // natural ending drains it; explicit Stop flushes it.
                        while (!loop && isActive && pcmTrack === track &&
                            (track.playbackHeadPosition.toLong() and 0xffffffffL) < frames.toLong()
                        ) {
                            delay(20L)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Stop can release the native track during a blocking
                        // write. Never let that old writer affect a new request.
                    } finally {
                        playback.stop(request)
                    }
                }
            }
        } finally {
            if (!adopted) runCatching { track.release() }
        }
        adopted
    }

    private suspend fun openPlayer(
        sessionId: String,
        relativePath: String,
        loop: Boolean,
        startMs: Long,
        durationMs: Long,
        request: PlaybackRequests.Request,
    ): Boolean {
        val context = currentCoroutineContext()
        val file = File(File(projectsRoot, sessionId), relativePath)
        if (!file.isFile || !playback.isCurrent(request)) return false
        // Cancellable preparation keeps Stop responsive and releases a
        // preparing player without allowing it to start afterwards.
        val player = preparePlayer(file, loop, startMs) ?: return false
        var adopted = false
        try {
            playback.commit(request, context) {
                if (!gainFocus(request) || !playback.isCurrent(request)) return@commit
                adoptVocal(player, request, relativePath, file, loop, startMs, durationMs)
                adopted = true
                if (!pausedForFocusLoss) player.start()
            }
            return adopted
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Once adopted, any failure must stop the whole request.
            if (adopted) playback.stop(request)
            return false
        } finally {
            if (!adopted) runCatching { player.release() }
        }
    }

    private suspend fun awaitPrepared(player: MediaPlayer) {
        try {
            suspendCancellableCoroutine<Unit> { continuation ->
                player.setOnPreparedListener {
                    if (continuation.isActive) continuation.resume(Unit)
                }
                player.setOnErrorListener { _, what, extra ->
                    if (continuation.isActive) {
                        continuation.resumeWithException(IOException("Playback prepare failed: $what/$extra"))
                    }
                    true
                }
                player.prepareAsync()
            }
        } finally {
            player.setOnPreparedListener(null)
            player.setOnErrorListener(null)
        }
    }

    private fun startPlaybackClock(player: MediaPlayer, request: PlaybackRequests.Request) {
        playbackTickJob?.cancel()
        playbackTickJob = scope.launch {
            // 250ms: polling currentPosition too aggressively is a known
            // MediaPlayer stutter source on some OEM stacks.
            while (isActive && mediaPlayer === player) {
                val pos = runCatching {
                    if (player.isPlaying) player.currentPosition.toLong() else -1L
                }.getOrDefault(-1L)
                if (pos >= 0L) playback.ifCurrent(request) {
                    states.update { it.copy(positionMs = pos) }
                }
                delay(250L)
            }
        }
    }

    /**
     * Two MediaPlayers drift apart over a song and after interruptions. Pulls the
     * backing back to the vocal by nudging its speed; see [BackingSync].
     */
    private fun startBackingSync(
        vocal: MediaPlayer,
        backing: MediaPlayer,
        vocalStartMs: Long,
        backingStartMs: Long,
    ) {
        backingSyncJob?.cancel()
        backingSyncJob = scope.launch {
            val sync = BackingSync()
            while (isActive && mediaPlayer === vocal && backingPlayer === backing) {
                delay(BackingSync.TICK_MS)
                val drift = runCatching {
                    if (vocal.isPlaying && backing.isPlaying) {
                        (backing.currentPosition - backingStartMs) - (vocal.currentPosition - vocalStartMs)
                    } else {
                        null
                    }
                }.getOrNull() ?: continue
                val applied = runCatching {
                    when (val action = sync.observe(drift)) {
                        BackingSync.Action.Hold -> Unit
                        is BackingSync.Action.SetSpeed -> setBackingSpeed(backing, action.speed)
                        is BackingSync.Action.Seek -> {
                            setBackingSpeed(backing, 1f)
                            val target = (backing.currentPosition - action.driftMs).coerceAtLeast(0L)
                            backing.seekTo(target, MediaPlayer.SEEK_CLOSEST)
                        }
                    }
                }
                // Some OEM players reject speed changes; play on unsynced rather than fight them.
                if (applied.isFailure) return@launch
            }
        }
    }

    private fun setBackingSpeed(backing: MediaPlayer, speed: Float) {
        // A non-zero speed starts a paused MediaPlayer, so never touch a paused one.
        if (!backing.isPlaying) return
        backing.playbackParams = PlaybackParams().setSpeed(speed).setPitch(1f)
    }

    /**
     * Live waveform/pitch meter for WAV previews. Reads only the playing
     * window through a RandomAccessFile — loading multi-MB takes fully into
     * memory caused allocation spikes and playback hiccups.
     */
    private fun startWavPlaybackMeter(
        wavFile: File,
        player: MediaPlayer,
        request: PlaybackRequests.Request,
    ) {
        playbackMeterJob?.cancel()
        playbackMeterJob = scope.launch {
            var sampleRate = AudioSpec.SAMPLE_RATE_HZ
            var channels = 1
            var totalFrames = 0L
            val raf = runCatching { RandomAccessFile(wavFile, "r") }.getOrNull() ?: return@launch
            var parsedOk = true
            runCatching {
                val header = ByteArray(44)
                raf.readFully(header)
                sampleRate = ByteBuffer.wrap(header, 24, 4).order(ByteOrder.LITTLE_ENDIAN).int.coerceAtLeast(8_000)
                channels = ByteBuffer.wrap(header, 22, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt().coerceIn(1, 2)
                totalFrames = (raf.length() - 44L) / (2L * channels)
            }.getOrElse {
                parsedOk = false
            }
            if (!parsedOk || totalFrames <= 64) {
                runCatching { raf.close() }
                return@launch
            }
            val frameSize = 2048
            val frameBuffer = ShortArray(frameSize)
            try {
                while (isActive && mediaPlayer === player) {
                    val posMs = runCatching {
                        if (player.isPlaying) player.currentPosition else -1
                    }.getOrDefault(-1)
                    if (posMs < 0) {
                        delay(250L)
                        continue
                    }
                    val maxStart = (totalFrames - frameSize).coerceAtLeast(0)
                    val startSample = ((posMs.toLong() * sampleRate) / 1000L).coerceIn(0L, maxStart)
                    raf.seek(44L + startSample * 2L * channels)
                    val shortsToRead = (frameSize * channels).coerceAtMost(
                        ((raf.length() - 44L - startSample * 2L * channels) / 2L).toInt().coerceAtLeast(0),
                    )
                    if (shortsToRead < 128) break
                    val raw = ByteArray(shortsToRead * 2)
                    raf.readFully(raw)
                    val wrapped = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                    val monoCount = shortsToRead / channels
                    for (i in 0 until monoCount) {
                        val left = wrapped.get(i * channels).toInt()
                        val sample = if (channels > 1) (left + wrapped.get(i * channels + 1).toInt()) / 2 else left
                        frameBuffer[i] = sample.coerceIn(-32767, 32767).toShort()
                    }
                    val updatedMetrics = VocalSignalAnalyzer.analyzeFrame(
                        samples = frameBuffer,
                        length = monoCount,
                        sampleRate = sampleRate,
                        previous = states.value.metrics,
                    )
                    playback.ifCurrent(request) { states.update { it.copy(metrics = updatedMetrics) } }
                    delay(250L)
                }
            } finally {
                runCatching { raf.close() }
            }
        }
    }

    override fun stopPlayback() = playback.stop()

    /** Called under the playback gate, after invalidating the old generation. */
    private fun releasePlayback() {
        abandonFocus()
        pausedForFocusLoss = false
        playbackVolume = 1f
        playbackStopJob?.cancel()
        playbackStopJob = null
        playbackMeterJob?.cancel()
        playbackMeterJob = null
        playbackTickJob?.cancel()
        playbackTickJob = null
        backingSyncJob?.cancel()
        backingSyncJob = null
        pcmPlayJob?.cancel()
        pcmPlayJob = null
        val pcm = pcmTrack
        pcmTrack = null
        if (pcm != null) {
            // Streaming stop alone can drain queued audio. Pause/flush first so
            // a cancelled preview becomes silent immediately.
            runCatching { pcm.pause() }
            runCatching { pcm.flush() }
            runCatching { pcm.stop() }
            runCatching { pcm.release() }
        }
        val player = mediaPlayer
        mediaPlayer = null
        if (player != null) {
            runCatching { player.stop() }
            runCatching { player.release() }
        }
        releaseBackingPlayer()
        states.update { it.copy(playingRelativePath = null, positionMs = 0L) }
    }

    private fun releaseBackingPlayer() {
        val player = backingPlayer
        backingPlayer = null
        if (player != null) {
            runCatching { player.stop() }
            runCatching { player.release() }
        }
    }

    override fun disarm() {
        stopPlayback()
        // Safety: make sure no exclusive-mode capture stream lingers after an
        // abnormal take end — it can disturb background playback.
        runCatching { OboeMic.stop() }
        countInJob?.cancel()
        countInJob = null
        val job = recordingJob
        recordingJob = null
        activeTake = null
        job?.cancel()
        releaseClickTrack()
        releaseMonitorTrack()
        releaseCaptureEffects()
        monitorMuted = false
        states.value = AudioEngineState(transportConnected = true)
    }

    private fun playClick(sampleRate: Int, accent: Boolean) {
        runCatching {
            val frames = (sampleRate * 0.035).toInt().coerceAtLeast(32)
            val freq = if (accent) 1320.0 else 880.0
            val shorts = ShortArray(frames)
            for (i in 0 until frames) {
                val env = 1.0 - (i / frames.toDouble())
                shorts[i] = (sin(2.0 * PI * freq * i / sampleRate) * env * 18_000.0)
                    .toInt()
                    .coerceIn(-32767, 32767)
                    .toShort()
            }
            val bytes = ByteBuffer.allocate(frames * 2).order(ByteOrder.LITTLE_ENDIAN)
            shorts.forEach { bytes.putShort(it) }
            val track = clickTrack ?: AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(sampleRate) // 0.5 s: one click must not drain the stream
                .build()
                .also {
                    clickTrack = it
                    it.play()
                }
            if (track.playState != AudioTrack.PLAYSTATE_PLAYING) track.play()
            track.write(bytes.array(), 0, frames * 2)
        }
    }

    private fun pauseClickTrack() {
        runCatching { clickTrack?.pause() }
    }

    private fun openMonitorTrack(sampleRate: Int) {
        if (monitorTrack != null) return
        runCatching {
            monitorTrack = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(sampleRate / 5)
                .build()
                .also { it.play() }
        }
    }

    private fun writeMonitor(
        shorts: ShortArray,
        length: Int,
        delayLine: FloatArray,
        delayIndex: IntArray,
        reverbState: FloatArray,
        reverb: Float,
        delay: Float,
    ) {
        val track = monitorTrack ?: return
        if (monitorMuted) return
        val wet = ByteBuffer.allocate(length * 2).order(ByteOrder.LITTLE_ENDIAN)
        var idx = delayIndex[0]
        var rev = reverbState[0]
        val delayMix = delay * 0.35f
        val reverbMix = reverb * 0.28f
        val hp = 0.986f
        var prevX = reverbState.getOrElse(1) { 0f }
        var prevY = reverbState.getOrElse(2) { 0f }
        var noiseEnv = reverbState.getOrElse(3) { 0f }
        for (i in 0 until length) {
            val incoming = shorts[i] / 32768f
            val dry = hp * (prevY + incoming - prevX)
            prevX = incoming
            prevY = dry
            val mag = abs(dry)
            noiseEnv = if (mag > noiseEnv) noiseEnv + 0.22f * (mag - noiseEnv) else noiseEnv * 0.996f
            val gated = if (noiseEnv < 0.016f) dry * (noiseEnv / 0.016f) else dry
            val delayed = delayLine[idx]
            delayLine[idx] = gated + delayed * 0.25f
            idx = (idx + 1) % delayLine.size
            rev = rev * 0.92f + gated * 0.08f
            val mixed = (gated + delayed * delayMix + rev * reverbMix).coerceIn(-1f, 1f)
            wet.putShort((mixed * 22000f).toInt().coerceIn(-32767, 32767).toShort())
        }
        if (reverbState.size >= 4) {
            reverbState[1] = prevX
            reverbState[2] = prevY
            reverbState[3] = noiseEnv
        }
        delayIndex[0] = idx
        reverbState[0] = rev
        track.write(wet.array(), 0, length * 2)
    }

    private fun releaseMonitorTrack() {
        val track = monitorTrack
        monitorTrack = null
        if (track != null) {
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }

    private fun releaseClickTrack() {
        val track = clickTrack
        clickTrack = null
        if (track != null) {
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }

    private fun writeWavHeader(raf: RandomAccessFile, sampleRate: Int, totalAudioBytes: Long) {
        val channels = 1
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = (channels * bitsPerSample / 8).toShort()
        val chunkSize = (36L + totalAudioBytes).coerceAtMost(0xFFFFFFFFL).toInt()
        val subChunk2Size = totalAudioBytes.coerceAtMost(0xFFFFFFFFL).toInt()

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(chunkSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1)
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign)
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(subChunk2Size)
        }
        raf.seek(0L)
        raf.write(header.array())
    }
}

private const val SEEK_TIMEOUT_MS = 1_500L
