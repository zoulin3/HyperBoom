package com.hyperboom.ui.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 逐行点击可达性：**每一行都必须能点中**，包括首行和末行。
 *
 * ## 为什么单独写这个
 * 用户反复报"最顶和最底那行点了完全没反应，要点第二行才有几率"。
 * 这不是几何问题（`boomHitTestFast` 本身算得对），
 * 而是**手势节点边界**问题：被挤压顶开的行跑到了节点外。
 *
 * 本测试用真机同源的版式 + 命中测试，对**每一行**取中心点逐一验证：
 * - 无选区时（无挤压）；
 * - 有选区时（首行上移、末行下移 —— 最容易失效的情形）。
 */
class BoomRowClickabilityTest {

    private val outDir = File("build/boom-probe")

    private val text =
        "今天下午三点在会议室开项目评审会，请大家提前准备好各自的材料。" +
            "第二部分是关于下季度的预算规划，财务那边会给出详细的数据。" +
            "最后我们讨论一下人员安排，看看有没有需要调整的地方。" +
            "会议结束后请把纪要发到群里，方便没参加的同事了解情况。"

    private val tiles = listOf(
        "今天", "下午", "三点", "在", "会议室", "开", "项目", "评审", "会", "，",
        "请", "大家", "提前", "准备", "好", "各自", "的", "材料", "。",
        "第二", "部分", "是", "关于", "下", "季度", "的", "预算", "规划", "，",
        "财务", "那边", "会", "给出", "详细", "的", "数据", "。",
        "最后", "我们", "讨论", "一下", "人员", "安排", "，",
        "看看", "有没有", "需要", "调整", "的", "地方", "。",
        "会议", "结束", "后", "请", "把", "纪要", "发到", "群里", "，",
        "方便", "没", "参加", "的", "同事", "了解", "情况", "。",
    )

    /**
     * 核心：**逐行取中心点点击，每一行都必须命中**。
     *
     * @param preSelected 预选词（模拟面板展开、行被挤压的状态）
     */
    private fun assertEveryRowClickable(preSelected: Set<String>, label: String) {
        val probe = BoomInteractionProbe.probePress(
            text = text,
            tilesOverride = tiles,
            pressX = 20f,
            pressY = 20f,
            label = "$label/measure",
            outFile = File(outDir, "_row_measure.png"),
            preSelected = preSelected,
        )
        val layout = BoomInteractionProbe.lastLayout
        assertNotNull("必须有版式", layout)
        val boxes = layout!!.boxes

        val preIdx = tiles.indices.filter { tiles[it] in preSelected }.toSet()
        val rows = preIdx.mapNotNull { boxes.getOrNull(it)?.row }
        val minRow = rows.minOrNull() ?: -1
        val maxRow = rows.maxOrNull() ?: -1

        /* 逐行验证。 */
        for (row in 0 until layout.rowCount) {
            val rowBoxes = boxes.filter { it.row == row }
            if (rowBoxes.isEmpty()) continue

            /* 取该行第一个词块的中心作为点击点（视觉位置，含挤压位移）。 */
            val first = rowBoxes.minByOrNull { it.left }!!
            val shift = boomRowShift(row, minRow, maxRow) *
                ((TILE_H + ROW_BOX_PAD_PX * 2f) * BoomSpec.SqueezeFactor)
            val cx = (first.left + first.right) / 2f
            val cy = (first.top + first.bottom) / 2f + shift

            val r = BoomInteractionProbe.probePress(
                text = text,
                tilesOverride = tiles,
                pressX = cx,
                pressY = cy,
                label = "$label/第$row 行",
                outFile = File(outDir, "${label}_row$row.png"),
                preSelected = preSelected,
            )
            assertNotNull(
                "$label：第 $row 行（y=$cy）点不中！这是用户报的\"首末行没反应\"。",
                r.hitIndex,
            )
        }
        assertTrue(probe.outFile.isFile)
    }

    @Test
    fun `无选区_每行都可点`() {
        assertEveryRowClickable(emptySet(), "noSel")
    }

    @Test
    fun `选中中段_每行都可点`() {
        assertEveryRowClickable(setOf("项目", "评审"), "midSel")
    }

    @Test
    fun `选中首行_每行都可点`() {
        assertEveryRowClickable(setOf("今天", "下午"), "firstSel")
    }

    @Test
    fun `选中末行_每行都可点`() {
        assertEveryRowClickable(setOf("方便", "没"), "lastSel")
    }

    /**
     * 原点必须落在**指定字符**对应的词块上。
     *
     * 这是用户澄清过的需求："我按的是哪个词，圆点就落在这扇窗里那个词上"。
     * 验证方法：给定 anchorOffset，检查算出的 marker 位置是否落在
     * 该词块的矩形范围内。
     */
    @Test
    fun `原点落在anchorOffset对应的词块上`() {
        val probe = BoomInteractionProbe.probePress(
            text = text,
            tilesOverride = tiles,
            pressX = 20f,
            pressY = 20f,
            label = "anchorMeasure",
            outFile = File(outDir, "_anchor_measure.png"),
        )
        val layout = BoomInteractionProbe.lastLayout!!
        val built = BoomInteractionProbe.lastTiles
        assertNotNull("必须有词块表", built)

        /* 逐个词块验证：它的 anchorOffset 必须解析回它自己。 */
        built!!.forEachIndexed { idx, tile ->
            val midOffset = (tile.start + tile.end) / 2
            val resolved = markerTileIndex(built, midOffset)
            assertEquals(
                "字符偏移 $midOffset 应解析到词块 $idx ('${tile.text}')",
                idx,
                resolved,
            )
            /* 且该词块有合法矩形（圆点能画出来）。 */
            assertNotNull("词块 $idx 必须有版式矩形", layout.boxes.getOrNull(idx))
        }
    }

    private companion object {
        const val TILE_H = 37f * 2.75f
    }
}
