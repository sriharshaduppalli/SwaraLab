package com.swaralab.feature.studio

import com.swaralab.domain.audio.VoiceGym
import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.swaralab.domain.audio.LiveMonitorEffect
import com.swaralab.domain.audio.PitchSample
import com.swaralab.domain.audio.VocalMetrics
import com.swaralab.domain.audio.LyricHighlight
import com.swaralab.domain.audio.StageTakeState
import com.swaralab.domain.model.LyricLine
import com.swaralab.domain.port.AudioEngineError
import com.swaralab.domain.port.ErrorRecovery
import com.swaralab.domain.port.recovery
import com.swaralab.ui.AnimatedMusicBackground
import com.swaralab.ui.ErrorState
import com.swaralab.ui.LocalAppCopy
import com.swaralab.ui.PulsingRecordButton
import com.swaralab.ui.SoftGlowOrb
import com.swaralab.ui.SwaraColors
import com.swaralab.ui.VocalHearGraph
import com.swaralab.ui.VocalHearReadout
import com.swaralab.ui.boothHaptic
import com.swaralab.ui.pressScale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StageTakeScreen(
    state: StageTakeState,
    lyrics: List<LyricLine>,
    highlight: LyricHighlight,
    voiceGain: Float,
    trackGain: Float,
    currentEffect: LiveMonitorEffect = LiveMonitorEffect.None,
    durationMs: Long,
    error: AudioEngineError?,
    waveform: List<Float>,
    metrics: VocalMetrics = VocalMetrics(),
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    onSeek: (Long) -> Unit,
    onSeekLyric: (Int) -> Unit = {},
    onVoiceGain: (Float) -> Unit,
    onTrackGain: (Float) -> Unit,
    onEffectChange: (LiveMonitorEffect) -> Unit = {},
    onSave: () -> Unit,
    onKeepOnStage: () -> Unit = {},
    onShare: () -> Unit = {},
    onRetry: () -> Unit,
    onBack: () -> Unit,
    onPickTrack: () -> Unit,
    onRequestPermission: () -> Unit,
    permissionPermanentlyDenied: Boolean = false,
    punchStartMs: Long = 0L,
    onRetakeLine: (startMs: Long, endMs: Long) -> Unit = { _, _ -> },
    lyricTextScale: Float = 1f,
    onLyricTextScale: (Float) -> Unit = {},
    livePitch: PitchSample? = null,
    keyShiftSemitones: Int = 0,
    playbackRate: Float = 1f,
    showBackingShift: Boolean = false,
    backingBusy: Boolean = false,
    backingProgress: Float = 0f,
    onKeyShift: (Int) -> Unit = {},
    onPlaybackRate: (Float) -> Unit = {},
    headphoneFx: Boolean = false,
    onHeadphoneFxChange: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
    videoSlot: (@Composable () -> Unit)? = null,
) {
    when (state) {
        StageTakeState.Idle -> Unit
        is StageTakeState.Ready -> ReadyStage(
            state = state,
            onStart = onStart,
            onBack = onBack,
            showBackingShift = showBackingShift,
            keyShiftSemitones = keyShiftSemitones,
            playbackRate = playbackRate,
            onKeyShift = onKeyShift,
            onPlaybackRate = onPlaybackRate,
            backingBusy = backingBusy,
            backingProgress = backingProgress,
            modifier = modifier,
        )
        is StageTakeState.Countdown -> CountdownStage(state.beatsLeft, modifier)
        is StageTakeState.Recording -> RecordingStage(
            state = state,
            lyrics = lyrics,
            highlight = highlight,
            voiceGain = voiceGain,
            trackGain = trackGain,
            currentEffect = currentEffect,
            durationMs = durationMs,
            waveform = waveform,
            metrics = metrics,
            livePitch = livePitch,
            keyShiftSemitones = keyShiftSemitones,
            playbackRate = playbackRate,
            headphoneFx = headphoneFx,
            onHeadphoneFxChange = onHeadphoneFxChange,
            onPause = onPause,
            onStop = onStop,
            onVoiceGain = onVoiceGain,
            onTrackGain = onTrackGain,
            onEffectChange = onEffectChange,
            onSeekLyric = onSeekLyric,
            lyricTextScale = lyricTextScale,
            onLyricTextScale = onLyricTextScale,
            videoSlot = videoSlot,
            modifier = modifier,
        )
        is StageTakeState.Paused -> PausedStage(
            positionMs = state.positionMs,
            durationMs = durationMs,
            voiceGain = voiceGain,
            trackGain = trackGain,
            currentEffect = currentEffect,
            keyShiftSemitones = keyShiftSemitones,
            playbackRate = playbackRate,
            headphoneFx = headphoneFx,
            onHeadphoneFxChange = onHeadphoneFxChange,
            onResume = onResume,
            onStop = onStop,
            onVoiceGain = onVoiceGain,
            onTrackGain = onTrackGain,
            onEffectChange = onEffectChange,
            modifier = modifier,
        )
        is StageTakeState.Review -> ReviewStage(
            state = state,
            onRetakeLine = onRetakeLine,
            onSave = onSave,
            onKeepOnStage = onKeepOnStage,
            onShare = onShare,
            onRetry = onRetry,
            onBack = onBack,
            modifier = modifier,
        )
        is StageTakeState.Error -> ErrorStage(
            message = state.message,
            error = error,
            onRetry = onRetry,
            onBack = onBack,
            onPickTrack = onPickTrack,
            onRequestPermission = onRequestPermission,
            permissionPermanentlyDenied = permissionPermanentlyDenied,
            modifier = modifier,
        )
    }
}

