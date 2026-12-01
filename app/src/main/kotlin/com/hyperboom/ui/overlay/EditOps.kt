package com.hyperboom.ui.overlay

/**
 * 编辑操作。
 *
 * ## 逐行移植自 NovaText
 *
 * `BoomChipPage.applyEditText()` / `updateEditCursorOffset()` / `undoEdit()` /
 * `redoEdit()` 及其依赖的私有辅助函数。原版把这些逻辑揉在一个 4010 行的
 * View 类里，这里抽成纯函数，**算法一步不改**：
 *
 * | 本文件 | 原版 |
 * |---|---|
 * | [applyEditText] | `applyEditText(String,int,boolean)` |
 * | [updateCursorOffset] | `updateEditCursorOffset(int,boolean,boolean)` |
 * | [undoEdit] | `undoEdit()` |
 * | [redoEdit] | `redoEdit()` |
 * | [appendHistorySnapshot] | `appendHistorySnapshot(...)` |
 * | [removeLastHistorySnapshot] | `removeLastHistorySnapshot(...)` |
 * | [clampEditOffset] | `clampEditOffset(...)` |
 *
 * ## 与原版的两处必要差异
 *
 * 1. **没有 `layoutEditWords` 与 `rebuildChips`**：原版改完文本要重排词块、
 *    重绘 chip，我们这边文本流由 Compose 排版，不需要这一步。
 * 2. **没有 `mBoomActionHandler.clearSelectionStateForRelayout()`**：
 *    那是原版词块选中态的重置，对应我们的 `selectedRanges = null`。
 */
internal object EditOps {

    /**
     * 应用一次文本编辑。
     *
     * 对应原版 `applyEditText`。返回 null 表示"这次编辑无效，不该产生新状态"——
     * 原版用 `return false` 表达同一件事（`canModifyEditText()` 不通过、
     * 或者文本压根没变）。
     *
     * ## 关键顺序（原版注释里也强调了）
     *
     * 1. 先 `captureEditSnapshot()` 取**改动前**的快照；
     * 2. 再判文本是否真的变了 —— 没变就整个返回，不能往撤销栈里塞空操作；
     * 3. 最后才组装新会话，把快照**追加**到 undo 尾部，redo 清空。
     *
     * 顺序错了会出现"撤销一次没反应"（因为栈顶存的是改动后的状态）。
     */
    fun applyEditText(
        session: EditSessionState,
        text: String,
        cursorOffset: Int,
        canModify: Boolean = true,
    ): EditSessionState? {
        if (!canModify) return null
        val beforeEdit = captureEditSnapshot(session) ?: return null
        val safeCursor = clampEditOffset(text, cursorOffset)
        val previousText = session.text
        /* 文本没变：原版直接 return false，不产生历史记录。 */
        if (previousText == text) return null

        return EditSessionState.fromSnapshots(
            originalText = session.originalText,
            text = text,
            cursorOffset = safeCursor,
            /* 改文本时选区作废 —— 下标已经失效了。 */
            selectedRanges = null,
            undoSnapshots = appendHistorySnapshot(session.getUndoSnapshots(), beforeEdit),
            redoSnapshots = emptyArray(),
        )
    }

    /**
     * 只移动光标，不动文本。
     *
     * 对应原版 `updateEditCursorOffset`。注意它**不压撤销栈** ——
     * 移个光标不该算一步可撤销的编辑。
     *
     * 同样的，光标没变且不强制重置输入缓冲时直接返回原会话，
     * 避免每帧都产生一个新对象把重组顶爆。
     */
    fun updateCursorOffset(
        session: EditSessionState,
        cursorOffset: Int,
        forceReset: Boolean = false,
    ): EditSessionState? {
        val safe = clampEditOffset(session.text, cursorOffset)
        if (safe == session.cursorOffset && !forceReset) return null
        return EditSessionState.fromSnapshots(
            originalText = session.originalText,
            text = session.text,
            cursorOffset = safe,
            selectedRanges = session.selectedRanges,
            undoSnapshots = session.getUndoSnapshots(),
            redoSnapshots = session.getRedoSnapshots(),
        )
    }

    /** 更新选区，不动文本、不压栈。 */
    fun updateSelection(
        session: EditSessionState,
        ranges: Array<IntArray>?,
    ): EditSessionState = EditSessionState.fromSnapshots(
        originalText = session.originalText,
        text = session.text,
        cursorOffset = session.cursorOffset,
        selectedRanges = EditSessionState.copyRanges(ranges),
        undoSnapshots = session.getUndoSnapshots(),
        redoSnapshots = session.getRedoSnapshots(),
    )

