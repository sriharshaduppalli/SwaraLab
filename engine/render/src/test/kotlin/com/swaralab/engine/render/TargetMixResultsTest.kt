package com.swaralab.engine.render

import com.swaralab.domain.command.SessionCommand
import com.swaralab.domain.command.SessionEdit
import com.swaralab.domain.command.SessionReducer
import com.swaralab.domain.identity.UuidIdGenerator
import com.swaralab.domain.layout.SessionLayout
import com.swaralab.domain.model.PublishTarget
import com.swaralab.domain.model.SessionKind
import com.swaralab.domain.model.TrackRole
import com.swaralab.domain.model.withTarget
import com.swaralab.domain.port.ExportKind
import com.swaralab.domain.port.ExportRequest
import com.swaralab.domain.port.ExportResult
import com.swaralab.domain.time.SystemClock
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Publish target → result contract: every target keeps its promised loudness
 * ordering in the actual exported files, not just in the settings object.
 *
 *   REELS / SHORTS  −11 LUFS (hottest)
 *   SQUARE / WIDE   −13 LUFS
 *   MASTER          −14 LUFS
 *   WHATSAPP        −16 LUFS (quietest, size-capped AAC)
 */
class TargetMixResultsTest {

    @Test
    fun eachTargetLandsAtItsPromisedLoudness() = runBlocking {
        val root = Files.createTempDirectory("swaralab-target-mix").toFile()
        try {
            val reducer = SessionReducer(UuidIdGenerator(), SystemClock())
            var doc = reducer.create(SessionKind.SONG, "Target Results")
            val sessionDir = File(root, doc.id).apply { mkdirs() }

            val rate = 48_000
            val frames = rate * 6
            val left = FloatArray(frames)
            val right = FloatArray(frames)
            for (i in 0 until frames) {
                val t = i / rate.toDouble()
                left[i] = (0.32 * sin(2 * PI * 220.0 * t) + 0.14 * sin(2 * PI * 330.0 * t)).toFloat()
                right[i] = (0.24 * sin(2 * PI * 165.0 * t)).toFloat()
            }

            val backingRel = SessionLayout.backingFile("target-bed.wav")
            writeStereoWav(File(sessionDir, backingRel).also { it.parentFile?.mkdirs() }, left, right, rate)
            val backingId = doc.tracks.first { it.role == TrackRole.BACKING }.id
            doc = applied(reducer, doc, SessionCommand.ImportBacking(backingId, backingRel, 6_000L, true, "Bed"))

            val takeRel = SessionLayout.takeWav("target-take")
            writeMonoWav(File(sessionDir, takeRel).also { it.parentFile?.mkdirs() }, left, right, rate)
            val leadId = doc.tracks.first { it.role == TrackRole.LEAD }.id
            doc = applied(reducer, doc, SessionCommand.CommitTake(leadId, takeRel, 6_000L, label = "Take"))

            val engine = WavMixRenderEngine(root)
            val rmsByTarget = mutableMapOf<PublishTarget, Float>()
            for (target in PublishTarget.entries) {
                val targetDoc = doc.copy(publish = doc.publish.withTarget(target))
                val result = engine.export(targetDoc, ExportRequest(target, ExportKind.MIX))
                assertTrue("MIX should write for $target, got $result", result is ExportResult.Written)
                val file = File(sessionDir, (result as ExportResult.Written).relativePath)
                val (mixL, mixR, mixRate) = readStereoWav(file)
                assertEquals(rate, mixRate)
                val mixRms = rms(mixL, mixR)
                rmsByTarget[target] = mixRms
                assertTrue("Every target must render non-silent audio, $target=$mixRms", mixRms > 0.01f)
                val expectedBytes = file.readBytes()
                val requestOnly = engine.export(doc, ExportRequest(target, ExportKind.MIX))
                assertTrue(requestOnly is ExportResult.Written)
                assertArrayEquals(
                    "A request target must change mastering, not only the filename",
                    expectedBytes,
                    File(sessionDir, (requestOnly as ExportResult.Written).relativePath).readBytes(),
                )
            }

            val reels = rmsByTarget.getValue(PublishTarget.REELS)
            val shorts = rmsByTarget.getValue(PublishTarget.SHORTS)
            val square = rmsByTarget.getValue(PublishTarget.SQUARE)
            val wide = rmsByTarget.getValue(PublishTarget.LANDSCAPE)
            val master = rmsByTarget.getValue(PublishTarget.MASTER)
            val whatsapp = rmsByTarget.getValue(PublishTarget.WHATSAPP)

            assertEquals("Reels and Shorts share one loudness recipe", reels, shorts, reels * 0.05f)
            assertEquals("Square and Wide share one loudness recipe", square, wide, square * 0.05f)

            assertTrue(
                "Reels must be the hottest master (~3 dB over studio), reels=$reels master=$master",
                reels > master * 1.25f,
            )
            assertTrue(
                "Master must beat the WhatsApp-safe level (~2 dB), master=$master whatsapp=$whatsapp",
                master > whatsapp * 1.25f,
            )
            assertTrue(
                "Square/Wide sit between Master and Reels, square=$square master=$master reels=$reels",
                square > master * 1.1f && square < reels * 0.95f,
            )
            val intentional = doc.copy(publish = doc.publish.withTarget(PublishTarget.REELS).copy(loudnessLufs = -24f))
            val custom = engine.export(intentional, ExportRequest(PublishTarget.REELS, ExportKind.MIX))
            assertTrue(custom is ExportResult.Written)
            val (customL, customR) = readStereoWav(File(sessionDir, (custom as ExportResult.Written).relativePath))
            assertTrue("Same-target custom mastering must survive export", rms(customL, customR) < reels * 0.5f)
        } finally {
            root.deleteRecursively()
        }
    }

