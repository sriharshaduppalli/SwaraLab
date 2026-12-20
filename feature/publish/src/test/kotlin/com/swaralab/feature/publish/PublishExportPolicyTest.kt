package com.swaralab.feature.publish

import com.swaralab.domain.config.ShareTargets
import com.swaralab.domain.model.PublishTarget
import com.swaralab.domain.model.VocalChain
import com.swaralab.domain.port.ExportKind
import org.junit.Assert.*
import org.junit.Test

class PublishExportPolicyTest {
    @Test
    fun targetsSelectMatchingContainers() {
        for (camera in listOf(false, true)) {
            for (target in PublishTarget.entries) {
                val expected = when (target) {
                    PublishTarget.MASTER -> ExportKind.MIX
                    PublishTarget.WHATSAPP -> ExportKind.COMPACT
                    else -> if (camera) ExportKind.VIDEO else ExportKind.LYRIC_VIDEO
                }
                assertEquals(expected, PublishExportPolicy.shareKind(target, camera, null))
                val mime = when (expected) {
                    ExportKind.MIX -> "audio/wav"
                    ExportKind.COMPACT -> "audio/mp4"
                    else -> "video/mp4"
                }
                assertEquals(mime, PublishExportPolicy.intendedMime(ui(target).copy(hasCameraVideo = camera)))
            }
        }
    }

    @Test
    fun appChoiceWinsOverDefaultTargetWhenCreatingAnExport() {
        assertEquals(ExportKind.LYRIC_VIDEO, PublishExportPolicy.shareKind(PublishTarget.WHATSAPP, false, ShareTargets.INSTAGRAM))
        assertEquals(ExportKind.VIDEO, PublishExportPolicy.shareKind(PublishTarget.MASTER, true, ShareTargets.YOUTUBE))
        assertEquals(ExportKind.COMPACT, PublishExportPolicy.shareKind(PublishTarget.REELS, true, ShareTargets.WHATSAPP_BUSINESS))
        assertEquals(ExportKind.MIX, PublishExportPolicy.shareKind(PublishTarget.MASTER, false, "not.whatsapp"))
    }

    @Test
    fun existingExplicitFormatWinsOverTargetAndStaleMime() {
        for ((path, expected) in mapOf(
            "exports/camera.MP4" to "video/mp4",
            "exports/master.wav" to "audio/wav",
            "exports/compact.m4a" to "audio/mp4",
            "exports/raw.aac" to "audio/aac",
            "exports/stems.zip" to "application/zip",
            "exports/invite.swaralab" to "application/zip",
        )) {
            assertEquals(expected, PublishExportPolicy.intendedMime(
                ui(PublishTarget.WHATSAPP).copy(exportedRelativePath = path, exportedMime = "audio/wav"),
            ))
        }
        assertEquals("application/octet-stream", PublishExportPolicy.mimeFor("unknown.bin"))
    }

    @Test
    fun everyExplicitKindPreservesClipWindowTargetAndStems() {
        val current = ui(PublishTarget.SHORTS).copy(clipStartSec = 42, clipDurationSec = 30)
        for (kind in ExportKind.entries) {
            val request = PublishExportPolicy.request(current, kind)
            assertEquals(kind, request.kind)
            assertEquals(PublishTarget.SHORTS, request.target)
            assertEquals(42_000L, request.clipStartMs)
            assertEquals(30_000L, request.clipDurationMs)
            assertEquals(current.stems, request.stems)
        }
    }

    @Test
    fun oversizedVideoAndWavGetNoticeNotAConversionRequest() {
        for (mime in listOf("video/mp4", "audio/wav", "audio/mp4")) {
            assertNull(PublishExportPolicy.sizeNotice(PublishExportPolicy.SHARE_MAX_BYTES, mime))
            val notice = PublishExportPolicy.sizeNotice(PublishExportPolicy.SHARE_MAX_BYTES + 1, mime)
            assertTrue(notice!!.contains("format and clip window are unchanged"))
        }
        assertNull(PublishExportPolicy.sizeNotice(Long.MAX_VALUE, "application/zip"))
    }

    private fun ui(target: PublishTarget) = PublishUi(
        title = "Take", target = target, tracks = emptyList(), chain = VocalChain(),
        syncOffsetMs = 0f, exportedRelativePath = null, exportedFileName = null,
        exportedMime = "audio/wav", status = null,
    )
}
