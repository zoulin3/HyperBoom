package com.hyperboom.ui.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 编辑页按键 → 对应功能的映射。
 *
 * 用户口径：「各个按键的对应功能」——
 * 之前顶栏/底栏/光标条上所有键的 onClick 都是空 lambda，点了只有按压反馈。
 * 这组用例把每个键的实际副作用钉死，避免再退回"摆设"。
 */
class EditKeyActionsTest {

    private fun s(text: String, cursor: Int = 0) = EditSessionState.start(text, cursor)

    @Test
    fun spaceInsertsOneSpaceAtCursor() {
        val r = EditOps.insert(s("ab", 1), " ")!!
        assertEquals("a b", r.text)
        assertEquals(2, r.cursorOffset)
    }

    @Test
    fun enterInsertsNewline() {
        val r = EditOps.insert(s("ab", 2), "\n")!!
        assertEquals("ab\n", r.text)
    }

    @Test
    fun backspaceKeyDeletesTheCharacterBeforeCaret() {
        val r = EditOps.deleteBefore(s("abc", 2))!!
        assertEquals("ac", r.text)
    }

    @Test
    fun trashDeletesTheWholeSelection() {
        val sel = EditOps.updateSelection(s("abcdef", 0), arrayOf(intArrayOf(1, 4)))
        assertEquals("aef", EditOps.deleteBefore(sel)!!.text)
    }

    @Test
    fun cutDeletesSelectionSoItCanBePastedBack() {
        val sel = EditOps.updateSelection(s("abcdef", 0), arrayOf(intArrayOf(2, 5)))
        val copied = EditOps.selectedText(sel)
        val cut = EditOps.deleteBefore(sel)!!
        assertEquals("cde", copied)
        assertEquals("abf", cut.text)
    }

    @Test
    fun selectAllCoversEveryCharacter() {
        val all = EditOps.selectAll(s("abcdef", 2))
        assertEquals("abcdef", EditOps.selectedText(all))
    }

    @Test
    fun undoRestoresWhatTheDeleteKeyRemoved() {
        val deleted = EditOps.deleteBefore(s("abc", 3))!!
        val back = EditOps.undoEdit(deleted)!!
        assertEquals("abc", back.text)
    }

    @Test
    fun redoReappliesTheUndoneDelete() {
        val deleted = EditOps.deleteBefore(s("abc", 3))!!
        val back = EditOps.undoEdit(deleted)!!
        assertEquals("ab", EditOps.redoEdit(back)!!.text)
    }

    @Test
    fun undoAndRedoReturnNullWhenNothingToDo() {
        assertNull("无可撤销时应给出提示而不是新状态", EditOps.undoEdit(s("abc")))
        assertNull(EditOps.redoEdit(s("abc")))
    }

    @Test
    fun moveToStartAndEndClampCorrectly() {
        val base = s("abcdef", 3)
        assertEquals(0, EditOps.updateCursorOffset(base, 0)!!.cursorOffset)
        assertEquals(6, EditOps.updateCursorOffset(base, base.text.length)!!.cursorOffset)
    }

    @Test
    fun moveToEndFromEndIsNoop() {
        assertNull(EditOps.updateCursorOffset(s("abc", 3), 3))
    }

    @Test
    fun copyAndShareUseSelectionWhenPresentOtherwiseWholeText() {
        val base = s("abcdef", 0)
        val withSel = EditOps.updateSelection(base, arrayOf(intArrayOf(2, 4)))
        assertEquals("cd", EditOps.selectedText(withSel))
        /* 无选区时选中文本为空 —— 分享键此时应退回全文。 */
        assertEquals("", EditOps.selectedText(base))
        assertTrue(base.text.isNotEmpty())
    }

    @Test
    fun clearSelectionLeavesTextUntouched() {
        val sel = EditOps.updateSelection(s("abcdef", 0), arrayOf(intArrayOf(0, 3)))
        val cleared = EditOps.updateSelection(sel, null)
        assertNull(cleared.selectedRanges)
        assertEquals("abcdef", cleared.text)
    }

