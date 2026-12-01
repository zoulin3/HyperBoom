package com.hyperboom.ui.overlay

import java.io.Serializable

/**
 * 编辑历史快照。
 *
 * **逐行移植自** NovaText `BoomChipPage.EditHistorySnapshot`
 * （CashewTeam/BigBang_NovaText，src/com/smartisanos/textboom/BoomChipPage.java）。
 *
 * 原版是 Java 内部类；这里改成 Kotlin data 语义，但**字段名、语义、
 * 拷贝行为保持一致**，因为上层 `EditSessionState` 的兼容逻辑依赖它们。
 */
data class EditHistorySnapshot(
    val text: String,
    val cursorOffset: Int,
    val selectedRanges: Array<IntArray>?,
) : Serializable {
    companion object {
        private const val serialVersionUID = 1L
    }

    /** 深拷贝。原版 `copy()` 会重新 clone 一遍选区，避免快照之间共享同一份数组。 */
    fun copy(): EditHistorySnapshot =
        EditHistorySnapshot(text, cursorOffset, EditSessionState.copyRanges(selectedRanges))
}

/**
 * 编辑会话状态。
 *
 * **逐行移植自** NovaText `BoomChipPage.EditSessionState`。
 *
 * ## 原版为什么同时留两套历史
 *
 * 早期版本只存 `String[] undoHistory`（纯文本），后来加了结构化快照
 * （文本 + 光标 + 选区）。为了能反序列化老会话，两个字段都保留：
 * - `undoHistory` / `redoHistory`：老格式，只有文本；
 * - `undoSnapshots` / `redoSnapshots`：新格式，带光标与选区。
 *
 * 构造时若拿到老格式，就用 [snapshotsFromTextHistory] 升级；
 * 反之若拿到新格式，就用 [snapshotTexts] 降级填回老字段。
 * 这样两个方向都能读。
 *
 * ## 为什么保留双份而不是直接删老的
 *
 * 会话会被写进 `onSaveInstanceState`。用户升级应用后系统恢复那个 Bundle，
 * 里面还是老结构 —— 删掉老字段会直接抛 `InvalidClassException`。
 */
