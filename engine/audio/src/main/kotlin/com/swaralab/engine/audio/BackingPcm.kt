package com.swaralab.engine.audio

import com.swaralab.domain.config.AudioSpec
import com.swaralab.domain.audio.WavPcm
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Decode a local backing file to 48 kHz mono I16 for the Oboe live mixer. */
internal object BackingPcm {
    data class BedPcm(val pcm: ShortArray, val truncated: Boolean)

    // MediaFormat.getInteger(key, default) is API 29+; minSdk is 26.
    private fun MediaFormat.intOr(key: String, fallback: Int): Int =
        if (containsKey(key)) getInteger(key) else fallback

    fun loadMono48k(file: File, targetRate: Int = AudioSpec.SAMPLE_RATE_HZ): BedPcm? {
        if (!file.isFile) return null
        readWavMono(file, targetRate)?.let { return it }
        return decodeCompressed(file, targetRate)
    }

    private fun readWavMono(file: File, targetRate: Int): BedPcm? {
        // One extra second tells a song that fits apart from one that was cut.
        val mono = WavPcm.readMono(file, AudioSpec.MAX_DECODE_SECONDS + 1) ?: return null
        val resampler = StreamResampler(mono.sampleRate, targetRate, maxFrames(targetRate) + 1)
        resampler.push(mono.samples, mono.samples.size)
        resampler.finish()
        val truncated = resampler.produced > maxFrames(targetRate)
        return BedPcm(resampler.take(maxFrames(targetRate)), truncated)
    }

