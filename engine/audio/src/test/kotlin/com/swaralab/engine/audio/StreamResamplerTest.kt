package com.swaralab.engine.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.sin

class StreamResamplerTest {
    private fun signal(frames: Int): FloatArray =
        FloatArray(frames) { i -> (0.6 * sin(i * 0.013) + 0.3 * sin(i * 0.21)).toFloat() }

    /** The whole-buffer linear resampler the streaming version replaced. */
    private fun reference(src: FloatArray, fromRate: Int, toRate: Int): ShortArray {
        if (fromRate == toRate) {
            return ShortArray(src.size) { i -> (src[i] * 32767f).toInt().coerceIn(-32767, 32767).toShort() }
        }
        val outLen = ((src.size.toLong() * toRate) / fromRate).toInt().coerceAtLeast(1)
        val dest = ShortArray(outLen)
        val step = fromRate.toDouble() / toRate
        var pos = 0.0
        for (i in dest.indices) {
            val idx = pos.toInt().coerceIn(0, src.lastIndex)
            val frac = (pos - idx).toFloat()
            val next = (idx + 1).coerceAtMost(src.lastIndex)
            val sample = src[idx] * (1f - frac) + src[next] * frac
            dest[i] = (sample * 32767f).toInt().coerceIn(-32767, 32767).toShort()
            pos += step
        }
        return dest
    }

    private fun streamed(src: FloatArray, fromRate: Int, toRate: Int, chunk: Int, limit: Int = Int.MAX_VALUE / 2): ShortArray {
        val resampler = StreamResampler(fromRate, toRate, limit)
        var offset = 0
        val buf = FloatArray(chunk)
        while (offset < src.size) {
            val n = minOf(chunk, src.size - offset)
            System.arraycopy(src, offset, buf, 0, n)
            resampler.push(buf, n)
            offset += n
        }
        resampler.finish()
        return resampler.take(limit)
    }

    @Test
    fun matchesWholeBufferResampleAcrossChunkSizesAndRates() {
        val src = signal(44_100)
        for (rate in intArrayOf(44_100, 48_000, 22_050, 32_000, 96_000)) {
            val expected = reference(src, rate, 48_000)
            for (chunk in intArrayOf(1, 7, 1024, 4096, 44_100)) {
                assertArrayEquals("rate=$rate chunk=$chunk", expected, streamed(src, rate, 48_000, chunk))
            }
        }
    }

    @Test
    fun stopsAtLimitSoCallersCanDetectTruncation() {
        val resampler = StreamResampler(48_000, 48_000, limit = 1_000)
        resampler.push(signal(5_000), 5_000)
        resampler.finish()
        assertEquals(1_000, resampler.produced)
        assertEquals(1_000, resampler.take(1_000).size)
    }
}
