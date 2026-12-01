package com.hyperboom.ui.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 编辑页逐字切块。
 *
 * 参考图要求「所有字都拆成单字词块」，所以切块规则是这个界面的地基：
 * 切错一个，光标位置、选中范围、删除粒度全跟着错。
 */
class SplitToGlyphsTest {

    @Test
    fun splitsEveryCharacterIndividually() {
        val g = splitToGlyphs("abc")
        assertEquals(3, g.size)
        assertEquals(listOf("a", "b", "c"), g.map { it.text })
        assertEquals(0, g[0].start)
        assertEquals(1, g[0].end)
        assertEquals(2, g[2].start)
        assertEquals(3, g[2].end)
    }

    @Test
    fun chineseCharactersAreSingleGlyphs() {
        val g = splitToGlyphs("大爆炸")
        assertEquals(3, g.size)
        assertEquals(listOf("大", "爆", "炸"), g.map { it.text })
    }

    /** emoji 是两个 char，必须当成**一个**字块，否则会劈开代理对。 */
    @Test
    fun emojiStaysOneGlyph() {
        val g = splitToGlyphs("a\uD83D\uDE00b")
        assertEquals(3, g.size)
        assertEquals("a", g[0].text)
        assertEquals("\uD83D\uDE00", g[1].text)
        assertEquals("b", g[2].text)
        /* emoji 占两个 char：start=1, end=3 */
        assertEquals(1, g[1].start)
        assertEquals(3, g[1].end)
    }

    @Test
    fun emptyTextProducesNoGlyphs() {
        assertTrue(splitToGlyphs("").isEmpty())
    }

    @Test
    fun spansCoverWholeTextWithoutGaps() {
        val text = "ab中文\uD83D\uDE00."
        val g = splitToGlyphs(text)
        assertEquals(0, g.first().start)
        assertEquals(text.length, g.last().end)
        for (i in 0 until g.size - 1) {
            assertEquals("gap at $i", g[i].end, g[i + 1].start)
        }
    }

    /** 标点要能和正文区分（参考图里标点块底色不同）。 */
    @Test
    fun punctuationAndSpacesAreFlagged() {
        val g = splitToGlyphs("a .b")
        assertFalse(g[0].punctuation)  // a
        assertTrue(g[1].punctuation)   // 空格
        assertTrue(g[2].punctuation)   // .
        assertFalse(g[3].punctuation)  // b
    }
}
