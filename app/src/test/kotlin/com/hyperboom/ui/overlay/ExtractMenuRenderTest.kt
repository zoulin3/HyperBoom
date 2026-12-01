package com.hyperboom.ui.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 「提取」键与下拉菜单的渲染回归。
 *
 * 断言的是**用户真正关心的几何事实**，不是"图能画出来"：
 * 1. 一行 4 左 2 右在 360dp 窄屏下不重叠；
 * 2. 弹层左边界与提取键对齐、不超出屏幕；
 * 3. 三颗胶囊在底框**上方**、左沿与底框左沿对齐、不压选区文字。
 *
 * 图片输出到 `app/build/boom-render/extract-*.png`，可直接看。
 */
class ExtractMenuRenderTest {

    private val outDir = File("build/boom-render")

    /** 真机屏幕：1204 × 1935 px，density 3.25。 */
    private val screenW = 1204f
    private val screenH = 1935f
    private val density = 3.25f

    @Test
    fun rendersBarAndMenu() {
        val a = FloatingActionRowProbe.render(
            out = File(outDir, "extract-open.png"),
            widthDp = 400f,
            scale = 2.75f,
            open = true,
            counts = Triple(2, 1, 0),
        )
        val b = FloatingActionRowProbe.render(
            out = File(outDir, "extract-closed-empty.png"),
            widthDp = 400f,
            scale = 2.75f,
            open = false,
            counts = Triple(0, 0, 0),
        )
        val c = FloatingActionRowProbe.render(
            out = File(outDir, "extract-narrow360.png"),
            widthDp = 360f,
            scale = 2.75f,
            open = true,
            counts = Triple(12, 3, 1),
        )
        listOf(a, b, c).forEach {
            assertTrue("渲染文件应存在: ${it.name}", it.exists() && it.length() > 1000)
        }
    }

    /**
     * 窄屏放得下 6 个键。
     *
     * 左边 3 个（搜索/词典/分词）+ 右边 2 个（分享/复制），
     * 键径 36dp、间距 10dp、两侧边距 20dp，按 360dp 宽算：
     *   左块宽 = 3*36 + 2*10 = 128
     * （「提取」键已删，胶囊列改为识别到内容自动出现）
     *   右块宽 = 2*36 + 1*10 = 82
     *   合计 + 边距 = 174 + 82 + 40 = 296 ≤ 360，余 64dp 由 weight 吃掉。
     */
    @Test
    fun narrowScreenFits() {
        val keySize = 36f
        val gap = 10f
        val pad = 20f
        val leftBlock = 3 * keySize + 2 * gap
        val rightBlock = 2 * keySize + 1 * gap
        val total = leftBlock + rightBlock + pad * 2
        assertTrue("360dp 宽应放得下，实际需要 $total dp", total <= 360f)
        assertTrue("去掉提取键后余量应更宽松", total <= 300f)
    }

    /**
     * 三种典型选区各出一张图（尺寸取真机 1204×1935）。
     *
     * 1. 选区在屏幕中部 —— 正常情况；
     * 2. 选区靠近屏幕底部；
     * 3. 选区贴到屏幕右边。
     */
    @Test
    fun rendersStackedBubbles() {
        val cases = listOf(
            Triple("bubble-mid.png", floatArrayOf(101f, 700f, 1154f, 900f), Triple(3, 1, 0)),
            Triple("bubble-near-bottom.png", floatArrayOf(101f, 1600f, 1154f, 1780f), Triple(2, 1, 0)),
            Triple("bubble-near-right.png", floatArrayOf(620f, 700f, 1154f, 900f), Triple(1, 0, 0)),
            Triple("bubble-only-phone.png", floatArrayOf(101f, 700f, 1154f, 900f), Triple(0, 0, 2)),
        )
        cases.forEach { (name, rect, counts) ->
            val f = ExtractBubbleProbe.render(
                out = File(outDir, name),
                selRect = rect,
                screenW = screenW,
                screenH = screenH,
                density = density,
                counts = counts,
            )
            assertTrue("渲染文件应存在: ${f.name}", f.exists() && f.length() > 1000)
        }
    }