    /**
     * 单击某字的选中切换，等价于大爆炸页 `BoomSplitPanel.kt:1759`
     * 的 `if (index in cur) cur - index else cur + index`。
     *
     * ## 用户口径（2026-11-30 定稿）
     *
     * 「假设我选了很多字，然后单次点击其中一个，是不选那一个，
     *   而不是变成只选那一个」。
     *
     * 所以：
     * - 该字**已在**选区内 → 从选区里扣掉它（可能把一段拆成两段）；
     * - 该字**不在**选区内 → 并入选区（与最近的段合并）。
     *
     * ## 为什么必须支持多段
     * 从一段中间扣掉一个字，结果自然裂成两段（如 0..10 扣掉 5 → 0..5 和 6..10）。
     * 旧实现只回传一段 `[min, max]`，扣掉中间的字符后左右会重新连上，
     * 表现为"点了没反应"。所以这里返回**段列表**。
     *
     * @return 新的段列表（已排序、已合并相邻段）；空列表表示选区被清空
     */
    fun toggleGlyphInSelection(
        current: Array<IntArray>?,
        glyphStart: Int,
        glyphEnd: Int,
    ): Array<IntArray> {
        if (glyphStart < 0 || glyphEnd <= glyphStart) return current ?: emptyArray()
        val ranges = current?.filter { it.size >= 2 && it[1] > it[0] } ?: emptyList()

        val covering = ranges.firstOrNull { glyphStart >= it[0] && glyphEnd <= it[1] }
        if (covering != null) {
            /* 取消：把这一字从该段里挖掉，左右残留各自成段。 */
            val out = ArrayList<IntArray>(ranges.size + 1)
            for (r in ranges) {
                if (r !== covering) {
                    out.add(r)
                    continue
                }
                val left = intArrayOf(r[0], glyphStart)
                val right = intArrayOf(glyphEnd, r[1])
                if (left[1] > left[0]) out.add(left)
                if (right[1] > right[0]) out.add(right)
            }
            return normalizeRanges(out)
        }

        /* 加选：并进最近的相邻段，没有相邻段就自己成一段。 */
        var lo = glyphStart
        var hi = glyphEnd
        val rest = ArrayList<IntArray>()
        for (r in ranges) {
            /* 有重叠或紧邻（间隔为 0）就合并，避免留下 1 字的缝。 */
            if (r[1] >= lo && r[0] <= hi) {
                lo = minOf(lo, r[0])
                hi = maxOf(hi, r[1])
            } else {
                rest.add(r)
            }
        }
        rest.add(intArrayOf(lo, hi))
        return normalizeRanges(rest)
    }

    /** 每次拖动从按下时的快照重算，保留旧选择；从已选字起拖则取消经过的字。 */
    fun dragSelectionFromBase(
        base: Array<IntArray>?,
        start: Int,
        end: Int,
        deselect: Boolean,
    ): Array<IntArray> {
        val ranges = normalizeRanges(base?.toList() ?: emptyList())
        if (!deselect) return normalizeRanges(ranges.toList() + intArrayOf(start, end))
        return normalizeRanges(ranges.flatMap { r ->
            if (r[1] <= start || r[0] >= end) listOf(r)
            else buildList {
                if (r[0] < start) add(intArrayOf(r[0], start))
                if (r[1] > end) add(intArrayOf(end, r[1]))
            }
        })
    }

    /** 段列表排序 + 合并重叠/相邻段。选区每次变更后都应过一遍。 */
    fun normalizeRanges(input: List<IntArray>): Array<IntArray> {
        val valid = input.filter { it.size >= 2 && it[1] > it[0] }.sortedBy { it[0] }
        if (valid.isEmpty()) return emptyArray()
        val out = ArrayList<IntArray>(valid.size)
        var curLo = valid[0][0]
        var curHi = valid[0][1]
        for (i in 1 until valid.size) {
            val r = valid[i]
            if (r[0] <= curHi) {
                curHi = maxOf(curHi, r[1])
            } else {
                out.add(intArrayOf(curLo, curHi))
                curLo = r[0]
                curHi = r[1]
            }
        }
        out.add(intArrayOf(curLo, curHi))
        return out.toTypedArray()
    }

    /** 选区（多段）是否包含某字。 */
    fun selectionContains(ranges: Array<IntArray>?, glyphStart: Int, glyphEnd: Int): Boolean =
        ranges?.any { it.size >= 2 && glyphStart >= it[0] && glyphEnd <= it[1] } == true

