package com.hyperboom.ui.overlay

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect

/** 光标和行判定只读版式矩形，不读取 graphicsLayer 之后的测量结果。 */
internal data class EditCaretGeometry(val row: Int, val rect: Rect)

internal fun editCaretGeometry(
    glyphs: List<Glyph>, layout: BoomLayoutResult, cursor: Int,
): EditCaretGeometry? {
    val rightIndex = glyphs.indexOfFirst { it.start >= cursor }
    val leftIndex = glyphs.indexOfLast { it.end <= cursor }
    val right = layout.boxes.getOrNull(rightIndex)
    val left = layout.boxes.getOrNull(leftIndex)
    val anchor = right ?: left ?: return null
    val x = when {
        right != null && left != null && right.row == left.row -> (left.right + right.left) / 2f
        right != null -> right.left
        else -> anchor.right
    }
    return EditCaretGeometry(anchor.row, Rect(x, anchor.top, x, anchor.bottom))
}

/** 光标工具条占用真实的行间空间，避免它覆盖下一行并截走字的单击。 */
internal fun editLayoutWithCaretRail(
    layout: BoomLayoutResult, caretRow: Int, railHeight: Float, stemOverhang: Float,
    rowGap: Float, safeGap: Float,
): BoomLayoutResult {
    if (caretRow < 0) return layout
    val extra = (stemOverhang + 2f + railHeight + safeGap - rowGap).coerceAtLeast(0f)
    val boxes = layout.boxes.map { box ->
        if (box.row <= caretRow) box else box.copy(top = box.top + extra, bottom = box.bottom + extra)
    }
    return layout.copy(boxes = boxes, height = (boxes.lastOrNull()?.bottom ?: 0f))
}

/** 最终绘制坐标也用于命中；包括入场、行避让、光标避让以及中心缩放。 */
internal fun editVisualRect(
    layoutRect: Rect,
    entryRect: Rect?,
    reflow: Float,
    rowShift: Float,
    dodge: Float,
    scale: Float = 1f,
): Rect {
    val p = reflow.coerceIn(0f, 1f)
    val from = entryRect ?: layoutRect
    fun mix(a: Float, b: Float) = a + (b - a) * p
    val target = Rect(
        mix(from.left, layoutRect.left) + dodge,
        mix(from.top, layoutRect.top) + rowShift,
        mix(from.right, layoutRect.right) + dodge,
        mix(from.bottom, layoutRect.bottom) + rowShift,
    )
    val halfW = target.width * scale / 2f
    val halfH = target.height * scale / 2f
    return Rect(target.center.x - halfW, target.center.y - halfH,
        target.center.x + halfW, target.center.y + halfH)
}

internal fun editHitGlyph(rects: List<Rect>, point: Offset, maxDistance: Float = Float.MAX_VALUE): Int? {
    var best: Int? = null
    var bestDistance = Float.MAX_VALUE
    rects.forEachIndexed { index, rect ->
        if (rect.contains(point)) return index
        val dx = point.x - point.x.coerceIn(rect.left, rect.right)
        val dy = point.y - point.y.coerceIn(rect.top, rect.bottom)
        val distance = dx * dx + dy * dy
        if (distance < bestDistance) {
            bestDistance = distance
            best = index
        }
    }
    return best.takeIf { bestDistance <= maxDistance * maxDistance }
}

/** 高亮块不随文字的选中缩放变宽，复用 Big Bang 分块间距，避免相邻块黏连。 */
internal fun editHighlightRect(visualRect: Rect, selectedScale: Float): Rect {
    val halfW = visualRect.width / selectedScale / 2f
    val halfH = visualRect.height / selectedScale / 2f
    return Rect(visualRect.center.x - halfW, visualRect.center.y - halfH,
        visualRect.center.x + halfW, visualRect.center.y + halfH)
}

