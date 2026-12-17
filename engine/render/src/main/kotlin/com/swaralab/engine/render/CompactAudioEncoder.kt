package com.swaralab.engine.render

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteOrder
import kotlin.math.min

/**
 * Encodes a mono/stereo mix as AAC inside an M4A container so singers can share a
 * smaller file on WhatsApp, Reels, and Shorts.
 */
object CompactAudioEncoder {
    fun writeAacM4a(
        outFile: File,
        sampleRate: Int,
        left: FloatArray,
        right: FloatArray? = null,
        maxBytes: Long? = null,
        onError: (String) -> Unit = {},
        onProgress: (Float) -> Unit = {},
    ): Boolean {
        var encoder: MediaCodec? = null
        var container: MediaMuxer? = null
        var muxerStarted = false
        var success = false
        try {
            outFile.parentFile?.mkdirs()
            check(!outFile.exists() || outFile.delete()) { "Could not replace the previous audio export." }
            val stereo = right != null
            val channels = if (stereo) 2 else 1
            val frames = if (stereo) min(left.size, right!!.size) else left.size
            val bitrate = ExportEncodingPolicy.aacBitrate(frames, sampleRate, stereo, maxBytes)
            val durationUs = frames * 1_000_000L / sampleRate
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 32_768)
            }
            val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also { encoder = it }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                .also { container = it }
            var trackIndex = -1
            val info = MediaCodec.BufferInfo()
            var offset = 0
            var inputDone = false
            var outputDone = false
            var samplesWritten = 0
            var reportedProgress = -1
            val watchdog = EncoderWatchdog()
            while (!outputDone) {
                watchdog.checkActive()
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(10_000L)
                    if (inIndex >= 0) {
                        val inBuf = checkNotNull(codec.getInputBuffer(inIndex)) { "Missing AAC input buffer." }
                        inBuf.clear()
                        inBuf.order(ByteOrder.LITTLE_ENDIAN)
                        val remaining = frames - offset
                        if (remaining <= 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, durationUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val count = min(min(1024, remaining), inBuf.remaining() / (channels * 2))
                            check(count > 0) { "AAC input buffer is too small." }
                            for (i in 0 until count) {
                                val l = (left[offset + i].coerceIn(-1f, 1f) * 32767f).toInt()
                                inBuf.putShort(l.toShort())
                                if (stereo) {
                                    val r = (right!![offset + i].coerceIn(-1f, 1f) * 32767f).toInt()
                                    inBuf.putShort(r.toShort())
                                }
                            }
                            val pts = (offset * 1_000_000L) / sampleRate
                            codec.queueInputBuffer(inIndex, 0, count * channels * 2, pts, 0)
                            offset += count
                        }
                        watchdog.progressed()
                    }
                }
                val outIndex = codec.dequeueOutputBuffer(info, 10_000L)
                when {
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        check(!muxerStarted) { "AAC output format changed twice." }
                        trackIndex = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        muxerStarted = true
                        watchdog.progressed()
                    }
                    outIndex >= 0 -> {
                        try {
                            if (ExportEncodingPolicy.isMediaSample(info.size, info.flags)) {
                                check(muxerStarted) { "AAC sample arrived before its format." }
                                val outBuf = checkNotNull(codec.getOutputBuffer(outIndex))
                                outBuf.position(info.offset)
                                outBuf.limit(info.offset + info.size)
                                muxer.writeSampleData(trackIndex, outBuf, info)
                                samplesWritten++
                                watchdog.progressed()
                                val progress = (info.presentationTimeUs.toDouble() / durationUs.coerceAtLeast(1))
                                    .coerceIn(0.0, 0.99).toFloat()
                                if ((progress * 100).toInt() > reportedProgress) {
                                    reportedProgress = (progress * 100).toInt()
                                    onProgress(progress)
                                }
                            }
                            outputDone = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        } finally {
                            codec.releaseOutputBuffer(outIndex, false)
                        }
                    }
                }
            }
            check(muxerStarted && samplesWritten > 0) { "The AAC encoder produced no audio." }
            // A failed stop means a failed file, even if bytes were written.
            muxerStarted = false
            muxer.stop()
            muxer.release()
            container = null
            EncodedMediaValidator.requireTracks(outFile, durationUs, video = false)
            check(ExportEncodingPolicy.fitsSizeLimit(outFile.length(), maxBytes)) {
                "Compact audio is ${outFile.length()} bytes, exceeding the $maxBytes-byte limit. Choose a shorter clip."
            }
            onProgress(1f)
            success = true
            return true
        } catch (e: Exception) {
            onError(e.message ?: "Could not encode compact audio.")
            return false
        } finally {
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { if (muxerStarted) container?.stop() }
            runCatching { container?.release() }
            if (!success) runCatching { outFile.delete() }
        }
    }
}
