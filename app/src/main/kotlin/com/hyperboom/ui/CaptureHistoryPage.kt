package com.hyperboom.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hyperboom.core.CaptureHistoryEntry
import com.hyperboom.core.CaptureHistoryPolicy
import com.hyperboom.core.CaptureHistoryStore
import java.text.DateFormat
import java.util.Date
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun CaptureHistoryPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { CaptureHistoryStore.get(context) }
    val state by store.state.collectAsState()
    var query by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue("")) }
    var favoritesOnly by rememberSaveable { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val entries = remember(state.entries, query, favoritesOnly) {
        CaptureHistoryPolicy.search(state.entries, query.text, favoritesOnly)
    }
    val listState = rememberLazyListState()
    val topSpace = rememberStatusBarHeight() + TOPBAR_HEIGHT
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Box(Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface)) {
        PageColumn(title = "取词历史与收藏", listState = listState,
            topSpace = topSpace, bottomSpace = bottom + 16.dp) {
            item {
                Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    SwitchPreference(
                        title = "记录取词历史",
                        summary = if (!state.ready) "正在读取…" else "默认关闭，仅在本机私有目录保存；关闭后保留已有记录",
                        checked = state.enabled,
                        onCheckedChange = { if (state.ready) store.setEnabled(it) },
                    )
                    BasicComponent(title = "本地记录 ${state.entries.size} / ${CaptureHistoryPolicy.CAPACITY}",
                        summary = "收藏不会自动淘汰；满额全为收藏时暂停新增。不保存失败或密码区域拒绝结果。长按正文可复制。")
                    state.error?.let { BasicComponent(title = it) }
                }
            }
            item {
                TextField(value = query, onValueChange = { query = it }, label = "搜索文字或来源包名",
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 12.dp))
            }
            item {
                Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                    SwitchPreference(title = "仅看收藏", checked = favoritesOnly,
                        onCheckedChange = { favoritesOnly = it })
                    BasicComponent(title = "清空非收藏", summary = "保留收藏的文字",
                        onClick = { if (state.ready) confirmClear = true })
                    if (confirmClear) {
                        BasicComponent(title = "确认清空所有非收藏记录？", summary = "删除后无法恢复")
                        TextButton(text = "确认清空", onClick = {
                            store.clearNonFavorites()
                            confirmClear = false
                        }, modifier = Modifier.padding(horizontal = 16.dp))
                        TextButton(text = "取消", onClick = { confirmClear = false },
                            modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp))
                    }
                }
            }
            item { SmallTitle(text = if (favoritesOnly) "收藏 · ${entries.size} 条" else "历史 · ${entries.size} 条") }
            if (state.ready && entries.isEmpty()) {
                item {
                    Card(Modifier.padding(horizontal = 12.dp)) {
                        BasicComponent(title = if (query.text.isNotBlank()) "没有匹配的记录" else "暂无记录",
                            summary = if (!state.enabled) "开启记录后，成功取到的文字会显示在这里" else "成功取词后可在这里收藏或删除")
                    }
                }
            }
            items(entries, key = { it.text }) { entry -> HistoryEntryCard(entry, store) }
        }
        DetailTopBar(title = "取词历史与收藏", onBack = onBack, showRestart = false,
            titleAlpha = if (listState.firstVisibleItemIndex > 0) 1f else 0f,
            modifier = Modifier.align(Alignment.TopCenter))
    }
}

@Composable
private fun HistoryEntryCard(entry: CaptureHistoryEntry, store: CaptureHistoryStore) {
    var expanded by remember(entry.text) { mutableStateOf(false) }
    var confirmDelete by remember(entry.text) { mutableStateOf(false) }
    val timestamp = remember(entry.capturedAt) {
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(entry.capturedAt))
    }
    Card(Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
        Column(Modifier.padding(16.dp)) {
            SelectionContainer {
                Text(entry.text, maxLines = if (expanded) Int.MAX_VALUE else 6, overflow = TextOverflow.Ellipsis)
            }
            TextButton(text = if (expanded) "收起" else "展开全文", onClick = { expanded = !expanded })
            Text("$timestamp · ${entry.packageName ?: "未知来源"}", fontSize = 12.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(top = 8.dp))
        }
        SwitchPreference(title = "收藏", checked = entry.favorite,
            onCheckedChange = { store.setFavorite(entry.text, it) })
        BasicComponent(title = if (confirmDelete) "确认删除此条记录" else "删除此条",
            summary = if (confirmDelete) "再次点按删除，无法恢复" else if (entry.favorite) "此操作也会删除收藏" else null,
            onClick = {
                if (confirmDelete) store.delete(entry.text) else confirmDelete = true
            })
        if (confirmDelete) {
            TextButton(text = "取消删除", onClick = { confirmDelete = false },
                modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp))
        }
    }
}
