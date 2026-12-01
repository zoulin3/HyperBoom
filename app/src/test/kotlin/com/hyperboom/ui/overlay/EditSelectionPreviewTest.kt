package com.hyperboom.ui.overlay

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 生成选区预览图，用于和大爆炸页截图对照（build/boom-render/edit-sel-*.png）。 */
class EditSelectionPreviewTest {

    private val out = File("build/boom-render")
    private val text = "All 912 tests passed. Installation failed because the phone disconnected"

    @Test
    fun `无选区_行距与字卡同大爆炸`() {
        val f = EditSelectionPreviewRenderer.render(text, emptySet(),
            File(out, "edit-sel-none.png"), "NO SELECTION")
        assertTrue(f.isFile && f.length() > 0)
    }

    @Test
    fun `选中几个字_整行底框加绿色小块`() {
        val f = EditSelectionPreviewRenderer.render(text, text.indices.take(3).toSet(),
            File(out, "edit-sel-one.png"), "SELECT 3 GLYPHS")
        assertTrue(f.isFile && f.length() > 0)
    }

    @Test
    fun `两行同时选中_底框贯通`() {
        val set = text.indices.filter { it in 0..2 || it in 14..17 }.toSet()
        val f = EditSelectionPreviewRenderer.render(text, set,
            File(out, "edit-sel-two-rows.png"), "TWO ROWS")
        assertTrue(f.isFile && f.length() > 0)
    }

    @Test
    fun `光标工具条不得压住下一行`() {
        val f = EditSelectionPreviewRenderer.render(text, emptySet(),
            File(out, "edit-sel-rail.png"), "CARET RAIL CLEARANCE", showCaretRow = 0)
        assertTrue(f.isFile && f.length() > 0)
    }
}
