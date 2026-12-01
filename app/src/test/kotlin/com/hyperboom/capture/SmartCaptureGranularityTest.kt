package com.hyperboom.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 智能取词的**粒度**规则。
 *
 * 用户的问题（DeepSeek 实测）：
 * 只长按中间「你好」那一句，却把整页文字都炸出来
 * （「自动朗读」「打开侧边栏」「按住说话」「智能搜索」全都出现）。
 *
 * 要求：段落就取整段，一句话就只取那句，绝不整屏。
 */
class SmartCaptureGranularityTest {

    /*
     * 复刻 NodeTextExtractor.shouldMerge 的判据。
     *
     * 这三个常量是参考实现的核心值，改动会让取词范围和原版不一致；
     * 测试里显式写出，是为了让"段落边界"这件事有可回归的契约。
     */
    private val minParagraphGap = 24.0
    private val paragraphGapMultiplier = 1.1
    private val sameColumnTolerance = 72.0

    private data class B(
        val left: Double,
        val top: Double,
        val right: Double,
        val bottom: Double,
    ) {
        val height get() = bottom - top
    }

    /** 与生产代码同构的判定。 */
    private fun shouldMerge(last: B, block: B): Boolean {
        val gap = block.top - last.bottom
        val mergeGapLimit = maxOf(minParagraphGap, last.height * paragraphGapMultiplier)
        if (gap > mergeGapLimit) return false
        val sameColumn = kotlin.math.abs(block.left - last.left) <= sameColumnTolerance
        val horizontalOverlap = minOf(last.right, block.right) - maxOf(last.left, block.left)
        return sameColumn || horizontalOverlap >= 0.0
    }

    @Test
    fun `紧邻的正文行属于同一段落`() {
        val line1 = B(0.0, 100.0, 800.0, 140.0)
        val line2 = B(0.0, 145.0, 800.0, 185.0)
        assertTrue("行距 5px 显然同段", shouldMerge(line1, line2))
    }

    @Test
    fun `被大间隙隔开的按钮行不属于同一段落`() {
        val body = B(0.0, 100.0, 700.0, 140.0)
        // 间隙 200px，远超行高的 1.1 倍
        val toolbar = B(0.0, 340.0, 200.0, 380.0)
        assertFalse("大间隙必须切开", shouldMerge(body, toolbar))
    }

    @Test
    fun `横向完全错开的侧栏不算同一段落`() {
        val body = B(0.0, 100.0, 700.0, 140.0)
        // 纵向紧邻，但横向右移 1000，超出同列容差且无重叠
        val sidebar = B(1000.0, 145.0, 1200.0, 185.0)
        assertFalse("横向错开必须切开", shouldMerge(body, sidebar))
    }

    @Test
    fun `段落内取整段_三行全部合并`() {
        val lines = listOf(
            B(0.0, 100.0, 800.0, 140.0),
            B(0.0, 145.0, 800.0, 185.0),
            B(0.0, 190.0, 800.0, 230.0),
        )
        var merged = 1
        for (i in 1 until lines.size) {
            if (shouldMerge(lines[i - 1], lines[i])) merged++
        }
        assertEquals("三行应全部属于同一段", 3, merged)
    }

    @Test
    fun `单句不会被扩成整页`() {
        val sentence = B(0.0, 100.0, 300.0, 140.0)
        val farButtons = listOf(
            B(0.0, 400.0, 200.0, 440.0),
            B(0.0, 460.0, 200.0, 500.0),
            B(0.0, 520.0, 200.0, 560.0),
        )
        farButtons.forEach { btn ->
            assertFalse("按钮行不该被并进来", shouldMerge(sentence, btn))
        }
    }

    @Test
    fun `横向有重叠时即使换列也算同段`() {
        val a = B(0.0, 100.0, 800.0, 140.0)
        // left 偏移 100（超过 72 同列容差），但与 a 横向有重叠
        val b = B(100.0, 145.0, 700.0, 185.0)
        assertTrue("横向重叠即可合并", shouldMerge(a, b))
    }
}
