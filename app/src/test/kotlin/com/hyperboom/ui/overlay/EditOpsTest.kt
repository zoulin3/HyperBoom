package com.hyperboom.ui.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 移植自 NovaText 的编辑算法。
 *
 * ## 与原版的一致性
 *
 * 每条用例对应 `BoomChipPage` 里的一段行为。原版是 Java + 私有方法，
 * 这里抽成纯函数后可以逐条验证同样的语义：
 *
 * | 用例 | 原版位置 |
 * |---|---|
 * | 文本没变不产生历史 | `applyEditText` 的 `if (previousText.equals(text)) return false` |
 * | 撤销把当前状态推进 redo | `undoEdit` 的 `appendHistorySnapshot(redo, ...)` |
 * | 新编辑清空 redo | `applyEditText` 传 `new EditHistorySnapshot[0]` |
 * | 光标不压栈 | `updateEditCursorOffset` 不动 history |
 * | 代理对不可劈开 | `clampEditOffset` 的 surrogate 检查 |
 * | CRLF 不可停在中间 | `clampEditOffset` 的 `\r\n` 检查 |
 */
class EditOpsTest {

    private fun s(text: String, cursor: Int = 0) = EditSessionState.start(text, cursor)

    // ------------------------------------------------------------ applyEditText

    @Test
    fun unchangedTextProducesNoState() {
        val base = s("abc")
        assertNull(EditOps.applyEditText(base, "abc", 1))
    }

    @Test
    fun blockedByGuardProducesNoState() {
        assertNull(EditOps.applyEditText(s("abc"), "abcd", 4, canModify = false))
    }

    @Test
    fun editPushesPreviousStateIntoUndo() {
        val next = EditOps.applyEditText(s("abc", 3), "abcd", 4)
        assertNotNull(next)
        assertEquals("abcd", next!!.text)
        assertEquals(1, next.getUndoSnapshots().size)
        assertEquals("abc", next.getUndoSnapshots()[0].text)
    }

    @Test
    fun editClearsRedoStack() {
        /* 光标放在末尾，插入才是追加语义（s("a") 默认光标在 0）。 */
        val typed = EditOps.insert(s("a", 1), "b")!!
        val undone = EditOps.undoEdit(typed)!!
        assertTrue(undone.getRedoSnapshots().isNotEmpty())
        val diverged = EditOps.insert(undone, "c")!!
        assertTrue(diverged.getRedoSnapshots().isEmpty())
        assertEquals("ac", diverged.text)
    }

    // ------------------------------------------------------------ 撤销 / 重做

    @Test
    fun undoRestoresTextAndCursor() {
        val typed = EditOps.insert(s("abc", 3), "de")!!
        assertEquals("abcde", typed.text)
        val back = EditOps.undoEdit(typed)!!
        assertEquals("abc", back.text)
        assertEquals(3, back.cursorOffset)
    }

    @Test
    fun undoPutsCurrentStateIntoRedo() {
        val typed = EditOps.insert(s("abc", 3), "de")!!
        val back = EditOps.undoEdit(typed)!!
        assertEquals(1, back.getRedoSnapshots().size)
        assertEquals("abcde", back.getRedoSnapshots()[0].text)
    }

    @Test
    fun redoReappliesChange() {
        val typed = EditOps.insert(s("abc", 3), "de")!!
        val back = EditOps.undoEdit(typed)!!
        val again = EditOps.redoEdit(back)!!
        assertEquals("abcde", again.text)
        assertEquals(5, again.cursorOffset)
    }

    @Test
    fun undoOnFreshSessionReturnsNull() {
        assertNull(EditOps.undoEdit(s("abc")))
    }

    @Test
    fun redoOnFreshSessionReturnsNull() {
        assertNull(EditOps.redoEdit(s("abc")))
    }

    // ------------------------------------------------------------ 光标

    @Test
    fun cursorMoveDoesNotPushHistory() {
        val base = s("abcdef", 2)
        val moved = EditOps.updateCursorOffset(base, 4)!!
        assertEquals(4, moved.cursorOffset)
        assertTrue(moved.getUndoSnapshots().isEmpty())
    }

    @Test
    fun sameCursorMoveProducesNoState() {
        assertNull(EditOps.updateCursorOffset(s("abc", 2), 2))
    }

