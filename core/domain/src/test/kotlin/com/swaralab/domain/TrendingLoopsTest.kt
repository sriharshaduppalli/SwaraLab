package com.swaralab.domain

import com.swaralab.domain.audio.TrendingLoops
import com.swaralab.domain.audio.TrendingManifestParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

class TrendingLoopsTest {
    @Test
    fun catalogCoversIndianLanguagesWithUniqueIds() {
        val ids = TrendingLoops.catalog.map { it.id }
        assertTrue("catalog should have a wide language spread", ids.size >= 18)
        assertEquals("song ids must be unique", ids.size, ids.distinct().size)
        val languages = TrendingLoops.catalog.map { it.language }.toSet()
        assertTrue("Hindi loop missing", "Hindi" in languages)
        assertTrue("Telugu loop missing", "Telugu" in languages)
        assertTrue("Tamil loop missing", "Tamil" in languages)
        assertTrue("Kannada loop missing", "Kannada" in languages)
        assertTrue("Malayalam loop missing", "Malayalam" in languages)
        assertTrue("Bengali loop missing", "Bengali" in languages)
        assertTrue("Marathi loop missing", "Marathi" in languages)
        assertTrue("Punjabi loop missing", "Punjabi" in languages)
        TrendingLoops.catalog.forEach { song ->
            assertTrue("tempo sane for ${song.id}", song.tempoBpm in 40..180)
            assertTrue("license badge required for ${song.id}", song.license.isNotBlank())
            assertTrue(
                "duration should be a loop-sized take for ${song.id}",
                TrendingLoops.durationMs(song) in 8_000L..120_000L,
            )
        }
    }

