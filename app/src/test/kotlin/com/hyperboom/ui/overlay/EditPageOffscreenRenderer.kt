package com.hyperboom.ui.overlay

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * 编辑页离屏渲染：把 BoomEditPanel 的几何常量直接画成 PNG。
 *
 * 目的和 [BoomOffscreenRenderer] 一样 —— 视觉参数只能靠"真的画出来对齐参考帧"来验收。
 * 这里刻意**复用生产常量**（[EditMetrics]、[EditColors] 的取样值、[cursorHandleSlot]），
 * 所以图里出现的尺寸就是运行时面板会用的尺寸。
 *
 * 输出：`app/build/boom-render/edit-page.png`
 */
object EditPageOffscreenRenderer {

    private const val DENSITY = 2.75f // 1280x2772 屏幕 → 465dp 宽
    private const val SCREEN_W = 1280
    private const val SCREEN_H = 2772

    private var font: Font? = null

    private fun font(sizePx: Float): Font {
        font?.let { return it.deriveFont(sizePx) }
        val candidates = listOf(
            File("tools/fonts/NotoSansCJK-Regular.ttc"),
            File("../tools/fonts/NotoSansCJK-Regular.ttc"),
            File("/system/fonts/NotoSansCJK-Regular.ttc"),
        )
        for (f in candidates) {
            if (!f.isFile) continue
            runCatching {
                val loaded = Font.createFont(Font.TRUETYPE_FONT, f)
                font = loaded
                return loaded.deriveFont(sizePx)
            }
        }
        return Font(Font.SANS_SERIF, Font.PLAIN, sizePx.toInt())
    }

    private fun dp(v: Float): Float = v * DENSITY

