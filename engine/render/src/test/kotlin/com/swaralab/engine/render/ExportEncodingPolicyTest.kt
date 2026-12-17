package com.swaralab.engine.render

import com.swaralab.domain.model.FrameFormat
import com.swaralab.domain.model.PublishSettings
import com.swaralab.domain.model.PublishTarget
import com.swaralab.domain.model.SessionDocument
import com.swaralab.domain.model.SessionKind
import com.swaralab.domain.model.withTarget
import org.junit.Assert.*
import org.junit.Test

class ExportEncodingPolicyTest {
    @Test fun flexibleYuvDoesNotAuthorizePackedI420() {
        assertTrue(ExportEncodingPolicy.packedFormats(intArrayOf(0x7F420888)).isEmpty())
        assertEquals(listOf(19), ExportEncodingPolicy.packedFormats(intArrayOf(0x7F420888, 19)))
        assertEquals(listOf(21, 19), ExportEncodingPolicy.packedFormats(intArrayOf(19, 21)))
        assertTrue(ExportEncodingPolicy.packedFormats(intArrayOf(0x7F000789)).isEmpty())
    }

    @Test fun fallbackSizesKeepAspectRatioAndEvenChromaDimensions() {
        for (frame in FrameFormat.entries) {
            val sizes = ExportEncodingPolicy.sizes(frame)
            assertEquals(3, sizes.size)
            assertTrue(sizes.zipWithNext().all { (a, b) -> a.width > b.width && a.height > b.height })
            sizes.forEach {
                assertEquals(0, it.width % 2)
                assertEquals(0, it.height % 2)
                when (frame) {
                    FrameFormat.VERTICAL -> assertEquals(it.width * 16, it.height * 9)
                    FrameFormat.SQUARE -> assertEquals(it.width, it.height)
                    FrameFormat.LANDSCAPE -> assertEquals(it.width * 9, it.height * 16)
                }
            }
        }
    }

    @Test fun sameTargetPreservesIntentionalMasteringAndFraming() {
        val settings = PublishSettings(
            target = PublishTarget.REELS, loudnessLufs = -19f, truePeakDbtp = -3f,
            frame = FrameFormat.SQUARE, burnLyrics = false, includeCredits = false,
        )
        val doc = document(settings)
        assertSame(doc, ExportEncodingPolicy.documentForTarget(doc, PublishTarget.REELS))
    }

    @Test fun changedTargetAppliesItsMasteringAndFrameWithoutMutatingSource() {
        val doc = document(PublishSettings(target = PublishTarget.MASTER))
        val result = ExportEncodingPolicy.documentForTarget(doc, PublishTarget.WHATSAPP)
        assertEquals(doc.publish.withTarget(PublishTarget.WHATSAPP), result.publish)
        assertEquals(PublishTarget.MASTER, doc.publish.target)
        assertEquals(doc.copy(publish = result.publish), result)
    }

    @Test fun bitrateFloorIsNotTreatedAsSizeGuarantee() {
        assertEquals(48_000, ExportEncodingPolicy.aacBitrate(48_000 * 600, 48_000, true, 1000))
        assertFalse(ExportEncodingPolicy.fitsSizeLimit(1001, 1000))
        assertTrue(ExportEncodingPolicy.fitsSizeLimit(1000, 1000))
        assertFalse(ExportEncodingPolicy.fitsSizeLimit(0, null))
        assertTrue(ExportEncodingPolicy.fitsSizeLimit(Long.MAX_VALUE, null))
        assertEquals(192_000, ExportEncodingPolicy.aacBitrate(48_000, 48_000, true, Long.MAX_VALUE))
        assertEquals(128_000, ExportEncodingPolicy.aacBitrate(48_000, 48_000, false, null))
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidSampleRateIsRejected() {
        ExportEncodingPolicy.aacBitrate(1, 0, false, null)
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidSizeBudgetIsRejected() {
        ExportEncodingPolicy.aacBitrate(1, 48_000, false, 0)
    }

    @Test fun codecConfigAndEmptyEosAreNotMedia() {
        assertFalse(ExportEncodingPolicy.isMediaSample(20, 2))
        assertFalse(ExportEncodingPolicy.isMediaSample(20, 2 or 4))
        assertFalse(ExportEncodingPolicy.isMediaSample(0, 4))
        assertTrue(ExportEncodingPolicy.isMediaSample(20, 1))
        assertTrue(ExportEncodingPolicy.isMediaSample(20, 4))
    }

    @Test fun longRunningExportDoesNotTimeOutWhileAdvancing() {
        var now = 0L
        val watchdog = EncoderWatchdog(timeoutNs = 60_000_000_000L, now = { now })
        repeat(60) {
            now += 30_000_000_000L
            watchdog.checkActive()
            watchdog.progressed()
        }
        assertEquals(1_800_000_000_000L, now)
    }

    @Test(expected = IllegalStateException::class)
    fun repeatedPollingDoesNotResetInactivityDeadline() {
        var now = 0L
        val watchdog = EncoderWatchdog(timeoutNs = 10, now = { now })
        repeat(10) { watchdog.checkActive() }
        now = 10
        watchdog.checkActive()
    }

    private fun document(settings: PublishSettings) = SessionDocument(
        id = "test", title = "Export policy", kind = SessionKind.SONG,
        createdAtEpochMs = 0, updatedAtEpochMs = 0, publish = settings,
    )
}
