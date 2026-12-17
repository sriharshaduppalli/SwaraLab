package com.swaralab.domain.backup

import com.swaralab.domain.codec.SessionCodec
import com.swaralab.domain.model.SessionDocument
import com.swaralab.domain.model.SessionKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class SessionBackupTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun sessionWithTake(projectsDir: File, id: String, takeId: String, note: String) {
        val session = File(projectsDir, id)
        File(session, "media/takes").mkdirs()
        File(session, "session.json").writeText(document(id, note))
        File(session, "media/takes/$takeId.wav").writeBytes(note.toByteArray())
    }

    private fun document(id: String, title: String = id): String = SessionCodec().encode(
        SessionDocument(
            id = id,
            title = title,
            kind = SessionKind.SONG,
            createdAtEpochMs = 1,
            updatedAtEpochMs = 2,
        ),
    )

    private fun backup(source: File): ByteArray =
        ByteArrayOutputStream().also { SessionBackup.createZip(source, it) }.toByteArray()

    private fun archive(
        files: Map<String, String>,
        version: Int = SessionBackup.VERSION,
        includeManifest: Boolean = true,
        manifestOverride: String? = null,
        stored: Boolean = false,
    ): ByteArray = ByteArrayOutputStream().also { output ->
        ZipOutputStream(output).use { zip ->
            val entries = files.toMutableMap()
            if (includeManifest) {
                val sessions = files.keys.map { it.split('/').getOrNull(1) }.distinct().size
                val bytes = files.values.sumOf { it.toByteArray().size.toLong() }
                entries[SessionBackup.MANIFEST] = manifestOverride ?:
                    """{"version":$version,"sessions":$sessions,"files":${files.size},"bytes":$bytes,"createdAtEpochMs":1}"""
            }
            entries.forEach { (name, value) ->
                val data = value.toByteArray()
                val entry = ZipEntry(name)
                if (stored) {
                    entry.method = ZipEntry.STORED
                    entry.size = data.size.toLong()
                    entry.crc = CRC32().also { it.update(data) }.value
                }
                zip.putNextEntry(entry)
                zip.write(data)
                zip.closeEntry()
            }
        }
    }.toByteArray()

    private fun expectFailure(block: () -> Unit): IOException {
        val error = runCatching(block).exceptionOrNull()
        assertTrue("Expected IOException, got $error", error is IOException)
        return error as IOException
    }

    private fun assertStagingCleaned() {
        assertFalse(
            "Restore staging must not leak on success or failure",
            tmp.root.listFiles()!!.any { it.name.startsWith(".swaralab-restore-") },
        )
    }

    private fun assertRejected(bytes: ByteArray) {
        val target = tmp.newFolder()
        sessionWithTake(target, "existing", "original", "keep")
        val before = File(target, "existing/session.json").readText()
        expectFailure { SessionBackup.restoreZip(bytes.inputStream(), target) }
        assertEquals(listOf("existing"), target.listFiles()!!.map { it.name })
        assertEquals(before, File(target, "existing/session.json").readText())
        assertEquals("keep", File(target, "existing/media/takes/original.wav").readText())
        assertStagingCleaned()
    }

    @Test
    fun zipRoundTripRestoresEverySessionFile() {
        val source = tmp.newFolder("source")
        sessionWithTake(source, "sessA", "take1", "hello-A")
        sessionWithTake(source, "sessB", "take2", "hello-B")
        File(source, "sessA/exports/mix.m4a").parentFile.mkdirs()
        File(source, "sessA/exports/mix.m4a").writeBytes(byteArrayOf(1, 2, 3, 4))

        val zipBytes = ByteArrayOutputStream().also { SessionBackup.createZip(source, it) }.toByteArray()
        val target = tmp.newFolder("target")

        val result = SessionBackup.restoreZip(ByteArrayInputStream(zipBytes), target)

        assertEquals(2, result.sessions)
        assertEquals(5, result.files) // 3 files in sessA + 2 in sessB
        assertEquals(0, result.skipped)
        assertEquals("hello-A", File(target, "sessA/media/takes/take1.wav").readText())
        assertEquals("hello-B", File(target, "sessB/media/takes/take2.wav").readText())
        assertTrue(File(target, "sessA/exports/mix.m4a").length() == 4L)
        assertTrue(File(target, "sessA/session.json").exists())
        assertEquals("hello-A", SessionCodec().decode(File(target, "sessA/session.json").readText()).title)
        assertStagingCleaned()
    }

    @Test
    fun restoreSkipsWholeConflictingSessionsAndRetryIsIdempotent() {
        val source = tmp.newFolder("source")
        sessionWithTake(source, "sessA", "take1", "new-take")
        sessionWithTake(source, "sessB", "take2", "new-song")
        val target = tmp.newFolder("target")
        sessionWithTake(target, "sessA", "take0", "old-take")
        sessionWithTake(target, "sessZ", "take9", "untouched")
        val originalDocument = File(target, "sessA/session.json").readText()

        val zipBytes = ByteArrayOutputStream().also { SessionBackup.createZip(source, it) }.toByteArray()
        val result = SessionBackup.restoreZip(ByteArrayInputStream(zipBytes), target)

        assertEquals(1, result.sessions)
        assertEquals(2, result.files)
        assertEquals(1, result.skipped)
        assertFalse(File(target, "sessA/media/takes/take1.wav").exists())
        assertEquals(originalDocument, File(target, "sessA/session.json").readText())
        assertEquals("old-take kept", "old-take", File(target, "sessA/media/takes/take0.wav").readText())
        assertEquals("untouched", File(target, "sessZ/media/takes/take9.wav").readText())
        assertEquals("new-song", File(target, "sessB/media/takes/take2.wav").readText())
        val retry = SessionBackup.restoreZip(zipBytes.inputStream(), target)
        assertEquals(SessionBackup.RestoreResult(0, 0, 2), retry)
        assertStagingCleaned()
    }

    @Test
    fun unsafeEntriesRejectTheEntireArchiveBeforePublishing() {
        listOf(
            "swaralab/../evil.txt",
            "../outside.txt",
            "/swaralab/evil/file",
            "swaralab/ok/../../evil.txt",
            "swaralab/ok/media\\evil.txt",
            "swaralab/C:/evil.txt",
            "swaralab//evil.txt",
            "unrelated/ok/file.txt",
        ).forEach { path ->
            assertRejected(archive(linkedMapOf("swaralab/ok/session.json" to document("ok"), path to "bad")))
        }
        assertFalse(File(tmp.root, "evil.txt").exists())
        assertFalse(File(tmp.root, "outside.txt").exists())
    }

    @Test
    fun manifestIsIncludedInEveryBackup() {
        val source = tmp.newFolder("source")
        sessionWithTake(source, "sessA", "take1", "x")
        val zipBytes = ByteArrayOutputStream().also { SessionBackup.createZip(source, it) }.toByteArray()
        assertTrue("backup must carry a manifest", zipContains(ByteArrayInputStream(zipBytes), SessionBackup.MANIFEST))
    }

    private fun zipContains(input: ByteArrayInputStream, entryName: String): Boolean {
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: return false
                if (entry.name == entryName) return true
            }
        }
    }

    @Test
    fun emptyProjectsDirStillProducesAValidZip() {
        val source = tmp.newFolder("source")
        val zipBytes = ByteArrayOutputStream().also { SessionBackup.createZip(source, it) }.toByteArray()
        val target = tmp.newFolder("target")
        val result = SessionBackup.restoreZip(ByteArrayInputStream(zipBytes), target)
        assertEquals(0, result.sessions)
        assertEquals(0, result.files)
        assertEquals(0, result.skipped)
        assertTrue(zipContains(ByteArrayInputStream(zipBytes), SessionBackup.MANIFEST))
        assertStagingCleaned()
    }

    @Test
    fun olderDocumentsWithOmittedOptionalFieldsAndValidTakeIndexStillRestore() {
        val source = tmp.newFolder("source")
        sessionWithTake(source, "ok", "take", "original")
        File(source, "ok/session.json").writeText(
            """{"id":"ok","title":"Older song","kind":"SONG","createdAtEpochMs":1,"updatedAtEpochMs":2,"futureField":true}""",
        )
        File(source, "ok/media/takes/index.json").writeText(
            """{"recordings":[{"id":"take","dryWavRelativePath":"media/takes/take.wav","durationMs":100,"createdAt":1}]}""",
        )
        val target = File(tmp.root, "new-target")
        val result = SessionBackup.restoreZip(backup(source).inputStream(), target)
        assertEquals(SessionBackup.RestoreResult(1, 3, 0), result)
        assertEquals("Older song", SessionCodec().decode(File(target, "ok/session.json").readText()).title)
        assertTrue(File(target, "ok/media/takes/index.json").exists())
        assertStagingCleaned()
    }

    @Test
    fun missingMalformedUnsupportedAndIncorrectManifestsAreRejected() {
        val files = mapOf("swaralab/ok/session.json" to document("ok"))
        assertRejected(archive(files, includeManifest = false))
        assertRejected(archive(files, version = 0))
        assertRejected(archive(files, version = 2))
        assertRejected(archive(files, manifestOverride = "{broken"))
        assertRejected(archive(files, manifestOverride = """{"version":1}"""))
        assertRejected(archive(files, manifestOverride =
            """{"version":1,"sessions":1,"files":1,"bytes":0,"createdAtEpochMs":1}"""))
    }

    @Test
    fun invalidDocumentsAndSessionIdentityMismatchAreRejected() {
        listOf(
            "{broken",
            """{"id":"ok","title":"missing required fields"}""",
            document("different-id"),
            document("ok").replace("\"version\": 1", "\"version\": 999"),
            document("ok").replace("\"version\": 1", "\"version\": 0"),
        ).forEach { invalid ->
            assertRejected(archive(mapOf("swaralab/ok/session.json" to invalid)))
        }
        val wrongFormat = SessionCodec().encode(
            SessionCodec().decode(document("ok")).copy(format = "unknown"),
        )
        assertRejected(archive(mapOf("swaralab/ok/session.json" to wrongFormat)))
        assertRejected(archive(mapOf("swaralab/ok/media/take.wav" to "no document")))
    }

    @Test
    fun corruptTakeIndexAndUnsafeDocumentMediaPathsAreRejected() {
        assertRejected(archive(mapOf(
            "swaralab/ok/session.json" to document("ok"),
            "swaralab/ok/media/takes/index.json" to "{broken",
        )))
        val unsafeDocument = SessionCodec().encode(
            SessionCodec().decode(document("ok")).copy(
                songwriter = com.swaralab.domain.model.SongwriterNotes(memoRelativePath = "../outside.wav"),
            ),
        )
        assertRejected(archive(mapOf("swaralab/ok/session.json" to unsafeDocument)))
    }

    @Test
    fun truncatedArchiveAndNonZipInputAreRejectedBeforePublishing() {
        val bytes = archive(mapOf("swaralab/ok/session.json" to document("ok")))
        assertRejected(bytes.copyOf(bytes.size - 1))
        assertRejected(bytes.copyOf(bytes.size - 22)) // All local entries, no end-of-central-directory.
        assertRejected(bytes.copyOf(bytes.size / 2))
        assertRejected("not a zip".toByteArray())
        assertRejected(byteArrayOf())
    }

    @Test
    fun checksumMismatchRejectsOtherwiseReadableArchive() {
        val payload = "UNIQUE_MEDIA_PAYLOAD"
        val bytes = archive(
            linkedMapOf(
                "swaralab/ok/session.json" to document("ok"),
                "swaralab/ok/media/take.wav" to payload,
            ),
            stored = true,
        )
        val data = payload.toByteArray()
        val offset = (0..bytes.size - data.size).first { start ->
            data.indices.all { bytes[start + it] == data[it] }
        }
        bytes[offset] = (bytes[offset].toInt() xor 1).toByte()
        assertRejected(bytes)
    }

    @Test
    fun duplicateEntryNamesAreRejected() {
        val bytes = archive(linkedMapOf(
            "swaralab/ok/session.json" to document("ok"),
            "swaralab/ok/sessioX.json" to document("ok"),
        ), stored = true)
        // ZipOutputStream refuses duplicates, so rename both local and central entry names.
        val from = "sessioX.json".toByteArray()
        val to = "session.json".toByteArray()
        for (start in 0..bytes.size - from.size) {
            if (from.indices.all { bytes[start + it] == from[it] }) {
                to.copyInto(bytes, start)
            }
        }
        assertRejected(bytes)
    }

    @Test
    fun inputFailureCleansStagingAndLeavesExistingSessionsUntouched() {
        val target = tmp.newFolder("target")
        sessionWithTake(target, "existing", "take0", "original")
        val input = object : InputStream() {
            override fun read(): Int = throw IOException("simulated read failure")
        }
        val error = expectFailure { SessionBackup.restoreZip(input, target) }
        assertTrue(error.message!!.contains("simulated read failure"))
        assertEquals("original", File(target, "existing/media/takes/take0.wav").readText())
        assertEquals(1, target.listFiles()!!.size)
        assertStagingCleaned()
    }

    @Test
    fun inputCloseFailureIsReportedBeforePublishing() {
        val bytes = archive(mapOf("swaralab/ok/session.json" to document("ok")))
        val input = object : ByteArrayInputStream(bytes) {
            override fun close() = throw IOException("simulated close failure")
        }
        val target = tmp.newFolder("target")
        val error = expectFailure { SessionBackup.restoreZip(input, target) }
        assertTrue(error.message!!.contains("simulated close failure"))
        assertTrue(target.listFiles()!!.isEmpty())
        assertStagingCleaned()
    }

    @Test
    fun publishFailureReportsPartialProgressAndRetryKeepsCompletedSessions() {
        val source = tmp.newFolder("source")
        sessionWithTake(source, "first", "take1", "first")
        sessionWithTake(source, "second", "take2", "second")
        val bytes = backup(source)
        val target = tmp.newFolder("target")
        var attempts = 0
        val error = expectFailure {
            SessionBackup.restoreZip(bytes.inputStream(), target) { staged, destination ->
                attempts += 1
                if (attempts == 2) throw IOException("simulated publish failure")
                Files.move(staged.toPath(), destination.toPath())
            }
        }
        assertTrue(error.message!!.contains("after adding 1 songs"))
        assertEquals("first", File(target, "first/media/takes/take1.wav").readText())
        assertFalse(File(target, "second").exists())
        assertStagingCleaned()
        val result = SessionBackup.restoreZip(bytes.inputStream(), target)
        assertEquals(SessionBackup.RestoreResult(1, 2, 1), result)
        assertEquals("second", File(target, "second/media/takes/take2.wav").readText())
        assertStagingCleaned()
    }

    @Test
    fun existingFileAtSessionIdIsAlsoPreserved() {
        val target = tmp.newFolder("target")
        File(target, "ok").writeText("keep me")
        val bytes = archive(mapOf("swaralab/ok/session.json" to document("ok")))
        assertEquals(SessionBackup.RestoreResult(0, 0, 1), SessionBackup.restoreZip(bytes.inputStream(), target))
        assertEquals("keep me", File(target, "ok").readText())
        assertStagingCleaned()
    }

    @Test
    fun corruptCollidingSessionIsNotReportedAsSuccessfulSkip() {
        val target = tmp.newFolder("target")
        sessionWithTake(target, "ok", "take", "original")
        val bytes = archive(mapOf("swaralab/ok/session.json" to "{broken"))
        expectFailure { SessionBackup.restoreZip(bytes.inputStream(), target) }
        assertEquals("original", File(target, "ok/media/takes/take.wav").readText())
        assertStagingCleaned()
    }

    @Test
    fun outputFailureIsNotReportedAsSuccessfulBackup() {
        val source = tmp.newFolder("source")
        sessionWithTake(source, "ok", "take", "original")
        val out = object : OutputStream() {
            override fun write(value: Int) = throw IOException("simulated write failure")
        }
        val error = expectFailure { SessionBackup.createZip(source, out) }
        assertTrue(error.message!!.contains("simulated write failure"))
        assertEquals("original", File(source, "ok/media/takes/take.wav").readText())
    }

    @Test
    fun unusableProjectsLocationIsAnError() {
        val target = tmp.newFile("target-file")
        target.writeText("keep")
        val bytes = archive(mapOf("swaralab/ok/session.json" to document("ok")))
        expectFailure { SessionBackup.restoreZip(bytes.inputStream(), target) }
        assertEquals("keep", target.readText())
        expectFailure { SessionBackup.createZip(target, ByteArrayOutputStream()) }
        assertStagingCleaned()
    }
}
