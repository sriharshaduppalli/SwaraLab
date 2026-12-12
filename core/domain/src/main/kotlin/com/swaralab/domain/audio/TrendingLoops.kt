package com.swaralab.domain.audio

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * A sing-ready entry on the Trending tab. Only open-license content lives here:
 * SwaraLab originals rendered by the on-device synthesizer, or public-domain /
 * Creative Commons recordings fetched from the repo manifest
 * (`docs/trending.json`) — never commercial catalog music.
 */
data class TrendingSong(
    val id: String,
    val title: String,
    val artist: String,
    val language: String,
    val raga: String,
    val tempoBpm: Int,
    val keyName: String,
    val license: String = "SwaraLab Original · free to sing & share",
    val year: Int? = null,
    val audioUrl: String? = null,
    val sourcePage: String? = null,
    val lyricsLrcUrl: String? = null,
    val blurb: String = "",
) {
    /** Remote entries stream from the manifest; the rest are synthesized on-device. */
    val isRemote: Boolean get() = !audioUrl.isNullOrBlank()
}

/**
 * Trending tab catalog + synthesizer. Every bundled loop is generated locally
 * at 48 kHz stereo, so the tab works offline with zero rights risk: no sample
 * packs, no streams, no catalog agreements — just math we own. Loops are
 * styled per Indian language tradition and labeled with the language so every
 * singer finds their sound.
 */
object TrendingLoops {
    const val BARS = 8

    val catalog: List<TrendingSong> = listOf(
        // Founding six — pan-Indian practice loops.
        TrendingSong("yaman-night", "Yaman Night Loop", "SwaraLab Studio Band", "Hindustani", "Yaman", 80, "C"),
        TrendingSong("hamsadhwani-sunrise", "Hamsadhwani Sunrise", "SwaraLab Studio Band", "Carnatic", "Hamsadhwani", 92, "D"),
        TrendingSong("bhairavi-evening", "Bhairavi Evening", "SwaraLab Studio Band", "Carnatic", "Bhairavi", 72, "A"),
        TrendingSong("desh-monsoon", "Desh Monsoon Groove", "SwaraLab Studio Band", "Hindustani", "Desh", 100, "G"),
        TrendingSong("bhairav-dawn", "Bhairav Dawn Alap", "SwaraLab Studio Band", "Hindustani", "Bhairav", 60, "C"),
        TrendingSong("kalyan-uplift", "Kalyan Uplift", "SwaraLab Studio Band", "Hindustani", "Kalyan", 108, "E"),
        // Hindi film-style grooves.
        TrendingSong("mumbai-monsoon", "Mumbai Monsoon Groove", "SwaraLab Studio Band", "Hindi", "Kafi", 96, "G"),
        TrendingSong("old-delhi-evening", "Old Delhi Evening", "SwaraLab Studio Band", "Hindi", "Yaman", 84, "C"),
        TrendingSong("wedding-pulse", "Wedding Pulse (Filmi Style)", "SwaraLab Studio Band", "Hindi", "Desh", 120, "D"),
        // Telugu.
        TrendingSong("telugu-melody-morning", "Telugu Melody Morning", "SwaraLab Studio Band", "Telugu", "Mohana", 88, "D"),
        TrendingSong("godavari-boat-song", "Godavari Boat Song", "SwaraLab Studio Band", "Telugu", "Kafi", 76, "G"),
        TrendingSong("telugu-folk-lift", "Telugu Folk Lift", "SwaraLab Studio Band", "Telugu", "Hamsadhwani", 112, "A"),
        // Tamil.
        TrendingSong("chennai-carnatic-calm", "Chennai Carnatic Calm", "SwaraLab Studio Band", "Tamil", "Kalyan", 68, "E"),
        TrendingSong("tamil-village-tempo", "Tamil Village Tempo", "SwaraLab Studio Band", "Tamil", "Todi", 104, "C"),
        TrendingSong("mullai-night-melody", "Mullai Night Melody", "SwaraLab Studio Band", "Tamil", "Bhairavi", 80, "A"),
        // Kannada.
        TrendingSong("kannada-bhava-ballad", "Kannada Bhava Ballad", "SwaraLab Studio Band", "Kannada", "Durga", 72, "D"),
        TrendingSong("mysore-dasara-march", "Mysore Dasara March", "SwaraLab Studio Band", "Kannada", "Kalyan", 108, "G"),
        // Malayalam.
        TrendingSong("kerala-backwater-sargam", "Kerala Backwater Sargam", "SwaraLab Studio Band", "Malayalam", "Malkauns", 64, "C"),
        TrendingSong("malayalam-onam-beat", "Malayalam Onam Beat", "SwaraLab Studio Band", "Malayalam", "Kafi", 110, "D"),
        // Bengali.
        TrendingSong("bengali-rabindra-evening", "Bengali Rabindra Evening", "SwaraLab Studio Band", "Bengali", "Yaman", 70, "C"),
        TrendingSong("bengali-monsoon-alap", "Bengali Monsoon Alap", "SwaraLab Studio Band", "Bengali", "Bhairavi", 66, "G"),
        // Marathi.
        TrendingSong("marathi-lavani-fire", "Marathi Lavani Fire", "SwaraLab Studio Band", "Marathi", "Kafi", 128, "A"),
        TrendingSong("pune-bhakti-morning", "Pune Bhakti Morning", "SwaraLab Studio Band", "Marathi", "Bhairav", 76, "E"),
        // Punjabi.
        TrendingSong("punjabi-dhol-celebration", "Punjabi Dhol Celebration", "SwaraLab Studio Band", "Punjabi", "Desh", 132, "G"),
    )

