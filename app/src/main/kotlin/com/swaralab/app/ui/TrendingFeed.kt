package com.swaralab.app.ui

import android.content.Context
import com.swaralab.domain.audio.TrendingManifestParser
import com.swaralab.domain.audio.TrendingSong
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Trending manifest access. The live list lives at `docs/trending.json` in the
 * SwaraLab GitHub repo, so new open-license songs (pre-1966 public-domain
 * recordings, CC tracks) appear in the app without an app update. The last
 * good copy is cached in app storage; offline, the bundled synth catalog
 * always remains available.
 */
object TrendingFeed {
    const val MANIFEST_URL =
        "https://raw.githubusercontent.com/sriharshaduppalli/SwaraLab/main/docs/trending.json"

    private fun cacheFile(context: Context): File =
        File(File(context.filesDir, "swaralab"), "trending-cache.json")

    /** Last successfully fetched manifest, or an empty list when never fetched. */
    fun cached(context: Context): List<TrendingSong> {
        val file = cacheFile(context)
        if (!file.isFile) return emptyList()
        return TrendingManifestParser.parse(runCatching { file.readText() }.getOrDefault(""))
    }

    /** Fetches the manifest over the network and refreshes the cache. */
    suspend fun refresh(context: Context): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val conn = URL(MANIFEST_URL).openConnection() as HttpURLConnection
            val body = try {
                conn.connectTimeout = 5_000
                conn.readTimeout = 10_000
                conn.instanceFollowRedirects = true
                conn.connect()
                if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
                conn.inputStream.use { it.bufferedReader().readText() }
            } finally {
                conn.disconnect()
            }
            val songs = TrendingManifestParser.parse(body)
            if (songs.isEmpty()) return@runCatching false
            val cache = cacheFile(context)
            cache.parentFile?.mkdirs()
            cache.writeText(body)
            true
        }.getOrDefault(false)
    }

    /** Streams a song file into [destination], reporting download progress. */
    suspend fun download(
        url: String,
        destination: File,
        onProgress: (Float) -> Unit,
    ): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 10_000
                conn.readTimeout = 30_000
                conn.instanceFollowRedirects = true
                conn.connect()
                if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
                val total = conn.contentLengthLong
                conn.inputStream.use { input ->
                    destination.parentFile?.mkdirs()
                    destination.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var copied = 0L
                        while (true) {
                            val read = input.read(buf)
                            if (read < 0) break
                            out.write(buf, 0, read)
                            copied += read
                            if (total > 0) {
                                onProgress((copied.toDouble() / total).toFloat().coerceIn(0.02f, 1f))
                            }
                        }
                    }
                }
            } finally {
                conn.disconnect()
            }
            destination.isFile && destination.length() > 0L
        }.getOrDefault(false)
    }

    /** Fetches a small text resource such as an LRC lyrics file. */
    suspend fun downloadText(url: String): String = withContext(Dispatchers.IO) {
        runCatching {
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 10_000
                conn.readTimeout = 20_000
                conn.instanceFollowRedirects = true
                conn.connect()
                if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
                conn.inputStream.use { it.bufferedReader().readText() }
            } finally {
                conn.disconnect()
            }
        }.getOrDefault("")
    }
}
