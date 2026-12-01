package com.hyperboom.capture.ocr

import com.hyperboom.capture.CaptureBounds

/** Recognition work can be reduced WITHOUT changing detection or the final text
 * selector. Test candidate labels in the selector's exact hit order, then decode
 * a conservative geometric component. False-positive boxes may make it larger,
 * but cannot cut a paragraph that the original selector would have returned.
 */
internal object OcrCandidatePolicy {
    data class Focus(val x: Float, val y: Float, val density: Float, val image: Boolean)

    fun ranked(bounds: List<CaptureBounds>, x: Float, y: Float): List<Int> {
        val containing = bounds.indices.filter { bounds[it].contains(x, y) }
            .sortedBy { bounds[it].area }
        val remaining = bounds.indices.filter { it !in containing }
            .sortedBy { bounds[it].distanceSquared(x, y) }
        return containing + remaining
    }

    fun component(bounds: List<CaptureBounds>, seed: Int, density: Float): Set<Int> {
        if (seed !in bounds.indices) return emptySet()
        val d = density.takeIf { it.isFinite() && it > 0f } ?: 1f
        val selected = linkedSetOf(seed)
        val queue = ArrayDeque<Int>().apply { add(seed) }
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            for (index in bounds.indices) {
                if (index !in selected && OcrTextSelector.sameParagraph(bounds[current], bounds[index], d)) {
                    selected.add(index)
                    queue.add(index)
                }
            }
        }
        return selected
    }

    fun readable(text: String): Boolean = text.trim().any { it.isLetterOrDigit() }

    /**
     * 这一个候选框值不值得送去识别。
     *
     * 半径必须与 [OcrTextSelector.select] 的判定**同源同宽**：
     * 选择器允许"触点落在行间空白、最近的文字在 3 倍行高内"，
     * 这里如果还用旧的 1.5 倍，就会把选择器本来要接受的那一行
     * 提前剪掉，变成"识别了却取不到词"。两处同宽，才不会互相打架。
     */
    fun local(bounds: CaptureBounds, focus: Focus): Boolean {
        if (focus.image) return true
        val d = focus.density.takeIf { it.isFinite() && it > 0f } ?: 1f
        val radius = maxOf(72f * d, minOf(160f * d, bounds.height * 3f))
        return bounds.distanceSquared(focus.x, focus.y) <= radius * radius
    }
}
