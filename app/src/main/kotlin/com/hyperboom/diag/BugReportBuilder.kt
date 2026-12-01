package com.hyperboom.diag

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import com.hyperboom.HyperBoomApp
import com.hyperboom.capture.CaptureResult
import com.hyperboom.core.BoomLog
import com.hyperboom.core.CrashStore
import com.hyperboom.core.DebugTrace
import com.hyperboom.core.DeviceInfo
import com.hyperboom.core.Prefs
import com.hyperboom.core.RootShell
import com.hyperboom.touch.BoomeState
import com.hyperboom.touch.TouchDevice
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 问题报告生成器。
 *
 * 设计目标：用户点一次「生成问题报告」，就能拿到一段**可直接粘贴给开发者**的文本，
 * 且默认**不含任何用户内容**（不采集被炸开的文字、不采集剪贴板、不采集其他 App 数据）。
 *
 * 报告分四段：
 * 1. 环境：机型、系统、HyperOS 版本、ABI、应用版本；
 * 2. 能力：root / 无障碍 / 悬浮窗 / 通知 / 触摸设备 —— 这四项基本能定位 90% 的"没反应"；
 * 3. 设置：当前全部开关取值；
 * 4. 现场：最近崩溃（完整堆栈）+ 最近运行日志 + 最近一次取词结果（只有来源/耗时/长度，无正文）。
 */
object BugReportBuilder {

    private val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    fun build(context: Context, includeLog: Boolean = true): String {
        val p = HyperBoomApp.prefs(context)
        val sb = StringBuilder()

        sb.appendLine("===== HyperBoom 问题报告 =====")
        sb.appendLine("生成时间：${stamp.format(Date())}")
        sb.appendLine()

        sb.appendLine("--- 1. 环境 ---")
        sb.appendLine("应用：${DeviceInfo.appVersionLine()}")
        sb.appendLine("设备：${DeviceInfo.summaryLine()}")
        sb.appendLine("屏幕：${screenLine(context)}")
        sb.appendLine("指纹：${Build.FINGERPRINT}")
        sb.appendLine()

        sb.appendLine("--- 2. 能力 ---")
        sb.appendLine("root：${if (RootShell.isAvailable()) "已授权" else "未授权（root 回退不可用）"}")
        sb.appendLine("LSP 模块：${lspStatus(context)}")
        sb.appendLine("悬浮窗：${if (canDrawOverlay(context)) "已授权" else "未授权（浮层无法显示）"}")
        sb.appendLine("通知：${if (notificationsEnabled(context)) "已开启" else "已关闭（前台服务可能被杀）"}")
        sb.appendLine("触摸设备：${BoomeState.touchDevice ?: "未识别"}")
        sb.appendLine("监听状态：${if (BoomeState.monitorRunning) "运行中" else "未运行"}")
        sb.appendLine()

        sb.appendLine("--- 3. 设置 ---")
        sb.appendLine("总开关：${p.masterEnabled}")
        sb.appendLine("长按时长：${p.longPressMs}ms   位移容差：${p.slopPx}px")
        sb.appendLine("震动反馈：${p.haptic}   拖动扩选：${p.expandOnDrag}")
        sb.appendLine("上下文长度：${p.contextChars}   点词即复制：${p.autoCopy}")
        sb.appendLine("灭屏暂停：${p.pauseOnScreenOff}")
        sb.appendLine()

        sb.appendLine("--- 4. 现场 ---")
        sb.appendLine("最近触发：${lastTriggerLine()}")
        sb.appendLine()

        val crashes = CrashStore.entries()
        sb.appendLine("--- 5. 崩溃记录（最近 ${crashes.size} 条）---")
        if (crashes.isEmpty()) {
            sb.appendLine("（无）")
        } else {
            crashes.take(3).forEach { crash ->
                sb.appendLine(crash)
                sb.appendLine()
            }
        }

        if (includeLog) {
            val logs = BoomLog.snapshot(150)
            sb.appendLine("--- 6. 运行日志（最近 ${logs.size} 行）---")
            if (logs.isEmpty()) sb.appendLine("（无）") else logs.forEach { sb.appendLine(it) }

            // 调试日志：只在调试模式开过、且确实有内容时才附上，避免正常报告变得又长又吵。
            val debugLines = DebugTrace.snapshot(200)
            if (debugLines.isNotEmpty()) {
                sb.appendLine()
                sb.appendLine("--- 7. 调试日志（最近 ${debugLines.size} 行，含事件/屏幕/选词/弹窗/触摸）---")
                debugLines.forEach { sb.appendLine(it) }
            }
        }

        sb.appendLine()
        sb.appendLine("===== 报告结束 =====")
        return sb.toString()
    }

