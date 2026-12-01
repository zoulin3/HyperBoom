package com.hyperboom.capture.root

/**
 * 判断「系统给出的光标/选区下标」能不能用来定位指纹标记。
 *
 * ## 为什么需要这个判据
 *
 * `AccessibilityNodeInfo.textSelectionStart/End` 有两个完全不同的来源：
 *
 * 1. **用户在当前节点里点过一下** → 折叠光标（start == end），
 *    位置通常就在刚才触点附近，是可靠的位置信息；
 * 2. **系统选择器高亮了某段文字** → 非折叠选区（start != end），
 *    起点恒为高亮开始处，**和用户这次长按的位置毫无关系**。
 *
 * 第 2 种就是用户报的问题：「部分文字被系统选择器高亮时，
 * 不管我按在哪里，指纹都跑到高亮那块」。
 * 因为旧实现直接采信 `textSelectionStart`，只要存在高亮就被它带偏。
 *
 * ## 规则
 *
 * - 非折叠选区（start != end）：**拒绝**。高亮位置与触点无关。
 * - 折叠光标：只有与几何估算相差不超过 [AGREEMENT_CHARS] 个字时才采信。
 *   差异过大说明那是上一次交互留下的旧光标，用它会比估算更错。
 * - 下标越界或为负：拒绝。
 *
 * 纯函数，便于单测：不依赖 Android 节点对象。
 */
internal object CaretAgreement {

    /** 光标与几何估算允许相差的字数。 */
    const val AGREEMENT_CHARS: Int = 1

    fun accept(selectionStart: Int, selectionEnd: Int, textLength: Int, estimate: Int): Int? {
        if (textLength <= 0) return null
        if (selectionStart < 0 || selectionStart >= textLength) return null
        if (selectionEnd < 0 || selectionEnd >= textLength) return null
        /* 非折叠 = 高亮选区，与本次触点无关。 */
        if (selectionStart != selectionEnd) return null
        /* 折叠光标也要与估算一致，否则是旧光标。 */
        val distance = kotlin.math.abs(selectionStart - estimate)
        return if (distance <= AGREEMENT_CHARS) selectionStart else null
    }
}