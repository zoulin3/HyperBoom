package com.hyperboom.ui.overlay

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.GradientPaint
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * 大爆炸面板离屏渲染器。
 *
 * 把**真机同一套几何算法**跑在 JVM 上直接出 PNG，
 * 不必装包、不必长按、不必人看截图。
 * 复用真机纯逻辑：分词/版式/选区合并/行挤压/底框几何/配色。
 */
object BoomOffscreenRenderer {

    private const val DENSITY = 2.75f
    private const val PANEL_WIDTH_PX = 1280f - 2 * 22 * DENSITY

    private val TILE_HEIGHT_PX = 37f * DENSITY
    private val TILE_GAP_PX = 3f * DENSITY
    private val ROW_GAP_PX = 5.5f * DENSITY
    private val LINE_GAP_PX = 0f
    private val TEXT_SIZE_PX = 14f * DENSITY
    private val CORNER_PX = 6f * DENSITY
    private val BORDER_PX = 1.5f * DENSITY
    private val STROKE_PX = 2f * DENSITY

    private val PAD_PX = ROW_BOX_PAD_PX
    private val SQUEEZE_LIFT_PX = (TILE_HEIGHT_PX + PAD_PX * 2f) * BoomSpec.SqueezeFactor

    private var font: Font? = null

    /** 供其它测试工具复用同一份字体加载逻辑。 */
    internal fun cjkFontForTest(sizePx: Float): Font = cjkFont(sizePx)

    /** 载入 CJK 字体：无头 Linux 默认字体无中文字形，会画成豆腐块。 */
    private fun cjkFont(sizePx: Float): Font {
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
        println("[BoomRender] WARN no CJK font")
        return Font(Font.SANS_SERIF, Font.PLAIN, sizePx.toInt())
    }

