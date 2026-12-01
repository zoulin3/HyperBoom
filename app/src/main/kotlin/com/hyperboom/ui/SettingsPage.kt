package com.hyperboom.ui

import android.widget.Toast
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.hyperboom.core.LogExporter
import com.hyperboom.core.LogLevelMode
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.NavigationBarDefaults
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.ChevronForward
import top.yukonga.miuix.kmp.icon.extended.Info
import top.yukonga.miuix.kmp.icon.extended.Refresh
import top.yukonga.miuix.kmp.icon.extended.Report
import top.yukonga.miuix.kmp.icon.extended.Reset
import top.yukonga.miuix.kmp.icon.extended.Settings
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Same size and foreground as the navigation icons; no muted/gray tint. */
val SETTINGS_ICON_SIZE = NavigationBarDefaults.IconSize

@Composable
fun SettingsPage(
    settings: AppSettings,
    title: String,
    listState: LazyListState,
    topSpace: Dp,
    bottomSpace: Dp,
    onOpen: (Route) -> Unit,
) {
    val context = LocalContext.current
    val logMode = LogLevelMode.of(settings.logLevel)
    PageColumn(title = title, listState = listState, topSpace = topSpace, bottomSpace = bottomSpace) {
        item { SmallTitle(text = "外观") }
        item {
            Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                ArrowComponent(
                    icon = MiuixIcons.Demibold.Settings,
                    title = "主题设置",
                    summary = "深浅色与界面效果",
                    onClick = { onOpen(Route.Appearance) },
                )
            }
        }
        item { SmallTitle(text = "取词记录") }
        item {
            Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                ArrowComponent(
                    icon = MiuixIcons.Demibold.Reset,
                    title = "取词历史与收藏",
                    summary = "本地私有保存、搜索与管理",
                    onClick = { onOpen(Route.CaptureHistory) },
                )
            }
        }
        item { SmallTitle(text = "实验性") }
        item {
            Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                ArrowComponent(
                    icon = MiuixIcons.Demibold.Settings,
                    title = "实验性功能",
                    summary = if (settings.holdRegionEnabled) "区域规避已开启" else "区域规避等未稳定能力",
                    onClick = { onOpen(Route.Experimental) },
                )
            }
        }
        item { SmallTitle(text = "日志") }
        item {
            Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                SwitchComponent(
                    icon = MiuixIcons.Demibold.Report,
                    title = "日志输出",
                    summary = if (logMode == LogLevelMode.OFF) "已关闭" else logMode.label,
                    checked = logMode != LogLevelMode.OFF,
                    onCheckedChange = { on ->
                        settings.persistLogLevel(if (on) LogLevelMode.FULL.id else LogLevelMode.OFF.id)
                    },
                )
                if (logMode != LogLevelMode.OFF) {
                    ArrowComponent(
                        icon = MiuixIcons.Demibold.Info,
                        title = "日志级别",
                        summary = if (logMode == LogLevelMode.FULL) "完整日志" else "仅报错",
                        onClick = {
                            settings.persistLogLevel(if (logMode == LogLevelMode.FULL) LogLevelMode.ERROR_ONLY.id else LogLevelMode.FULL.id)
                        },
                    )
                    ArrowComponent(
                        icon = MiuixIcons.Demibold.Reset,
                        title = "保存为 TXT",
                        summary = "保存当前日志",
                        onClick = {
                            val file = LogExporter.build(context, logMode)
                            Toast.makeText(context, if (file != null) "已保存：${file.name}" else "保存失败", Toast.LENGTH_LONG).show()
                        },
                    )
                    ArrowComponent(
                        icon = MiuixIcons.Demibold.Refresh,
                        title = "分享日志",
                        summary = "分享当前记录",
                        onClick = {
                            if (!LogExporter.shareAsText(context, logMode)) Toast.makeText(context, "分享失败", Toast.LENGTH_SHORT).show()
                        },
                    )
                }
                // Always available, including when logging is currently switched off.
                ClearLogsPreference()
            }
        }
        item { SmallTitle(text = "权限引导") }
        item {
            Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                ArrowComponent(
                    icon = MiuixIcons.Demibold.Info,
                    title = "重新引导",
                    summary = "下次打开时检查权限",
                    onClick = {
                        settings.persistGuideDismissed(false)
                        com.hyperboom.core.HookMark.reset()
                        Toast.makeText(context, "下次打开时显示引导", Toast.LENGTH_SHORT).show()
                    },
                )
            }
        }
        item { SmallTitle(text = "关于") }
        item {
            Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                ArrowComponent(
                    icon = MiuixIcons.Demibold.Info,
                    title = "关于 HyperBoom",
                    summary = "版本与开源许可",
                    onClick = { onOpen(Route.About) },
                )
            }
        }
    }
}

@Composable
fun ArrowComponent(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    summary: String,
    onClick: () -> Unit,
) {
    BasicComponent(
        title = title,
        summary = summary,
        onClick = onClick,
        startAction = { SettingIcon(icon) },
        endActions = {
            Icon(imageVector = MiuixIcons.Demibold.ChevronForward, contentDescription = null,
                tint = MiuixTheme.colorScheme.onSurface, modifier = Modifier.size(SETTINGS_ICON_SIZE))
        },
    )
}

@Composable
fun SwitchComponent(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    summary: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    SwitchPreference(title = title, summary = summary, checked = checked, onCheckedChange = onCheckedChange,
        startAction = { SettingIcon(icon) })
}

@Composable
fun SettingIcon(icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Icon(imageVector = icon, contentDescription = null, tint = MiuixTheme.colorScheme.onSurface,
        modifier = Modifier.padding(end = 14.dp).size(SETTINGS_ICON_SIZE))
}
