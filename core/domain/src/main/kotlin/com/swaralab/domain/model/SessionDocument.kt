package com.swaralab.domain.model

import com.swaralab.domain.format.SessionFormat
import kotlinx.serialization.Serializable

@Serializable
enum class SessionKind {
    PRACTICE,
    SONG,
    VIDEO,
}

enum class SingMode {
    SOLO,
    DUET,
    GROUP,
    FROM_PHONE,
    LYRICS,
}

fun defaultTitle(kind: SessionKind): String = when (kind) {
    SessionKind.PRACTICE -> "Practice"
    SessionKind.SONG -> "Song"
    SessionKind.VIDEO -> "Video"
}

@Serializable
enum class ScaleMode {
    MAJOR,
    MINOR,
    MOHANAM,
    BHAIRAV,
    YAMAN,
}

@Serializable
data class MusicalSettings(
    val tempoBpm: Double? = 80.0,
    val keyName: String? = "C",
    val mode: ScaleMode? = ScaleMode.MAJOR,
    val timeSignature: String = "4/4",
    val rangeProfileId: String? = null,
    val keyShiftSemitones: Int = 0,
    val playbackRate: Float = 1f,
    val countInEnabled: Boolean = true,
    val metronomeEnabled: Boolean = false,
    val lyricLanguage: String = "auto",
)

@Serializable
enum class GearRoute {
    UNKNOWN,
    BUILTIN_MIC,
    WIRED,
    USB,
    BLUETOOTH,
    SPEAKER,
}

@Serializable
data class GearSnapshot(
    val input: GearRoute = GearRoute.UNKNOWN,
    val output: GearRoute = GearRoute.UNKNOWN,
)

fun GearRoute.recordingSnapshot(): GearSnapshot = when (this) {
    GearRoute.SPEAKER -> GearSnapshot(input = GearRoute.BUILTIN_MIC, output = GearRoute.SPEAKER)
    GearRoute.BLUETOOTH -> GearSnapshot(input = GearRoute.BUILTIN_MIC, output = GearRoute.BLUETOOTH)
    GearRoute.UNKNOWN -> GearSnapshot()
    else -> GearSnapshot(input = this, output = this)
}

@Serializable
data class LatencyCalibration(
    val measuredRoundTripMs: Double? = null,
    val compensationMs: Double = 0.0,
    val calibratedAtEpochMs: Long? = null,
)

@Serializable
data class RightsAttestation(
    val backingImported: Boolean,
    val singerConfirmedRights: Boolean,
    val note: String = "",
    val attestedAtEpochMs: Long,
)

@Serializable
enum class TrackRole {
    BACKING,
    LEAD,
    DOUBLE,
    HARMONY,
    ADLIB,
    EXTRA,
    GUIDE,
    MIDI_SKETCH,
    METRONOME,
}

@Serializable
data class ClipState(
    val id: String,
    val sourceRelativePath: String,
    val timelineStartMs: Long,
    val sourceInMs: Long,
    val durationMs: Long,
    val label: String = "",
    val preferred: Boolean = false,
    val active: Boolean = true,
    val fadeInMs: Long = 45L,
    val fadeOutMs: Long = 45L,
    val sourceDurationMs: Long = 0L,
    val videoRelativePath: String? = null,
) {
    val usableSourceDurationMs: Long
        get() = sourceDurationMs.takeIf { it > 0L } ?: (sourceInMs + durationMs).coerceAtLeast(durationMs)
}

@Serializable
data class TrackState(
    val id: String,
    val role: TrackRole,
    val name: String,
    val gainDb: Float = 0f,
    val monitorGainDb: Float = 0f,
    val pan: Float = 0f,
    val mute: Boolean = false,
    val solo: Boolean = false,
    val chain: VocalChain? = null,
    val clips: List<ClipState> = emptyList(),
)

@Serializable
enum class LyricAlignment {
    NONE,
    MANUAL,
    LINE,
    WORD,
}

@Serializable
data class LyricWord(
    val text: String,
    val startMs: Long,
    val endMs: Long,
)

@Serializable
data class LyricLine(
    val id: String,
    val text: String,
    val startMs: Long? = null,
    val endMs: Long? = null,
    val words: List<LyricWord> = emptyList(),
)