    private fun applied(reducer: SessionReducer, doc: com.swaralab.domain.model.SessionDocument, command: SessionCommand) =
        (reducer.apply(doc, command) as SessionEdit.Applied).document

    private fun rms(left: FloatArray, right: FloatArray): Float {
        val n = minOf(left.size, right.size)
        var sum = 0.0
        for (i in 0 until n) {
            val m = (left[i] + right[i]) * 0.5f
            sum += m * m
        }
        return sqrt(sum / n).toFloat()
    }

    private fun readStereoWav(file: File): Triple<FloatArray, FloatArray, Int> {
        val bytes = file.readBytes()
        val rate = ByteBuffer.wrap(bytes, 24, 4).order(ByteOrder.LITTLE_ENDIAN).int
        val pcm = ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(ByteOrder.LITTLE_ENDIAN)
        val frames = (bytes.size - 44) / 4
        val left = FloatArray(frames)
        val right = FloatArray(frames)
        for (i in 0 until frames) {
            left[i] = pcm.short / 32768f
            right[i] = pcm.short / 32768f
        }
        return Triple(left, right, rate)
    }

    private fun writeStereoWav(file: File, left: FloatArray, right: FloatArray, rate: Int) {
        val frames = minOf(left.size, right.size)
        val data = ByteBuffer.allocate(44 + frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        header(data, rate, channels = 2, dataBytes = frames * 4)
        for (i in 0 until frames) {
            data.putShort((left[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort())
            data.putShort((right[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort())
        }
        file.writeBytes(data.array())
    }

    private fun writeMonoWav(file: File, left: FloatArray, right: FloatArray, rate: Int) {
        val frames = minOf(left.size, right.size)
        val data = ByteBuffer.allocate(44 + frames * 2).order(ByteOrder.LITTLE_ENDIAN)
        header(data, rate, channels = 1, dataBytes = frames * 2)
        for (i in 0 until frames) {
            val m = ((left[i] + right[i]) * 0.5f).coerceIn(-1f, 1f)
            data.putShort((m * 32767f).toInt().toShort())
        }
        file.writeBytes(data.array())
    }

    private fun header(data: ByteBuffer, rate: Int, channels: Int, dataBytes: Int) {
        data.put("RIFF".toByteArray())
        data.putInt(36 + dataBytes)
        data.put("WAVE".toByteArray())
        data.put("fmt ".toByteArray())
        data.putInt(16)
        data.putShort(1)
        data.putShort(channels.toShort())
        data.putInt(rate)
        data.putInt(rate * channels * 2)
        data.putShort((channels * 2).toShort())
        data.putShort(16)
        data.put("data".toByteArray())
        data.putInt(dataBytes)
    }
}
