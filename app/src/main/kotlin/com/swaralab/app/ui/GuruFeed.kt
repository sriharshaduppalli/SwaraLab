package com.swaralab.app.ui

import android.content.Context
import com.swaralab.domain.learn.GuruManifestParser
import com.swaralab.domain.learn.GuruProfile
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Teacher manifest access for the "Book a class" screen. The list lives at
 * `docs/gurus.json` in the SwaraLab repo so verified teachers can be added or
 * paused without an app update. SwaraLab is only a connector: booking and
 * payment happen directly between the singer and the teacher.
 */
object GuruFeed {
    const val MANIFEST_URL =
        "https://raw.githubusercontent.com/sriharshaduppalli/SwaraLab/main/docs/gurus.json"

    /** Bundled fallback so the waitlist works before the first successful fetch. */
    const val BUNDLED_NOTIFY_EMAIL = "bysel.trader@gmail.com"

    private fun cacheFile(context: Context): File =
        File(File(context.filesDir, "swaralab"), "gurus-cache.json")

    private fun readManifestRaw(context: Context): String {
        val cache = cacheFile(context)
        if (cache.isFile) {
            val cached = runCatching { cache.readText() }.getOrDefault("")
            if (GuruManifestParser.parseManifestOrNull(cached) != null) return cached
        }
        return runCatching {
            context.assets.open("gurus.json").bufferedReader().use { it.readText() }
        }.getOrDefault("")
    }

    fun cached(context: Context): List<GuruProfile> =
        GuruManifestParser.parse(readManifestRaw(context))

    /** Waitlist address from cache/assets, or the bundled fallback. */
    fun notifyEmail(context: Context): String? =
        GuruManifestParser.parseManifest(readManifestRaw(context))
            .notifyEmail?.takeIf { it.contains("@") }
            ?: BUNDLED_NOTIFY_EMAIL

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
            // A valid empty feed removes paused teachers and can still supply a waitlist.
            if (GuruManifestParser.parseManifestOrNull(body) == null) return@runCatching false
            val cache = cacheFile(context)
            cache.parentFile?.mkdirs()
            val atomic = android.util.AtomicFile(cache)
            val output = atomic.startWrite()
            try {
                output.write(body.toByteArray(Charsets.UTF_8))
                atomic.finishWrite(output)
            } catch (failure: Exception) {
                atomic.failWrite(output)
                throw failure
            }
            true
        }.getOrDefault(false)
    }
}
