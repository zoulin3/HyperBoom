package com.hyperboom.ui.overlay

/**
 * 「提取」三颗胶囊的纯几何。
 *
 * ## 为什么要单独抽出来
 * 这块位置算法已经被改过好几轮（贴右沿 → 贴下沿 → 底框上方左对齐），
 * 每改一次，JVM 渲染校验（[com.hyperboom.ui.overlay.ExtractBubbleProbe]）
 * 里那份手抄的副本就落后一次 —— 结果就是"测试全绿但真机还是歪的"。
 *
 * 现在只有这一份：主界面（TextPanel）和渲染校验都调 [compute]，
 * 参数是纯 Float，不依赖 Compose，JVM 单测能直接跑。
 *
 * ## 目标位置（用户红框）
 * 三颗胶囊竖排、整体位于**底框上沿之上**，左沿与底框左沿对齐；
 * 纵向以**工具条上沿**为基准向上生长（工具条骑在底框上沿上，只对齐底框上沿会被压住）。
 */
object ExtractBubbleGeometry {

    /**
     * @param x        胶囊列左上角 x（本层局部坐标）
     * @param y        胶囊列左上角 y（本层局部坐标）
     * @param columnH  整列高度 = 3 颗 + 2 道间距
     * @param clamped  是否被边界夹过（贴边/贴顶），用于日志排查
     */
    data class Placement(
        val x: Float,
        val y: Float,
        val columnH: Float,
        val clampedX: Boolean,
        val clampedY: Boolean,
    )

    /**
     * @param selLeft/selTop/selRight/selBottom 选区矩形（**根坐标** px）
     * @param originX/originY   本层内容原点（根坐标）
     * @param availW            本层可用宽度 px
     * @param barY              工具条上沿 y（本层局部坐标）
     * @param padPx             底框相对选区的外扩量（ROW_BOX_PAD_PX）
     * @param bubbleWPx         单颗胶囊宽 px
     * @param columnHPx         整列高度 px（3×高 + 2×间距，按设计常量算，不用实测高度）
     * @param alignShiftPx      胶囊视觉左沿的额外左移量
     * @param marginPx          屏幕安全边距
     * @param gapAboveToolbarPx 胶囊列底边与工具条上沿之间留的空
     */
    fun compute(
        selLeft: Float,
        selTop: Float,
        selRight: Float,
        selBottom: Float,
        originX: Float,
        originY: Float,
        availW: Float,
        barY: Float,
        padPx: Float,
        bubbleWPx: Float,
        columnHPx: Float,
        alignShiftPx: Float,
        marginPx: Float,
        gapAboveToolbarPx: Float,
    ): Placement {
        val bgLeftLocal = selLeft - originX
        val rawX = bgLeftLocal - alignShiftPx
        val maxX = (availW - bubbleWPx - marginPx).coerceAtLeast(marginPx)
        val x = rawX.coerceIn(marginPx, maxX)

        val rawY = barY - gapAboveToolbarPx - columnHPx
        val y = if (rawY >= marginPx) rawY else marginPx

        return Placement(
            x = x,
            y = y,
            columnH = columnHPx,
            clampedX = x != rawX,
            clampedY = y != rawY,
        )
    }
}
