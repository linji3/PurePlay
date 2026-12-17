package com.pureplay.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsManagerTest {

    @Test
    fun parseLrc_handlesMultipleTimestampsOffsetAndEnhancedTags() {
        val raw = """
            [ti:Test Song]
            [offset:500]
            [00:01.00][00:10.50]Hello <00:01.20>world
            [00:02.123]Second line
            [00:03.5]Third line

        """.trimIndent()

        val lines = LyricsManager.parseLrc(raw)
        assertEquals(4, lines.size)
        assertEquals(LyricLine(1500L, "Hello world"), lines[0])
        assertEquals(LyricLine(2623L, "Second line"), lines[1])
        assertEquals(LyricLine(4000L, "Third line"), lines[2])
        assertEquals(LyricLine(11000L, "Hello world"), lines[3])
    }

    @Test
    fun parseLrc_keepsPlainTextWhenNoTimestamps() {
        val lines = LyricsManager.parseLrc("first line\nsecond line")
        assertEquals(2, lines.size)
        assertEquals(-1L, lines[0].timeMs)
        assertEquals("first line", lines[0].text)
        assertEquals("second line", lines[1].text)
    }

    @Test
    fun parseLrc_returnsEmptyForBlankInput() {
        assertTrue(LyricsManager.parseLrc("   \n\t").isEmpty())
    }

    @Test
    fun findActiveLineIndex_usesBinarySearch() {
        val lines = listOf(
            LyricLine(1000L, "a"),
            LyricLine(2000L, "b"),
            LyricLine(3000L, "c")
        )
        assertEquals(-1, LyricsManager.findActiveLineIndex(lines, 500L))
        assertEquals(0, LyricsManager.findActiveLineIndex(lines, 1000L))
        assertEquals(1, LyricsManager.findActiveLineIndex(lines, 2500L))
        assertEquals(2, LyricsManager.findActiveLineIndex(lines, 9999L))
        assertEquals(-1, LyricsManager.findActiveLineIndex(emptyList(), 1000L))
    }
}
