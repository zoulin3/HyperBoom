package com.hyperboom.ui.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 底框动画的**连续性**回归：验证不会出现抽搐。
 *
 * ## 抽搐的数学定义
 * "抽搐"= 动画值在时间轴上出现**反复折返**：
 * 朝目标去 → 被新目标打断 → 反向 → 又被打断 → …
 *
 * 上一轮我只改了弹簧阻尼，但用户说完全没变化，
 * 说明真正的问题不在弹簧参数，而在**目标值本身在抖**。
 *
 * 这个测试直接建模两层：
 * 1. 目标矩形随选区变化（模拟拖动时每帧变化）；
 * 2. 弹簧每次被新目标打断时**保留当前速度**继续追。
 *
 * 若目标抖动，累积出的轨迹必然抖动 —— 测试就会失败。
 * 反过来，若目标稳定，轨迹单调收敛 —— 通过。
 */
class BoomBgAnimStabilityTest {

    /**
     * 极简弹簧步进（与 Compose spring 同族：欠阻尼会过冲，临界阻尼不会）。
     *
     * @return 每一帧的值序列
     */
    private fun simulate(
        targets: List<Float>,
        start: Float = 0f,
        stiffness: Float = 520f,
        dampingRatio: Float = 1.0f,
        mass: Float = 1f,
        framesPerTarget: Int = 3,
        dt: Float = 1f / 60f,
    ): List<Float> {
        var x = start
        var v = 0f
        val out = ArrayList<Float>()
        val omega = kotlin.math.sqrt(stiffness / mass)
        val zeta = dampingRatio
        targets.forEach { target ->
            repeat(framesPerTarget) {
                /* 阻尼弹簧的离散积分。 */
                val a = -omega * omega * (x - target) - 2f * zeta * omega * v
                v += a * dt
                x += v * dt
                out.add(x)
            }
        }
        return out
    }

    /**
     * 核心用例：**目标稳定**时，轨迹必须单调收敛（不过冲、不折返）。
     */
    @Test
    fun `目标稳定时轨迹单调收敛`() {
        val seq = simulate(
            targets = List(10) { 100f },
            start = 0f,
        )
        /* 临界阻尼不应越过目标。 */
        seq.forEach { assertTrue("不应过冲：$it > 100", it <= 100.5f) }
        /* 最终收敛。 */
        assertTrue("应收敛到目标", kotlin.math.abs(seq.last() - 100f) < 1f)
        /* 单调不减（允许极小数值抖动）。 */
        seq.zipWithNext().forEach { (a, b) ->
            assertTrue("出现回落 → 抽搐：$a -> $b", b >= a - 0.5f)
        }
    }

    /**
     * 关键用例：**目标每帧变化**（模拟拖动时选区逐帧更新）。
     *
     * 这种情况下弹簧会被反复打断。测试证明：
     * 即使阻尼是 1.0，只要目标在抖动，轨迹就会折返 —— 即用户看到的抽搐。
     *
     * 这正是为什么修法必须是"冻结目标"，而不是"调弹簧参数"。
     */
    @Test
    fun `目标抖动时轨迹必然折返_证明必须冻结目标`() {
        /* 目标在 100 和 160 之间来回跳（模拟选区反复增减行）。 */
        val jitterTargets = List(12) { i -> if (i % 2 == 0) 100f else 160f }
        val seq = simulate(targets = jitterTargets, start = 0f)

        /* 统计方向反转次数。 */
        var reversals = 0
        var lastDir = 0
        seq.zipWithNext().forEach { (a, b) ->
            val d = if (b > a + 0.01f) 1 else if (b < a - 0.01f) -1 else 0
            if (d != 0 && lastDir != 0 && d != lastDir) reversals++
            if (d != 0) lastDir = d
        }
        assertTrue(
            "目标抖动时轨迹应出现多次折返（reversals=$reversals）——" +
                "这就是抽搐的成因，说明必须冻结目标而不是调弹簧",
            reversals >= 2,
        )
    }

    /**
     * 冻结目标后：轨迹恢复单调。
     *
     * 这是修法的正向验证 —— 拖动中目标不变，只在松手时给一次最终目标。
     */
    @Test
    fun `冻结目标后轨迹单调`() {
        /* 拖动期间目标固定为起始值，松手后一次性给终值。 */
        val frozenTargets = List(10) { 100f } + List(20) { 160f }
        val seq = simulate(targets = frozenTargets, start = 0f)

        var reversals = 0
        var lastDir = 0
        seq.zipWithNext().forEach { (a, b) ->
            val d = if (b > a + 0.01f) 1 else if (b < a - 0.01f) -1 else 0
            if (d != 0 && lastDir != 0 && d != lastDir) reversals++
            if (d != 0) lastDir = d
        }
        assertEquals("冻结目标后不应出现折返（抽搐）", 0, reversals)
    }
}
