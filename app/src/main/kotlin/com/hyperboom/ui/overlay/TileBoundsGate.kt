package com.hyperboom.ui.overlay

/**
 * 词块矩形上报的门控。
 *
 * ## 它解决的问题
 * 「选中文本后上下滚动，工具栏一直在抖」的根因是一个**反馈环**：
 *
 * ```
 * 滚动一帧
 *   → N 个词块 positionInRoot 全部变化
 *   → onTileBounds 每次变化都 ++版本号
 *   → TextPanel 重组
 *   → boomSelectionRect 重算 → 工具条 y 变 → 布局重排
 *   → onGloballyPositioned 再跑 → 版本号又 +N → …
 * ```
 *
 * 每帧跑好几轮，且每轮落点都可能不同，肉眼就是持续抖动。
 * 单纯把偏移改成浮点、或者在滚动时锁住"上方/下方"的判定，
 * 都只是压低了幅度，环还在。
 *
 * ## 做法
 * 滚动期间**只更新矩形表**（复制"吞入"动画要用最新位置），
 * 版本号冻结；滚动停止后再统一 +1 一次，让上层把位置落到真实值。
 *
 * 这段逻辑必须能脱离 Compose 验证，所以抽成纯类 ——
 * 反馈环是"测试全绿但真机还抖"的典型场景，光靠看代码不够。
 */
class TileBoundsGate {

    private val rects = HashMap<Int, Rect4>()

    /** 当前矩形（复制动画按下那一刻读，不用参与重组）。 */
    fun rectOf(index: Int): Rect4? = rects[index]

    /** 矩形表快照。 */
    fun snapshot(): Map<Int, Rect4> = HashMap(rects)

    /**
     * 上报一个词块的布局矩形。
     *
     * @param scrolling 当前是否正在滚动
     * @return 是否需要让上层重组（滚动中恒为 false）
     */
    fun report(index: Int, rect: Rect4, scrolling: Boolean): Boolean {
        val old = rects[index]
        if (old == rect) return false
        rects[index] = rect
        return !scrolling
    }

    /**
     * 滚动结束：结算一次。
     *
     * @return 是否发生了需要通知上层的改动
     */
    fun settle(): Boolean = rects.isNotEmpty()

    data class Rect4(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
    }
}
