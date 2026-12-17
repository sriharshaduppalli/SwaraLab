package com.swaralab.app.ui

import java.io.File
import java.util.UUID

/** Main-thread request identity, independent of song IDs (including A -> B -> A). */
internal class TrendingPreviewOwnership {
    private var generation = 0L
    var songId: String? = null
        private set
    var preparing: Boolean = false
        private set

    fun begin(id: String): Long {
        generation++
        songId = id
        preparing = true
        return generation
    }

    fun owns(request: Long): Boolean = songId != null && generation == request

    fun prepared(request: Long): Boolean {
        if (!owns(request) || !preparing) return false
        preparing = false
        return true
    }

    fun stop() {
        generation++
        songId = null
        preparing = false
    }
}

/**
 * Each render owns its paths, so an uncancellable older synthesizer cannot overwrite or
 * delete a newer request's audio. Publish only after validation; release after the player.
 */
internal class TrendingPreviewFiles(directory: File) {
    private val name = "trending-preview-${UUID.randomUUID()}"
    val partial = File(directory, "$name.part")
    val ready = File(directory, "$name.wav")

    fun publish() {
        check(partial.renameTo(ready)) { "Could not publish preview" }
    }

    fun delete() {
        partial.delete()
        ready.delete()
    }
}
