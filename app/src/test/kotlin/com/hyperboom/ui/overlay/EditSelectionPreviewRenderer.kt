package com.hyperboom.ui.overlay

import java.awt.BasicStroke
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.roundToInt

/**
 * 用**生产几何**渲染编辑页选区，用于和大爆炸页截图逐像素比对。
 *
 * 与 [EditPageOffscreenRenderer] 的区别：这里不再自己写一套排版，
 * 而是直接调用 `layoutBoomTiles` / `editSelectionFrame` /
 * `boomTileHighlightRect` / `editLayoutWithCaretRail`，
 * 所以图里量到的间距就是真机上的间距。
 */
object EditSelectionPreviewRenderer {

    private const val DENSITY = 3.25f
    private const val SCREEN_W = 1280
    private const val SCREEN_H = 2772

    private fun px(dp: Float) = dp * DENSITY

    fun render(
        text: String,
        selectedOffsets: Set<Int>,
        outFile: File,
        title: String,
        showCaretRow: Int = -1,
    ): File {
        val img = BufferedImage(SCREEN_W, SCREEN_H, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)

        val bg = java.awt.Color(0x22, 0x27, 0x2E)
        g.color = bg
        g.fillRect(0, 0, SCREEN_W, SCREEN_H)

        val glyphs = splitToGlyphs(text)
        val marginL = px(EditMetrics.MarginLeft.value)
        val marginR = px(EditMetrics.MarginRight.value)
        val contentW = SCREEN_W - marginL - marginR
        val tileH = px(BoomSpec.TileHeight.value)
        val gap = px(BoomSpec.TileGap.value)
        val rowGap = px(BoomSpec.RowGap.value)
        val topPad = px(EditMetrics.BoardTopPadding.value)
        val stemOver = px(EditMetrics.StemOverhang.value)
        val keyD = px(EditMetrics.KeyDiameter.value)
        val lift = tileH * EDIT_ROW_LIFT_FACTOR
        val framePad = editFramePad(rowGap, lift, gap)

        val widths = FloatArray(glyphs.size) { i ->
            val t = glyphs[i].text
            if (t.isBlank()) px(EditMetrics.SpaceChipWidth.value)
            else maxOf(px(EditMetrics.ChipMinWidth.value),
                px(EditMetrics.GlyphSize.value) * 1.05f + px(EditMetrics.ChipPadding.value) * 2f)
        }
        val raw = layoutBoomTiles(widths, contentW, tileH, gap, rowGap, 0f, BooleanArray(glyphs.size))
        val baseCaret = editCaretGeometry(glyphs, raw, text.length / 2)
        val layout = editLayoutWithCaretRail(
            raw, if (showCaretRow >= 0) showCaretRow else baseCaret?.row ?: -1,
            keyD, stemOver, rowGap, gap,
        )

        val selected = glyphs.indices.filterTo(linkedSetOf()) { i ->
            glyphs[i].start in selectedOffsets
        }
        val frame = editSelectionFrame(layout, selected, contentW, framePad)

        g.translate(marginL.roundToInt(), topPad.roundToInt())
        // 大底框（deep 20% accent）
        if (frame != null && selected.isNotEmpty()) {
            g.color = java.awt.Color(0x2B, 0x6B, 0x5E, 0x66)
            val corner = px(BoomSelectionStyle.FrameCorner.value).roundToInt()
            g.fillRoundRect(frame.left.roundToInt(), frame.top.roundToInt(),
                frame.width.roundToInt(), frame.height.roundToInt(), corner, corner)
        }
        // 逐字绿色小块（在文字之前）
        selected.forEach { i ->
            val b = layout.boxes[i]
            val r = boomTileHighlightRect(
                editHighlightRect(
                    editVisualRect(
                        androidx.compose.ui.geometry.Rect(b.left, b.top, b.right, b.bottom),
                        null, 1f, 0f, 0f, BoomSpec.SelectedScale,
                    ), BoomSpec.SelectedScale,
                ),
            )
            g.color = java.awt.Color(0x4C, 0xAF, 0x8C)
            val c = (px(BoomSpec.HighlightCorner.value) + RunPadPx).roundToInt()
            g.fillRoundRect(r.left.roundToInt(), r.top.roundToInt(),
                r.width.roundToInt(), r.height.roundToInt(), c, c)
        }
        // 未选中字卡底色
        layout.boxes.forEach { b ->
            if (b.index in selected) return@forEach
            g.color = java.awt.Color(0x31, 0x3C, 0x48)
            val c = (px(BoomSpec.Corner.value) * 2).roundToInt()
            g.fillRoundRect(b.left.roundToInt(), b.top.roundToInt(),
                b.width.roundToInt(), b.height.roundToInt(), c, c)
        }
        // 文字
        g.font = java.awt.Font("Microsoft YaHei", java.awt.Font.PLAIN, px(EditMetrics.GlyphSize.value).roundToInt())
        layout.boxes.forEach { b ->
            val glyph = glyphs[b.index]
            val fm = g.fontMetrics
            val tw = fm.stringWidth(glyph.text)
            g.color = if (b.index in selected) java.awt.Color(0x10, 0x1B, 0x18) else java.awt.Color(0xD7, 0xDE, 0xE7)
            g.drawString(glyph.text,
                (b.left + (b.width - tw) / 2f).roundToInt(),
                (b.top + (b.height + fm.ascent - fm.descent) / 2f).roundToInt())
        }
        // 光标工具条占位（示意它不能再压住下一行）
        if (showCaretRow >= 0) {
            val row = layout.boxes.first { it.row == showCaretRow }
            g.color = java.awt.Color(0x9E, 0xF2, 0xF4, 0xF8)
            g.fillRoundRect((row.left - 4f).roundToInt(), row.top.roundToInt(),
                7f.roundToInt(), (row.height + stemOver * 2).roundToInt(), 4, 4)
            g.color = java.awt.Color(0x6E, 0x74, 0x80)
            g.fillOval(row.left.roundToInt(), (row.bottom + stemOver).roundToInt(), keyD.roundToInt(), keyD.roundToInt())
        }
        g.translate(-marginL.roundToInt(), -topPad.roundToInt())

        g.font = java.awt.Font("Microsoft YaHei", java.awt.Font.PLAIN, 34)
        g.color = java.awt.Color.WHITE
        g.drawString(title, 30, 60)

        g.dispose()
        outFile.parentFile?.mkdirs()
        ImageIO.write(img, "png", outFile)
        return outFile
    }
}
