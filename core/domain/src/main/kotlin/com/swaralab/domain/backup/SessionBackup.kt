package com.swaralab.domain.backup

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * All-data backup: zips every session under the projects directory (session.json,
 * takes, backing, exports) into a single SAF-chosen zip file, and restores it back.
 * Nothing leaves the phone except the zip the singer themselves saves.
 */
object SessionBackup {
    const val ROOT = "swaralab"
    const val MANIFEST = "$ROOT/backup.json"
    const val VERSION = 1

    data class BackupResult(val sessions: Int, val files: Int, val bytes: Long)
    data class RestoreResult(val sessions: Int, val files: Int, val skipped: Int)

    fun createZip(projectsDir: File, out: OutputStream): BackupResult {
        val sessionDirs = projectsDir.listFiles()
            .orEmpty()
            .filter { it.isDirectory && it.name.isNotBlank() }
            .sortedBy { it.name }
        var files = 0
        var bytes = 0L
        ZipOutputStream(out.buffered()).use { zip ->
            sessionDirs.forEach { session ->
                session.walkTopDown().filter { it.isFile }.sortedBy { it.path }.forEach { file ->
                    val relative = file.relativePathIn(session) ?: return@forEach
                    val entry = ZipEntry("$ROOT/${session.name}/$relative")
                    entry.time = file.lastModified().coerceAtLeast(0L)
                    zip.putNextEntry(entry)
                    file.inputStream().use { input -> input.copyTo(zip) }
                    zip.closeEntry()
                    files += 1
                    bytes += file.length()
                }
            }
            val manifest = """{"version":$VERSION,"sessions":${sessionDirs.size},"files":$files,"bytes":$bytes,"createdAtEpochMs":${System.currentTimeMillis()}}"""
            zip.putNextEntry(ZipEntry(MANIFEST))
            zip.write(manifest.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        return BackupResult(sessions = sessionDirs.size, files = files, bytes = bytes)
    }

    fun restoreZip(input: InputStream, projectsDir: File): RestoreResult {
        val sessionIds = HashSet<String>()
        var files = 0
        var skipped = 0
        if (!projectsDir.exists()) projectsDir.mkdirs()
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name
                if (name == MANIFEST) {
                    // Manifest documents the backup; it is not a session file.
                    continue
                }
                if (!name.startsWith("$ROOT/")) {
                    skipped += 1
                    continue
                }
                val parts = name.split('/')
                // Expect swaralab/<sessionId>/<relative...> with at least a file name.
                if (parts.size < 3 || !isSafeSegmentChain(parts)) {
                    skipped += 1
                    continue
                }
                val sessionId = parts[1]
                val relative = parts.drop(2).joinToString("/")
                if (relative.endsWith("/")) {
                    skipped += 1
                    continue
                }
                val target = File(projectsDir, "$sessionId/$relative")
                if (!target.canonicalPath.startsWith(projectsDir.canonicalPath + File.separator)) {
                    skipped += 1
                    continue
                }
                target.parentFile?.mkdirs()
                try {
                    target.outputStream().use { output -> zip.copyTo(output) }
                    files += 1
                    sessionIds += sessionId
                } catch (e: Exception) {
                    skipped += 1
                    target.delete()
                } finally {
                    zip.closeEntry()
                }
            }
        }
        return RestoreResult(sessions = sessionIds.size, files = files, skipped = skipped)
    }

    private fun isSafeSegmentChain(parts: List<String>): Boolean =
        parts.drop(1).none { it.isBlank() || it == "." || it == ".." || it.contains('\\') || it.contains(':') }

    private fun File.relativePathIn(root: File): String? {
        val rootPath = root.canonicalPath + File.separator
        val path = canonicalPath
        if (!path.startsWith(rootPath)) return null
        return path.removePrefix(rootPath).replace('\\', '/')
    }
}
