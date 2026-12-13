package com.swaralab.app.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.os.SystemClock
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.swaralab.domain.audio.VocalMetrics
import com.swaralab.domain.audio.VocalSignalAnalyzer
import com.swaralab.domain.audio.VoiceGate
import com.swaralab.domain.audio.VoiceGym
import com.swaralab.domain.learn.GymCurriculum
import com.swaralab.domain.learn.GymExercise
import com.swaralab.domain.learn.GymProgressBook
import com.swaralab.ui.BoothCanvas
import com.swaralab.ui.LocalAppCopy
import com.swaralab.ui.PageHero
import com.swaralab.ui.SwaraColors
import com.swaralab.session.FileGymProgress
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
    private var recorder: AudioRecord? = null
    private var job: Job? = null

    fun start(context: Context) {
        if (recorder != null) return
        val sampleRate = 48_000
        val minBuffer = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuffer <= 0) return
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
        recorder = audioRecord
        audioRecord.startRecording()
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
                val read = audioRecord.read(chunk, 0, chunk.size)
                if (read <= 0) continue
                metrics = VocalSignalAnalyzer.analyzeFrame(chunk, read, sampleRate, metrics)
                val now = SystemClock.elapsedRealtime()
                var sumSq = 0.0
                for (i in 0 until read) sumSq += (chunk[i].toDouble() / 32768.0) * (chunk[i].toDouble() / 32768.0)
                val rms = kotlin.math.sqrt(sumSq / read)
                val candidate = metrics.pitchHz in 75f..1000f && rms > 0.012
                val voiced = voiceGate.onFrame(metrics.pitchHz.toDouble(), rms, candidate)
                quietSinceMs = if (rms < 0.008) quietSinceMs + 43L else 0L
                val onset = !gateHigh && rms > 0.025 && quietSinceMs > 200L && now - lastOnsetMs > 250L
                if (onset) {
                    lastOnsetMs = now
                    gateHigh = true
                } else if (rms < 0.015) {
                    gateHigh = false
                }
                if (now - lastEmitAt >= 40L) {
                    lastEmitAt = now
                    onSample(
                        GymSample(
                            pitchHz = voiceGate.stableHz,
                            rmsDb = metrics.rmsDb,
                            voiced = voiced,
                            displayVoiced = voiceGate.holdsDisplay(),
                            onset = onset,
                            atMs = now,
                        ),
                    )
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        recorder?.let { rec ->
            runCatching { rec.stop() }
            rec.release()
        }
        recorder = null
    }
}

/** Seamless looping tone player used for the Sa drone, the metronome, and Trending previews. */
class LoopPlayer {
    private var track: AudioTrack? = null

