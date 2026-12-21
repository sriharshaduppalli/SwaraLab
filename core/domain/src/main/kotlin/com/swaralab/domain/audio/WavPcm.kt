package com.swaralab.domain.audio

import com.swaralab.domain.config.AudioSpec
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

data class MonoPcm(
    val sampleRate: Int,
    val samples: FloatArray,
)

object WavPcm {
    fun readMono(file: File, maxSeconds: Int = AudioSpec.MAX_DECODE_SECONDS): MonoPcm? {
        if (!file.isFile || file.length() < 44L) return null
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val head = ByteArray(12)
                raf.readFully(head)
                if (String(head, 0, 4, Charsets.US_ASCII) != "RIFF") return null
                if (String(head, 8, 4, Charsets.US_ASCII) != "WAVE") return null
                var channels = 1
                var sampleRate = AudioSpec.SAMPLE_RATE_HZ
                var bits = 16
                var dataOffset = -1L
                var dataSize = 0
                while (raf.filePointer + 8 <= raf.length()) {
                    val id = ByteArray(4)
                    raf.readFully(id)
                    val sizeBytes = ByteArray(4)
                    raf.readFully(sizeBytes)
                    val size = ByteBuffer.wrap(sizeBytes).order(ByteOrder.LITTLE_ENDIAN).int.coerceAtLeast(0)
                    when (String(id, Charsets.US_ASCII)) {
                        "fmt " -> {
                            val fmt = ByteArray(size)
                            raf.readFully(fmt)
                            if (size >= 16) {
                                val buf = ByteBuffer.wrap(fmt).order(ByteOrder.LITTLE_ENDIAN)
                                buf.short
                                channels = buf.short.toInt().coerceAtLeast(1)
                                sampleRate = buf.int.coerceAtLeast(1)
                                buf.int
                                buf.short
                                bits = buf.short.toInt() and 0xFFFF
                            }
                            if (size % 2 == 1) raf.skipBytes(1)
                        }
                        "data" -> {
                            dataOffset = raf.filePointer
                            dataSize = size
                            break
                        }
                        else -> {
                            raf.skipBytes(size)
                            if (size % 2 == 1) raf.skipBytes(1)
                        }
                    }
                }
                if (dataOffset < 0L || bits != 16 || dataSize < 2) return null
                val bytesPerFrame = AudioSpec.BYTES_PER_PCM16_SAMPLE * channels
                val maxFrames = (sampleRate.toLong() * maxSeconds)
                    .coerceAtMost((Int.MAX_VALUE / bytesPerFrame - 1024).toLong())
                    .toInt()
                val frames = min(dataSize / bytesPerFrame, maxFrames)
                if (frames <= 0) return null
                raf.seek(dataOffset)
                val samples = FloatArray(frames)
                val chunkFrames = (32_768 / bytesPerFrame).coerceAtLeast(1)
                val raw = ByteArray(chunkFrames * bytesPerFrame)
                val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
                var cursor = 0
                while (cursor < frames) {
                    val wantFrames = min(chunkFrames, frames - cursor)
                    val wantBytes = wantFrames * bytesPerFrame
                    var gotBytes = 0
                    while (gotBytes < wantBytes) {
                        val n = raf.read(raw, gotBytes, wantBytes - gotBytes)
                        if (n <= 0) break
                        gotBytes += n
                    }
                    val avail = gotBytes / bytesPerFrame
                    if (avail <= 0) break
                    buf.position(0)
                    buf.limit(avail * bytesPerFrame)
                    if (channels == 1) {
                        for (i in 0 until avail) {
                            samples[cursor + i] = buf.short / 32768f
                        }
                    } else if (channels == 2) {
                        for (i in 0 until avail) {
                            val l = buf.short / 32768f
                            val r = buf.short / 32768f
                            samples[cursor + i] = (l + r) * 0.5f
                        }
                    } else {
                        for (i in 0 until avail) {
                            val l = buf.short / 32768f
                            val r = buf.short / 32768f
                            repeat(channels - 2) { buf.short }
                            samples[cursor + i] = (l + r) * 0.5f
                        }
                    }
                    cursor += avail
                    if (avail < wantFrames) break
                }
                val finalSamples = if (cursor == frames) samples else samples.copyOf(cursor)
                MonoPcm(sampleRate, finalSamples)
            }
        }.getOrNull()
    }
}