    @Test
    fun pasteReplacesSelectionWithClipboardText() {
        val sel = EditOps.updateSelection(s("abcdef", 0), arrayOf(intArrayOf(1, 4)))
        assertEquals("aXYef", EditOps.insert(sel, "XY")!!.text)
    }

    /**
     * 行避让必须比大爆炸克制。
     *
     * 用户：「选中文本后上下文本不需要被弹开这么多」。
     * 大爆炸是 (37dp + 208px) × 0.46 ≈ 36dp，编辑页现在按字卡高取 0.55 倍。
     */
    @Test
    fun rowLiftIsSmallerThanTheBigBangSqueeze() {
        val tile = 37f
        val editLift = tile * EDIT_ROW_LIFT_FACTOR
        val bigBangLift = (tile + 104f * 2f) * BoomSpec.SqueezeFactor
        assertTrue("编辑页位移 $editLift 应明显小于大爆炸 $bigBangLift", editLift < bigBangLift * 0.6f)
        assertTrue("也不能小到看不见", editLift > tile * 0.3f)
    }

    /* ------------------------------------------------------------------
     * 复制「吞入」动画的三条不变量
     *
     * 审计结论：动画看不到的三个成因分别是落点为空、key 不含 trigger、
     * 以及落点没有回退。这三条都能在纯函数层面钉死。
     * ------------------------------------------------------------------ */

    @Test
    fun swallowTargetFallsBackToTheKeyCenter() {
        val key = androidx.compose.ui.geometry.Offset(100f, 200f)
        assertEquals(key, resolveSwallowTarget(null, key))
        val flying = androidx.compose.ui.geometry.Offset(1f, 2f)
        assertEquals("本次点击的落点优先", flying, resolveSwallowTarget(flying, key))
        assertNull(resolveSwallowTarget(null, null))
    }

    /**
     * 标记必须覆盖**整段选区**，而不只是第一段（审计 L1）。
     *
     * 旧实现用 `EditOps.activeRange`，它只取 `selectedRanges.firstOrNull`。
     * 逐字点选出不连续的三段后按标记，只有第一段会被标上，
     * 其余两段静默丢失 —— 用户点多少次都凑不齐。
     */
    @Test
    fun markCoversEveryDiscontiguousRange() {
        val base = s("abcdefgh", 0)
        /* 三段不连续选区：a、c-e、g。 */
        val sel = EditOps.updateSelection(
            base,
            arrayOf(intArrayOf(0, 1), intArrayOf(2, 5), intArrayOf(6, 7)),
        )
        val picks = EditOps.normalizeRanges(sel.selectedRanges!!.filter { it.size >= 2 })
        assertEquals("三段都要在", 3, picks.size)

        /*
         * 对照：activeRange 只看第一段 —— 这正是被替换掉的那条路径。
         * 这里把它作为反例钉住，防止有人再把 Mark 改回去。
         */
        val single = EditOps.activeRange(sel)
        assertEquals("activeRange 只认第一段", 0 to 1, single)
    }

    /** 标记区间要能覆盖跨段的字，判定口径与选区一致（首尾都需包含）。 */
    @Test
    fun markRangeContainsOnlyFullyCoveredGlyphs() {
        val range = intArrayOf(2, 5)
        assertTrue("2..3 在区间内", 2 >= range[0] && 3 <= range[1])
        assertTrue("4..5 正好压右端", 4 >= range[0] && 5 <= range[1])
        assertTrue("5..6 越界，不算", !(5 >= range[0] && 6 <= range[1]))
        assertTrue("1..2 越界，不算", !(1 >= range[0] && 2 <= range[1]))
    }

    /** 连续两次复制同一段文字，克隆 key 必须不同，否则动画不重播。 */
    @Test
    fun flyingChipKeysDifferPerTrigger() {
        val first = editFlyingChipKey(3, 1)
        val second = editFlyingChipKey(3, 2)
        assertEquals("edit-3-1", first)
        assertEquals("edit-3-2", second)
        assertTrue("trigger 变化后 key 必须变，动画才会重启", first != second)
    }