    fun playTone(freqHz: Double, seconds: Double = 2.0, volume: Float = 0.30f) {
        stop()
        val rate = 48_000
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
        val rate = 48_000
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
                buf.putShort((v.coerceIn(-1.0, 1.0) * 32767).toInt().toShort())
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
                    .setSampleRate(48_000)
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
    onBookClass: () -> Unit = {},
    gymProgress: FileGymProgress? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val copy = LocalAppCopy.current
    var exercise by remember { mutableStateOf(GymExercise.TUNE_SA) }
    var tonicHz by remember { mutableStateOf(261.626) }
    var droneOn by remember { mutableStateOf(false) }
    var metronomeOn by remember { mutableStateOf(false) }
    var metronomeStartMs by remember { mutableStateOf(0L) }
    var micGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var lastSample by remember { mutableStateOf<GymSample?>(null) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> micGranted = granted }

    val holdTracker = remember(exercise, tonicHz) { VoiceGym.TuningHoldTracker(holdTargetMs = 1_500L) }
    var holdVerdict by remember(exercise, tonicHz) { mutableStateOf<VoiceGym.TuningVerdict?>(null) }
    val sargamCoach = remember(exercise, tonicHz) {
        VoiceGym.SargamCoach(VoiceGym.sargamTargets(tonicHz), holdMsPerNote = 1_200L)
    }
    var sargamStep by remember(exercise, tonicHz) { mutableStateOf<VoiceGym.SargamStep?>(null) }
    val sustainTracker = remember(exercise, tonicHz) { VoiceGym.SustainTracker() }
    var sustainLongest by remember(exercise, tonicHz) { mutableStateOf(0L) }
    val beatJudge = remember(metronomeStartMs) {
        VoiceGym.BeatJudge(periodMs = 750L, startMs = metronomeStartMs)
    }
    var beatVerdict by remember { mutableStateOf<VoiceGym.BeatVerdict?>(null) }
    var beatAccuracy by remember { mutableStateOf(0f) }
    var beatOnsets by remember { mutableStateOf(0) }
    var quickFireRunning by remember { mutableStateOf(false) }
    var quickFireRemainingMs by remember { mutableStateOf(60_000L) }
    var quickFireScore by remember { mutableStateOf(0) }
    var quickFireStreak by remember { mutableStateOf(0) }
    var quickFireTarget by remember { mutableStateOf<Double?>(null) }
    val quickFireCoach = remember(exercise, tonicHz) {
        VoiceGym.QuickFireCoach(VoiceGym.sargamTargets(tonicHz) + listOf(tonicHz * 2.0))
    }
    val slideCoach = remember(exercise, tonicHz) {
        VoiceGym.SlideCoach(lowHz = tonicHz, highHz = tonicHz * 1.5)
    }
    var slideStep by remember(exercise, tonicHz) { mutableStateOf<VoiceGym.SlideStep?>(null) }
    var breathStart by remember { mutableStateOf(-1L) }
    var breathNow by remember { mutableStateOf(0L) }

    val mic = remember { MicMeter { sample -> lastSample = sample } }
    val players = remember { LoopPlayer() }

    fun stopAll() {
        mic.stop()
        players.stop()
        droneOn = false
        metronomeOn = false
        quickFireRunning = false
        breathStart = -1L
        // Bank the sustain result before leaving the exercise.
        if (exercise == GymExercise.HOLD_NOTE && sustainLongest > 0L) {
            runCatching {
                gymProgress?.update {
                    GymProgressBook.withSustain(it, java.time.LocalDate.now().toEpochDay(), sustainLongest)
                }
            }
        }
    }

    DisposableEffect(Unit) {
        if (micGranted) mic.start(context)
        onDispose { stopAll() }
    }

    // Feed the live samples to the active exercise coach.
    val todayEpochDay = java.time.LocalDate.now().toEpochDay()
    var tuneSaLogged by remember(exercise, tonicHz) { mutableStateOf(false) }
    var sargamLogged by remember(exercise, tonicHz) { mutableStateOf(false) }
    var quickFireWasRunning by remember { mutableStateOf(false) }
    var lastSlideReps by remember(exercise, tonicHz) { mutableStateOf(0) }

    // ---- Structured curriculum (guided riyaaz) ----
    var guidedIndex by remember { mutableStateOf(-1) }
    var levelsDone by remember { mutableStateOf(listOf<Int>()) }
    var curriculumComplete by remember { mutableStateOf(false) }
    var completedLevelShown by remember { mutableStateOf(0) }
    var breathDone by remember { mutableStateOf(false) }
    val stepsDoneThisRun = remember { mutableStateOf(setOf<Int>()) }
    val currentLevelNum = GymCurriculum.currentLevel(levelsDone.toSet())
    val levelInfo = GymCurriculum.levelByNumber(currentLevelNum)
    val plan = remember(currentLevelNum) { GymCurriculum.dailyPlan(currentLevelNum) }
    val guidedStep = if (guidedIndex in plan.indices) plan[guidedIndex] else null

    androidx.compose.runtime.LaunchedEffect(Unit) {
        levelsDone = gymProgress?.load()?.levelsDone ?: emptyList()
    }
    fun startGuided() {
        guidedIndex = 0
        curriculumComplete = false
        stepsDoneThisRun.value = emptySet()
        breathDone = false
        val first = plan.first()
        exercise = first.exercise
        first.tonicHz?.let { tonicHz = it }
        holdTracker.reset(); holdVerdict = null
        sargamCoach.reset(); sargamStep = null
        slideCoach.reset(); slideStep = null
        sustainTracker.reset(); sustainLongest = 0
        beatOnsets = 0; beatAccuracy = 0f; beatVerdict = null
        quickFireCoach.reset(); quickFireScore = 0; quickFireStreak = 0
        quickFireRunning = false; quickFireRemainingMs = 60_000
        players.stop()
        if (micGranted) mic.start(context)
        if (first.exercise == GymExercise.TUNE_SA) {
            players.playTone(tonicHz)
            droneOn = true
        } else {
            droneOn = false
        }
    }
    fun stopGuided() {
        guidedIndex = -1
        curriculumComplete = false
        stepsDoneThisRun.value = emptySet()
    }
    androidx.compose.runtime.LaunchedEffect(lastSample) {
        val sample = lastSample ?: return@LaunchedEffect
        when (exercise) {
            GymExercise.TUNE_SA -> {
                val cents = if (sample.voiced) VoiceGym.centsOff(sample.pitchHz, tonicHz) else 0.0
                holdVerdict = holdTracker.onSample(sample.voiced, cents, dtMs = 40L)
            }
            GymExercise.SARGAM -> {
                sargamStep = sargamCoach.onSample(sample.voiced, sample.pitchHz, dtMs = 40L)
            }            GymExercise.BEAT -> {
                if (sample.onset && metronomeOn) {
                    val verdict = beatJudge.verdictFor(sample.atMs)
                    beatVerdict = verdict
                    beatAccuracy = beatJudge.accuracy
                    beatOnsets = beatJudge.totalOnsets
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
    androidx.compose.runtime.LaunchedEffect(quickFireRunning, exercise) {
        if (!quickFireRunning || exercise != GymExercise.QUICK_MATCH) return@LaunchedEffect
        while (quickFireRemainingMs > 0) {
            delay(100)
            quickFireRemainingMs = (quickFireRemainingMs - 100).coerceAtLeast(0)
        }
        quickFireRunning = false
        players.stop()
    }

    // 4-4-4 breathing pacer.
    androidx.compose.runtime.LaunchedEffect(breathStart) {
        if (breathStart < 0) return@LaunchedEffect
        while (true) {
            val elapsed = SystemClock.elapsedRealtime() - breathStart
            breathNow = elapsed
            if (VoiceGym.BreathPacer.phaseAt(elapsed).done) {
                breathStart = -1L
                breathDone = true
                break
            }
            delay(100)
        }
    }

    // Persist Voice Gym progress whenever an exercise is completed.
    androidx.compose.runtime.LaunchedEffect(holdVerdict) {
        if (holdVerdict?.passed == true && !tuneSaLogged) {
            tuneSaLogged = true
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                gymProgress?.update { GymProgressBook.withTuneSa(it, todayEpochDay) }
            }
        }
    }
    androidx.compose.runtime.LaunchedEffect(sargamStep) {
        if (sargamStep?.done == true && !sargamLogged) {
            sargamLogged = true
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                gymProgress?.update { GymProgressBook.withSargam(it, todayEpochDay) }
            }
        }
    }
    androidx.compose.runtime.LaunchedEffect(quickFireRunning) {
        if (quickFireWasRunning && !quickFireRunning && quickFireCoach.score > 0) {
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                gymProgress?.update { GymProgressBook.withQuickMatch(it, todayEpochDay, quickFireCoach.score) }
            }
        }
        quickFireWasRunning = quickFireRunning
    }
    androidx.compose.runtime.LaunchedEffect(beatOnsets) {
        if (beatOnsets > 0 && beatOnsets % 8 == 0) {
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                gymProgress?.update { GymProgressBook.withBeat(it, todayEpochDay, beatAccuracy) }
            }
        }
    }
    androidx.compose.runtime.LaunchedEffect(slideStep) {
        val reps = slideStep?.reps ?: 0
        if (reps > lastSlideReps) {
            lastSlideReps = reps
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                gymProgress?.update { GymProgressBook.withSlide(it, todayEpochDay, reps) }
            }
        }
    }