    /** 用真机同样的 tileWidthPx 规则量宽。 */
    private fun measureTileWidth(text: String, punctuation: Boolean): Float {
        val probe = BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB)
        val g = probe.createGraphics()
        g.font = cjkFont(TEXT_SIZE_PX)
        val textW = g.fontMetrics.stringWidth(text).toFloat()
        g.dispose()
        return tileWidthPx(
            textWidth = textW,
            isPunctuation = punctuation,
            density = DENSITY,
            maxWidthPx = PANEL_WIDTH_PX,
        )
    }


    /**
     * 渲染一张面板图。
     *
     * @param text 识别文本
     * @param selectedTexts 要选中的词块文字（按内容选，直观且不受分词细节影响）
     * @param dark 是否深色主题
     * @param outFile 输出 PNG
     */
    fun render(
        text: String,
        selectedTexts: Set<String>,
        dark: Boolean,
        outFile: File,
        title: String,
        tilesOverride: List<String>? = null,
        /**
         * 把这些文字对应的词块标记成「斩出来的单字」，
         * 用于验证"斩词后每个字各自独立高亮、不再连成一片"。
         */
        splitChars: Set<String> = emptySet(),
    ): File {
        val tiles = buildTiles(text, tilesOverride).map { tile ->
            if (tile.text in splitChars) tile.copy(splitGroupId = 1) else tile
        }
        require(tiles.isNotEmpty()) { "empty tiles: $text" }

        val widths = FloatArray(tiles.size) { i ->
            measureTileWidth(tiles[i].text, tiles[i].isPunctuation)
        }
        val breaks = BooleanArray(tiles.size) { tiles[it].breakBefore }

        // 真机同款版式算法
        val layout = layoutBoomTiles(
            widths = widths,
            maxWidth = PANEL_WIDTH_PX,
            tileHeight = TILE_HEIGHT_PX,
            tileGap = TILE_GAP_PX,
            rowGap = ROW_GAP_PX,
            lineGap = LINE_GAP_PX,
            breakBefore = breaks,
        )

        val selected = tiles.indices.filter { tiles[it].text in selectedTexts }.toSet()
        // 渲染器与面板共用同一套规则：一词块一高亮块。
        val runs = computeBoomRuns(
            layout = layout,
            selected = selected,
            tileHeight = TILE_HEIGHT_PX,
        )
        val rowTops = (0 until layout.rowCount).map { r ->
            layout.boxes.firstOrNull { it.row == r }?.top ?: 0f
        }
        val rows = runs.keys.map { it.row }
        val minRow = rows.minOrNull() ?: -1
        val maxRow = rows.maxOrNull() ?: -1

        val palette = boomPalette(dark)
        val rowBoxHeight = TILE_HEIGHT_PX + PAD_PX * 2f

        val titleH = 46 * DENSITY
        /* 真机内容从顶部 10dp 开始；这里额外留出挤压余量，
         * 只为了能看到「选区上方的行被顶上去」的完整效果（真机会被面板裁掉）。 */
        val topMargin = if (selected.isEmpty()) 0f else SQUEEZE_LIFT_PX + PAD_PX
        val bodyH = layout.height + topMargin * 2f + PAD_PX * 2f
        val w = 1280
        val h = (titleH + bodyH + 30 * DENSITY).toInt()

        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)

        // 面板渐变底
        g.paint = GradientPaint(
            0f, 0f, argb(palette.panelTop, palette.panelAlpha),
            0f, h.toFloat(), argb(palette.panelBottom, palette.panelAlpha),
        )
        g.fillRect(0, 0, w, h)

        // 标题栏
        g.font = cjkFont(16 * DENSITY)
        g.color = argb(palette.textNormal, 1f)
        g.drawString("大爆炸", (12 * DENSITY).toInt(), (titleH * 0.55f).toInt())
        g.font = cjkFont(9 * DENSITY)
        g.color = argb(palette.textSecondary, 1f)
        val count = if (selected.isEmpty()) "共 ${text.length} 字" else "已选 ${selected.size}"
        g.drawString(count, (80 * DENSITY).toInt(), (titleH * 0.55f).toInt())
        g.font = cjkFont(13 * DENSITY)
        g.color = if (selected.isEmpty()) argb(palette.textDisabled, 1f) else argb(palette.highlight, 1f)
        g.drawString("复制", (w - 48 * DENSITY).toInt(), (titleH * 0.55f).toInt())
        g.font = cjkFont(10 * DENSITY)
        g.color = argb(palette.textSecondary, 1f)
        g.drawString(title, (12 * DENSITY).toInt(), (titleH * 0.92f).toInt())
        g.color = argb(palette.divider, 1f)
        g.fillRect(0, titleH.toInt(), w, 1)

        val originX = 22 * DENSITY
        val originY = titleH + 10 * DENSITY + topMargin
        val contentW = PANEL_WIDTH_PX

        // (1) 选区整块背景：从最小选中行贯通到最大选中行（中间行也覆盖）
        boomSelectionBgBox(
            rowTops = rowTops,
            minRow = minRow,
            maxRow = maxRow,
            rowBoxHeight = rowBoxHeight,
            shiftOf = { r -> boomRowShift(r, minRow, maxRow) * SQUEEZE_LIFT_PX },
        )?.let { bg ->
            /* 横向左右各外扩 BG_EXTEND_X_PX，与真机一致。 */
            val ex = BG_EXTEND_X_PX
            g.color = argb(palette.rowHighlight, 1f)
            g.fillRoundRect(
                (originX - ex).toInt(), (originY + bg.top).toInt(),
                (contentW + ex * 2).toInt(), bg.height.toInt(),
                (CORNER_PX * 2).toInt(), (CORNER_PX * 2).toInt(),
            )
        }

        // (2) 选中段高亮：比词块略大一圈（RunPadPx），不画描边
        runs.forEach { (key, target) ->
            val shift = boomRowShift(key.row, minRow, maxRow) * SQUEEZE_LIFT_PX
            val rb = boomRunBox(target, shift, 1f)
            val padV = RunPadPx
            val padH = RunPadPx / 3f
            g.color = argb(palette.highlight, 1f)
            g.fillRoundRect(
                (originX + rb.left - padH).toInt(), (originY + rb.top - padV).toInt(),
                (rb.width + padH * 2).toInt(), (rb.height + padV * 2).toInt(),
                (CORNER_PX * 2 + padV).toInt(), (CORNER_PX * 2 + padV).toInt(),
            )
        }

        // ③ 词块底（未选中才有块状底）+ 文字
        tiles.forEachIndexed { index, tile ->
            val box = layout.boxes.getOrNull(index) ?: return@forEachIndexed
            val isSelected = index in selected
            val shift = boomRowShift(box.row, minRow, maxRow) * SQUEEZE_LIFT_PX
            val px = originX + box.left
            val py = originY + box.top + shift

            if (!isSelected) {
                g.color = argb(
                    if (tile.isPunctuation) palette.tileBgPunct else palette.tileBg,
                    1f,
                )
                g.fillRoundRect(
                    px.toInt(), py.toInt(), box.width.toInt(), TILE_HEIGHT_PX.toInt(),
                    (CORNER_PX * 2).toInt(), (CORNER_PX * 2).toInt(),
                )
                g.color = argb(
                    if (tile.isPunctuation) palette.tileBorderPunct else palette.tileBorder,
                    1f,
                )
                g.stroke = BasicStroke(BORDER_PX * 0.6f)
                g.drawRoundRect(
                    px.toInt(), py.toInt(), box.width.toInt(), TILE_HEIGHT_PX.toInt(),
                    (CORNER_PX * 2).toInt(), (CORNER_PX * 2).toInt(),
                )
            }

            g.font = cjkFont(TEXT_SIZE_PX)
            g.color = when {
                isSelected -> argb(palette.textSelected, 1f)
                tile.isPunctuation -> argb(palette.textPunct, 1f)
                else -> argb(palette.textNormal, 1f)
            }
            val fm = g.fontMetrics
            val tw = fm.stringWidth(tile.text)
            g.drawString(
                tile.text,
                (px + (box.width - tw) / 2f).toInt(),
                (py + (TILE_HEIGHT_PX + fm.ascent - fm.descent) / 2f).toInt(),
            )
        }

        g.dispose()
        outFile.parentFile?.mkdirs()
        ImageIO.write(img, "png", outFile)
        println(
            "[BoomRender] ${outFile.name} tiles=${tiles.size} rows=${layout.rowCount} " +
                "sel=${selected.size} runs=${runs.size}",
        )
        return outFile
    }

    /**
     * 造词块表。
     *
     * ## 为什么允许外部指定词块
     *
     * 真机走 `android.icu.text.BreakIterator`，是**带词典**的分词：
     * 「今天」「下午」「开会」各自成词。
     * 而 JVM 单测环境里没有 android.icu，退回的 `java.text.BreakIterator`
     * 不认中文词边界，会把整句汉字并成一个词块 ——
     * 那样渲染出来的版式和真机完全不是一回事。
     *
     * 所以这里允许测试直接给出「真机分词会产出什么」，
     * 保证渲染图对应的是真机版式，而不是 JVM 的退化结果。
     */
    private fun buildTiles(text: String, override: List<String>?): List<BoomTile> {
        if (override == null) return splitIntoBoomTiles(text)
        var offset = 0
        var pendingBreak = false
        val out = ArrayList<BoomTile>(override.size)
        override.forEach { t ->
            // "\n" 是占位标记：表示下一个词块强制另起一行（用于构造跨行场景）
            if (t == "\n") {
                pendingBreak = true
                return@forEach
            }
            val start = text.indexOf(t, offset).let { if (it < 0) offset else it }
            val end = start + t.length
            offset = end
            out += BoomTile(
                text = t,
                start = start,
                end = end,
                isPunctuation = isPunctuationToken(t),
                breakBefore = pendingBreak,
            )
            pendingBreak = false
        }
        return out
    }

    private fun argb(value: Long, alpha: Float): Color {
        val a = ((value ushr 24) and 0xFF) / 255f * alpha
        val r = ((value ushr 16) and 0xFF).toInt()
        val gg = ((value ushr 8) and 0xFF).toInt()
        val b = (value and 0xFF).toInt()
        return Color(r, gg, b, (a * 255).toInt().coerceIn(0, 255))
    }
}
