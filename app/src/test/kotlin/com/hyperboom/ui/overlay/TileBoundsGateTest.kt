package com.hyperboom.ui.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 栏杆测试：滚动期间**绝不能**让上层重组。
 *
 * ## 为什么这条值得单独测
 * 「选中文本后上下滚动，工具栏一直在抖」是反馈环造成的，
 * 而不是某个公式算错。反馈环的特点是：
 * 每个函数单独看都"没错"，跑起来才抖 —— 只能靠断言**调用次数**来锁。
 *
 * 这里模拟真机一轮滚动的调用序列：每帧 N 个词块各上报一次。
 * 如果门控失效（滚动中也返回 true），版本号在一帧内涨 N 次，
 * 上层重组 N 次，就回到抖动。
 */
class TileBoundsGateTest {

    private fun rect(top: Float) = TileBoundsGate.Rect4(0f, top, 100f, top + 40f)

    @Test
    fun scrollingNeverRequestsRecompose() {
        val gate = TileBoundsGate()
        var recomposeCount = 0

        /* 60 帧 × 40 个词块 = 2400 次上报，全部发生在滚动中。 */
        for (frame in 0 until 60) {
            for (i in 0 until 40) {
                if (gate.report(i, rect(i * 40f - frame * 3f), scrolling = true)) {
                    recomposeCount++
                }
            }
        }

        assertEquals("滚动期间不得触发任何一次重组", 0, recomposeCount)
    }

    @Test
    fun rectsStillUpdateWhileScrolling() {
        val gate = TileBoundsGate()
        gate.report(0, rect(100f), scrolling = false)
        assertEquals(100f, gate.rectOf(0)!!.top, 0.01f)

        /* 滚动中位置变了 —— 表要更新（复制动画要用），但不能通知上层。 */
        assertFalse(gate.report(0, rect(70f), scrolling = true))
        assertEquals("矩形表必须保持最新", 70f, gate.rectOf(0)!!.top, 0.01f)
    }

    @Test
    fun settleReportsOnce() {
        val gate = TileBoundsGate()
        for (i in 0 until 10) gate.report(i, rect(i * 40f), scrolling = true)
        assertTrue("滚动结束后应结算一次", gate.settle())
    }

    @Test
    fun idleReportStillNotifies() {
        val gate = TileBoundsGate()
        assertTrue("非滚动状态下变化要通知上层", gate.report(0, rect(100f), scrolling = false))
        assertFalse("值没变就不该通知", gate.report(0, rect(100f), scrolling = false))
    }

    /**
     * 关键不变量：一帧内不管多少个词块上报，非滚动状态最多通知 N 次；
     * 滚动状态恒为 0。用两组对照确保门控是真的在起作用，不是"碰巧为 0"。
     */
    @Test
    fun gateActuallyGates() {
        val idle = TileBoundsGate()
        val idleHits = (0 until 40).count { idle.report(it, rect(it * 40f), scrolling = false) }

        val busy = TileBoundsGate()
        val busyHits = (0 until 40).count { busy.report(it, rect(it * 40f), scrolling = true) }

        assertEquals(40, idleHits)
        assertEquals(0, busyHits)
    }
}
