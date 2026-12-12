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

    private fun cacheFile(context: Context): File =
        File(File(context.filesDir, "swaralab"), "gurus-cache.json")

    fun cached(context: Context): List<GuruProfile> {
        val file = cacheFile(context)
        if (!file.isFile) return emptyList()
        return GuruManifestParser.parse(runCatching { file.readText() }.getOrDefault(""))
    }

    /** Optional waitlist address from the manifest root, for the empty state. */
    fun notifyEmail(context: Context): String? {
        val file = cacheFile(context)
        if (!file.isFile) return null
        return GuruManifestParser.parseManifest(runCatching { file.readText() }.getOrDefault(""))
            .notifyEmail?.takeIf { it.contains("@") }
    }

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
            val gurus = GuruManifestParser.parse(body)
            if (gurus.isEmpty()) return@runCatching false
            val cache = cacheFile(context)
            cache.parentFile?.mkdirs()
            cache.writeText(body)
            true
        }.getOrDefault(false)
    }
}
