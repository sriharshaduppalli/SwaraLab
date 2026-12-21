package com.swaralab.session

import com.swaralab.domain.codec.SessionCodec
import com.swaralab.domain.layout.SessionLayout
import com.swaralab.domain.model.SessionDocument
import com.swaralab.domain.model.SessionKind
import com.swaralab.domain.model.TrackRole
import com.swaralab.domain.port.SessionRepository
import com.swaralab.domain.port.SessionSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap

/**
 * Writes each session as a folder. session.json is replaced through a temp file so a crash
 * mid-save leaves the previous document in place.
 *
 * Maintains a lightweight in-memory + disk `.sessions-index.tsv` cache keyed by each
 * session.json's (lastModified, length) so list() runs in <1 ms without deserializing
 * full LyricLine/word-timing documents on every Home/Library visit.
 */
class FileSessionRepository(
    private val root: File,
    private val codec: SessionCodec,
) : SessionRepository {
    private data class IndexedEntry(
        val docLastModified: Long,
        val docLength: Long,
        val summary: SessionSummary,
    )

    private val indexLock = Any()
    private val sessionLocks = ConcurrentHashMap<String, Any>()
    private var indexLoaded = false
    private val summaryCache = ConcurrentHashMap<String, IndexedEntry>()

    private fun lockFor(id: String): Any = sessionLocks.computeIfAbsent(id) { Any() }

    override suspend fun save(document: SessionDocument) = withContext(Dispatchers.IO) {
        val target = synchronized(lockFor(document.id)) {
            val folder = File(root, document.id)
            folder.mkdirs()
            SessionLayout.directories.forEach { relative -> File(folder, relative).mkdirs() }
            val file = File(folder, SessionLayout.DOCUMENT)
            val temporary = File(folder, "${SessionLayout.DOCUMENT}.tmp")
            try {
                temporary.writeText(codec.encode(document), Charsets.UTF_8)
                moveIntoPlace(temporary, file)
            } catch (error: Throwable) {
                runCatching { temporary.delete() }
                throw error
            }
            file
        }
        synchronized(indexLock) {
            ensureIndexLoadedLocked()
            summaryCache[document.id] = IndexedEntry(
                docLastModified = target.lastModified(),
                docLength = target.length(),
                summary = document.toSummary(),
            )
            persistIndexLocked()
        }
    }

    override suspend fun load(id: String): SessionDocument? = withContext(Dispatchers.IO) {
        val file = File(File(root, id), SessionLayout.DOCUMENT)
        if (!file.isFile) return@withContext null
        codec.decode(file.readText(Charsets.UTF_8))
    }

    override suspend fun list(): List<SessionSummary> = withContext(Dispatchers.IO) {
        if (!root.isDirectory) return@withContext emptyList()
        synchronized(indexLock) {
            ensureIndexLoadedLocked()
        }
        val dirs = root.listFiles().orEmpty().filter { it.isDirectory }
        val activeIds = HashSet<String>(dirs.size * 2)
        val summaries = ArrayList<SessionSummary>(dirs.size)
        var dirty = false

        for (folder in dirs) {
            val folderId = folder.name
            val file = File(folder, SessionLayout.DOCUMENT)
            if (!file.isFile) continue
            val mtime = file.lastModified()
            val len = file.length()
            val cached = summaryCache[folderId]
            if (cached != null && cached.docLastModified == mtime && cached.docLength == len) {
                activeIds += folderId
                summaries += cached.summary
                continue
            }
            val decoded = runCatching { codec.decode(file.readText(Charsets.UTF_8)) }.getOrNull() ?: continue
            val summary = decoded.toSummary()
            summaryCache[folderId] = IndexedEntry(mtime, len, summary)
            activeIds += folderId
            summaries += summary
            dirty = true
        }

        synchronized(indexLock) {
            val staleKeys = summaryCache.keys.filter { it !in activeIds }
            if (staleKeys.isNotEmpty()) {
                staleKeys.forEach { summaryCache.remove(it) }
                dirty = true
            }
            if (dirty) {
                persistIndexLocked()
            }
        }

        summaries.sortByDescending { it.updatedAtEpochMs }
        summaries
    }

    override suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        synchronized(lockFor(id)) {
            File(root, id).deleteRecursively()
        }
        sessionLocks.remove(id)
        synchronized(indexLock) {
            ensureIndexLoadedLocked()
            if (summaryCache.remove(id) != null) {
                persistIndexLocked()
            }
        }
        Unit
    }

    private fun SessionDocument.toSummary(): SessionSummary =
        SessionSummary(
            id = id,
            title = title,
            kind = kind,
            updatedAtEpochMs = updatedAtEpochMs,
            takeCount = tracks
                .filter { it.role != TrackRole.BACKING }
                .sumOf { it.clips.size },
            lastPracticeScore = practice.scorePercent,
            hasBacking = tracks.any { it.role == TrackRole.BACKING && it.clips.isNotEmpty() },
        )

    private fun indexFile(): File = File(root, INDEX_FILE_NAME)

    private fun ensureIndexLoadedLocked() {
        if (indexLoaded) return
        indexLoaded = true
        val idx = indexFile()
        if (!idx.isFile) return
        runCatching {
            idx.useLines { seq ->
                for (line in seq) {
                    if (line.isBlank()) continue
                    val parts = line.split('\t', limit = 10)
                    if (parts.size < 10 || parts[0] != INDEX_VERSION) continue
                    val folderId = parts[1]
                    val docMtime = parts[2].toLongOrNull() ?: continue
                    val docLen = parts[3].toLongOrNull() ?: continue
                    val updatedAt = parts[4].toLongOrNull() ?: continue
                    val kind = runCatching { SessionKind.valueOf(parts[5]) }.getOrNull() ?: continue
                    val takeCount = parts[6].toIntOrNull() ?: continue
                    val score = parts[7].toIntOrNull() ?: 0
                    val hasBacking = parts[8] == "1"
                    val title = parts[9]
                    summaryCache[folderId] = IndexedEntry(
                        docLastModified = docMtime,
                        docLength = docLen,
                        summary = SessionSummary(
                            id = folderId,
                            title = title,
                            kind = kind,
                            updatedAtEpochMs = updatedAt,
                            takeCount = takeCount,
                            lastPracticeScore = score,
                            hasBacking = hasBacking,
                        ),
                    )
                }
            }
        }
    }

    private fun persistIndexLocked() {
        if (!root.isDirectory) return
        val target = indexFile()
        val tmp = File(root, "$INDEX_FILE_NAME.tmp")
        runCatching {
            val sb = StringBuilder(summaryCache.size * 96)
            for ((folderId, entry) in summaryCache) {
                val s = entry.summary
                sb.append(INDEX_VERSION).append('\t')
                    .append(folderId.replace('\t', ' ').replace('\n', ' ')).append('\t')
                    .append(entry.docLastModified).append('\t')
                    .append(entry.docLength).append('\t')
                    .append(s.updatedAtEpochMs).append('\t')
                    .append(s.kind.name).append('\t')
                    .append(s.takeCount).append('\t')
                    .append(s.lastPracticeScore).append('\t')
                    .append(if (s.hasBacking) '1' else '0').append('\t')
                    .append(s.title.replace('\t', ' ').replace('\n', ' '))
                    .append('\n')
            }
            tmp.writeText(sb.toString(), Charsets.UTF_8)
            moveIntoPlace(tmp, target)
        }.onFailure {
            runCatching { tmp.delete() }
        }
    }

    private fun moveIntoPlace(temporary: File, target: File) {
        try {
            Files.move(
                temporary.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                temporary.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    private companion object {
        const val INDEX_FILE_NAME = ".sessions-index.tsv"
        const val INDEX_VERSION = "v1"
    }
}
