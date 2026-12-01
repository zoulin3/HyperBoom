package com.hyperboom.ui.overlay

import org.junit.Assert.assertEquals
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 参考图（Novatext / 图2）的**逐像素实测**约束。
 *
 * 这些数字不是猜的：用 PIL 扫描 `Screenshot_2026-10-21-16-21-46` 原图得到 ——
 * 词块高 118px、水平/行间隙 9~10px、文字左右内边距 31~33px、
 * 内容左右边距 77px、标点块宽 72px、单字块宽 107px。
 *
 * 把它们写成断言，是为了防止以后调参时不经意把间距改小
 * （用户反复反馈的“太挤、贴在一起”就是这类回归）。
 */
class BoomReferenceMetricsTest {

    /** 520dpi 真机 density。 */
    private val d = 2.75f

    /**
     * 界面整体缩放过一档。
     *
     * 图2 实测词块高 118px，但用户随后要求“整体字体及 UI 缩小一个度”，
     * 所以这里校验的是**缩放后**的区间，而不是原始实测值。
     * 若将来又要放大，改上限即可，不必怀疑测量数据。
     */
    private val uiScale = 0.86f

    @Test
    fun `词块高度对齐实测值并按界面比例缩放`() {
        val px = BoomSpec.TileHeight.value * d
        val expect = 118f * uiScale
        assertTrue("词块高 $px px 偏离缩放后期望 $expect", abs(px - expect) < 12f)
    }

    @Test
    fun `水平与行间隙应对齐实测9到10px_不得过窄`() {
        val gap = BoomSpec.TileGap.value * d
        val rowGap = BoomSpec.RowGap.value * d
        assertTrue("水平间隙 $gap px 太窄（实测 9~10px）", gap >= 8f)
        assertTrue("行间隙 $rowGap px 太窄（实测 9~10px）", rowGap >= 8f)
    }

    @Test
    fun `文字左右内边距随界面缩放_仍不得贴边`() {
        val pad = BoomSpec.HorizontalPadding.value * d
        val expect = 32f * uiScale
        assertTrue("内边距 $pad px 太窄，字会贴边（缩放后期望约 $expect）", pad >= expect - 8f)
        assertTrue("内边距 $pad px 过宽", pad <= expect + 8f)
    }

    @Test
    fun `词块最小宽度随界面缩放`() {
        val minTile = BoomSpec.MinTileWidth.value * d
        val minPunc = BoomSpec.MinPunctWidth.value * d
        assertEquals("单字块应约 107×0.86 px", 107f * uiScale, minTile, 8f)
        assertEquals("标点块应约 72×0.86 px", 72f * uiScale, minPunc, 8f)
    }

    @Test
    fun `背景框留白必须明显大于词块间隙_否则仍是贴边`() {
        val pad = ROW_BOX_PAD_PX
        val gap = BoomSpec.TileGap.value * d
        assertTrue(
            "背景留白($pad)必须显著大于词块间隙($gap)，否则背景看起来就像紧贴文字",
            pad > gap * 1.5f,
        )
    }
}
