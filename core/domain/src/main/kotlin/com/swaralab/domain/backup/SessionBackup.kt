package com.swaralab.domain.backup

import com.swaralab.domain.codec.SessionCodec
import com.swaralab.domain.layout.SessionLayout
import com.swaralab.domain.model.TakeIndex
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * All-data backup. Restore validates the entire archive in a sibling staging directory
 * before publishing complete sessions. Existing session IDs are never modified.
 */
object SessionBackup {
    const val ROOT = "swaralab"
    const val MANIFEST = "$ROOT/backup.json"
    const val VERSION = 1

    data class BackupResult(val sessions: Int, val files: Int, val bytes: Long)
    /** [skipped] counts whole sessions whose IDs already exist, not individual files. */
    data class RestoreResult(val sessions: Int, val files: Int, val skipped: Int)

    @Serializable
    private data class Manifest(
        val version: Int,
        val sessions: Int,
        val files: Int,
        val bytes: Long,
        val createdAtEpochMs: Long,
    )

    private val json = Json { ignoreUnknownKeys = true }

    fun createZip(projectsDir: File, out: OutputStream): BackupResult {
        val sessionDirs = if (!projectsDir.exists()) emptyList() else children(projectsDir)
            .filter { it.isDirectory }
            .sortedBy { it.name }
        sessionDirs.forEach { session ->
            requireSafePath(session.name)
            checkContained(session, projectsDir)
            validateSession(session)
        }
        var files = 0
        var bytes = 0L
        ZipOutputStream(out.buffered()).use { zip ->
            sessionDirs.forEach { session ->
                session.walkTopDown()
                    .onEnter { checkContained(it, projectsDir); true }
                    .onFail { _, error -> throw error }
                    .filter { it.isFile }
                    .sortedBy { it.path }
                    .forEach { file ->
                        checkContained(file, session)
                        val relative = file.relativeTo(session).invariantSeparatorsPath
                        requireSafePath(relative)
                        val entry = ZipEntry("$ROOT/${session.name}/$relative")
                        entry.time = file.lastModified().coerceAtLeast(0L)
                        zip.putNextEntry(entry)
                        bytes += file.inputStream().use { input -> input.copyTo(zip) }
                        zip.closeEntry()
                        files += 1
                    }
            }
            val manifest = Manifest(VERSION, sessionDirs.size, files, bytes, System.currentTimeMillis())
            zip.putNextEntry(ZipEntry(MANIFEST))
            zip.write(json.encodeToString(Manifest.serializer(), manifest).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        return BackupResult(sessions = sessionDirs.size, files = files, bytes = bytes)
    }

    fun restoreZip(input: InputStream, projectsDir: File): RestoreResult =
        restoreZip(input, projectsDir) { source, target ->
            // Omit REPLACE_EXISTING and ATOMIC_MOVE (the latter may overwrite an
            // existing destination on some providers).
            Files.move(source.toPath(), target.toPath())
        }

    /** Publication seam for exercising IO failures after complete archive validation. */
    internal fun restoreZip(
        input: InputStream,
        projectsDir: File,
        publishSession: (File, File) -> Unit,
    ): RestoreResult {
        val destination = projectsDir.absoluteFile
        val parent = destination.parentFile ?: throw IOException("The projects directory has no parent.")
        mkdirs(parent)
        if (destination.exists() && !destination.isDirectory) {
            throw IOException("The projects location is not a directory.")
        }
        // A sibling keeps staging out of session listings and on the same filesystem for rename.
        val staging = Files.createTempDirectory(parent.toPath(), ".swaralab-restore-").toFile()
        var failure: Throwable? = null
        var restored = 0
        try {
            val archive = File(staging, "backup.zip")
            input.use { source -> archive.outputStream().use { source.copyTo(it) } }
            val extracted = File(staging, "sessions")
            mkdirs(extracted)
            val counts = linkedMapOf<String, Int>()
            var files = 0
            var bytes = 0L
            // ZipFile requires a complete central directory, unlike ZipInputStream which can
            // accept a truncated archive after its last local entry.
            ZipFile(archive).use { zip ->
                val names = HashSet<String>()
                val targets = HashSet<String>()
                var manifest: Manifest? = null
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val name = entry.name
                    val path = if (entry.isDirectory) name.removeSuffix("/") else name
                    requireSafePath(path)
                    if (!names.add(path)) throw IOException("Duplicate backup entry: $name")
                    if (name == MANIFEST) {
                        val output = java.io.ByteArrayOutputStream()
                        copyVerified(zip, entry, output, maxBytes = 64 * 1024L)
                        manifest = json.decodeFromString(Manifest.serializer(), output.toString("UTF-8"))
                        continue
                    }
                    val parts = path.split('/')
                    if (parts.first() != ROOT || (!entry.isDirectory && parts.size < 3)) {
                        throw IOException("Unexpected backup entry: $name")
                    }
                    if (entry.isDirectory && (entry.size != 0L || entry.crc != 0L)) {
                        throw IOException("Invalid directory entry: $name")
                    }
                    if (parts.size == 1) continue // Optional root directory entry.
                    val relative = parts.drop(1).joinToString("/")
                    val target = File(extracted, relative)
                    checkContained(target, extracted)
                    if (!targets.add(target.canonicalPath)) {
                        throw IOException("Conflicting backup entry: $name")
                    }
                    if (entry.isDirectory) {
                        mkdirs(target)
                    } else {
                        if (target.exists()) throw IOException("Conflicting backup entry: $name")
                        mkdirs(target.parentFile!!)
                        bytes += target.outputStream().use { copyVerified(zip, entry, it) }
                        files += 1
                        counts[parts[1]] = (counts[parts[1]] ?: 0) + 1
                    }
                }
                val metadata = manifest ?: throw IOException("The backup manifest is missing.")
                if (metadata.version != VERSION) {
                    throw IOException("Unsupported backup version ${metadata.version}; expected $VERSION.")
                }
                if (metadata.sessions != counts.size || metadata.files != files || metadata.bytes != bytes ||
                    metadata.createdAtEpochMs < 0
                ) {
                    throw IOException("The backup manifest does not match its contents.")
                }
            }
            // Validate even colliding sessions: a broken archive must not be reported as a
            // successful no-op. No destination files have been touched at this point.
            children(extracted).forEach { validateSession(it) }
            mkdirs(destination)
            var publishedFiles = 0
            var skipped = 0
            counts.forEach { (id, count) ->
                val target = File(destination, id)
                if (Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    skipped += 1
                } else {
                    try {
                        publishSession(File(extracted, id), target)
                        restored += 1
                        publishedFiles += count
                    } catch (_: FileAlreadyExistsException) {
                        skipped += 1
                    }
                }
            }
            return RestoreResult(restored, publishedFiles, skipped)
        } catch (error: Exception) {
            val wrapped = IOException(
                "Restore failed after adding $restored songs; existing songs were kept. " +
                    "Retrying safely skips songs already present. ${error.message ?: "Could not read the backup."}",
                error,
            )
            failure = wrapped
            throw wrapped
        } finally {
            if (!staging.deleteRecursively()) {
                val cleanup = IOException("Could not remove temporary restore files: ${staging.name}")
                if (failure != null) failure.addSuppressed(cleanup) else throw cleanup
            }
        }
    }

    private fun copyVerified(
        zip: ZipFile,
        entry: ZipEntry,
        output: OutputStream,
        maxBytes: Long = Long.MAX_VALUE,
    ): Long {
        val crc = CRC32()
        var size = 0L
        zip.getInputStream(entry).use { source ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = source.read(buffer)
                if (read < 0) break
                size += read
                if (size > maxBytes || size > entry.size) throw IOException("Invalid entry size: ${entry.name}")
                crc.update(buffer, 0, read)
                output.write(buffer, 0, read)
            }
        }
        if (size != entry.size || crc.value != entry.crc) {
            throw IOException("Corrupt backup entry: ${entry.name}")
        }
        return size
    }

