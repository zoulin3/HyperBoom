package com.hyperboom.capture.ocr

import com.hyperboom.capture.CaptureBounds as B
import com.hyperboom.capture.ocr.OcrTextSelector.Line
import org.junit.Assert.*
import org.junit.Test

class OcrTextSelectorTest {
    private fun line(text: String, l: Int, t: Int, r: Int, b: Int) = Line(text, B(l, t, r, b), 0.9f)
    private fun select(lines: List<Line>, x: Float = 100f, y: Float = 115f, density: Float = 1f, image: Boolean = false) =
        OcrTextSelector.select(lines, x, y, density, image)
    private val paragraph = listOf(
        line("第一行正文", 20, 100, 300, 130),
        line("第二行正文", 20, 140, 300, 170),
        line("第三行正文", 20, 180, 300, 210),
    )

    @Test fun nearestParagraphKeepsItsOwnThreeLines() {
        assertEquals("第一行正文\n第二行正文\n第三行正文", select(paragraph)!!.text)
    }
    @Test fun remoteButtonIsNotMergedIntoParagraph() {
        val r = select(paragraph + line("发送", 20, 500, 150, 540))!!
        assertFalse(r.text.contains("发送"))
    }
    @Test fun sameYDifferentColumnUsesHorizontalDistanceToo() {
        val a = line("左列", 0, 100, 200, 130)
        val b = line("右列", 600, 100, 800, 130)
        assertEquals("右列", select(listOf(a, b), x = 650f)!!.text)
    }
    @Test fun blankPointCannotSubstituteDistantUiText() {
        assertNull(select(listOf(line("工具栏", 20, 0, 300, 30)), y = 800f))
    }
    @Test fun confirmedPictureMayContainWhitespaceAwayFromCaption() {
        assertEquals("图片内的文字", select(listOf(line("图片内的文字", 20, 0, 300, 30)), y = 800f, image = true)!!.text)
    }
    @Test fun blankPictureHasNoTextResult() {
        assertNull(select(emptyList(), image = true))
    }
    @Test fun symbolsAndEmptyRowsAreRemovedBeforeAnchorCalculation() {
        val rows = listOf(line("···", 20, 50, 300, 80), line("  第一行  ", 20, 100, 300, 130), line("第二行", 20, 140, 300, 170))
        val r = select(rows, y = 150f)!!
        assertEquals("第一行\n第二行", r.text)
        assertEquals(4, r.anchorOffset)
        assertEquals(4, OcrTextSelector.anchorOffset(r.lines, 100f, 150f))
    }
    @Test fun anchorCountsDisplayedPrecedingRowsExactly() {
        val r = select(paragraph, y = 190f)!!
        assertEquals(12, r.anchorOffset)
        /*
         * 第三行起点是 12（前两行各 5 字 + 换行）。触点 x=100 落在该行
         * 20..300 的 0.2857 处，行内 5 个字 → 第 1 个字（0 起算），
         * 所以最终 12 + 1 = 13。
         *
         * 旧断言是 12：那时 anchorOffset 只给**行首下标**，
         * 意味着"按在这一行的任何位置，标记都钉在这行开头" ——
         * 正是用户报的"指纹和实际长按位置不符"。
         */
        assertEquals(13, OcrTextSelector.anchorOffset(r.lines, 100f, 190f))
    }

    @Test fun anchorFollowsHorizontalPositionWithinTheLine() {
        /* 同一行，左中右三个位置必须得到三个不同的下标。 */
        val rows = listOf(line("一二三四五六", 0, 0, 600, 40))
        val left = OcrTextSelector.anchorOffset(rows, 10f, 20f)
        val middle = OcrTextSelector.anchorOffset(rows, 300f, 20f)
        val right = OcrTextSelector.anchorOffset(rows, 590f, 20f)
        assertEquals(0, left)
        assertEquals(3, middle)
        assertEquals(5, right)
        /* 越界触点夹在本行内，不会跑到别的行去。 */
        assertEquals(5, OcrTextSelector.anchorOffset(rows, 5_000f, 20f))
        assertEquals(0, OcrTextSelector.anchorOffset(rows, -5_000f, 20f))
    }
    @Test fun actualCropOriginIsTranslatedBeforeSelector() {
        val cropLeft = 200f
        val cropTop = 300f
        val r = select(paragraph, x = 300f - cropLeft, y = 490f - cropTop)!!
        assertEquals(2, r.anchorLine)
        assertEquals(12, r.anchorOffset)
    }
    @Test fun anchorDoesNotRegroupUsingDifferentDensity() {
        val rows = listOf(line("第一行", 0, 0, 150, 20), line("第二行", 0, 55, 150, 75))
        val r = select(rows, x = 20f, y = 65f, density = 4f)!!
        assertEquals(2, r.lines.size)
        assertEquals(4, OcrTextSelector.anchorOffset(r.lines, 20f, 65f))
    }
    @Test fun sameRowFragmentsWithSmallGapCanMerge() {
        val rows = listOf(line("Hello", 20, 100, 140, 130), line("world", 150, 100, 280, 130))
        assertEquals(2, select(rows)!!.lines.size)
    }
    @Test fun invalidPointProducesNoSelection() {
        assertNull(select(paragraph, x = Float.NaN))
    }
    @Test fun realFilenameTextFromPixelsIsNotAForbiddenWord() {
        assertEquals("photo.jpg", select(listOf(line("photo.jpg", 20, 100, 300, 130)))!!.text)
    }
    @Test fun retainedReadingOrderMatchesDisplayedText() {
        val rows = listOf(line("先读右列", 600, 100, 800, 130), line("另一列", 20, 100, 300, 130))
        val r = select(rows, x = 650f)!!
        assertEquals("先读右列", r.text)
        assertEquals(0, r.anchorOffset)
    }

    @Test
    fun whitespaceBetweenLinesStillPicksTheNearestParagraph() {
        // 触点正压在两行之间（y=135 落在 130..140 的空隙里），旧实现直接判没命中。
        val hit = select(paragraph, x = 150f, y = 135f)
        assertNotNull("行间空白必须能取到最近的一段（美团这类卡片行距大，否则永远取不到词）", hit)
        assertTrue(hit!!.text.contains("第一行") || hit.text.contains("第二行"))
    }

    @Test
    fun textManyLinesAwayIsStillRejected() {
        // 文字在 400px 以外：这不是"手压在行间"，而是压根没按在这段话上。
        val far = listOf(line("远处正文", 20, 1000, 300, 1030))
        assertNull(select(far, x = 150f, y = 100f))
    }
}
