package com.swaralab.domain.audio

import com.swaralab.domain.config.AudioSpec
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
    val lyricsLrc: String? = null,
    val classicId: String? = null,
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
    /** Sixteen bars (~30–50s at typical tempos) so a Sing take feels like a song, not a sting. */
    const val BARS = 16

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
        // Lane 2: public-domain compositions re-performed by SwaraLab —
        // centuries-old words, our arrangement and recording, lyrics included.
        TrendingSong("classic-vaishnav-janato", "Vaishnav Jan To (Narsinh Mehta)", "Traditional · SwaraLab arrangement", "Gujarati", "Kafi", 88, "C", license = "Public domain composition · SwaraLab recording · free to sing & share", classicId = "vaishnav-janato"),
        TrendingSong("classic-girdhar-gopal", "Mere To Girdhar Gopal (Meera)", "Traditional · SwaraLab arrangement", "Hindi", "Bhairavi", 76, "C", license = "Public domain composition · SwaraLab recording · free to sing & share", classicId = "girdhar-gopal"),
        TrendingSong("classic-bhagyada-lakshmi", "Bhagyada Lakshmi Baramma (Purandara Dasa)", "Traditional · SwaraLab arrangement", "Kannada", "Mohana", 88, "C", license = "Public domain composition · SwaraLab recording · free to sing & share", classicId = "bhagyada-lakshmi"),
        TrendingSong("classic-achamillai", "Achamillai Achamillai (Bharathiyar)", "Traditional · SwaraLab arrangement", "Tamil", "Major", 96, "C", license = "Public domain composition · SwaraLab recording · free to sing & share", classicId = "achamillai"),
        TrendingSong("classic-kondalalo", "Kondalalo Nelakonna (Annamacharya)", "Traditional · SwaraLab arrangement", "Telugu", "Mohana", 84, "C", license = "Public domain composition · SwaraLab recording · free to sing & share", classicId = "kondalalo"),
    )

    fun byId(id: String): TrendingSong? = catalog.firstOrNull { it.id == id }

    fun durationMs(song: TrendingSong): Long {
        val classic = song.classicId?.let { classicById(it) }
        if (classic != null) return classicDurationMs(song, classic)
        return (BARS * 4 * 60_000L) / song.tempoBpm.coerceAtLeast(30)
    }

    /** Renders the backing loop as a 48 kHz stereo 16-bit WAV at [outFile].
     *  [fadeEdges] applies the gentle start/end fades the studio expects; the
     *  Trending preview passes false so the seamless loop has no volume dip. */
    fun render(song: TrendingSong, outFile: File, fadeEdges: Boolean = true): Boolean {
        val classic = song.classicId?.let { classicById(it) }
        return if (classic != null) renderClassic(song, classic, outFile, fadeEdges)
        else renderLoop(song, outFile, fadeEdges)
    }

    /** Beats rendered in a preview excerpt so the teaser starts fast (~30–40s). */
    const val PREVIEW_MAX_BEATS = 48.0

    /**
     * Preview format: 44.1 kHz mono PCM16.
     * Several OEM MediaPlayer/AudioTrack stacks play our studio 48 kHz stereo
     * WAVs at half speed; ExoPlayer + this boring format stays realtime.
     */
    const val PREVIEW_SAMPLE_RATE = AudioSpec.PREVIEW_SAMPLE_RATE_HZ

    /** Renders a short, representative preview excerpt (classics are capped; loops play whole). */
    fun renderPreview(song: TrendingSong, outFile: File): Boolean {
        val parent = outFile.parentFile ?: return false
        parent.mkdirs()
        val stereo = File(parent, "${outFile.name}.stereo48.part")
        return try {
            val classic = song.classicId?.let { classicById(it) }
            val rendered = if (classic != null) {
                renderClassic(song, classic, stereo, fadeEdges = false, maxBeats = PREVIEW_MAX_BEATS)
            } else {
                renderLoop(song, stereo, fadeEdges = false)
            }
            rendered && downmixResamplePreview(stereo, outFile) && isPreviewCacheValid(outFile)
        } finally {
            stereo.delete()
        }
    }

    /** Guards against stale preview caches: must be 44.1 kHz mono PCM16. */
    fun isPreviewCacheValid(file: File): Boolean = runCatching {
        if (!file.isFile || file.length() <= 44L) return false
        val head = ByteArray(44)
        file.inputStream().use { input ->
            var read = 0
            while (read < 44) {
                val n = input.read(head, read, 44 - read)
                if (n < 0) return false
                read += n
            }
        }
        val bb = java.nio.ByteBuffer.wrap(head).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val dataBytes = bb.getInt(40)
        String(head, 0, 4, Charsets.US_ASCII) == "RIFF" &&
            String(head, 8, 4, Charsets.US_ASCII) == "WAVE" &&
            bb.getShort(20).toInt() == 1 &&
            bb.getShort(22).toInt() == 1 && // mono
            bb.getInt(24) == PREVIEW_SAMPLE_RATE &&
            bb.getInt(28) == PREVIEW_SAMPLE_RATE * 2 && // byte rate: mono PCM16
            bb.getShort(32).toInt() == 2 && // block align
            bb.getShort(34).toInt() == 16 &&
            dataBytes > 0 &&
            dataBytes % 2 == 0 &&
            file.length() >= 44L + dataBytes.toLong()
    }.getOrDefault(false)

    fun lrcFor(song: TrendingSong): String? {
        val classic = song.classicId?.let { classicById(it) } ?: return song.lyricsLrc
        return classicToLrc(song, classic)
    }

    // ---------------------------------------------------------------------
    // Lane 2: public-domain compositions, re-performed by SwaraLab.
    // The words are centuries-old (Meera, Narsinh Mehta, Purandara Dasa,
    // Bharathiyar, Annamacharya); the arrangement and recording are ours, so
    // every classic is fully ours to distribute — music, words, and voice.
    // ---------------------------------------------------------------------

    data class ClassicNote(val degree: Int, val beats: Double) {
        companion object {
            fun rest(beats: Double) = ClassicNote(degree = -1, beats = beats)
        }
    }

    data class ClassicPhrase(val notes: List<ClassicNote>, val lyric: String)

    data class ClassicSong(
        val id: String,
        val language: String,
        val raga: String,
        val tempoBpm: Int,
        val phrases: List<ClassicPhrase>,
        val introBeats: Int = 4,
    )

    val classics: List<ClassicSong> = listOf(
        ClassicSong(
            id = "vaishnav-janato",
            language = "Gujarati",
            raga = "Kafi",
            tempoBpm = 88,
            phrases = listOf(
                ClassicPhrase(
                    listOf(
                        ClassicNote(0, 0.5), ClassicNote(1, 0.5), ClassicNote(3, 1.0), ClassicNote(5, 1.0),
                        ClassicNote(4, 1.0), ClassicNote(3, 1.0), ClassicNote(2, 1.0), ClassicNote(0, 2.0),
                    ),
                    lyric = "વૈષ્ણવ જન તે તેને કહિયે, જે પીડ પરાયી જાણે રે",
                ),
                ClassicPhrase(
                    listOf(
                        ClassicNote(2, 0.5), ClassicNote(3, 0.5), ClassicNote(5, 1.0), ClassicNote(7, 1.0),
                        ClassicNote(5, 1.0), ClassicNote(4, 1.0), ClassicNote(3, 1.0), ClassicNote(1, 1.0),
                        ClassicNote(0, 2.0),
                    ),
                    lyric = "પરદુઃખે ઉપકાર કરે, તથૈ મા ભાખખે ન રે",
                ),
            ),
        ),
        ClassicSong(
            id = "girdhar-gopal",
            language = "Hindi",
            raga = "Bhairavi",
            tempoBpm = 76,
            phrases = listOf(
                ClassicPhrase(
                    listOf(
                        ClassicNote(0, 1.0), ClassicNote(1, 1.0), ClassicNote(2, 1.0), ClassicNote(3, 1.0),
                        ClassicNote(5, 2.0), ClassicNote(3, 2.0),
                    ),
                    lyric = "मेरे तो गिरधर गोपाल, दूसरो न कोई",
                ),
                ClassicPhrase(
                    listOf(
                        ClassicNote(5, 1.0), ClassicNote(4, 1.0), ClassicNote(3, 1.0), ClassicNote(2, 1.0),
                        ClassicNote(1, 1.0), ClassicNote(0, 3.0),
                    ),
                    lyric = "जो कोई खोजे तो मीरा मन में है",
                ),
            ),
        ),
        ClassicSong(
            id = "bhagyada-lakshmi",
            language = "Kannada",
            raga = "Mohana",
            tempoBpm = 88,
            phrases = listOf(
                ClassicPhrase(
                    listOf(
                        ClassicNote(0, 1.0), ClassicNote(1, 1.0), ClassicNote(2, 2.0), ClassicNote(4, 2.0),
                        ClassicNote(2, 2.0),
                    ),
                    lyric = "ಭಾಗ್ಯದ ಲಕ್ಷ್ಮಿ ಬಾರಮ್ಮ",
                ),
                ClassicPhrase(
                    listOf(
                        ClassicNote(4, 1.0), ClassicNote(5, 1.0), ClassicNote(7, 2.0), ClassicNote(5, 1.0),
                        ClassicNote(4, 1.0), ClassicNote(2, 2.0),
                    ),
                    lyric = "ನಮ್ಮಮ್ಮ ಸೌಭಾಗ್ಯದ ಲಕ್ಷ್ಮಿ ಬಾರಮ್ಮ",
                ),
            ),
        ),
        ClassicSong(
            id = "achamillai",
            language = "Tamil",
            raga = "Major",
            tempoBpm = 96,
            phrases = listOf(
                ClassicPhrase(
                    listOf(
                        ClassicNote(0, 0.5), ClassicNote(2, 0.5), ClassicNote(4, 1.0), ClassicNote(5, 1.0),
                        ClassicNote(4, 1.0), ClassicNote(2, 1.0), ClassicNote(1, 1.0), ClassicNote(0, 2.0),
                    ),
                    lyric = "அச்சமில்லை அச்சமில்லை அச்சம் என்பதில்லையே",
                ),
                ClassicPhrase(
                    listOf(
                        ClassicNote(2, 0.5), ClassicNote(4, 0.5), ClassicNote(5, 1.0), ClassicNote(7, 1.0),
                        ClassicNote(5, 1.0), ClassicNote(4, 1.0), ClassicNote(2, 1.0), ClassicNote(0, 2.0),
                    ),
                    lyric = "உச்சி முடிச்சு வைத்து நான் அடைந்து விட்டேன்",
                ),
            ),
        ),
        ClassicSong(
            id = "kondalalo",
            language = "Telugu",
            raga = "Mohana",
            tempoBpm = 84,
            // Annamacharya pallavi + charanams — enough phrases for a ~45–55s guide take.
            phrases = listOf(
                ClassicPhrase(
                    listOf(
                        ClassicNote(0, 1.0), ClassicNote(1, 1.0), ClassicNote(2, 1.0), ClassicNote(4, 2.0),
                        ClassicNote(2, 2.0), ClassicNote(0, 1.0),
                    ),
                    lyric = "కొండలలో నెలకొన్న కొనేటి రాయడువాడు",
                ),
                ClassicPhrase(
                    listOf(
                        ClassicNote(2, 1.0), ClassicNote(4, 1.0), ClassicNote(5, 1.0), ClassicNote(7, 1.0),
                        ClassicNote(5, 1.0), ClassicNote(4, 1.0), ClassicNote(2, 2.0),
                    ),
                    lyric = "గొలుసుల బాలుడు గొలుసు సిరి ముడులవాడు",
                ),
                ClassicPhrase(
                    listOf(
                        ClassicNote(0, 1.0), ClassicNote(2, 1.0), ClassicNote(4, 1.0), ClassicNote(5, 2.0),
                        ClassicNote(4, 1.0), ClassicNote(2, 1.0), ClassicNote(0, 2.0),
                    ),
                    lyric = "మందార మకరంద మధుపము లైనట్టి వాడు",
                ),
                ClassicPhrase(
                    listOf(
                        ClassicNote(4, 1.0), ClassicNote(5, 1.0), ClassicNote(7, 2.0), ClassicNote(5, 1.0),
                        ClassicNote(4, 1.0), ClassicNote(2, 1.0), ClassicNote(0, 2.0),
                    ),
                    lyric = "కందువ గట్టిన కౌసల్య తనయుడు వాడు",
                ),
                ClassicPhrase(
                    listOf(
                        ClassicNote(0, 1.0), ClassicNote(1, 1.0), ClassicNote(2, 2.0), ClassicNote(4, 2.0),
                        ClassicNote(2, 1.0), ClassicNote(0, 2.0),
                    ),
                    lyric = "అందరికి అందని వాడు అయ్యా అలమేలు మంగ",
                ),
                ClassicPhrase(
                    listOf(
                        ClassicNote(2, 1.0), ClassicNote(4, 1.0), ClassicNote(5, 1.0), ClassicNote(7, 2.0),
                        ClassicNote(5, 1.0), ClassicNote(4, 1.0), ClassicNote(2, 1.0), ClassicNote(0, 2.0),
                    ),
                    lyric = "ఇందిరా పతి వేంకటేశ్వరుడు ఇతడే మాకు",
                ),
            ),
        ),
    )

    fun classicById(id: String): ClassicSong? = classics.firstOrNull { it.id == id }

    fun classicTotalBeats(classic: ClassicSong): Double =
        classic.introBeats + classic.phrases.sumOf { phrase -> phrase.notes.sumOf { it.beats } } + 2.0

    fun classicDurationMs(song: TrendingSong, classic: ClassicSong): Long {
        val beatSec = 60.0 / song.tempoBpm.coerceAtLeast(30)
        return (classicTotalBeats(classic) * beatSec * 1000.0).toLong().coerceAtLeast(4_000L)
    }

    /** Auto-generated timed lyrics: each phrase start becomes an LRC line. */
    fun classicToLrc(song: TrendingSong, classic: ClassicSong): String {
        val beatSec = 60.0 / song.tempoBpm.coerceAtLeast(30)
        val builder = StringBuilder()
        var beat = classic.introBeats.toDouble()
        classic.phrases.forEach { phrase ->
            val ms = (beat * beatSec * 1000.0).toLong()
            val minutes = ms / 60_000
            val seconds = (ms % 60_000) / 1000.0
            builder.append("[%1$02d:%2$04.1f]".format(minutes, seconds)).append(phrase.lyric).append('\n')
            beat += phrase.notes.sumOf { it.beats }
        }
        return builder.toString().trim()
    }

    private fun renderClassic(
        song: TrendingSong,
        classic: ClassicSong,
        outFile: File,
        fadeEdges: Boolean,
        maxBeats: Double = Double.POSITIVE_INFINITY,
    ): Boolean = runCatching {
        val rate = AudioSpec.SAMPLE_RATE_HZ
        val beatSec = 60.0 / song.tempoBpm.coerceAtLeast(30)
        val capped = maxBeats < classicTotalBeats(classic)
        val totalBeatsRendered = min(classicTotalBeats(classic), maxBeats)
        val total = (totalBeatsRendered * beatSec * rate).toInt().coerceAtLeast(rate)
        val tonic = tonicHz(song.keyName)
        val scale = scaleFor(classic.raga)
        val left = FloatArray(total)
        val right = FloatArray(total)

        // Tanpura drone throughout, exactly like the loops.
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

        // Soft pulse on every beat, accented on each phrase start.
        val phraseStartBeats = buildList {
            var b = classic.introBeats.toDouble()
            classic.phrases.forEach { phrase -> add(b); b += phrase.notes.sumOf { it.beats } }
        }
        val totalBeats = totalBeatsRendered.toInt()
        for (beat in 0 until totalBeats) {
            val startSample = (beat * beatSec * rate).toInt()
            val tickSamples = (0.055 * rate).toInt()
            val accent = beat % 4 == 0 || phraseStartBeats.any { it.toInt() == beat }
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

        // Composition melody: each phrase walks the raga with real note lengths.
        var beatCursor = classic.introBeats.toDouble()
        classicLoop@ for (phrase in classic.phrases) {
            for (note in phrase.notes) {
                if (beatCursor >= maxBeats) break@classicLoop
                if (note.degree < 0) {
                    beatCursor += note.beats
                    continue
                }
                val semis = scale[note.degree % scale.size] + 12 * (note.degree / scale.size)
                val hz = tonic * 2.0 * 2.0.pow(semis / 12.0)
                val startSample = (beatCursor * beatSec * rate).toInt()
                val noteSamples = (note.beats * beatSec * rate).toInt().coerceAtLeast(1)
                val releaseSamples = (0.10 * rate).toInt().coerceAtMost(noteSamples / 3)
                for (i in 0 until noteSamples) {
                    val idx = startSample + i
                    if (idx >= total) break
                    val t = i / rate.toDouble()
                    val attack = min(1.0, t / 0.045)
                    val release = min(1.0, (noteSamples - i).toDouble() / releaseSamples.coerceAtLeast(1))
                    val env = attack.coerceIn(0.0, 1.0) * release.coerceIn(0.0, 1.0)
                    val vibrato = 1.0 + 0.004 * sin(2.0 * PI * 5.2 * t)
                    val v = 0.34 * env * sin(2.0 * PI * hz * t * vibrato)
                    left[idx] += v.toFloat()
                    right[idx] += (v * 0.92).toFloat()
                }
                beatCursor += note.beats
            }
        }

        var peak = 1e-6f
        for (i in 0 until total) {
            peak = maxOf(peak, kotlin.math.abs(left[i]), kotlin.math.abs(right[i]))
        }
        val gain = (0.70f / peak).coerceIn(0.2f, 2.4f)
        val fadeSamples = (0.30 * rate).toInt()
        // An excerpt cut mid-phrase needs a gentle tail even in loop previews.
        val applyFades = fadeEdges || capped
        for (i in 0 until total) {
            var g = gain
            if (applyFades) {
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

    /** Renders the backing loop as a 48 kHz stereo 16-bit WAV at [outFile].
     *  [fadeEdges] applies the gentle start/end fades the studio expects; the
     *  Trending preview passes false so the seamless loop has no volume dip. */
    private fun renderLoop(song: TrendingSong, outFile: File, fadeEdges: Boolean): Boolean = runCatching {
        val rate = AudioSpec.SAMPLE_RATE_HZ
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

        // Melody: tile the raga phrase across every beat so longer loops stay melodic.
        val phrase = melodyPhrase(song.raga)
        val melodyBase = tonic * 2.0
        val beatCount = BARS * 4
        for (step in 0 until beatCount) {
            val degree = phrase[step % phrase.size]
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
                // Melody sits above the drone so previews read as a tune, not a tanpura bed.
                val v = 0.34 * env * sin(2.0 * PI * hz * t * vibrato)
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
        // Write only the filled range so trailing allocate() bytes never inflate the file.
        outFile.outputStream().use { it.write(buf.array(), 0, buf.position()) }
    }

    /** Studio beds stay 48 kHz stereo; Trending preview downmixes to 44.1 kHz mono. */
    private fun downmixResamplePreview(stereo48: File, outFile: File): Boolean = runCatching {
        val bytes = stereo48.readBytes()
        if (bytes.size <= 44) return false
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (bb.getInt(24) != AudioSpec.SAMPLE_RATE_HZ || bb.getShort(22).toInt() != 2) return false
        val frames = (bytes.size - 44) / 4
        val mono = FloatArray(frames)
        var o = 44
        for (i in 0 until frames) {
            val l = bb.getShort(o).toInt() / 32768f
            val r = bb.getShort(o + 2).toInt() / 32768f
            mono[i] = ((l + r) * 0.5f).coerceIn(-1f, 1f)
            o += 4
        }
        val outFrames = ((frames.toLong() * PREVIEW_SAMPLE_RATE) / AudioSpec.SAMPLE_RATE_HZ.toLong()).toInt().coerceAtLeast(1)
        val resampled = FloatArray(outFrames)
        val scale = (frames - 1).toDouble().coerceAtLeast(1.0) / (outFrames - 1).coerceAtLeast(1).toDouble()
        for (i in 0 until outFrames) {
            val src = (i * scale).coerceIn(0.0, (frames - 1).toDouble())
            val i0 = src.toInt()
            val i1 = min(i0 + 1, frames - 1)
            val frac = (src - i0).toFloat()
            resampled[i] = mono[i0] * (1f - frac) + mono[i1] * frac
        }
        writeMonoWav16(outFile, resampled, PREVIEW_SAMPLE_RATE)
        outFile.isFile && outFile.length() > 44L
    }.getOrDefault(false)

    private fun writeMonoWav16(outFile: File, samples: FloatArray, rate: Int) {
        val n = samples.size
        val buf = ByteBuffer.allocate(44 + n * 2).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray())
        buf.putInt(36 + n * 2)
        buf.put("WAVE".toByteArray())
        buf.put("fmt ".toByteArray())
        buf.putInt(16)
        buf.putShort(1) // PCM
        buf.putShort(1) // mono
        buf.putInt(rate)
        buf.putInt(rate * 2)
        buf.putShort(2)
        buf.putShort(16)
        buf.put("data".toByteArray())
        buf.putInt(n * 2)
        for (i in 0 until n) {
            buf.putShort((samples[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort())
        }
        outFile.parentFile?.mkdirs()
        outFile.outputStream().use { it.write(buf.array(), 0, buf.position()) }
    }
}
