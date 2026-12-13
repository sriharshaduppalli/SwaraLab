package com.swaralab.domain.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SessionBackupTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun sessionWithTake(projectsDir: File, id: String, takeId: String, note: String) {
        val session = File(projectsDir, id)
        File(session, "media/takes").mkdirs()
        File(session, "session.json").writeText("""{"id":"$id","title":"$note"}""")
        File(session, "media/takes/$takeId.wav").writeBytes(note.toByteArray())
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
    }

    @Test
    fun restoreMergesIntoExistingSessionsWithoutDeleting() {
        val source = tmp.newFolder("source")
        sessionWithTake(source, "sessA", "take1", "new-take")
        val target = tmp.newFolder("target")
        sessionWithTake(target, "sessA", "take0", "old-take")
        sessionWithTake(target, "sessZ", "take9", "untouched")

        val zipBytes = ByteArrayOutputStream().also { SessionBackup.createZip(source, it) }.toByteArray()
        val result = SessionBackup.restoreZip(ByteArrayInputStream(zipBytes), target)

        assertEquals(1, result.sessions)
        assertEquals("new-take", File(target, "sessA/media/takes/take1.wav").readText())
        assertEquals("old-take kept", "old-take", File(target, "sessA/media/takes/take0.wav").readText())
        assertEquals("untouched", File(target, "sessZ/media/takes/take9.wav").readText())
    }

    @Test
    fun unsafeEntryNamesAreSkipped() {
        val evil = ByteArrayOutputStream()
        ZipOutputStream(evil).use { zip ->
            zip.putNextEntry(ZipEntry("swaralab/../evil.txt"))
            zip.write("bad".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("../outside.txt"))
            zip.write("bad".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("swaralab/ok/session.json"))
            zip.write("""{"id":"ok"}""".toByteArray())
            zip.closeEntry()
        }
        val target = tmp.newFolder("target")

        val result = SessionBackup.restoreZip(ByteArrayInputStream(evil.toByteArray()), target)

        assertEquals(1, result.sessions)
        assertEquals(1, result.files)
        assertEquals(2, result.skipped)
        assertTrue(File(target, "ok/session.json").exists())
        val parent = target.parentFile ?: return
        assertFalse(File(parent, "evil.txt").exists())
        assertFalse(File(parent, "outside.txt").exists())
    }

    @Test
    fun manifestIsIncludedInEveryBackup() {
        val source = tmp.newFolder("source")
        sessionWithTake(source, "sessA", "take1", "x")
        val zipBytes = ByteArrayOutputStream().also { SessionBackup.createZip(source, it) }.toByteArray()
        assertTrue("backup must carry a manifest", zipContains(ByteArrayInputStream(zipBytes), SessionBackup.MANIFEST))
    }

    private fun zipContains(input: ByteArrayInputStream, entryName: String): Boolean {
        val zip = java.util.zip.ZipInputStream(input)
        while (true) {
            val entry = zip.nextEntry ?: return false
            if (entry.name == entryName) {
                zip.close()
                return true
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
    }
}
