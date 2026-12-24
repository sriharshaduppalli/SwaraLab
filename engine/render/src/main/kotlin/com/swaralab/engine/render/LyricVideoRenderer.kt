package com.swaralab.engine.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Build
import android.view.Surface
import com.swaralab.domain.config.VideoSpec
import com.swaralab.domain.model.FrameFormat
import com.swaralab.domain.model.SafeFrames
import com.swaralab.domain.model.SessionDocument
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Renders a target-shaped lyric video from the finished mix. Lyrics stay inside the
 * Reels / Shorts / WhatsApp safe frame stored on the session.
 *
 * Primary fast path: hardware H.264 encoder fed via COLOR_FormatSurface + EGL14 with
 * explicit presentation timestamps (zero CPU getPixels readback, zero RGB->YUV loop).
 * Fallback path: packed YUV420 ByteBuffer input with branchless 2x2 tile conversion.
 */
object LyricVideoRenderer {
    private const val WIDTH = VideoSpec.MASTER_WIDTH
    private const val HEIGHT = VideoSpec.MASTER_HEIGHT
    private const val FPS = 30
    private const val SURFACE_COLOR = MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface

    private const val TAG = "SwaraLyricVideo"

    private data class AvcEncoderPlan(
        val name: String,
        val colorFormat: Int,
        val size: ExportEncodingPolicy.Size,
        val bitrate: Int,
        val hardwarePreferred: Boolean,
    ) {
        val usesSurface: Boolean get() = colorFormat == SURFACE_COLOR
    }

