package com.hyperboom.ui.overlay

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.dp

/** 两页共用同一套选区绘制：大底框 → 单个选中块 → 子节点文字。 */
internal object BoomSelectionStyle {
    val FrameCorner = 30.dp
}

internal fun boomSelectionFrame(top: Float, bottom: Float, width: Float): Rect = Rect(
    -BG_EXTEND_X_PX, top - SqueezePadPx, width + BG_EXTEND_X_PX, bottom + SqueezePadPx,
)

internal fun boomTileHighlightRect(rect: Rect): Rect = Rect(
    rect.left - RunPadPx / 3f, rect.top - RunPadPx,
    rect.right + RunPadPx / 3f, rect.bottom + RunPadPx,
)

internal fun DrawScope.drawBoomSelectionFrame(rect: Rect, color: Color, corner: Float, alpha: Float = 1f) {
    if (rect.width <= 0f || rect.height <= 0f) return
    drawRoundRect(
        color = color.copy(alpha = color.alpha * alpha),
        topLeft = rect.topLeft, size = rect.size,
        cornerRadius = CornerRadius(corner, corner),
    )
}

internal fun DrawScope.drawBoomTileHighlight(rect: Rect, color: Color, corner: Float, alpha: Float = 1f) {
    val expanded = boomTileHighlightRect(rect)
    if (expanded.width <= 0f || expanded.height <= 0f) return
    drawRoundRect(
        color = color.copy(alpha = alpha),
        topLeft = expanded.topLeft, size = expanded.size,
        cornerRadius = CornerRadius(corner + RunPadPx, corner + RunPadPx),
    )
}

/**
 * 标记高亮：半透明填充 + 一圈描边。
 *
 * ## 为什么不能只填色
 *
 * 标记是**持久**的，会和选中高亮叠在同一条文字上。两者都只是色块时，
 * 叠起来只剩一团模糊的颜色，用户分不清"这段被标了"还是"这段正被选着"。
 * 加描边后，即使填充被选中色盖住，边界仍然可见；
 * 而选中高亮的绘制器（[drawBoomTileHighlight]）不带描边，
 * 两者在形状语言上就不同，不容易混。
 */
internal fun DrawScope.drawBoomMarkHighlight(
    rect: Rect,
    fill: Color,
    stroke: Color,
    corner: Float,
    strokeWidth: Float = 2f,
) {
    val expanded = boomTileHighlightRect(rect)
    if (expanded.width <= 0f || expanded.height <= 0f) return
    val radius = CornerRadius(corner + RunPadPx, corner + RunPadPx)
    drawRoundRect(color = fill, topLeft = expanded.topLeft, size = expanded.size, cornerRadius = radius)
    drawRoundRect(
        color = stroke,
        topLeft = expanded.topLeft, size = expanded.size,
        cornerRadius = radius,
        style = androidx.compose.ui.graphics.drawscope.Stroke(width = strokeWidth),
    )
}