    @Test
    fun cursorClampsToBounds() {
        assertEquals(0, EditOps.clampEditOffset("abc", -5))
        assertEquals(3, EditOps.clampEditOffset("abc", 99))
    }

    /** 光标不能停在代理对中间。 */
    @Test
    fun cursorCannotSitInsideSurrogatePair() {
        val text = "a\uD83D\uDE00b"
        /* 下标 2 正好在 emoji 的两个 char 之间，应收回到 1。 */
        assertEquals(1, EditOps.clampEditOffset(text, 2))
    }

    /** 光标不能停在 CRLF 的 \r 与 \n 之间。 */
    @Test
    fun cursorCannotSitBetweenCrLf() {
        val text = "a\r\nb"
        assertEquals(1, EditOps.clampEditOffset(text, 2))
    }

    // ------------------------------------------------------------ 插入 / 删除

    @Test
    fun insertAtCursor() {
        val r = EditOps.insert(s("abc", 1), "X")!!
        assertEquals("aXbc", r.text)
        assertEquals(2, r.cursorOffset)
    }

    @Test
    fun insertReplacesSelection() {
        val sel = EditOps.updateSelection(s("abcdef"), arrayOf(intArrayOf(1, 4)))
        val r = EditOps.insert(sel, "XY")!!
        assertEquals("aXYef", r.text)
        assertEquals(3, r.cursorOffset)
    }

    @Test
    fun insertRespectsMaxChars() {
        val base = "字".repeat(EditSessionState.MAX_CHARS - 1)
        val r = EditOps.insert(s(base, base.length), "多余")!!
        assertEquals(EditSessionState.MAX_CHARS, r.text.length)
    }

    @Test
    fun insertWhenFullReturnsNull() {
        val full = "字".repeat(EditSessionState.MAX_CHARS)
        assertNull(EditOps.insert(s(full, full.length), "x"))
    }

    @Test
    fun deleteBeforeRemovesOneCodePoint() {
        val r = EditOps.deleteBefore(s("abc", 2))!!
        assertEquals("ac", r.text)
        assertEquals(1, r.cursorOffset)
    }

    @Test
    fun deleteBeforeEmojiRemovesWholeChar() {
        val text = "a\uD83D\uDE00"
        val r = EditOps.deleteBefore(s(text, text.length))!!
        assertEquals("a", r.text)
    }

    @Test
    fun deleteAfterEmojiRemovesWholeChar() {
        val text = "\uD83D\uDE00b"
        val r = EditOps.deleteAfter(s(text, 0))!!
        assertEquals("b", r.text)
    }

    @Test
    fun deleteBeforeAtStartIsNoop() {
        assertNull(EditOps.deleteBefore(s("abc", 0)))
    }

    @Test
    fun deleteWithSelectionRemovesRange() {
        val sel = EditOps.updateSelection(s("abcdef", 0), arrayOf(intArrayOf(2, 5)))
        val r = EditOps.deleteBefore(sel)!!
        assertEquals("abf", r.text)
        assertEquals(2, r.cursorOffset)
    }

    // ------------------------------------------------------------ 选区

    @Test
    fun selectAllCoversText() {
        val r = EditOps.selectAll(s("abcdef"))
        assertEquals(0 to 6, EditOps.activeRange(r))
    }

    @Test
    fun selectAllOnEmptyKeepsSession() {
        val empty = s("")
        assertEquals(empty, EditOps.selectAll(empty))
    }

    @Test
    fun selectedTextReturnsRange() {
        val sel = EditOps.updateSelection(s("abcdef"), arrayOf(intArrayOf(1, 4)))
        assertEquals("bcd", EditOps.selectedText(sel))
    }

    @Test
    fun hasEditSelectionDetectsRange() {
        assertFalse(s("abc").hasEditSelection())
        assertTrue(EditOps.updateSelection(s("abc"), arrayOf(intArrayOf(0, 2))).hasEditSelection())
    }

    @Test
    fun collapsedSelectionIsNotASelection() {
        assertFalse(EditOps.updateSelection(s("abc"), arrayOf(intArrayOf(1, 1))).hasEditSelection())
    }

