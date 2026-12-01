package com.hyperboom.ui.overlay

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.*
import org.junit.Test

class EditSelectionRegressionTest {
    private fun values(ranges: Array<IntArray>): Set<Int> =
        ranges.flatMap { (it[0] until it[1]).toList() }.toSet()

    @Test fun repeatedDragsPreserveEarlierSelectionAndRetractFromSnapshot() {
        val base = arrayOf(intArrayOf(0, 2))
        assertEquals(setOf(0, 1, 5, 6, 7), values(EditOps.dragSelectionFromBase(base, 5, 8, false)))
        assertEquals(setOf(0, 1, 5), values(EditOps.dragSelectionFromBase(base, 5, 6, false)))
        assertEquals(setOf(0, 1), values(base))
    }

    @Test fun draggingFromSelectedGlyphDeselectsAndRetractionRestores() {
        val base = arrayOf(intArrayOf(0, 10))
        assertEquals(setOf(0, 1, 6, 7, 8, 9),
            values(EditOps.dragSelectionFromBase(base, 2, 6, true)))
        assertEquals(setOf(0, 1, 3, 4, 5, 6, 7, 8, 9),
            values(EditOps.dragSelectionFromBase(base, 2, 3, true)))
    }

    @Test fun deselectedMiddleGlyphIsExcludedFromCopyDeleteAndReplacement() {
        val base = EditSessionState.start("abcdef", 0)
        val ranges = EditOps.toggleGlyphInSelection(arrayOf(intArrayOf(0, 6)), 2, 3)
        val session = EditOps.updateSelection(base, ranges)
        assertEquals("abdef", EditOps.selectedText(session))
        assertEquals("c", EditOps.deleteBefore(session)!!.text)
        assertEquals("c", EditOps.deleteAfter(session)!!.text)
        assertEquals("Xc", EditOps.insert(session, "X")!!.text)
        val deleted = EditOps.deleteBefore(session)!!
        val undo = EditOps.undoEdit(deleted)!!
        assertEquals("abcdef", undo.text)
        assertEquals(values(ranges), values(undo.selectedRanges!!))
    }

    private fun glyph(index: Int, x: Float, y: Float) =
        EditGlyphRect(Glyph("字", index, index + 1, false), Rect(x, y, x + 20f, y + 30f))

    @Test fun editorFrameUsesTheExactBigBangPaddingAndWidth() {
        val layout = layoutBoomTiles(FloatArray(9) { 30f }, 100f, 37f, 9f, 13.5f, 0f, BooleanArray(9))
        val selected = setOf(3, 7)
        val frame = editSelectionFrame(layout, selected, 100f, SqueezePadPx)!!
        val boxes = layout.boxes.filter { it.index in selected }
        assertEquals(-BG_EXTEND_X_PX, frame.left, 0f)
        assertEquals(SqueezePadPx, boxes.minOf { it.top } - frame.top, 0f)
    }

    /**
     * 底框留白必须跟避让量自洽。
     *
     * 实测：留白写死 104px 时，密度 2.0 上「行距+避让−留白」是 −36px，
     * 邻行会被压进底框里。修法按「行距+避让−安全缝」取留白。
     */
    @Test fun framePaddingNeverExceedsRowGapPlusLift() {
        for (density in listOf(2.0f, 2.75f, 3.0f, 3.25f)) {
            val tile = 37f * density
            val rowGap = 13.5f * density
            val lift = tile * EDIT_ROW_LIFT_FACTOR
            val gap = 3f * density
            val pad = editFramePad(rowGap, lift, gap)
            assertTrue(
                "density=$density pad=$pad 不能让邻行侵入 (rowGap+lift=$rowGap+$lift)",
                pad <= rowGap + lift,
            )
            assertTrue("density=$density 留白也不能缩到 0", pad > 0f)
        }
    }

    @Test fun selectedCharacterHighlightsKeepABigBangGap() {
        // 520dpi：两块相邻中文字符，即使文字放大8%，绿色小块也不黏连。
        val width = 72f
        val gap = 3f * 3.25f
        val left = editVisualRect(Rect(0f, 0f, width, 120f), null, 1f, 0f, 0f, 1.08f)
        val right = editVisualRect(Rect(width + gap, 0f, 2 * width + gap, 120f), null, 1f, 0f, 0f, 1.08f)
        val l = boomTileHighlightRect(editHighlightRect(left, 1.08f))
        val r = boomTileHighlightRect(editHighlightRect(right, 1.08f))
        assertEquals(gap - 2 * RunPadPx / 3f, r.left - l.right, 0.001f)
        assertTrue(r.left > l.right)
    }

