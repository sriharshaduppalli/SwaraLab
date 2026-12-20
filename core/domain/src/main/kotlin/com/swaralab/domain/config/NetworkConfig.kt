package com.swaralab.domain.config

object NetworkConfig {
    data class Timeouts(val connectMs: Int, val readMs: Int)

    /** Small JSON feeds; fail fast so offline launches fall back to the cache. */
    val MANIFEST = Timeouts(connectMs = 5_000, readMs = 10_000)

    /** Multi-megabyte song downloads from archive.org. */
    val SONG_DOWNLOAD = Timeouts(connectMs = 10_000, readMs = 30_000)

    /** Lyrics and other small text files. */
    val SMALL_TEXT = Timeouts(connectMs = 10_000, readMs = 20_000)

    const val DOWNLOAD_BUFFER_BYTES = 64 * 1024
}
