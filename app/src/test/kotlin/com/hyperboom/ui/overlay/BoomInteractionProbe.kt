package com.hyperboom.ui.overlay

import java.awt.BasicStroke
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * 交互式离屏校验器：**模拟真实长按与点击**，验证三件用户反复报的问题。
 *
 * ## 为什么需要它
 * 之前渲染器只画静态图，无法回答这些疑问：
 * - 长按后原点标记到底落在哪？
 * - 面板展开后最顶/最底那行能不能点中？
 * - 工具栏按钮有没有画出来、位置对不对？
 *
 * 这些都只能靠装包后人工试，一轮几分钟，而且"看着像对了"不等于真对。
 *
 * 这里把**真机同一套命中测试与几何算法**搬到 JVM 上：
 * 给定一个"手指按下的坐标"，直接算出命中的词块，
 * 再把结果连同原点标记、工具栏一起画出来。于是：
 * - 点得中就画出高亮，点不中就是空白 —— 一眼可判；
 * - 原点画在按压点，是否跟随一目了然。
 *
 * ## 与真机的对应关系
 * 复用的真机逻辑（不是复制品，是同一份代码）：
 * - `splitIntoBoomTiles` 分词
 * - `layoutBoomTiles` 版式
 * - `boomHitTestFast` 命中测试
 * - `boomNearestTile` 拖动兜底
 * - `boomRowShift` / `boomSelectionBgBox` 行挤压与底框
 * - `tileWidthPx` 词块宽度
 *
 * 唯一无法复用的是 Compose 的触摸分发本身，
 * 但"给定坐标 → 命中哪个词块"这个纯函数是真机在线跑的那一个。
 */
object BoomInteractionProbe {

    /**
     * 最近一次探测用的版式结果。
     *
     * 触摸可达性测试需要检查"每一行被挤压后的视觉位置是否在节点边界内"，
     * 而 ProbeResult 只回传了汇总数据，所以这里额外暴露完整版式。
     */
    @Volatile
    internal var lastLayout: BoomLayoutResult? = null
        private set

    /** 最近一次探测用的词块表（验证 anchorOffset → 词块 的解析）。 */
    @Volatile
    internal var lastTiles: List<BoomTile>? = null
        private set

    private const val DENSITY = 2.75f
    private const val PANEL_WIDTH_PX = 1280f - 2 * 22 * DENSITY

    private val TILE_HEIGHT_PX = 37f * DENSITY
    private val TILE_GAP_PX = 3f * DENSITY
    private val ROW_GAP_PX = 5.5f * DENSITY
    private val LINE_GAP_PX = 0f
    private val TEXT_SIZE_PX = 14f * DENSITY
    private val CORNER_PX = 6f * DENSITY
    private val BORDER_PX = 1.5f * DENSITY

    private val PAD_PX = ROW_BOX_PAD_PX
    private val SQUEEZE_LIFT_PX = (TILE_HEIGHT_PX + PAD_PX * 2f) * BoomSpec.SqueezeFactor

    /**
     * 一次"长按 + 点击"的完整结果。
     *
     * @param hitIndex 按下的点命中的词块下标；null = **点不中**（正是用户报的现象）
     * @param hitText 命中词块的文字，便于人读
     * @param markerX 原点标记应画在内容坐标的 x
     * @param markerY 原点标记应画在内容坐标的 y
     */
    data class ProbeResult(
        val hitIndex: Int?,
        val hitText: String?,
        val markerX: Float,
        val markerY: Float,
        val tileCount: Int,
        val rowCount: Int,
        val layoutHeight: Float,
        val outFile: File,
    )

