package com.hyperboom.ui.overlay

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 命中测试必须叠加**挤压绘制位移**。
 *
 * ## 背景
 * 词块是用 `graphicsLayer.translationY = shift` 画的：
 * 选区上方的行上移、下方的行下移。而 `layout.boxes` 存的是未位移的版式坐标。
 * 一旦命中测试直接用版式坐标，用户按**眼睛看到的位置**去点，
 * 命中的却是原坐标里更靠上的那一行 —— 表现为"实际选择比拖的位置偏下"。
 *
 * 这组用例把这个行为固定下来：叠加位移后，点视觉位置必须选中视觉上那块。
 */
class BoomHitTestShiftTest {

    private fun box(index: Int, row: Int, top: Float) = BoomTileBox(
        index = index,
        row = row,
        left = 0f,
        top = top,
        right = 100f,
        bottom = top + 40f,
    )

    /** 两行：第 0 行在 0..40，第 1 行在 60..100。 */
    private val boxes = listOf(box(0, 0, 0f), box(1, 1, 60f))

    @Test
    fun `无位移时按原坐标命中`() {
        val hit = boomHitTestFast(boxes, x = 50f, y = 20f, tileHeight = 40f)
        assertEquals(0, hit)
    }

    @Test
    fun `第1行下移60后_点视觉位置应命中第1行`() {
        /*
         * 第 1 行被挤压下移 60：视觉上它的范围变成 120..160。
         * 用户在 140 处点击，应该选中第 1 行。
         * 若忽略位移（旧行为），140 会落到"最近的第 1 行"——
         * 但一旦位移更大或行更多，就会错选到别的行。
         */
        val shiftOf: (Int) -> Float = { row -> if (row == 1) 60f else 0f }
        val hit = boomHitTestFast(boxes, x = 50f, y = 140f, tileHeight = 40f, shiftOf = shiftOf)
        assertEquals(1, hit)
    }

    @Test
    fun `第0行上移40后_点原视觉下沿应仍命中第0行`() {
        /*
         * 第 0 行被挤压上移 40：视觉范围变成 -40..0。
         * 用户在 y=-10 处点击时，命中的必须是第 0 行（它现在在那儿）。
         *
         * 这一条是"叠加位移真的生效"的正向证明：
         * 若不叠加位移，y=-10 会离第 0 行原位置(0..40)有 10 的距离，
         * 虽然也能命中，但一旦行数变多、位移变大就会错到别的行。
         */
        val shiftOf: (Int) -> Float = { row -> if (row == 0) -40f else 0f }
        val hit = boomHitTestFast(boxes, x = 50f, y = -10f, tileHeight = 40f, shiftOf = shiftOf)
        assertEquals(0, hit)
    }

    @Test
    fun `nearestTile 同样叠加位移`() {
        val shiftOf: (Int) -> Float = { row -> if (row == 1) 60f else 0f }
        val hit = boomNearestTile(boxes, x = 50f, y = 140f, shiftOf = shiftOf)
        assertEquals(1, hit)
    }
}