    private fun lastTriggerLine(): String {
        val at = BoomeState.lastTriggerAt
        if (at == 0L) return "从未触发"
        val ago = (System.currentTimeMillis() - at) / 1000
        val len = BoomeState.lastTriggerText.length
        val src = com.hyperboom.touch.BoomeState.lastTriggerSource
        return "${stamp.format(Date(at))}（${ago}s 前），来源 ${src ?: "?"}，文本长度 $len"
    }

    /**
     * LSP 模块状态。
     *
     * ## 2026-11-29 审计修正
     *
     * 原判据是「收到过 `ACTION_REQUEST_CONFIG`」→ 置 `lspSeen = true`。
     * 但 LSP 精确取词链路已整体移除，该 action 不再有任何发送者，
     * `lspSeen` 也就永远为 false —— 这一行会永远报"未检测到"。
     *
     * 现在改用真实存在的证据链：
     * 1. [com.hyperboom.core.HookMark] 的运行时标记由
     *    `BoomModule.onSystemServerStarting` 写入，读到 ACTIVE
     *    即说明模块确实被注入进 system_server；
     * 2. 最近一次触发来自传送门（`WECHAT_PORTAL` / `PORTAL_IMAGE`），
     *    说明 `WeChatPortalCapture` 在那条链路上正常工作。
     *
     * 注意：这两条覆盖的是 hook 的**当前**职责（保活 + 传送门取词），
     * 不再是历史上那个"精确字符下标取词"。
     */
    private fun lspStatus(context: Context): String {
        val active = runCatching {
            com.hyperboom.core.HookMark.state(context) == com.hyperboom.core.HookMark.State.ACTIVE
        }.getOrDefault(false)
        if (active) return "已生效（system_server 已注入）"
        return when (com.hyperboom.touch.BoomeState.lastTriggerSource) {
            "WECHAT_PORTAL", "PORTAL_IMAGE" -> "疑似生效（最近一次触发来自传送门）"
            else -> "未检测到（未启用模块 / 未重启目标应用 / 框架未激活）"
        }
    }

    private fun screenLine(context: Context): String {
        val metrics = context.resources.displayMetrics
        val wm = context.getSystemService(android.view.WindowManager::class.java)
        val real = if (Build.VERSION.SDK_INT >= 30) {
            runCatching {
                val b = wm?.currentWindowMetrics?.bounds
                "${b?.width()}x${b?.height()}"
            }.getOrNull()
        } else {
            null
        }
        return "${metrics.widthPixels}x${metrics.heightPixels} @${metrics.densityDpi}dpi" +
            (real?.let { "  real=$it" } ?: "")
    }

    fun canDrawOverlay(context: Context): Boolean =
        runCatching { android.provider.Settings.canDrawOverlays(context) }.getOrDefault(false)

    fun notificationsEnabled(context: Context): Boolean =
        runCatching {
            val nm = context.getSystemService(android.app.NotificationManager::class.java)
            nm?.areNotificationsEnabled() ?: false
        }.getOrDefault(false)

    fun isIgnoringBatteryOptimizations(context: Context): Boolean =
        runCatching {
            val pm = context.getSystemService(PowerManager::class.java)
            pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false
        }.getOrDefault(false)

    /** 把报告写到私有目录，返回文件路径（便于分享）。 */
    fun saveToFile(context: Context, content: String): File? {
        val dir = File(context.filesDir, "reports")
        if (!dir.exists()) dir.mkdirs()
        val name = "bugreport-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())}.txt"
        val file = File(dir, name)
        return runCatching { file.writeText(content); file }.getOrNull()
    }
}
