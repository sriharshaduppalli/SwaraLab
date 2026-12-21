package com.swaralab.session

import com.swaralab.domain.port.Analytics
import java.io.File
import java.util.concurrent.Executors

/**
 * Appends events to an in-memory bounded ring and flushes asynchronously to a local file.
 * Nothing is uploaded, and UI / startup callers never block on disk I/O or full-file readLines().
 */
class FileAnalytics(private val file: File, private val maxLines: Int = 200) : Analytics {
    private val lock = Any()
    private var seeded = false
    private var appendsSinceCompact = 0
    private val ring = ArrayDeque<String>(maxLines + 8)

    override fun log(name: String, params: Map<String, String>) {
        if (name.isBlank()) return
        val safeName = sanitizeName(name)
        val line = buildString(96) {
            append(System.currentTimeMillis())
            append('\t')
            append(safeName)
            params.forEach { (key, value) ->
                append('\t')
                append(key.replace('\t', ' ').take(40))
                append('=')
                append(value.replace('\t', ' ').replace('\n', ' ').take(80))
            }
        }
        val rewriteSnapshot: List<String>?
        synchronized(lock) {
            ensureSeededLocked()
            ring.addLast(line)
            while (ring.size > maxLines) {
                ring.removeFirst()
            }
            appendsSinceCompact += 1
            rewriteSnapshot = if (appendsSinceCompact >= COMPACT_INTERVAL) {
                appendsSinceCompact = 0
                ring.toList()
            } else {
                null
            }
        }
        ioExecutor.execute {
            runCatching {
                synchronized(lock) {
                    file.parentFile?.mkdirs()
                    if (rewriteSnapshot != null) {
                        file.writeText(
                            if (rewriteSnapshot.isEmpty()) "" else rewriteSnapshot.joinToString("\n", postfix = "\n"),
                        )
                    } else {
                        file.appendText("$line\n")
                    }
                }
            }
        }
    }

    internal fun readLines(): List<String> = synchronized(lock) {
        ensureSeededLocked()
        ring.toList()
    }

    private fun ensureSeededLocked() {
        if (seeded) return
        seeded = true
        if (!file.isFile) return
        runCatching {
            val existing = file.readLines()
            val start = (existing.size - maxLines).coerceAtLeast(0)
            for (i in start until existing.size) {
                ring.addLast(existing[i])
            }
            if (existing.size > maxLines) {
                val trimmed = ring.toList()
                ioExecutor.execute {
                    runCatching {
                        synchronized(lock) {
                            file.writeText(trimmed.joinToString("\n", postfix = "\n"))
                        }
                    }
                }
            }
        }
    }

    private fun sanitizeName(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (c in raw) {
            sb.append(
                if (c in 'a'..'z' || c in '0'..'9' || c == '_') c else '_',
            )
        }
        return sb.toString()
    }

    private companion object {
        const val COMPACT_INTERVAL = 40
        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "SwaraAnalyticsIo").apply { isDaemon = true }
        }
    }
}
