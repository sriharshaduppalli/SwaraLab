package com.swaralab.app.ui

import android.content.Context
import com.swaralab.app.net.HttpFetch
import com.swaralab.domain.audio.TrendingManifestParser
import com.swaralab.domain.audio.TrendingSong
import com.swaralab.domain.config.AppConfig
import com.swaralab.domain.config.NetworkConfig
import com.swaralab.domain.layout.AppStorage
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Trending manifest access with in-memory parsed cache, 5-minute TTL, and HTTP ETag
 * conditional requests so tab switches stay instant and bandwidth-free when unchanged.
 */
object TrendingFeed {
    const val MANIFEST_URL = AppConfig.TRENDING_MANIFEST_URL
    private const val FRESH_TTL_MS = 5 * 60_000L

    private val lock = Any()
    private var memorySongs: List<TrendingSong>? = null
    private var lastCacheMtime: Long = -1L
    private var lastEtag: String? = null
    private var lastRefreshMs: Long = 0L

    private fun cacheFile(context: Context): File =
        File(context.filesDir, AppStorage.TRENDING_CACHE)

    /** Last successfully fetched manifest, served from memory after initial load. */
    fun cached(context: Context): List<TrendingSong> = synchronized(lock) {
        val file = cacheFile(context)
        if (!file.isFile) {
            memorySongs = emptyList()
            lastCacheMtime = -1L
            return emptyList()
        }
        val mtime = file.lastModified()
        val hit = memorySongs
        if (hit != null && mtime == lastCacheMtime) return hit
        val parsed = TrendingManifestParser.parse(runCatching { file.readText() }.getOrDefault(""))
        memorySongs = parsed
        lastCacheMtime = mtime
        parsed
    }

    /** Fetches the manifest over the network (honoring TTL + ETag) and refreshes the cache. */
    suspend fun refresh(context: Context): Boolean = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val previousEtag: String?
        synchronized(lock) {
            if (!memorySongs.isNullOrEmpty() && now - lastRefreshMs in 0..FRESH_TTL_MS) {
                return@withContext true
            }
            previousEtag = lastEtag
        }
        runCatching {
            when (val res = HttpFetch.textIfModified(MANIFEST_URL, NetworkConfig.MANIFEST, previousEtag)) {
                HttpFetch.ConditionalText.NotModified -> {
                    synchronized(lock) { lastRefreshMs = System.currentTimeMillis() }
                    true
                }
                is HttpFetch.ConditionalText.Updated -> {
                    val songs = TrendingManifestParser.parse(res.body)
                    if (songs.isEmpty()) return@runCatching false
                    val cache = cacheFile(context)
                    cache.parentFile?.mkdirs()
                    val atomic = android.util.AtomicFile(cache)
                    val out = atomic.startWrite()
                    try {
                        out.write(res.body.toByteArray(Charsets.UTF_8))
                        atomic.finishWrite(out)
                    } catch (e: Exception) {
                        atomic.failWrite(out)
                        throw e
                    }
                    synchronized(lock) {
                        memorySongs = songs
                        lastCacheMtime = cache.lastModified()
                        lastEtag = res.etag
                        lastRefreshMs = System.currentTimeMillis()
                    }
                    true
                }
            }
        }.getOrDefault(false)
    }

    /** Streams a song file into [destination], reporting download progress. */
    suspend fun download(
        url: String,
        destination: File,
        onProgress: (Float) -> Unit,
    ): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            HttpFetch.get(url, NetworkConfig.SONG_DOWNLOAD) { input, total ->
                destination.parentFile?.mkdirs()
                destination.outputStream().buffered(NetworkConfig.DOWNLOAD_BUFFER_BYTES).use { out ->
                    val buf = ByteArray(NetworkConfig.DOWNLOAD_BUFFER_BYTES)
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
            destination.isFile && destination.length() > 0L
        }.getOrDefault(false)
    }

    /** Fetches a small text resource such as an LRC lyrics file. */
    suspend fun downloadText(url: String): String = withContext(Dispatchers.IO) {
        runCatching { HttpFetch.text(url, NetworkConfig.SMALL_TEXT) }.getOrDefault("")
    }
}
