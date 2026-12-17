package com.swaralab.session

import com.swaralab.domain.learn.GymProgress
import com.swaralab.domain.learn.GymProgressCodec
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap

/** Same JSON format as before; writes are flushed and atomically replace the file. */
class FileGymProgress internal constructor(
    private val file: File,
    private val replaceFile: (File, File) -> Unit,
) {
    constructor(file: File) : this(file, { source, destination ->
        // Do not fall back to a truncating/non-atomic write when a filesystem
        // cannot provide atomic replacement. Report that failure to the caller.
        Files.move(
            source.toPath(),
            destination.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
        Unit
    })

    private val codec = GymProgressCodec()
    private val lockPath = runCatching { file.canonicalPath }.getOrElse { file.absoluteFile.normalize().path }
    private val lock = locks.computeIfAbsent(lockPath) { Any() }

    /** Compatibility read for existing dashboard callers; the Gym uses [loadChecked]. */
    fun load(): GymProgress = runCatching { loadChecked() }.getOrDefault(GymProgress())

    fun loadChecked(): GymProgress = synchronized(lock) {
        if (Files.notExists(file.toPath())) {
            // A file in place of a parent directory is an error, not empty history.
            if (file.absoluteFile.parentFile?.let { it.exists() && !it.isDirectory } == true) {
                throw IOException("Gym progress directory is unavailable")
            }
            GymProgress()
        } else {
            if (!file.isFile) throw IOException("Gym progress path is not a file")
            codec.decodeChecked(file.readText())
        }
    }

    /** Returns only after successful replacement; never overwrites unreadable history. */
    fun update(transform: (GymProgress) -> GymProgress): GymProgress = synchronized(lock) {
        val next = transform(loadChecked())
        save(next)
        next
    }

    fun save(progress: GymProgress): Unit = synchronized(lock) {
        val parent = file.absoluteFile.parentFile ?: throw IOException("Missing gym progress directory")
        Files.createDirectories(parent.toPath())
        val bytes = codec.encode(progress).toByteArray(Charsets.UTF_8)
        val temporary = File.createTempFile("gym-progress-", ".pending", parent)
        try {
            FileOutputStream(temporary).use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            replaceFile(temporary, file.absoluteFile)
        } finally {
            // Cleanup must not turn a successfully committed write into an apparent failure.
            runCatching { Files.deleteIfExists(temporary.toPath()) }
        }
    }

    companion object {
        // Coordinate separate store instances in this app process, not just one route.
        private val locks = ConcurrentHashMap<String, Any>()
    }
}

data class GymProgressSaveState(
    val progress: GymProgress,
    val pendingWrites: Int,
    val failure: Exception?,
    val hasStore: Boolean,
) {
    val saved: Boolean get() = hasStore && pendingWrites == 0 && failure == null
}

/**
 * Ordered, retryable updates. The visible progress advances only after a successful
 * save. Failed updates remain at the head; successful ones are never replayed.
 * Pending work is in memory only, so callers must show failures before navigating away.
 */
class GymProgressSaveQueue(private val store: FileGymProgress?) {
    private val pending = ArrayDeque<(GymProgress) -> GymProgress>()
    private var progress = GymProgress()
    private var failure: Exception? = null

    init {
        flush()
    }

    @Synchronized
    fun snapshot(): GymProgressSaveState =
        GymProgressSaveState(progress, pending.size, failure, store != null)

    @Synchronized
    fun enqueue(update: (GymProgress) -> GymProgress): GymProgressSaveState {
        pending.addLast(update)
        return snapshot()
    }

    @Synchronized
    fun flush(): GymProgressSaveState {
        try {
            // Retry failed reads too. Legacy files with omitted/default fields remain valid.
            if (store != null) progress = store.loadChecked()
            while (pending.isNotEmpty()) {
                val update = pending.first()
                progress = store?.update(update) ?: update(progress)
                pending.removeFirst()
            }
            failure = null
        } catch (error: Exception) {
            failure = error
        }
        return snapshot()
    }
}