    /**
     * 模拟一次长按：在 (pressX, pressY) 处按下，算出命中并出图。
     *
     * 坐标是**内容区坐标**（与真机 BoomTileBoard 内部一致），
     * 即 (0,0) = 第一行文字左上角。
     *
     * @param pressX 按压点 x（内容坐标）
     * @param pressY 按压点 y（内容坐标）
     */
    fun probePress(
        text: String,
        tilesOverride: List<String>,
        pressX: Float,
        pressY: Float,
        label: String,
        outFile: File,
        dark: Boolean = false,
        /**
         * 额外预先选中的词块文字（模拟"已有选区"再点击），
         * 用来验证挤压展开后的首末行是否仍可点。
         */
        preSelected: Set<String> = emptySet(),
    ): ProbeResult {
        val tiles = buildTiles(text, tilesOverride)
        val widths = FloatArray(tiles.size) { i ->
            measureTileWidth(tiles[i].text, tiles[i].isPunctuation)
        }
        val breaks = BooleanArray(tiles.size) { tiles[it].breakBefore }

        val layout = layoutBoomTiles(
            widths = widths,
            maxWidth = PANEL_WIDTH_PX,
            tileHeight = TILE_HEIGHT_PX,
            tileGap = TILE_GAP_PX,
            rowGap = ROW_GAP_PX,
            lineGap = LINE_GAP_PX,
            breakBefore = breaks,
        )

        lastLayout = layout
        lastTiles = tiles

        /* 预选集合（模拟"已经选了一些词"的状态）。 */
        val preSelectedIdx = tiles.indices
            .filter { tiles[it].text in preSelected }
            .toSet()

        /* 用真机同一个函数算行挤压位移。 */
        val preRows = preSelectedIdx.mapNotNull { layout.boxes.getOrNull(it)?.row }
        val minRow = preRows.minOrNull() ?: -1
        val maxRow = preRows.maxOrNull() ?: -1
        val shiftOf: (Int) -> Float = { row ->
            boomRowShift(row, minRow, maxRow) * SQUEEZE_LIFT_PX
        }

        /*
         * 关键一步：用**真机同一份**命中测试。
         * 这里传入的是内容坐标，与真机 pointerInput 拿到的坐标系一致。
         */
        val hitIndex = boomHitTestFast(
            boxes = layout.boxes,
            x = pressX,
            y = pressY,
            tileHeight = TILE_HEIGHT_PX,
            shiftOf = shiftOf,
        )

        val palette = boomPalette(dark)
        val titleH = 46 * DENSITY
        val toolbarH = 48 * DENSITY
        /*
         * 画布上下各留出挤压余量，方便肉眼看"被顶开的行"是否还在可点范围内。
         */
        val margin = SQUEEZE_LIFT_PX + PAD_PX
        val bodyH = layout.height + margin * 2f
        val w = 1280
        val h = (titleH + bodyH + toolbarH + 24 * DENSITY).toInt()

        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)

        g.color = argb(palette.panelTop, 1f)
        g.fillRect(0, 0, w, h)

        /* ---------- 标题栏（与真机 PanelHeader 同布局：标题+字数居中，左返回、右复制）---------- */
        drawHeader(g, palette, w, titleH, tiles.size, preSelectedIdx.size)

        /* 内容区原点（与真机一致：titleH + padding） */
        val originX = 22 * DENSITY
        val originY = titleH + 10 * DENSITY + margin

        /* ---------- 预选高亮 + 整行底框 ---------- */
        if (preSelectedIdx.isNotEmpty()) {
            val runs = computeBoomRuns(layout, preSelectedIdx, TILE_HEIGHT_PX)
            val rowTops = (0 until layout.rowCount).map { r ->
                layout.boxes.firstOrNull { it.row == r }?.top ?: 0f
            }
            boomSelectionBgBox(
                rowTops = rowTops,
                minRow = minRow,
                maxRow = maxRow,
                rowBoxHeight = TILE_HEIGHT_PX + PAD_PX * 2f,
                shiftOf = shiftOf,
            )?.let { bg ->
                g.color = argb(palette.rowHighlight, 1f)
                g.fillRoundRect(
                    originX.toInt(), (originY + bg.top).toInt(),
                    (PANEL_WIDTH_PX + BG_EXTEND_X_PX * 2).toInt(), bg.height.toInt(),
                    (CORNER_PX * 2).toInt(), (CORNER_PX * 2).toInt(),
                )
            }
            runs.forEach { (key, rb) ->
                g.color = argb(palette.highlight, 1f)
                val shift = shiftOf(key.row)
                g.fillRoundRect(
                    (originX + rb.left).toInt(), (originY + rb.top + shift).toInt(),
                    rb.width.toInt(), rb.height.toInt(),
                    (CORNER_PX * 2).toInt(), (CORNER_PX * 2).toInt(),
                )
            }
        }

        /* ---------- 词块 + 文字 ---------- */
        tiles.forEachIndexed { index, tile ->
            val box = layout.boxes.getOrNull(index) ?: return@forEachIndexed
            val isSel = index in preSelectedIdx
            val isHit = index == hitIndex
            val shift = shiftOf(box.row)
            val px = originX + box.left
            val py = originY + box.top + shift

            if (!isSel) {
                g.color = argb(palette.tileBg, 1f)
                g.fillRoundRect(
                    px.toInt(), py.toInt(), box.width.toInt(), TILE_HEIGHT_PX.toInt(),
                    (CORNER_PX * 2).toInt(), (CORNER_PX * 2).toInt(),
                )
                /* 命中的词块额外描一圈红边 —— 让"点中了"这件事无法被误读。 */
                g.color = if (isHit) Color.RED else argb(palette.tileBorder, 1f)
                g.stroke = BasicStroke(if (isHit) BORDER_PX * 2.4f else BORDER_PX * 0.6f)
                g.drawRoundRect(
                    px.toInt(), py.toInt(), box.width.toInt(), TILE_HEIGHT_PX.toInt(),
                    (CORNER_PX * 2).toInt(), (CORNER_PX * 2).toInt(),
                )
            }

            g.font = cjkFont(TEXT_SIZE_PX)
            g.color = if (isSel) argb(palette.textSelected, 1f) else argb(palette.textNormal, 1f)
            val fm = g.fontMetrics
            val tw = fm.stringWidth(tile.text)
            g.drawString(
                tile.text,
                (px + (box.width - tw) / 2f).toInt(),
                (py + (TILE_HEIGHT_PX + fm.ascent - fm.descent) / 2f).toInt(),
            )
        }