    @Test fun shrinkingFrameKeepsRowsApartDuringTheTransition() {
        /* 每行放 2 个字：宽 20 的两个卡 + 一个间距刚好一行。 */
        val layout = layoutBoomTiles(FloatArray(6) { 18f }, 40f, 37f, 3f, 40f, 0f, BooleanArray(6))
        assertEquals(3, layout.rowCount)
        val oldFrame = editSelectionFrame(layout, setOf(1, 4), 40f, 12f)!!
        val shifts = editRowOffsets(layout, setOf(4), List(layout.rowCount) { 0f }, oldFrame, 40f)
        /* 按行取实际盒子的上下沿，而不是按字卡下标。 */
        val rows = layout.boxes.groupBy { it.row }.toSortedMap()
        rows.entries.zipWithNext().forEach { (a, b) ->
            val aBottom = a.value.maxOf { it.bottom } + shifts[a.key]
            val bTop = b.value.minOf { it.top } + shifts[b.key]
            assertTrue("行 ${a.key} 与 ${b.key} 在过渡中不能重叠", aBottom < bTop)
        }
    }

    @Test fun cursorRailReserveKeepsRowsApartWhenItIsUsed() {
        val raw = layoutBoomTiles(FloatArray(6) { 25f }, 80f, 120.25f, 9.75f, 43.875f, 0f, BooleanArray(6))
        val laidOut = editLayoutWithCaretRail(raw, 0, 91f, 26f, 43.875f, 9.75f)
        val firstRowBottom = laidOut.boxes.first().bottom
        val railBottom = firstRowBottom + 26f + 2f + 91f
        val nextTop = laidOut.boxes.first { it.row == 1 }.top
        assertTrue("可点击圆键不能遮住下一行文字", nextTop >= railBottom + 9.75f)
    }

    @Test fun caretUsesInsertionBoundaryOnTheSameDeterministicLayout() {
        val glyphs = splitToGlyphs("abcdef")
        val layout = layoutBoomTiles(FloatArray(6) { 20f }, 70f, 37f, 3f, 13.5f, 0f, BooleanArray(6))
        val rowStart = editCaretGeometry(glyphs, layout, 3)!!
        assertEquals(1, rowStart.row)
        assertEquals(layout.boxes[3].left, rowStart.rect.left, 0f)
        val tail = editCaretGeometry(glyphs, layout, 6)!!
        assertEquals(layout.boxes.last().right, tail.rect.left, 0f)
    }

    @Test fun selectingOneGlyphCoversTheWholeRow() {
        val measured = listOf(glyph(0, 0f, 0f), glyph(1, 25f, 0f), glyph(2, 50f, 40f))
        val rects = editSelectionRects(measured,
            arrayOf(intArrayOf(1, 2)), Offset.Zero, 5f, 200f, 10f)
        assertEquals(listOf(Rect(-10f, -5f, 210f, 35f)), rects)
    }

    @Test fun selectingSecondRowKeepsFirstRowAndDeselectingShrinksBackground() {
        val measured = listOf(glyph(0, 40f, 100f), glyph(1, 65f, 100f), glyph(2, 40f, 140f))
        val ranges = arrayOf(intArrayOf(0, 1), intArrayOf(2, 3))
        assertEquals(listOf(Rect(-10f, -5f, 210f, 75f)),
            editSelectionRects(measured, ranges, Offset(40f, 100f), 5f, 200f, 10f))
        val remaining = EditOps.toggleGlyphInSelection(ranges, 0, 1)
        assertEquals(listOf(Rect(-10f, 35f, 210f, 75f)),
            editSelectionRects(measured, remaining, Offset(40f, 100f), 5f, 200f, 10f))
        assertTrue(editSelectionRects(measured, emptyArray(), Offset.Zero, 5f, 200f, 10f).isEmpty())
    }
}
