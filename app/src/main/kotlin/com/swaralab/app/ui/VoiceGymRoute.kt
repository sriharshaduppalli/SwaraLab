package com.swaralab.app.ui

import com.swaralab.domain.config.AudioSpec
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.swaralab.domain.audio.VocalMetrics
import com.swaralab.domain.audio.VocalSignalAnalyzer
import com.swaralab.domain.audio.VoiceGate
import com.swaralab.domain.audio.VoiceGym
import com.swaralab.domain.learn.GymCurriculum
import com.swaralab.domain.learn.GymExercise
import com.swaralab.domain.learn.GuidedGymRun
import com.swaralab.domain.learn.GymProgress
import com.swaralab.domain.learn.GymProgressBook
import com.swaralab.domain.learn.GymStepResult
import com.swaralab.ui.BoothCanvas
import com.swaralab.ui.LocalAppCopy
import com.swaralab.ui.PageHero
import com.swaralab.ui.SwaraColors
import com.swaralab.session.FileGymProgress
import com.swaralab.session.GymProgressSaveQueue
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Voice Gym: beginner voice exercises — match the drone (sing in tune),
 * the sargam ladder, and singing on the beat. Runs entirely on the live mic;
 * nothing is recorded, nothing leaves the phone.
 */
private data class GymSample(
    val pitchHz: Double,
    val rmsDb: Float,
    val voiced: Boolean,
    val displayVoiced: Boolean,
    val onset: Boolean,
    val atMs: Long,
)

