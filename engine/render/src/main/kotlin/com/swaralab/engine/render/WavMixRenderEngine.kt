package com.swaralab.engine.render

import com.swaralab.domain.config.AudioSpec
import com.swaralab.domain.config.ShareLimits
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.swaralab.domain.audio.PcmWarp
import com.swaralab.domain.audio.VocalCancel
import com.swaralab.domain.audio.WavPcm
import com.swaralab.domain.audio.VocalMixProcessor
import com.swaralab.domain.layout.SessionLayout
import com.swaralab.domain.model.ClipState
import com.swaralab.domain.model.PublishTarget
import com.swaralab.domain.model.SessionDocument
import com.swaralab.domain.model.TrackRole
import com.swaralab.domain.port.ExportKind
import com.swaralab.domain.port.ExportRequest
import com.swaralab.domain.port.ExportResult
import com.swaralab.domain.port.InstrumentalResult
import com.swaralab.domain.port.MixPreview
import com.swaralab.domain.port.RenderEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.lang.ref.SoftReference
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Mixes all unmuted vocal parts with the imported backing track (MP3/M4A/WAV/OGG),
 * applies vocal sync offset (`latency.compensationMs`), per-track volume (`gainDb`),
 * continuous vocal chain DSP (`denoise`, `compression`, `reverb`, `delay`),
 * automatic backing ducking (`backingDuckDb`), and peak normalization.
 */