    @Test
    fun renderedLoopIsValidNonSilentStereoWav() {
        val dir = Files.createTempDirectory("trending-loops").toFile()
        try {
            val song = TrendingLoops.catalog.first()
            val out = File(dir, "loop.wav")
            assertTrue("render should succeed", TrendingLoops.render(song, out))
            val bytes = out.readBytes()
            assertTrue("wav header present", bytes.size > 44L)
            val expectedBytes = 44L + TrendingLoops.durationMs(song) * 48L * 4L
            val tolerance = 0.6 * 48_000 * 4
            assertTrue(
                "length should match ${song.tempoBpm} BPM loop, bytes=${bytes.size} expected=$expectedBytes",
                kotlin.math.abs(bytes.size - expectedBytes) < tolerance,
            )
            val pcm = ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(ByteOrder.LITTLE_ENDIAN)
            var peak = 0
            var i = 0
            while (i < bytes.size - 44) {
                val sample = kotlin.math.abs(pcm.short.toInt())
                if (sample > peak) peak = sample
                i += 800 // sample sparsely; still proves the audio is not silence
            }
            assertTrue("loop must carry real audio, peak=$peak", peak > 2_000)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun publicDomainClassicsRenderWithTimedLyrics() {
        val dir = Files.createTempDirectory("classics").toFile()
        try {
            assertTrue("should ship several classics", TrendingLoops.classics.size >= 5)
            TrendingLoops.classics.forEach { classic ->
                assertTrue("every classic needs lyrics", classic.phrases.all { it.lyric.isNotBlank() })
                assertTrue(
                    "every classic phrase needs notes",
                    classic.phrases.all { it.notes.isNotEmpty() && it.notes.sumOf { n -> n.beats } > 0.0 },
                )
            }
            val song = TrendingLoops.catalog.first { it.classicId != null }
            val out = File(dir, "classic.wav")
            assertTrue("classic should render", TrendingLoops.render(song, out))
            val expected = 44L + TrendingLoops.durationMs(song) * 48L * 4L
            assertTrue(
                "classic length should match its phrase beats, bytes=${out.length()} expected=$expected",
                kotlin.math.abs(out.length() - expected) < 0.6 * 48_000 * 4,
            )
            val lrc = TrendingLoops.lrcFor(song)
            assertTrue("classic must produce an LRC sheet", lrc != null && lrc.isNotBlank())
            val lines = lrc!!.lines().filter { it.isNotBlank() }
            assertEquals("one LRC line per phrase", song.let { TrendingLoops.classicById(it.classicId!!) }!!.phrases.size, lines.size)
            assertTrue("LRC lines must carry a timestamp + words", lines.all { it.startsWith("[") && it.contains("]") && it.substringAfter(']').isNotBlank() })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun previewVariantSkipsTheEdgeFadesForSeamlessLooping() {
        val dir = Files.createTempDirectory("trending-preview").toFile()
        try {
            val song = TrendingLoops.catalog.first()
            val faded = File(dir, "faded.wav")
            val sharp = File(dir, "preview.wav")
            assertTrue(TrendingLoops.render(song, faded, fadeEdges = true))
            assertTrue(TrendingLoops.render(song, sharp, fadeEdges = false))
            assertEquals("both variants are the same length", faded.length(), sharp.length())
            val fadedOpen = rmsOfFirstQuarterSecond(faded)
            val sharpOpen = rmsOfFirstQuarterSecond(sharp)
            assertTrue(
                "unfaded opening should be materially louder, faded=$fadedOpen sharp=$sharpOpen",
                sharpOpen > fadedOpen * 1.6f,
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun teluguPreviewsStayRealtimeNotHalfSpeed() {
        val dir = File("build/preview-check").also {
            it.mkdirs()
            it.listFiles()?.forEach { child -> child.delete() }
        }
        val telugu = TrendingLoops.catalog.filter { it.language == "Telugu" }
        assertTrue("expected bundled Telugu practice/guide songs", telugu.size >= 3)
        telugu.forEach { song ->
            val out = File(dir, "${song.id}.wav")
            assertTrue("preview should render for ${song.id}", TrendingLoops.renderPreview(song, out))
            assertTrue("preview must validate for ${song.id}", TrendingLoops.isPreviewCacheValid(out))
            val bytes = out.readBytes()
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(
                "preview sample rate must be 44.1 kHz for ${song.id}",
                TrendingLoops.PREVIEW_SAMPLE_RATE,
                bb.getInt(24),
            )
            assertEquals("preview must be mono for ${song.id}", 1, bb.getShort(22).toInt())
            assertEquals(
                "byte rate must match mono PCM16 for ${song.id}",
                TrendingLoops.PREVIEW_SAMPLE_RATE * 2,
                bb.getInt(28),
            )
            val dataBytes = bb.getInt(40)
            val durationMs = (dataBytes * 1000L) / (TrendingLoops.PREVIEW_SAMPLE_RATE.toLong() * 2L)
            // Half-speed bug would make wall-clock twice the PCM duration; we assert
            // PCM duration itself matches the song tempo (within a beat).
            val expectedMs = if (song.classicId != null) {
                val classic = TrendingLoops.classicById(song.classicId!!)!!
                val beats = minOf(TrendingLoops.classicTotalBeats(classic), TrendingLoops.PREVIEW_MAX_BEATS)
                (beats * 60_000.0 / song.tempoBpm).toLong()
            } else {
                TrendingLoops.durationMs(song)
            }
            assertTrue(
                "PCM duration must match tempo for ${song.id}: got=${durationMs}ms expected≈${expectedMs}ms",
                kotlin.math.abs(durationMs - expectedMs) < 800L,
            )
            assertTrue(
                "duration must be song-length, not a short sting, for ${song.id}: ${durationMs}ms",
                durationMs >= 30_000L,
            )
            println("TELUGU_PREVIEW ${song.id} ${durationMs}ms ${out.absolutePath}")
        }
    }

    @Test
    fun classicPreviewIsAShortExcerptAndValidatedCachesAreTrusted() {
        val dir = Files.createTempDirectory("trending-preview-cap").toFile()
        try {
            val song = TrendingLoops.catalog.first { it.classicId != null }
            val full = File(dir, "full.wav")
            val excerpt = File(dir, "excerpt.wav")
            assertTrue("full classic should render", TrendingLoops.render(song, full))
            assertTrue("preview excerpt should render", TrendingLoops.renderPreview(song, excerpt))

            val fullBeats = TrendingLoops.classicById(song.classicId!!)!!
                .let { TrendingLoops.classicTotalBeats(it) }
            if (fullBeats > TrendingLoops.PREVIEW_MAX_BEATS) {
                assertTrue(
                    "preview must be much shorter than the full classic, full=${full.length()} excerpt=${excerpt.length()}",
                    excerpt.length() < full.length() / 2,
                )
            }
            // Excerpt is a valid 48 kHz stereo PCM16 cache the route can reuse.
            assertTrue("preview cache must validate", TrendingLoops.isPreviewCacheValid(excerpt))
            excerpt.writeBytes("not a wav".toByteArray())
            assertTrue("garbage must not validate", !TrendingLoops.isPreviewCacheValid(excerpt))
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun rmsOfFirstQuarterSecond(file: File): Double {
        val bytes = file.readBytes()
        val pcm = ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(ByteOrder.LITTLE_ENDIAN)
        val frames = minOf(12_000, (bytes.size - 44) / 4)
        var sum = 0.0
        for (i in 0 until frames) {
            val l = pcm.short.toDouble() / 32768.0
            val r = pcm.short.toDouble() / 32768.0
            sum += l * l + r * r
        }
        return kotlin.math.sqrt(sum / (frames * 2))
    }

    @Test
    fun manifestEntriesWithoutAudioUrlsFallBackToSynthCatalog() {
        val manifest = TrendingManifestParser.parse(
            """
            {"version":1,"songs":[
              {"id":"yaman-night","title":"Yaman Night Loop","language":"Hindustani"},
              {"id":"pd-hindi-1948","title":"PD Hindi Classic","language":"Hindi","year":1948,
               "license":"Public Domain (recording published 1948)",
               "audioUrl":"https://archive.org/download/item/file.mp3",
               "sourcePage":"https://archive.org/details/item"}
            ]}
            """.trimIndent(),
        )
        assertEquals(2, manifest.size)
        val synth = TrendingLoops.byId("yaman-night")
        assertEquals("Yaman Night Loop", synth?.title)
        assertTrue(synth?.isRemote == false)
        val remote = manifest.first { it.id == "pd-hindi-1948" }
        assertTrue("remote entry should stream", remote.isRemote)
        assertEquals(1948, remote.year)
    }
}