/** Live mic reader feeding [VocalSignalAnalyzer] without recording anything. */
private class MicMeter(private val onSample: (GymSample) -> Unit) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var recorder: AudioRecord? = null
    private var job: Job? = null

    fun start(context: Context) {
        if (recorder != null) return
        val sampleRate = AudioSpec.SAMPLE_RATE_HZ
        val minBuffer = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuffer <= 0) return
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        val audioRecord = try {
            AudioRecord(
                android.media.MediaRecorder.AudioSource.MIC,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                max(minBuffer * 2, 16_384),
            )
        } catch (_: Throwable) {
            return
        }
        if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
            audioRecord.release()
            return
        }
        try {
            audioRecord.startRecording()
        } catch (_: Exception) {
            audioRecord.release()
            return
        }
        recorder = audioRecord
        job = scope.launch {
            val chunk = ShortArray(2048)
            var metrics = VocalMetrics()
            var gateHigh = false
            var quietSinceMs = 0L
            var lastEmitAt = 0L
            var lastOnsetMs = 0L
            // Hysteresis + median smoothing so the meters stay calm in room noise.
            val voiceGate = VoiceGate()
            while (recorder === audioRecord) {
                val read = try {
                    audioRecord.read(chunk, 0, chunk.size)
                } catch (_: Exception) {
                    break
                }
                if (read < 0) break
                if (read == 0) continue
                metrics = VocalSignalAnalyzer.analyzeFrame(chunk, read, sampleRate, metrics)
                val now = SystemClock.elapsedRealtime()
                var sumSq = 0.0
                for (i in 0 until read) sumSq += (chunk[i].toDouble() / 32768.0) * (chunk[i].toDouble() / 32768.0)
                val rms = kotlin.math.sqrt(sumSq / read)
                val candidate = metrics.pitchHz in 75f..1000f && rms > 0.012
                val voiced = voiceGate.onFrame(metrics.pitchHz.toDouble(), rms, candidate)
                val onset = !gateHigh && rms > 0.025 && quietSinceMs > 200L && now - lastOnsetMs > 250L
                // Check the preceding silence before the loud frame clears it.
                quietSinceMs = if (rms < 0.008) quietSinceMs + read * 1_000L / sampleRate else 0L
                if (onset) {
                    lastOnsetMs = now
                    gateHigh = true
                } else if (rms < 0.015) {
                    gateHigh = false
                }
                if (now - lastEmitAt >= 40L) {
                    lastEmitAt = now
                    val sample = GymSample(
                            pitchHz = voiceGate.stableHz,
                            rmsDb = metrics.rmsDb,
                            voiced = voiced,
                            displayVoiced = voiceGate.holdsDisplay(),
                            onset = onset,
                            atMs = now,
                        )
                    withContext(Dispatchers.Main.immediate) {
                        if (recorder === audioRecord) onSample(sample)
                    }
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        val previous = recorder
        recorder = null
        previous?.let { rec ->
            runCatching { rec.stop() }
            runCatching { rec.release() }
        }
    }

    fun release() {
        stop()
        scope.cancel()
    }
}

/** Seamless looping tone player used for the Sa drone, the metronome, and Trending previews. */
class LoopPlayer {
    private var track: AudioTrack? = null

    fun playTone(freqHz: Double, seconds: Double = 2.0, volume: Float = 0.30f) {
        stop()
        val rate = AudioSpec.SAMPLE_RATE_HZ
        val cycles = (freqHz * seconds).roundToInt().coerceAtLeast(1)
        val frames = ((rate.toLong() * cycles) / freqHz).toInt().coerceAtLeast(rate)
        val buf = ByteBuffer.allocate(frames * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val t = i.toDouble() / rate
            // Correct phase: freqHz cycles per `rate` samples. The buffer spans
            // exactly `cycles` full cycles, so the static loop is seamless.
            val v = volume * sin(2.0 * PI * freqHz * i / rate) *
                (0.94 + 0.06 * sin(2.0 * PI * 0.5 * t))
            buf.putShort((v.coerceIn(-1.0, 1.0) * 32767).toInt().toShort())
        }
        startStatic(buf.array(), frames)
    }

    fun playClicks(bpm: Int, beats: Int = 4, volume: Float = 0.5f) {
        stop()
        val rate = AudioSpec.SAMPLE_RATE_HZ
        val periodFrames = (rate * 60.0 / bpm.coerceAtLeast(30)).toInt()
        val frames = periodFrames * beats
        val buf = ByteBuffer.allocate(frames * 2).order(ByteOrder.LITTLE_ENDIAN)
        val clickLen = (rate * 0.045).toInt()
        for (beat in 0 until beats) {
            val accent = beat == 0
            val amp = if (accent) volume else volume * 0.55f
            val freq = if (accent) 1_320.0 else 880.0
            for (i in 0 until clickLen) {
                val idx = beat * periodFrames + i
                if (idx >= frames) break
                val t = i.toDouble() / rate
                val v = amp * kotlin.math.exp(-t * 70.0) * sin(2.0 * PI * freq * t)
                buf.putShort(idx * 2, (v.coerceIn(-1.0, 1.0) * 32767).toInt().toShort())
            }
        }
        startStatic(buf.array(), frames)
    }

    private fun startStatic(bytes: ByteArray, frames: Int) {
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
                    .setSampleRate(AudioSpec.SAMPLE_RATE_HZ)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(bytes.size)
            .build()
        track.write(bytes, 0, bytes.size)
        track.setLoopPoints(0, frames, -1)
        track.play()
        this.track = track
    }

    fun stop() {
        track?.let { t ->
            runCatching { t.stop() }
            runCatching { t.release() }
        }
        track = null
    }
}

private val SWARA_STEPS = listOf("Sa", "Re", "Ga", "Ma", "Pa")

@Composable
fun VoiceGymRoute(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onBookClass: () -> Unit = {},
    gymProgress: FileGymProgress? = null,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val copy = LocalAppCopy.current
    var exercise by rememberSaveable { mutableStateOf(GymExercise.TUNE_SA) }
    var tonicHz by rememberSaveable { mutableDoubleStateOf(261.626) }
    var droneOn by remember { mutableStateOf(false) }
    var metronomeOn by remember { mutableStateOf(false) }
    var metronomeStartMs by remember { mutableLongStateOf(0L) }
    var micGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var micPermanentlyDenied by rememberSaveable { mutableStateOf(false) }
    var lastSample by remember { mutableStateOf<GymSample?>(null) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        micGranted = granted
        micPermanentlyDenied = !granted &&
            !com.swaralab.ui.MediaPermissions.shouldShowRationale(context, Manifest.permission.RECORD_AUDIO)
    }

    val holdTracker = remember(exercise, tonicHz) { VoiceGym.TuningHoldTracker(holdTargetMs = 1_500L) }
    var holdVerdict by remember { mutableStateOf<VoiceGym.TuningVerdict?>(null) }
    val sargamCoach = remember(exercise, tonicHz) {
        VoiceGym.SargamCoach(VoiceGym.sargamTargets(tonicHz), holdMsPerNote = 1_200L)
    }
    var sargamStep by remember { mutableStateOf<VoiceGym.SargamStep?>(null) }
    val sustainTracker = remember(exercise, tonicHz) { VoiceGym.SustainTracker() }
    var sustainLongest by remember { mutableLongStateOf(0L) }
    var sustainLogged by remember { mutableStateOf(false) }
    var beatJudge by remember {
        mutableStateOf(VoiceGym.BeatJudge(periodMs = 750L, startMs = 0L))
    }
    var beatVerdict by remember { mutableStateOf<VoiceGym.BeatVerdict?>(null) }
    var beatAccuracy by remember { mutableFloatStateOf(0f) }
    var beatOnsets by remember { mutableIntStateOf(0) }
    var quickFireRunning by remember { mutableStateOf(false) }
    var quickFireFinished by remember { mutableStateOf(false) }
    var quickFireRemainingMs by remember { mutableLongStateOf(60_000L) }
    var quickFireDeadlineMs by remember { mutableLongStateOf(0L) }
    var quickFireScore by remember { mutableIntStateOf(0) }
    var quickFireStreak by remember { mutableIntStateOf(0) }
    var quickFireTarget by remember { mutableStateOf<Double?>(null) }
    val quickFireCoach = remember(exercise, tonicHz) {
        VoiceGym.QuickFireCoach(VoiceGym.sargamTargets(tonicHz) + listOf(tonicHz * 2.0))
    }
    val slideCoach = remember(exercise, tonicHz) {
        VoiceGym.SlideCoach(lowHz = tonicHz, highHz = tonicHz * 1.5)
    }
    var slideStep by remember { mutableStateOf<VoiceGym.SlideStep?>(null) }
    var breathStart by remember { mutableLongStateOf(-1L) }
    var breathNow by remember { mutableLongStateOf(0L) }
    var breathDone by remember { mutableStateOf(false) }
    var listening by remember { mutableStateOf(true) }
    var attemptStartedAt by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var tuneSaLogged by remember { mutableStateOf(false) }
    var sargamLogged by remember { mutableStateOf(false) }
    var lastSlideReps by remember { mutableIntStateOf(0) }

    val mic = remember { MicMeter { sample -> lastSample = sample } }
    val players = remember { LoopPlayer() }

    // Only acknowledged saves unlock levels. Failed work remains queued for retry.
    val saveQueue = remember(gymProgress) { GymProgressSaveQueue(gymProgress) }
    var saveState by remember(saveQueue) { mutableStateOf(saveQueue.snapshot()) }
    val progress = saveState.progress
    val saveRequests = remember(saveQueue) {
        Channel<Unit>(Channel.CONFLATED)
    }
    val navigationScope = rememberCoroutineScope()
    var leaving by remember { mutableStateOf(false) }
    fun recordProgress(update: (GymProgress) -> GymProgress) {
        saveState = saveQueue.enqueue(update)
        saveRequests.trySend(Unit)
    }
    fun bankSustain() {
        if (exercise == GymExercise.HOLD_NOTE && sustainLongest > 0L && !sustainLogged) {
            val result = sustainLongest
            val day = java.time.LocalDate.now().toEpochDay()
            recordProgress { GymProgressBook.withSustain(it, day, result) }
            sustainLogged = true
        }
    }
    fun endQuickMatch(finished: Boolean) {
        if (quickFireRunning && quickFireScore > 0) {
            val score = quickFireScore
            val day = java.time.LocalDate.now().toEpochDay()
            recordProgress { GymProgressBook.withQuickMatch(it, day, score) }
        }
        quickFireRunning = false
        quickFireFinished = finished
        players.stop()
    }
    fun stopAll() {
        bankSustain()
        endQuickMatch(finished = false)
        mic.stop()
        listening = false
        players.stop()
        droneOn = false
        metronomeOn = false
        breathStart = -1L
    }
    fun leaveAfterSaving(action: () -> Unit) {
        if (leaving) return
        leaving = true
        stopAll()
        navigationScope.launch {
            withContext(Dispatchers.IO) { saveQueue.flush() }
            saveState = saveQueue.snapshot()
            leaving = false
            if (saveState.pendingWrites == 0) action()
        }
    }
    fun resetAttempt() {
        holdTracker.reset(); holdVerdict = null
        sargamCoach.reset(); sargamStep = null
        slideCoach.reset(); slideStep = null
        sustainTracker.reset(); sustainLongest = 0
        sustainLogged = false
        beatOnsets = 0; beatAccuracy = 0f; beatVerdict = null
        metronomeStartMs = 0L
        beatJudge = VoiceGym.BeatJudge(periodMs = 750L, startMs = 0L)
        quickFireCoach.reset(); quickFireScore = 0; quickFireStreak = 0
        quickFireRunning = false; quickFireRemainingMs = 60_000L
        quickFireDeadlineMs = 0L
        quickFireFinished = false; quickFireTarget = null
        breathStart = -1L; breathNow = 0L; breathDone = false
        tuneSaLogged = false; sargamLogged = false; lastSlideReps = 0
        lastSample = null
        attemptStartedAt = SystemClock.elapsedRealtime()
    }
    fun beginAttempt(nextExercise: GymExercise, nextTonic: Double? = null, playDrone: Boolean = false) {
        stopAll()
        resetAttempt()
        exercise = nextExercise
        nextTonic?.let { tonicHz = it }
        listening = true
        if (micGranted) mic.start(context)
        if (playDrone && nextExercise == GymExercise.TUNE_SA) {
            players.playTone(nextTonic ?: tonicHz)
            droneOn = true
        }
    }

    // Read the latest state at disposal, not the values captured at first composition.
    val latestStopAll by rememberUpdatedState { stopAll() }
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    val nowGranted = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.RECORD_AUDIO,
                    ) == PackageManager.PERMISSION_GRANTED
                    micGranted = nowGranted
                    if (nowGranted) micPermanentlyDenied = false
                }
                Lifecycle.Event.ON_STOP -> {
                    if (!com.swaralab.ui.MediaPermissions.isChangingConfigurations(context)) {
                        latestStopAll()
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    DisposableEffect(saveQueue) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val writer = scope.launch {
            for (request in saveRequests) {
                saveQueue.flush()
                withContext(Dispatchers.Main.immediate) {
                    // A new result may have arrived after the disk write completed.
                    saveState = saveQueue.snapshot()
                }
            }
        }
        writer.invokeOnCompletion { scope.cancel() }
        onDispose {
            latestStopAll()
            saveRequests.close() // Drain final sustain/round results before the writer exits.
        }
    }
    DisposableEffect(mic) {
        onDispose { mic.release() }
    }
    DisposableEffect(micGranted, listening) {
        if (micGranted && listening) mic.start(context) else mic.stop()
        onDispose { mic.stop() }
    }
    BackHandler { leaveAfterSaving(onBack) }

    // The completed run remains visible until another run is explicitly started.
    var guidedRun by remember { mutableStateOf<GuidedGymRun?>(null) }
    val levelsDone = progress.levelsDone
    val currentLevelNum = GymCurriculum.currentLevel(levelsDone.toSet())
    val displayedLevel = guidedRun?.level ?: currentLevelNum
    val levelInfo = GymCurriculum.levelByNumber(displayedLevel)
    val plan = guidedRun?.plan ?: GymCurriculum.dailyPlan(currentLevelNum)
    val guidedStep = guidedRun?.step
    fun startGuided() {
        val run = GuidedGymRun.start(currentLevelNum)
        guidedRun = run
        val first = run.step!!
        beginAttempt(first.exercise, first.tonicHz, playDrone = true)
    }
    fun stopGuided() {
        guidedRun = null
        stopAll()
        resetAttempt()
    }

    // Log at the moment of achievement, before an advancing step resets its coach.
    androidx.compose.runtime.LaunchedEffect(lastSample) {
        val sample = lastSample ?: return@LaunchedEffect
        if (!listening || sample.atMs <= attemptStartedAt) return@LaunchedEffect
        val day = java.time.LocalDate.now().toEpochDay()
        when (exercise) {
            GymExercise.TUNE_SA -> {
                val cents = if (sample.voiced) VoiceGym.centsOff(sample.pitchHz, tonicHz) else 0.0
                holdVerdict = holdTracker.onSample(sample.voiced, cents, dtMs = 40L)
                if (holdVerdict?.passed == true && !tuneSaLogged) {
                    recordProgress { GymProgressBook.withTuneSa(it, day) }
                    tuneSaLogged = true
                }
            }
            GymExercise.SARGAM -> {
                sargamStep = sargamCoach.onSample(sample.voiced, sample.pitchHz, dtMs = 40L)
                if (sargamStep?.done == true && !sargamLogged) {
                    recordProgress { GymProgressBook.withSargam(it, day) }
                    sargamLogged = true
                }
            }
            GymExercise.BEAT -> {
                if (sample.onset && metronomeOn && sample.atMs >= metronomeStartMs) {
                    val verdict = beatJudge.verdictFor(sample.atMs)
                    beatVerdict = verdict
                    beatAccuracy = beatJudge.accuracy
                    beatOnsets = beatJudge.totalOnsets
                    if (beatOnsets % 8 == 0) {
                        val accuracy = beatAccuracy
                        recordProgress { GymProgressBook.withBeat(it, day, accuracy) }
                    }
                }
            }
            GymExercise.QUICK_MATCH -> {
                if (quickFireRunning && quickFireCoach.onSample(sample.voiced, sample.pitchHz, dtMs = 40L)) {
                    quickFireScore = quickFireCoach.score
                    quickFireStreak = quickFireCoach.streak
                    quickFireTarget = quickFireCoach.currentTargetHz
                    players.playTone(quickFireCoach.currentTargetHz, seconds = 1.2, volume = 0.26f)
                }
            }
            GymExercise.SLIDE -> {
                slideStep = slideCoach.onSample(sample.voiced, sample.pitchHz, dtMs = 40L)
                val reps = slideStep?.reps ?: 0
                if (reps > lastSlideReps) {
                    recordProgress { GymProgressBook.withSlide(it, day, reps) }
                    lastSlideReps = reps
                }
            }
            GymExercise.HOLD_NOTE -> {
                val cents = if (sample.voiced) VoiceGym.centsOff(sample.pitchHz, tonicHz) else 0.0
                sustainTracker.onSample(sample.voiced, cents, dtMs = 40L)
                sustainLongest = sustainTracker.longestSteadyMs
            }
            GymExercise.BREATH -> Unit
        }
    }

    // Quick Match round timer.
    androidx.compose.runtime.LaunchedEffect(quickFireRunning, exercise, quickFireDeadlineMs) {
        if (!quickFireRunning || exercise != GymExercise.QUICK_MATCH) return@LaunchedEffect
        val deadline = quickFireDeadlineMs
        while (quickFireRunning && exercise == GymExercise.QUICK_MATCH && quickFireDeadlineMs == deadline) {
            quickFireRemainingMs = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
            if (quickFireRemainingMs == 0L) {
                endQuickMatch(finished = true)
                break
            }
            delay(100)
        }
    }

    // 4-4-4 breathing pacer.
    androidx.compose.runtime.LaunchedEffect(breathStart) {
        if (breathStart < 0) return@LaunchedEffect
        val startedAt = breathStart
        while (breathStart == startedAt) {
            val elapsed = SystemClock.elapsedRealtime() - startedAt
            breathNow = elapsed
            if (VoiceGym.BreathPacer.phaseAt(elapsed).done) {
                breathStart = -1L
                breathDone = true
                val day = java.time.LocalDate.now().toEpochDay()
                recordProgress { GymProgressBook.record(it, day) }
                break
            }
            delay(100)
        }
    }

    // Guided riyaaz: consume only this attempt's result and retain its plan snapshot.
    androidx.compose.runtime.LaunchedEffect(
        guidedRun, holdVerdict, sargamStep, slideStep, sustainLongest,
        beatOnsets, beatAccuracy, quickFireFinished, quickFireScore, breathDone,
    ) {
        val run = guidedRun ?: return@LaunchedEffect
        val advanced = run.advance(
            run.index,
            GymStepResult(
                tunePassed = holdVerdict?.passed == true,
                sargamDone = sargamStep?.done == true,
                beatOnsets = beatOnsets,
                beatAccuracy = beatAccuracy,
                quickMatchFinished = quickFireFinished,
                quickMatchScore = quickFireScore,
                slideReps = slideStep?.reps ?: 0,
                sustainMs = sustainLongest,
                breathDone = breathDone,
            ),
        )
        if (advanced == run) return@LaunchedEffect
        guidedRun = advanced
        val next = advanced.step
        if (next != null) {
            beginAttempt(next.exercise, next.tonicHz, playDrone = true)
        } else {
            stopAll()
            val day = java.time.LocalDate.now().toEpochDay()
            recordProgress { GymProgressBook.completeLevel(it, day, run.level) }
        }
    }

    BoothCanvas(intensity = 0.5f, modifier = modifier) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PageHero(
                title = "Voice Gym",
                body = "Beginner-friendly exercises: match a drone to sing in tune, climb the sargam ladder, and lock into the beat. Nothing is recorded — this is your private practice room.",
                accent = SwaraColors.Gold,
            )
            if (saveState.failure != null) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = SwaraColors.Card,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Practice progress could not be read or saved. Pending results are kept only while this screen is open; new levels are not unlocked until saving succeeds.",
                            color = SwaraColors.Rose,
                        )
                        Button(
                            onClick = { saveRequests.trySend(Unit) },
                            enabled = !leaving,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Retry saving progress") }
                        OutlinedButton(
                            onClick = { stopAll(); onBack() },
                            enabled = !leaving,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Leave — unsaved progress may be lost") }
                    }
                }
            } else if (!saveState.hasStore) {
                Text(
                    "Session-only practice: progress is not saved when you leave this screen.",
                    color = SwaraColors.Muted,
                    style = MaterialTheme.typography.bodySmall,
                )
            } else if (saveState.pendingWrites > 0) {
                Text("Saving practice progress…", color = SwaraColors.Muted)
            }
            // Curriculum ladder: done / current / locked.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                GymCurriculum.levels.forEach { lvl ->
                    val done = lvl.level in levelsDone
                    val isCurrent = lvl.level == currentLevelNum && !done
                    val locked = !GymCurriculum.isLevelUnlocked(lvl.level, levelsDone.toSet())
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = when {
                            done -> SwaraColors.Teal.copy(alpha = 0.2f)
                            isCurrent -> SwaraColors.Gold.copy(alpha = 0.22f)
                            else -> SwaraColors.Card.copy(alpha = 0.6f)
                        },
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            when {
                                done -> SwaraColors.Teal.copy(alpha = 0.5f)
                                isCurrent -> SwaraColors.Gold.copy(alpha = 0.6f)
                                else -> SwaraColors.Line
                            },
                        ),
                        modifier = Modifier.weight(1f),
                    ) {
                        Column(
                            Modifier.padding(vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = when {
                                    done -> "✓ L${lvl.level}"
                                    locked -> "🔒 L${lvl.level}"
                                    else -> "L${lvl.level}"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                color = when {
                                    done -> SwaraColors.Teal
                                    isCurrent -> SwaraColors.Gold
                                    else -> SwaraColors.Muted
                                },
                                maxLines = 1,
                            )
                            Text(
                                text = lvl.title,
                                style = MaterialTheme.typography.labelSmall,
                                color = SwaraColors.Muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            // Today's riyaaz plan card.
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = SwaraColors.Card.copy(alpha = 0.9f),
                border = androidx.compose.foundation.BorderStroke(
                    1.dp,
                    if (guidedStep != null) SwaraColors.Gold.copy(alpha = 0.5f) else SwaraColors.Line,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Today's Riyaaz · Level $displayedLevel — ${levelInfo?.title}",
                        style = MaterialTheme.typography.titleMedium,
                        color = SwaraColors.Ink,
                    )
                    Text(
                        text = levelInfo?.focus ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        color = SwaraColors.Muted,
                    )
                    Text(
                        text = "Coaching milestones, not a validated assessment or singing certification. Use headphones so playback is less likely to affect the microphone estimate.",
                        style = MaterialTheme.typography.bodySmall,
                        color = SwaraColors.Muted,
                    )
                    plan.forEachIndexed { i, step ->
                        val isDone = guidedRun?.let { i < it.index } == true
                        val isCurrent = guidedRun?.index == i
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = if (isDone) "✓" else if (isCurrent) "→" else "○",
                                style = MaterialTheme.typography.titleMedium,
                                color = if (isDone) SwaraColors.Teal else SwaraColors.Gold,
                                modifier = Modifier.width(24.dp),
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = step.exercise.label,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = SwaraColors.Ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = step.targetText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = SwaraColors.Muted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    if (guidedStep != null) {
                        val liveResult = GymStepResult(
                            tunePassed = holdVerdict?.passed == true,
                            sargamDone = sargamStep?.done == true,
                            beatOnsets = beatOnsets,
                            beatAccuracy = beatAccuracy,
                            quickMatchFinished = quickFireFinished,
                            quickMatchScore = quickFireScore,
                            slideReps = slideStep?.reps ?: 0,
                            sustainMs = sustainLongest,
                            breathDone = breathDone,
                        )
                        val hint = GymCurriculum.coachingHint(guidedStep, liveResult)
                        if (hint != null) {
                            Text(
                                text = hint,
                                style = MaterialTheme.typography.bodyMedium,
                                color = SwaraColors.Gold,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    Button(
                        onClick = { if (guidedStep != null) stopGuided() else startGuided() },
                        enabled = !leaving && (
                            guidedRun?.complete != true ||
                                (saveState.pendingWrites == 0 && saveState.failure == null)
                            ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            if (guidedStep != null) "Stop guided riyaaz"
                            else if (guidedRun?.complete == true) "Start Level $currentLevelNum practice"
                            else "Start guided riyaaz",
                        )
                    }
                }
            }
            if (guidedRun?.complete == true) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = SwaraColors.Gold.copy(alpha = 0.18f),
                    border = androidx.compose.foundation.BorderStroke(1.dp, SwaraColors.Gold.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = when {
                            saveState.failure != null ->
                                "Practice targets reached, but progress has not been saved. Retry saving to finish this run."
                            saveState.pendingWrites > 0 ->
                                "Practice targets reached. Saving this run…"
                            !saveState.hasStore ->
                                "Level ${guidedRun!!.level} practice targets reached for this session. Progress is not saved."
                            guidedRun!!.level in saveState.progress.levelsDone ->
                                GymCurriculum.completionMessage(guidedRun!!.level)
                            else -> "Practice targets reached. This level has not been saved as complete."
                        },
                        style = MaterialTheme.typography.titleMedium,
                        color = SwaraColors.Gold,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            if (guidedStep == null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GymExercise.entries.forEach { option ->
                    FilterChip(
                        selected = exercise == option,
                        onClick = {
                            guidedRun = null
                            beginAttempt(option)
                        },
                        label = { Text(option.label, maxLines = 1) },
                    )
                }
            }
            }
            if (guidedStep == null && exercise != GymExercise.BEAT && exercise != GymExercise.BREATH) {
                Text("Pick your Sa", style = MaterialTheme.typography.titleSmall, color = SwaraColors.Ink)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        "Low · A3" to 220.0,
                        "Mid · C4" to 261.626,
                        "High · D4" to 293.665,
                    ).forEach { (label, hz) ->
                        FilterChip(
                            selected = abs(tonicHz - hz) < 0.01,
                            onClick = {
                                guidedRun = null
                                beginAttempt(exercise, hz)
                            },
                            label = { Text(label, maxLines = 1) },
                        )
                    }
                }
            }
            if (!micGranted) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = SwaraColors.Card,
                    border = androidx.compose.foundation.BorderStroke(1.dp, SwaraColors.Line),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            if (micPermanentlyDenied) {
                                "Microphone access is turned off for SwaraLab. Enable it in App Settings to practice live."
                            } else {
                                "The Gym listens live through the mic. Nothing is recorded."
                            },
                            color = SwaraColors.Ink,
                        )
                        Button(
                            onClick = {
                                if (micPermanentlyDenied) {
                                    com.swaralab.ui.MediaPermissions.openAppSettings(context)
                                } else {
                                    permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(if (micPermanentlyDenied) "Open app settings" else "Allow microphone")
                        }
                    }
                }
            }

            when (exercise) {
                GymExercise.TUNE_SA -> TuneSaPanel(
                    droneOn = droneOn,
                    micGranted = micGranted,
                    sample = lastSample,
                    verdict = holdVerdict,
                    tonicHz = tonicHz,
                    onToggleDrone = {
                        listening = true
                        if (droneOn) {
                            players.stop()
                            droneOn = false
                        } else {
                            players.playTone(tonicHz)
                            droneOn = true
                        }
                    },
                    onReset = {
                        beginAttempt(exercise, tonicHz)
                    },
                )
                GymExercise.SARGAM -> SargamPanel(
                    micGranted = micGranted,
                    sample = lastSample,
                    step = sargamStep,
                    targetHz = sargamCoach.currentTargetHz,
                    tonicHz = tonicHz,
                    onHearTarget = { hz ->
                        listening = true
                        players.playTone(hz, seconds = 2.0, volume = 0.28f)
                    },
                    onReset = {
                        beginAttempt(exercise, tonicHz)
                    },
                )
                GymExercise.BEAT -> BeatPanel(
                    metronomeOn = metronomeOn,
                    micGranted = micGranted,
                    verdict = beatVerdict,
                    accuracy = beatAccuracy,
                    onsets = beatOnsets,
                    onToggle = {
                        if (metronomeOn) {
                            players.stop()
                            metronomeOn = false
                        } else {
                            metronomeStartMs = SystemClock.elapsedRealtime() + 120L
                            beatJudge = VoiceGym.BeatJudge(periodMs = 750L, startMs = metronomeStartMs)
                            beatVerdict = null; beatAccuracy = 0f; beatOnsets = 0
                            listening = true
                            players.playClicks(bpm = 80)
                            metronomeOn = true
                        }
                    },
                    onReset = {
                        beatJudge = VoiceGym.BeatJudge(periodMs = 750L, startMs = metronomeStartMs)
                        beatVerdict = null
                        beatAccuracy = 0f
                        beatOnsets = 0
                    },
                )
                GymExercise.QUICK_MATCH -> QuickMatchPanel(
                    running = quickFireRunning,
                    remainingMs = quickFireRemainingMs,
                    score = quickFireScore,
                    streak = quickFireStreak,
                    targetHz = quickFireTarget,
                    micGranted = micGranted,
                    onToggle = {
                        if (quickFireRunning) {
                            endQuickMatch(finished = false)
                        } else {
                            quickFireCoach.reset()
                            quickFireFinished = false
                            quickFireScore = 0
                            quickFireStreak = 0
                            quickFireRemainingMs = 60_000
                            quickFireDeadlineMs = SystemClock.elapsedRealtime() + 60_000L
                            quickFireTarget = quickFireCoach.currentTargetHz
                            quickFireRunning = true
                            listening = true
                            players.playTone(quickFireCoach.currentTargetHz, seconds = 1.2, volume = 0.26f)
                        }
                    },
                )
                GymExercise.SLIDE -> SlidePanel(
                    step = slideStep,
                    targetHz = slideCoach.currentTargetHz,
                    micGranted = micGranted,
                    sample = lastSample,
                    onReset = {
                        beginAttempt(exercise, tonicHz)
                    },
                )
                GymExercise.HOLD_NOTE -> HoldNotePanel(
                    longestSteadyMs = sustainLongest,
                    tonicHz = tonicHz,
                    micGranted = micGranted,
                    sample = lastSample,
                    onReset = {
                        beginAttempt(exercise, tonicHz)
                    },
                )
                GymExercise.BREATH -> BreathPanel(
                    started = breathStart >= 0,
                    elapsedMs = breathNow,
                    onStart = {
                        breathDone = false
                        breathNow = 0L
                        breathStart = SystemClock.elapsedRealtime()
                    },
                    onStop = { breathStart = -1L; breathNow = 0L; breathDone = false },
                )
            }

            Surface(
                shape = RoundedCornerShape(20.dp),
                color = SwaraColors.Card.copy(alpha = 0.9f),
                border = androidx.compose.foundation.BorderStroke(1.dp, SwaraColors.Rose.copy(alpha = 0.4f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Ready to go further?",
                        style = MaterialTheme.typography.titleMedium,
                        color = SwaraColors.Ink,
                    )
                    Text(
                        "Book a 1-on-1 class with an experienced singer — a real guru can hear what no app can.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = SwaraColors.Muted,
                    )
                    Button(
                        onClick = { leaveAfterSaving(onBookClass) },
                        enabled = !leaving,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Book a class", maxLines = 1)
                    }
                }
            }
            OutlinedButton(
                onClick = { leaveAfterSaving(onBack) },
                enabled = !leaving,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (leaving) "Saving…" else copy.back) }
        }
    }
}

