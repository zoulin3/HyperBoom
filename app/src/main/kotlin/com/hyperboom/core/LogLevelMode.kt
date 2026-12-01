package com.hyperboom.core

import android.content.Context
import android.content.Intent
import java.io.File

/**
 * 日志输出级别。
 *
 * 设置页里只有「日志输出」开关 + 级别两项，关掉时什么级别都不写，
 * 打开后在 [FULL] 与 [ERROR_ONLY] 之间二选一：
 *
 * - [FULL]        —— 调试模式：完整日志（D/I/W/E 全记）。
 * - [ERROR_ONLY]  —— 只输出报错（W/E），长期开着也不占空间、不影响耗电。
 */
enum class LogLevelMode(val id: Int, val label: String, val summary: String) {

    /** 关闭：任何级别都不落内存、不落盘、不打 logcat。 */
    OFF(0, "关闭", "不记录任何日志"),

    /** 完整日志。 */
    FULL(
        1,
        "调试模式",
        "记录全部日志：事件、取词链路、触摸原始值、窗口与弹窗状态。长期开启会增加耗电",
    ),

    /** 只记报错。 */
    ERROR_ONLY(2, "仅报错", "只记录警告与错误，平时开销极小，出问题时也够定位"),

    ;

    companion object {
        fun of(id: Int): LogLevelMode = entries.firstOrNull { it.id == id } ?: OFF
    }
}

/**
 * 日志导出：把当前内存里的日志写成 txt 文件。
 *
 * ## 存到哪
 *
 * 写到应用自己的外部私有目录
 * `Android/data/<包名>/files/logs-export/`。
 *
 * 选这个位置的理由：
 * - **不需要任何存储权限**（应用私有外部目录免权限）；
 * - 用系统文件管理器 / 电脑 / 其他应用都能直接打开，能当 txt 发出去；
 * - 不用引 `androidx.core`（项目没有这个依赖，FileProvider 用不了）。
 *
 * 分享走 `EXTRA_TEXT` 把内容当纯文本发，避免 `file://` 在 Android 7+ 被拦截。
 */
object LogExporter {

    private fun exportDir(context: Context): File =
        File(context.getExternalFilesDir("logs-export") ?: context.filesDir, "").apply { mkdirs() }

    /** 按级别筛出要导出的行。 */
    private fun lines(mode: LogLevelMode): List<String> {
        BoomLog.flush()
        val all = BoomLog.snapshot(limit = Int.MAX_VALUE)
        return when (mode) {
            LogLevelMode.ERROR_ONLY -> all.filter { it.contains(" E/") || it.contains(" W/") }
            else -> all
        }
    }

    /** 生成文件，返回文件对象；失败返回 null。 */
    fun build(context: Context, mode: LogLevelMode): File? = runCatching {
        val rows = lines(mode)
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
            .format(java.util.Date())
        val prefix = if (mode == LogLevelMode.ERROR_ONLY) "hyperboom-error" else "hyperboom-debug"
        val file = File(exportDir(context), "$prefix-$stamp.txt")
        val header = buildString {
            appendLine("HyperBoom 日志导出")
            appendLine("级别：${mode.label}")
            appendLine("时间：$stamp")
            appendLine("条数：${rows.size}")
            appendLine("设备：${DeviceInfo.summaryLine()}")
            appendLine("版本：${DeviceInfo.appVersionLine()}")
            appendLine("──────────────────────────────")
        }
        file.writeText(header + rows.joinToString("\n"))
        file
    }.getOrNull()

    /** 把日志当纯文本分享出去（微信、邮件等）。 */
    fun shareAsText(context: Context, mode: LogLevelMode): Boolean = runCatching {
        val rows = lines(mode)
        val text = buildString {
            appendLine("HyperBoom 日志（${mode.label}）")
            appendLine(DeviceInfo.appVersionLine())
            appendLine(DeviceInfo.summaryLine())
            appendLine("──────────────────────────────")
            append(rows.joinToString("\n"))
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "HyperBoom 日志")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        context.startActivity(
            Intent.createChooser(intent, "分享日志").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        true
    }.getOrDefault(false)
}