    private fun decodeCompressed(file: File, targetRate: Int): BedPcm? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        return try {
            extractor.setDataSource(file.absolutePath)
            var format: MediaFormat? = null
            var track = -1
            for (i in 0 until extractor.trackCount) {
                val candidate = extractor.getTrackFormat(i)
                if (candidate.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")) {
                    format = candidate
                    track = i
                    break
                }
            }
            if (track < 0 || format == null) return null
            extractor.selectTrack(track)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            var sourceRate = format.intOr(MediaFormat.KEY_SAMPLE_RATE, targetRate)
            var channels = format.intOr(MediaFormat.KEY_CHANNEL_COUNT, 1).coerceAtLeast(1)
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
            format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            val expectedFrames = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                (format.getLong(MediaFormat.KEY_DURATION) * targetRate / 1_000_000L).toInt()
            } else {
                0
            }
            val decoder = MediaCodec.createDecoderByType(mime).also { codec = it }
            decoder.configure(format, null, null, 0)
            decoder.start()
            val limit = maxFrames(targetRate) + 1
            var resampler: StreamResampler? = null
            var mono = FloatArray(4096)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            while (!outputDone && (resampler?.produced ?: 0) < limit) {
                if (!inputDone) {
                    val inIndex = decoder.dequeueInputBuffer(8_000L)
                    if (inIndex >= 0) {
                        val inBuf = decoder.getInputBuffer(inIndex)
                        val size = if (inBuf != null) extractor.readSampleData(inBuf, 0) else -1
                        if (size < 0) {
                            decoder.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIndex = decoder.dequeueOutputBuffer(info, 8_000L)
                when {
                    outIndex >= 0 -> {
                        val out = decoder.getOutputBuffer(outIndex)
                        if (out != null && info.size > 0) {
                            val active = resampler
                                ?: StreamResampler(sourceRate, targetRate, limit, expectedFrames).also { resampler = it }
                            val view = out.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                            view.position(info.offset)
                            view.limit(info.offset + info.size)
                            val bytesPerSample = if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2
                            val frames = info.size / (bytesPerSample * channels)
                            if (mono.size < frames) mono = FloatArray(frames)
                            downmix(view.slice().order(ByteOrder.LITTLE_ENDIAN), pcmEncoding, channels, frames, mono)
                            active.push(mono, frames)
                        }
                        decoder.releaseOutputBuffer(outIndex, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFormat = decoder.outputFormat
                        sourceRate = outFormat.intOr(MediaFormat.KEY_SAMPLE_RATE, sourceRate)
                        channels = outFormat.intOr(MediaFormat.KEY_CHANNEL_COUNT, channels).coerceAtLeast(1)
                        if (outFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = outFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                        resampler?.setSourceRate(sourceRate)
                    }
                }
            }
            val done = resampler ?: return null
            done.finish()
            // The loop also exits early when the size cap is hit — that is a
            // truncated song, and the caller must fall back to MediaPlayer.
            val truncated = !outputDone || done.produced > maxFrames(targetRate)
            val pcm = done.take(maxFrames(targetRate))
            if (pcm.isEmpty()) null else BedPcm(pcm, truncated)
        } catch (_: Exception) {
            null
        } finally {
            codec?.let { runCatching { it.stop() }; runCatching { it.release() } }
            runCatching { extractor.release() }
        }
    }

    private fun downmix(buf: ByteBuffer, encoding: Int, channels: Int, frames: Int, dest: FloatArray) {
        if (encoding == AudioFormat.ENCODING_PCM_FLOAT) {
            val floats = buf.asFloatBuffer()
            for (i in 0 until frames) {
                val l = floats.get(i * channels).coerceIn(-1f, 1f)
                val r = if (channels > 1) floats.get(i * channels + 1).coerceIn(-1f, 1f) else l
                dest[i] = (l + r) * 0.5f
            }
        } else {
            val shorts = buf.asShortBuffer()
            for (i in 0 until frames) {
                val l = shorts.get(i * channels) / 32768f
                val r = if (channels > 1) shorts.get(i * channels + 1) / 32768f else l
                dest[i] = (l + r) * 0.5f
            }
        }
    }

    fun writeWavMono(file: File, samples: ShortArray, sampleRate: Int = AudioSpec.SAMPLE_RATE_HZ): Boolean = runCatching {
        file.parentFile?.mkdirs()
        val dataBytes = samples.size * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + dataBytes)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1)
        header.putShort(1)
        header.putInt(sampleRate)
        header.putInt(sampleRate * 2)
        header.putShort(2)
        header.putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(dataBytes)
        BufferedOutputStream(FileOutputStream(file), WRITE_CHUNK_BYTES).use { out ->
            out.write(header.array())
            val chunk = ByteBuffer.allocate(WRITE_CHUNK_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            var i = 0
            while (i < samples.size) {
                chunk.clear()
                val n = minOf(WRITE_CHUNK_BYTES / 2, samples.size - i)
                for (k in 0 until n) chunk.putShort(samples[i + k])
                out.write(chunk.array(), 0, n * 2)
                i += n
            }
        }
        file.length() > 44L
    }.getOrDefault(false)

    fun stretch(samples: ShortArray, rate: Float): ShortArray {
        val factor = rate.coerceIn(0.5f, 1.5f)
        if (kotlin.math.abs(factor - 1f) < 0.01f) return samples
        val dest = ShortArray((samples.size / factor).toInt().coerceAtLeast(1))
        val step = factor.toDouble()
        var pos = 0.0
        for (i in dest.indices) {
            val idx = pos.toInt().coerceIn(0, samples.lastIndex)
            dest[i] = samples[idx]
            pos += step
        }
        return dest
    }

    private fun maxFrames(targetRate: Int): Int = targetRate * AudioSpec.MAX_DECODE_SECONDS

    private const val WRITE_CHUNK_BYTES = 64 * 1024
}

/**
 * Linear-interpolating resampler fed one decoder buffer at a time, so a long
 * song never exists as raw bytes, float, and resampled copies all at once.
 * Output matches resampling the whole signal in one pass.
 */
internal class StreamResampler(
    private var fromRate: Int,
    private val toRate: Int,
    private val limit: Int,
    expectedFrames: Int = 0,
) {
    private var out = ShortArray(expectedFrames.coerceIn(4096, limit.coerceAtLeast(4096)))
    var produced = 0
        private set
    private var consumed = 0L
    private var step = stepFor(fromRate)
    private var position = 0.0
    private var last = 0f
    private var hasLast = false

    private fun stepFor(rate: Int): Double = if (rate <= 0) 1.0 else rate.toDouble() / toRate

    fun setSourceRate(rate: Int) {
        if (rate == fromRate || rate <= 0) return
        fromRate = rate
        step = stepFor(rate)
    }

    fun push(src: FloatArray, count: Int) {
        if (count <= 0) return
        val base = consumed
        val end = base + count
        while (produced < limit) {
            val idx = position.toLong()
            if (idx + 1 >= end) break
            val frac = (position - idx).toFloat()
            val s0 = if (idx < base) last else src[(idx - base).toInt()]
            val s1 = src[(idx + 1 - base).toInt()]
            emit(s0 * (1f - frac) + s1 * frac)
            position += step
        }
        last = src[count - 1]
        hasLast = true
        consumed = end
    }

    /** Flushes the tail, holding the final sample where no next sample exists. */
    fun finish() {
        if (!hasLast) return
        val total = if (fromRate <= 0) consumed else ((consumed * toRate) / fromRate).coerceAtLeast(1L)
        val lastIndex = consumed - 1
        while (produced < limit && produced < total) {
            val frac = (position - minOf(position.toLong(), lastIndex)).toFloat()
            emit(last * (1f - frac) + last * frac)
            position += step
        }
    }

    private fun emit(sample: Float) {
        if (produced == out.size) {
            out = out.copyOf(minOf(limit, out.size * 2).coerceAtLeast(out.size + 1))
        }
        out[produced++] = (sample * 32767f).toInt().coerceIn(-32767, 32767).toShort()
    }

    fun take(max: Int): ShortArray {
        val n = minOf(produced, max)
        return if (n == out.size) out else out.copyOf(n)
    }
}
