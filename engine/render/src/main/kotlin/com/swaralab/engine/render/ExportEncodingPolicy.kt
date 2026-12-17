package com.swaralab.engine.render

import com.swaralab.domain.model.FrameFormat
import com.swaralab.domain.model.PublishTarget
import com.swaralab.domain.model.SessionDocument
import com.swaralab.domain.model.withTarget

/** Platform-free decisions shared by the encoders and regression tests. */
internal object ExportEncodingPolicy {
    // Android's explicit packed buffer formats; flexible YUV is deliberately absent.
    const val PLANAR = 19
    const val SEMI_PLANAR = 21

    data class Size(val width: Int, val height: Int)

    fun packedFormats(advertised: IntArray): List<Int> =
        listOf(SEMI_PLANAR, PLANAR).filter { it in advertised }

    fun sizes(frame: FrameFormat): List<Size> = listOf(1080, 720, 360).map { short ->
        val long = short * 16 / 9
        when (frame) {
            FrameFormat.VERTICAL -> Size(short, long)
            FrameFormat.SQUARE -> Size(short, short)
            FrameFormat.LANDSCAPE -> Size(long, short)
        }
    }.filter { it.width % 2 == 0 && it.height % 2 == 0 }

    fun documentForTarget(document: SessionDocument, target: PublishTarget): SessionDocument =
        if (document.publish.target == target) document
        else document.copy(publish = document.publish.withTarget(target))

    fun aacBitrate(frames: Int, sampleRate: Int, stereo: Boolean, maxBytes: Long?): Int {
        require(frames > 0 && sampleRate > 0) { "No audio samples to encode." }
        require(maxBytes == null || maxBytes > 0) { "The audio size limit must be positive." }
        val normal = if (stereo) 192_000 else 128_000
        if (maxBytes == null) return normal
        val allowed = maxBytes.toDouble() * 8.0 * 0.92 * sampleRate / frames
        // This is an estimate, never a promise. Container overhead/VBR are checked afterwards.
        return allowed.coerceIn(48_000.0, normal.toDouble()).toInt()
    }

    fun fitsSizeLimit(actualBytes: Long, maxBytes: Long?): Boolean =
        actualBytes > 0 && (maxBytes == null || actualBytes <= maxBytes)

    fun isMediaSample(size: Int, flags: Int): Boolean =
        size > 0 && flags and 2 == 0 // BUFFER_FLAG_CODEC_CONFIG
}

/** Measures lack of useful work, not total export duration or number of polling calls. */
internal class EncoderWatchdog(
    private val timeoutNs: Long = 60_000_000_000L,
    private val now: () -> Long = System::nanoTime,
) {
    private var lastProgressNs = now()
    fun progressed() { lastProgressNs = now() }
    fun checkActive() {
        check(now() - lastProgressNs < timeoutNs) { "The encoder stopped making progress." }
    }
}
