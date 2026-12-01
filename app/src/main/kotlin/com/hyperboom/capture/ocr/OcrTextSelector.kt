package com.hyperboom.capture.ocr

import com.hyperboom.capture.CaptureBounds

/** The same cleaned line list is used for the displayed text AND anchor offsets. */
internal object OcrTextSelector {
    data class Line(val text: String, val bounds: CaptureBounds?, val confidence: Float = 0f)
    data class Selection(val lines: List<Line>, val anchorLine: Int) {
        val text: String get() = lines.joinToString("\n") { it.text }
        val anchorOffset: Int get() = lines.take(anchorLine.coerceAtLeast(0)).sumOf { it.text.length + 1 }
    }

    fun select(lines: List<Line>, x: Float, y: Float, density: Float, image: Boolean): Selection? {
        if (!x.isFinite() || !y.isFinite()) return null
        val cleaned = lines.map { it.copy(text = it.text.trim()) }.filter { line ->
            line.text.isNotEmpty() && line.text.any { it.isLetterOrDigit() }
        }
        if (cleaned.isEmpty()) return null
        val geometric = cleaned.indices.filter { cleaned[it].bounds?.isEmpty == false }
        if (geometric.isEmpty()) return Selection(cleaned, 0)
        val containing = geometric.filter { cleaned[it].bounds!!.contains(x, y) }
        /*
         * 触点落在**空白处**时（两行字之间、行尾留白、按钮里的图标上），
         * 任何一个框都不包含它，只能退到"最近的一行"。
         *
         * 这里曾经把"最近一行太远"直接判成没命中（返回 null）。
         * 真机上那是大面积误伤：美团这类卡片列表行距大、文字只占卡片一窄条，
         * 手指压在两行中间就永远取不到词，日志里表现为
         * `no local text recognized` 然后整次长按超时。
         *
         * 现在的判据宽松一档，只拦"离得离谱"的情况（最近的文字在几行以外，
         * 说明用户压根没按在这段话上）：
         * - 真图片内：不限制（图上文字本来就可能离触点很远）；
         * - 普通区域：允许 3 倍行高的距离。
         *
         * 注意这不改变"选哪一行"：仍然是距离最近的那一行，只是不再轻易否决。
         */
        val hit = if (containing.isNotEmpty()) containing.minBy { cleaned[it].bounds!!.area }
        else geometric.minBy { cleaned[it].bounds!!.distanceSquared(x, y) }
        val d = density.takeIf { it.isFinite() && it > 0f } ?: 1f
        val hitBounds = cleaned[hit].bounds!!
        val localRadius = maxOf(72f * d, minOf(160f * d, hitBounds.height * 3f))
        // Inside a confirmed picture, whitespace can legitimately be far from its caption.
        // Generic region OCR must not substitute distant UI text for a blank touch point.
        if (!image && containing.isEmpty() && hitBounds.distanceSquared(x, y) > localRadius * localRadius) return null
        val selected = linkedSetOf(hit)
        var changed = true
        while (changed) {
            changed = false
            for (index in geometric) {
                if (index in selected) continue
                val b = cleaned[index].bounds!!
                if (selected.any { sameParagraph(cleaned[it].bounds!!, b, d) }) {
                    selected.add(index)
                    changed = true
                }
            }
        }
        // Keep the engine's reading order; do not reorder mixed/rotated OCR text here.
        val indices = cleaned.indices.filter { it in selected }
        return Selection(indices.map { cleaned[it] }, indices.indexOf(hit))
    }

    /** Anchor over the exact displayed list. Do not regroup with a different density. */
    fun anchorOffset(lines: List<Line>, x: Float, y: Float): Int {
        val cleaned = lines.map { it.copy(text = it.text.trim()) }.filter {
            it.text.isNotEmpty() && it.text.any { ch -> ch.isLetterOrDigit() }
        }
        val geometric = cleaned.indices.filter { cleaned[it].bounds?.isEmpty == false }
        if (geometric.isEmpty()) return cleaned.joinToString("\n") { it.text }.length / 2
        val containing = geometric.filter { cleaned[it].bounds!!.contains(x, y) }
        val hit = if (containing.isNotEmpty()) containing.minBy { cleaned[it].bounds!!.area }
        else geometric.minBy { cleaned[it].bounds!!.distanceSquared(x, y) }
        val lineStart = cleaned.take(hit).sumOf { it.text.length + 1 }
        /*
         * ==================== 行内字符插值（修复"指纹标记总在开头"）====================
         *
         * 旧实现只返回**命中行的起始下标**：只要按在第一行，结果恒为 0，
         * 于是面板里的原点标记永远钉在第一个词块上 ——
         * 用户看到的"指纹和实际长按位置不符"就是这么来的。
         *
         * OCR 行是整行一个框，选区内部没有字符级几何，只能按**横向比例**估算：
         *
         *     t = (x - left) / width     落在第几个字 ≈ t * 字数
         *
         * 中文近似等宽，误差一个字以内；比"永远第 0 个"精确得多。
         * 结果夹在 [0, 字数-1]，不会越过本行。
         */
        val bounds = cleaned[hit].bounds ?: return lineStart
        val text = cleaned[hit].text
        if (bounds.width <= 0f || text.isEmpty()) return lineStart
        val t = ((x - bounds.left) / bounds.width).coerceIn(0f, 1f)
        val within = (t * text.length).toInt().coerceIn(0, text.length - 1)
        return lineStart + within
    }

    internal fun sameParagraph(a: CaptureBounds, b: CaptureBounds, density: Float): Boolean {
        val overlapX = minOf(a.right, b.right) - maxOf(a.left, b.left)
        val overlapY = minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)
        val gapY = maxOf(0, maxOf(a.top - b.bottom, b.top - a.bottom))
        val gapX = maxOf(0, maxOf(a.left - b.right, b.left - a.right))
        val typicalHeight = minOf(a.height, b.height).coerceAtLeast(1)
        if (overlapX >= minOf(a.width, b.width) * 0.4f &&
            gapY <= maxOf(10f * density, typicalHeight * 0.85f)) return true
        return overlapY >= typicalHeight * 0.5f && gapX <= maxOf(8f * density, typicalHeight * 0.75f)
    }
}
