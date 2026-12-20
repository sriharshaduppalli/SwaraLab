package com.swaralab.domain.config

/**
 * Studio audio format shared by capture, backing beds, mixing and export.
 * The native Oboe engine (OboeBridge.cpp) assumes the same studio rate.
 */
object AudioSpec {
    const val SAMPLE_RATE_HZ = 48_000

    /** Trending previews are rendered at CD rate, mono, for every device's decoder. */
    const val PREVIEW_SAMPLE_RATE_HZ = 44_100

    /** Longest song decoded into memory for beds, mixes and analysis (15 minutes covers full Carnatic kritis). */
    const val MAX_DECODE_SECONDS = 900

    const val BYTES_PER_PCM16_SAMPLE = 2

    fun msToFrames(ms: Long, sampleRate: Int = SAMPLE_RATE_HZ): Long = ms * sampleRate / 1000L

    fun framesToMs(frames: Long, sampleRate: Int = SAMPLE_RATE_HZ): Long = frames * 1000L / sampleRate
}
