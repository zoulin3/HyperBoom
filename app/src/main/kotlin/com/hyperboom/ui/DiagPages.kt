package com.hyperboom.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hyperboom.R
import com.hyperboom.core.BoomLog
import com.hyperboom.core.CrashStore
import com.hyperboom.diag.BugReportBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBarDefaults
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 问题报告页：一键生成 + 复制 + 分享。
 *
 * 报告内容是纯文本，设计成"直接粘给开发者就能定位"：
 * 环境 / 能力 / 设置 / 现场 / 崩溃 / 日志，六段齐全。
 * 默认不含任何用户内容（不采集被炸的文字本身，只记录长度与来源）。
 */
@Composable
fun BugReportPage(settings: AppSettings, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var report by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val topSpace = statusTop + TopAppBarDefaults.SmallTopAppBarCenterHeight +
        TopAppBarDefaults.SubtitleBottomPadding

    Box(modifier = Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface)) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = topSpace + 8.dp,
                bottom = navBottom + 24.dp,
                start = 12.dp,
                end = 12.dp,
            ),
        ) {
            item {
                Card(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                    Text(
                        text = "报告包含：机型与系统、root/悬浮窗/通知状态、" +
                            "全部设置、最近一次触发、崩溃堆栈（最多 3 条）、最近 150 行运行日志。" +
                            "不包含任何被炸开的文字内容。",
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }

            item {
                Row(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                    Button(
                        onClick = {
                            if (busy) return@Button
                            busy = true
                            scope.launch {
                                val text = withContext(Dispatchers.Default) {
                                    BugReportBuilder.build(context, includeLog = true)
                                }
                                report = text
                                BugReportBuilder.saveToFile(context, text)
                                busy = false
                                BoomLog.i("UI", "bug report generated ${text.length} chars")
                            }
                        },
                        modifier = Modifier.weight(1f),
                        enabled = !busy,
                    ) {
                        Text(text = if (busy) "生成中…" else stringResource(R.string.bug_report_entry))
                    }
                    Spacer(Modifier.width(10.dp))
                    Button(
                        onClick = {
                            val text = report ?: return@Button
                            runCatching {
                                val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                                cm?.setPrimaryClip(android.content.ClipData.newPlainText("boom-report", text))
                            }
                        },
                        enabled = report != null,
                    ) {
                        Text(text = stringResource(R.string.copy_report))
                    }
                }
            }

            item {
                Row(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                    Button(
                        onClick = {
                            val text = report ?: return@Button
                            runCatching {
                                val intent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, text)
                                }
                                context.startActivity(
                                    Intent.createChooser(intent, "分享问题报告")
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }
                        },
                        modifier = Modifier.weight(1f),
                        enabled = report != null,
                    ) {
                        Text(text = stringResource(R.string.share_report))
                    }
                }
            }

            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    val text = report
                    if (text == null) {
                        Text(
                            text = stringResource(R.string.empty),
                            fontSize = 13.sp,
                            modifier = Modifier.padding(16.dp),
                        )
                    } else {
                        SelectionContainer {
                            Text(
                                text = text,
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }
                }
            }
        }

        TopBarWithBack(title = "问题报告", onBack = onBack)
    }
}

/** 崩溃列表：每条可展开查看完整堆栈。 */
@Composable
fun CrashListPage(onBack: () -> Unit) {
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val topSpace = statusTop + TopAppBarDefaults.SmallTopAppBarCenterHeight +
        TopAppBarDefaults.SubtitleBottomPadding
    val entries = remember { CrashStore.entries() }

    Box(modifier = Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface)) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = topSpace + 8.dp,
                bottom = navBottom + 24.dp,
                start = 12.dp,
                end = 12.dp,
            ),
        ) {
            if (entries.isEmpty()) {
                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "没有崩溃记录。\n\n说明：这里只记录本应用的 Java/Kotlin 未捕获异常，" +
                                "系统级原生崩溃（tombstone）不在此列。",
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
            } else {
                items(entries.size) { index ->
                    val entry = entries[index]
                    Card(modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                        SelectionContainer {
                            Text(
                                text = entry,
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }
                }
            }
        }
        TopBarWithBack(title = "崩溃记录", onBack = onBack)
    }
}

/** 运行日志：最近若干条，可复制。 */
@Composable
fun LogViewPage(onBack: () -> Unit) {
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val topSpace = statusTop + TopAppBarDefaults.SmallTopAppBarCenterHeight +
        TopAppBarDefaults.SubtitleBottomPadding
    var lines by remember { mutableStateOf(BoomLog.snapshot().asReversed()) }

    Box(modifier = Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface)) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = topSpace + 8.dp,
                bottom = navBottom + 24.dp,
                start = 12.dp,
                end = 12.dp,
            ),
        ) {
            item {
                Card(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                    ClearLogsPreference(onCleared = { lines = BoomLog.snapshot().asReversed() })
                }
            }
            if (lines.isEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.empty),
                        fontSize = 13.sp,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            } else {
                items(lines.size) { index ->
                    Text(
                        text = lines[index],
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        modifier = Modifier.padding(vertical = 2.dp, horizontal = 4.dp),
                    )
                }
            }
        }
        TopBarWithBack(title = "运行日志", onBack = onBack)
    }
}

@Composable
private fun TopBarWithBack(title: String, onBack: () -> Unit) {
    SmallTopAppBar(
        title = title,
        color = MiuixTheme.colorScheme.surface,
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = MiuixIcons.Back,
                    contentDescription = stringResource(R.string.back),
                    tint = MiuixTheme.colorScheme.onBackground,
                )
            }
        },
    )
}