    /**
     * 渲染一帧编辑页。
     *
     * @param text 编辑文本
     * @param cursorOffset 光标所在字符下标（决定光标条与按键条的位置）
     * @param selection 选中字符区间（null 表示无选区）
     * @param outFile 输出文件
     * @param reflow 入场收缩进度（0=刚从旧词块出发，1=稳定态）
     * @param ghosts 旧词块锚点
     */
    fun render(
        text: String,
        cursorOffset: Int,
        selection: IntRange?,
        outFile: File,
        title: String,
        reflow: Float = 1f,
        ghosts: List<ChipGhostSeed> = emptyList(),
    ): File {
        val img = BufferedImage(SCREEN_W, SCREEN_H, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)

        // 1. 顶部栏（253）与内容区（243）
        // 与 BoomColors 一致：panelTop #F2F4F7 / panelBottom #EDEFF3。
        g.color = Color(0xF2, 0xF4, 0xF7)
        g.fillRect(0, 0, SCREEN_W, dp(EditMetrics.TopBarHeight.value).roundToInt())
        g.color = Color(0xED, 0xEF, 0xF3)
        g.fillRect(0, dp(EditMetrics.TopBarHeight.value).roundToInt(), SCREEN_W, SCREEN_H)

        // 2. 逐字卡排版
        val glyphs = splitToGlyphs(text)
        val chips = layoutGlyphs(glyphs)
        val boardTop = dp(EditMetrics.TopBarHeight.value) + dp(EditMetrics.BoardTopPadding.value)

        // 3. 选区整行灰底
        val selRects = chips.filter { selection != null && it.start >= selection.first && it.end - 1 <= selection.last }
        if (selRects.isNotEmpty()) {
            val top = boardTop + selRects.minOf { it.top } + dp(EditMetrics.RowHighlightBottomOffset.value) -
                dp(EditMetrics.RowHighlightHeight.value)
            // BoomColors.rowHighlight = SelectionPalette.accent 12% 透叠在 panelBottom 上。
            g.color = Color(219, 226, 240)
            g.fillRoundRect(
                dp(EditMetrics.RowHighlightInsetSide.value).roundToInt(),
                top.roundToInt(),
                (SCREEN_W - 2 * dp(EditMetrics.RowHighlightInsetSide.value)).roundToInt(),
                dp(EditMetrics.RowHighlightHeight.value).roundToInt(),
                dp(EditMetrics.RowHighlightCorner.value * 2).roundToInt(),
                dp(EditMetrics.RowHighlightCorner.value * 2).roundToInt(),
            )
        }

        // 4. 逐字卡
        g.font = font(dp(EditMetrics.GlyphSize.value))
        chips.forEach { chip ->
            val anchor = ghostAnchorFor(ghosts, chip.glyph)
            val sx = if (anchor != null) 1f + (anchor.width / chip.width - 1f) * (1f - reflow) else 1f
            val sy = if (anchor != null) 1f + (anchor.height / chip.height - 1f) * (1f - reflow) else 1f
            val w = chip.width * sx
            val h = chip.height * sy
            // 缩放只影响卡片自身尺寸（以卡片中心为基准），不能把整行往中间挤。
            val left = chip.left - (w - chip.width) / 2f
            val top = boardTop + chip.top - (h - chip.height) / 2f

            val selected = selection != null && chip.start >= selection.first && chip.end - 1 <= selection.last
            if (!chip.glyph.text.isBlank()) {
                g.color = if (selected) Color(0x2E, 0x5F, 0xD0) else Color.WHITE
                g.fillRoundRect(
                    left.roundToInt(), top.roundToInt(), w.roundToInt(), h.roundToInt(),
                    dp(EditMetrics.ChipCorner.value * 2).roundToInt(),
                    dp(EditMetrics.ChipCorner.value * 2).roundToInt(),
                )
                g.color = Color(0xE3, 0xE3, 0xE6)
                g.stroke = BasicStroke(dp(0.5f))
                g.drawRoundRect(
                    left.roundToInt(), top.roundToInt(), w.roundToInt(), h.roundToInt(),
                    dp(EditMetrics.ChipCorner.value * 2).roundToInt(),
                    dp(EditMetrics.ChipCorner.value * 2).roundToInt(),
                )
            }
            val fm = g.fontMetrics
            val tw = fm.stringWidth(chip.glyph.text)
            g.color = if (selected) Color.WHITE else Color(0x4D, 0x4F, 0x53)
            g.drawString(
                chip.glyph.text,
                (left + (w - tw) / 2f).roundToInt(),
                (top + (h + fm.ascent - fm.descent) / 2f).roundToInt(),
            )
        }

        // 5. 光标条 + 四键 / 选区状态下的五键
        val cursorChip = chips.firstOrNull { it.start >= cursorOffset } ?: chips.lastOrNull()
        if (selection != null && cursorChip != null) {
            // 选中态：上方 5 键，左起删除、取消选择、剪切、复制、粘贴，间距 18dp。
            val keyD = dp(EditMetrics.KeyDiameter.value)
            val step = dp(EditMetrics.KeyStep.value)
            val rowTop = boardTop + selRects.minOf { it.top } - dp(EditMetrics.ActionRowOffset.value) - keyD / 2f
            val startX = dp(EditMetrics.ActionRowInsetLeft.value)
            repeat(5) { i ->
                val left = startX + i * (keyD + step)
                g.color = Color.WHITE
                g.fillOval(left.roundToInt(), rowTop.roundToInt(), keyD.roundToInt(), keyD.roundToInt())
                val ring2 = dp(EditMetrics.KeyRing.value)
                g.color = if (i == 1) Color(0xE8, 0x49, 0x60) else Color(0x2B, 0x2D, 0x31)
                g.fillOval(
                    (left + ring2).roundToInt(), (rowTop + ring2).roundToInt(),
                    (keyD - 2 * ring2).roundToInt(), (keyD - 2 * ring2).roundToInt(),
                )
            }
        }
        if (cursorChip != null && selection == null) {
            val keyD = dp(EditMetrics.KeyDiameter.value)
            val step = dp(EditMetrics.KeyStep.value)
            val handleW = dp(EditMetrics.HandleWidth.value)
            val handleH = dp(EditMetrics.HandleHeight.value)
            val actions = 4
            val controlsW = actions * (keyD + step)
            val cursorX = cursorChip.left
            val slot = cursorHandleSlot(
                cursorX = cursorX,
                viewportWidth = SCREEN_W.toFloat(),
                controlsWidth = controlsW,
                actionStep = keyD + step,
                handleWidth = handleW,
                contentLeftInset = dp(EditMetrics.MarginLeft.value),
                contentRightInset = dp(EditMetrics.MarginRight.value),
            )
            val controlsLeft = cursorControlsLeft(cursorX, handleW, keyD + step, slot)
            val handleLeft = controlsLeft + slot * (keyD + step) + (keyD - handleW) / 2f
            val handleTop = boardTop + cursorChip.top + cursorChip.height - handleH + dp(EditMetrics.HandleProtrusion.value)

            g.color = Color(227, 228, 233)
            g.fillRoundRect(
                handleLeft.roundToInt(), handleTop.roundToInt(),
                handleW.roundToInt(), handleH.roundToInt(),
                dp(EditMetrics.HandleCorner.value * 2).roundToInt(),
                dp(EditMetrics.HandleCorner.value * 2).roundToInt(),
            )
            g.color = Color(47, 107, 255)
            g.fillRect(
                (handleLeft + (handleW - dp(EditMetrics.BlinkWidth.value)) / 2f).roundToInt(),
                (handleTop + dp(EditMetrics.BlinkTopInset.value)).roundToInt(),
                dp(EditMetrics.BlinkWidth.value).roundToInt(),
                dp(EditMetrics.BlinkHeight.value).roundToInt(),
            )
            val keyTop = handleTop + handleH - keyD
            repeat(4) { i ->
                val left = controlsLeft + i * (keyD + step)
                    // 与面板一致：白色外圈 + 深色内圆，手柄键浅一档。
                g.color = Color.WHITE
                g.fillOval(left.roundToInt(), keyTop.roundToInt(), keyD.roundToInt(), keyD.roundToInt())
                val ring = dp(EditMetrics.KeyRing.value)
                g.color = when {
                    i == 2 -> Color(0xE8, 0x49, 0x60)
                    i == 3 -> Color(0x6E, 0x74, 0x80)
                    else -> Color(0x2B, 0x2D, 0x31)
                }
                g.fillOval(
                    (left + ring).roundToInt(), (keyTop + ring).roundToInt(),
                    (keyD - 2 * ring).roundToInt(), (keyD - 2 * ring).roundToInt(),
                )
            }
            g.color = Color(255, 255, 255)
            g.stroke = BasicStroke(dp(1.2f))
            repeat(3) { i ->
                val cxp = controlsLeft + i * (keyD + step) + keyD / 2f
                val cyp = keyTop + keyD / 2f
                g.drawLine(
                    (cxp - dp(5f)).roundToInt(), cyp.roundToInt(),
                    (cxp + dp(5f)).roundToInt(), cyp.roundToInt(),
                )
            }
        }

        // 6. 底栏
        val bottomTop = SCREEN_H - dp(EditMetrics.BottomBarHeight.value) - dp(48f)
        g.color = Color(253, 253, 253)
        g.fillRect(0, bottomTop.roundToInt(), SCREEN_W, SCREEN_H)

        g.font = font(dp(11f))
        g.color = Color(90, 90, 90)
        g.drawString(title, dp(6f).roundToInt(), dp(16f).roundToInt())

        g.dispose()
        outFile.parentFile?.mkdirs()
        ImageIO.write(img, "png", outFile)
        println("[EditRender] ${outFile.name} chips=${chips.size} cursor=$cursorOffset")
        return outFile
    }