    // Guided riyaaz: watch each step's pass signal and advance the plan.
    androidx.compose.runtime.LaunchedEffect(
        guidedStep, guidedIndex, holdVerdict, sargamStep, slideStep, sustainLongest,
        beatOnsets, beatAccuracy, quickFireRunning, quickFireScore, breathDone,
    ) {
        val step = guidedStep ?: return@LaunchedEffect
        if (guidedIndex in stepsDoneThisRun.value) return@LaunchedEffect
        val done = when (step.exercise) {
            GymExercise.TUNE_SA -> holdVerdict?.passed == true
            GymExercise.SARGAM -> sargamStep?.done == true
            GymExercise.BEAT -> beatOnsets >= 8 && beatAccuracy >= 0.7f
            GymExercise.QUICK_MATCH -> !quickFireRunning && quickFireScore >= 8
            GymExercise.SLIDE -> (slideStep?.reps ?: 0) >= 2
            GymExercise.HOLD_NOTE -> sustainLongest >= 6_000L
            GymExercise.BREATH -> breathDone
        }
        if (!done) return@LaunchedEffect
        stepsDoneThisRun.value = stepsDoneThisRun.value + guidedIndex
        players.stop()
        val nextIndex = guidedIndex + 1
        if (nextIndex < plan.size) {
            guidedIndex = nextIndex
            val next = plan[nextIndex]
            exercise = next.exercise
            next.tonicHz?.let { tonicHz = it }
            breathDone = false
            holdTracker.reset(); holdVerdict = null
            sargamCoach.reset(); sargamStep = null
            slideCoach.reset(); slideStep = null
            sustainTracker.reset(); sustainLongest = 0
            beatOnsets = 0; beatAccuracy = 0f; beatVerdict = null
            quickFireCoach.reset(); quickFireScore = 0; quickFireStreak = 0
            quickFireRunning = false; quickFireRemainingMs = 60_000
            breathStart = -1
            players.stop()
            if (micGranted) mic.start(context)
            if (next.exercise == GymExercise.TUNE_SA) {
                players.playTone(tonicHz)
                droneOn = true
            } else {
                droneOn = false
            }
        } else {
            levelsDone = gymProgress?.update {
                GymProgressBook.completeLevel(it, todayEpochDay, currentLevelNum)
            }?.levelsDone ?: levelsDone
            completedLevelShown = currentLevelNum
            curriculumComplete = true
            guidedIndex = -1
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
                        text = "Today's Riyaaz · Level $currentLevelNum — ${levelInfo?.title}",
                        style = MaterialTheme.typography.titleMedium,
                        color = SwaraColors.Ink,
                    )
                    Text(
                        text = levelInfo?.focus ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        color = SwaraColors.Muted,
                    )
                    plan.forEachIndexed { i, step ->
                        val isDone = i < guidedIndex || (guidedIndex == -1 && i in stepsDoneThisRun.value)
                        val isCurrent = guidedIndex == i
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
                    Button(
                        onClick = { if (guidedStep != null) stopGuided() else startGuided() },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (guidedStep != null) "Stop guided riyaaz" else "Start guided riyaaz")
                    }
                }
            }
            if (curriculumComplete) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = SwaraColors.Gold.copy(alpha = 0.18f),
                    border = androidx.compose.foundation.BorderStroke(1.dp, SwaraColors.Gold.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Level $completedLevelShown complete! 🎉 Level ${completedLevelShown + 1} is unlocked — keep the streak going!",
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
                            stopAll()
                            exercise = option
                            if (micGranted) mic.start(context)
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
                                tonicHz = hz
                                players.stop()
                                droneOn = false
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
                        Text("The Gym listens live through the mic. Nothing is recorded.", color = SwaraColors.Ink)
                        Button(
                            onClick = { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Allow microphone") }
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
                        if (droneOn) {
                            players.stop()
                            droneOn = false
                        } else {
                            players.playTone(tonicHz)
                            droneOn = true
                        }
                    },
                    onReset = {
                        holdTracker.reset()
                        holdVerdict = null
                        tuneSaLogged = false
                    },
                )
                GymExercise.SARGAM -> SargamPanel(
                    micGranted = micGranted,
                    sample = lastSample,
                    step = sargamStep,
                    targetHz = sargamCoach.currentTargetHz,
                    tonicHz = tonicHz,
                    onHearTarget = { hz -> players.playTone(hz, seconds = 2.0, volume = 0.28f) },
                    onReset = {
                        players.stop()
                        sargamCoach.reset()
                        sargamStep = null
                        sargamLogged = false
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
                            players.playClicks(bpm = 80)
                            metronomeOn = true
                        }
                    },
                    onReset = {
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
                            quickFireRunning = false
                            players.stop()
                        } else {
                            quickFireCoach.reset()
                            quickFireScore = 0
                            quickFireStreak = 0
                            quickFireRemainingMs = 60_000
                            quickFireTarget = quickFireCoach.currentTargetHz
                            quickFireRunning = true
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
                        slideCoach.reset()
                        slideStep = null
                    },
                )
                GymExercise.HOLD_NOTE -> HoldNotePanel(
                    longestSteadyMs = sustainLongest,
                    tonicHz = tonicHz,
                    micGranted = micGranted,
                    sample = lastSample,
                    onReset = {
                        sustainTracker.reset()
                        sustainLongest = 0L
                    },
                )
                GymExercise.BREATH -> BreathPanel(
                    started = breathStart >= 0,
                    elapsedMs = if (breathStart >= 0) breathNow else 0L,
                    onStart = { breathStart = SystemClock.elapsedRealtime(); breathNow = 0L },
                    onStop = { breathStart = -1L },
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
                    Button(onClick = onBookClass, modifier = Modifier.fillMaxWidth()) {
                        Text("Book a class", maxLines = 1)
                    }
                }
            }
            OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text(copy.back) }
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
        CentsMeter(sample?.let { if (it.displayVoiced) VoiceGym.centsOff(it.pitchHz, tonicHz) else null })
        verdict?.let { v ->
            HoldBar(holdMs = v.holdMs, targetMs = v.holdTargetMs)
            if (v.passed) {
                Text(
                    "Held steady — that is singing in tune! ⭐",
                    color = SwaraColors.Teal,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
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
            abs(cents) <= 35 -> SwaraColors.Teal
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
                color = if (abs(value) <= 35) SwaraColors.Teal else SwaraColors.Rose,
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
