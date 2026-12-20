package com.swaralab.engine.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import com.swaralab.domain.config.VideoSpec
import com.swaralab.domain.model.FrameFormat
import com.swaralab.domain.model.SafeFrames
import com.swaralab.domain.model.SessionDocument
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Renders a target-shaped lyric video from the finished mix. Lyrics stay inside the
 * Reels / Shorts / WhatsApp safe frame stored on the session.
 */
object LyricVideoRenderer {
    private const val WIDTH = VideoSpec.MASTER_WIDTH
    private const val HEIGHT = VideoSpec.MASTER_HEIGHT
    private const val FPS = 24

    private const val TAG = "SwaraLyricVideo"

    private data class AvcEncoderPlan(
        val name: String,
        val colorFormat: Int,
        val size: ExportEncodingPolicy.Size,
        val bitrate: Int,
    )

    /** Flexible YUV advertises image planes, not packed I420 input buffers. */
    private fun avcEncoderPlans(frame: FrameFormat): List<AvcEncoderPlan> {
        val type = MediaFormat.MIMETYPE_VIDEO_AVC
        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        return buildList {
            for (size in ExportEncodingPolicy.sizes(frame)) {
                for (info in codecs) {
                    if (!info.isEncoder || type !in info.supportedTypes) continue
                    val caps = runCatching { info.getCapabilitiesForType(type) }.getOrNull() ?: continue
                    val video = caps.videoCapabilities ?: continue
                    if (!runCatching { video.areSizeAndRateSupported(size.width, size.height, FPS.toDouble()) }
                            .getOrDefault(false)) continue
                    for (color in ExportEncodingPolicy.packedFormats(caps.colorFormats)) {
                        val bitrate = video.bitrateRange.clamp(if (size.width * size.height >= 2_000_000) 8_000_000 else 4_000_000)
                        val format = videoFormat(size, color, bitrate)
                        if (runCatching { caps.isFormatSupported(format) }.getOrDefault(false)) {
                            add(AvcEncoderPlan(info.name, color, size, bitrate))
                        }
                    }
                }
            }
        }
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
            check(CompactAudioEncoder.writeAacM4a(
                audioFile, sampleRate, left, right,
                onError = { audioError = it },
                onProgress = { onProgress(it * 0.15f) },
            )) { audioError }
            var encoder: MediaCodec? = null
            var muxer: MediaMuxer? = null
            var bitmap: Bitmap? = null
            var muxerStarted = false
            try {
                var selected: AvcEncoderPlan? = null
                for (candidate in avcEncoderPlans(document.publish.frame)) {
                    var attempted: MediaCodec? = null
                    try {
                        val created = MediaCodec.createByCodecName(candidate.name)
                        attempted = created
                        created.configure(videoFormat(candidate.size, candidate.colorFormat, candidate.bitrate),
                            null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                        created.start()
                        encoder = created
                        selected = candidate
                        break
                    } catch (_: Exception) {
                        runCatching { attempted?.stop() }
                        runCatching { attempted?.release() }
                    }
                }
                val plan = checkNotNull(selected) { "No supported packed-YUV H.264 encoder/size could be started." }
                val codec = checkNotNull(encoder)
                val frameW = plan.size.width
                val frameH = plan.size.height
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
                val canvas = Canvas(frameBitmap)
                val pixels = IntArray(frameW * frameH)
                val yuv = ByteArray(frameW * frameH * 3 / 2)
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
                                val designSize = ExportEncodingPolicy.sizes(document.publish.frame).first()
                                canvas.save()
                                canvas.scale(frameW.toFloat() / designSize.width, frameH.toFloat() / designSize.height)
                                drawFrame(
                                    canvas = canvas,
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
                                canvas.restore()
                                rgbToYuv(frameBitmap, pixels, yuv, plan.colorFormat == ExportEncodingPolicy.SEMI_PLANAR)
                                val inBuf = checkNotNull(codec.getInputBuffer(inIndex)) { "Missing video input buffer." }
                                inBuf.clear()
                                check(inBuf.remaining() >= yuv.size) { "Video input buffer cannot hold a packed frame." }
                                inBuf.put(yuv)
                                codec.queueInputBuffer(inIndex, 0, yuv.size, ptsUs, 0)
                                frameIndex += 1
                            }
                            watchdog.progressed()
                        }
                    }

                    val outIndex = codec.dequeueOutputBuffer(info, 20_000L)
                    when {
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
                                outputDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            } finally {
                                codec.releaseOutputBuffer(outIndex, false)
                            }
                        }
                    }
                }

                check(muxerStarted && videoSamples > 0 && audioTrack >= 0) { "The encoder produced no video." }
                check(copyAacSamples(mux, audioTrack, audioFile) > 0) { "The audio track is empty." }
                muxerStarted = false
                mux.stop()
                mux.release()
                muxer = null
            } finally {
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

    private fun drawFrame(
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
        // Safe-frame insets are defined in master-pixel space (1080x1920);
        // scale them into the actual card frame.
        val scaleX = frameW / SafeFrames.MASTER_WIDTH.toFloat()
        val scaleY = frameH / SafeFrames.MASTER_HEIGHT.toFloat()
        val leftInset = insets.left * scaleX
        val topInset = insets.top * scaleY
        val rightInset = frameW - insets.right * scaleX
        val bottomInset = frameH - insets.bottom * scaleY

        val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x33F4C430
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        canvas.drawRoundRect(RectF(leftInset, topInset, rightInset, bottomInset), 28f, 28f, framePaint)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            textSize = 54f
            isFakeBoldText = true
        }
        canvas.drawText(document.title.take(26), leftInset + 28f, topInset + 74f, titlePaint)

        val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF26A69A.toInt()
            textSize = 30f
            isFakeBoldText = true
        }
        val keyInfo = document.musical.keyName?.let { "Key $it · " }.orEmpty()
        canvas.drawText("${keyInfo}SwaraLab Studio", leftInset + 28f, topInset + 122f, subtitlePaint)

        val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFF4C430.toInt()
            textSize = 30f
            isFakeBoldText = true
        }
        canvas.drawText(document.publish.target.name, rightInset - 220f, topInset + 74f, badgePaint)

        // Take score badge, drawn under the target badge when the session has a scored take.
        val shownScore = score?.takeIf { it > 0f }
        if (shownScore != null) {
            val label = "Score ${shownScore.roundToInt()}"
            val chipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF26A69A.toInt()
                textSize = 34f
                isFakeBoldText = true
            }
            val textWidth = chipPaint.measureText(label)
            val chipRight = rightInset - 28f
            val chipTop = topInset + 96f
            val chipPaint2 = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x3326A69A }
            canvas.drawRoundRect(
                RectF(chipRight - textWidth - 32f, chipTop, chipRight, chipTop + 52f),
                26f,
                26f,
                chipPaint2,
            )
            canvas.drawText(label, chipRight - textWidth - 16f, chipTop + 38f, chipPaint)
        }

        var sumSq = 0.0
        val count = (sampleEnd - sampleStart).coerceAtLeast(1)
        for (i in sampleStart until sampleEnd) {
            val m = (left[i] + right[i]) * 0.5f
            sumSq += m * m
        }
        val rms = kotlin.math.sqrt(sumSq / count).toFloat().coerceIn(0f, 1f)
        val centerX = frameW / 2f
        val centerY = frameH * 0.40f
        val pulse = 0.16f + rms * 0.22f + 0.03f * kotlin.math.sin(timeMs / 180.0).toFloat()
        val shortSide = min(frameW, frameH).toFloat()
        val outerGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x2626A69A }
        val innerGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x4826A69A }
        canvas.drawCircle(centerX, centerY, shortSide * (pulse + 0.07f), outerGlow)
        canvas.drawCircle(centerX, centerY, shortSide * pulse, innerGlow)

        val bars = 24
        val barAreaWidth = (rightInset - leftInset - 120f).coerceAtLeast(240f)
        val barStartX = leftInset + 60f
        val barSlot = barAreaWidth / bars
        val barWidth = (barSlot * 0.58f).coerceAtLeast(8f)
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFE6B450.toInt()
            style = Paint.Style.FILL
        }
        val chunk = (count / bars).coerceAtLeast(1)
        for (b in 0 until bars) {
            val bStart = (sampleStart + b * chunk).coerceAtMost(sampleEnd)
            val bEnd = (bStart + chunk).coerceAtMost(sampleEnd)
            var peak = 0.04f
            for (i in bStart until bEnd) {
                val mag = kotlin.math.abs((left[i] + right[i]) * 0.5f)
                if (mag > peak) peak = mag
            }
            val barH = (peak.coerceIn(0.05f, 1f) * 240f).coerceAtLeast(14f)
            val x = barStartX + b * barSlot
            canvas.drawRoundRect(
                RectF(x, centerY - barH / 2f, x + barWidth, centerY + barH / 2f),
                barWidth / 2f,
                barWidth / 2f,
                barPaint,
            )
        }

        val lines = document.lyrics.lines
        val active = if (lines.any { it.startMs != null }) {
            lines.indexOfLast { line -> (line.startMs ?: Long.MAX_VALUE) <= timeMs }.coerceAtLeast(0)
        } else {
            if (lines.isEmpty()) -1 else ((timeMs / 2500L).toInt() % lines.size)
        }
        val lyricPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            textSize = 60f
            isFakeBoldText = true
        }
        val nextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xB3FFFFFF.toInt()
            textSize = 40f
        }
        val currentText = lines.getOrNull(active)?.text ?: document.title.ifBlank { "Sing with SwaraLab" }
        val nextText = lines.getOrNull(active + 1)?.text.orEmpty()
        drawWrapped(canvas, currentText, leftInset + 28f, bottomInset - 240f, rightInset - leftInset - 56f, lyricPaint)
        if (nextText.isNotBlank()) {
            drawWrapped(canvas, nextText, leftInset + 28f, bottomInset - 110f, rightInset - leftInset - 56f, nextPaint)
        }

        val barY = bottomInset - 36f
        val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x33FFFFFF
            style = Paint.Style.FILL
        }
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF26A69A.toInt()
            style = Paint.Style.FILL
        }
        val barLeft = leftInset + 28f
        val barRight = rightInset - 28f
        canvas.drawRoundRect(RectF(barLeft, barY, barRight, barY + 10f), 5f, 5f, trackPaint)
        val fillRight = barLeft + (barRight - barLeft) * progress.coerceIn(0f, 1f)
        canvas.drawRoundRect(RectF(barLeft, barY, fillRight, barY + 10f), 5f, 5f, fillPaint)
    }

    private fun drawWrapped(
        canvas: Canvas,
        text: String,
        x: Float,
        y: Float,
        width: Float,
        paint: Paint,
    ) {
        val words = text.split(' ')
        var line = ""
        var cursorY = y
        for (word in words) {
            val trial = if (line.isBlank()) word else "$line $word"
            if (paint.measureText(trial) > width && line.isNotBlank()) {
                canvas.drawText(line, x, cursorY, paint)
                cursorY += paint.textSize + 8f
                line = word
            } else {
                line = trial
            }
        }
        if (line.isNotBlank()) canvas.drawText(line, x, cursorY, paint)
    }

    private fun rgbToYuv(bitmap: Bitmap, pixels: IntArray, out: ByteArray, semiPlanar: Boolean) {
        val width = bitmap.width
        val height = bitmap.height
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        var yIndex = 0
        var uvIndex = width * height
        var uIndex = width * height
        var vIndex = uIndex + (width / 2) * (height / 2)
        var index = 0
        for (j in 0 until height) {
            for (i in 0 until width) {
                val color = pixels[index++]
                val r = (color shr 16) and 0xFF
                val g = (color shr 8) and 0xFF
                val b = color and 0xFF
                val y = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                out[yIndex++] = y.coerceIn(0, 255).toByte()
                if (j % 2 == 0 && i % 2 == 0) {
                    val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                    val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                    if (semiPlanar) {
                        out[uvIndex++] = u.coerceIn(0, 255).toByte()
                        out[uvIndex++] = v.coerceIn(0, 255).toByte()
                    } else {
                        out[uIndex++] = u.coerceIn(0, 255).toByte()
                        out[vIndex++] = v.coerceIn(0, 255).toByte()
                    }
                }
            }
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
                    info.set(0, size, extractor.sampleTime,
                        if (extractor.sampleFlags and android.media.MediaExtractor.SAMPLE_FLAG_SYNC != 0)
                            MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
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
