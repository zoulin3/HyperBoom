package com.hyperboom.ui.overlay

/** Local release range and the independent, hollow circular shadow footprint. No display access. */
internal object OrbVisualGeometry {
    const val RELEASE_EXTRA_RADII = 0.75f
    const val SHADOW_OFFSET_RADIUS = 1.10f
    const val SHADOW_OUTER_RADIUS = 1.66f
    const val SHADOW_INNER_CLEAR_RADIUS = 0.58f
    const val SHADOW_PEAK_RADIUS = 1.10f
    const val SHADOW_PEAK_ALPHA = 0.070f

    /** Release goes three quarters of a ball radius farther than the configured press wave, never fullscreen. */
    fun releaseReach(pressRangeMultiplier: Float, rippleRadius: Float): Float =
        (pressRangeMultiplier.coerceAtLeast(1f) + RELEASE_EXTRA_RADII) * rippleRadius.coerceAtLeast(1f)

    fun releaseFrontPx(timelineFront: Float, rangeMultiplier: Float, reach: Float, rippleRadius: Float): Float {
        val radius = rippleRadius.coerceAtLeast(1f)
        val progress = (timelineFront / rangeMultiplier.coerceAtLeast(1f)).coerceIn(0f, 1f)
        return radius + (maxOf(radius, reach) - radius) * progress
    }

    /** Empty center, feathered inside AND outside; not a solid disk or a narrow outline. */
    fun shadowOpacity(normalizedDistance: Float): Float {
        val inner = smoothstep(SHADOW_INNER_CLEAR_RADIUS, SHADOW_PEAK_RADIUS, normalizedDistance)
        val outer = 1f - smoothstep(SHADOW_PEAK_RADIUS, SHADOW_OUTER_RADIUS, normalizedDistance)
        return SHADOW_PEAK_ALPHA * inner * outer
    }

    private fun smoothstep(start: Float, end: Float, x: Float): Float {
        val t = ((x - start) / (end - start)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