    private fun validateSession(session: File) {
        val documentFile = File(session, SessionLayout.DOCUMENT)
        checkContained(documentFile, session)
        val document = SessionCodec().decode(documentFile.readText())
        if (document.id != session.name || document.version < 1) {
            throw IOException("Invalid session identity or version: ${session.name}")
        }
        val paths = document.tracks.flatMap { track ->
            track.clips.flatMap { listOfNotNull(it.sourceRelativePath, it.videoRelativePath) }
        } + listOfNotNull(document.songwriter.memoRelativePath, document.songwriter.midiRelativePath)
        paths.forEach { requireSafePath(it) }
        val indexFile = File(session, SessionLayout.TAKE_INDEX)
        if (indexFile.exists()) {
            checkContained(indexFile, session)
            // TakeIndexCodec intentionally falls back to empty on errors for the live UI.
            // At the backup trust boundary, decode its serializer strictly instead.
            val index = json.decodeFromString(TakeIndex.serializer(), indexFile.readText())
            index.tracks.forEach { requireSafePath(it.localRelativePath) }
            index.recordings.forEach {
                requireSafePath(it.dryWavRelativePath)
                it.aacRelativePath?.let(::requireSafePath)
            }
        }
    }

    private fun requireSafePath(path: String) {
        if (!SessionLayout.isSafeRelative(path) || '\\' in path ||
            path.any { it.code < 32 } || path.split('/').any { it.endsWith('.') || it.endsWith(' ') }
        ) {
            throw IOException("Unsafe backup path: $path")
        }
    }

    private fun checkContained(file: File, root: File) {
        if (Files.isSymbolicLink(file.toPath()) ||
            !file.canonicalPath.startsWith(root.canonicalPath + File.separator)
        ) {
            throw IOException("Backup path escapes its folder: ${file.name}")
        }
    }

    private fun children(directory: File): List<File> =
        directory.listFiles()?.toList() ?: throw IOException("Could not list ${directory.name}.")

    private fun mkdirs(directory: File) {
        if (!directory.isDirectory && !directory.mkdirs()) {
            throw IOException("Could not create directory ${directory.name}.")
        }
    }
}