    fun byId(id: String): TrendingSong? = catalog.firstOrNull { it.id == id }

    fun durationMs(song: TrendingSong): Long = (BARS * 4 * 60_000L) / song.tempoBpm.coerceAtLeast(30)

    /** Renders the backing loop as a 48 kHz stereo 16-bit WAV at [outFile].
     *  [fadeEdges] applies the gentle start/end fades the studio expects; the
     *  Trending preview passes false so the seamless loop has no volume dip. */
    fun render(song: TrendingSong, outFile: File, fadeEdges: Boolean = true): Boolean = runCatching {
        val rate = 48_000
        val beatSec = 60.0 / song.tempoBpm.coerceIn(40, 180)
        val total = (BARS * 4 * beatSec * rate).toInt().coerceAtLeast(rate)
        val tonic = tonicHz(song.keyName)
        val scale = scaleFor(song.raga)

        val left = FloatArray(total)
        val right = FloatArray(total)

        // Tanpura-style drone: sa + pa + upper sa with a slow breathing wobble.
        val sa = tonic
        val pa = tonic * 1.5
        val saUp = tonic * 2.0
        for (i in 0 until total) {
            val t = i / rate.toDouble()
            val wobble = 1.0 + 0.012 * sin(2.0 * PI * 0.35 * t)
            var v = 0.30 * sin(2.0 * PI * sa * t * wobble) +
                0.15 * sin(2.0 * PI * pa * t * wobble * 1.002) +
                0.09 * sin(2.0 * PI * saUp * t * wobble * 0.998) +
                0.05 * sin(2.0 * PI * sa * 2.0 * t)
            left[i] += (v * 0.9).toFloat()
            right[i] += (v * 0.78).toFloat()
        }

        // Melody: one tone per beat walking the raga scale over 8 bars.
        val phrase = melodyPhrase(song.raga)
        val melodyBase = tonic * 2.0
        for (step in phrase.indices) {
            val degree = phrase[step]
            if (degree < 0) continue // rest beat
            val semis = scale[degree % scale.size] + 12 * (degree / scale.size)
            val hz = melodyBase * 2.0.pow(semis / 12.0)
            val startSample = (step * beatSec * rate).toInt()
            val noteSamples = (beatSec * rate).toInt()
            for (i in 0 until noteSamples) {
                val idx = startSample + i
                if (idx >= total) break
                val t = i / rate.toDouble()
                val noteLen = noteSamples / rate.toDouble()
                val attack = min(1.0, t / 0.045)
                val release = min(1.0, (noteLen - t) / 0.10)
                val env = attack.coerceIn(0.0, 1.0) * release.coerceIn(0.0, 1.0)
                val vibrato = 1.0 + 0.004 * sin(2.0 * PI * 5.2 * t)
                val v = 0.20 * env * sin(2.0 * PI * hz * t * vibrato)
                left[idx] += v.toFloat()
                right[idx] += (v * 0.92).toFloat()
            }
        }

        // Gentle percussion pulse on every beat, accented on beat one.
        for (beat in 0 until BARS * 4) {
            val startSample = (beat * beatSec * rate).toInt()
            val tickSamples = (0.055 * rate).toInt()
            val accent = beat % 4 == 0
            val freq = if (accent) 1_350.0 else 880.0
            val amp = if (accent) 0.09 else 0.045
            for (i in 0 until tickSamples) {
                val idx = startSample + i
                if (idx >= total) break
                val t = i / rate.toDouble()
                val v = amp * exp(-t * 55.0) * sin(2.0 * PI * freq * t)
                left[idx] += v.toFloat()
                right[idx] += v.toFloat()
            }
        }

        // Normalize to a comfortable singing bed and fade the loop edges.
        var peak = 1e-6f
        for (i in 0 until total) {
            peak = maxOf(peak, kotlin.math.abs(left[i]), kotlin.math.abs(right[i]))
        }
        val gain = (0.70f / peak).coerceIn(0.2f, 2.4f)
        val fadeSamples = (0.30 * rate).toInt()
        for (i in 0 until total) {
            var g = gain
            if (fadeEdges) {
                if (i < fadeSamples) g *= i.toFloat() / fadeSamples
                val tail = total - 1 - i
                if (tail < fadeSamples) g *= tail.toFloat() / fadeSamples
            }
            left[i] = (left[i] * g).coerceIn(-1f, 1f)
            right[i] = (right[i] * g).coerceIn(-1f, 1f)
        }
        writeStereoWav16(outFile, left, right, rate)
        outFile.isFile && outFile.length() > 44L
    }.getOrDefault(false)

