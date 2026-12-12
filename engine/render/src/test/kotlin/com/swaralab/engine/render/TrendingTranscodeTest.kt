package com.swaralab.engine.render

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Trending downloads arrive as MP3/OGG from the open manifest; the Sing flow
 * transcodes them into the 48 kHz stereo WAV the studio backing bed expects.
 * This test exercises the transcode path with a 44.1 kHz source WAV.
 */
class TrendingTranscodeTest {
    @Test
    fun transcodes44kSourceTo48kStereoWav() = runBlocking {
        val dir = Files.createTempDirectory("trending-transcode").toFile()
        try {
            val source = File(dir, "source-44k.wav")
            writeStereoWav(source, sampleRate = 44_100, durationMs = 1_000, freq = 220.0)
            val engine = WavMixRenderEngine(dir)
            val destination = File(dir, "out-48k.wav")
            val durationMs = engine.transcodeToWav48k(source, destination)
            assertTrue("transcode should succeed, got $durationMs", durationMs > 0L)
            assertEquals("duration should match the 1 second source", 1_000L, durationMs)
            val bytes = destination.readBytes()
            assertTrue("wav header present", bytes.size > 44L)
            assertEquals("output must be 48 kHz", 48_000, rateOf(bytes))
            val pcm = ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(ByteOrder.LITTLE_ENDIAN)
            var peak = 0
            var i = 0
            while (i < bytes.size - 44) {
                val sample = abs(pcm.short.toInt())
                if (sample > peak) peak = sample
                i += 400
            }
            assertTrue("output must carry real audio, peak=$peak", peak > 2_000)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun returnsZeroForUndecodableSource() = runBlocking {
        val dir = Files.createTempDirectory("trending-transcode-bad").toFile()
        try {
            val source = File(dir, "broken.bin").apply { writeBytes(byteArrayOf(1, 2, 3, 4, 5)) }
            val engine = WavMixRenderEngine(dir)
            assertEquals(0L, engine.transcodeToWav48k(source, File(dir, "out.wav")))
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun rateOf(bytes: ByteArray): Int =
        ByteBuffer.wrap(bytes, 24, 4).order(ByteOrder.LITTLE_ENDIAN).int

    private fun writeStereoWav(file: File, sampleRate: Int, durationMs: Long, freq: Double) {
        val frames = ((sampleRate * durationMs) / 1000L).toInt()
        val buf = ByteBuffer.allocate(44 + frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray())
        buf.putInt(36 + frames * 4)
        buf.put("WAVE".toByteArray())
        buf.put("fmt ".toByteArray())
        buf.putInt(16)
        buf.putShort(1)
        buf.putShort(2)
        buf.putInt(sampleRate)
        buf.putInt(sampleRate * 4)
        buf.putShort(4)
        buf.putShort(16)
        buf.put("data".toByteArray())
        buf.putInt(frames * 4)
        for (i in 0 until frames) {
            val sample = (0.6 * sin(2.0 * PI * freq * i / sampleRate)).toFloat()
            buf.putShort((sample * 32767f).toInt().toShort())
            buf.putShort((sample * 32767f).toInt().toShort())
        }
        file.parentFile?.mkdirs()
        file.writeBytes(buf.array())
    }
}
