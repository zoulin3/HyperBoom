package com.hyperboom.ui.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 高亮块与词块一一对应，**永不跨词块合并**。
 *
 * 用户的历史反馈：
 * 1. "高亮部分黏在一起" → 相邻词块要分开；
 * 2. "斩词后每个字都要独立显示" → 单字不能连成一片；
 * 3. "但要遵循语义，词组就连在一起" → 词块内部本身就是连续的（天然满足）。
 *
 * 因为 splitIntoBoomTiles 已按 ICU 词边界切分，
 * "一个词块 = 一个语义单位"，所以"一词块一高亮块"就是最终的语义化规则。
 */
class BoomSplitHighlightTest {

    private fun layoutOf(n: Int, tileHeight: Float = 100f) = BoomLayoutResult(
        boxes = List(n) { i ->
            BoomTileBox(
                index = i,
                row = 0,
                left = i * 110f,
                top = 0f,
                right = i * 110f + 100f,
                bottom = tileHeight,
            )
        },
        rowCount = 1,
        height = tileHeight,
    )

    @Test
    fun `相邻词块各自一个高亮块_不再黏在一起`() {
        val runs = computeBoomRuns(
            layout = layoutOf(3),
            selected = setOf(0, 1),
            tileHeight = 100f,
        )
        assertEquals("两个词块必须是两个高亮块", 2, runs.size)
    }

    @Test
    fun `单个词块内部仍是一整块`() {
        val runs = computeBoomRuns(
            layout = layoutOf(1),
            selected = setOf(0),
            tileHeight = 100f,
        )
        val rect = runs.values.single()
        // 词块本身就是词组时，高亮正好贴合它 → 词组是连着的
        assertEquals(0f, rect.left, 0.01f)
        assertEquals(100f, rect.right, 0.01f)
    }

    @Test
    fun `紧贴的词块也不合并`() {
        val tight = BoomLayoutResult(
            boxes = List(2) { i ->
                BoomTileBox(
                    index = i,
                    row = 0,
                    left = i * 100f,
                    top = 0f,
                    right = i * 100f + 100f,
                    bottom = 100f,
                )
            },
            rowCount = 1,
            height = 100f,
        )
        val runs = computeBoomRuns(
            layout = tight,
            selected = setOf(0, 1),
            tileHeight = 100f,
        )
        assertEquals("几何贴合也必须分开", 2, runs.size)
    }

    @Test
    fun `每个高亮块尺寸等于对应词块`() {
        val layout = layoutOf(4)
        val runs = computeBoomRuns(
            layout = layout,
            selected = setOf(1, 3),
            tileHeight = 100f,
        )
        assertEquals(2, runs.size)
        layout.boxes.filter { it.index in setOf(1, 3) }.forEach { box ->
            val rect = runs.values.first { kotlin.math.abs(it.left - box.left) < 0.01f }
            assertEquals(box.left, rect.left, 0.01f)
            assertEquals(box.right, rect.right, 0.01f)
            assertEquals(box.top, rect.top, 0.01f)
        }
    }

    @Test
    fun `跨行的选区每行各自独立`() {
        val layout = BoomLayoutResult(
            boxes = listOf(
                BoomTileBox(0, 0, 0f, 0f, 100f, 100f),
                BoomTileBox(1, 0, 110f, 0f, 210f, 100f),
                BoomTileBox(2, 1, 0f, 120f, 100f, 220f),
            ),
            rowCount = 2,
            height = 220f,
        )
        val runs = computeBoomRuns(layout, setOf(0, 1, 2), 100f)
        assertEquals(3, runs.size)
        assertEquals(2, runs.keys.map { it.row }.distinct().size)
    }

    @Test
    fun `高亮 key 与选中状态无关_避免重新入场动画`() {
        val layout = layoutOf(3)
        // 只选第 1 块
        val single = computeBoomRuns(layout, setOf(1), 100f)
        // 再选上第 0 块
        val both = computeBoomRuns(layout, setOf(0, 1), 100f)
        val keyForSecond = single.keys.single()
        assertTrue(
            "同一个词块的 key 不能因为多选就变",
            both.containsKey(keyForSecond),
        )
    }

    @Test
    fun `空选区不产生任何高亮`() {
        assertTrue(computeBoomRuns(layoutOf(3), emptySet(), 100f).isEmpty())
    }
}
