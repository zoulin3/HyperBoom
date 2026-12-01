package com.hyperboom.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.hyperboom.core.SelectionPalette
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 外观（二级页）。
 *
 * ## 为什么单独拆出来
 *
 * 原来「液态玻璃 / 悬浮底栏 / 预测性返回」散在炸开设置页里，
 * 而「主题」在设置页首屏 —— 同一类东西隔了两个页面。
 * 现在全部收到设置 → 外观 这一个二级页。
 */
@Composable
fun AppearancePage(settings: AppSettings, onBack: () -> Unit) {
    val topSpace = rememberStatusBarHeight() + TOPBAR_HEIGHT
    val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val listState = rememberLazyListState()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MiuixTheme.colorScheme.surface),
    ) {
        PageColumn(
            title = "外观",
            listState = listState,
            topSpace = topSpace,
            bottomSpace = bottomInset + 8.dp,
        ) {
            item { SmallTitle(text = "大爆炸选中色") }
            item {
                Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    /*
                     * 真实渲染的预览：用的是词块自己那套 9-patch 和文字色，
                     * 不是手画色块（手画的形状和真机对不上，等于骗用户）。
                     */
                    SelectionColorPreview(
                        modifier = Modifier.padding(horizontal = 12.dp).padding(top = 12.dp),
                    )
                    SelectionPalette.entries.forEach { entry ->
                        BasicComponent(
                            title = entry.label,
                            summary = if (settings.selectionPalette == entry.id) "当前使用" else null,
                            onClick = { settings.persistSelectionPalette(entry.id) },
                            endActions = {
                                if (settings.selectionPalette == entry.id) {
                                    /*
                                     * 用色点表示「已选中」，不额外引入图标资源；
                                     * 尺寸与 BasicComponent 的行高对齐。
                                     */
                                    Box(
                                        modifier = Modifier
                                            .size(10.dp)
                                            .clip(CircleShape)
                                            .background(entry.color),
                                    )
                                }
                            },
                        )
                    }
                }
            }
            item { SmallTitle(text = "主题") }
            item {
                Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    /* 三态：跟随系统 / 浅色 / 深色，点一下切下一个。 */
                    BasicComponent(
                        title = "深浅色模式",
                        summary = when (settings.themeMode) {
                            1 -> "浅色"
                            2 -> "深色"
                            else -> "跟随系统"
                        },
                        onClick = { settings.persistTheme((settings.themeMode + 1) % 3) },
                    )
                    SwitchPreference(
                        title = "液态玻璃",
                        summary = "顶栏与底栏的模糊、折射效果",
                        checked = settings.glassEnabled,
                        onCheckedChange = { settings.persistGlass(it) },
                    )
                    SwitchPreference(
                        title = "悬浮底栏",
                        summary = "使用胶囊样式底栏",
                        checked = settings.floatingBar,
                        onCheckedChange = { settings.persistFloatingBar(it) },
                    )
                    SwitchPreference(
                        title = "预测性返回手势",
                        summary = "返回时页面跟随手势",
                        checked = settings.predictiveBack,
                        onCheckedChange = { settings.persistPredictiveBack(it) },
                    )
                }
            }
        }

        /*
         * 与关于页同一套：顶栏标题跟着滚动淡入，大标题滚走后才出现。
         * 恒为 1 的话二级页一进来就会有两个「外观」。
         */
        DetailTopBar(
            title = "外观",
            onBack = onBack,
            titleAlpha = rememberTopTitleAlpha(listState, LocalDensity.current),
            modifier = Modifier.align(Alignment.TopCenter),
        )
    }
}