    /**
     * 拖选区间：从起手字到当前手指字，**只含这一段**。
     *
     * 用户口径：「拖动才是全选拖动的那些」——
     * 拖选是重新划定一段，不与之前的选区合并。
     *
     * 每帧都从**按下瞬间的锚点** `anchorStart` 重算，而不是在上一帧结果上叠加，
     * 否则手指回拖时区间只增不减（大爆炸页 `applyBoomLaneFromBase` 同理）。
     *
     * @param anchorStart 按下瞬间那个字符的起始下标（整个手势内不变）
     * @param anchorEnd 按下瞬间那个字符的结束下标（**不能省**：
     *   反向拖动时区间终点必须包含起手字本身，否则会漏掉它）
     * @param hoverStart 当前手指所在字符的起始下标
     * @param hoverEnd 当前手指所在字符的结束下标
     */
    fun dragSelectionRange(anchorStart: Int, anchorEnd: Int, hoverStart: Int, hoverEnd: Int): Pair<Int, Int> {
        if (anchorStart < 0) return 0 to 0
        if (hoverStart < 0) return anchorStart to anchorEnd
        return minOf(anchorStart, hoverStart) to maxOf(anchorEnd, hoverEnd)
    }

    /**
     * 撤销一步。
     *
     * 对应原版 `undoEdit`：把**当前**状态压进 redo，再从 undo 弹一个出来套上。
     * 原版第 972 行 `appendHistorySnapshot(mEditSession.getRedoSnapshots(),
     * captureEditSnapshot())` 就是这个意思。
     */
    fun undoEdit(session: EditSessionState): EditSessionState? {
        val undo = session.getUndoSnapshots()
        if (undo.isEmpty()) return null
        val restore = undo.last()
        val current = captureEditSnapshot(session) ?: return null
        return EditSessionState.fromSnapshots(
            originalText = session.originalText,
            text = restore.text,
            cursorOffset = clampEditOffset(restore.text, restore.cursorOffset),
            selectedRanges = restore.selectedRanges,
            undoSnapshots = removeLastHistorySnapshot(undo),
            redoSnapshots = appendHistorySnapshot(session.getRedoSnapshots(), current),
        )
    }

    /** 重做一步。与 [undoEdit] 对称。 */
    fun redoEdit(session: EditSessionState): EditSessionState? {
        val redo = session.getRedoSnapshots()
        if (redo.isEmpty()) return null
        val restore = redo.last()
        val current = captureEditSnapshot(session) ?: return null
        return EditSessionState.fromSnapshots(
            originalText = session.originalText,
            text = restore.text,
            cursorOffset = clampEditOffset(restore.text, restore.cursorOffset),
            selectedRanges = restore.selectedRanges,
            undoSnapshots = appendHistorySnapshot(session.getUndoSnapshots(), current),
            redoSnapshots = removeLastHistorySnapshot(redo),
        )
    }

    // ------------------------------------------------------------------ 历史栈

    /** 对应原版 `appendHistorySnapshot`：追加到尾部，返回新数组。 */
    internal fun appendHistorySnapshot(
        history: Array<EditHistorySnapshot>,
        snapshot: EditHistorySnapshot?,
    ): Array<EditHistorySnapshot> {
        if (snapshot == null) return history.copyOf()
        /*
         * 用显式循环构造，避免 copyOf 带来的元素可空性推断问题
         * （Kotlin 会把 copyOf(n) 的元素类型推成 T?，与原版语义不符）。
         */
        val result = arrayOfNulls<EditHistorySnapshot>(history.size + 1)
        for (i in history.indices) result[i] = history[i]
        result[history.size] = snapshot
        @Suppress("UNCHECKED_CAST")
        return result as Array<EditHistorySnapshot>
    }

    /** 对应原版 `removeLastHistorySnapshot`：去掉尾部。 */
    internal fun removeLastHistorySnapshot(
        history: Array<EditHistorySnapshot>,
    ): Array<EditHistorySnapshot> {
        if (history.isEmpty()) return emptyArray()
        val result = arrayOfNulls<EditHistorySnapshot>(history.size - 1)
        for (i in result.indices) result[i] = history[i]
        @Suppress("UNCHECKED_CAST")
        return result as Array<EditHistorySnapshot>
    }

    /**
     * 对应原版 `captureEditSnapshot`。
     *
     * 原版在这里有个很细的处理：重建选中态是异步的，
     * 重建期间 `captureSelectedState()` 会返回 null。
     * 如果这时把 null 当成"没有选区"存进快照，
     * 用户快速连按重做就会把刚恢复的选区冲掉。
     *
     * 所以 null 时退回会话里**已有的**选区，而不是写 null。
     */
    internal fun captureEditSnapshot(session: EditSessionState): EditHistorySnapshot? =
        EditHistorySnapshot(
            text = session.text,
            cursorOffset = clampEditOffset(session.text, session.cursorOffset),
            selectedRanges = EditSessionState.copyRanges(session.selectedRanges),
        )

    // ------------------------------------------------------------------ 偏移

    fun clampEditOffset(text: String, offset: Int): Int =
        EditSessionState.clampEditOffsetStatic(text, offset)

