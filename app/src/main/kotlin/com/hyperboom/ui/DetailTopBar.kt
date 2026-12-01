package com.hyperboom.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun DetailTopBar(
    title: String,
    onBack: () -> Unit,
    titleAlpha: Float = 1f,
    modifier: Modifier = Modifier,
    backgroundColor: Color = MiuixTheme.colorScheme.surface,
    foregroundColor: Color = MiuixTheme.colorScheme.onBackground,
    showRestart: Boolean = true,
) {
    /*
     * 与首页顶栏保持同一套逻辑：
     * - 高度 = 状态栏 + [TOPBAR_HEIGHT]，整块不透明，内容滚上去被它挡住；
     * - 标题 alpha 由列表滚动进度驱动，大标题滚走后它才淡入 ——
     *   这样屏幕上永远只有**一个**标题，不会像之前那样两个一起显示。
     */
    val statusTop = rememberStatusBarHeight()
    androidx.compose.foundation.layout.Column(
        modifier = modifier
            .fillMaxWidth()
            .background(backgroundColor),
    ) {
        androidx.compose.foundation.layout.Spacer(
            Modifier
                .fillMaxWidth()
                .height(statusTop),
        )
        androidx.compose.foundation.layout.Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(TOPBAR_HEIGHT)
                .padding(start = 4.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = MiuixIcons.Back,
                    contentDescription = "返回",
                    tint = foregroundColor,
                )
            }
            /*
             * 标题与一级页一致：**居中**，重启入口贴右侧且常驻。
             * 用 Box 居中而不是 Row 里的 weight，避免被右侧按钮带偏。
             */
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                top.yukonga.miuix.kmp.basic.Text(
                    text = title,
                    fontSize = 20.sp,
                    lineHeight = 24.sp,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                    color = foregroundColor.copy(alpha = titleAlpha),
                )
            }
            if (showRestart) RestartMenu(
                context = LocalContext.current,
                scope = androidx.compose.runtime.rememberCoroutineScope(),
            )
        }
    }
}