@Composable
private fun ReadyStage(
    state: StageTakeState.Ready,
    onStart: () -> Unit,
    onBack: () -> Unit,
    showBackingShift: Boolean,
    keyShiftSemitones: Int,
    playbackRate: Float,
    onKeyShift: (Int) -> Unit,
    onPlaybackRate: (Float) -> Unit,
    backingBusy: Boolean,
    backingProgress: Float,
    modifier: Modifier,
) {
    val copy = LocalAppCopy.current
    Box(modifier.fillMaxSize()) {
        AnimatedMusicBackground(intensity = 0.85f)
        SoftGlowOrb(modifier = Modifier.align(Alignment.TopEnd).offset(x = 40.dp, y = (-60).dp))
        SoftGlowOrb(
            color = SwaraColors.Gold,
            modifier = Modifier.align(Alignment.BottomStart).offset(x = (-40).dp, y = 80.dp),
        )
        TextButton(
            onClick = onBack,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Text(copy.back, color = SwaraColors.Ink)
        }
        Column(
            Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                state.draft.track?.title ?: "Ready to sing",
                style = MaterialTheme.typography.headlineLarge,
                color = SwaraColors.Ink,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(20.dp))
            KeyTempoControls(
                semitones = keyShiftSemitones,
                tempo = playbackRate,
                onSemitonesChange = onKeyShift,
                onTempoChange = onPlaybackRate,
            )
            if (showBackingShift) {
                Text(
                    "Backing uses this key and speed when you sing.",
                    color = SwaraColors.Muted,
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            Spacer(Modifier.height(36.dp))
            if (backingBusy) {
                CircularProgressIndicator(
                    progress = { backingProgress.coerceIn(0f, 1f) },
                    color = SwaraColors.Teal,
                    modifier = Modifier.size(36.dp),
                )
                Text(
                    "Processing track…",
                    color = SwaraColors.Muted,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 8.dp, bottom = 16.dp),
                )
            }
            PulsingRecordButton(
                onClick = { if (!backingBusy) onStart() },
                label = "Sing",
                color = SwaraColors.Teal,
            )
        }
    }
}

@Composable
private fun KeyTempoControls(
    semitones: Int,
    tempo: Float,
    onSemitonesChange: (Int) -> Unit,
    onTempoChange: (Float) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Text(
            "Key: ${if (semitones > 0) "+" else ""}$semitones",
            color = SwaraColors.Ink,
            style = MaterialTheme.typography.titleSmall,
        )
        Slider(
            value = semitones.toFloat(),
            onValueChange = { onSemitonesChange(it.roundToInt()) },
            valueRange = -6f..6f,
            steps = 11,
        )
        Text(
            "Tempo: ${"%.1f".format(tempo)}x",
            color = SwaraColors.Ink,
            style = MaterialTheme.typography.titleSmall,
        )
        Slider(
            value = tempo,
            onValueChange = onTempoChange,
            valueRange = 0.5f..1.5f,
        )
    }
}

@Composable
private fun KeyTempoReadoutBadge(
    semitones: Int,
    tempo: Float,
) {
    if (semitones == 0 && kotlin.math.abs(tempo - 1f) < 0.01f) return
    Text(
        text = "Key ${if (semitones > 0) "+" else ""}$semitones · Tempo ${"%.2f".format(tempo)}x",
        color = SwaraColors.Muted,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(bottom = 8.dp),
    )
}

