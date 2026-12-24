package com.swaralab.domain

import com.swaralab.domain.audio.LrcParser
import com.swaralab.domain.model.LyricAlignment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LrcParserTest {
    @Test
    fun parsesTimestampsMetadataAndEndTimes() {
        val raw = """
            [ti:Evening Raga]
            [ar:SwaraLab]
            [00:12.50] First line
            [00:18.250] Second line
            [01:02] Third line
        """.trimIndent()

        assertTrue(LrcParser.looksLikeLrc(raw))
        val sheet = LrcParser.parseToSheet(raw)
        assertEquals(LyricAlignment.USER_SYNCED, sheet.alignment)
        assertEquals(3, sheet.lines.size)

        assertEquals("First line", sheet.lines[0].text)
        assertEquals(12_500L, sheet.lines[0].startMs)
        assertEquals(18_250L, sheet.lines[0].endMs)

        assertEquals("Second line", sheet.lines[1].text)
        assertEquals(18_250L, sheet.lines[1].startMs)
        assertEquals(62_000L, sheet.lines[1].endMs)

        assertEquals("Third line", sheet.lines[2].text)
        assertEquals(62_000L, sheet.lines[2].startMs)
        assertNull(sheet.lines[2].endMs)
    }

    @Test
    fun expandsMultiTimestampChorusLinesAndSortsChronologically() {
        val raw = """
            [00:05.00][00:25.00] Chorus hook
            [00:12.00] Verse line
        """.trimIndent()

        val sheet = LrcParser.parseToSheet(raw)
        assertEquals(listOf("Chorus hook", "Verse line", "Chorus hook"), sheet.lines.map { it.text })
        assertEquals(listOf(5_000L, 12_000L, 25_000L), sheet.lines.map { it.startMs })
    }

    @Test
    fun plainTextIsNotDetectedAsLrc() {
        val plain = "Just normal lyrics\nWithout any timestamps"
        assertFalse(LrcParser.looksLikeLrc(plain))
        val sheet = LrcParser.parseToSheet(plain)
        assertTrue(sheet.lines.isEmpty())
        assertEquals(LyricAlignment.NONE, sheet.alignment)
    }
}
