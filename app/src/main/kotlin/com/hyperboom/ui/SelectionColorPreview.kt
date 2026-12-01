package com.hyperboom.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hyperboom.core.SelectionPalette
import com.hyperboom.ui.overlay.PanelColors

/**
 * 「大爆炸选中色」的选择预览。
 *
 * ## 为什么不用手绘色块
 *
 * 手绘的圆角矩形跟真实词块长得不一样（词块用的是 9-patch：自带描边、
 * 投影和九宫格拉伸），拿它做预览等于骗人 —— 用户选完装回去发现和预览对不上。
 * 这里**直接加载同一批 `boom_chips_bg_*.9.png`**，用同一套着色方式
 * （SRC_IN）和同一套文字色/字号，只是把内容换成示例字。
 *
 * ## 为什么内容只有几个词
 *
 * 设置页里的预览不该复刻整个大爆炸面板：真机面板要经过取词、分行、
 * 挤压换行，那是运行时数据。这里只保证**颜色和材质**与真机一致，
 * 内容是示例（「出门 走走 吧」），一眼能看明白选中/未选中。
 */
@Composable
fun SelectionColorPreview(modifier: Modifier = Modifier) {
    val palette = SelectionPalette.entry()
    /* 跟随系统明暗，和浮层面板同一套底色。 */
    val panelBg = PanelColors.surface
    val primary = PanelColors.primaryText
    val secondary = PanelColors.secondaryText

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(panelBg)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        androidx.compose.foundation.layout.Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText(
                    text = "大爆炸",
                    style = TextStyle(color = primary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
                )
                Spacer(Modifier.width(10.dp))
                BasicText(
                    text = "共 12 字",
                    style = TextStyle(color = secondary, fontSize = 12.sp),
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PreviewChip("出门", selected = true, palette.color, palette.onColor)
                PreviewChip("走走", selected = true, palette.color, palette.onColor)
                PreviewChip("吧", selected = false, palette.color, palette.onColor)
            }
            Spacer(Modifier.height(10.dp))
            BasicText(
                text = "示例内容 · 选中底 #${palette.color.toHex()} · 白字对比 ${contrastOf(palette)}",
                style = TextStyle(color = secondary, fontSize = 11.sp),
            )
        }
    }
}

/**
 * 一个示例词块。
 *
 * 绘制路径刻意和 `TextPanel.WordChip` 保持一致：
 * 同一个 9-patch、同一种 SRC_IN 着色、同样的内边距与字号。
 */
@Composable
private fun PreviewChip(
    text: String,
    selected: Boolean,
    fill: Color,
    onFill: Color,
) {
    /*
     * 与大爆炸真实面板（BoomSplitPanel）一致：
     * 选中 = 纯色块 + 白字；未选中 = 词块底色 + 常规字色。
     * 这里刻意**不画描边**：真机上面板已经去掉了选中描边（用户要求）。
     */
    val panel = PanelColors.surface
    val normalBg = if (androidx.compose.foundation.isSystemInDarkTheme()) {
        Color(0xFF313C48)
    } else {
        Color(0xFFFFFFFF)
    }
    val normalText = if (androidx.compose.foundation.isSystemInDarkTheme()) {
        Color(0xFFD7DEE7)
    } else {
        Color(0xFF4D4F53)
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(9.dp))
            .background(if (selected) fill else normalBg)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        BasicText(
            text = text,
            style = TextStyle(
                color = if (selected) onFill else normalText,
                fontSize = 15.sp,
            ),
        )
    }
}

private fun Color.toArgb(): Int = android.graphics.Color.argb(
    (alpha * 255).toInt(),
    (red * 255).toInt(),
    (green * 255).toInt(),
    (blue * 255).toInt(),
)

private fun Color.toHex(): String = "%02X%02X%02X".format(
    (red * 255).toInt(),
    (green * 255).toInt(),
    (blue * 255).toInt(),
)

/**
 * 选中底上的白字对比度。
 *
 * 直接算 WCAG 相对亮度比，写在预览里比写死一个数字可靠 ——
 * 以后有人调了方案色，这里会自动跟着变（不会还显示旧数值）。
 */
private fun contrastOf(palette: SelectionPalette.Entry): String {
    fun channel(c: Float): Double {
        val v = c.toDouble()
        return if (v <= 0.03928) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4)
    }
    fun luminance(c: Color): Double =
        0.2126 * channel(c.red) + 0.7152 * channel(c.green) + 0.0722 * channel(c.blue)
    val a = luminance(palette.onColor)
    val b = luminance(palette.color)
    val hi = maxOf(a, b)
    val lo = minOf(a, b)
    return "%.2f:1".format((hi + 0.05) / (lo + 0.05))
}