    private fun isHardwareEncoder(info: MediaCodecInfo): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            info.isHardwareAccelerated && !info.isSoftwareOnly
        } else {
            val lower = info.name.lowercase()
            !lower.startsWith("omx.google.") && !lower.startsWith("c2.android.")
        }

    /**
     * Orders candidate plans: hardware Surface encoders first (fastest, GPU RGB->NV12),
     * then software Surface encoders, then packed YUV ByteBuffer encoders.
     */
    private fun avcEncoderPlans(frame: FrameFormat): List<AvcEncoderPlan> {
        val type = MediaFormat.MIMETYPE_VIDEO_AVC
        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        val surfacePlans = mutableListOf<AvcEncoderPlan>()
        val bufferPlans = mutableListOf<AvcEncoderPlan>()
        for (size in ExportEncodingPolicy.sizes(frame)) {
            for (info in codecs) {
                if (!info.isEncoder || type !in info.supportedTypes) continue
                val caps = runCatching { info.getCapabilitiesForType(type) }.getOrNull() ?: continue
                val video = caps.videoCapabilities ?: continue
                if (!runCatching { video.areSizeAndRateSupported(size.width, size.height, FPS.toDouble()) }
                        .getOrDefault(false)
                ) {
                    continue
                }
                val hw = isHardwareEncoder(info)
                val targetBitrate = if (size.width * size.height >= 2_000_000) 8_000_000 else 4_000_000
                val bitrate = video.bitrateRange.clamp(targetBitrate)
                if (SURFACE_COLOR in caps.colorFormats) {
                    val fmt = videoFormat(size, SURFACE_COLOR, bitrate)
                    if (runCatching { caps.isFormatSupported(fmt) }.getOrDefault(false)) {
                        surfacePlans += AvcEncoderPlan(info.name, SURFACE_COLOR, size, bitrate, hw)
                    }
                }
                for (color in ExportEncodingPolicy.packedFormats(caps.colorFormats)) {
                    val fmt = videoFormat(size, color, bitrate)
                    if (runCatching { caps.isFormatSupported(fmt) }.getOrDefault(false)) {
                        bufferPlans += AvcEncoderPlan(info.name, color, size, bitrate, hw)
                    }
                }
            }
        }
        return surfacePlans.sortedByDescending { it.hardwarePreferred } +
            bufferPlans.sortedByDescending { it.hardwarePreferred }
    }

    private fun videoFormat(size: ExportEncodingPolicy.Size, color: Int, bitrate: Int) =
        MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, size.width, size.height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, color)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        }

    fun writeMp4(
        outFile: File,
        document: SessionDocument,
        left: FloatArray,
        right: FloatArray = left,
        sampleRate: Int,
        clipOffsetMs: Long = 0L,
        score: Float? = null,
        onError: (String) -> Unit = {},
        onProgress: (Float) -> Unit = {},
    ): Boolean {
        val audioFile = File(outFile.parentFile ?: File("."), "${outFile.nameWithoutExtension}-audio.m4a")
        var success = false
        try {
            outFile.parentFile?.mkdirs()
            check(!outFile.exists() || outFile.delete()) { "Could not replace the previous lyric export." }
            check(!audioFile.exists() || audioFile.delete()) { "Could not remove the previous audio sidecar." }
            val frames = min(left.size, right.size)
            require(frames > 0 && sampleRate > 0) { "There are no audio samples to render." }
            val durationUs = (frames * 1_000_000L) / sampleRate
            val frameCount = ((durationUs * FPS + 999_999L) / 1_000_000L).toInt().coerceAtLeast(1)
            var audioError = "Could not encode the audio track."
            check(
                CompactAudioEncoder.writeAacM4a(
                    audioFile,
                    sampleRate,
                    left,
                    right,
                    onError = { audioError = it },
                    onProgress = { onProgress(it * 0.15f) },
                ),
            ) { audioError }

            var encoder: MediaCodec? = null
            var eglSink: EglFrameSink? = null
            var inputSurface: Surface? = null
            var muxer: MediaMuxer? = null
            var bitmap: Bitmap? = null
            var muxerStarted = false
            try {
                var selected: AvcEncoderPlan? = null
                for (candidate in avcEncoderPlans(document.publish.frame)) {
                    var attemptedCodec: MediaCodec? = null
                    var attemptedSurface: Surface? = null
                    var attemptedEgl: EglFrameSink? = null
                    try {
                        val created = MediaCodec.createByCodecName(candidate.name)
                        attemptedCodec = created
                        created.configure(
                            videoFormat(candidate.size, candidate.colorFormat, candidate.bitrate),
                            null,
                            null,
                            MediaCodec.CONFIGURE_FLAG_ENCODE,
                        )
                        if (candidate.usesSurface) {
                            val surface = created.createInputSurface()
                            attemptedSurface = surface
                            attemptedEgl = EglFrameSink(surface, candidate.size.width, candidate.size.height)
                        }
                        created.start()
                        encoder = created
                        inputSurface = attemptedSurface
                        eglSink = attemptedEgl
                        selected = candidate
                        break
                    } catch (_: Exception) {
                        runCatching { attemptedEgl?.release() }
                        runCatching { attemptedSurface?.release() }
                        runCatching { attemptedCodec?.stop() }
                        runCatching { attemptedCodec?.release() }
                    }
                }
                val plan = checkNotNull(selected) { "No supported H.264 encoder/size could be started." }
                val codec = checkNotNull(encoder)
                val frameW = plan.size.width
                val frameH = plan.size.height
                val designSize = ExportEncodingPolicy.sizes(document.publish.frame).first()
                val painter = FramePainter()

                val mux = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                muxer = mux
                var videoTrack = -1
                var audioTrack = -1
                val info = MediaCodec.BufferInfo()
                var frameIndex = 0
                var inputDone = false
                var outputDone = false
                var videoSamples = 0
                var reportedProgress = -1
                val watchdog = EncoderWatchdog()

                val frameBitmap = Bitmap.createBitmap(frameW, frameH, Bitmap.Config.ARGB_8888)
                bitmap = frameBitmap
                val bitmapCanvas = Canvas(frameBitmap)

                val activeEgl = eglSink
                val pixels = if (activeEgl == null) IntArray(frameW * frameH) else null
                val yuv = if (activeEgl == null) ByteArray(frameW * frameH * 3 / 2) else null

                fun drainOutput(timeoutUs: Long) {
                    while (!outputDone) {
                        val outIndex = codec.dequeueOutputBuffer(info, timeoutUs)
                        when {
                            outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> break
                            outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                check(!muxerStarted) { "Video output format changed twice." }
                                videoTrack = mux.addTrack(codec.outputFormat)
                                audioTrack = addAacTrack(mux, audioFile)
                                mux.start()
                                muxerStarted = true
                                watchdog.progressed()
                            }
                            outIndex >= 0 -> {
                                try {
                                    if (ExportEncodingPolicy.isMediaSample(info.size, info.flags)) {
                                        check(muxerStarted && videoTrack >= 0) { "Video sample arrived before its format." }
                                        val outBuf = checkNotNull(codec.getOutputBuffer(outIndex))
                                        outBuf.position(info.offset)
                                        outBuf.limit(info.offset + info.size)
                                        mux.writeSampleData(videoTrack, outBuf, info)
                                        videoSamples++
                                        watchdog.progressed()
                                        val percent = (videoSamples * 100L / frameCount).coerceAtMost(99).toInt()
                                        if (percent > reportedProgress) {
                                            reportedProgress = percent
                                            onProgress(0.15f + percent / 100f * 0.8f)
                                        }
                                    }
                                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                                        outputDone = true
                                    }
                                } finally {
                                    codec.releaseOutputBuffer(outIndex, false)
                                }
                            }
                            else -> break
                        }
                    }
                }

                if (activeEgl != null) {
                    while (!outputDone) {
                        watchdog.checkActive()
                        if (!inputDone) {
                            if (frameIndex >= frameCount) {
                                codec.signalEndOfInputStream()
                                inputDone = true
                                watchdog.progressed()
                            } else {
                                val ptsUs = (frameIndex * 1_000_000L) / FPS
                                val sampleStart = (frameIndex.toLong() * sampleRate / FPS).toInt().coerceIn(0, frames - 1)
                                val sampleEnd = ((frameIndex + 1L) * sampleRate / FPS).coerceAtMost(frames.toLong()).toInt()
                                val progress = frameIndex.toFloat() / frameCount.coerceAtLeast(1)
                                bitmapCanvas.save()
                                bitmapCanvas.scale(frameW.toFloat() / designSize.width, frameH.toFloat() / designSize.height)
                                painter.drawFrame(
                                    canvas = bitmapCanvas,
                                    document = document,
                                    timeMs = clipOffsetMs + (ptsUs / 1000L),
                                    progress = progress,
                                    left = left,
                                    right = right,
                                    sampleStart = sampleStart,
                                    sampleEnd = sampleEnd,
                                    score = score,
                                    frameW = designSize.width,
                                    frameH = designSize.height,
                                )
                                bitmapCanvas.restore()
                                activeEgl.submitBitmap(frameBitmap, ptsUs * 1_000L)
                                frameIndex += 1
                                watchdog.progressed()
                            }
                        }
                        drainOutput(if (inputDone) 20_000L else 0L)
                    }
                } else {
                    val px = checkNotNull(pixels)
                    val yuvBytes = checkNotNull(yuv)
                    val semiPlanar = plan.colorFormat == ExportEncodingPolicy.SEMI_PLANAR
                    while (!outputDone) {
                        watchdog.checkActive()
                        if (!inputDone) {
                            val inIndex = codec.dequeueInputBuffer(20_000L)
                            if (inIndex >= 0) {
                                if (frameIndex >= frameCount) {
                                    codec.queueInputBuffer(inIndex, 0, 0, durationUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputDone = true
                                } else {
                                    val ptsUs = (frameIndex * 1_000_000L) / FPS
                                    val sampleStart = (frameIndex.toLong() * sampleRate / FPS).toInt().coerceIn(0, frames - 1)
                                    val sampleEnd = ((frameIndex + 1L) * sampleRate / FPS).coerceAtMost(frames.toLong()).toInt()
                                    val progress = frameIndex.toFloat() / frameCount.coerceAtLeast(1)
                                    bitmapCanvas.save()
                                    bitmapCanvas.scale(frameW.toFloat() / designSize.width, frameH.toFloat() / designSize.height)
                                    painter.drawFrame(
                                        canvas = bitmapCanvas,
                                        document = document,
                                        timeMs = clipOffsetMs + (ptsUs / 1000L),
                                        progress = progress,
                                        left = left,
                                        right = right,
                                        sampleStart = sampleStart,
                                        sampleEnd = sampleEnd,
                                        score = score,
                                        frameW = designSize.width,
                                        frameH = designSize.height,
                                    )
                                    bitmapCanvas.restore()
                                    rgbToYuvFast(frameBitmap, px, yuvBytes, semiPlanar)
                                    val inBuf = checkNotNull(codec.getInputBuffer(inIndex)) { "Missing video input buffer." }
                                    inBuf.clear()
                                    check(inBuf.remaining() >= yuvBytes.size) { "Video input buffer cannot hold a packed frame." }
                                    inBuf.put(yuvBytes)
                                    codec.queueInputBuffer(inIndex, 0, yuvBytes.size, ptsUs, 0)
                                    frameIndex += 1
                                }
                                watchdog.progressed()
                            }
                        }
                        drainOutput(20_000L)
                    }
                }

                check(muxerStarted && videoSamples > 0 && audioTrack >= 0) { "The encoder produced no video." }
                check(copyAacSamples(mux, audioTrack, audioFile) > 0) { "The audio track is empty." }
                muxerStarted = false
                mux.stop()
                mux.release()
                muxer = null
            } finally {
                runCatching { eglSink?.release() }
                runCatching { inputSurface?.release() }
                runCatching { encoder?.stop() }
                runCatching { encoder?.release() }
                runCatching { if (muxerStarted) muxer?.stop() }
                runCatching { muxer?.release() }
                bitmap?.recycle()
            }
            EncodedMediaValidator.requireTracks(outFile, durationUs, video = true)
            check(!audioFile.exists() || audioFile.delete()) { "Could not clean up the audio sidecar." }
            onProgress(1f)
            success = true
            return true
        } catch (t: Exception) {
            android.util.Log.e(TAG, "Lyric video render crashed", t)
            onError("Lyric video render failed: ${t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName}")
            return false
        } finally {
            runCatching { audioFile.delete() }
            if (!success) runCatching { outFile.delete() }
        }
    }

    /**
     * Reusable per-export painter so zero Paint, RectF, or wrapped-line List objects
     * are allocated inside the 24 fps render loop.
     */
    private class FramePainter {
        private val rect = RectF()
        private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x33F4C430
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            textSize = 54f
            isFakeBoldText = true
        }
        private val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF26A69A.toInt()
            textSize = 30f
            isFakeBoldText = true
        }
        private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFF4C430.toInt()
            textSize = 30f
            isFakeBoldText = true
        }
        private val chipTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF26A69A.toInt()
            textSize = 34f
            isFakeBoldText = true
        }
        private val chipBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x3326A69A
        }
        private val outerGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x2626A69A
        }
        private val innerGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x4826A69A
        }
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFE6B450.toInt()
            style = Paint.Style.FILL
        }
        private val lyricPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            textSize = 60f
            isFakeBoldText = true
        }
        private val nextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xB3FFFFFF.toInt()
            textSize = 40f
        }
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x33FFFFFF
            style = Paint.Style.FILL
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF26A69A.toInt()
            style = Paint.Style.FILL
        }

        private var cachedCurrentSource: String? = null
        private var cachedCurrentWidth = -1f
        private var cachedCurrentLines: List<String> = emptyList()
        private var cachedNextSource: String? = null
        private var cachedNextWidth = -1f
        private var cachedNextLines: List<String> = emptyList()

        fun drawFrame(
            canvas: Canvas,
            document: SessionDocument,
            timeMs: Long,
            progress: Float,
            left: FloatArray,
            right: FloatArray,
            sampleStart: Int,
            sampleEnd: Int,
            score: Float? = null,
            frameW: Int = WIDTH,
            frameH: Int = HEIGHT,
        ) {
            canvas.drawColor(0xFF0E1520.toInt())
            val insets = SafeFrames.forTarget(document.publish.target)
            val scaleX = frameW / SafeFrames.MASTER_WIDTH.toFloat()
            val scaleY = frameH / SafeFrames.MASTER_HEIGHT.toFloat()
            val leftInset = insets.left * scaleX
            val topInset = insets.top * scaleY
            val rightInset = frameW - insets.right * scaleX
            val bottomInset = frameH - insets.bottom * scaleY

            rect.set(leftInset, topInset, rightInset, bottomInset)
            canvas.drawRoundRect(rect, 28f, 28f, framePaint)

            canvas.drawText(document.title.take(26), leftInset + 28f, topInset + 74f, titlePaint)

            val keyInfo = document.musical.keyName?.let { "Key $it · " }.orEmpty()
            canvas.drawText("${keyInfo}SwaraLab Studio", leftInset + 28f, topInset + 122f, subtitlePaint)
            val targetLabel = when (document.publish.target.name) {
                "REELS" -> "Reels"
                "SHORTS" -> "Shorts"
                "WHATSAPP" -> "WhatsApp"
                else -> "Master"
            }
            canvas.drawText(targetLabel, rightInset - 220f, topInset + 74f, badgePaint)

            val shownScore = score?.takeIf { it > 0f }
            if (shownScore != null) {
                val label = "Score ${shownScore.roundToInt()}"
                val textWidth = chipTextPaint.measureText(label)
                val chipRight = rightInset - 28f
                val chipTop = topInset + 96f
                rect.set(chipRight - textWidth - 32f, chipTop, chipRight, chipTop + 52f)
                canvas.drawRoundRect(rect, 26f, 26f, chipBgPaint)
                canvas.drawText(label, chipRight - textWidth - 16f, chipTop + 38f, chipTextPaint)
            }

            var sumSq = 0.0
            val count = (sampleEnd - sampleStart).coerceAtLeast(1)
            for (i in sampleStart until sampleEnd) {
                val m = (left[i] + right[i]) * 0.5f
                sumSq += m * m
            }
            val rms = sqrt(sumSq / count).toFloat().coerceIn(0f, 1f)
            val centerX = frameW / 2f
            val centerY = frameH * 0.40f
            val pulse = 0.16f + rms * 0.22f + 0.03f * sin(timeMs / 180.0).toFloat()
            val shortSide = min(frameW, frameH).toFloat()
            canvas.drawCircle(centerX, centerY, shortSide * (pulse + 0.07f), outerGlowPaint)
            canvas.drawCircle(centerX, centerY, shortSide * pulse, innerGlowPaint)

            val bars = 24
            val barAreaWidth = (rightInset - leftInset - 120f).coerceAtLeast(240f)
            val barStartX = leftInset + 60f
            val barSlot = barAreaWidth / bars
            val barWidth = (barSlot * 0.58f).coerceAtLeast(8f)
            val chunk = (count / bars).coerceAtLeast(1)
            for (b in 0 until bars) {
                val bStart = (sampleStart + b * chunk).coerceAtMost(sampleEnd)
                val bEnd = (bStart + chunk).coerceAtMost(sampleEnd)
                var peak = 0.04f
                for (i in bStart until bEnd) {
                    val mag = abs((left[i] + right[i]) * 0.5f)
                    if (mag > peak) peak = mag
                }
                val barH = (peak.coerceIn(0.05f, 1f) * 240f).coerceAtLeast(14f)
                val x = barStartX + b * barSlot
                rect.set(x, centerY - barH / 2f, x + barWidth, centerY + barH / 2f)
                canvas.drawRoundRect(rect, barWidth / 2f, barWidth / 2f, barPaint)
            }

            val lines = document.lyrics.lines
            val hasTimestamps = lines.isNotEmpty() && lines.any { it.startMs != null }
            val active = if (hasTimestamps) {
                lines.indexOfLast { line -> (line.startMs ?: Long.MAX_VALUE) <= timeMs }.coerceAtLeast(0)
            } else {
                if (lines.isEmpty()) -1 else ((timeMs / 2500L).toInt() % lines.size)
            }
            val wrapWidth = rightInset - leftInset - 56f
            val currentText = lines.getOrNull(active)?.text ?: document.title.ifBlank { "Sing with SwaraLab" }
            if (currentText != cachedCurrentSource || wrapWidth != cachedCurrentWidth) {
                cachedCurrentSource = currentText
                cachedCurrentWidth = wrapWidth
                cachedCurrentLines = wrapLines(currentText, wrapWidth, lyricPaint)
            }
            drawLines(canvas, cachedCurrentLines, leftInset + 28f, bottomInset - 240f, lyricPaint)

            val nextText = lines.getOrNull(active + 1)?.text.orEmpty()
            if (nextText.isNotBlank()) {
                if (nextText != cachedNextSource || wrapWidth != cachedNextWidth) {
                    cachedNextSource = nextText
                    cachedNextWidth = wrapWidth
                    cachedNextLines = wrapLines(nextText, wrapWidth, nextPaint)
                }
                drawLines(canvas, cachedNextLines, leftInset + 28f, bottomInset - 110f, nextPaint)
            }

            val barY = bottomInset - 36f
            val barLeft = leftInset + 28f
            val barRight = rightInset - 28f
            rect.set(barLeft, barY, barRight, barY + 10f)
            canvas.drawRoundRect(rect, 5f, 5f, trackPaint)
            val fillRight = barLeft + (barRight - barLeft) * progress.coerceIn(0f, 1f)
            rect.set(barLeft, barY, fillRight, barY + 10f)
            canvas.drawRoundRect(rect, 5f, 5f, fillPaint)
        }

        private fun wrapLines(text: String, width: Float, paint: Paint): List<String> {
            val words = text.split(' ')
            val result = ArrayList<String>(3)
            var line = ""
            for (word in words) {
                val trial = if (line.isBlank()) word else "$line $word"
                if (paint.measureText(trial) > width && line.isNotBlank()) {
                    result += line
                    line = word
                } else {
                    line = trial
                }
            }
            if (line.isNotBlank()) result += line
            return result
        }

        private fun drawLines(canvas: Canvas, wrapped: List<String>, x: Float, startY: Float, paint: Paint) {
            var cursorY = startY
            val step = paint.textSize + 8f
            for (i in wrapped.indices) {
                canvas.drawText(wrapped[i], x, cursorY, paint)
                cursorY += step
            }
        }
    }

    /**
     * Minimal EGL14 + GLES20 window surface uploader for MediaCodec.createInputSurface().
     * Uploads ARGB_8888 frames via texSubImage2D so the GPU + hardware encoder perform
     * RGB->NV12 conversion in silicon with exact eglPresentationTimeANDROID timestamps.
     */
    private class EglFrameSink(
        surface: Surface,
        private val width: Int,
        private val height: Int,
    ) {
        private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var context: EGLContext = EGL14.EGL_NO_CONTEXT
        private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        private var program = 0
        private var textureId = 0
        private var textureAllocated = false
        private val quadBuffer: FloatBuffer

        init {
            // Interleaved (x, y, u, v): GLUtils.texImage2D places Bitmap row 0 (top) at v=0,
            // which maps to NDC y=+1 (top of the encoded video frame).
            val vertices = floatArrayOf(
                -1f, -1f, 0f, 1f,
                1f, -1f, 1f, 1f,
                -1f, 1f, 0f, 0f,
                1f, 1f, 1f, 0f,
            )
            quadBuffer = ByteBuffer.allocateDirect(vertices.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .apply {
                    put(vertices)
                    position(0)
                }

            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            check(display != EGL14.EGL_NO_DISPLAY) { "EGL display unavailable" }
            val version = IntArray(2)
            check(EGL14.eglInitialize(display, version, 0, version, 1)) { "EGL init failed" }

            val attribList = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                0x3142, 1, // EGL_RECORDABLE_ANDROID
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            check(
                EGL14.eglChooseConfig(display, attribList, 0, configs, 0, 1, numConfigs, 0) &&
                    numConfigs[0] > 0 &&
                    configs[0] != null,
            ) { "No recordable EGLConfig" }
            val config = configs[0]!!

            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            check(context != EGL14.EGL_NO_CONTEXT) { "EGL context creation failed" }

            val surfAttribs = intArrayOf(EGL14.EGL_NONE)
            eglSurface = EGL14.eglCreateWindowSurface(display, config, surface, surfAttribs, 0)
            check(eglSurface != EGL14.EGL_NO_SURFACE) { "EGL window surface creation failed" }
            check(EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)) { "eglMakeCurrent failed" }

            val vs = compileShader(
                GLES20.GL_VERTEX_SHADER,
                """
                attribute vec2 aPos;
                attribute vec2 aTex;
                varying vec2 vTex;
                void main() {
                    gl_Position = vec4(aPos, 0.0, 1.0);
                    vTex = aTex;
                }
                """.trimIndent(),
            )
            val fs = compileShader(
                GLES20.GL_FRAGMENT_SHADER,
                """
                precision mediump float;
                varying vec2 vTex;
                uniform sampler2D uTex;
                void main() {
                    gl_FragColor = texture2D(uTex, vTex);
                }
                """.trimIndent(),
            )
            program = GLES20.glCreateProgram()
            GLES20.glAttachShader(program, vs)
            GLES20.glAttachShader(program, fs)
            GLES20.glLinkProgram(program)
            val linkStatus = IntArray(1)
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linkStatus, 0)
            GLES20.glDeleteShader(vs)
            GLES20.glDeleteShader(fs)
            check(linkStatus[0] == GLES20.GL_TRUE) { "GLES shader link failed" }

            val tex = IntArray(1)
            GLES20.glGenTextures(1, tex, 0)
            textureId = tex[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glViewport(0, 0, width, height)
        }

        fun submitBitmap(bitmap: Bitmap, presentationTimeNs: Long) {
            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
            if (!textureAllocated) {
                GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
                textureAllocated = true
            } else {
                GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bitmap)
            }
            val posLoc = GLES20.glGetAttribLocation(program, "aPos")
            val texLoc = GLES20.glGetAttribLocation(program, "aTex")
            val samplerLoc = GLES20.glGetUniformLocation(program, "uTex")
            GLES20.glUniform1i(samplerLoc, 0)
            quadBuffer.position(0)
            GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 16, quadBuffer)
            GLES20.glEnableVertexAttribArray(posLoc)
            quadBuffer.position(2)
            GLES20.glVertexAttribPointer(texLoc, 2, GLES20.GL_FLOAT, false, 16, quadBuffer)
            GLES20.glEnableVertexAttribArray(texLoc)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            EGLExt.eglPresentationTimeANDROID(display, eglSurface, presentationTimeNs)
            check(EGL14.eglSwapBuffers(display, eglSurface)) { "eglSwapBuffers failed" }
        }

        fun release() {
            if (display != EGL14.EGL_NO_DISPLAY) {
                runCatching {
                    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                }
                if (eglSurface != EGL14.EGL_NO_SURFACE) {
                    runCatching { EGL14.eglDestroySurface(display, eglSurface) }
                    eglSurface = EGL14.EGL_NO_SURFACE
                }
                if (context != EGL14.EGL_NO_CONTEXT) {
                    runCatching { EGL14.eglDestroyContext(display, context) }
                    context = EGL14.EGL_NO_CONTEXT
                }
                runCatching { EGL14.eglTerminate(display) }
                display = EGL14.EGL_NO_DISPLAY
            }
        }

        private fun compileShader(type: Int, source: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] != GLES20.GL_TRUE) {
                val log = GLES20.glGetShaderInfoLog(shader)
                GLES20.glDeleteShader(shader)
                error("Shader compile failed: $log")
            }
            return shader
        }
    }

    /**
     * Branchless 2x2-tile BT.601 limited-range RGB->YUV420 converter for ByteBuffer fallback.
     * Exact integer range is Y in [16..235], U/V in [16..240], so per-sample clamping and
     * modulo checks are eliminated.
     */
    private fun rgbToYuvFast(bitmap: Bitmap, pixels: IntArray, out: ByteArray, semiPlanar: Boolean) {
        val width = bitmap.width
        val height = bitmap.height
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        var uvIndex = width * height
        var uIndex = width * height
        var vIndex = uIndex + (width / 2) * (height / 2)
        var row0 = 0
        var j = 0
        while (j < height) {
            val row1 = row0 + width
            var i = 0
            if (semiPlanar) {
                while (i < width) {
                    val c00 = pixels[row0 + i]
                    val r00 = (c00 shr 16) and 0xFF
                    val g00 = (c00 shr 8) and 0xFF
                    val b00 = c00 and 0xFF
                    out[row0 + i] = (((66 * r00 + 129 * g00 + 25 * b00 + 128) shr 8) + 16).toByte()
                    out[uvIndex++] = (((-38 * r00 - 74 * g00 + 112 * b00 + 128) shr 8) + 128).toByte()
                    out[uvIndex++] = (((112 * r00 - 94 * g00 - 18 * b00 + 128) shr 8) + 128).toByte()

                    val c01 = pixels[row0 + i + 1]
                    out[row0 + i + 1] = (((66 * ((c01 shr 16) and 0xFF) + 129 * ((c01 shr 8) and 0xFF) + 25 * (c01 and 0xFF) + 128) shr 8) + 16).toByte()

                    val c10 = pixels[row1 + i]
                    out[row1 + i] = (((66 * ((c10 shr 16) and 0xFF) + 129 * ((c10 shr 8) and 0xFF) + 25 * (c10 and 0xFF) + 128) shr 8) + 16).toByte()

                    val c11 = pixels[row1 + i + 1]
                    out[row1 + i + 1] = (((66 * ((c11 shr 16) and 0xFF) + 129 * ((c11 shr 8) and 0xFF) + 25 * (c11 and 0xFF) + 128) shr 8) + 16).toByte()
                    i += 2
                }
            } else {
                while (i < width) {
                    val c00 = pixels[row0 + i]
                    val r00 = (c00 shr 16) and 0xFF
                    val g00 = (c00 shr 8) and 0xFF
                    val b00 = c00 and 0xFF
                    out[row0 + i] = (((66 * r00 + 129 * g00 + 25 * b00 + 128) shr 8) + 16).toByte()
                    out[uIndex++] = (((-38 * r00 - 74 * g00 + 112 * b00 + 128) shr 8) + 128).toByte()
                    out[vIndex++] = (((112 * r00 - 94 * g00 - 18 * b00 + 128) shr 8) + 128).toByte()

                    val c01 = pixels[row0 + i + 1]
                    out[row0 + i + 1] = (((66 * ((c01 shr 16) and 0xFF) + 129 * ((c01 shr 8) and 0xFF) + 25 * (c01 and 0xFF) + 128) shr 8) + 16).toByte()

                    val c10 = pixels[row1 + i]
                    out[row1 + i] = (((66 * ((c10 shr 16) and 0xFF) + 129 * ((c10 shr 8) and 0xFF) + 25 * (c10 and 0xFF) + 128) shr 8) + 16).toByte()

                    val c11 = pixels[row1 + i + 1]
                    out[row1 + i + 1] = (((66 * ((c11 shr 16) and 0xFF) + 129 * ((c11 shr 8) and 0xFF) + 25 * (c11 and 0xFF) + 128) shr 8) + 16).toByte()
                    i += 2
                }
            }
            row0 += width * 2
            j += 2
        }
    }

    private fun addAacTrack(muxer: MediaMuxer, aacFile: File): Int {
        val extractor = android.media.MediaExtractor()
        try {
            extractor.setDataSource(aacFile.absolutePath)
            return muxer.addTrack(extractor.getTrackFormat(aacTrack(extractor)))
        } finally {
            extractor.release()
        }
    }

    private fun aacTrack(extractor: android.media.MediaExtractor): Int =
        (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC
        } ?: error("No AAC audio track was encoded.")

    private fun copyAacSamples(muxer: MediaMuxer, track: Int, aacFile: File): Int {
        val extractor = android.media.MediaExtractor()
        try {
            extractor.setDataSource(aacFile.absolutePath)
            extractor.selectTrack(aacTrack(extractor))
            val buffer = ByteBuffer.allocate(64 * 1024)
            val info = MediaCodec.BufferInfo()
            var samples = 0
            while (true) {
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                if (size > 0) {
                    info.set(
                        0,
                        size,
                        extractor.sampleTime,
                        if (extractor.sampleFlags and android.media.MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
                            MediaCodec.BUFFER_FLAG_KEY_FRAME
                        } else {
                            0
                        },
                    )
                    muxer.writeSampleData(track, buffer, info)
                    samples++
                }
                if (!extractor.advance()) break
            }
            return samples
        } finally {
            extractor.release()
        }
    }
}