class WavMixRenderEngine(
    private val projectsRoot: File,
) : RenderEngine {
    private enum class StemRetention {
        MASTER_ONLY,
        VOCALS_ONLY,
        BACKING_ONLY,
        ALL_STEMS,
    }

    private data class WarpedBackingEntry(
        val key: String,
        val leftPcm16: ShortArray,
        val rightPcm16: ShortArray,
    )

    @Volatile
    private var cachedWarpedBacking: SoftReference<WarpedBackingEntry>? = null

    /**
     * Drops the warped-backing cache. The low-memory killer does not wait for a
     * GC to clear soft references, so the app releases it when the OS asks.
     */
    fun releaseCaches() {
        cachedWarpedBacking = null
    }

    override suspend fun export(
        document: SessionDocument,
        request: ExportRequest,
        onProgress: (Float) -> Unit,
    ): ExportResult =
        withContext(Dispatchers.IO) {
            // CameraMixMuxer starts at the source video's beginning; slicing only
            // the audio would export the wrong picture and break synchronization.
            if (request.kind == ExportKind.VIDEO &&
                (request.clipStartMs > 0L || request.clipDurationMs > 0L)
            ) {
                return@withContext ExportResult.Waiting(
                    "Camera video clip trimming is not supported yet. Export a lyric video for this clip, " +
                        "or clear the clip window and export the full camera video.",
                )
            }
            val exportDocument = ExportEncodingPolicy.documentForTarget(document, request.target)
            val sessionFolder = File(projectsRoot, document.id)
            val targetSampleRate = AudioSpec.SAMPLE_RATE_HZ
            onProgress(0.05f)

            val retention = when (request.kind) {
                ExportKind.VOCALS -> StemRetention.VOCALS_ONLY
                ExportKind.BACKING -> StemRetention.BACKING_ONLY
                ExportKind.STEMS -> StemRetention.ALL_STEMS
                ExportKind.MIX,
                ExportKind.COMPACT,
                ExportKind.VIDEO,
                ExportKind.LYRIC_VIDEO,
                -> StemRetention.MASTER_ONLY
            }
            val rawStereo = renderStereo(
                document = exportDocument,
                sessionFolder = sessionFolder,
                targetSampleRate = targetSampleRate,
                retention = retention,
            ) ?: return@withContext ExportResult.Waiting(
                "Record at least one vocal take on the Sing stage before mixing.",
            )
            val stereo = sliceStereoWindow(rawStereo, targetSampleRate, request.clipStartMs, request.clipDurationMs)
            onProgress(0.45f)

            val safeTitle = document.title
                .lowercase()
                .replace(Regex("[^a-z0-9]+"), "-")
                .trim('-')
                .ifBlank { "song" }
            val referenceFrames = when (request.kind) {
                ExportKind.VOCALS -> stereo.vocalLeft.size
                ExportKind.BACKING -> stereo.backingLeft?.size ?: stereo.left.size
                else -> stereo.left.size
            }
            val durationMs = ((referenceFrames * 1000L) / targetSampleRate).coerceAtLeast(1L)
            when (request.kind) {
                ExportKind.VOCALS -> {
                    val fileName = "$safeTitle-vocals.wav"
                    val relativePath = SessionLayout.exportFile(fileName)
                    val outFile = File(sessionFolder, relativePath).also { it.parentFile?.mkdirs() }
                    writePcm16StereoWav(outFile, targetSampleRate, stereo.vocalLeft, stereo.vocalRight)
                    ExportResult.Written(relativePath = relativePath, durationMs = durationMs)
                }
                ExportKind.BACKING -> {
                    if (stereo.backingLeft == null) {
                        ExportResult.Waiting("Add a backing track before exporting the instrumental stem.")
                    } else {
                        val fileName = "$safeTitle-backing.wav"
                        val relativePath = SessionLayout.exportFile(fileName)
                        val outFile = File(sessionFolder, relativePath).also { it.parentFile?.mkdirs() }
                        writePcm16StereoWav(
                            outFile,
                            targetSampleRate,
                            stereo.backingLeft,
                            stereo.backingRight ?: stereo.backingLeft,
                        )
                        ExportResult.Written(relativePath = relativePath, durationMs = durationMs)
                    }
                }
                ExportKind.COMPACT -> {
                    val fileName = "$safeTitle-${request.target.name.lowercase()}.m4a"
                    val relativePath = SessionLayout.exportFile(fileName)
                    val outFile = File(sessionFolder, relativePath).also { it.parentFile?.mkdirs() }
                    // This is our export budget, not a claim about a service's current limits.
                    val sizeCap = if (request.target == PublishTarget.WHATSAPP) ShareLimits.WHATSAPP_MAX_BYTES else null
                    var compactError: String? = null
                    if (CompactAudioEncoder.writeAacM4a(
                            outFile, targetSampleRate, stereo.left, stereo.right, maxBytes = sizeCap,
                            onError = { compactError = it },
                            onProgress = { onProgress(0.45f + it * 0.54f) },
                        )) {
                        ExportResult.Written(relativePath = relativePath, durationMs = durationMs)
                    } else {
                        ExportResult.Waiting(compactError ?: "Could not encode compact audio on this device.")
                    }
                }
                ExportKind.VIDEO -> {
                    val fileName = "$safeTitle-${request.target.name.lowercase()}.mp4"
                    val relativePath = SessionLayout.exportFile(fileName)
                    val outFile = File(sessionFolder, relativePath).also { it.parentFile?.mkdirs() }
                    val cameraFile = cameraFileForMix(document, sessionFolder)
                    val audioSidecar = File(sessionFolder, SessionLayout.exportFile("$safeTitle-video-audio.m4a"))
                    val cameraMuxed = if (cameraFile.isFile &&
                        CompactAudioEncoder.writeAacM4a(audioSidecar, targetSampleRate, stereo.left, stereo.right)
                    ) {
                        CameraMixMuxer.mux(cameraFile, audioSidecar, outFile)
                    } else {
                        false
                    }
                    audioSidecar.delete()
                    if (cameraMuxed) {
                        ExportResult.Written(
                            relativePath = relativePath,
                            durationMs = durationMs,
                            videoRelativePath = relativePath,
                        )
                    } else {
                        ExportResult.Waiting("Sing a camera take on the Video stage first, or export a lyric card.")
                    }
                }
                ExportKind.LYRIC_VIDEO -> {
                    val fileName = "$safeTitle-lyric-card.mp4"
                    val relativePath = SessionLayout.exportFile(fileName)
                    val outFile = File(sessionFolder, relativePath).also { it.parentFile?.mkdirs() }
                    // Remove audio sidecars left behind by earlier failed attempts.
                    File(sessionFolder, SessionLayout.EXPORTS).listFiles().orEmpty()
                        .filter { it.isFile && it.name == "${outFile.nameWithoutExtension}-audio.m4a" }
                        .forEach { runCatching { it.delete() } }
                    var lyricError: String? = null
                    if (LyricVideoRenderer.writeMp4(
                            outFile = outFile,
                            document = exportDocument,
                            left = stereo.left,
                            right = stereo.right,
                            sampleRate = targetSampleRate,
                            clipOffsetMs = request.clipStartMs.coerceAtLeast(0L),
                            score = bestTakeScore(sessionFolder),
                            onError = { lyricError = it },
                            onProgress = { onProgress(0.45f + it * 0.54f) },
                        )
                    ) {
                        ExportResult.Written(
                            relativePath = relativePath,
                            durationMs = durationMs,
                            videoRelativePath = relativePath,
                        )
                    } else {
                        ExportResult.Waiting(
                            lyricError ?: "Could not render the lyric card on this device.",
                        )
                    }
                }
                ExportKind.MIX -> {
                    val fileName = "$safeTitle-${request.target.name.lowercase()}.wav"
                    val relativePath = SessionLayout.exportFile(fileName)
                    val outFile = File(sessionFolder, relativePath).also { it.parentFile?.mkdirs() }
                    writePcm16StereoWav(outFile, targetSampleRate, stereo.left, stereo.right)
                    ExportResult.Written(relativePath = relativePath, durationMs = durationMs)
                }
                ExportKind.STEMS -> {
                    val stems = request.stems
                    val mixRel = SessionLayout.exportFile("$safeTitle-mix.wav")
                    if (stems.mix) {
                        writePcm16StereoWav(
                            File(sessionFolder, mixRel).also { it.parentFile?.mkdirs() },
                            targetSampleRate,
                            stereo.left,
                            stereo.right,
                        )
                    }
                    if (stems.vocals) {
                        writePcm16StereoWav(
                            File(sessionFolder, SessionLayout.exportFile("$safeTitle-vocals.wav")),
                            targetSampleRate,
                            stereo.vocalLeft,
                            stereo.vocalRight,
                        )
                    }
                    if (stems.backing && stereo.backingLeft != null) {
                        writePcm16StereoWav(
                            File(sessionFolder, SessionLayout.exportFile("$safeTitle-backing.wav")),
                            targetSampleRate,
                            stereo.backingLeft,
                            stereo.backingRight ?: stereo.backingLeft,
                        )
                    }
                    if (stems.leadDry) {
                        val lead = document.tracks.firstOrNull { it.role == TrackRole.LEAD }
                        if (lead != null) {
                            val dry = mixVocalTracks(
                                document,
                                sessionFolder,
                                targetSampleRate,
                                onlyTrackId = lead.id,
                                dry = true,
                            )
                            if (dry != null) {
                                writePcm16StereoWav(
                                    File(sessionFolder, SessionLayout.exportFile("$safeTitle-lead-dry.wav")),
                                    targetSampleRate,
                                    dry.first,
                                    dry.second,
                                )
                            }
                        }
                    }
                    if (stems.layers) {
                        writeLayerStems(document, sessionFolder, targetSampleRate, safeTitle)
                    }
                    val primary = when {
                        stems.mix -> mixRel
                        stems.vocals -> SessionLayout.exportFile("$safeTitle-vocals.wav")
                        stems.leadDry -> SessionLayout.exportFile("$safeTitle-lead-dry.wav")
                        else -> mixRel
                    }
                    ExportResult.Written(relativePath = primary, durationMs = durationMs)
                }
            }.also { if (it is ExportResult.Written) onProgress(1f) }
        }

    override suspend fun preview(document: SessionDocument, maxDurationMs: Long): MixPreview? =
        withContext(Dispatchers.IO) {
            val sessionFolder = File(projectsRoot, document.id)
            val stereo = renderStereo(document, sessionFolder, AudioSpec.SAMPLE_RATE_HZ, maxDurationMs) ?: return@withContext null
            MixPreview(left = stereo.left, right = stereo.right, sampleRate = AudioSpec.SAMPLE_RATE_HZ)
        }

    override suspend fun writeMonitorBed(document: SessionDocument, destination: File): Boolean =
        withContext(Dispatchers.IO) {
            val sessionFolder = File(projectsRoot, document.id)
            val stereo = renderStereo(document, sessionFolder, AudioSpec.SAMPLE_RATE_HZ, monitor = true) ?: return@withContext false
            destination.parentFile?.mkdirs()
            writePcm16StereoWav(destination, AudioSpec.SAMPLE_RATE_HZ, stereo.left, stereo.right)
            destination.isFile && destination.length() > 44L
        }

    override suspend fun writeInstrumental(source: File, destination: File): InstrumentalResult =
        withContext(Dispatchers.IO) {
            val stereo = decodeAudioFileToStereo48k(source, AudioSpec.SAMPLE_RATE_HZ)
                ?: return@withContext InstrumentalResult.Failed("Could not read that song.")
            val made = VocalCancel.apply(stereo.first, stereo.second, AudioSpec.SAMPLE_RATE_HZ)
            destination.parentFile?.mkdirs()
            writePcm16StereoWav(destination, AudioSpec.SAMPLE_RATE_HZ, made.left, made.right)
            val durationMs = ((made.left.size * 1000L) / AudioSpec.SAMPLE_RATE_HZ.toLong()).coerceAtLeast(1L)
            InstrumentalResult.Written(durationMs = durationMs, mostlyMono = made.mostlyMono)
        }

    override suspend fun transcodeToWav48k(source: File, destination: File): Long =
        withContext(Dispatchers.IO) {
            val stereo = decodeAudioFileToStereo48k(source, AudioSpec.SAMPLE_RATE_HZ)
                ?: return@withContext 0L
            destination.parentFile?.mkdirs()
            writePcm16StereoWav(destination, AudioSpec.SAMPLE_RATE_HZ, stereo.first, stereo.second)
            ((stereo.first.size * 1000L) / AudioSpec.SAMPLE_RATE_HZ.toLong()).coerceAtLeast(0L)
        }

    private data class StereoMix(
        val left: FloatArray,
        val right: FloatArray,
        val vocalLeft: FloatArray,
        val vocalRight: FloatArray,
        val backingLeft: FloatArray?,
        val backingRight: FloatArray?,
    )

    /** Best scored take in this session, for the lyric-video score badge. */
    private fun bestTakeScore(sessionFolder: File): Float? {
        val index = File(sessionFolder, SessionLayout.TAKE_INDEX)
        if (!index.isFile) return null
        val text = runCatching { index.readText() }.getOrDefault("")
        val matches = Regex("\"score\"\\s*:\\s*([0-9]+(?:\\.[0-9]+)?)").findAll(text)
        val best = matches.mapNotNull { it.groupValues[1].toFloatOrNull() }.maxOrNull() ?: return null
        return if (best > 0f) best else null
    }

    private fun sliceStereoWindow(
        source: StereoMix,
        sampleRate: Int,
        clipStartMs: Long,
        clipDurationMs: Long,
    ): StereoMix {
        if (clipStartMs <= 0L && clipDurationMs <= 0L) return source
        val total = min(source.left.size, source.right.size)
        if (total <= 0) return source
        val startIdx = ((clipStartMs.coerceAtLeast(0L) * sampleRate) / 1000L).toInt().coerceIn(0, (total - 1).coerceAtLeast(0))
        val endIdx = if (clipDurationMs > 0L) {
            (startIdx + ((clipDurationMs * sampleRate) / 1000L).toInt()).coerceIn(startIdx + 1, total)
        } else {
            total
        }
        fun cut(arr: FloatArray?): FloatArray? {
            if (arr == null || arr.isEmpty()) return arr
            val s = startIdx.coerceIn(0, arr.size)
            val e = endIdx.coerceIn(s, arr.size)
            val sliced = arr.copyOfRange(s, e)
            val fadeSamples = ((sampleRate * 35) / 1000).coerceAtMost(sliced.size / 4)
            for (i in 0 until fadeSamples) {
                val g = i.toFloat() / fadeSamples.coerceAtLeast(1)
                sliced[i] *= g
                sliced[sliced.lastIndex - i] *= g
            }
            return sliced
        }
        return StereoMix(
            left = cut(source.left) ?: source.left,
            right = cut(source.right) ?: source.right,
            vocalLeft = cut(source.vocalLeft) ?: source.vocalLeft,
            vocalRight = cut(source.vocalRight) ?: source.vocalRight,
            backingLeft = cut(source.backingLeft),
            backingRight = cut(source.backingRight),
        )
    }

    private fun renderStereo(
        document: SessionDocument,
        sessionFolder: File,
        targetSampleRate: Int,
        maxDurationMs: Long = 0L,
        monitor: Boolean = false,
        retention: StemRetention = StemRetention.MASTER_ONLY,
    ): StereoMix? {
        val maxFrames = if (maxDurationMs > 0L) {
            ((maxDurationMs * targetSampleRate) / 1000L).toInt().coerceAtLeast(1)
        } else {
            Int.MAX_VALUE
        }
        val mixed = mixVocalTracks(
            document = document,
            sessionFolder = sessionFolder,
            sampleRate = targetSampleRate,
            maxTimelineFrames = maxFrames,
        )
        var vocalL = mixed?.first ?: FloatArray(0)
        var vocalR = mixed?.second ?: FloatArray(0)
        if (maxDurationMs > 0L) {
            if (vocalL.size > maxFrames) vocalL = vocalL.copyOf(maxFrames)
            if (vocalR.size > maxFrames) vocalR = vocalR.copyOf(maxFrames)
        }
        val vocalFrames = min(vocalL.size, vocalR.size)
        if (retention == StemRetention.VOCALS_ONLY && vocalFrames > 0) {
            return StereoMix(
                left = vocalL,
                right = vocalR,
                vocalLeft = vocalL,
                vocalRight = vocalR,
                backingLeft = null,
                backingRight = null,
            )
        }

        val backingTrack = document.tracks.firstOrNull { it.role == TrackRole.BACKING && !it.mute }
        val backingClip = backingTrack?.clips?.lastOrNull()
        var backingL: FloatArray? = null
        var backingR: FloatArray? = null
        if (backingTrack != null && backingClip != null) {
            val backingFile = File(sessionFolder, backingClip.sourceRelativePath)
            if (backingFile.isFile) {
                val semitones = document.musical.keyShiftSemitones
                val tempo = document.musical.playbackRate.coerceIn(0.5f, 1.5f)
                val gain = dbToLinear(backingTrack.gainDb)
                val pan = backingTrack.pan.coerceIn(-1f, 1f)
                val gL = gain * if (pan <= 0f) 1f else 1f - pan
                val gR = gain * if (pan >= 0f) 1f else 1f + pan
                val warped = loadWarpedBacking(
                    backingFile = backingFile,
                    targetSampleRate = targetSampleRate,
                    semitones = semitones,
                    tempo = tempo,
                    maxFrames = maxFrames,
                )
                if (warped != null) {
                    val outLen = min(warped.first.size, maxFrames)
                    backingL = FloatArray(outLen) { i -> warped.first[i] * gL }
                    backingR = FloatArray(outLen) { i -> warped.second[i] * gR }
                }
            }
        }

        val totalSamples = when {
            backingL != null && vocalFrames > 0 -> {
                max(vocalFrames, min(backingL.size, vocalFrames + targetSampleRate * 3))
            }
            backingL != null -> backingL.size
            else -> vocalFrames
        }
        if (totalSamples <= 0) return null
        if (retention == StemRetention.BACKING_ONLY) {
            val empty = FloatArray(0)
            return StereoMix(
                left = backingL ?: empty,
                right = backingR ?: empty,
                vocalLeft = empty,
                vocalRight = empty,
                backingLeft = backingL,
                backingRight = backingR,
            )
        }

        // When callers only need the stereo master (MIX, COMPACT, LYRIC_VIDEO, VIDEO, preview),
        // sum in-place into vocalL/vocalR when lengths match and drop stem references immediately
        // so long 15-minute kritis hold 2 FloatArrays instead of 6.
        val reuseVocalBuffers = retention == StemRetention.MASTER_ONLY &&
            vocalL.size == totalSamples &&
            vocalR.size == totalSamples
        val masterL = if (reuseVocalBuffers) vocalL else FloatArray(totalSamples)
        val masterR = if (reuseVocalBuffers) vocalR else FloatArray(totalSamples)
        val duckLinear = dbToLinear(-abs(document.chain.backingDuckDb))
        var env = 0f
        for (i in 0 until totalSamples) {
            val vL = if (i < vocalL.size) vocalL[i] else 0f
            val vR = if (i < vocalR.size) vocalR[i] else 0f
            val vMag = max(abs(vL), abs(vR))
            env = if (vMag > env) env + 0.012f * (vMag - env) else env * 0.9994f
            val duckAmount = if (env > 0.04f) ((env - 0.04f) * 7f).coerceIn(0f, 1f) else 0f
            val currentDuck = 1f - duckAmount * (1f - duckLinear)
            if (backingL != null && backingR != null && i < backingL.size && i < backingR.size) {
                masterL[i] = vL + backingL[i] * currentDuck
                masterR[i] = vR + backingR[i] * currentDuck
            } else {
                masterL[i] = vL
                masterR[i] = vR
            }
        }
        if (!monitor) {
            VocalMixProcessor.finishMasterStereo(
                masterL,
                masterR,
                targetLufs = document.publish.loudnessLufs,
                truePeakDbtp = document.publish.truePeakDbtp,
            )
        } else {
            for (i in masterL.indices) {
                masterL[i] = masterL[i].coerceIn(-1f, 1f)
                masterR[i] = masterR[i].coerceIn(-1f, 1f)
            }
        }
        return if (retention == StemRetention.MASTER_ONLY) {
            val empty = FloatArray(0)
            StereoMix(masterL, masterR, empty, empty, null, null)
        } else {
            StereoMix(masterL, masterR, vocalL, vocalR, backingL, backingR)
        }
    }

    private fun loadWarpedBacking(
        backingFile: File,
        targetSampleRate: Int,
        semitones: Int,
        tempo: Float,
        maxFrames: Int,
    ): Pair<FloatArray, FloatArray>? {
        val tempoMilli = (tempo * 1000f).roundToInt()
        val cacheKey = "${backingFile.absolutePath}|${backingFile.length()}|${backingFile.lastModified()}|$targetSampleRate|$semitones|$tempoMilli"
        cachedWarpedBacking?.get()?.let { hit ->
            if (hit.key == cacheKey) {
                val n = min(min(hit.leftPcm16.size, hit.rightPcm16.size), maxFrames)
                val l = FloatArray(n) { i -> hit.leftPcm16[i] / 32768f }
                val r = FloatArray(n) { i -> hit.rightPcm16[i] / 32768f }
                return l to r
            }
        }

        // For short Mix Previews (maxFrames < Int.MAX_VALUE), decode only the needed window
        // instead of stalling on a full 3-15 minute song before the singer hears 8-15 seconds.
        val isWindowedPreview = maxFrames < Int.MAX_VALUE
        val maxDecodeTargetFrames = if (isWindowedPreview) {
            ((maxFrames.toLong() * tempoMilli) / 1000L + targetSampleRate)
                .coerceAtMost(Int.MAX_VALUE.toLong())
                .toInt()
        } else {
            Int.MAX_VALUE
        }
        val decoded = decodeAudioFileToStereo48k(
            file = backingFile,
            targetRate = targetSampleRate,
            maxTargetFrames = maxDecodeTargetFrames,
        ) ?: return null

        val warpedL = PcmWarp.shiftAndStretch(decoded.first, semitones, tempo)
            .also { highPassInPlace(it, targetSampleRate) }
        val warpedR = PcmWarp.shiftAndStretch(decoded.second, semitones, tempo)
            .also { highPassInPlace(it, targetSampleRate) }

        // Cache full-song warped backing in compact 16-bit PCM (half the RAM of FloatArray)
        // behind a SoftReference so repeat previews, preset toggles, and stem exports are instant.
        if (!isWindowedPreview && warpedL.isNotEmpty() && warpedL.size == warpedR.size) {
            val l16 = ShortArray(warpedL.size) { i ->
                (warpedL[i].coerceIn(-1f, 1f) * 32767f).roundToInt().coerceIn(-32767, 32767).toShort()
            }
            val r16 = ShortArray(warpedR.size) { i ->
                (warpedR[i].coerceIn(-1f, 1f) * 32767f).roundToInt().coerceIn(-32767, 32767).toShort()
            }
            cachedWarpedBacking = SoftReference(WarpedBackingEntry(cacheKey, l16, r16))
            // Return exactly what a later cache hit would return so exports stay bit-identical.
            return FloatArray(l16.size) { i -> l16[i] / 32768f } to FloatArray(r16.size) { i -> r16[i] / 32768f }
        }
        return warpedL to warpedR
    }

    private fun highPassInPlace(samples: FloatArray, sampleRate: Int) {
        // 24 Hz subsonic DC blocker preserves backing kick & bass while removing DC offset
        val rc = 1.0 / (2.0 * Math.PI * 24.0)
        val dt = 1.0 / sampleRate
        val a = (rc / (rc + dt)).toFloat()
        var prevX = samples.firstOrNull() ?: return
        var prevY = 0f
        for (i in samples.indices) {
            val x = samples[i]
            val y = a * (prevY + x - prevX)
            samples[i] = y
            prevX = x
            prevY = y
        }
    }

    private fun mixVocalTracks(
        document: SessionDocument,
        sessionFolder: File,
        sampleRate: Int,
        onlyTrackId: String? = null,
        dry: Boolean = false,
        maxTimelineFrames: Int = Int.MAX_VALUE,
    ): Pair<FloatArray, FloatArray>? {
        val anySolo = document.tracks.any { it.role != TrackRole.BACKING && it.solo && !it.mute }
        val shiftSamples = ((document.latency.compensationMs / 1000.0) * sampleRate).toInt()
        val placed = mutableListOf<Triple<Int, FloatArray, FloatArray>>()
        var latestEnd = 0
        for (track in document.tracks) {
            if (onlyTrackId != null) {
                if (track.id != onlyTrackId) continue
            } else {
                if (track.role == TrackRole.BACKING || track.mute) continue
                if (anySolo && !track.solo) continue
            }
            if (track.role == TrackRole.BACKING) continue
            val trackGain = if (dry) 1f else dbToLinear(track.gainDb)
            val pan = if (dry) 0f else track.pan.coerceIn(-1f, 1f)
            val gL = trackGain * if (pan <= 0f) 1f else 1f - pan
            val gR = trackGain * if (pan >= 0f) 1f else 1f + pan
            val chosen = clipsForMix(track.clips)
            for (clip in chosen) {
                val start = ((clip.timelineStartMs * sampleRate) / 1000L).toInt().coerceAtLeast(0)
                if (maxTimelineFrames < Int.MAX_VALUE && start + shiftSamples >= maxTimelineFrames) {
                    continue
                }
                val file = File(sessionFolder, clip.sourceRelativePath)
                if (!file.isFile || file.length() <= 44L) continue
                val maxSourceFramesNeeded = if (maxTimelineFrames < Int.MAX_VALUE) {
                    val clipWindowFrames = (maxTimelineFrames - (start + shiftSamples)).coerceAtLeast(1) + sampleRate / 2
                    val sourceInFrames = ((clip.sourceInMs * sampleRate) / 1000L).toInt().coerceAtLeast(0)
                    (sourceInFrames.toLong() + clipWindowFrames).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                } else {
                    Int.MAX_VALUE
                }
                val pcm = readPcm16MonoWav(file, maxTargetFrames = maxSourceFramesNeeded) ?: continue
                if (pcm.isEmpty()) continue
                val croppedRaw = cropClip(pcm, sampleRate, clip)
                if (croppedRaw.isEmpty()) continue
                val cropped = if (maxTimelineFrames < Int.MAX_VALUE) {
                    val maxClipLen = (maxTimelineFrames - (start + shiftSamples)).coerceAtLeast(1) + sampleRate / 2
                    if (croppedRaw.size > maxClipLen) croppedRaw.copyOf(maxClipLen) else croppedRaw
                } else {
                    croppedRaw
                }
                val floats = FloatArray(cropped.size) { idx -> cropped[idx] / 32768f }
                val chain = track.chain ?: document.chain
                val stereo = if (dry) {
                    floats to floats.copyOf()
                } else {
                    VocalMixProcessor.applyChain(
                        floats,
                        sampleRate,
                        chain,
                        keyName = document.musical.keyName,
                        mode = document.musical.mode,
                    )
                    VocalMixProcessor.spreadStereo(floats, sampleRate, chain)
                }
                for (i in stereo.first.indices) {
                    stereo.first[i] *= gL
                    stereo.second[i] *= gR
                }
                placed += Triple(start, stereo.first, stereo.second)
                latestEnd = max(latestEnd, start + stereo.first.size)
            }
        }
        if (placed.isEmpty()) return null
        val rawN = (latestEnd + max(0, shiftSamples)).coerceAtLeast(1)
        val n = min(rawN, maxTimelineFrames).coerceAtLeast(1)
        val left = FloatArray(n)
        val right = FloatArray(n)
        for ((start, bufL, bufR) in placed) {
            val frames = min(bufL.size, bufR.size)
            for (i in 0 until frames) {
                val destIdx = i + start + shiftSamples
                if (destIdx in left.indices) {
                    left[destIdx] += bufL[i]
                    right[destIdx] += bufR[i]
                }
            }
        }
        return left to right
    }

    private fun writeLayerStems(
        document: SessionDocument,
        sessionFolder: File,
        sampleRate: Int,
        safeTitle: String,
    ) {
        for (track in document.tracks) {
            if (track.role == TrackRole.BACKING || track.clips.isEmpty()) continue
            val layer = mixVocalTracks(document, sessionFolder, sampleRate, onlyTrackId = track.id) ?: continue
            val slug = track.name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifBlank { track.role.name.lowercase() }
            writePcm16StereoWav(
                File(sessionFolder, SessionLayout.exportFile("$safeTitle-$slug.wav")),
                sampleRate,
                layer.first,
                layer.second,
            )
        }
    }

    private fun clipsForMix(clips: List<ClipState>): List<ClipState> {
        val live = clips.filter { it.active }
        val preferred = live.filter { it.preferred }
        return preferred.ifEmpty { live }
    }

    private fun cameraFileForMix(document: SessionDocument, sessionFolder: File): File {
        val voiceClips = document.tracks
            .filter { it.role != TrackRole.BACKING }
            .flatMap { clipsForMix(it.clips) }
        val bound = voiceClips.mapNotNull { it.videoRelativePath }
            .map { File(sessionFolder, it) }
            .firstOrNull { it.isFile }
        if (bound != null) return bound
        val legacy = File(sessionFolder, SessionLayout.performanceVideo())
        if (legacy.isFile) return legacy
        return sessionFolder.resolve(SessionLayout.VIDEO)
            .listFiles()
            ?.filter { it.isFile && it.extension.equals("mp4", ignoreCase = true) }
            ?.maxByOrNull { it.lastModified() }
            ?: legacy
    }

    private fun cropClip(pcm: ShortArray, sampleRate: Int, clip: ClipState): ShortArray {
        val start = ((clip.sourceInMs * sampleRate) / 1000L).toInt().coerceIn(0, pcm.size)
        val wanted = ((clip.durationMs * sampleRate) / 1000L).toInt().coerceAtLeast(1)
        val end = (start + wanted).coerceAtMost(pcm.size)
        if (end <= start) return ShortArray(0)
        val cropped = pcm.copyOfRange(start, end)
        val fadeIn = ((sampleRate * clip.fadeInMs) / 1000L).toInt().coerceIn(1, (cropped.size / 3).coerceAtLeast(1))
        val fadeOut = ((sampleRate * clip.fadeOutMs) / 1000L).toInt().coerceIn(1, (cropped.size / 3).coerceAtLeast(1))
        for (i in 0 until fadeIn) {
            cropped[i] = (cropped[i] * (i / fadeIn.toFloat())).toInt().toShort()
        }
        for (i in 0 until fadeOut) {
            val g = i / fadeOut.toFloat()
            cropped[cropped.lastIndex - i] = (cropped[cropped.lastIndex - i] * g).toInt().toShort()
        }
        return cropped
    }

    private fun resample(input: FloatArray, rate: Float): FloatArray {
        val safeRate = rate.coerceIn(0.5f, 2.0f)
        if (kotlin.math.abs(safeRate - 1f) < 0.001f) return input
        val outFrames = (input.size / safeRate).toInt().coerceAtLeast(1)
        val output = FloatArray(outFrames)
        for (i in 0 until outFrames) {
            val srcPos = i * safeRate
            val idx0 = srcPos.toInt().coerceIn(0, input.lastIndex)
            val idx1 = (idx0 + 1).coerceIn(0, input.lastIndex)
            val frac = srcPos - idx0
            output[i] = input[idx0] * (1f - frac) + input[idx1] * frac
        }
        return output
    }

    private fun dbToLinear(db: Float): Float = 10.0.pow(db / 20.0).toFloat()

    private data class WavHeader(
        val audioFormat: Int,
        val channels: Int,
        val sampleRate: Int,
        val bitsPerSample: Int,
        val dataStart: Long,
        val dataBytes: Long,
    )

    private fun parseWavHeader(raf: RandomAccessFile): WavHeader? {
        val fileLen = raf.length()
        if (fileLen < 44L) return null
        val scratch = ByteArray(16)
        val le = ByteBuffer.wrap(scratch).order(ByteOrder.LITTLE_ENDIAN)
        raf.seek(0L)
        if (raf.read(scratch, 0, 12) != 12) return null
        if (String(scratch, 0, 4, Charsets.US_ASCII) != "RIFF") return null
        if (String(scratch, 8, 4, Charsets.US_ASCII) != "WAVE") return null
        var offset = 12L
        var channels = 1
        var sampleRate = AudioSpec.SAMPLE_RATE_HZ
        var bits = 16
        var audioFormat = 1
        var dataStart = -1L
        var dataBytes = 0L
        while (offset + 8L <= fileLen) {
            raf.seek(offset)
            if (raf.read(scratch, 0, 8) != 8) break
            val id = String(scratch, 0, 4, Charsets.US_ASCII)
            val size = le.getInt(4).toLong() and 0xFFFFFFFFL
            val body = offset + 8L
            if (id == "fmt " && body + 16L <= fileLen) {
                raf.seek(body)
                if (raf.read(scratch, 0, 16) == 16) {
                    audioFormat = le.getShort(0).toInt() and 0xFFFF
                    channels = (le.getShort(2).toInt() and 0xFFFF).coerceAtLeast(1)
                    sampleRate = le.getInt(4).coerceAtLeast(1)
                    bits = le.getShort(14).toInt() and 0xFFFF
                }
            } else if (id == "data") {
                dataStart = body
                dataBytes = min(size, fileLen - body)
                break
            }
            offset = body + size + (size and 1L)
        }
        if (dataStart < 0L || dataBytes < 2L) return null
        return WavHeader(audioFormat, channels, sampleRate, bits, dataStart, dataBytes)
    }

    private fun readPcm16MonoWav(file: File, maxTargetFrames: Int = Int.MAX_VALUE): ShortArray? = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            val hdr = parseWavHeader(raf) ?: return null
            if (hdr.audioFormat == 1 &&
                hdr.bitsPerSample == 16 &&
                hdr.channels == 1 &&
                hdr.sampleRate == AudioSpec.SAMPLE_RATE_HZ
            ) {
                val totalFrames = (hdr.dataBytes / 2L).coerceAtMost(maxTargetFrames.toLong()).toInt()
                if (totalFrames <= 0) return ShortArray(0)
                val out = ShortArray(totalFrames)
                val ioBuf = ByteArray(32_768)
                val shortView = ByteBuffer.wrap(ioBuf).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                raf.seek(hdr.dataStart)
                var written = 0
                while (written < totalFrames) {
                    val wantBytes = min(ioBuf.size, (totalFrames - written) * 2)
                    val got = raf.read(ioBuf, 0, wantBytes)
                    if (got < 2) break
                    val gotShorts = got / 2
                    shortView.position(0)
                    shortView.limit(gotShorts)
                    shortView.get(out, written, gotShorts)
                    written += gotShorts
                }
                return if (written == totalFrames) out else out.copyOf(written)
            }
        }
        val wavCap = if (maxTargetFrames < Int.MAX_VALUE) {
            (maxTargetFrames.toLong() * 2L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        } else {
            Int.MAX_VALUE
        }
        val wav = readRiffWav(file, maxFrames = wavCap) ?: return null
        val left = wav.left
        val right = wav.right
        val rate = wav.sampleRate
        val mono = FloatArray(left.size) { i ->
            if (i < right.size) (left[i] + right[i]) * 0.5f else left[i]
        }
        val atTarget = if (rate == AudioSpec.SAMPLE_RATE_HZ || rate <= 0) mono else resample(mono, rate / AudioSpec.SAMPLE_RATE_HZ.toFloat())
        val cappedLen = min(atTarget.size, maxTargetFrames)
        ShortArray(cappedLen) { i ->
            (atTarget[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort()
        }
    }.getOrNull()

    private data class RiffWav(
        val left: FloatArray,
        val right: FloatArray,
        val sampleRate: Int,
    )

    private fun readRiffWav(file: File, maxFrames: Int = Int.MAX_VALUE): RiffWav? = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            val hdr = parseWavHeader(raf) ?: return null
            val bytesPerSample = (hdr.bitsPerSample / 8).coerceAtLeast(1)
            val frameBytes = bytesPerSample * hdr.channels
            if (frameBytes <= 0) return null
            val maxAllowedFrames = (AudioSpec.MAX_DECODE_SECONDS * hdr.sampleRate.toLong())
                .coerceAtMost(maxFrames.toLong())
            val frames = (hdr.dataBytes / frameBytes).coerceAtMost(maxAllowedFrames).toInt()
            if (frames <= 0) return null
            val left = FloatArray(frames)
            val right = FloatArray(frames)
            val chunkFrames = (32_768 / frameBytes).coerceAtLeast(1)
            val ioBuf = ByteArray(chunkFrames * frameBytes)
            val le = ByteBuffer.wrap(ioBuf).order(ByteOrder.LITTLE_ENDIAN)
            raf.seek(hdr.dataStart)
            var frameCursor = 0
            while (frameCursor < frames) {
                val wantFrames = min(chunkFrames, frames - frameCursor)
                val wantBytes = wantFrames * frameBytes
                var readBytes = 0
                while (readBytes < wantBytes) {
                    val got = raf.read(ioBuf, readBytes, wantBytes - readBytes)
                    if (got <= 0) break
                    readBytes += got
                }
                val availFrames = readBytes / frameBytes
                if (availFrames <= 0) break
                var bytePos = 0
                for (f in 0 until availFrames) {
                    val l = pcmSampleLe(ioBuf, le, bytePos, hdr.bitsPerSample, hdr.audioFormat)
                    val r = if (hdr.channels > 1) {
                        pcmSampleLe(ioBuf, le, bytePos + bytesPerSample, hdr.bitsPerSample, hdr.audioFormat)
                    } else {
                        l
                    }
                    left[frameCursor + f] = l
                    right[frameCursor + f] = r
                    bytePos += frameBytes
                }
                frameCursor += availFrames
                if (availFrames < wantFrames) break
            }
            if (frameCursor <= 0) return null
            val outL = if (frameCursor == frames) left else left.copyOf(frameCursor)
            val outR = if (frameCursor == frames) right else right.copyOf(frameCursor)
            RiffWav(outL, outR, hdr.sampleRate)
        }
    }.getOrNull()

    private fun pcmSampleLe(
        bytes: ByteArray,
        leView: ByteBuffer,
        index: Int,
        bits: Int,
        audioFormat: Int,
    ): Float {
        return when {
            audioFormat == 3 && bits == 32 && index + 3 < bytes.size ->
                leView.getFloat(index)
            bits >= 24 && index + 2 < bytes.size -> {
                val v = (bytes[index].toInt() and 0xFF) or
                    ((bytes[index + 1].toInt() and 0xFF) shl 8) or
                    (bytes[index + 2].toInt() shl 16)
                val signed = if (v and 0x800000 != 0) v or -0x1000000 else v
                signed / 8388608f
            }
            index + 1 < bytes.size ->
                leView.getShort(index) / 32768f
            else -> 0f
        }
    }

    private fun decodeAudioFileToStereo48k(
        file: File,
        targetRate: Int,
        maxTargetFrames: Int = Int.MAX_VALUE,
    ): Pair<FloatArray, FloatArray>? {
        val wavCap = if (maxTargetFrames < Int.MAX_VALUE) {
            (maxTargetFrames.toLong() * 2L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        } else {
            Int.MAX_VALUE
        }
        readRiffWav(file, maxFrames = wavCap)?.let { wav ->
            val pair = if (wav.sampleRate == targetRate || wav.sampleRate <= 0) {
                wav.left to wav.right
            } else {
                resample(wav.left, wav.sampleRate.toFloat() / targetRate) to
                    resample(wav.right, wav.sampleRate.toFloat() / targetRate)
            }
            return if (maxTargetFrames < Int.MAX_VALUE && pair.first.size > maxTargetFrames) {
                pair.first.copyOf(maxTargetFrames) to pair.second.copyOf(min(pair.second.size, maxTargetFrames))
            } else {
                pair
            }
        }
        return runCatching {
            val extractor = MediaExtractor()
            extractor.setDataSource(file.absolutePath)
            var audioTrackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val trackFormat = extractor.getTrackFormat(i)
                val mime = trackFormat.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    format = trackFormat
                    break
                }
            }
            if (audioTrackIndex < 0 || format == null) {
                extractor.release()
                return null
            }
            extractor.selectTrack(audioTrackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            var sourceRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                targetRate
            }
            var channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            } else {
                1
            }
            var pcmEncoding = android.media.AudioFormat.ENCODING_PCM_16BIT
            format.setInteger(MediaFormat.KEY_PCM_ENCODING, android.media.AudioFormat.ENCODING_PCM_16BIT)

            val codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val windowSecondsCap = if (maxTargetFrames < Int.MAX_VALUE) {
                ((maxTargetFrames.toLong() + targetRate - 1L) / targetRate + 1L)
                    .coerceIn(1L, AudioSpec.MAX_DECODE_SECONDS.toLong())
            } else {
                AudioSpec.MAX_DECODE_SECONDS.toLong()
            }
            val maxDecodedBytes = (sourceRate.toLong() * channels * 4L * windowSecondsCap)
                .coerceAtMost((Int.MAX_VALUE - 65_536).toLong())
                .toInt()
            val initialBucketBytes = min(maxDecodedBytes, 256 * 1024).coerceAtLeast(16_384)
            val pcmOut = ByteArrayOutputStream(initialBucketBytes)
            var scratchChunk = ByteArray(16_384)
            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false

            while (!outputDone && pcmOut.size() < maxDecodedBytes) {
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(10_000L)
                    if (inIndex >= 0) {
                        val inBuf = codec.getInputBuffer(inIndex)
                        if (inBuf != null) {
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val pts = extractor.sampleTime
                                codec.queueInputBuffer(inIndex, 0, sampleSize, pts, 0)
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIndex = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                when {
                    outIndex >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIndex)
                        if (outBuf != null && bufferInfo.size > 0) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            if (scratchChunk.size < bufferInfo.size) {
                                scratchChunk = ByteArray(bufferInfo.size)
                            }
                            outBuf.get(scratchChunk, 0, bufferInfo.size)
                            pcmOut.write(scratchChunk, 0, bufferInfo.size)
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFormat = codec.outputFormat
                        if (outFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sourceRate = outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (outFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        }
                        if (outFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = outFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                    }
                }
            }

            codec.stop()
            codec.release()
            extractor.release()

            val rawBytes = pcmOut.toByteArray()
            val (leftSrc, rightSrc) = if (pcmEncoding == android.media.AudioFormat.ENCODING_PCM_FLOAT) {
                val totalFloats = rawBytes.size / 4
                val frames = totalFloats / channels
                if (frames <= 0) return null
                val floatBuf = ByteBuffer.wrap(rawBytes, 0, frames * channels * 4)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .asFloatBuffer()
                val lArr = FloatArray(frames)
                val rArr = FloatArray(frames)
                for (f in 0 until frames) {
                    val l = floatBuf.get(f * channels).coerceIn(-1f, 1f)
                    val r = if (channels > 1) floatBuf.get(f * channels + 1).coerceIn(-1f, 1f) else l
                    lArr[f] = l
                    rArr[f] = r
                }
                lArr to rArr
            } else {
                val totalShorts = rawBytes.size / 2
                val frames = totalShorts / channels
                if (frames <= 0) return null
                val shortBuf = ByteBuffer.wrap(rawBytes, 0, frames * channels * 2)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .asShortBuffer()
                val lArr = FloatArray(frames)
                val rArr = FloatArray(frames)
                for (f in 0 until frames) {
                    val l = shortBuf.get(f * channels) / 32768f
                    val r = if (channels > 1) shortBuf.get(f * channels + 1) / 32768f else l
                    lArr[f] = l
                    rArr[f] = r
                }
                lArr to rArr
            }

            val pair = if (sourceRate == targetRate || sourceRate <= 0) {
                leftSrc to rightSrc
            } else {
                resample(leftSrc, sourceRate.toFloat() / targetRate) to
                    resample(rightSrc, sourceRate.toFloat() / targetRate)
            }
            if (maxTargetFrames < Int.MAX_VALUE && pair.first.size > maxTargetFrames) {
                pair.first.copyOf(maxTargetFrames) to pair.second.copyOf(min(pair.second.size, maxTargetFrames))
            } else {
                pair
            }
        }.getOrNull()
    }

    private fun writePcm16StereoWav(file: File, sampleRate: Int, left: FloatArray, right: FloatArray) {
        RandomAccessFile(file, "rw").use { raf ->
            raf.setLength(0L)
            val frames = min(left.size, right.size)
            val totalAudioBytes = frames * 4L
            val channels = 2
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
            raf.write(header.array())

            val chunk = ByteBuffer.allocate(65_536).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until frames) {
                if (chunk.remaining() < 4) {
                    raf.write(chunk.array(), 0, chunk.position())
                    chunk.clear()
                }
                val l = (left[i].coerceIn(-1f, 1f) * 32767f).toInt()
                val r = (right[i].coerceIn(-1f, 1f) * 32767f).toInt()
                chunk.putShort(min(Short.MAX_VALUE.toInt(), max(Short.MIN_VALUE.toInt(), l)).toShort())
                chunk.putShort(min(Short.MAX_VALUE.toInt(), max(Short.MIN_VALUE.toInt(), r)).toShort())
            }
            if (chunk.position() > 0) {
                raf.write(chunk.array(), 0, chunk.position())
            }
        }
    }

    override suspend fun encodeCompanionAac(wav: File, destination: File): Boolean = withContext(Dispatchers.IO) {
        val pcm = WavPcm.readMono(wav) ?: return@withContext false
        CompactAudioEncoder.writeAacM4a(destination, pcm.sampleRate, pcm.samples)
    }
}