    private data class Chip(
        val glyph: Glyph,
        val start: Int,
        val end: Int,
        val left: Float,
        val top: Float,
        val width: Float,
        val height: Float,
    )

    /** 与 Compose 版同规则：33dp 高、最少 18.5dp 宽、5dp 横距、4dp 行距、17/16dp 页边距。 */
    private fun layoutGlyphs(glyphs: List<Glyph>): List<Chip> {
        val chipH = dp(EditMetrics.ChipHeight.value)
        val minW = dp(EditMetrics.ChipMinWidth.value)
        val gap = dp(5f)
        val rowGap = dp(4f)
        val leftInset = dp(EditMetrics.MarginLeft.value)
        val rightInset = dp(EditMetrics.MarginRight.value)
        val maxRight = SCREEN_W - rightInset
        val out = ArrayList<Chip>(glyphs.size)
        var x = leftInset
        var y = 0f
        glyphs.forEach { glyph ->
            val w = maxOf(minW, dp(12f) + (glyph.text.length * 0f))
            if (x + w > maxRight && x > leftInset) {
                x = leftInset
                y += chipH + rowGap
            }
            out.add(Chip(glyph, glyph.start, glyph.end, x, y, w, chipH))
            x += w + gap
        }
        return out
    }

    /** 供测试断言：稳定态动作键直径（px）。 */
    internal val keyDiameterPx: Float get() = dp(EditMetrics.KeyDiameter.value)

    /** 供测试断言：相邻动作键中心步进（px）。 */
    internal val keyStepPx: Float get() = dp(EditMetrics.KeyStep.value)

    /** 供测试断言：词块高度（px）。 */
    internal val chipHeightPx: Float get() = dp(EditMetrics.ChipHeight.value)

    /** 供测试断言：排版后的行数。 */
    internal fun rowCount(text: String): Int {
        val chips = layoutGlyphs(splitToGlyphs(text))
        return chips.maxOfOrNull { ceil((it.top / (dp(EditMetrics.ChipHeight.value) + dp(4f))).toDouble()).toInt() } ?: 0
    }
}
