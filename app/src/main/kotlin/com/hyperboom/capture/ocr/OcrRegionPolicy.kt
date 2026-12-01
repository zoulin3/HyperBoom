package com.hyperboom.capture.ocr

import com.hyperboom.capture.CaptureBounds
import kotlin.math.roundToInt

/** Never move the crop onto a different target, and never bypass an explicit safety denial. */
internal object OcrRegionPolicy {
    fun around(x: Float, y: Float, window: CaptureBounds, screen: CaptureBounds): CaptureBounds? {
        if (!x.isFinite() || !y.isFinite() || screen.isEmpty) return null
        val usable = window.intersect(screen) ?: return null
        if (!usable.contains(x, y)) return null
        val width = minOf(usable.width, maxOf(1, (screen.width * 0.78f).roundToInt()))
        val height = minOf(usable.height, maxOf(1, (screen.height * 0.15f).roundToInt()))
        val left = (x.roundToInt() - width / 2).coerceIn(usable.left, usable.right - width)
        val top = (y.roundToInt() - height / 2).coerceIn(usable.top, usable.bottom - height)
        return CaptureBounds(left, top, left + width, top + height)
    }

    fun clip(
        requested: CaptureBounds,
        window: CaptureBounds,
        screen: CaptureBounds,
        x: Float,
        y: Float,
        occlusions: List<CaptureBounds> = emptyList(),
        passwords: List<CaptureBounds> = emptyList(),
        density: Float = 1f,
    ): CaptureBounds? {
        var region = requested.intersect(window)?.intersect(screen) ?: return null
        if (!region.contains(x, y)) return null
        for (obstacle in occlusions) {
            if (!region.intersects(obstacle)) continue
            if (obstacle.contains(x, y)) return null
            // Pick the largest remainder that still contains the ORIGINAL press.
            region = listOf(
                CaptureBounds(region.left, region.top, minOf(region.right, obstacle.left), region.bottom),
                CaptureBounds(maxOf(region.left, obstacle.right), region.top, region.right, region.bottom),
                CaptureBounds(region.left, region.top, region.right, minOf(region.bottom, obstacle.top)),
                CaptureBounds(region.left, maxOf(region.top, obstacle.bottom), region.right, region.bottom),
            ).filter { it.contains(x, y) && !it.intersects(obstacle) }.maxByOrNull { it.area } ?: return null
        }
        val margin = maxOf(1, (density.takeIf { it.isFinite() && it > 0f } ?: 1f).roundToInt())
        if (passwords.any { region.intersects(it.expanded(margin)) }) return null
        if (region.width < 80 || region.height < 40 || occlusions.any { region.intersects(it) }) return null
        return region
    }
}
