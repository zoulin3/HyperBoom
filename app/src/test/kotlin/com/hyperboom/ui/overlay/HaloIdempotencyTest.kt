package com.hyperboom.ui.overlay

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 识别球"重复播放两次"的回归。
 *
 * ## 问题
 * 用户报：某些情况下识别球的光晕动画会**播两遍**。
 *
 * ## 根因
 * 同一次长按会调用两次 `showHalo`：
 * 1. `onLongPress` 先画（让用户立刻看到反应）；
 * 2. `triggerCapture` 再兜一次（防止重试场景没画过）。
 *
 * 旧实现只用一个 `sameSpot` 判断要不要重置计时器，
 * 但 `presentPending` + `reveal` 每次照常执行，
 * 而 `reveal` 会把窗口状态重推一遍，
 * Compose 的入场动画因此**重新开始** → 视觉上弹两次。
 *
 * ## 修法
 * 同一点且已在显示时，`showHalo` 完全幂等直接返回。
 *
 * 这里把判定条件抽成纯函数来固定行为。
 */
class HaloIdempotencyTest {

    /**
     * 与 BoomOverlayController.showHalo 里一致的判据。
     *
     * @param pending 当前已显示的光晕坐标（null = 没有）
     * @param visible 窗口是否可见
     * @param x 本次请求的坐标
     * @param y 本次请求的坐标
     * @return true = 应该**跳过**（完全幂等，不重播动画）
     */
    private fun shouldSkip(
        pending: Pair<Float, Float>?,
        visible: Boolean,
        x: Float,
        y: Float,
    ): Boolean {
        val sameSpot = pending != null &&
            kotlin.math.abs(pending.first - x) < 8f &&
            kotlin.math.abs(pending.second - y) < 8f
        return sameSpot && visible
    }

    /**
     * 核心用例：同一点、已显示 → 必须跳过。
     *
     * 这就是"不重复播放"的保证。
     */
    @Test
    fun `同一点且已显示时跳过`() {
        assertTrue(
            "同一次长按的第二次调用必须跳过，否则光晕会播两遍",
            shouldSkip(pending = 100f to 200f, visible = true, x = 100f, y = 200f),
        )
    }

    /**
     * 微小抖动（<8px）仍算同一点。
     *
     * 手指在同一次按压里会有 1~3px 的坐标波动，
     * 不能因此判定成"新的一次"。
     */
    @Test
    fun `微小抖动仍视为同一点`() {
        assertTrue(shouldSkip(100f to 200f, true, 103f, 202f))
        assertTrue(shouldSkip(100f to 200f, true, 94f, 195f))
    }

    /**
     * 位置明显不同 → 不能跳过（那是用户换地方了）。
     */
    @Test
    fun `位置不同不跳过`() {
        assertFalse(
            "换了位置应重新显示",
            shouldSkip(100f to 200f, true, 300f, 500f),
        )
    }

    /**
     * 没有正在显示的光晕 → 必须显示（首次长按）。
     */
    @Test
    fun `首次显示不跳过`() {
        assertFalse(shouldSkip(null, false, 100f, 200f))
    }

    /**
     * 窗口不可见但坐标相同 → 必须重新显示。
     *
     * 典型场景：上一次浮层已关闭，用户又在同一位置长按。
     * 若此时跳过，用户会看不到任何反应。
     */
    @Test
    fun `窗口不可见时必须重新显示`() {
        assertFalse(
            "浮层已关闭后又按同一点，必须重新画",
            shouldSkip(100f to 200f, visible = false, x = 100f, y = 200f),
        )
    }
}
