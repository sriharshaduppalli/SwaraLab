package com.swaralab.app.ui

import android.content.Context
import com.swaralab.app.net.HttpFetch
import com.swaralab.domain.config.AppConfig
import com.swaralab.domain.config.NetworkConfig
import com.swaralab.domain.layout.AppStorage
import com.swaralab.domain.learn.GuruManifest
import com.swaralab.domain.learn.GuruManifestParser
import com.swaralab.domain.learn.GuruProfile
import com.swaralab.domain.learn.plainEmailOrNull
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Teacher manifest access for the "Book a class" screen, backed by an in-memory
 * parsed manifest cache, 5-minute TTL, and HTTP ETag conditional GETs.
 */
object GuruFeed {
    const val MANIFEST_URL = AppConfig.GURUS_MANIFEST_URL
    const val BUNDLED_NOTIFY_EMAIL = AppConfig.SUPPORT_EMAIL
    private const val FRESH_TTL_MS = 5 * 60_000L

    private val lock = Any()
    private var memoryManifest: GuruManifest? = null
    private var lastCacheMtime: Long = -2L
    private var lastEtag: String? = null
    private var lastRefreshMs: Long = 0L

    private fun cacheFile(context: Context): File =
        File(context.filesDir, AppStorage.GURUS_CACHE)

    private fun loadManifest(context: Context): GuruManifest = synchronized(lock) {
        val cache = cacheFile(context)
        val diskMtime = if (cache.isFile) cache.lastModified() else -1L
        val existing = memoryManifest
        if (existing != null && diskMtime == lastCacheMtime) return existing

        if (cache.isFile) {
            val raw = runCatching { cache.readText() }.getOrDefault("")
            GuruManifestParser.parseManifestOrNull(raw)?.let { parsed ->
                memoryManifest = parsed
                lastCacheMtime = diskMtime
                return parsed
            }
        }
        val bundledRaw = runCatching {
            context.assets.open("gurus.json").bufferedReader().use { it.readText() }
        }.getOrDefault("")
        val parsed = GuruManifestParser.parseManifest(bundledRaw)
        memoryManifest = parsed
        lastCacheMtime = diskMtime
        parsed
    }

    fun cached(context: Context): List<GuruProfile> =
        loadManifest(context).gurus

    /** Waitlist address from cache/assets, or the bundled fallback. */
    fun notifyEmail(context: Context): String? =
        plainEmailOrNull(loadManifest(context).notifyEmail)
            ?: BUNDLED_NOTIFY_EMAIL

    suspend fun refresh(context: Context): Boolean = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val previousEtag: String?
        synchronized(lock) {
            if (memoryManifest != null && now - lastRefreshMs in 0..FRESH_TTL_MS) {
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
                    val parsed = GuruManifestParser.parseManifestOrNull(res.body) ?: return@runCatching false
                    val cache = cacheFile(context)
                    cache.parentFile?.mkdirs()
                    val atomic = android.util.AtomicFile(cache)
                    val output = atomic.startWrite()
                    try {
                        output.write(res.body.toByteArray(Charsets.UTF_8))
                        atomic.finishWrite(output)
                    } catch (failure: Exception) {
                        atomic.failWrite(output)
                        throw failure
                    }
                    synchronized(lock) {
                        memoryManifest = parsed
                        lastCacheMtime = cache.lastModified()
                        lastEtag = res.etag
                        lastRefreshMs = System.currentTimeMillis()
                    }
                    true
                }
            }
        }.getOrDefault(false)
    }
}
