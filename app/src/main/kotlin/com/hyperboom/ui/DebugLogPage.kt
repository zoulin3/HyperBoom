package com.hyperboom.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hyperboom.R
import com.hyperboom.core.DebugTrace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBarDefaults
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 过滤分类：与 [DebugTrace] 的 category 对应。 */
private val DEBUG_FILTERS = listOf(
    "ALL" to "全部",
    "A11Y" to "事件",
    "SELECT" to "选词/handles",
    "WINDOW" to "窗口",
    "POPUP" to "弹窗",
    "SCREEN" to "屏幕",
    "TOUCH" to "触摸",
    "CAPTURE" to "取词",
    "Boom" to "运行日志",
)

/**
 * 调试模式 → 调试日志。
 *
 * 目标：**开着调试模式复现一次，这里的日志就能回答"当时屏幕什么样、有没有选区、
 * 系统 handles 出没出、弹窗是什么、触摸到没到"**，不用再靠猜。
 *
 * 两条数据源：
 * - 内存（最近 6000 条）：自动刷新，看即时现场；
 * - 落盘文件（按天，保留 3 天）：点「完整文件」读取，翻更早的记录。
 */
@Composable
fun DebugLogPage(settings: AppSettings, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val topSpace = statusTop + TopAppBarDefaults.SmallTopAppBarCenterHeight +
        TopAppBarDefaults.SubtitleBottomPadding

    var filter by remember { mutableStateOf("ALL") }
    var autoRefresh by remember { mutableStateOf(true) }
    var lines by remember { mutableStateOf<List<String>>(emptyList()) }
    var stats by remember { mutableStateOf(DebugTrace.statistics()) }
    var tick by remember { mutableIntStateOf(0) }
    var fullLines by remember { mutableStateOf<List<String>?>(null) }
    var busy by remember { mutableStateOf(false) }

    /*
     * 预览文本控件的引用。
     *
     * 用 AndroidView 包一个真正的 android.widget.TextView，而不是 Compose 的
     * SelectionContainer —— 后者的手柄与工具栏是 Compose 自己画的，
     * 拿不到系统 ActionMode，也就测不到我们要验证的那条链路。
     */
    val previewRef = remember { mutableStateOf<android.widget.TextView?>(null) }
    val previewColor = MiuixTheme.colorScheme.onSurface.toArgb()

    /** 全选：把选区设成整段，触发系统 ActionMode 与两端手柄。 */
    fun previewSelectAll() {
        val tv = previewRef.value ?: return
        runCatching {
            if (tv.text !is android.text.Spannable) {
                tv.setText(tv.text, android.widget.TextView.BufferType.SPANNABLE)
            }
            val sp = tv.text as? android.text.Spannable ?: return@runCatching
            tv.requestFocus()
            android.text.Selection.setSelection(sp, 0, sp.length)
            DebugTrace.event("SELECT", "preview select-all 0..${sp.length}")
            tick++
        }
    }

    /** 复制当前选区。没有选区时只记一条日志，不做静默失败。 */
    fun previewCopy() {
        val tv = previewRef.value ?: return
        runCatching {
            val st = tv.selectionStart
            val en = tv.selectionEnd
            if (st < 0 || en <= st) {
                DebugTrace.event("SELECT", "preview copy: no selection")
                tick++
                return@runCatching
            }
            val sub = tv.text.subSequence(st, en).toString()
            val cm = context.getSystemService(android.content.ClipboardManager::class.java)
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("hyperboom-preview", sub))
            DebugTrace.event("SELECT", "preview copy $st..$en len=${sub.length}")
            tick++
        }
    }

    /** 清除选区，便于反复测试"选区出现→消失"的完整过程。 */
    fun previewClearSelection() {
        val tv = previewRef.value ?: return
        runCatching {
            val sp = tv.text as? android.text.Spannable
            if (sp != null) android.text.Selection.removeSelection(sp)
            DebugTrace.event("SELECT", "preview clear selection")
            tick++
        }
    }

    suspend fun refresh() {
        lines = withContext(Dispatchers.IO) { DebugTrace.snapshot(1200).asReversed() }
        stats = withContext(Dispatchers.IO) { DebugTrace.statistics() }
    }

    LaunchedEffect(tick, autoRefresh) {
        while (autoRefresh) {
            refresh()
            delay(1200)
        }
    }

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
            item(key = "debug-head") {
                Card(modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                    SwitchPreference(
                        title = "调试模式",
                        summary = "记录取词与界面事件，排查问题时开启",
                        checked = settings.debugMode,
                        onCheckedChange = { settings.persistDebugMode(it) },
                    )
                }
            }

            item(key = "debug-stats") {
                Card(modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                    Text(
                        text = stats,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            }

            item(key = "debug-actions") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { scope.launch { refresh(); tick++ } },
                        modifier = Modifier.weight(1f),
                    ) { Text("刷新") }
                    Button(
                        onClick = {
                            if (!busy) {
                                busy = true
                                scope.launch {
                                    val text = withContext(Dispatchers.IO) { buildString {
                                appendLine("前台：" + (com.hyperboom.core.ForegroundApp.current(true) ?: "?"))
                                appendLine("root：" + com.hyperboom.core.RootShell.isAvailable())
                                appendLine("指针：root 节点取词")
                            } }
                                    DebugTrace.append("SNAPSHOT", text)
                                    busy = false
                                    tick++
                                }
                            }
                        },
                        modifier = Modifier.weight(1f),
                        enabled = !busy,
                    ) { Text(if (busy) "抓取中…" else "抓当前状态") }
                }
            }

            item(key = "debug-actions2") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = {
                            scope.launch {
                                val text = withContext(Dispatchers.IO) {
                                    DebugTrace.readFileTail()
                                }
                                fullLines = text.split('\n').takeLast(6000)
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("完整文件") }
                    Button(
                        onClick = {
                            runCatching {
                                val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                                cm?.setPrimaryClip(
                                    android.content.ClipData.newPlainText(
                                        "hyperboom-debug",
                                        (fullLines ?: lines).joinToString("\n"),
                                    ),
                                )
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("复制") }
                    Button(
                        onClick = {
                            val text = (fullLines ?: lines).joinToString("\n")
                            runCatching {
                                val intent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, text)
                                }
                                context.startActivity(
                                    Intent.createChooser(intent, "分享调试日志")
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("分享") }
                }
            }

            item(key = "debug-actions3") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { autoRefresh = !autoRefresh },
                        modifier = Modifier.weight(1f),
                    ) { Text(if (autoRefresh) "暂停自动刷新" else "开始自动刷新") }
                    Button(
                        onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) { DebugTrace.clear() }
                                fullLines = null
                                refresh()
                                tick++
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("清空调试日志") }
                    if (fullLines != null) {
                        Button(
                            onClick = { fullLines = null },
                            modifier = Modifier.weight(1f),
                        ) { Text("返回实时") }
                    }
                }
            }

            /* ============ 预览测试文本 ============ */
            item(key = "debug-preview-title") { SmallTitle(text = "预览测试文本") }

            item(key = "debug-preview-text") {
                Card(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                    PreviewSelectableText(previewRef = previewRef, color = previewColor)
                }
            }

            item(key = "debug-preview-actions") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(onClick = { previewSelectAll() }, modifier = Modifier.weight(1f)) {
                        Text("全选")
                    }
                    Button(onClick = { previewCopy() }, modifier = Modifier.weight(1f)) {
                        Text("复制选区")
                    }
                    Button(onClick = { previewClearSelection() }, modifier = Modifier.weight(1f)) {
                        Text("清除选区")
                    }
                }
            }

            item(key = "debug-preview-note") {
                Text(
                    text = "长按上面这段文字，系统原生的选择手柄与浮动工具栏会直接出现。" +
                        "选区变化会记进下方日志（把分类切到「选词/handles」看）。" +
                        "这段文本是固定样本，不可编辑、不保存。",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = MiuixTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(bottom = 10.dp),
                )
            }

            item(key = "debug-filter-title") { SmallTitle(text = "分类") }
            item(key = "debug-filter") {
                LazyColumn(modifier = Modifier.fillMaxWidth().height(46.dp)) {
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            DEBUG_FILTERS.forEach { (key, label) ->
                                val selected = filter == key
                                Text(
                                    text = label,
                                    fontSize = 12.sp,
                                    color = if (selected) MiuixTheme.colorScheme.onPrimary else MiuixTheme.colorScheme.onSurface,
                                    modifier = Modifier
                                        .background(
                                            if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.surfaceVariant,
                                            RoundedCornerShape(14.dp),
                                        )
                                        .clickable { filter = key }
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }
                }
            }

            item(key = "debug-note") {
                Text(
                    text = if (fullLines != null) {
                        "完整文件（落盘，最近 $MAX_FULL_LINES 行）"
                    } else {
                        "实时内存日志（最新在上，每 1.2 秒刷新）"
                    },
                    fontSize = 11.sp,
                    color = MiuixTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(top = 10.dp, bottom = 6.dp),
                )
            }

            val source = fullLines ?: lines
            val visible = if (fullLines != null) {
                source
            } else {
                source.filter { line -> filter == "ALL" || line.contains(" $filter:") }
            }
            if (visible.isEmpty()) {
                item(key = "debug-empty") {
                    Text(
                        text = if (!settings.debugMode) {
                            "调试模式未开启。打开上方开关后复现一次操作，这里就会出现完整日志。"
                        } else {
                            "还没有日志。操作一下目标应用（长按选词、弹窗、切前台）即可。"
                        },
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            } else {
                itemsIndexed(visible) { index, line ->
                    Text(
                        text = line,
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                        modifier = Modifier.padding(vertical = 1.dp, horizontal = 2.dp),
                    )
                }
            }
        }

        SmallTopAppBar(
            title = "调试日志",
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
}

private const val MAX_FULL_LINES = 6000

/**
 * 系统原生可选文本预览。
 *
 * ## 为什么不用 Compose 的 SelectionContainer
 * Compose 的选择手柄和浮动工具栏是**自绘**的，不经过系统的
 * `Editor` / `SelectionActionModeHelper`。也就是说，用它测出来的是
 * Compose 自己那套 UI，而不是我们要验证的系统 Selection handles ——
 * 结论会失真。
 *
 * `android.widget.TextView` + `setTextIsSelectable(true)` 走的是系统原生路径：
 * 长按触发 ActionMode、出现两端 22dp 圆形手柄和浮动工具栏，
 * 与真实 App 里的行为完全一致，才能当基准样本。
 */
@Composable
private fun PreviewSelectableText(
    previewRef: androidx.compose.runtime.MutableState<android.widget.TextView?>,
    color: Int,
) {
    AndroidView(
        modifier = Modifier.fillMaxWidth().height(260.dp),
        factory = { ctx ->
            android.widget.TextView(ctx).apply {
                setTextIsSelectable(true)
                setPadding(26, 20, 26, 20)
                textSize = 13.5f
                setLineSpacing(5f, 1f)
                setTextColor(color)
                setText(PREVIEW_SAMPLE_TEXT)
                previewRef.value = this
                setOnLongClickListener { v ->
                    val tv = v as android.widget.TextView
                    DebugTrace.event(
                        "SELECT",
                        "preview long-press sel=${tv.selectionStart}..${tv.selectionEnd} len=${tv.text.length}",
                    )
                    false
                }
            }
        },
    )
}

/**
 * 预览测试文本（固定样本，不可编辑、不保存）。
 *
 * 刻意做得长、且中英混排：
 * 1. 文本长到需要滚动，才能测到"选区跨屏"时的手柄定位；
 * 2. 中英混排会同时暴露两种分词差异 —— 英文按单词选、中文按字选，
 *    两者的 ActionMode 菜单项也可能不同；
 * 3. 夹带数字、百分号、中英标点，覆盖边界分词。
 */
private val PREVIEW_SAMPLE_TEXT = buildString {
    append("这是一段用于测试系统文本选择手柄的预览文本，请长按任意位置开始选择。\n\n")
    append("HyperBoom 的诊断需要确认系统自带的 Selection handles 是否正常工作：")
    append("长按之后应当出现蓝色高亮、左右各一个可拖动的圆形手柄（约 22dp），")
    append("以及上方浮动的工具栏（复制 / 全选 / 搜索 / 分享 等）。\n\n")
    append("The quick brown fox jumps over the lazy dog. Pack my box with five ")
    append("dozen liquor jugs. How vexingly quick daft zebras jump! Sphinx of black ")
    append("quartz, judge my vow. 0123456789 还有数字 2024-10-23、百分号 100%、")
    append("以及英文标点 (parentheses), [brackets], {braces}, \"quotes\" and ")
    append("'apostrophes' 混在一起。\n\n")
    append("中文分词测试：中华人民共和国、人工智能、自然语言处理、计算语言学；")
    append("英文分词测试：internationalization, antidisestablishmentarianism, ")
    append("pseudopseudohypoparathyroidism, supercalifragilisticexpialidocious。\n\n")
    append("如果这段文字能被正常选中并复制，说明系统选择器链路是通的；")
    append("若调试日志里没有对应的选区记录，说明问题在我们的探测侧，")
    append("而不是目标应用本身。测完可以清除选区，再反复试几次，")
    append("观察选区从出现到消失的完整过程。")
}