    // ------------------------------------------------------------ 兼容性

    /** 老格式（纯文本历史）要能被读出来。 */
    @Test
    fun legacyTextHistoryUpgradesToSnapshots() {
        val legacy = EditSessionState(
            originalText = "abc",
            text = "abcd",
            cursorOffset = 4,
            selectedRanges = null,
            undoHistory = arrayOf("abc"),
            redoHistory = emptyArray(),
        )
        val snaps = legacy.getUndoSnapshots()
        assertEquals(1, snaps.size)
        assertEquals("abc", snaps[0].text)
    }

    /** 新格式构造后，老的文本数组字段也要有值。 */
    @Test
    fun snapshotsProduceLegacyTextFields() {
        val modern = EditSessionState.fromSnapshots(
            originalText = "abc",
            text = "abcd",
            cursorOffset = 4,
            selectedRanges = null,
            undoSnapshots = arrayOf(EditHistorySnapshot("abc", 3, null)),
            redoSnapshots = emptyArray(),
        )
        assertEquals(1, modern.undoHistory.size)
        assertEquals("abc", modern.undoHistory[0])
    }

    /** 快照是深拷贝：改一个不能影响另一个。 */
    @Test
    fun snapshotsAreDeepCopied() {
        val ranges = arrayOf(intArrayOf(1, 2))
        val snap = EditHistorySnapshot("ab", 1, ranges)
        val copy = snap.copy()
        copy.selectedRanges!![0][0] = 99
        assertEquals(1, snap.selectedRanges!![0][0])
    }

    @Test
    fun dirtyFlagTracksChanges() {
        assertFalse(s("abc").isDirty)
        assertTrue(EditOps.insert(s("abc", 3), "d")!!.isDirty)
    }


    /* ================================================================
     * 编辑页选择
     *
     * 用户口径（2026-11-30 定稿）：
     * 「假设我选了很多字，然后单次点击其中一个，是不选那一个，
     *   而不是变成只选那一个」
     *
     * 也就是说单击是**切换**（toggle），不是"单选替换"。
     * 从一段中间取消一个字必然把这段裂成两段，所以选区模型必须是多段。
     * ================================================================ */

    /** 无选区时点一个字 → 选中它。 */
    @Test
    fun tapSelectsGlyphWhenNothingSelected() {
        val r = EditOps.toggleGlyphInSelection(null, 2, 3)
        assertEquals(1, r.size)
        assertEquals(2, r[0][0])
        assertEquals(3, r[0][1])
    }

    /**
     * **核心回归**：多选状态下点其中一个 → 取消那一个，其余保留。
     *
     * 这是用户明确纠正过的行为。旧实现会变成"只选这一个"。
     */
    @Test
    fun tapInsideSelectionDeselectsOnlyThatGlyph() {
        val cur = arrayOf(intArrayOf(0, 6))
        /* 点中间第 3 个字 → 0..3 与 4..6 两段，其余四个字仍然选中。 */
        val next = EditOps.toggleGlyphInSelection(cur, 3, 4)
        assertEquals("中间被挖掉后应裂成两段", 2, next.size)
        assertEquals(0, next[0][0])
        assertEquals(3, next[0][1])
        assertEquals(4, next[1][0])
        assertEquals(6, next[1][1])
    }

    /** 取消段落首字 → 只剩右段。 */
    @Test
    fun tapAtLeftEdgeShrinksRange() {
        val next = EditOps.toggleGlyphInSelection(arrayOf(intArrayOf(0, 6)), 0, 1)
        assertEquals(1, next.size)
        assertEquals(1, next[0][0])
        assertEquals(6, next[0][1])
    }

    /** 取消段落末字 → 只剩左段。 */
    @Test
    fun tapAtRightEdgeShrinksRange() {
        val next = EditOps.toggleGlyphInSelection(arrayOf(intArrayOf(0, 6)), 5, 6)
        assertEquals(1, next.size)
        assertEquals(0, next[0][0])
        assertEquals(5, next[0][1])
    }

    /** 取消唯一一个字 → 选区清空。 */
    @Test
    fun tapOnlySelectedGlyphClearsSelection() {
        val next = EditOps.toggleGlyphInSelection(arrayOf(intArrayOf(2, 3)), 2, 3)
        assertEquals(0, next.size)
    }

