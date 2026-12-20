package com.swaralab.domain.audio

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Wire format of `docs/trending.json` in the SwaraLab repository. The manifest
 * carries only open-license entries: pre-1966 public-domain recordings or
 * Creative Commons songs with attribution. Commercial catalog music is never
 * accepted here.
 */
@Serializable
data class TrendingManifestSong(
    val id: String,
    val title: String,
    val artist: String = "SwaraLab Studio Band",
    val language: String = "Hindi",
    val raga: String = "",
    val tempoBpm: Int = 90,
    val keyName: String = "C",
    val license: String = "SwaraLab Original · free to sing & share",
    val year: Int? = null,
    val audioUrl: String? = null,
    val sourcePage: String? = null,
    val lyricsLrcUrl: String? = null,
    val lyricsLrc: String? = null,
    val blurb: String = "",
)

@Serializable
data class TrendingManifest(
    val version: Int = 1,
    val songs: List<TrendingManifestSong> = emptyList(),
)

object TrendingManifestParser {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /** Tolerant parse: unknown fields are ignored; malformed manifests yield an empty list. */
    fun parse(raw: String): List<TrendingSong> = runCatching {
        json.decodeFromString<TrendingManifest>(raw).songs.mapNotNull { dto ->
            val id = dto.id.trim()
            if (id.isEmpty() || dto.title.isBlank()) return@mapNotNull null
            TrendingSong(
                id = id,
                title = dto.title,
                artist = dto.artist,
                language = dto.language.ifBlank { "Hindi" },
                raga = dto.raga.ifBlank { "Major" },
                tempoBpm = dto.tempoBpm.coerceIn(40, 200),
                keyName = dto.keyName.ifBlank { "C" },
                license = dto.license,
                year = dto.year,
                audioUrl = dto.audioUrl?.takeIf { it.startsWith("https://") },
                sourcePage = dto.sourcePage,
                lyricsLrcUrl = dto.lyricsLrcUrl?.takeIf { it.startsWith("https://") },
                lyricsLrc = dto.lyricsLrc?.takeIf { it.isNotBlank() },
                blurb = dto.blurb,
            )
        }
    }.getOrDefault(emptyList())
}
