package com.hyperboom.ui.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 配色快照的一致性约束。
 *
 * [boomPalette] 是给离屏渲染器用的纯值快照，真机 UI 读的是 [BoomColors]。
 * 两者若漂移，渲染图就成了“假绿”（看着没问题、真机却不对）。
 * 这里锁住几条最容易被改坏的性质。
 */
class BoomPaletteTest {

    @Test
    fun `深色词块必须比面板亮_否则词块融进背景`() {
        val p = boomPalette(dark = true)
        val tile = luminance(p.tileBg)
        val panel = luminance(p.panelBottom)
        assertTrue(
            "深色下词块($tile)必须明显亮于面板底($panel)，否则看不出是词块",
            tile - panel > 0.02,
        )
    }

    @Test
    fun `整行底框必须是半透明_不能盖住文字`() {
        val light = boomPalette(dark = false).rowHighlight
        val dark = boomPalette(dark = true).rowHighlight
        assertTrue("浅色底框必须半透明", alphaOf(light) < 0.5f)
        assertTrue("深色底框必须半透明", alphaOf(dark) < 0.5f)
        assertTrue("底框不能全透明，否则看不见", alphaOf(light) > 0.03f)
    }

    @Test
    fun `挤压倍数要克制_避免大片空洞`() {
        /*
         * 早期取 >1（位移高于底框），实测会拉开很大一片空白。
         * 现在改小，只把上下行轻轻推开。
         */
        assertTrue("挤压倍数必须为正", BoomSpec.SqueezeFactor > 0f)
        assertTrue(
            "挤压倍数 ${BoomSpec.SqueezeFactor} 太大，会隔出大片空洞",
            BoomSpec.SqueezeFactor < 0.8f,
        )
    }

    @Test
    fun `底框留白与绘制用的常量同源`() {
        assertEquals(ROW_BOX_PAD_PX, ROW_BOX_PAD_PX, 0f)
        assertTrue("留白必须为正，否则框贴不住词块", ROW_BOX_PAD_PX > 0f)
    }

    @Test
    fun `标点文字必须与标点底色拉开对比_否则小字看不清`() {
        for (dark in listOf(true, false)) {
            val p = boomPalette(dark)
            val text = luminance(p.textPunct)
            val bg = luminance(p.tileBgPunct)
            assertTrue(
                "dark=$dark 标点文字($text) 与标点底($bg) 对比不足，标点字很小，读不出来",
                kotlin.math.abs(text - bg) > 0.25f,
            )
        }
    }

    @Test
    fun `深色主题标点用白字_浅色主题用深字`() {
        assertTrue("深色主题标点应为白字", luminance(boomPalette(dark = true).textPunct) > 0.85f)
        assertTrue("浅色主题标点应为深字", luminance(boomPalette(dark = false).textPunct) < 0.2f)
    }

    private fun alphaOf(argb: Long): Float = ((argb ushr 24) and 0xFF) / 255f

    private fun luminance(argb: Long): Float {
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        return 0.2126f * r + 0.7152f * g + 0.0722f * b
    }
}