@Serializable
data class LyricSheet(
    val rawText: String = "",
    val lines: List<LyricLine> = emptyList(),
    val alignment: LyricAlignment = LyricAlignment.NONE,
)

@Serializable
data class SectionMarker(
    val id: String,
    val name: String,
    val startMs: Long,
    val endMs: Long? = null,
)

@Serializable
enum class VocalPreset {
    RAW,
    CLOSE,
    STAGE,
    RADIO,
    BRIGHT,
    CUSTOM,
}

@Serializable
data class VocalChain(
    val preset: VocalPreset = VocalPreset.RAW,
    val enabled: Boolean = true,
    val denoise: Float = 0f,
    val noiseGate: Float = 0f,
    val breathReduction: Float = 0f,
    val deEss: Float = 0f,
    val compression: Float = 0f,
    val rider: Float = 0f,
    val backingDuckDb: Float = 0f,
    val reverb: Float = 0f,
    val delay: Float = 0f,
    val eqLowDb: Float = 0f,
    val eqPresenceDb: Float = 0f,
    val eqAirDb: Float = 0f,
    val outputGainDb: Float = 0f,
    val tone: Float = 0f,
    val pitchCorrect: Float = 0f,
    val pitchSpeed: Float = 0.45f,
    val fadeOut: Float = 0.4f,
    val thicken: Float = 0f,
    val effectAmount: Float = 1f,
) {
    companion object {
        fun preset(preset: VocalPreset): VocalChain = when (preset) {
            VocalPreset.RAW -> VocalChain(
                preset = VocalPreset.RAW,
                denoise = 0f,
                noiseGate = 0f,
                breathReduction = 0f,
                deEss = 0f,
                fadeOut = 0.2f,
            )
            VocalPreset.CLOSE -> VocalChain(
                preset = VocalPreset.CLOSE,
                denoise = 0.72f,
                noiseGate = 0.55f,
                breathReduction = 0.32f,
                deEss = 0.30f,
                compression = 0.36f,
                backingDuckDb = 2.8f,
                reverb = 0.16f,
                eqLowDb = -0.4f,
                eqPresenceDb = 1.1f,
                eqAirDb = 0.6f,
                tone = 0.08f,
                fadeOut = 0.28f,
                thicken = 0.22f,
            )
            VocalPreset.STAGE -> VocalChain(
                preset = VocalPreset.STAGE,
                denoise = 0.68f,
                noiseGate = 0.30f,
                breathReduction = 0.24f,
                deEss = 0.18f,
                compression = 0.18f,
                reverb = 0.32f,
                delay = 0.20f,
                eqLowDb = 0.5f,
                eqPresenceDb = 0.2f,
                eqAirDb = 0.7f,
                tone = -0.04f,
                fadeOut = 0.58f,
                thicken = 0.08f,
                effectAmount = 1f,
            )
            VocalPreset.RADIO -> VocalChain(
                preset = VocalPreset.RADIO,
                denoise = 0.86f,
                noiseGate = 0.62f,
                breathReduction = 0.48f,
                pitchSpeed = 0.62f,
                deEss = 0.48f,
                compression = 0.52f,
                rider = 0.36f,
                backingDuckDb = 4.2f,
                reverb = 0.14f,
                eqLowDb = -1.2f,
                eqPresenceDb = 1.5f,
                eqAirDb = 0.9f,
                tone = 0.16f,
                fadeOut = 0.24f,
                thicken = 0.16f,
            )
            VocalPreset.BRIGHT -> VocalChain(
                preset = VocalPreset.BRIGHT,
                denoise = 0.64f,
                noiseGate = 0.48f,
                breathReduction = 0.22f,
                deEss = 0.36f,
                compression = 0.28f,
                reverb = 0.12f,
                eqLowDb = -1.6f,
                eqPresenceDb = 2.2f,
                eqAirDb = 1.3f,
                tone = 0.28f,
                fadeOut = 0.22f,
                thicken = 0.10f,
            )
            VocalPreset.CUSTOM -> VocalChain(preset = VocalPreset.CUSTOM)
        }
    }
}

@Serializable
enum class PublishTarget {
    MASTER,
    REELS,
    SHORTS,
    WHATSAPP,
    SQUARE,
    LANDSCAPE,
}

@Serializable
enum class FrameFormat {
    VERTICAL,
    SQUARE,
    LANDSCAPE,
}

