package com.hyperboom.capture

import kotlin.math.hypot

/** Final UP wins over throttled MOVE. No reading/OCR occurs while the ball is being dragged. */
internal object FinalCaptureTarget {
    data class Point(val x: Float, val y: Float)
    private fun valid(x: Float,y: Float) = x.isFinite() && y.isFinite() && x >= 0f && y >= 0f && (x > 0f || y > 0f)
    fun release(x: Float,y: Float,lastX: Float,lastY: Float): Point? = when {
        valid(x,y) -> Point(x,y)
        valid(lastX,lastY) -> Point(lastX,lastY)
        else -> null
    }
    fun moved(downX: Float,downY: Float,x: Float,y: Float,density: Float): Boolean {
        if (!valid(downX,downY) || !valid(x,y)) return true
        val d = density.takeIf { it.isFinite() && it > 0f } ?: 1f
        return hypot(x-downX,y-downY) > 12f*d
    }
}
