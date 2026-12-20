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
 * Trending manifest access. The live list lives at `docs/trending.json` in the
 * SwaraLab GitHub repo, so new open-license songs (pre-1966 public-domain
 * recordings, CC tracks) appear in the app without an app update. The last
 * good copy is cached in app storage; offline, the bundled synth catalog
 * always remains available.
 */
object TrendingFeed {
    const val MANIFEST_URL = AppConfig.TRENDING_MANIFEST_URL

    private fun cacheFile(context: Context): File =
        File(context.filesDir, AppStorage.TRENDING_CACHE)

    /** Last successfully fetched manifest, or an empty list when never fetched. */
    fun cached(context: Context): List<TrendingSong> {
        val file = cacheFile(context)
        if (!file.isFile) return emptyList()
        return TrendingManifestParser.parse(runCatching { file.readText() }.getOrDefault(""))
    }

    /** Fetches the manifest over the network and refreshes the cache. */
    suspend fun refresh(context: Context): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val body = HttpFetch.text(MANIFEST_URL, NetworkConfig.MANIFEST)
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
            HttpFetch.get(url, NetworkConfig.SONG_DOWNLOAD) { input, total ->
                destination.parentFile?.mkdirs()
                destination.outputStream().use { out ->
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
