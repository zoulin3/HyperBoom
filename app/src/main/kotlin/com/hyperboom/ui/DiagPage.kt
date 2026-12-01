package com.hyperboom.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hyperboom.R
import com.hyperboom.core.BoomLog
import com.hyperboom.core.CrashStore
import com.hyperboom.core.DebugTrace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Report
import top.yukonga.miuix.kmp.icon.extended.Info
import top.yukonga.miuix.kmp.icon.extended.Reset
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.SwitchPreference

/**
 * 诊断内容：**不再是一级页**，作为设置页里的一个分组嵌入。
 *
 * 底栏从 5 个 tab 收成 4 个（状态 / 炸开 / 功能 / 设置）之后，诊断相关的
 * 东西（问题报告、崩溃记录、运行日志、调试模式）全部挪到设置页。
 *
 * ## 为什么自己用 Column 排，而不是发 LazyListScope
 *
 * 它是被放进设置页 LazyColumn 的**单个 item** 里的。写成 LazyListScope
 * 扩展就得拆成十几个 item，状态（debugStats / tick）要提升到调用方；
 * 而这块内容总高有限、内部不需要懒加载，一个 Column 更简单也更省重组。
 *
 * 四个入口而不是直接铺一屏日志：
 * - 问题报告（最常用，一键复制 / 分享）；
 * - 崩溃记录（完整堆栈）；
 * - 运行日志（最近 400 条，按天落盘）；
 * - **调试模式**（默认关）：打开后把事件、屏幕状态、选词、弹窗、
 *   系统 Selection handles 证据、触摸原始值、取词链路全部记进调试日志。
 */
@Composable
fun DiagnosticSection(
    settings: AppSettings,
    onOpen: (Route) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val crashCount = remember { CrashStore.entries().size }
    val logCount = remember { BoomLog.snapshot().size }
    var debugStats by remember { mutableStateOf(DebugTrace.statistics()) }
    var tick by remember { mutableIntStateOf(0) }
    var snapshotting by remember { mutableStateOf(false) }

    LaunchedEffect(settings.debugMode, tick) {
        while (true) {
            debugStats = withContext(Dispatchers.IO) { DebugTrace.statistics() }
            delay(1500)
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        SmallTitle(text = stringResource(R.string.section_bugreport))
        Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
            ArrowComponent(
                icon = MiuixIcons.Demibold.Report,
                title = stringResource(R.string.bug_report_entry),
                summary = stringResource(R.string.bug_report_summary),
                onClick = { onOpen(Route.BugReport) },
            )
        }

        SmallTitle(text = stringResource(R.string.section_logs))
        Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
            ArrowComponent(
                icon = MiuixIcons.Demibold.Info,
                title = stringResource(R.string.crash_list_entry),
                summary = if (crashCount == 0) "无崩溃记录" else "$crashCount 条记录",
                onClick = { onOpen(Route.CrashList) },
            )
            ArrowComponent(
                icon = MiuixIcons.Demibold.Reset,
                title = stringResource(R.string.log_view_entry),
                summary = "内存中 $logCount 条 · 同时按天落盘",
                onClick = { onOpen(Route.LogView) },
            )
        }

    }
}
