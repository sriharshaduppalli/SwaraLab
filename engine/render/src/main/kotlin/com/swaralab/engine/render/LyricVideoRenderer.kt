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
import com.swaralab.domain.model.FrameFormat
import com.swaralab.domain.model.SafeFrames
import com.swaralab.domain.model.SessionDocument
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Renders a 9:16 lyric video from the finished mix. Lyrics stay inside the
 * Reels / Shorts / WhatsApp safe frame stored on the session.
 */
object LyricVideoRenderer {
    private const val WIDTH = 1080
    private const val HEIGHT = 1920
    private const val FPS = 24

    private const val TAG = "SwaraLyricVideo"

    private data class AvcEncoderPlan(
        val name: String,
        val colorFormat: Int,
        val semiPlanar: Boolean,
    )

    /**
     * Pick an H.264 encoder that actually accepts the frame layout we feed it.
     * Hardware encoders usually take NV12 (semi-planar); the common software
     * encoder (c2.android.avc.encoder) only takes planar I420 — feeding it
     * semi-planar produces no output, which left some devices with only the
     * audio sidecar and no video file.
     */
    private fun pickAvcEncoder(): AvcEncoderPlan? {
        val type = MediaFormat.MIMETYPE_VIDEO_AVC
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        var planarFallback: AvcEncoderPlan? = null
        for (info in list.codecInfos) {
            if (!info.isEncoder) continue
            if (!info.supportedTypes.contains(type)) continue
            val caps = runCatching { info.getCapabilitiesForType(type) }.getOrNull() ?: continue
            val software = info.name.startsWith("c2.android") || info.name.startsWith("OMX.google")
            if (!software && caps.colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar)) {
                return AvcEncoderPlan(info.name, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar, semiPlanar = true)
            }
            if (planarFallback == null &&
                (caps.colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar) ||
                    caps.colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible))
            ) {
                planarFallback = AvcEncoderPlan(info.name, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar, semiPlanar = false)
            }
        }
        return planarFallback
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
    ): Boolean {
        if (left.isEmpty()) {
            onError("The mix is silent, so there is nothing to render.")
            return false
        }
        val audioFile = File(outFile.parentFile ?: File("."), "${outFile.nameWithoutExtension}-audio.m4a")
        return runCatching {
            outFile.parentFile?.mkdirs()
            if (outFile.exists()) outFile.delete()
            runCatching { audioFile.delete() }

            val frames = min(left.size, right.size)
            val durationUs = (frames * 1_000_000L) / sampleRate
            val frameCount = ((durationUs * FPS) / 1_000_000L).toInt().coerceAtLeast(1)
            val audioOk = CompactAudioEncoder.writeAacM4a(audioFile, sampleRate, left, right)
            if (!audioOk) {
                runCatching { audioFile.delete() }
                onError("Could not encode the audio track.")
                return@runCatching false
            }

            val plan = pickAvcEncoder()
            if (plan == null) {
                runCatching { audioFile.delete() }
                onError("No H.264 video encoder is available on this device.")
                return@runCatching false
            }

            // The card follows the session's frame format: 9:16 vertical by
            // default, 1:1 for Square targets, 16:9 for Wide targets.
            val frameW: Int
            val frameH: Int
            when (document.publish.frame) {
                FrameFormat.SQUARE -> { frameW = WIDTH; frameH = WIDTH }
                FrameFormat.LANDSCAPE -> { frameW = HEIGHT; frameH = WIDTH }
                FrameFormat.VERTICAL -> { frameW = WIDTH; frameH = HEIGHT }
            }

            var encoder: MediaCodec? = null
            var muxer: MediaMuxer? = null
            var bitmap: Bitmap? = null
            var muxerStarted = false
            var ok = false
            var failure = "the encoder produced no video"
            try {
                val codec = runCatching { MediaCodec.createByCodecName(plan.name) }
                    .getOrElse { MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC) }
                encoder = codec
                val videoFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, frameW, frameH).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, plan.colorFormat)
                    setInteger(MediaFormat.KEY_BIT_RATE, 8_000_000)
                    setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                }
                codec.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                codec.start()

                val mux = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                muxer = mux
                var videoTrack = -1
                var audioTrack = -1
                val info = MediaCodec.BufferInfo()
                var frameIndex = 0
                var inputDone = false
                var outputDone = false
                var idlePolls = 0
                val startedNs = System.nanoTime()
                val frameBitmap = Bitmap.createBitmap(frameW, frameH, Bitmap.Config.ARGB_8888)
                bitmap = frameBitmap
                val canvas = Canvas(frameBitmap)
                val pixels = IntArray(frameW * frameH)
                val yuv = ByteArray(frameW * frameH * 3 / 2)
                val samplesPerVideoFrame = (sampleRate / FPS).coerceAtLeast(1)

                while (!outputDone) {
                    if (System.nanoTime() - startedNs > 180_000_000_000L) {
                        failure = "the encoder timed out"
                        break
                    }
                    if (!inputDone) {
                        val inIndex = codec.dequeueInputBuffer(20_000L)
                        if (inIndex >= 0) {
                            if (frameIndex >= frameCount) {
                                codec.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val ptsUs = (frameIndex * 1_000_000L) / FPS
                                val sampleStart = (frameIndex * samplesPerVideoFrame).coerceIn(0, (frames - 1).coerceAtLeast(0))
                                val sampleEnd = (sampleStart + samplesPerVideoFrame).coerceAtMost(frames)
                                val progress = frameIndex.toFloat() / frameCount.coerceAtLeast(1)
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
                                    frameW = frameW,
                                    frameH = frameH,
                                )
                                rgbToYuv(frameBitmap, pixels, yuv, plan.semiPlanar)
                                val inBuf = codec.getInputBuffer(inIndex)
                                if (inBuf != null) {
                                    inBuf.clear()
                                    inBuf.put(yuv)
                                    codec.queueInputBuffer(inIndex, 0, yuv.size, ptsUs, 0)
                                }
                                frameIndex += 1
                            }
                        }
                    }

                    val outIndex = codec.dequeueOutputBuffer(info, 20_000L)
                    when {
                        outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            videoTrack = mux.addTrack(codec.outputFormat)
                            audioTrack = addAacTrack(mux, audioFile)
                            mux.start()
                            muxerStarted = true
                        }
                        outIndex >= 0 -> {
                            idlePolls = 0
                            val outBuf = codec.getOutputBuffer(outIndex)
                            if (outBuf != null && info.size > 0 && muxerStarted && videoTrack >= 0) {
                                outBuf.position(info.offset)
                                outBuf.limit(info.offset + info.size)
                                mux.writeSampleData(videoTrack, outBuf, info)
                            }
                            codec.releaseOutputBuffer(outIndex, false)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                        else -> {
                            if (inputDone && !outputDone) {
                                idlePolls += 1
                                if (idlePolls > 1_500) {
                                    failure = "the encoder stalled after the last frame"
                                    break
                                }
                            }
                        }
                    }
                }

                if (muxerStarted && audioTrack >= 0) {
                    copyAacSamples(mux, audioTrack, audioFile)
                }
                ok = outputDone && muxerStarted && videoTrack >= 0
            } catch (t: Throwable) {
                failure = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
                android.util.Log.e(TAG, "Lyric video render failed", t)
            } finally {
                runCatching { encoder?.stop() }
                runCatching { encoder?.release() }
                runCatching { if (muxerStarted) muxer?.stop() }
                runCatching { muxer?.release() }
                bitmap?.recycle()
            }
            if (ok && (!outFile.isFile || outFile.length() <= 0L)) ok = false
            if (!ok) {
                runCatching { audioFile.delete() }
                runCatching { outFile.delete() }
                onError("Lyric video render failed: $failure")
            }
            ok
        }.getOrElse { t ->
            android.util.Log.e(TAG, "Lyric video render crashed", t)
            runCatching { audioFile.delete() }
            onError("Lyric video render failed: ${t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName}")
            false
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
        extractor.setDataSource(aacFile.absolutePath)
        val format = extractor.getTrackFormat(0)
        extractor.release()
        return muxer.addTrack(format)
    }

    private fun copyAacSamples(muxer: MediaMuxer, track: Int, aacFile: File) {
        val extractor = android.media.MediaExtractor()
        extractor.setDataSource(aacFile.absolutePath)
        extractor.selectTrack(0)
        val buffer = ByteBuffer.allocate(64 * 1024)
        val info = MediaCodec.BufferInfo()
        while (true) {
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            info.offset = 0
            info.size = size
            info.presentationTimeUs = extractor.sampleTime
            info.flags = extractor.sampleFlags
            muxer.writeSampleData(track, buffer, info)
            extractor.advance()
        }
        extractor.release()
    }
}
