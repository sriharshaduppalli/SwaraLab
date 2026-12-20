package com.swaralab.domain

import com.swaralab.domain.audio.TrendingManifestParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrendingManifestTest {
    @Test
    fun parsesOpenLicenseEntriesAndIgnoresUnknownFields() {
        val songs = TrendingManifestParser.parse(
            """
            {"version":1,"futureField":true,"songs":[
              {"id":"pd-telugu-1950","title":"Old Telugu Classic","artist":"Unknown 78rpm artist",
               "language":"Telugu","year":1950,
               "license":"Public Domain (recording published 1950)",
               "audioUrl":"https://archive.org/download/78_telugu/track.mp3",
               "sourcePage":"https://archive.org/details/78_telugu",
               "lyricsLrcUrl":"https://example.com/lyrics.lrc","blurb":"era classic"},
              {"id":"cc-indie","title":"CC Indie Track","language":"Hindi",
               "license":"CC-BY 4.0","audioUrl":"https://example.com/song.mp3"}
            ]}
            """.trimIndent(),
        )
        assertEquals(2, songs.size)
        val telugu = songs[0]
        assertEquals("Old Telugu Classic", telugu.title)
        assertEquals("Telugu", telugu.language)
        assertEquals(1950, telugu.year)
        assertTrue(telugu.isRemote)
        val indie = songs[1]
        assertEquals("CC-BY 4.0", indie.license)
        assertEquals(90, indie.tempoBpm)
        assertEquals("C", indie.keyName)
    }

    @Test
    fun cleartextAudioAndLyricsUrlsAreDropped() {
        val songs = TrendingManifestParser.parse(
            """
            {"version":1,"songs":[
              {"id":"plain","title":"Plain HTTP","license":"CC0",
               "audioUrl":"http://example.com/song.mp3","lyricsLrcUrl":"http://example.com/a.lrc"}
            ]}
            """.trimIndent(),
        )
        assertEquals(1, songs.size)
        assertEquals(null, songs[0].audioUrl)
        assertEquals(null, songs[0].lyricsLrcUrl)
    }

    @Test
    fun malformedManifestsYieldEmptyListInsteadOfCrashing() {
        assertTrue(TrendingManifestParser.parse("").isEmpty())
        assertTrue(TrendingManifestParser.parse("not json at all").isEmpty())
        assertTrue(TrendingManifestParser.parse("{\"songs\":\"not-a-list\"}").isEmpty())
        assertTrue(TrendingManifestParser.parse("{\"songs\":[{\"title\":\"missing id\"}]}").isEmpty())
    }
}
