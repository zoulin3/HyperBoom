package com.hyperboom.ui.overlay

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hyperboom.toolbox.ActionResult
import com.hyperboom.toolbox.Extraction
import com.hyperboom.toolbox.ToolboxActions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 选中文本的动作面板。
 *
 * 列表**完全由内容决定**（见 [SmartActions.detect]）：选中地址才有地图，
 * 选中号码才有拨号，选中 JSON 才有美化。不会出现一堆点了没意义的按钮。
 *
 * 结果直接显示在面板顶部 —— 复制/计算/存文件这类没有界面跳转的动作，
 * 只有把系统真实返回（"已保存到 …，读回一致"）打出来，
 * 才看得出它到底成没成。
 */
@Composable
internal fun SmartActionSheet(
    selectedText: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val actions = remember(selectedText) { SmartActions.detect(selectedText) }
    var result by remember(selectedText) { mutableStateOf<String?>(null) }
    var okFlag by remember(selectedText) { mutableStateOf<Boolean?>(null) }
    var busy by remember(selectedText) { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x66000000))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 440.dp)
                .heightIn(max = 540.dp)
                .padding(horizontal = 20.dp)
                .clip(RoundedCornerShape(devicePanelCorner()))
                .background(PanelColors.surface)
                // 面板内部消费点击，避免误点到遮罩把面板关掉。
                .clickable(enabled = false) {}
                .padding(vertical = 14.dp),
        ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                BasicText(
                    text = "「${SmartActions.summary(selectedText)}」",
                    style = TextStyle(
                        color = PanelColors.primaryText,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                )
                BasicText(
                    text = "${selectedText.length} 字 · 识别到 ${actions.size} 个可用动作",
                    style = TextStyle(
                        color = PanelColors.primaryText.copy(alpha = 0.55f),
                        fontSize = 11.sp,
                    ),
                    modifier = Modifier.padding(top = 3.dp),
                )
            }

            result?.let { r ->
                BasicText(
                    text = r,
                    style = TextStyle(
                        color = when (okFlag) {
                            false -> Color(0xFFC62828)
                            else -> PanelColors.accent
                        },
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    ),
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp),
                )
                /*
                 * 「复制结果」。
                 *
                 * 提取链接/邮箱/电话的结果就在上面那一行 —— 没有这个按钮，
                 * 用户看到一串链接还得手动长按去选，等于白提取。
                 * 复制本身走 ToolboxActions.copy：它会读回比对，
                 * 所以这里显示的也是"真复制进去了"而不是"点了下按钮"。
                 */
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !busy) {
                            busy = true
                            scope.launch {
                                val c = withContext(Dispatchers.IO) {
                                    ToolboxActions.copy(context, r)
                                }
                                okFlag = c.ok
                                result = c.message
                                busy = false
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    BasicText(
                        text = if (busy) "处理中…" else "复制结果",
                        style = TextStyle(
                            color = PanelColors.accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                    )
                }
            }

            LazyColumn(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                items(actions, key = { it.label }) { action ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !busy) {
                                busy = true
                                scope.launch {
                                    val r = withContext(Dispatchers.IO) {
                                        runCatching { action.run(context) }.getOrElse {
                                            ActionResult(
                                                false,
                                                "异常：${it.javaClass.simpleName} ${it.message}",
                                            )
                                        }
                                    }
                                    okFlag = r.ok
                                    result = (if (r.ok) "✓ " else "✗ ") + r.message
                                    busy = false
                                }
                            }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            BasicText(
                                text = action.label,
                                style = TextStyle(color = PanelColors.primaryText, fontSize = 14.sp),
                            )
                            BasicText(
                                text = action.detail,
                                style = TextStyle(
                                    color = PanelColors.primaryText.copy(alpha = 0.5f),
                                    fontSize = 11.sp,
                                ),
                                modifier = Modifier.padding(top = 1.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}


/**
 * 提取结果面板（来自底栏那三个提取键）。
 *
 * ## 为什么必须有个面板，而不是弹一句 Toast
 * 提取的价值在**结果**：提到几个链接、具体是哪几个。
 * Toast 一闪而过，用户还得回去自己长按再选一遍，等于白提取。
 * 所以这里把条目逐行列出来，并直接给「复制结果」「保存为文本」两个出口。
 *
 * ## 结果是一次性算好的
 * 用 `remember(kind, text)` 在打开时算一次：面板开着的时候
 * 即使用户在背后改了选区，这里显示的仍是"我当时点的那段文字"的结果，
 * 不会边看边变。
 */
@Composable
internal fun ExtractResultSheet(
    kind: Int,
    text: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val result = remember(kind, text) { Extraction.run(kind, text) }
    val found = remember(kind, text) { Extraction.count(kind, text) }
    var note by remember(kind, text) { mutableStateOf<String?>(null) }
    var noteOk by remember(kind, text) { mutableStateOf<Boolean?>(null) }
    var busy by remember(kind, text) { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x66000000))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 460.dp)
                .heightIn(max = 560.dp)
                .padding(horizontal = 20.dp)
                .clip(RoundedCornerShape(devicePanelCorner()))
                .background(PanelColors.surface)
                /* 面板内部消费点击，避免误点遮罩把面板关掉。 */
                .clickable(enabled = false) {}
                .padding(vertical = 14.dp),
        ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                BasicText(
                    text = Extraction.label(kind),
                    style = TextStyle(
                        color = PanelColors.primaryText,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                )
                BasicText(
                    text = if (found > 0) {
                        "在 ${text.length} 字里找到 $found 条 · " + when (kind) {
                            Extraction.URLS -> "点条目用默认浏览器打开"
                            Extraction.EMAILS -> "点条目打开写信"
                            else -> "点条目填进拨号盘"
                        }
                    } else {
                        "这段文字里没有找到"
                    },
                    style = TextStyle(
                        color = PanelColors.primaryText.copy(alpha = 0.55f),
                        fontSize = 11.sp,
                    ),
                    modifier = Modifier.padding(top = 3.dp),
                )
            }

            /* 结果列表：一行一条，可滚动。 */
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .padding(top = 10.dp),
            ) {
                val rows = result.message.lines().filter { it.isNotBlank() }
                items(rows, key = { it }) { line ->
                    /*
                     * ## 每一条都能直接点
                     *
                     * 用户要的是"提出来就能用"，不是"提出来还得自己复制再去找地方粘贴"。
                     * 三种类型各自的去向：
                     *
                     * - 链接 → ACTION_VIEW，走**系统默认浏览器**。
                     *   注意和工具条上的「搜索」不是一回事：搜索是在小窗里自己渲染结果，
                     *   这里是把 URI 交给系统，由用户设定的默认浏览器接管。
                     * - 邮箱 → ACTION_SENDTO mailto:，打开写信界面（不直接发送）。
                     * - 电话 → ACTION_DIAL，填进拨号盘（不直接拨出）。
                     *
                     * 失败不静默：结果写到 note 里显示出来，否则用户只会看到"点了没反应"。
                     */
                    val clickable = result.ok
                    BasicText(
                        text = line,
                        style = TextStyle(
                            color = if (result.ok) PanelColors.accent else PanelColors.primaryText.copy(alpha = 0.6f),
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (clickable) {
                                    Modifier.clickable(enabled = !busy) {
                                        busy = true
                                        scope.launch {
                                            val r = withContext(Dispatchers.IO) {
                                                runCatching {
                                                    when (kind) {
                                                        Extraction.URLS -> ToolboxActions.openUrl(context, line)
                                                        Extraction.EMAILS -> ToolboxActions.mail(context, line)
                                                        else -> ToolboxActions.dial(context, line)
                                                    }
                                                }.getOrElse {
                                                    ActionResult(false, "异常：${it.javaClass.simpleName}")
                                                }
                                            }
                                            noteOk = r.ok
                                            note = (if (r.ok) "✓ " else "✗ ") + r.message
                                            busy = false
                                        }
                                    }
                                } else {
                                    Modifier
                                },
                            )
                            .padding(horizontal = 16.dp, vertical = 5.dp),
                    )
                }
            }

            note?.let { n ->
                BasicText(
                    text = n,
                    style = TextStyle(
                        color = if (noteOk == false) Color(0xFFC62828) else PanelColors.accent,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    ),
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                )
            }

            /* 出口：复制 / 保存。只在真的提到了东西时才有意义。 */
            if (result.ok) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 6.dp, top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    BasicText(
                        text = "复制结果",
                        style = TextStyle(
                            color = PanelColors.accent,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        modifier = Modifier
                            .clickable(enabled = !busy) {
                                busy = true
                                scope.launch {
                                    val r = withContext(Dispatchers.IO) {
                                        ToolboxActions.copy(context, result.message)
                                    }
                                    noteOk = r.ok
                                    note = (if (r.ok) "✓ " else "✗ ") + r.message
                                    busy = false
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                    BasicText(
                        text = "保存为文本",
                        style = TextStyle(
                            color = PanelColors.accent,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        modifier = Modifier
                            .clickable(enabled = !busy) {
                                busy = true
                                scope.launch {
                                    val r = withContext(Dispatchers.IO) {
                                        ToolboxActions.saveText(context, result.message)
                                    }
                                    noteOk = r.ok
                                    note = (if (r.ok) "✓ " else "✗ ") + r.message
                                    busy = false
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                    Spacer(Modifier.weight(1f))
                    BasicText(
                        text = "关闭",
                        style = TextStyle(
                            color = PanelColors.primaryText.copy(alpha = 0.7f),
                            fontSize = 13.sp,
                        ),
                        modifier = Modifier
                            .clickable(onClick = onDismiss)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 6.dp, top = 6.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    BasicText(
                        text = "关闭",
                        style = TextStyle(
                            color = PanelColors.primaryText.copy(alpha = 0.7f),
                            fontSize = 13.sp,
                        ),
                        modifier = Modifier
                            .clickable(onClick = onDismiss)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

/**
 * 执行一个下沿动作键并显示结果。
 *
 * 地图 / 拨号 / 日程 / 打开应用这类动作都是跳出去的，
 * 成功后界面本身看不出变化；失败也常常被系统静默吞掉
 * （没有应用能处理、URI 解析不到）。所以这里把 ActionResult 原样打出来：
 * 成功显示"已交给系统处理（N 个候选应用）"，失败显示具体原因。
 */
@Composable
internal fun ActionRunSheet(
    title: String,
    text: String,
    run: (Context) -> ActionResult,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var result by remember(title, text) { mutableStateOf<ActionResult?>(null) }
    var busy by remember(title, text) { mutableStateOf(false) }

    /* 打开即执行：用户点了键就是要这个动作，不该再点一次"确定"。 */
    androidx.compose.runtime.LaunchedEffect(title, text) {
        busy = true
        result = withContext(Dispatchers.IO) {
            runCatching { run(context) }
                .getOrElse { ActionResult(false, "异常：${it.javaClass.simpleName} ${it.message}") }
        }
        busy = false
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x66000000))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 420.dp)
                .padding(horizontal = 20.dp)
                .clip(RoundedCornerShape(devicePanelCorner()))
                .background(PanelColors.surface)
                .clickable(enabled = false) {}
                .padding(16.dp),
        ) {
            BasicText(
                text = title,
                style = TextStyle(
                    color = PanelColors.primaryText,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                ),
            )
            BasicText(
                text = if (busy) "正在执行…" else {
                    val r = result
                    (if (r?.ok == true) "✓ " else "✗ ") + (r?.message ?: "")
                },
                style = TextStyle(
                    color = when {
                        busy -> PanelColors.primaryText.copy(alpha = 0.6f)
                        result?.ok == true -> PanelColors.accent
                        else -> Color(0xFFC62828)
                    },
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                ),
                modifier = Modifier.padding(top = 8.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                BasicText(
                    text = "关闭",
                    style = TextStyle(
                        color = PanelColors.primaryText.copy(alpha = 0.7f),
                        fontSize = 13.sp,
                    ),
                    modifier = Modifier
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
        }
    }
}