    private fun melodyPhrase(raga: String): List<Int> = when (raga) {
        "Bhairav" -> listOf(0, 1, 3, 4, 3, 1, 0, -1, 4, 5, 7, 5, 4, 1, 0, -1, 0, 4, 3, 1, 0, -1, 2, -1, 1, 0, -1, 0, -1, -1, 0, -1)
        "Bhairavi" -> listOf(0, 2, 3, 5, 3, 2, 0, -1, 5, 7, 8, 7, 5, 3, 2, -1, 0, 3, 2, 0, -1, 2, 3, -1, 2, 0, -1, 0, -1, -1, 0, -1)
        "Hamsadhwani" -> listOf(0, 1, 2, 4, 2, 1, 0, -1, 4, 5, 7, 5, 4, 2, 1, -1, 0, 2, 4, 2, 1, -1, 0, -1, 1, 0, -1, 0, -1, -1, 0, -1)
        "Kalyan", "Yaman" -> listOf(0, 1, 3, 4, 6, 4, 3, 1, 0, 2, 4, 6, 4, 1, 0, -1, 3, 5, 7, 5, 3, 1, 0, -1, 1, 3, 1, 0, -1, -1, 0, -1)
        "Desh" -> listOf(0, 1, 2, 4, 5, 4, 2, 1, 0, 3, 5, 6, 5, 3, 1, 0, 2, 4, 5, 4, 2, 0, -1, 0, 1, 2, 1, 0, -1, -1, 0, -1)
        "Kafi" -> listOf(0, 1, 3, 2, 0, 4, 3, -1, 2, 4, 7, 4, 3, 1, 0, -1, 0, 2, 3, 5, 3, 2, 1, -1, 2, 0, -1, 0, -1, -1, 0, -1)
        "Mohana", "Durga", "Bhoopali" -> listOf(0, 1, 2, 4, 2, 1, 0, -1, 4, 5, 7, 5, 4, 2, 1, -1, 0, 2, 4, 7, 4, 2, 0, -1, 2, 1, 0, -1, 0, -1, -1, -1)
        "Todi" -> listOf(0, 1, 3, 6, 7, 6, 3, 1, 0, -1, 3, 4, 6, 4, 3, 1, 0, 2, 3, 2, 0, -1, 1, -1, 1, 0, -1, 0, -1, -1, 0, -1)
        "Malkauns" -> listOf(0, 2, 3, 5, 3, 2, 0, -1, 5, 7, 8, 7, 5, 3, 2, -1, 0, 3, 5, 8, 5, 3, 0, -1, 2, 0, -1, 0, -1, -1, 0, -1)
        else -> listOf(0, 1, 2, 3, 2, 1, 0, -1, 3, 4, 5, 4, 3, 1, 0, -1, 0, 2, 3, 2, 0, -1, 1, -1, 1, 0, -1, 0, -1, -1, 0, -1)
    }

    private fun scaleFor(raga: String): List<Int> = when (raga) {
        "Bhairav" -> listOf(0, 1, 4, 5, 7, 8, 11)
        "Bhairavi" -> listOf(0, 2, 3, 5, 7, 8, 10)
        "Hamsadhwani", "Mohana", "Durga", "Bhoopali" -> listOf(0, 2, 4, 7, 9)
        "Kalyan", "Yaman" -> listOf(0, 2, 4, 6, 7, 9, 11)
        "Desh" -> listOf(0, 2, 4, 5, 7, 9, 10)
        "Kafi" -> listOf(0, 2, 3, 5, 7, 9, 10)
        "Todi" -> listOf(0, 1, 3, 6, 7, 8, 11)
        "Malkauns" -> listOf(0, 3, 5, 8, 10)
        else -> listOf(0, 2, 4, 5, 7, 9, 11)
    }

    private fun tonicHz(keyName: String): Double {
        val letter = keyName.trim().uppercase().firstOrNull() ?: 'C'
        val semi = when (letter) {
            'C' -> 0; 'D' -> 2; 'E' -> 4; 'F' -> 5; 'G' -> 7; 'A' -> 9; 'B' -> 11; else -> 0
        }
        // Octave 3 tonic keeps the drone audible on phone speakers.
        return 220.0 * 2.0.pow((semi - 9) / 12.0)
    }

    private fun writeStereoWav16(outFile: File, left: FloatArray, right: FloatArray, rate: Int) {
        val n = min(left.size, right.size)
        val buf = ByteBuffer.allocate(44 + n * 4).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray())
        buf.putInt(36 + n * 4)
        buf.put("WAVE".toByteArray())
        buf.put("fmt ".toByteArray())
        buf.putInt(16)
        buf.putShort(1)
        buf.putShort(2)
        buf.putInt(rate)
        buf.putInt(rate * 4)
        buf.putShort(4)
        buf.putShort(16)
        buf.put("data".toByteArray())
        buf.putInt(n * 4)
        for (i in 0 until n) {
            buf.putShort((left[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort())
            buf.putShort((right[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort())
        }
        outFile.parentFile?.mkdirs()
        outFile.writeBytes(buf.array())
    }
}
