package com.hyperboom.ui.overlay

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate

/** Release-only styling. A zero progress leaves the held and round-back sphere unchanged. */
internal object OrbReleaseFinish {
    const val SOFTEN_RAMP_END = 0.50f
    const val EDGE_INNER_START = 0.985f
    const val EDGE_OUTER_START = 1.02f
    const val EDGE_INNER_END = 0.87f
    const val EDGE_OUTER_END = 1.20f
    const val TEXTURE_BLUR_RADIUS_RATIO = 0.055f
    const val TEXTURE_BLUR_MAX_PX = 12f
    const val GLOW_OUTER_RADIUS = 1.65f
    const val GLOW_MAX_ALPHA = 0.12f

    fun amount(progress: Float): Float {
        val t = (progress / SOFTEN_RAMP_END).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    fun edgeInner(progress: Float): Float =
        EDGE_INNER_START + (EDGE_INNER_END - EDGE_INNER_START) * amount(progress)
    fun edgeOuter(progress: Float): Float =
        EDGE_OUTER_START + (EDGE_OUTER_END - EDGE_OUTER_START) * amount(progress)
    fun blurRadius(radius: Float, progress: Float): Float =
        (radius * TEXTURE_BLUR_RADIUS_RATIO).coerceIn(0f, TEXTURE_BLUR_MAX_PX) * amount(progress)
    fun glowAlpha(progress: Float, sphereAlpha: Float): Float =
        GLOW_MAX_ALPHA * amount(progress) * sphereAlpha.coerceIn(0f, 1f)
    fun glowFalloff(normalizedDistance: Float): Float {
        val t = ((normalizedDistance - 0.45f) / (GLOW_OUTER_RADIUS - 0.45f)).coerceIn(0f, 1f)
        return 1f - t * t * (3f - 2f * t)
    }
}

@Composable
internal fun rememberOrbReleaseGlow(radius: Float): Brush = remember(radius) {
    val distances = floatArrayOf(0f, 0.45f, 0.65f, 0.85f, 1.0f, 1.2f, 1.4f, 1.65f)
    Brush.radialGradient(
        colorStops = distances.map {
            it / OrbReleaseFinish.GLOW_OUTER_RADIUS to
                Color(0xFFF7FAFF).copy(alpha = OrbReleaseFinish.glowFalloff(it))
        }.toTypedArray(),
        center = Offset.Zero,
        radius = (radius * OrbReleaseFinish.GLOW_OUTER_RADIUS).coerceAtLeast(1f),
    )
}

internal fun DrawScope.drawOrbReleaseGlow(
    brush: Brush,
    radius: Float,
    center: Offset,
    uniformScale: Float,
    stretchX: Float,
    stretchY: Float,
    rotation: Float,
    progress: Float,
    sphereAlpha: Float,
) {
    val glowAlpha = OrbReleaseFinish.glowAlpha(progress, sphereAlpha)
    if (uniformScale <= 0.001f || glowAlpha <= 0.001f) return
    translate(center.x, center.y) {
        rotate(rotation, pivot = Offset.Zero) {
            scale(uniformScale * stretchX, uniformScale * stretchY, Offset.Zero) {
                drawCircle(
                    brush = brush,
                    radius = radius * OrbReleaseFinish.GLOW_OUTER_RADIUS,
                    center = Offset.Zero,
                    alpha = glowAlpha,
                )
            }
        }
    }
}