    /** 点选区外的字 → 并进来；与前段紧邻就合并成一段。 */
    @Test
    fun tapOutsideSelectionMergesAdjacent() {
        /* 已选 0..3，点 3..4（紧邻）→ 合并成 0..4。 */
        val next = EditOps.toggleGlyphInSelection(arrayOf(intArrayOf(0, 3)), 3, 4)
        assertEquals(1, next.size)
        assertEquals(0, next[0][0])
        assertEquals(4, next[0][1])
    }

    /** 点远处不在选区内的字 → 保留原段并新增一段（多段并存）。 */
    @Test
    fun tapFarGlyphKeepsExistingRange() {
        val next = EditOps.toggleGlyphInSelection(arrayOf(intArrayOf(0, 2)), 8, 9)
        assertEquals(2, next.size)
        assertEquals(0, next[0][0])
        assertEquals(2, next[0][1])
        assertEquals(8, next[1][0])
        assertEquals(9, next[1][1])
    }

    /** 段列表必须排序且合并相邻段。 */
    @Test
    fun normalizeMergesOverlappingAndAdjacent() {
        val out = EditOps.normalizeRanges(
            listOf(
                intArrayOf(8, 10),
                intArrayOf(0, 3),
                intArrayOf(3, 5),
                intArrayOf(12, 13),
            ),
        )
        assertEquals(3, out.size)
        assertEquals(0, out[0][0])
        assertEquals(5, out[0][1])
        assertEquals(8, out[1][0])
        assertEquals(10, out[1][1])
        assertEquals(12, out[2][0])
        assertEquals(13, out[2][1])
    }

    /** 空段/无效段被丢弃。 */
    @Test
    fun normalizeDropsInvalidRanges() {
        val out = EditOps.normalizeRanges(
            listOf(intArrayOf(3, 3), intArrayOf(5, 4), intArrayOf(0, 2)),
        )
        assertEquals(1, out.size)
        assertEquals(0, out[0][0])
        assertEquals(2, out[0][1])
    }

    /** selectionContains 按"完整包含"判断。 */
    @Test
    fun selectionContainsRequiresFullCoverage() {
        val ranges = arrayOf(intArrayOf(0, 5), intArrayOf(8, 12))
        assertTrue(EditOps.selectionContains(ranges, 0, 1))
        assertTrue(EditOps.selectionContains(ranges, 4, 5))
        assertTrue(EditOps.selectionContains(ranges, 8, 9))
        assertFalse("跨出段落边界不算包含", EditOps.selectionContains(ranges, 5, 6))
        assertFalse(EditOps.selectionContains(null, 0, 1))
    }

    /* -------------------------------------------------- 拖选 */

    /** 拖选是从起手字到当前手指的整段。 */
    @Test
    fun dragCoversAnchorToHover() {
        val r = EditOps.dragSelectionRange(anchorStart = 2, anchorEnd = 3, hoverStart = 6, hoverEnd = 7)
        assertEquals(2, r.first)
        assertEquals(7, r.second)
    }

    /** 反向拖动（从右往左）也要含起手字本身。 */
    @Test
    fun dragWorksBackwards() {
        val r = EditOps.dragSelectionRange(anchorStart = 6, anchorEnd = 7, hoverStart = 2, hoverEnd = 3)
        assertEquals(2, r.first)
        assertEquals("终点应含起手字本身", 7, r.second)
    }

    /**
     * **回拖要能缩小**。
     *
     * 拖出去到 6..7，再拖回到 3..4 —— 区间必须缩回 [2,4)，不能保留 [2,7)。
     * 这正是"每帧从锚点重算、而不是在上一帧结果上叠加"的意义。
     */
    @Test
    fun dragShrinksWhenDraggingBack() {
        val far = EditOps.dragSelectionRange(anchorStart = 2, anchorEnd = 3, hoverStart = 6, hoverEnd = 7)
        assertEquals(7, far.second)
        val back = EditOps.dragSelectionRange(anchorStart = 2, anchorEnd = 3, hoverStart = 3, hoverEnd = 4)
        assertEquals(2, back.first)
        assertEquals("回拖后应缩小到 4", 4, back.second)
    }

}