@Serializable
data class PublishSettings(
    val target: PublishTarget = PublishTarget.MASTER,
    val loudnessLufs: Float = -14f,
    val truePeakDbtp: Float = -1f,
    val frame: FrameFormat = FrameFormat.VERTICAL,
    val burnLyrics: Boolean = true,
    val includeCredits: Boolean = true,
)

fun PublishSettings.withTarget(target: PublishTarget): PublishSettings {
    val frame = when (target) {
        PublishTarget.SQUARE -> FrameFormat.SQUARE
        PublishTarget.LANDSCAPE -> FrameFormat.LANDSCAPE
        else -> FrameFormat.VERTICAL
    }
    return copy(
        target = target,
        frame = frame,
        loudnessLufs = when (target) {
            PublishTarget.REELS, PublishTarget.SHORTS -> -11f
            PublishTarget.WHATSAPP -> -16f
            PublishTarget.MASTER -> -14f
            else -> -13f
        },
        truePeakDbtp = when (target) {
            PublishTarget.REELS, PublishTarget.SHORTS -> -0.3f
            PublishTarget.WHATSAPP -> -2.5f
            PublishTarget.MASTER -> -1f
            else -> -0.8f
        },
    )
}

data class PixelInsets(
    val top: Int,
    val bottom: Int,
    val left: Int,
    val right: Int,
)

object SafeFrames {
    const val MASTER_WIDTH = com.swaralab.domain.config.VideoSpec.MASTER_WIDTH
    const val MASTER_HEIGHT = com.swaralab.domain.config.VideoSpec.MASTER_HEIGHT

    fun forTarget(target: PublishTarget): PixelInsets = when (target) {
        PublishTarget.REELS -> PixelInsets(top = 220, bottom = 420, left = 60, right = 140)
        PublishTarget.SHORTS -> PixelInsets(top = 160, bottom = 400, left = 60, right = 150)
        PublishTarget.WHATSAPP -> PixelInsets(top = 120, bottom = 280, left = 48, right = 48)
        PublishTarget.SQUARE -> PixelInsets(top = 48, bottom = 48, left = 48, right = 48)
        PublishTarget.LANDSCAPE -> PixelInsets(top = 60, bottom = 100, left = 48, right = 48)
        PublishTarget.MASTER -> PixelInsets(top = 160, bottom = 400, left = 60, right = 150)
    }

    fun fits(insets: PixelInsets, width: Int = MASTER_WIDTH, height: Int = MASTER_HEIGHT): Boolean {
        return insets.top >= 0 &&
            insets.bottom >= 0 &&
            insets.left >= 0 &&
            insets.right >= 0 &&
            insets.top + insets.bottom < height &&
            insets.left + insets.right < width
    }
}

@Serializable
data class SongwriterNotes(
    val memoRelativePath: String? = null,
    val midiRelativePath: String? = null,
)

@Serializable
data class PracticeStats(
    val hits: Int = 0,
    val attempts: Int = 0,
    val lowestHz: Float = 0f,
    val highestHz: Float = 0f,
    val lastScore: Int = 0,
) {
    val scorePercent: Int
        get() = if (attempts <= 0) lastScore else ((hits * 100f) / attempts).toInt().coerceIn(0, 100)
}

/**
 * Snapshot of one performance. Media bytes live beside this file in the session folder.
 * The folder is the source of truth. A database, if added later, only indexes these files.
 */
@Serializable
data class SessionDocument(
    val format: String = SessionFormat.NAME,
    val version: Int = SessionFormat.VERSION,
    val id: String,
    val title: String,
    val kind: SessionKind,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val musical: MusicalSettings = MusicalSettings(),
    val gear: GearSnapshot = GearSnapshot(),
    val latency: LatencyCalibration = LatencyCalibration(),
    val rights: RightsAttestation? = null,
    val tracks: List<TrackState> = emptyList(),
    val lyrics: LyricSheet = LyricSheet(),
    val markers: List<SectionMarker> = emptyList(),
    val chain: VocalChain = VocalChain(),
    val publish: PublishSettings = PublishSettings(),
    val songwriter: SongwriterNotes = SongwriterNotes(),
    val practice: PracticeStats = PracticeStats(),
    val playheadMs: Long = 0L,
)