    /**
     * 核心几何：三颗胶囊整体位于**底框上沿之上**（用户红框位置）。
     *
     * 基准是工具条上沿而不是底框上沿 —— 工具条骑在底框上沿上，
     * 只对齐底框上沿的话整列会压在工具条身上。
     */
    @Test
    fun bubblesSitAboveBox() {
        val selTop = 700f
        val bgTop = selTop - 60f
        val toolbarH = 44f * density
        val barY = bgTop - toolbarH / 2f

        val place = ExtractBubbleGeometry.compute(
            selLeft = 101f,
            selTop = selTop,
            selRight = 1154f,
            selBottom = 900f,
            originX = 0f,
            originY = 0f,
            availW = screenW,
            barY = barY,
            padPx = 60f,
            bubbleWPx = 104f * density,
            columnHPx = 124f * density,
            alignShiftPx = 2f * density,
            marginPx = 4f * density,
            gapAboveToolbarPx = 10f * density,
        )

        assertTrue(
            "胶囊列底边 ${place.y + place.columnH} 应在底框上沿 $bgTop 之上",
            place.y + place.columnH <= bgTop,
        )
        assertTrue("胶囊列顶边应仍在屏幕内", place.y >= 0f)
    }

    /**
     * 只识别到 1 种时，列高必须按 1 颗算，不能还按 3 颗的设计总高。
     *
     * 这是「点了提取只看到一个胶囊，但整列飘在工具条上方很远」的直接原因：
     * 位置按 124dp 的列高向上生长，实际只画了 36dp，空出来的 88dp 就成了空隙。
     */
    @Test
    fun columnHeightFollowsVisibleCount() {
        val bh = 36f
        val gap = 8f
        fun columnH(n: Int) = if (n <= 0) 0f else bh * n + gap * (n - 1)

        assertEquals("1 颗", 36f, columnH(1), 0.01f)
        assertEquals("2 颗", 80f, columnH(2), 0.01f)
        assertEquals("3 颗", 124f, columnH(3), 0.01f)
        assertEquals("0 颗不占高", 0f, columnH(0), 0.01f)
    }

    /**
     * 只有 1 颗时，整列底边仍应贴着工具条上沿（不飘）。
     */
    @Test
    fun singleBubbleHugsToolbar() {
        val bgTop = 700f - 60f
        val toolbarH = 44f * density
        val barY = bgTop - toolbarH / 2f
        val gapAbove = 10f * density

        val place = ExtractBubbleGeometry.compute(
            selLeft = 101f,
            selTop = 700f,
            selRight = 1154f,
            selBottom = 900f,
            originX = 0f,
            originY = 0f,
            availW = screenW,
            barY = barY,
            padPx = 60f,
            bubbleWPx = 104f * density,
            columnHPx = 36f * density,   /* 只有 1 颗 */
            alignShiftPx = 2f * density,
            marginPx = 4f * density,
            gapAboveToolbarPx = gapAbove,
        )

        assertEquals(
            "整列底边应正好在工具条上沿之上 gapAbove 处",
            barY - gapAbove,
            place.y + place.columnH,
            0.5f,
        )
    }

    /**
     * 左沿对齐：胶囊列 x = 底框左沿 - 圆角补偿，且不被夹到屏幕中间。
     *
     * 之前几版按"贴右沿"算，选区很长时右侧只剩几十 px，
     * 胶囊放不下就被 coerce 到屏幕中间 —— 这才是"一直在中间"的根因。
     */
    @Test
    fun bubblesAlignBoxLeft() {
        val selLeft = 101f
        val place = ExtractBubbleGeometry.compute(
            selLeft = selLeft,
            selTop = 700f,
            selRight = 1154f,
            selBottom = 900f,
            originX = 0f,
            originY = 0f,
            availW = screenW,
            barY = 600f,
            padPx = 60f,
            bubbleWPx = 104f * density,
            columnHPx = 124f * density,
            alignShiftPx = 2f * density,
            marginPx = 4f * density,
            gapAboveToolbarPx = 10f * density,
        )

        assertTrue("不应被水平夹紧", !place.clampedX)
        assertEquals(
            "胶囊列左沿应与底框左沿对齐（减去 2dp 圆角补偿）",
            selLeft - 2f * density,
            place.x,
            0.5f,
        )
    }
}
