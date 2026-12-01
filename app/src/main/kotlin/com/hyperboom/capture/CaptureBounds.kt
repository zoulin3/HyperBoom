package com.hyperboom.capture

/** Immutable screen/bitmap geometry. No Android stubs: the production rules are JVM-testable. */
internal data class CaptureBounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val isEmpty: Boolean get() = width <= 0 || height <= 0
    val area: Long get() = if (isEmpty) 0L else width.toLong() * height

    fun contains(x: Float, y: Float): Boolean = !isEmpty && x.isFinite() && y.isFinite() &&
        x >= left && x < right && y >= top && y < bottom

    fun contains(other: CaptureBounds): Boolean = !other.isEmpty &&
        left <= other.left && top <= other.top && right >= other.right && bottom >= other.bottom

    fun intersects(other: CaptureBounds): Boolean = !isEmpty && !other.isEmpty &&
        left < other.right && other.left < right && top < other.bottom && other.top < bottom

    fun intersect(other: CaptureBounds): CaptureBounds? = CaptureBounds(
        maxOf(left, other.left), maxOf(top, other.top), minOf(right, other.right), minOf(bottom, other.bottom),
    ).takeUnless { it.isEmpty }

    fun expanded(margin: Int): CaptureBounds = CaptureBounds(left - margin, top - margin, right + margin, bottom + margin)

    fun distanceSquared(x: Float, y: Float): Float {
        val dx = maxOf(left - x, 0f, x - right)
        val dy = maxOf(top - y, 0f, y - bottom)
        return dx * dx + dy * dy
    }
}
