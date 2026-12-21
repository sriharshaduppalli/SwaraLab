package com.swaralab.session

import com.swaralab.domain.port.BoothProfile
import com.swaralab.domain.port.OpenSessionPointer
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties

/**
 * In-memory cached settings backed by a properties file on disk.
 * Eliminates repeated main-thread disk parses during frame-1 startup and Compose recompositions,
 * while persisting mutations atomically so concurrent readers never observe a partial write.
 */
class FileAppSettings(private val file: File) : BoothProfile, OpenSessionPointer {
    private val lock = Any()
    private var loaded = false
    private var cachedLastModified = -1L
    private val cache = Properties()

    fun uiLanguage(): String = property("uiLanguage", "en")

    fun themeId(): String = property("themeId", "raga")

    fun setUiLanguage(tag: String) = setProperty("uiLanguage", tag)

    fun setThemeId(tag: String) = setProperty("themeId", tag)

    /** Stage lyric text scale for the recording screen. 1f = standard. */
    fun lyricTextScale(): Float = property("lyricTextScale", "1.0").toFloatOrNull()?.coerceIn(0.8f, 1.8f) ?: 1f

    fun setLyricTextScale(scale: Float) = setProperty("lyricTextScale", scale.coerceIn(0.8f, 1.8f).toString())

    /** Favorited Trending song ids, comma-separated. */
    fun trendingFavorites(): Set<String> =
        property("trendingFavorites", "")
            .split(',')
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .toSet()

    fun toggleTrendingFavorite(id: String) {
        val current = trendingFavorites()
        val next = if (id in current) current - id else current + id
        setProperty("trendingFavorites", next.joinToString(","))
    }

    fun firstOpenSeen(): Boolean = property("firstOpenSeen", "false") == "true"

    fun markFirstOpenSeen() = setProperty("firstOpenSeen", "true")

    fun replayOnboarding() = setProperty("firstOpenSeen", "false")

    override fun displayName(): String = property("singerName", "")

    override fun bio(): String = property("singerBio", "")

    override fun setProfile(name: String, bio: String) {
        setProperties(
            "singerName" to name.trim(),
            "singerBio" to bio.trim(),
        )
    }

    override fun activitySeenAt(): Long = property("boothSeenAt", "0").toLongOrNull() ?: 0L

    override fun markActivitySeen() = setProperty("boothSeenAt", System.currentTimeMillis().toString())

    override fun remember(sessionId: String, playheadMs: Long) = setProperties(
        "lastOpenedSessionId" to sessionId,
        "lastPlayheadMs" to playheadMs.coerceAtLeast(0L).toString(),
        "lastOpenedAt" to System.currentTimeMillis().toString(),
    )

    override fun sessionId(): String? = property("lastOpenedSessionId", "").ifBlank { null }

    override fun playheadMs(): Long = property("lastPlayheadMs", "0").toLongOrNull()?.coerceAtLeast(0L) ?: 0L

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        if (!file.isFile) return
        runCatching {
            file.inputStream().buffered().use { cache.load(it) }
            cachedLastModified = file.lastModified()
        }
    }

    private fun property(key: String, fallback: String): String = synchronized(lock) {
        ensureLoadedLocked()
        cache.getProperty(key, fallback)
    }

    private fun setProperty(key: String, value: String) = setProperties(key to value)

    private fun setProperties(vararg pairs: Pair<String, String>) = synchronized(lock) {
        ensureLoadedLocked()
        var changed = false
        for ((key, value) in pairs) {
            if (cache.getProperty(key) != value) {
                cache.setProperty(key, value)
                changed = true
            }
        }
        if (!changed && file.isFile) return@synchronized
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile ?: File("."), "${file.name}.tmp")
        runCatching {
            tmp.outputStream().buffered().use { cache.store(it, "SwaraLab app settings") }
            try {
                Files.move(
                    tmp.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            cachedLastModified = file.lastModified()
        }.onFailure {
            runCatching { tmp.delete() }
            file.outputStream().buffered().use { cache.store(it, "SwaraLab app settings") }
        }
    }
}