    fun previousEditableOffset(text: String, offset: Int): Int =
        EditSessionState.previousEditableOffset(text, offset)

    fun nextEditableOffset(text: String, offset: Int): Int =
        EditSessionState.nextEditableOffset(text, offset)

    // ------------------------------------------------------------------ 文本操作

    /**
     * 在光标/选区处插入文本。
     *
     * 原版没有独立的 insert 函数 —— 它靠透明 `EditText` 的
     * `onInputEnter` / `insertEditText` 拼出新文本再调 [applyEditText]。
     * 这里把"拼"这一步显式写出来，语义与之一致：
     * 有选区则替换选区，否则插在光标处。
     *
     * 超过 [EditSessionState.MAX_CHARS] 的部分不接受。
     */
    fun insert(session: EditSessionState, insertText: String): EditSessionState? {
        if (insertText.isEmpty()) return null
        val (start, end) = activeRange(session)
        val ranges = normalizedSelection(session)
        val remaining = StringBuilder(session.text)
        ranges.reversed().forEach { remaining.delete(it[0], it[1]) }
        val insertion = ranges.firstOrNull()?.get(0) ?: start
        val head = remaining.substring(0, insertion)
        val tail = remaining.substring(insertion)
        val room = (EditSessionState.MAX_CHARS - head.length - tail.length).coerceAtLeast(0)
        if (room == 0) return null
        val accepted = if (insertText.length <= room) insertText else insertText.substring(0, room)
        val next = head + accepted + tail
        return applyEditText(session, next, insertion + accepted.length)
    }

    /** 删除光标前的字符（有选区则删选区）。对应原版 `deleteSurroundingText` 前半。 */
    fun deleteBefore(session: EditSessionState, count: Int = 1): EditSessionState? {
        if (normalizedSelection(session).isNotEmpty()) return deleteSelection(session)
        val (start, end) = activeRange(session)
        if (end > start) {
            val next = session.text.removeRange(start, end)
            return applyEditText(session, next, start)
        }
        if (start <= 0) return null
        var from = start
        repeat(count.coerceAtLeast(1)) {
            from = EditSessionState.previousEditableOffset(session.text, from)
        }
        if (from >= start) return null
        val next = session.text.removeRange(from, start)
        return applyEditText(session, next, from)
    }

    /** 删除光标后的字符。对应原版 `deleteSurroundingText` 后半。 */
    fun deleteAfter(session: EditSessionState, count: Int = 1): EditSessionState? {
        if (normalizedSelection(session).isNotEmpty()) return deleteSelection(session)
        val (start, end) = activeRange(session)
        if (end > start) {
            val next = session.text.removeRange(start, end)
            return applyEditText(session, next, start)
        }
        if (start >= session.text.length) return null
        var to = start
        repeat(count.coerceAtLeast(1)) {
            to = EditSessionState.nextEditableOffset(session.text, to)
        }
        if (to <= start) return null
        val next = session.text.removeRange(start, to)
        return applyEditText(session, next, start)
    }

    private fun normalizedSelection(session: EditSessionState): Array<IntArray> =
        normalizeRanges(session.selectedRanges?.filter { it.size >= 2 }?.map {
            intArrayOf(minOf(it[0], it[1]).coerceIn(0, session.text.length),
                maxOf(it[0], it[1]).coerceIn(0, session.text.length))
        } ?: emptyList())

    /** 删除所有选中段；被取消的字保留，整个操作只记一次撤销。 */
    private fun deleteSelection(session: EditSessionState): EditSessionState? {
        val ranges = normalizedSelection(session)
        if (ranges.isEmpty()) return null
        val text = StringBuilder(session.text)
        ranges.reversed().forEach { text.delete(it[0], it[1]) }
        return applyEditText(session, text.toString(), ranges.first()[0])
    }

    /** 当前生效的区间：有选区用选区，否则光标处一个空区间。 */
    fun activeRange(session: EditSessionState): Pair<Int, Int> {
        val sel = session.selectedRanges?.firstOrNull { it.size >= 2 && it[0] != it[1] }
        if (sel != null) {
            val a = sel[0].coerceIn(0, session.text.length)
            val b = sel[1].coerceIn(0, session.text.length)
            return minOf(a, b) to maxOf(a, b)
        }
        val c = clampEditOffset(session.text, session.cursorOffset)
        return c to c
    }

    /** 选中全部。 */
    fun selectAll(session: EditSessionState): EditSessionState =
        if (session.text.isEmpty()) session
        else updateSelection(session, arrayOf(intArrayOf(0, session.text.length)))

    /** 取选中文本。 */
    fun selectedText(session: EditSessionState): String {
        return normalizedSelection(session).joinToString("") { r ->
            session.text.substring(r[0], r[1])
        }
    }
}