@Composable
private fun CountdownStage(beatsLeft: Int, modifier: Modifier) {
    val scale by animateFloatAsState(
        targetValue = 1f + (4 - beatsLeft).coerceIn(0, 3) * 0.04f,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "count-scale",
    )
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        AnimatedMusicBackground(intensity = 1f)
        Text(
            text = "$beatsLeft",
            modifier = Modifier.scale(scale),
            style = MaterialTheme.typography.displayLarge.copy(fontSize = 112.sp, fontWeight = FontWeight.Bold),
            color = SwaraColors.Teal,
        )
    }
}

@Composable
private fun RecordingStage(
    state: StageTakeState.Recording,
    lyrics: List<LyricLine>,
    highlight: LyricHighlight,
    voiceGain: Float,
    trackGain: Float,
    currentEffect: LiveMonitorEffect,
    durationMs: Long,
    waveform: List<Float>,
    metrics: VocalMetrics,
    livePitch: PitchSample?,
    keyShiftSemitones: Int,
    playbackRate: Float,
    headphoneFx: Boolean,
    onHeadphoneFxChange: (Boolean) -> Unit,
    onPause: () -> Unit,
    onStop: () -> Unit,
    onVoiceGain: (Float) -> Unit,
    onTrackGain: (Float) -> Unit,
    onEffectChange: (LiveMonitorEffect) -> Unit,
    onSeekLyric: (Int) -> Unit,
    lyricTextScale: Float = 1f,
    onLyricTextScale: (Float) -> Unit = {},
    videoSlot: (@Composable () -> Unit)?,
    modifier: Modifier,
) {
    var showEffects by remember { mutableStateOf(false) }
    val view = LocalView.current
    val copy = LocalAppCopy.current
    val total = durationMs.coerceAtLeast(1L)
    val currentIndex = highlight.lineIndex.coerceAtLeast(state.lyricIndex)
    Box(modifier.fillMaxSize()) {
        AnimatedMusicBackground(intensity = 0.8f + state.voiceLevel * 0.5f, voiceLevel = state.voiceLevel)
        SoftGlowOrb(modifier = Modifier.align(Alignment.TopEnd).offset(x = 40.dp, y = (-60).dp))
        SoftGlowOrb(
            color = SwaraColors.Gold,
            modifier = Modifier.align(Alignment.BottomStart).offset(x = (-40).dp, y = 80.dp),
        )
        Column(
            Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(36.dp))
            Text(
                text = "${formatDuration(state.positionMs)} / ${formatDuration(total)}",
                style = MaterialTheme.typography.titleMedium,
                color = SwaraColors.Ink,
            )
            LinearProgressIndicator(
                progress = { (state.positionMs.toFloat() / total).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(3.dp).clip(CircleShape).alpha(0.85f),
                color = SwaraColors.Teal,
                trackColor = SwaraColors.Line,
            )
            if (videoSlot != null) {
                Box(Modifier.fillMaxWidth().height(140.dp).padding(vertical = 8.dp)) { videoSlot() }
            }
            Spacer(Modifier.weight(1f))
            PitchVisualizer(
                sample = livePitch,
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
            )
            KeyTempoReadoutBadge(
                semitones = keyShiftSemitones,
                tempo = playbackRate,
            )
            LyricsCenterView(
                lyrics = lyrics,
                currentIndex = currentIndex,
                progress = highlight.progressInLine,
                wordIndex = highlight.wordIndex,
                positionMs = state.positionMs,
                emptyText = copy.emptyLyrics,
                allLabel = copy.allLyrics,
                onSeekLine = onSeekLyric,
                textScale = lyricTextScale,
                onTextScale = onLyricTextScale,
                showTextScale = true,
            )
            Spacer(Modifier.weight(1f))
            VocalHearGraph(
                readout = VocalHearReadout(
                    waveform = if (metrics.waveformHistory.isNotEmpty()) metrics.waveformHistory else waveform,
                    pitchHistory = metrics.pitchHistory,
                    bass = metrics.bassLevel,
                    mid = metrics.midLevel,
                    air = metrics.trebleLevel,
                    rmsDb = metrics.rmsDb,
                    pitchHz = metrics.pitchHz,
                    noteName = metrics.noteName,
                    swaraName = metrics.swaraName,
                    cents = metrics.centsOffset,
                    active = true,
                ),
                title = "Voice, pitch, and tone",
            )
            Spacer(Modifier.height(24.dp))
            Row(
                modifier = Modifier.fillMaxWidth().alpha(0.92f),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "FX",
                    color = SwaraColors.Ink,
                    modifier = Modifier
                        .pressScale()
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(SwaraColors.Card.copy(alpha = 0.75f))
                        .clickable { showEffects = true }
                        .semantics { contentDescription = copy.effects }
                        .padding(16.dp),
                    style = MaterialTheme.typography.labelLarge,
                    textAlign = TextAlign.Center,
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(88.dp)
                        .pressScale(0.94f)
                        .clip(CircleShape)
                        .background(SwaraColors.Card.copy(alpha = 0.85f))
                        .semantics { contentDescription = copy.stop }
                        .clickable {
                            view.boothHaptic(HapticFeedbackConstants.LONG_PRESS)
                            onStop()
                        },
                ) {
                    RadialVoice(level = state.voiceLevel, history = waveform, modifier = Modifier.size(88.dp))
                    Text("■", color = SwaraColors.Rose, style = MaterialTheme.typography.headlineMedium)
                }
                Text(
                    "‖",
                    color = SwaraColors.Ink,
                    modifier = Modifier
                        .pressScale()
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(SwaraColors.Card.copy(alpha = 0.75f))
                        .clickable {
                            view.boothHaptic()
                            onPause()
                        }
                        .semantics { contentDescription = "Pause recording" }
                        .padding(16.dp),
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(36.dp))
        }
        EffectsSheet(
            visible = showEffects,
            currentEffect = currentEffect,
            voiceGain = voiceGain,
            trackGain = trackGain,
            headphoneFx = headphoneFx,
            onHeadphoneFxChange = onHeadphoneFxChange,
            onEffectChange = onEffectChange,
            onVoiceGain = onVoiceGain,
            onTrackGain = onTrackGain,
            onDismiss = { showEffects = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PausedStage(
    positionMs: Long,
    durationMs: Long,
    voiceGain: Float,
    trackGain: Float,
    currentEffect: LiveMonitorEffect,
    keyShiftSemitones: Int,
    playbackRate: Float,
    headphoneFx: Boolean,
    onHeadphoneFxChange: (Boolean) -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    onVoiceGain: (Float) -> Unit,
    onTrackGain: (Float) -> Unit,
    onEffectChange: (LiveMonitorEffect) -> Unit,
    modifier: Modifier,
) {
    var showEffects by remember { mutableStateOf(false) }
    val view = LocalView.current
    Box(modifier.fillMaxSize()) {
        AnimatedMusicBackground(intensity = 0.55f)
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            "Paused · ${formatDuration(positionMs)} / ${formatDuration(durationMs.coerceAtLeast(1L))}",
            color = SwaraColors.Ink,
            style = MaterialTheme.typography.titleMedium,
        )
        Spacer(Modifier.height(12.dp))
        KeyTempoReadoutBadge(
            semitones = keyShiftSemitones,
            tempo = playbackRate,
        )
        Spacer(Modifier.height(16.dp))
        OutlinedButton(onClick = { showEffects = true }) { Text("Effects") }
        Button(
            onClick = {
                view.boothHaptic()
                onResume()
            },
        ) { Text("Resume") }
        TextButton(onClick = onStop) { Text("Stop") }
        EffectsSheet(
            visible = showEffects,
            currentEffect = currentEffect,
            voiceGain = voiceGain,
            trackGain = trackGain,
            headphoneFx = headphoneFx,
            onHeadphoneFxChange = onHeadphoneFxChange,
            onEffectChange = onEffectChange,
            onVoiceGain = onVoiceGain,
            onTrackGain = onTrackGain,
            onDismiss = { showEffects = false },
        )
    }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EffectsSheet(
    visible: Boolean,
    currentEffect: LiveMonitorEffect,
    voiceGain: Float,
    trackGain: Float,
    headphoneFx: Boolean,
    onHeadphoneFxChange: (Boolean) -> Unit,
    onEffectChange: (LiveMonitorEffect) -> Unit,
    onVoiceGain: (Float) -> Unit,
    onTrackGain: (Float) -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SwaraColors.Card.copy(alpha = 0.94f),
    ) {
        EffectsPanel(
            currentEffect = currentEffect,
            onEffectChange = onEffectChange,
            voiceGain = voiceGain,
            onVoiceGainChange = onVoiceGain,
            trackGain = trackGain,
            onTrackGainChange = onTrackGain,
            headphoneFx = headphoneFx,
            onHeadphoneFxChange = onHeadphoneFxChange,
        )
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
internal fun PitchVisualizer(
    sample: PitchSample?,
    modifier: Modifier = Modifier,
) {
    val voiced = sample != null &&
        sample.frequencyHz > 70f &&
        sample.confidence >= 0.6f &&
        sample.centsOffset != null
    val lineColor = SwaraColors.Line
    val goodColor = SwaraColors.Teal
    val warnColor = SwaraColors.Gold
    val offColor = SwaraColors.Rose
    Canvas(modifier.height(72.dp).fillMaxWidth()) {
        val centerY = size.height / 2
        drawLine(
            color = lineColor,
            start = Offset(0f, centerY),
            end = Offset(size.width, centerY),
            strokeWidth = 2f,
        )
        if (!voiced) return@Canvas
        val cents = sample!!.centsOffset!!.coerceIn(-50f, 50f)
        val offsetY = (cents / 50f) * (size.height / 2) * -1f
        val x = size.width * 0.7f
        drawCircle(
            color = when {
                abs(cents) < 15 -> goodColor
                abs(cents) < VoiceGym.DEFAULT_TOLERANCE_CENTS -> warnColor
                else -> offColor
            },
            radius = 12f,
            center = Offset(x, centerY + offsetY),
        )
    }
}

@Composable
private fun ScoreBar(label: String, value: Float) {
    Column(Modifier.padding(vertical = 8.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, color = SwaraColors.Ink, style = MaterialTheme.typography.bodyMedium)
            Text(
                "${value.toInt()}",
                color = SwaraColors.Ink,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            )
        }
        Spacer(Modifier.height(4.dp))
        LinearProgressIndicator(
            progress = { (value / 100f).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().height(8.dp).clip(CircleShape),
            color = when {
                value >= 75 -> SwaraColors.Teal
                value >= 50 -> SwaraColors.Gold
                else -> SwaraColors.Rose
            },
            trackColor = SwaraColors.Line,
        )
    }
}

@Composable
private fun ReviewStage(
    state: StageTakeState.Review,
    onRetakeLine: (startMs: Long, endMs: Long) -> Unit,
    onSave: () -> Unit,
    onKeepOnStage: () -> Unit,
    onShare: () -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier,
) {
    val copy = LocalAppCopy.current
    val view = LocalView.current
    val detailed = state.detailed
    val check by animateFloatAsState(
        targetValue = 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow),
        label = "keep-check",
    )
    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Start,
        ) {
            TextButton(onClick = onBack) { Text(copy.back, color = SwaraColors.Ink) }
        }
        Box(Modifier.size(72.dp).scale(check), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(72.dp)) {
                drawCircle(SwaraColors.Teal.copy(alpha = 0.18f))
                drawCircle(
                    color = SwaraColors.Teal,
                    radius = size.minDimension * 0.42f,
                    style = Stroke(width = 4.dp.toPx()),
                )
            }
            Text("✓", color = SwaraColors.Teal, style = MaterialTheme.typography.headlineLarge)
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = if (state.analyzing || (detailed?.voicedFrames ?: 0) == 0) {
                "—"
            } else {
                "${(detailed?.overall ?: state.score ?: 0f).toInt()}"
            },
            style = MaterialTheme.typography.displayLarge,
            color = MaterialTheme.colorScheme.primary,
        )
        Text("Vocal indicators", color = SwaraColors.Muted)
        Text(
            "Reference-free estimates, not song or lyric correctness. Pitch measures closeness to the nearest semitone.",
            color = SwaraColors.Muted,
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
        )
        Text(
            text = formatDuration(state.durationMs),
            color = SwaraColors.Muted,
            style = MaterialTheme.typography.bodySmall,
        )
        if (state.analyzing && detailed == null) {
            Spacer(Modifier.height(24.dp))
            CircularProgressIndicator(color = SwaraColors.Teal, modifier = Modifier.size(32.dp))
            Text(
                "Analyzing…",
                color = SwaraColors.Muted,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        if (detailed != null) {
            Spacer(Modifier.height(20.dp))
            if (detailed.voicedFrames == 0) {
                Text(
                    if (detailed.observedFrames == 0) "No audio frames available to analyze."
                    else "No confident voice detected. These indicators cannot assess this take.",
                    color = SwaraColors.Muted,
                )
            }
            ScoreBar(
                if (detailed.scaleAware) {
                    "Scale fit (${detailed.keyName ?: "key"})"
                } else {
                    "Semitone proximity"
                },
                detailed.pitchAccuracy,
            )
            ScoreBar(if (detailed.timingUsesLyrics) "Voice near lyric starts" else "Voiced-frame coverage", detailed.timing)
            ScoreBar("Local pitch steadiness", detailed.stability)
            if (detailed.sections.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                Text(
                    "Sections",
                    style = MaterialTheme.typography.titleMedium,
                    color = SwaraColors.Ink,
                    modifier = Modifier.fillMaxWidth(),
                )
                detailed.sections.forEach { section ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            "${section.name}  ${formatDuration(section.startMs)}–${formatDuration(section.endMs)}",
                            color = SwaraColors.Ink,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            "${if (detailed.scaleAware) "Scale" else "Semitone"} ${section.pitch.toInt()} · Voice ${section.timing.toInt()}",
                            color = SwaraColors.Muted,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            if (detailed.lines.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                Text(
                    "Line report",
                    style = MaterialTheme.typography.titleMedium,
                    color = SwaraColors.Ink,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    if (detailed.scaleAware) {
                        "Observed audio only. Line indicators combine scale fit in ${detailed.keyName ?: "key"} and voiced coverage. Tap a line to save this take and re-record that window."
                    } else {
                        "Observed audio only. Line indicators combine semitone proximity and voiced coverage. Tap a line to save this take and re-record that window."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = SwaraColors.Muted,
                    modifier = Modifier.fillMaxWidth(),
                )
                detailed.lines.forEach { line ->
                    val endMs = minOf(line.endMs, state.durationMs)
                    val tappable = !state.analyzing && line.startMs >= 0L && endMs > line.startMs
                    val label = if (line.voicedRatio == 0f) "No voice" else "Voice ${(line.voicedRatio * 100).toInt()}%"
                    val tint = when {
                        line.voicedRatio == 0f -> SwaraColors.Muted
                        line.overall >= 85f -> SwaraColors.Teal
                        line.overall >= 65f -> SwaraColors.Gold
                        else -> SwaraColors.Rose
                    }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = SwaraColors.Card.copy(alpha = 0.7f),
                        border = androidx.compose.foundation.BorderStroke(1.dp, SwaraColors.Line),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .let { if (tappable) it.clickable { onRetakeLine(line.startMs, endMs) } else it },
                    ) {
                        Row(
                            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${line.lineIndex + 1}",
                                style = MaterialTheme.typography.labelLarge,
                                color = SwaraColors.Muted,
                            )
                            Text(
                                text = line.text.ifBlank { "—" },
                                style = MaterialTheme.typography.bodyMedium,
                                color = SwaraColors.Ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium,
                                color = tint,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "${line.overall.toInt()}",
                                style = MaterialTheme.typography.labelLarge,
                                color = SwaraColors.Muted,
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(20.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedButton(
                onClick = {
                    view.boothHaptic()
                    onSave()
                },
                modifier = Modifier.weight(1f).heightIn(min = 52.dp),
            ) {
                Text(copy.keepAndMix)
            }
            Button(
                onClick = {
                    view.boothHaptic()
                    onShare()
                },
                modifier = Modifier.weight(1f).heightIn(min = 52.dp),
            ) {
                Text(copy.shareTake)
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onKeepOnStage) { Text(copy.keepTake) }
            TextButton(onClick = onRetry) { Text("Try again") }
        }
    }
}

@Composable
private fun ErrorStage(
    message: String,
    error: AudioEngineError?,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    onPickTrack: () -> Unit,
    onRequestPermission: () -> Unit,
    permissionPermanentlyDenied: Boolean = false,
    modifier: Modifier,
) {
    val recovery = error?.recovery() ?: ErrorRecovery.RETRY
    val retry = when (recovery) {
        ErrorRecovery.PERMISSION -> (if (permissionPermanentlyDenied) "Open app settings" else "Grant permission") to onRequestPermission
        ErrorRecovery.PICK_TRACK -> "Choose another track" to onPickTrack
        ErrorRecovery.FREE_SPACE -> "Retry after freeing space" to onRetry
        ErrorRecovery.RESTART -> "Restart" to onRetry
        ErrorRecovery.RETRY -> "Retry" to onRetry
    }
    ErrorState(
        title = "Recording error",
        message = message,
        retryLabel = retry.first,
        onRetry = retry.second,
        secondaryLabel = "Back",
        onSecondary = onBack,
        fillMax = true,
        modifier = modifier,
    )
}

@Composable
fun AnimatedLyricLine(
    text: String,
    isActive: Boolean,
    progress: Float = 0f,
    wordIndex: Int = -1,
    words: List<String> = emptyList(),
    textScale: Float = 1f,
) {
    val scale by animateFloatAsState(
        targetValue = if (isActive) 1.08f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioLowBouncy),
        label = "lyricScale",
    )
    val color by animateColorAsState(
        targetValue = if (isActive) SwaraColors.Teal else SwaraColors.Muted,
        label = "lyricColor",
    )
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        if (isActive && words.isNotEmpty()) {
            Text(
                text = buildAnnotatedWordLine(words, wordIndex),
                fontSize = (36 * textScale).sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                    },
            )
        } else {
            Text(
                text = text,
                fontSize = (if (isActive) 36.sp else 22.sp) * textScale,
                fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                color = color,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                    },
            )
        }
        if (isActive) {
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { progress.coerceIn(0.08f, 1f) },
                modifier = Modifier
                    .width(120.dp)
                    .height(3.dp)
                    .clip(CircleShape),
                color = SwaraColors.Teal,
                trackColor = SwaraColors.Line,
            )
        }
    }
}

private fun buildAnnotatedWordLine(words: List<String>, wordIndex: Int): androidx.compose.ui.text.AnnotatedString {
    return androidx.compose.ui.text.buildAnnotatedString {
        words.forEachIndexed { index, word ->
            if (index > 0) append(' ')
            val active = index == wordIndex || (wordIndex < 0 && index == 0 && words.size == 1)
            pushStyle(
                androidx.compose.ui.text.SpanStyle(
                    color = if (active) SwaraColors.Gold else SwaraColors.Teal,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold,
                ),
            )
            append(word)
            pop()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LyricsCenterView(
    lyrics: List<LyricLine>,
    currentIndex: Int,
    progress: Float,
    wordIndex: Int = -1,
    positionMs: Long = 0L,
    emptyText: String = "Sing. Add words after this take if you want.",
    allLabel: String = "All lyrics",
    onSeekLine: (Int) -> Unit = {},
    textScale: Float = 1f,
    onTextScale: (Float) -> Unit = {},
    showTextScale: Boolean = false,
) {
    var showAll by remember { mutableStateOf(false) }
    if (lyrics.isEmpty()) {
        Text(
            emptyText,
            color = SwaraColors.Muted,
            textAlign = TextAlign.Center,
        )
        return
    }
    val index = currentIndex.coerceIn(0, lyrics.lastIndex)
    val firstStartMs = lyrics.firstOrNull()?.startMs
    val nextLine = lyrics.getOrNull(index + 1)
    val breakWaitMs = nextLine?.startMs
        ?.takeIf { it > positionMs }
        ?.let { it - positionMs }
        ?: 0L
    // Countdown before the first line (intro) and after long instrumental
    // breaks — the two moments karaoke singers miss their entry most.
    val entryWaitMs = when {
        index == 0 && firstStartMs != null && firstStartMs > positionMs -> firstStartMs - positionMs
        breakWaitMs in 3_500L..12_000L -> breakWaitMs
        else -> 0L
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.pointerInput(lyrics.size) {
            detectVerticalDragGestures { _, dragAmount ->
                if (dragAmount < -28f) showAll = true
            }
        },
    ) {
        if (entryWaitMs in 400L..12_000L) {
            val secsLeft = ((entryWaitMs + 999L) / 1_000L).coerceAtLeast(1L)
            Text(
                text = "Sing in ${secsLeft}s…",
                color = SwaraColors.Gold,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
        }
        if (showTextScale) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = { onTextScale((textScale - 0.1f).coerceIn(0.8f, 1.8f)) },
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp),
                ) { Text("A−", style = MaterialTheme.typography.labelLarge, color = SwaraColors.Muted) }
                Text(
                    text = "${(textScale * 100).roundToInt()}%",
                    style = MaterialTheme.typography.labelMedium,
                    color = SwaraColors.Muted,
                )
                TextButton(
                    onClick = { onTextScale((textScale + 0.1f).coerceIn(0.8f, 1.8f)) },
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp),
                ) { Text("A+", style = MaterialTheme.typography.labelLarge, color = SwaraColors.Muted) }
            }
        }
        lyrics.getOrNull(index - 1)?.let { line ->
            Text(
                line.text,
                color = SwaraColors.Muted.copy(alpha = 0.65f),
                fontSize = (18 * textScale).sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSeekLine(index - 1) },
            )
        }
        lyrics.getOrNull(index)?.let { line ->
            Box(Modifier.clickable { onSeekLine(index) }) {
                val paintWords = when {
                    line.words.isNotEmpty() -> line.words.map { it.text }
                    else -> line.text.split(Regex("\\s+")).filter { it.isNotBlank() }
                }
                val paintIndex = when {
                    line.words.isNotEmpty() -> wordIndex
                    paintWords.isEmpty() -> -1
                    else -> (progress.coerceIn(0f, 0.999f) * paintWords.size).toInt()
                        .coerceIn(0, paintWords.lastIndex)
                }
                AnimatedLyricLine(
                    text = line.text,
                    isActive = true,
                    progress = progress,
                    wordIndex = paintIndex,
                    words = paintWords,
                    textScale = textScale,
                )
            }
        }
        lyrics.getOrNull(index + 1)?.let { line ->
            Text(
                line.text,
                color = SwaraColors.Muted,
                fontSize = (20 * textScale).sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSeekLine(index + 1) },
            )
        }
        lyrics.getOrNull(index + 2)?.let { line ->
            Text(
                line.text,
                color = SwaraColors.Muted.copy(alpha = 0.45f),
                fontSize = (16 * textScale).sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSeekLine(index + 2) },
            )
        }
        TextButton(onClick = { showAll = true }) {
            Text(allLabel, color = SwaraColors.Ink)
        }
    }
    if (showAll) {
        ModalBottomSheet(
            onDismissRequest = { showAll = false },
            containerColor = SwaraColors.Card.copy(alpha = 0.96f),
        ) {
            LyricsList(
                lyrics = lyrics,
                currentIndex = index,
                progress = progress,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(420.dp)
                    .padding(bottom = 24.dp),
                onSeekLine = { lineIndex ->
                    onSeekLine(lineIndex)
                    showAll = false
                },
            )
        }
    }
}

@Composable
fun LyricsList(
    lyrics: List<LyricLine>,
    currentIndex: Int,
    modifier: Modifier = Modifier,
    progress: Float = 0f,
    onSeekLine: (Int) -> Unit = {},
) {
    val listState = rememberLazyListState()
    LaunchedEffect(currentIndex) {
        if (currentIndex >= 0) {
            runCatching { listState.animateScrollToItem(currentIndex.coerceAtMost(lyrics.lastIndex.coerceAtLeast(0))) }
        }
    }
    if (lyrics.isEmpty()) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(LocalAppCopy.current.emptyLyrics, color = SwaraColors.Muted, textAlign = TextAlign.Center)
        }
        return
    }
    LazyColumn(
        modifier = modifier,
        state = listState,
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        itemsIndexed(lyrics) { index, line ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .clickable { onSeekLine(index) }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedLyricLine(
                    text = line.text,
                    isActive = index == currentIndex,
                    progress = progress,
                )
            }
        }
    }
}