class EditSessionState(
    val originalText: String,
    val text: String,
    val cursorOffset: Int,
    val selectedRanges: Array<IntArray>?,
    val undoHistory: Array<String>,
    val redoHistory: Array<String>,
    private val undoSnapshots: Array<EditHistorySnapshot>,
    private val redoSnapshots: Array<EditHistorySnapshot>,
) : Serializable {

    /** 老格式构造器：把纯文本历史升级成快照。 */
    constructor(
        originalText: String,
        text: String,
        cursorOffset: Int,
        selectedRanges: Array<IntArray>?,
        undoHistory: Array<String>,
        redoHistory: Array<String>,
    ) : this(
        originalText,
        text,
        cursorOffset,
        selectedRanges,
        undoHistory,
        redoHistory,
        snapshotsFromTextHistory(undoHistory, cursorOffset),
        snapshotsFromTextHistory(redoHistory, cursorOffset),
    )

    fun getUndoSnapshots(): Array<EditHistorySnapshot> =
        if (undoSnapshots.isEmpty() && undoHistory.isNotEmpty()) {
            snapshotsFromTextHistory(undoHistory, cursorOffset)
        } else {
            copySnapshots(undoSnapshots)
        }

    fun getRedoSnapshots(): Array<EditHistorySnapshot> =
        if (redoSnapshots.isEmpty() && redoHistory.isNotEmpty()) {
            snapshotsFromTextHistory(redoHistory, cursorOffset)
        } else {
            copySnapshots(redoSnapshots)
        }

    companion object {
        private const val serialVersionUID = 1L

        /**
         * 编辑字数上限。
         *
         * 与交互说明文档一致（4000 字）。原版没有这个常量（它靠界面限制），
         * 我们这边在插入时收口，超出的部分直接不接受。
         */
        const val MAX_CHARS = 4000

        internal fun snapshotsFromTextHistory(
            history: Array<String>?,
            cursorOffset: Int,
        ): Array<EditHistorySnapshot> {
            if (history == null || history.isEmpty()) return emptyArray()
            return Array(history.size) { EditHistorySnapshot(history[it], cursorOffset, null) }
        }

        internal fun snapshotTexts(snapshots: Array<EditHistorySnapshot>?): Array<String> {
            if (snapshots == null || snapshots.isEmpty()) return emptyArray()
            return Array(snapshots.size) { snapshots[it].text }
        }

        internal fun copySnapshots(
            snapshots: Array<EditHistorySnapshot>?,
        ): Array<EditHistorySnapshot> {
            if (snapshots == null || snapshots.isEmpty()) return emptyArray()
            return Array(snapshots.size) { snapshots[it].copy() }
        }

        internal fun copyRanges(ranges: Array<IntArray>?): Array<IntArray>? {
            if (ranges == null) return null
            return Array(ranges.size) { i -> ranges[i].clone() }
        }

        /**
         * 由快照构造会话。
         *
         * 原版是同签名重载（Java 能靠参数类型区分 `String[]` 与
         * `EditHistorySnapshot[]`），Kotlin 的 JVM 重载也支持，
         * 但为了调用侧更清楚，这里用带名字的工厂方法。
         */
        fun fromSnapshots(
            originalText: String,
            text: String,
            cursorOffset: Int,
            selectedRanges: Array<IntArray>?,
            undoSnapshots: Array<EditHistorySnapshot>,
            redoSnapshots: Array<EditHistorySnapshot>,
        ): EditSessionState = EditSessionState(
            originalText,
            text,
            cursorOffset,
            selectedRanges,
            snapshotTexts(undoSnapshots),
            snapshotTexts(redoSnapshots),
            copySnapshots(undoSnapshots),
            copySnapshots(redoSnapshots),
        )

        /**
         * 从一个纯文本草稿起一个新会话。
         *
         * ## 光标默认落在屏幕中间
         *
         * 用户要求：打开编辑页时光标显示在**屏幕中间**，而不是段首或段尾。
         *
         * 道理上说得通：编辑页展示的是"用户长按取到的那一段"，
         * 光标放中间等于"从中间开始改"，上下两半都够得着；
         * 放段尾则一进来就得先滚滚条才能看到光标。
         *
         * 默认值由调用方传入（TranscriptionPolicy 不依赖屏幕尺寸），
         * 这里只做范围收口。
         */
        fun start(text: String, cursorOffset: Int = text.length / 2): EditSessionState =
            EditSessionState(
                originalText = text,
                text = text,
                cursorOffset = clampEditOffsetStatic(text, cursorOffset),
                selectedRanges = null,
                undoHistory = emptyArray(),
                redoHistory = emptyArray(),
            )

        // ---------------------------------------------------------------- 偏移收口
        //
        // 下面三个函数是原版 `clampEditOffset` / `previousEditableOffset` /
        // `nextEditableOffset` 的逐行对应。它们处理两件很容易被忽略的事：
        //
        // 1. **代理对**：光标不能停在 emoji 的中间，否则下一次插入会把字符劈开；
        // 2. **CRLF**：Windows 换行是 `\r\n` 两个字符，光标不能停在它们之间。

        fun clampEditOffsetStatic(text: String, offset: Int): Int {
            var safe = offset.coerceIn(0, text.length)
            if (safe > 0 && safe < text.length &&
                Character.isHighSurrogate(text[safe - 1]) &&
                Character.isLowSurrogate(text[safe])
            ) {
                safe -= 1
            }
            if (safe > 0 && safe < text.length &&
                text[safe - 1] == '\r' && text[safe] == '\n'
            ) {
                safe -= 1
            }
            return safe
        }

        fun previousEditableOffset(text: String, offset: Int): Int {
            val safe = clampEditOffsetStatic(text, offset)
            if (safe <= 0) return safe
            if (safe >= 2 && text[safe - 2] == '\r' && text[safe - 1] == '\n') {
                return safe - 2
            }
            return Character.offsetByCodePoints(text, safe, -1)
        }

        fun nextEditableOffset(text: String, offset: Int): Int {
            val safe = clampEditOffsetStatic(text, offset)
            if (safe >= text.length) return safe
            if (safe + 1 < text.length && text[safe] == '\r' && text[safe + 1] == '\n') {
                return safe + 2
            }
            return Character.offsetByCodePoints(text, safe, 1)
        }
    }

    // ------------------------------------------------------------------ 派生查询

    val isDirty: Boolean get() = text != originalText

    fun clampEditOffset(offset: Int): Int = clampEditOffsetStatic(text, offset)

    /** 有没有选区（原版 `hasEditSelection`）。 */
    fun hasEditSelection(): Boolean =
        selectedRanges?.any { it != null && it.size >= 2 && it[0] != it[1] } == true
}
