package com.swaralab.engine.render

import com.swaralab.domain.model.PublishTarget
import com.swaralab.domain.model.SessionDocument
import com.swaralab.domain.model.SessionKind
import com.swaralab.domain.port.ExportKind
import com.swaralab.domain.port.ExportRequest
import com.swaralab.domain.port.ExportResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CameraExportWindowTest {
    @Test
    fun cameraWindowsAreRejectedBeforeMixingOrWriting() = runBlocking {
        val root = Files.createTempDirectory("camera-window").toFile()
        try {
            val existing = File(root, "previous-camera.mp4").apply { writeText("existing full export") }
            val engine = WavMixRenderEngine(root)
            for ((start, duration) in listOf(1L to 0L, 0L to 1L, 1_000L to 30_000L, Long.MAX_VALUE to 0L)) {
                val progress = mutableListOf<Float>()
                val result = engine.export(
                    document(),
                    ExportRequest(PublishTarget.REELS, ExportKind.VIDEO, clipStartMs = start, clipDurationMs = duration),
                    onProgress = { progress += it },
                )
                assertTrue(result is ExportResult.Waiting)
                val message = (result as ExportResult.Waiting).message
                assertTrue(message.contains("Camera video clip trimming"))
                assertTrue(message.contains("lyric video"))
                assertTrue(message.contains("full camera video"))
                assertFalse(progress.contains(1f))
                assertEquals("existing full export", existing.readText())
                assertEquals(listOf(existing.name), root.listFiles().orEmpty().map { it.name })
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun fullCameraAndOtherClipExportsStillReachNormalRenderValidation() = runBlocking {
        val root = Files.createTempDirectory("camera-full").toFile()
        try {
            val requests = listOf(
                ExportRequest(PublishTarget.REELS, ExportKind.VIDEO),
                ExportRequest(PublishTarget.REELS, ExportKind.VIDEO, clipStartMs = -1, clipDurationMs = -1),
            ) + ExportKind.entries.filter { it != ExportKind.VIDEO }.map {
                ExportRequest(PublishTarget.REELS, it, clipStartMs = 1_000, clipDurationMs = 10_000)
            }
            val engine = WavMixRenderEngine(root)
            for (request in requests) {
                val result = engine.export(document(), request)
                assertTrue(result is ExportResult.Waiting)
                assertEquals(
                    "Record at least one vocal take on the Sing stage before mixing.",
                    (result as ExportResult.Waiting).message,
                )
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun document() = SessionDocument(
        id = "test", title = "Camera window", kind = SessionKind.VIDEO,
        createdAtEpochMs = 0, updatedAtEpochMs = 0,
    )
}