@Composable
private fun TuneSaPanel(
    droneOn: Boolean,
    micGranted: Boolean,
    sample: GymSample?,
    verdict: VoiceGym.TuningVerdict?,
    tonicHz: Double,
    onToggleDrone: () -> Unit,
    onReset: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(onClick = onToggleDrone, enabled = micGranted, modifier = Modifier.fillMaxWidth()) {
            Text(if (droneOn) "Stop the Sa drone" else "Play the Sa drone")
        }
        Text(
            text = "Sing \"Sa\" and hold it inside the green band.",
            style = MaterialTheme.typography.bodyMedium,
            color = SwaraColors.Muted,
        )
        val liveCents = sample?.let { if (it.displayVoiced) VoiceGym.centsOff(it.pitchHz, tonicHz) else null }
        CentsMeter(liveCents)
        Text(
            text = when {
                liveCents == null -> "Sing into the mic — the meter moves when voice is detected."
                abs(liveCents) <= VoiceGym.DEFAULT_TOLERANCE_CENTS -> "In the green band — keep holding."
                liveCents > VoiceGym.DEFAULT_TOLERANCE_CENTS -> "A little sharp — ease the pitch down toward Sa."
                else -> "A little flat — lift the pitch up toward Sa."
            },
            style = MaterialTheme.typography.bodySmall,
            color = when {
                liveCents == null -> SwaraColors.Muted
                abs(liveCents) <= VoiceGym.DEFAULT_TOLERANCE_CENTS -> SwaraColors.Teal
                else -> SwaraColors.Gold
            },
            modifier = Modifier.fillMaxWidth(),
        )
        verdict?.let { v ->
            HoldBar(holdMs = v.holdMs, targetMs = v.holdTargetMs)
            if (v.passed) {
                Text(
                    "Practice target reached — the mic estimate stayed near Sa.",
                    color = SwaraColors.Teal,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else if ((v.bestAbsCents ?: 999.0) > 50) {
                Text(
                    "Not locking yet — start the drone, match it, then hold without sliding.",
                    color = SwaraColors.Muted,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        OutlinedButton(onClick = onReset, modifier = Modifier.fillMaxWidth()) { Text("Reset") }
    }
}

@Composable
private fun SargamPanel(
    micGranted: Boolean,
    sample: GymSample?,
    step: VoiceGym.SargamStep?,
    targetHz: Double?,
    tonicHz: Double,
    onHearTarget: (Double) -> Unit,
    onReset: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = "Climb the ladder: Sa → Re → Ga → Ma → Pa. Hold each note until it locks in.",
            style = MaterialTheme.typography.bodyMedium,
            color = SwaraColors.Muted,
        )
        val targetIndex = (step?.noteIndex ?: 0).coerceIn(0, SWARA_STEPS.lastIndex)
        Text(
            text = if (step?.done == true) "Ladder complete! 🎉" else "Sing: ${SWARA_STEPS[targetIndex]}",
            style = MaterialTheme.typography.headlineMedium,
            color = SwaraColors.Teal,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        targetHz?.let { hz ->
            OutlinedButton(onClick = { onHearTarget(hz) }, enabled = micGranted, modifier = Modifier.fillMaxWidth()) {
                Text("Hear the target note")
            }
            CentsMeter(sample?.let { s -> if (s.displayVoiced) VoiceGym.centsOff(s.pitchHz, hz) else null })
        }
        Text(
            text = "Progress: ${(step?.noteIndex ?: 0)}/${SWARA_STEPS.size}",
            style = MaterialTheme.typography.titleMedium,
            color = SwaraColors.Ink,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedButton(onClick = onReset, modifier = Modifier.fillMaxWidth()) { Text("Start over") }
    }
}

@Composable
private fun BeatPanel(
    metronomeOn: Boolean,
    micGranted: Boolean,
    verdict: VoiceGym.BeatVerdict?,
    accuracy: Float,
    onsets: Int,
    onToggle: () -> Unit,
    onReset: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(onClick = onToggle, enabled = micGranted, modifier = Modifier.fillMaxWidth()) {
            Text(if (metronomeOn) "Stop the beat" else "Start the beat (80 BPM)")
        }
        Text(
            text = "Sing a short \"ta\" exactly on every click. Listen for four counts first.",
            style = MaterialTheme.typography.bodyMedium,
            color = SwaraColors.Muted,
        )
        verdict?.let { v ->
            Text(
                text = v.describe(),
                style = MaterialTheme.typography.titleLarge,
                color = if (v.onBeat) SwaraColors.Teal else SwaraColors.Rose,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (onsets > 0) {
            Text(
                text = "On-beat accuracy: ${(accuracy * 100).roundToInt()}% over $onsets taps",
                style = MaterialTheme.typography.titleMedium,
                color = SwaraColors.Ink,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        OutlinedButton(onClick = onReset, modifier = Modifier.fillMaxWidth()) { Text("Reset score") }
    }
}

/** Horizontal in-tune meter: dot sits inside the green band when within ±35 cents. */
@Composable
private fun CentsMeter(cents: Double?) {
    Text(
        text = cents?.let { "%+.0f cents".format(it) } ?: "Listening…",
        style = MaterialTheme.typography.titleMedium,
        color = when {
            cents == null -> SwaraColors.Muted
            abs(cents) <= VoiceGym.DEFAULT_TOLERANCE_CENTS -> SwaraColors.Teal
            else -> SwaraColors.Rose
        },
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(26.dp)
            .padding(horizontal = 8.dp),
    ) {
        val centerY = size.height / 2
        drawLine(SwaraColors.Line, Offset(0f, centerY), Offset(size.width, centerY), 3f, StrokeCap.Round)
        val bandStart = size.width * 0.5f * (1f - 35f / 50f)
        val bandEnd = size.width * 0.5f * (1f + 35f / 50f)
        drawRect(
            color = SwaraColors.Teal.copy(alpha = 0.18f),
            topLeft = Offset(bandStart, 2f),
            size = androidx.compose.ui.geometry.Size(bandEnd - bandStart, size.height - 4f),
        )
        drawLine(SwaraColors.Muted, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), 2f)
        val value = cents?.coerceIn(-50.0, 50.0)
        if (value != null) {
            val x = size.width * ((value + 50.0) / 100.0).toFloat()
            drawCircle(
                color = if (abs(value) <= VoiceGym.DEFAULT_TOLERANCE_CENTS) SwaraColors.Teal else SwaraColors.Rose,
                radius = 9f,
                center = Offset(x, centerY),
            )
        }
    }
}

@Composable
private fun HoldBar(holdMs: Long, targetMs: Long) {
    androidx.compose.material3.LinearProgressIndicator(
        progress = { (holdMs.toFloat() / targetMs.coerceAtLeast(1)).coerceIn(0f, 1f) },
        modifier = Modifier.fillMaxWidth(),
        color = SwaraColors.Teal,
        trackColor = SwaraColors.Line,
    )
}

@Composable
private fun HoldNotePanel(
    longestSteadyMs: Long,
    tonicHz: Double,
    micGranted: Boolean,
    sample: GymSample?,
    onReset: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = "Breath control builds long phrases: sing a steady \"aa\" on your Sa and keep it inside the band for as long as you can.",
            style = MaterialTheme.typography.bodyMedium,
            color = SwaraColors.Muted,
        )
        Text(
            text = "Steady hold: %.1fs".format(longestSteadyMs / 1000.0),
            style = MaterialTheme.typography.headlineLarge,
            color = SwaraColors.Teal,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        CentsMeter(sample?.let { s -> if (s.displayVoiced) VoiceGym.centsOff(s.pitchHz, tonicHz) else null })
        Text(
            text = "Aim for 8+ seconds without wobbling out of the band.",
            style = MaterialTheme.typography.bodySmall,
            color = SwaraColors.Muted,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedButton(onClick = onReset, enabled = micGranted, modifier = Modifier.fillMaxWidth()) { Text("Reset") }
    }
}

@Composable
private fun QuickMatchPanel(
    running: Boolean,
    remainingMs: Long,
    score: Int,
    streak: Int,
    targetHz: Double?,
    micGranted: Boolean,
    onToggle: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Button(onClick = onToggle, enabled = micGranted, modifier = Modifier.fillMaxWidth()) {
            Text(if (running) "End the round" else "Start 60-second round")
        }
        Text(
            text = "A random note plays — sing it back before the next one. How many can you match in a minute?",
            style = MaterialTheme.typography.bodyMedium,
            color = SwaraColors.Muted,
        )
        if (running) {
            val secs = (remainingMs / 1000L).coerceAtLeast(0)
            Text(
                text = "0:%02d".format(secs),
                style = MaterialTheme.typography.headlineMedium,
                color = SwaraColors.Ink,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            targetHz?.let {
                Text(
                    text = "Match this note — sing it back now",
                    style = MaterialTheme.typography.titleMedium,
                    color = SwaraColors.Teal,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        Text(
            text = "Score: $score" + if (streak > 1) " · streak $streak" else "",
            style = MaterialTheme.typography.titleLarge,
            color = SwaraColors.Gold,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun SlidePanel(
    step: VoiceGym.SlideStep?,
    targetHz: Double,
    micGranted: Boolean,
    sample: GymSample?,
    onReset: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = "Sirens warm up the voice: glide Sa → Pa → Sa like a slow siren, no jumps, no strain.",
            style = MaterialTheme.typography.bodyMedium,
            color = SwaraColors.Muted,
        )
        val phase = step?.phase ?: VoiceGym.SlideCoach.Phase.UP
        Text(
            text = phase.instruction,
            style = MaterialTheme.typography.headlineMedium,
            color = SwaraColors.Teal,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        CentsMeter(sample?.let { s -> if (s.displayVoiced) VoiceGym.centsOff(s.pitchHz, targetHz) else null })
        Text(
            text = "Full slides completed: ${step?.reps ?: 0}",
            style = MaterialTheme.typography.titleMedium,
            color = SwaraColors.Ink,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedButton(onClick = onReset, enabled = micGranted, modifier = Modifier.fillMaxWidth()) { Text("Reset") }
    }
}

@Composable
private fun BreathPanel(
    started: Boolean,
    elapsedMs: Long,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    val phase = VoiceGym.BreathPacer.phaseAt(elapsedMs)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = "Calm the breath before you sing: inhale 4 seconds, hold 4, exhale 4. Three cycles take under a minute.",
            style = MaterialTheme.typography.bodyMedium,
            color = SwaraColors.Muted,
        )
        Button(
            onClick = if (started) onStop else onStart,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (started) "Stop" else "Start 4·4·4 breathing")
        }
        if (started && !phase.done) {
            val progressInPhase = 1f - phase.remainingMs.toFloat() / VoiceGym.BreathPacer.PHASE_MS
            Text(
                text = phase.label,
                style = MaterialTheme.typography.headlineMedium,
                color = SwaraColors.Teal,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = "${((phase.remainingMs + 999) / 1000)}s · cycle ${phase.cycle}/${VoiceGym.BreathPacer.CYCLES}",
                style = MaterialTheme.typography.titleMedium,
                color = SwaraColors.Ink,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            Canvas(
                Modifier
                    .fillMaxWidth()
                    .height(120.dp)
                    .padding(horizontal = 48.dp),
            ) {
                val stroke = 10.dp.toPx()
                drawArc(
                    color = SwaraColors.Line,
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(stroke),
                )
                drawArc(
                    color = SwaraColors.Teal,
                    startAngle = -90f,
                    sweepAngle = 360f * progressInPhase.coerceIn(0f, 1f),
                    useCenter = false,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(stroke, cap = StrokeCap.Round),
                )
            }
        }
        if (phase.done) {
            Text(
                text = "Calm and ready to sing. 🎤",
                style = MaterialTheme.typography.titleLarge,
                color = SwaraColors.Teal,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