        /* ---------- 原点标记（与真机 OriginMarker 同款：同心圆环）---------- */
        val markerX = pressX + originX
        val markerY = pressY + originY
        drawOriginMarker(g, markerX, markerY, dark)

        /* ---------- 按下点十字线：证明原点就是按下的位置 ---------- */
        g.color = Color(255, 0, 0, 190)
        g.stroke = BasicStroke(2f)
        g.drawLine((markerX - 24).toInt(), markerY.toInt(), (markerX + 24).toInt(), markerY.toInt())
        g.drawLine(markerX.toInt(), (markerY - 24).toInt(), markerX.toInt(), (markerY + 24).toInt())

        /* ---------- 底部工具栏（真机 FloatingActionRow：左3右2）---------- */
        drawToolbar(g, palette, w, titleH + bodyH)

        /* ---------- 说明文字 ---------- */
        g.font = cjkFont(9 * DENSITY)
        g.color = argb(palette.textSecondary, 1f)
        val verdict = if (hitIndex != null) {
            "HIT ok: '${tiles.getOrNull(hitIndex)?.text}'"
        } else {
            "HIT FAILED (null) — 这个位置点不中"
        }
        g.drawString(
            "$label | press=(${pressX.toInt()},${pressY.toInt()}) $verdict",
            (12 * DENSITY).toInt(),
            (h - 8 * DENSITY).toInt(),
        )

        g.dispose()
        outFile.parentFile?.mkdirs()
        ImageIO.write(img, "png", outFile)
        println("[Probe] ${outFile.name} $verdict tiles=${tiles.size} rows=${layout.rowCount}")