@Composable
fun VoiceBars(
    level: Float,
    history: List<Float>,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier) {
        val bars = 32
        val width = size.width / bars
        repeat(bars) { i ->
            val sample = history.getOrNull(history.size - bars + i) ?: level
            val height = size.height * sample.coerceIn(0.04f, 1f)
            drawRect(
                color = SwaraColors.Teal,
                topLeft = Offset(i * width, size.height - height),
                size = Size(width * 0.62f, height),
            )
        }
    }
}

@Composable
private fun RadialVoice(
    level: Float,
    history: List<Float>,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier) {
        val ticks = 28
        val cx = size.width / 2f
        val cy = size.height / 2f
        val inner = size.minDimension * 0.32f
        val outer = size.minDimension * 0.48f
        repeat(ticks) { i ->
            val sample = history.getOrNull(history.size - ticks + i) ?: level
            val len = inner + (outer - inner) * sample.coerceIn(0.12f, 1f)
            val angle = (i / ticks.toFloat()) * Math.PI.toFloat() * 2f - (Math.PI.toFloat() / 2f)
            drawLine(
                color = SwaraColors.Teal.copy(alpha = 0.85f),
                start = Offset(cx + cos(angle) * inner, cy + sin(angle) * inner),
                end = Offset(cx + cos(angle) * len, cy + sin(angle) * len),
                strokeWidth = 3.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
        drawCircle(
            color = SwaraColors.Teal.copy(alpha = 0.22f),
            radius = inner * (0.92f + level * 0.18f),
            style = Stroke(width = 2.dp.toPx()),
        )
    }
}
