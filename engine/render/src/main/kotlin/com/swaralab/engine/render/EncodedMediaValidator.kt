package com.swaralab.engine.render

import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.nio.ByteBuffer

/** Reopens the finalized container and reads its required tracks, not just its header. */
internal object EncodedMediaValidator {
    fun requireTracks(file: File, expectedDurationUs: Long, video: Boolean) {
        check(file.isFile && file.length() > 0) { "The encoded file is empty." }
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            for (mime in if (video) listOf("audio/", "video/") else listOf("audio/")) {
                val track = (0 until extractor.trackCount).firstOrNull {
                    extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(mime) == true
                } ?: error("The encoded file has no $mime track.")
                extractor.selectTrack(track)
                extractor.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                val format = extractor.getTrackFormat(track)
                val capacity = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                    format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
                } else 4 * 1024 * 1024
                val buffer = ByteBuffer.allocate(capacity.coerceIn(64 * 1024, 16 * 1024 * 1024))
                var samples = 0
                var lastPts = -1L
                while (extractor.sampleTrackIndex >= 0) {
                    buffer.clear()
                    check(extractor.readSampleData(buffer, 0) > 0) { "Unreadable encoded sample." }
                    val pts = extractor.sampleTime
                    check(pts >= 0) { "Invalid encoded timestamp." }
                    lastPts = maxOf(lastPts, pts)
                    samples++
                    if (!extractor.advance()) break
                }
                check(samples > 0) { "The $mime track has no samples." }
                // Allow AAC priming and the final video frame interval, not a truncated song.
                check(lastPts + 250_000L >= expectedDurationUs) { "The $mime track is incomplete." }
                extractor.unselectTrack(track)
            }
        } finally {
            extractor.release()
        }
    }
}
