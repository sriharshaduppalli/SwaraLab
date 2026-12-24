package com.swaralab.feature.publish

import com.swaralab.domain.model.PublishTarget

/**
 * Generates ready-to-paste social captions and hashtags for exported takes.
 */
object PublishCaption {
    fun build(
        title: String,
        target: PublishTarget,
        keyLabel: String? = null,
    ): String {
        val cleanTitle = title.trim().ifBlank { "My take" }
        val keyPart = keyLabel?.trim()?.takeIf { it.isNotEmpty() }?.let { " (Key: $it)" }.orEmpty()
        val platformTags = when (target) {
            PublishTarget.REELS -> "#Reels #SingingReels #CoverSong"
            PublishTarget.SHORTS -> "#Shorts #YouTubeShorts #SingingCover"
            PublishTarget.WHATSAPP -> "#Music #CoverSong"
            PublishTarget.SQUARE -> "#Music #SingingCover #CoverSong"
            PublishTarget.LANDSCAPE -> "#Music #Vocals #LiveCover"
            PublishTarget.MASTER -> "#Music #Vocals #CoverSong"
        }
        return "$cleanTitle$keyPart — sung with SwaraLab 🎤\n$platformTags #SwaraLab #Karaoke"
    }
}
