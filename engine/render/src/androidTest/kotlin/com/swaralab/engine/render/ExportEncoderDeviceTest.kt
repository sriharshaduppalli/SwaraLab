package com.swaralab.engine.render

import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.swaralab.domain.model.FrameFormat
import com.swaralab.domain.model.PublishSettings
import com.swaralab.domain.model.SessionDocument
import com.swaralab.domain.model.SessionKind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

/**
 * AndroidX instrumentation tests.
 * Run on physical devices as well as an emulator; extractor validation is not a
 * substitute for checking decoded picture colors, audio playback and A/V sync.
 */
@RunWith(AndroidJUnit4::class)
class ExportEncoderDeviceTest {
    private lateinit var folder: File
    private val rate = 48_000
    private val tone get() = FloatArray(rate) { (0.25 * sin(2 * PI * 440 * it / rate)).toFloat() }

    @Before
    fun setUp() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        // Production session exports live under filesDir. Android may evict
        // cacheDir mid-encode on low-storage devices, making a retry test nondeterministic.
        folder = File(instrumentation.targetContext.filesDir, "export-test-${System.nanoTime()}").apply {
            check(mkdirs()) { "Could not create the test export directory" }
        }
    }

    @After
    fun tearDown() {
        if (::folder.isInitialized) folder.deleteRecursively()
    }

    @Test
    fun testAacFinalizedTrackSizeCapAndRetry() {
        val out = File(folder, "compact.m4a")
        val pcm = tone
        var error = ""
        assertTrue(CompactAudioEncoder.writeAacM4a(out, rate, pcm, pcm, onError = { error = it }))
        EncodedMediaValidator.requireTracks(out, 1_000_000, video = false)
        assertFalse(CompactAudioEncoder.writeAacM4a(out, rate, pcm, pcm, maxBytes = 1, onError = { error = it }))
        assertTrue(error, error.contains("exceeding"))
        assertFalse("An oversized export must not remain shareable", out.exists())
        assertTrue(CompactAudioEncoder.writeAacM4a(out, rate, pcm, pcm))
    }

    @Test
    fun testLyricShapesHaveRealAudioAndVideoAndNoSidecar() {
        for (frame in FrameFormat.entries) {
            val out = File(folder, "$frame.mp4")
            var error = ""
            val progress = mutableListOf<Float>()
            val ok = LyricVideoRenderer.writeMp4(
                out, document(frame), tone, sampleRate = rate,
                onError = { error = it }, onProgress = { progress += it },
            )
            // A device without a supported encoder is a compatibility failure,
            // not a successful video test.
            assertTrue(error, ok)
            EncodedMediaValidator.requireTracks(out, 1_000_000, video = true)
            assertFalse(File(folder, "$frame-audio.m4a").exists())
            assertEquals(1f, progress.last(), 0.0001f)
            assertTrue(progress.zipWithNext().all { (a, b) -> b >= a })
            assertTrue("Must report intermediate encoded progress", progress.any { it > 0.15f && it < 0.95f })
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(out.absolutePath)
                val format = (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }
                    .first { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                val size = ExportEncodingPolicy.Size(
                    format.getInteger(MediaFormat.KEY_WIDTH), format.getInteger(MediaFormat.KEY_HEIGHT),
                )
                assertTrue(size in ExportEncodingPolicy.sizes(frame))
            } finally {
                extractor.release()
            }
        }
    }

    @Test
    fun testFailureDuringVideoOutputCleansBothFiles() {
        val out = File(folder, "interrupted.mp4")
        var error = ""
        assertFalse(LyricVideoRenderer.writeMp4(
            out, document(FrameFormat.VERTICAL), tone, sampleRate = rate,
            onProgress = { if (it > 0.15f) throw IllegalStateException("Injected output failure") },
            onError = { error = it },
        ))
        assertTrue(error, error.contains("Injected output failure"))
        assertFalse(out.exists())
        assertFalse(File(folder, "interrupted-audio.m4a").exists())
    }

    @Test
    fun testAacFailureDuringOutputRemovesPartialFileAndAllowsRetry() {
        val out = File(folder, "interrupted.m4a")
        var error = ""
        assertFalse(CompactAudioEncoder.writeAacM4a(
            out, rate, tone,
            onProgress = { throw IllegalStateException("Injected AAC failure") },
            onError = { error = it },
        ))
        assertTrue(error, error.contains("Injected AAC failure"))
        assertFalse(out.exists())
        assertTrue(CompactAudioEncoder.writeAacM4a(out, rate, tone))
    }

    @Test
    fun testInvalidInputCannotLeaveStaleSuccessFiles() {
        val out = File(folder, "empty.mp4").apply { writeText("old result") }
        val sidecar = File(folder, "empty-audio.m4a").apply { writeText("old audio") }
        assertFalse(LyricVideoRenderer.writeMp4(
            out, document(FrameFormat.VERTICAL), floatArrayOf(), sampleRate = rate,
        ))
        assertFalse(out.exists())
        assertFalse(sidecar.exists())
        val audio = File(folder, "empty.m4a").apply { writeText("old audio") }
        assertFalse(CompactAudioEncoder.writeAacM4a(audio, 0, tone))
        assertFalse(audio.exists())
    }

    @Test
    fun testValidatorRejectsAudioOnlyFileAsVideo() {
        val audio = File(folder, "audio-only.m4a")
        assertTrue(CompactAudioEncoder.writeAacM4a(audio, rate, tone))
        var rejected = false
        try {
            EncodedMediaValidator.requireTracks(audio, 1_000_000, video = true)
        } catch (_: IllegalStateException) {
            rejected = true
        }
        assertTrue("An audio-only container must not pass video verification", rejected)
        rejected = false
        try {
            EncodedMediaValidator.requireTracks(audio, 2_000_000, video = false)
        } catch (_: IllegalStateException) {
            rejected = true
        }
        assertTrue("A shortened track must not pass full-duration verification", rejected)
    }

    private fun document(frame: FrameFormat) = SessionDocument(
        id = "device-test", title = "Lyric export", kind = SessionKind.SONG,
        createdAtEpochMs = 0, updatedAtEpochMs = 0,
        publish = PublishSettings(frame = frame),
    )
}
