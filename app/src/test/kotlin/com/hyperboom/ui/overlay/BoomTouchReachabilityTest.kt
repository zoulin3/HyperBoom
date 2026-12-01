package com.hyperboom.ui.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * **触摸可达性**回归：验证被挤压顶开的首/末行仍能收到事件。
 *
 * ## 这个测试补的是什么缺口
 * 之前的渲染器只调 `boomHitTestFast`，它算的是"坐标 → 最近词块"，
 * 属于纯几何。而真机点不中的根因不在几何，而在**Compose 的命中测试边界**：
 * 词块被 graphicsLayer 移出节点后，事件根本到不了 pointerInput，
 * 于是几何算得再对也没用 —— 这就是"渲染器全绿、真机点不中"的假绿。
 *
 * 这里显式建模"节点边界"，把那种假绿堵掉：
 * - 手势节点的高度 = 内容高 + 上下可触摸 padding；
 * - 被挤压的行若超出该范围，判定为**不可达**，测试失败。
 *
 * padding 的取值与真机 `.padding(vertical = squeezeLiftPx)` 一致。
 */
class BoomTouchReachabilityTest {

    private val outDir = File("build/boom-probe")

    /** 与真机同源的常量（密度 2.75，520dpi 机型的实测值）。 */
    private val density = 2.75f
    private val tileHeightPx = 37f * density
    private val padPx = ROW_BOX_PAD_PX
    private val squeezeLiftPx = (tileHeightPx + padPx * 2f) * BoomSpec.SqueezeFactor

    private val longText =
        "今天下午三点在会议室开项目评审会，请大家提前准备好各自的材料。" +
            "第二部分是关于下季度的预算规划，财务那边会给出详细的数据。" +
            "最后我们讨论一下人员安排，看看有没有需要调整的地方。"

    private val tiles = listOf(
        "今天", "下午", "三点", "在", "会议室", "开", "项目", "评审", "会", "，",
        "请", "大家", "提前", "准备", "好", "各自", "的", "材料", "。",
        "第二", "部分", "是", "关于", "下", "季度", "的", "预算", "规划", "，",
        "财务", "那边", "会", "给出", "详细", "的", "数据", "。",
        "最后", "我们", "讨论", "一下", "人员", "安排", "，",
    )

    /**
     * 核心断言：**任何一行的视觉位置，都必须落在手势节点的可达范围内**。
     *
     * 目标行 = 首行（上移最多）或末行（下移最多），
     * 这两行最容易被顶出节点边界。
     */
    private fun assertRowReachable(preSelected: Set<String>, label: String) {
        val probe = BoomInteractionProbe.probePress(
            text = longText,
            tilesOverride = tiles,
            pressX = 20f,
            pressY = 20f,
            label = "$label/measure",
            outFile = File(outDir, "_reach_measure.png"),
            preSelected = preSelected,
        )

        val layout = BoomInteractionProbe.lastLayout
        assertNotNull("必须有版式结果", layout)

        val boxes = layout!!.boxes
        /* tiles 是 List<String>，直接按文字匹配。 */
        val preIdx = tiles.indices.filter { tiles[it] in preSelected }.toSet()
        val rows = preIdx.mapNotNull { boxes.getOrNull(it)?.row }
        val minRow = rows.minOrNull() ?: -1
        val maxRow = rows.maxOrNull() ?: -1

        /*
         * 手势节点的可达范围（内容坐标系）：
         * 真机在外面包了一层 padding(vertical = squeezeLiftPx)，
         * 所以可达范围是 [-squeezeLiftPx, layoutHeight + squeezeLiftPx]。
         */
        val reachTop = -squeezeLiftPx
        val reachBottom = layout.height + squeezeLiftPx

        /* 检查每一行被挤压后的视觉上下沿是否都在可达范围内。 */
        (0 until layout.rowCount).forEach { row ->
            val rowBoxes = boxes.filter { it.row == row }
            if (rowBoxes.isEmpty()) return@forEach
            val top = rowBoxes.minOf { it.top as Float }
            val bottom = rowBoxes.maxOf { it.bottom as Float }
            /* 用整数重载，避免浮点重载的歧义。 */
            val shift = boomRowShift(row, minRow, maxRow) * squeezeLiftPx
            val visTop = top + shift
            val visBottom = bottom + shift

            assertTrue(
                "$label: 第 $row 行上沿 $visTop 超出可达范围 $reachTop —— 会被判为点不中",
                visTop >= reachTop - 0.5f,
            )
            assertTrue(
                "$label: 第 $row 行下沿 $visBottom 超出可达范围 $reachBottom —— 会被判为点不中",
                visBottom <= reachBottom + 0.5f,
            )
        }
        assertTrue("必须出图", probe.outFile.isFile)
    }

    @Test
    fun `无选区_所有行可达`() {
        assertRowReachable(emptySet(), "无选区")
    }

    @Test
    fun `选中中段_首末行仍可达`() {
        assertRowReachable(setOf("项目", "评审"), "选中中段")
    }

    @Test
    fun `选中首行_末行仍可达`() {
        assertRowReachable(setOf("今天", "下午"), "选中首行")
    }

    @Test
    fun `选中末行_首行仍可达`() {
        assertRowReachable(setOf("人员", "安排"), "选中末行")
    }

    /**
     * 验证命中测试的上限足够大：点首行**上方的空白**也能命中首行。
     *
     * 真机上用户常压在字的边缘或稍上方，
     * 若距离上限太小就会完全没有反应。
     */
    @Test
    fun `首行上方空白处点击_仍命中首行`() {
        val r = BoomInteractionProbe.probePress(
            text = longText,
            tilesOverride = tiles,
            pressX = 40f,
            pressY = -6f,
            label = "首行上方空白",
            outFile = File(outDir, "reach_above_first.png"),
        )
        assertNotNull("首行上方一点也应命中首行", r.hitIndex)
        assertEquals("应命中第一个词块", 0, r.hitIndex)
    }

    @Test
    fun `末行下方空白处点击_仍命中末行`() {
        val measure = BoomInteractionProbe.probePress(
            text = longText,
            tilesOverride = tiles,
            pressX = 20f,
            pressY = 20f,
            label = "measure",
            outFile = File(outDir, "_reach_measure2.png"),
        )
        val r = BoomInteractionProbe.probePress(
            text = longText,
            tilesOverride = tiles,
            pressX = 40f,
            pressY = measure.layoutHeight + 6f,
            label = "末行下方空白",
            outFile = File(outDir, "reach_below_last.png"),
        )
        assertNotNull("末行下方一点也应命中末行", r.hitIndex)
    }
}
