package com.hyperboom.ui.overlay

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * 浮层内的轻量提示条（替代系统 Toast）。
 *
 * ## 为什么必须自绘
 *
 * 本应用是**前台服务 + 悬浮窗**形态。HyperOS 会拦截来自后台/服务上下文的
 * `Toast.show()`：调用不报错、系统也不记录明显异常，用户就是看不到 ——
 * 「复制成功但一点反馈都没有」正是这个原因。
 *
 * 提示画在我们自己的浮层窗口里，不受任何后台限制，位置也稳定。
 *
 * ## 行为
 *
 * - [OverlayToast.at] 是触发时刻。每次触发都会变，所以连续点两次复制
 *   也会各弹一次（用布尔量就做不到，第二次不会重播）。
 * - 显示 [SHOW_MS] 后自动消失；淡入淡出各 [FADE_MS]，不抢焦点、不吃触摸
 *   （整个提示只有一个 Box，没有 pointerInput）。
 * - 位置：屏幕下方居中偏上一点（避开底部工具栏和手势条）。
 */
@Composable
internal fun OverlayToastBar(
    toast: OverlayToast?,
    onDismiss: () -> Unit,
) {
    var shown by remember { mutableStateOf<OverlayToast?>(null) }

    /* 每次触发时刻变化 → 重新显示并重新计时。 */
    LaunchedEffect(toast?.at) {
        if (toast == null) {
            shown = null
            return@LaunchedEffect
        }
        shown = toast
        delay(SHOW_MS)
        shown = null
        onDismiss()
    }

    val visible = shown != null
    val alpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(FADE_MS),
        label = "overlay-toast-alpha",
    )

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(FADE_MS)),
        exit = fadeOut(tween(FADE_MS)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = BOTTOM_MARGIN_DP.dp),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Box(
                modifier = Modifier
                    .padding(horizontal = 24.dp)
                    .widthIn(max = 320.dp)
                    .graphicsLayer { this.alpha = alpha }
                    .clip(RoundedCornerShape(20.dp))
                    /*
                     * 底色用固定深色 + 高不透明度，不跟主题走：
                     * 提示经常压在**下面应用的内容**上（此时浮层是透明的），
                     * 浅色模式用白底会在白页面上彻底消失。
                     */
                    .background(Color(0xE6262A31))
                    .padding(horizontal = 18.dp, vertical = 10.dp),
            ) {
                BasicText(
                    text = shown?.message.orEmpty(),
                    style = TextStyle(
                        color = Color(0xFFF5F7FA),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    maxLines = 2,
                )
            }
        }
    }
}

/** 提示停留时长（毫秒）。 */
private const val SHOW_MS = 1_200L

/** 淡入淡出时长（毫秒）。 */
private const val FADE_MS = 160

/** 距底部的距离：避开工具栏与系统手势条。 */
private const val BOTTOM_MARGIN_DP = 120
