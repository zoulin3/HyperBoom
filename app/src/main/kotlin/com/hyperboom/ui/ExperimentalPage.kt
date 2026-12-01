package com.hyperboom.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hyperboom.core.AppBlacklist
import com.hyperboom.service.BoomRunService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Reset
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 实验性功能页：区域规避。
 *
 * ## 交互
 *
 * - 右下角「+」→ 选应用 → 进编辑页调这块区域的大小；
 * - 已配的应用点一下也能进编辑页；
 * - 编辑页保存后回到这里，列表直接就是新的（共用同一个 [AppSettings] 实例）。
 */
@Composable
fun ExperimentalPage(
    settings: AppSettings,
    onBack: () -> Unit,
    onOpen: (Route) -> Unit,
) {
    val context = LocalContext.current
    val rules = settings.holdRegionRules

    /* 应用名只用来显示；缓存命中就直接用，未命中才去 IO 线程枚举一次。 */
    var appList by remember {
        mutableStateOf(
            runCatching { AppBlacklist.peekCachedApps(context) }.getOrNull().orEmpty(),
        )
    }
    LaunchedEffect(Unit) {
        if (appList.isEmpty()) {
            val blacklist = AppBlacklist(context)
            appList = withContext(Dispatchers.IO) { blacklist.loadApps(includeSystem = true) }
        }
    }
    val labels = remember(appList) {
        appList.associate { it.packageName to it.label }
    }

    var picking by remember { mutableStateOf(false) }

    val topSpace = rememberStatusBarHeight() + TOPBAR_HEIGHT
    val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val listState = rememberLazyListState()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MiuixTheme.colorScheme.surface),
    ) {
        PageColumn(
            title = "实验性功能",
            listState = listState,
            topSpace = topSpace,
            bottomSpace = bottomInset + 96.dp,
        ) {
            item { SmallTitle(text = "区域规避") }
            item {
                Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    SwitchPreference(
                        title = "启用区域规避",
                        summary = "按住这块区域时不识别",
                        checked = settings.holdRegionEnabled,
                        onCheckedChange = {
                            settings.persistHoldRegionEnabled(it)
                            BoomRunService.refresh(context)
                        },
                    )
                }
            }

            item { SmallTitle(text = "已添加") }
            item {
                Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    if (rules.isEmpty()) {
                        Text(
                            text = "还没有。点右下角 + 选一个应用。",
                            fontSize = 13.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                    for (rule in rules) {
                        ArrowComponent(
                            icon = MiuixIcons.Demibold.Reset,
                            title = labels[rule.packageName] ?: rule.packageName,
                            summary = rangeText(rule),
                            onClick = { onOpen(Route.HoldRegionEdit(rule.packageName)) },
                        )
                    }
                }
            }
        }

        /* 右下角「+」 */
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 20.dp, bottom = bottomInset + 24.dp)
                .size(56.dp)
                .shadow(8.dp, CircleShape)
                .background(MiuixTheme.colorScheme.primary, CircleShape)
                .clickable { picking = true },
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                text = "+",
                style = TextStyle(
                    color = Color.White,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Light,
                ),
            )
        }

        if (picking) {
            AppPickerSheet(
                apps = appList,
                onPick = { packageName ->
                    picking = false
                    onOpen(Route.HoldRegionEdit(packageName))
                },
                onDismiss = { picking = false },
                bottomInset = bottomInset,
            )
        }
    }
}

/** 规则转成一句范围说明。 */
private fun rangeText(rule: com.hyperboom.core.HoldRegionGuard.Rule): String {
    val w = ((rule.right - rule.left) * 100).toInt()
    val h = ((rule.bottom - rule.top) * 100).toInt()
    return "宽 $w% · 高 $h%"
}

/** 选应用：底部浮层 + 搜索。 */
@Composable
private fun AppPickerSheet(
    apps: List<AppBlacklist.AppEntry>,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
    bottomInset: androidx.compose.ui.unit.Dp,
) {
    var query by remember { mutableStateOf("") }
    val matched = remember(apps, query) {
        val q = query.trim()
        val base = if (q.isBlank()) {
            apps
        } else {
            apps.filter {
                it.label.contains(q, ignoreCase = true) ||
                    it.packageName.contains(q, ignoreCase = true)
            }
        }
        base.sortedBy { it.label }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        /* 遮罩：点空白收起 */
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.35f))
                .clickable { onDismiss() },
        )
        Card(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .fillMaxHeight(0.72f)
                .padding(horizontal = 8.dp, vertical = bottomInset),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Text(
                    text = "选择应用",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 8.dp),
                )
                TextField(
                    value = query,
                    onValueChange = { query = it },
                    label = "搜索应用",
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                )
                Spacer(Modifier.height(6.dp))
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 12.dp),
                ) {
                    if (matched.isEmpty()) {
                        item(key = "__hint__") {
                            Text(
                                text = if (apps.isEmpty()) "正在加载应用…" else "没有匹配的应用",
                                fontSize = 13.sp,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                modifier = Modifier.padding(16.dp),
                            )
                        }
                    }
                    items(items = matched, key = { it.packageName }) { app ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onPick(app.packageName) }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = app.label, fontSize = 15.sp)
                                Text(
                                    text = app.packageName,
                                    fontSize = 11.sp,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
