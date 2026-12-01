package com.hyperboom.ui.overlay

/**
 * 词块快照：转场残影的数据来源。
 *
 * 对应 NovaText `ModeTransitionChip`（start/end/x/y），
 * 但我们需要文字和尺寸才能把残影画回来。
 */
data class ChipGhostSeed(
    /** 在词块表里的下标。 */
    val index: Int,
    /** 词块文字。 */
    val text: String,
    /** 相对内容区原点左上角的位置（px）。 */
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
    /** 是否处于选中态 —— 残影要用选中色画，否则视觉上"选中突然没了"。 */
    val selected: Boolean,
    /** 该词块在全文中的字符区间（`BoomTile.start` / `end`），用于转场时把单字对齐到原词位置。 */
    val start: Int = -1,
    val end: Int = -1,
) {
    /** 覆盖指定字符区间的残影（`BigCursorView` 里"单字起始位置取原词"的对应物）。 */
    fun coversOffset(offset: Int): Boolean = offset in start until end
}
