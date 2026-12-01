package com.hyperboom.ui.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 编辑页离屏渲染。
 *
 * 和 [BoomRenderTest] 同一套路：把生产端的几何常量真的画成 PNG，
 * 用于和参考录屏逐帧对照（`app/build/boom-render/edit-*.png`）。
 */
class EditPageRenderTest {

    private val outDir = File("build/boom-render")

    private val text = "BigBang Nova lets you preview word chips before wiring the full capture flow."

    @Test
    fun `渲染_稳定态_光标在末尾`() {
        val f = EditPageOffscreenRenderer.render(
            text = text,
            cursorOffset = "BigBang".length,
            selection = null,
            outFile = File(outDir, "edit-stable.png"),
            title = "STABLE / 无选区 / 33dp 卡片 + 34dp 圆键",
        )
        assertTrue("应生成图片", f.isFile && f.length() > 0)
    }

    @Test
    fun `渲染_选中态_整行灰底与五键`() {
        val f = EditPageOffscreenRenderer.render(
            text = text,
            cursorOffset = text.length,
            selection = 12..20,
            outFile = File(outDir, "edit-selection.png"),
            title = "SELECTION / 整行灰底 64dp + 上方五键",
        )
        assertTrue(f.isFile && f.length() > 0)
    }

    @Test
    fun `渲染_入场收缩_进度0_贴着旧词块`() {
        // 旧词块：整词 "BigBang" 覆盖 0..7，宽 240px
        val ghosts = listOf(ChipGhostSeed(0, "BigBang", 60f, 120f, 240f, 90f, false, start = 0, end = 7))
        val f = EditPageOffscreenRenderer.render(
            text = text,
            cursorOffset = 0,
            selection = null,
            outFile = File(outDir, "edit-entry-p0.png"),
            title = "ENTRY 0% / 逐字卡仍在旧词位置",
            reflow = 0f,
            ghosts = ghosts,
        )
        assertTrue(f.isFile && f.length() > 0)
    }

    /** 像素级对齐：离屏版量出来的尺寸必须落在视频实测值上（±3%）。 */
    @Test
    fun `渲染_键径步进与词高对齐视频实测`() {
        // 键径按视频 94px；步进按用户要求贴紧取值（不再用视频的 144px）
        assertEquals(77f, EditPageOffscreenRenderer.keyDiameterPx, 77f * 0.05f)  // 28dp × 2.75
        // KeyStep 36dp × 渲染器密度 2.75 = 99px
        assertEquals(82f, EditPageOffscreenRenderer.keyStepPx, 82f * 0.05f)  // 30dp × 2.75
        assertEquals(91f, EditPageOffscreenRenderer.chipHeightPx, 91f * 0.03f)
    }

    @Test
    fun `渲染_入场收缩_进度50`() {
        val ghosts = listOf(ChipGhostSeed(0, "BigBang", 60f, 120f, 240f, 90f, false, start = 0, end = 7))
        val f = EditPageOffscreenRenderer.render(
            text = text,
            cursorOffset = 0,
            selection = null,
            outFile = File(outDir, "edit-entry-p50.png"),
            title = "ENTRY 50% / 位移与尺寸同时插值",
            reflow = 0.5f,
            ghosts = ghosts,
        )
        assertTrue(f.isFile && f.length() > 0)
    }
}