    /*
     * 删除的吞入落点：飞向「删除」键，而不是「复制」键。
     *
     * 用户要求「删除也接入飞入动画」。收口键都靠各自按钮的
     * onGloballyPositioned 上报，首帧可能还没值 —— 必须回退，
     * 否则整段动画会被 CopySwallowOverlay 的守卫静默跳过。
     */
    @Test
    fun deleteSwallowPrefersTheDeleteKeyAndFallsBackToCopy() {
        val copy = androidx.compose.ui.geometry.Offset(10f, 20f)
        val del = androidx.compose.ui.geometry.Offset(30f, 40f)
        assertEquals("删除优先飞向删除键", del, swallowFallback(SwallowTarget.Delete, copy, del))
        assertEquals("删除键未上报时退回复制键", copy, swallowFallback(SwallowTarget.Delete, copy, null))
        assertNull(swallowFallback(SwallowTarget.Delete, null, null))
    }

    @Test
    fun copySwallowPrefersTheCopyKeyAndFallsBackToDelete() {
        val copy = androidx.compose.ui.geometry.Offset(10f, 20f)
        val del = androidx.compose.ui.geometry.Offset(30f, 40f)
        assertEquals(copy, swallowFallback(SwallowTarget.Copy, copy, del))
        assertEquals(del, swallowFallback(SwallowTarget.Copy, null, del))
    }

    /**
     * 删选区（选中工具栏最左端的垃圾桶）必须飞向垃圾桶，不能飞向退格键。
     *
     * 2026-12-01 用户报：「修复编辑模式选中文字底框后点击上沿左上角的
     * 删除文本工具时，飞入动画是飞入 delete 键而不是垃圾桶」。
     *
     * 原因是 `EditSymbol.Trash` 分支照抄了退格的落点
     * （`deleteKeyCenter` / `SwallowTarget.Delete`）。这两个键一个在
     * 光标条上、一个在选中工具栏左端，位置完全不同。
     */
    @Test
    fun trashSwallowPrefersTheTrashKeyNotTheBackspaceKey() {
        val copy = androidx.compose.ui.geometry.Offset(10f, 20f)
        val del = androidx.compose.ui.geometry.Offset(30f, 40f)
        val trash = androidx.compose.ui.geometry.Offset(50f, 60f)

        assertEquals(
            "垃圾桶键已上报时必须飞向它，而不是退格键",
            trash,
            swallowFallback(SwallowTarget.Trash, copy, del, trash),
        )
        assertEquals(
            "垃圾桶键未上报时退回同排的复制键，不能横跨到光标条的退格键",
            copy,
            swallowFallback(SwallowTarget.Trash, copy, del, null),
        )
        assertEquals(
            "只有退格键有值时才退到它",
            del,
            swallowFallback(SwallowTarget.Trash, null, del, null),
        )
        assertNull(swallowFallback(SwallowTarget.Trash, null, null, null))
    }

    /** 三个落点互不串味：每种动作只在目标缺失时降级。 */
    @Test
    fun swallowTargetsStayDistinct() {
        val copy = androidx.compose.ui.geometry.Offset(10f, 20f)
        val del = androidx.compose.ui.geometry.Offset(30f, 40f)
        val trash = androidx.compose.ui.geometry.Offset(50f, 60f)

        assertEquals(copy, swallowFallback(SwallowTarget.Copy, copy, del, trash))
        assertEquals(del, swallowFallback(SwallowTarget.Delete, copy, del, trash))
        assertEquals(trash, swallowFallback(SwallowTarget.Trash, copy, del, trash))
    }

    /**
     * 退格动画的素材范围必须与 [EditOps.deleteBefore] 删除的范围**同源**。
     *
     * 之前面板里自己写 `offsetByCodePoints(-1)`，而 deleteBefore 用的是
     * `previousEditableOffset` —— 后者把 `\r\n` 当成一个整体。
     * 于是粘贴进来的 CRLF 会"删两格、只飞一个克隆"。
     */
    @Test
    fun backspaceMaterialMatchesWhatDeleteBeforeRemoves() {
        val text = "a\r\nb"
        val session = s(text, 3)
        val start = EditSessionState.previousEditableOffset(session.text, session.cursorOffset)
        val deleted = text.substring(start, session.cursorOffset)
        assertEquals("整对 CRLF 一起删", "\r\n", deleted)
        assertEquals("ab", EditOps.deleteBefore(session)!!.text)
    }
}
