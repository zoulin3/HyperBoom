package com.hyperboom.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.hyperboom.core.LogMaintenance
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Reset
import top.yukonga.miuix.kmp.overlay.OverlayDialog

/** Only explicit confirmation clears the app's runtime/debug logs. Exported
 * files, crash reports, settings, models and system/daemon logs are untouched.
 */
@Composable
fun ClearLogsPreference(onCleared: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    BasicComponent(
        title = if (busy) "清空中…" else "清空日志",
        summary = "保留已导出的文件",
        startAction = { SettingIcon(MiuixIcons.Demibold.Reset) },
        enabled = !busy,
        onClick = { confirm = true },
    )
    OverlayDialog(
        show = confirm,
        title = "清空日志",
        summary = "删除运行与调试日志，保留已导出的文件。",
        onDismissRequest = { if (!busy) confirm = false },
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { confirm = false }, enabled = !busy, modifier = Modifier.weight(1f)) { Text("取消") }
            Button(onClick = {
                if (!busy) {
                    busy = true
                    scope.launch {
                        val result = withContext(Dispatchers.IO) { LogMaintenance.clearAll() }
                        busy = false
                        confirm = false
                        onCleared()
                        Toast.makeText(context, if (result.ok) "日志已清空" else "部分日志未能清空", Toast.LENGTH_SHORT).show()
                    }
                }
            }, enabled = !busy, modifier = Modifier.weight(1f)) { Text(if (busy) "清空中…" else "清空") }
        }
    }
}
