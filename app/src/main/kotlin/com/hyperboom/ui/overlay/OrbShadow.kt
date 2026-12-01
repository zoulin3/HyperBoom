package com.hyperboom.ui.overlay

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate

/** Cached broad, light ring with a genuinely transparent center. No per-frame blur allocation. */
@Composable
internal fun rememberOrbShadowBrush(radius: Float): Brush = remember(radius) {
    val distances = floatArrayOf(0f, 0.40f, 0.58f, 0.65f, 0.74f, 0.84f, 0.94f, 1.02f, 1.10f, 1.18f, 1.28f, 1.40f, 1.52f, 1.60f, 1.66f)
    Brush.radialGradient(
        colorStops = distances.map {
            it / OrbVisualGeometry.SHADOW_OUTER_RADIUS to
                Color(0xFF41444E).copy(alpha = OrbVisualGeometry.shadowOpacity(it))
        }.toTypedArray(),
        center = Offset.Zero,
        radius = (radius * OrbVisualGeometry.SHADOW_OUTER_RADIUS).coerceAtLeast(1f),
    )
}

internal fun DrawScope.drawOrbShadow(
    brush: Brush,
    radius: Float,
    center: Offset,
    uniformScale: Float,
    stretchX: Float,
    stretchY: Float,
    rotation: Float,
    alpha: Float,
    occlusionPath: Path,
) {
    if (uniformScale <= 0.001f || alpha <= 0.003f) return
    val scaledR = radius * uniformScale
    translate(center.x, center.y) {
        rotate(rotation, pivot = Offset.Zero) {
            // Remove the actual sphere's silhouette from the shadow, so translucent glass
            // never gets a dark ring painted across it. The circle behind stays circular.
            occlusionPath.rewind()
            occlusionPath.addOval(Rect(
                -scaledR * stretchX, -scaledR * stretchY,
                scaledR * stretchX, scaledR * stretchY,
            ))
            clipPath(occlusionPath, clipOp = ClipOp.Difference) {
                rotate(-rotation, pivot = Offset.Zero) {
                    translate(0f, scaledR * OrbVisualGeometry.SHADOW_OFFSET_RADIUS) {
                        scale(uniformScale, uniformScale, Offset.Zero) {
                            drawCircle(
                                brush = brush,
                                radius = radius * OrbVisualGeometry.SHADOW_OUTER_RADIUS,
                                center = Offset.Zero,
                                alpha = alpha.coerceIn(0f, 1f),
                            )
                        }
                    }
                }
            }
        }
    }
}
