package com.hyperboom.ui.overlay

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

/**
 * 长按原点标记：一组同心细圆环。
 *
 * 它只回答一个问题："我刚才长按的是这一带。"
 *
 * 设计要点：
 * 1. 五层同心圆，由外到内逐渐变细变淡，形成涟漪感。
 *    早期只有单圈，像孤零零的靶心，不够说明"这是一个范围"。
 * 2. 颜色很浅：满白在深色面板上过于抢眼会盖住文字，
 *    这里用 45%~12% 递进的白色透明度，远看是柔和光晕。
 * 3. 画在文字之上：压在词块上面才看得清，放下面会被遮住。
 * 4. 一旦选中文字就淡出：只负责"刚打开时告诉用户原点在哪"。
 */
@Composable
internal fun OriginMarker(
    x: Float,
    y: Float,
    closing: Boolean,
    visible: Boolean = true,
    modifier: Modifier = Modifier,
) {
    /* 入场只播一次：位置变化不再重置，否则会一闪一闪。 */
    val appear = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        appear.animateTo(1f, tween(320, easing = FastOutSlowInEasing))
    }

    val closeFade = remember { Animatable(1f) }
    LaunchedEffect(closing) {
        if (closing) {
            closeFade.animateTo(0f, tween(CLOSE_DURATION_MS.toInt(), easing = LinearEasing))
        } else {
            closeFade.snapTo(1f)
        }
    }

    /* 选中文字后淡出 / 取消选中后淡入，比入场更长，退场要柔和。 */
    val contentFade = remember { Animatable(1f) }
    LaunchedEffect(visible) {
        if (visible) {
            contentFade.animateTo(1f, tween(240, easing = FastOutSlowInEasing))
        } else {
            contentFade.animateTo(0f, tween(260, easing = FastOutSlowInEasing))
        }
    }

    /*
     * 描边颜色必须跟随主题。
     *
     * 之前固定用白色：深色模式下清晰，但**浅色背景上白圈直接看不见**。
     * 原点标记画在其它应用内容之上，底下是什么颜色无法预知，
     * 所以跟着系统明暗走最稳妥：
     * - 浅色主题 → 深色描边（黑），在白底上看得清；
     * - 深色主题 → 浅色描边（白），在黑底上看得清。
     *
     * 必须在 Composable 作用域里读（isSystemInDarkTheme 是 @Composable），
     * 不能放进 Canvas 的绘制 lambda。
     */
    val isDark = androidx.compose.foundation.isSystemInDarkTheme()
    val mainColor = if (isDark) Color.White else Color.Black
    /* 对比色：与主色相反，压得很淡，只作为轮廓兜底。 */
    val counterColor = if (isDark) Color.Black else Color.White

    Canvas(
        modifier = modifier
            .size(MARKER_SIZE)
            .graphicsLayer {
                translationX = x - size.width / 2f
                translationY = y - size.height / 2f
                alpha = appear.value * closeFade.value * contentFade.value
                val s = 0.88f + 0.12f * appear.value
                scaleX = s
                scaleY = s
            },
    ) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val maxR = size.minDimension / 2f

        /*
         * ## 指纹解锁式的**同心圆环**
         *
         * 参考用户给的第二张图（指纹识别那种）：一圈套一圈的细环，
         * 越往外越淡、越细，中心留空。
         *
         * 这与"实心发光球"是两种完全不同的东西：
         * - 实心球是把圆**填满**，靠渐变变淡；
         * - 环纹只画**描边**，靠半径递增 + 透明度递减拉开层次。
         *
         * 实现要点：
         * 1. 环数取 7 圈 —— 太密会糊成实心块，太少又没有层次；
         * 2. 半径从 0.16R 递增到 0.95R，等间距，保证节奏均匀；
         * 3. 透明度由内向外**线性递减**（0.55 → 0.04），
         *    内圈清晰、外圈几乎融进背景；
         * 4. 线宽同步由 1.6dp 收到 0.6dp，外圈更细，进一步弱化存在感。
         */
        val ringCount = 7
        for (i in 0 until ringCount) {
            val f = i / (ringCount - 1).toFloat()          // 0 = 最内圈, 1 = 最外圈
            val radius = maxR * (0.16f + 0.79f * f)
            val alpha = 0.55f - 0.51f * f
            val strokeW = (1.6f - 1.0f * f).dp.toPx()

            /*
             * ## 双描边保证"任何背景上都看得见"
             *
             * 只按主题黑白切换还不够：浅色主题下如果用户正看着
             * 深色卡片、或深色主题下看着浅色图片，主色仍会消失。
             *
             * 所以每一圈都画两遍：
             * 1. 先用**对比色**画一条略粗的描边（透明度很低）；
             * 2. 再用**主色**压上去。
             *
             * 结果是无论底色是黑是白是灰，总有一层能勾出轮廓 ——
             * 类似文字描边（stroke/outline）的思路。
             * 对比色透明度压到主色的 1/3 左右，只做兜底，不抢主色。
             */
            drawCircle(
                color = counterColor.copy(alpha = alpha * 0.34f),
                radius = radius,
                center = Offset(cx, cy),
                style = Stroke(width = strokeW + 1.1.dp.toPx()),
            )
            drawCircle(
                color = mainColor.copy(alpha = alpha),
                radius = radius,
                center = Offset(cx, cy),
                style = Stroke(width = strokeW),
            )
        }
        /*
         * 中心一个很小的实心点：精确指向长按的那个字。
         *
         * 先垫一圈对比色（稍大、很淡），再压主色点 ——
         * 这样无论落在什么背景上，中心点都有清晰的边界。
         */
        drawCircle(
            color = counterColor.copy(alpha = 0.22f),
            radius = maxR * 0.075f,
            center = Offset(cx, cy),
        )
        drawCircle(
            color = mainColor.copy(alpha = 0.60f),
            radius = maxR * 0.05f,
            center = Offset(cx, cy),
        )
    }
}

/**
 * 标记直径。
 *
 * 比一个词块略大即可：词块高约 37dp，取 76dp
 * 能盖过单个文本框又不至于糊满屏幕（132dp 那版明显过大）。
 */
private val MARKER_SIZE = 76.dp