/**
 * 编辑页底框的上下留白。
 *
 * ## 为什么不直接沿用大爆炸的 104px
 *
 * 大爆炸的留白 104px 是配合它自己的避让量（≈36dp）算出来的。
 * 编辑页把避让量收小了（[EDIT_ROW_LIFT_FACTOR]），若留白不动，
 * 「行距 + 避让 − 留白」会在中低密度机型上变成**负数** ——
 * 邻行文字直接压进底框里。实测：
 *
 * | 密度 | 行距+避让−104px |
 * |---|---|
 * | 2.00 | −36px |
 * | 2.75 | −11px |
 * | 3.25 |  +6px |
 *
 * 所以留白按「行距 + 避让」走，并保留一点安全缝，
 * 再与大爆炸值取小 —— 高密度机型上观感仍接近大爆炸，低密度不会翻车。
 */
internal fun editFramePad(rowGap: Float, lift: Float, safeGap: Float): Float =
    minOf(SqueezePadPx, rowGap + lift - safeGap).coerceAtLeast(lift * 0.6f)

/** 大底框直接复用 Big Bang 的绘制，但留白按编辑页几何来。 */
internal fun editSelectionFrame(
    layout: BoomLayoutResult, selected: Set<Int>, width: Float, pad: Float,
): Rect? {
    val boxes = layout.boxes.filter { it.index in selected }
    if (boxes.isEmpty()) return null
    val top = boxes.minOf { it.top }
    val bottom = boxes.maxOf { it.bottom }
    return Rect(-BG_EXTEND_X_PX, top - pad, width + BG_EXTEND_X_PX, bottom + pad)
}

/** 过渡帧也让邻行避开实际底框，而不只是避开未来的目标矩形。 */
internal fun editRowOffsets(
    layout: BoomLayoutResult,
    selected: Set<Int>,
    animated: List<Float>,
    frame: Rect?,
    gap: Float,
): List<Float> {
    val rows = layout.boxes.filter { it.index in selected }.map { it.row }
    val first = rows.minOrNull() ?: return animated
    val last = rows.maxOrNull() ?: return animated
    if (frame == null) return animated
    val result = animated.toMutableList()
    val byRow = layout.boxes.groupBy { it.row }
    // 新加入选区的行落在框内，不沿用它原来位于框外时的位移。
    for (row in first..last) result[row] = 0f
    // 从临近底框的一行向外排开，保留各行间距；禁止把多行钳到同一条边。
    var upperLimit = frame.top - gap
    for (row in (first - 1) downTo 0) {
        val boxes = byRow[row] ?: continue
        if (row !in result.indices) continue
        result[row] = minOf(result[row], upperLimit - boxes.maxOf { it.bottom })
        upperLimit = boxes.minOf { it.top } + result[row] - gap
    }
    var lowerLimit = frame.bottom + gap
    for (row in (last + 1) until result.size) {
        val boxes = byRow[row] ?: continue
        result[row] = maxOf(result[row], lowerLimit - boxes.minOf { it.top })
        lowerLimit = boxes.maxOf { it.bottom } + result[row] + gap
    }
    /* 过渡帧不许把某一行甩出太多，否则会被 verticalScroll 裁掉。 */
    val limit = layout.boxes.firstOrNull()?.let { (it.bottom - it.top) * 3f } ?: Float.MAX_VALUE
    return result.map { it.coerceIn(-limit, limit) }
}

/** 兼容离屏/回归调用；生产入口使用同一 Big Bang 底框几何。 */
internal fun editSelectionRects(
    measured: List<EditGlyphRect>, ranges: Array<IntArray>, flowOffset: Offset,
    padding: Float, width: Float, extendX: Float,
): List<Rect> {
    val selected = measured.filter { EditOps.selectionContains(ranges, it.glyph.start, it.glyph.end) }
    if (selected.isEmpty()) return emptyList()
    return listOf(Rect(-extendX, selected.minOf { it.rect.top } - flowOffset.y - padding,
        width + extendX, selected.maxOf { it.rect.bottom } - flowOffset.y + padding))
}