        return ProbeResult(
            hitIndex = hitIndex,
            hitText = hitIndex?.let { tiles.getOrNull(it)?.text },
            markerX = markerX,
            markerY = markerY,
            tileCount = tiles.size,
            rowCount = layout.rowCount,
            layoutHeight = layout.height,
            outFile = outFile,
        )
    }

    /** 标题栏：左返回、中间「大爆炸 + 字数」、右复制（与真机 PanelHeader 一致）。 */
    private fun drawHeader(
        g: java.awt.Graphics2D,
        palette: BoomPalette,
        w: Int,
        titleH: Float,
        tileCount: Int,
        selCount: Int,
    ) {
        g.font = cjkFont(18 * DENSITY)
        g.color = argb(palette.textNormal, 1f)
        g.drawString("‹", (12 * DENSITY).toInt(), (titleH * 0.62f).toInt())

        /* 标题与字数**整体居中**（用户明确要求，且真机已改成 Box 居中叠加）。 */
        g.font = cjkFont(15 * DENSITY)
        val title = "大爆炸"
        val titleW = g.fontMetrics.stringWidth(title)
        g.font = cjkFont(9 * DENSITY)
        val countText = if (selCount > 0) "已选 $selCount" else "共 $tileCount 字"
        val countW = g.fontMetrics.stringWidth(countText)
        val gap = 7 * DENSITY
        val totalW = titleW + gap + countW
        val startX = (w - totalW) / 2f

        g.font = cjkFont(15 * DENSITY)
        g.color = argb(palette.textNormal, 1f)
        g.drawString(title, startX.toInt(), (titleH * 0.62f).toInt())
        g.font = cjkFont(9 * DENSITY)
        g.color = argb(palette.textSecondary, 1f)
        g.drawString(countText, (startX + titleW + gap).toInt(), (titleH * 0.62f).toInt())

        g.font = cjkFont(12 * DENSITY)
        g.color = if (selCount > 0) argb(palette.highlight, 1f) else argb(palette.textDisabled, 1f)
        g.drawString("复制", (w - 44 * DENSITY).toInt(), (titleH * 0.62f).toInt())

        g.color = argb(palette.divider, 1f)
        g.fillRect(0, titleH.toInt(), w, 1)
    }

    /**
     * 底部工具栏：左三（搜索/词典/分词）+ 右二（分享/复制）。
     *
     * 与真机 FloatingActionRow 的分组一致，
     * 用来验证"功能键是否都在、有没有被裁掉"。
     */
    private fun drawToolbar(g: java.awt.Graphics2D, palette: BoomPalette, w: Int, top: Float) {
        val iconR = 18 * DENSITY
        val cy = top + 24 * DENSITY
        val gap = 10 * DENSITY
        val padX = 20 * DENSITY

        fun circle(cx: Float, label: String) {
            g.color = argb(palette.tileBg, 1f)
            g.fillOval(
                (cx - iconR).toInt(), (cy - iconR).toInt(),
                (iconR * 2).toInt(), (iconR * 2).toInt(),
            )
            g.color = argb(palette.tileBorder, 1f)
            g.stroke = BasicStroke(1.5f)
            g.drawOval(
                (cx - iconR).toInt(), (cy - iconR).toInt(),
                (iconR * 2).toInt(), (iconR * 2).toInt(),
            )
            g.font = cjkFont(9 * DENSITY)
            g.color = argb(palette.textNormal, 1f)
            val tw = g.fontMetrics.stringWidth(label)
            g.drawString(label, (cx - tw / 2f).toInt(), (cy + 3 * DENSITY).toInt())
        }

        val left = listOf("搜索", "词典", "分词")
        left.forEachIndexed { i, label ->
            circle(padX + iconR + i * (iconR * 2 + gap), label)
        }
        val right = listOf("分享", "复制")
        right.forEachIndexed { i, label ->
            val cx = w - padX - iconR - (right.size - 1 - i) * (iconR * 2 + gap)
            circle(cx, label)
        }
        g.color = argb(palette.divider, 1f)
        g.fillRect(0, top.toInt(), w, 1)
    }

    /**
     * 原点标记：与真机 OriginMarker 一致的**同心圆环**，
     * 由内向外逐渐变淡、变细，中心一个小实心点。
     *
     * 颜色跟随主题（浅色用深色描边），并加一圈对比色底描边保证任何背景可见。
     */
    private fun drawOriginMarker(g: java.awt.Graphics2D, cx: Float, cy: Float, dark: Boolean) {
        val maxR = 76 * DENSITY / 2f
        val main = if (dark) Color.WHITE else Color.BLACK
        val counter = if (dark) Color.BLACK else Color.WHITE

        val rings = 7
        for (i in 0 until rings) {
            val f = i / (rings - 1).toFloat()
            val r = maxR * (0.16f + 0.79f * f)
            val alpha = (0.55f - 0.51f * f).coerceAtLeast(0.02f)
            val strokeW = (1.6f - 1.0f * f) * DENSITY

            /* 对比色底描边（更粗、更淡），保证浅色/深色背景上都看得见。 */
            g.color = Color(
                counter.red, counter.green, counter.blue,
                (alpha * 0.34f * 255).toInt().coerceIn(0, 255),
            )
            g.stroke = BasicStroke(strokeW + 1.1f * DENSITY)
            g.drawOval((cx - r).toInt(), (cy - r).toInt(), (r * 2).toInt(), (r * 2).toInt())

            g.color = Color(
                main.red, main.green, main.blue,
                (alpha * 255).toInt().coerceIn(0, 255),
            )
            g.stroke = BasicStroke(strokeW)
            g.drawOval((cx - r).toInt(), (cy - r).toInt(), (r * 2).toInt(), (r * 2).toInt())
        }
        /* 中心点 */
        val dotR = maxR * 0.05f
        g.color = Color(counter.red, counter.green, counter.blue, 56)
        g.fillOval((cx - maxR * 0.075f).toInt(), (cy - maxR * 0.075f).toInt(),
            (maxR * 0.15f).toInt(), (maxR * 0.15f).toInt())
        g.color = Color(main.red, main.green, main.blue, 153)
        g.fillOval((cx - dotR).toInt(), (cy - dotR).toInt(),
            (dotR * 2).toInt(), (dotR * 2).toInt())
    }

    /* ---------- 与 BoomOffscreenRenderer 共用的量宽/建表/配色 ---------- */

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

    private fun buildTiles(text: String, override: List<String>): List<BoomTile> {
        var offset = 0
        var pendingBreak = false
        val out = ArrayList<BoomTile>(override.size)
        override.forEach { t ->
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

    private fun cjkFont(sizePx: Float): java.awt.Font =
        BoomOffscreenRenderer.cjkFontForTest(sizePx)

    private fun argb(value: Long, alpha: Float): Color {
        val a = ((value ushr 24) and 0xFF) / 255f * alpha
        val r = ((value ushr 16) and 0xFF).toInt()
        val gg = ((value ushr 8) and 0xFF).toInt()
        val b = (value and 0xFF).toInt()
        return Color(r, gg, b, (a * 255).toInt().coerceIn(0, 255))
    }
}
