package com.hyperboom

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.hyperboom.core.BoomLog
import com.hyperboom.core.DeviceInfo
import com.hyperboom.ui.AppRoot

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { AppRoot() }
        BoomLog.d("Main", "activity created")
        handleSelfTestIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        DeviceInfo.appContext = applicationContext
        handleSelfTestIntent(intent)
    }

    /**
     * 无界面自检入口。
     *
     * `adb shell am start -a com.hyperboom.SELFTEST -n com.hyperboom/.MainActivity`
     * 就会把工具箱全部功能真跑一遍，结果逐条写进 logcat（TAG=HB-Toolbox）。
     * 有了它，查"哪个功能挂了"不用一层层翻界面点。
     */
    private fun handleSelfTestIntent(intent: Intent?) {
        if (intent?.action != ACTION_SELF_TEST) return
        Thread {
            val r = runCatching { com.hyperboom.toolbox.ToolboxSelfTest.run(applicationContext) }
            r.onFailure { com.hyperboom.core.BoomLog.e("HB-Toolbox", "自检崩了", it) }
            r.onSuccess { list ->
                val pass = list.count { it.ok }
                com.hyperboom.core.BoomLog.i("HB-Toolbox", "CLI 自检完成 $pass/${list.size}")
                /*
                 * 结果同时落一份文件。
                 *
                 * 本机 logcat 被 ROM 收得很紧，Log.i 经常捞不到（不是没打，
                 * 是缓冲区里被系统日志冲掉了）。落盘之后 `adb shell cat` 就能拿到
                 * 逐条结果，不依赖日志能不能捞出来。
                 */
                runCatching {
                    val dir = getExternalFilesDir(null) ?: filesDir
                    val f = java.io.File(dir, "selftest.txt")
                    val body = buildString {
                        appendLine("HyperBoom 自检：$pass / ${list.size}")
                        list.forEach { c ->
                            val mark = when {
                                c.ok -> "✓"
                                c.skipped -> "⚠"
                                else -> "✗"
                            }
                            appendLine("$mark ${c.name} — ${c.detail}")
                        }
                    }
                    f.writeText(body, Charsets.UTF_8)
                    com.hyperboom.core.BoomLog.i("HB-Toolbox", "自检报告已写入 ${f.absolutePath}")
                }.onFailure { com.hyperboom.core.BoomLog.e("HB-Toolbox", "自检报告落盘失败", it) }
            }
        }.start()
    }

    private companion object {
        const val ACTION_SELF_TEST = "com.hyperboom.SELFTEST"


    }

    /**
     * 每次回到前台都确保常驻服务在跑。
     *
     * ## 这是"重开软件后要开关一次悬浮球才能用"的根因之一
     *
     * 用户在最近任务里划掉应用 → `BoomRunService` 被一起清掉。
     * 旧实现里 `MainActivity` 从不主动拉起服务：
     * - 总开关是开启状态时，界面显示"已开启"，但服务根本没进程；
     * - 长按依赖服务里的 `TouchMonitor`，服务不在自然完全不响应；
     * - 用户去设置页把悬浮球开关**关掉再打开**，
     *   那个开关会调 `BoomRunService.refresh()` → `startService()`，
     *   服务这次才真的被创建 —— 于是"开关一下就好了"。
     *
     * 修法：只要总开关是开的，进前台就 `start()` 一次。
     * `startForegroundService` 对已经运行的服务是幂等的
     * （走 onStartCommand 的 else 分支 → `startInForeground()` → 实况校验）。
     */
    override fun onResume() {
        super.onResume()
        BoomLog.d("Main", "resumed on Android ${Build.VERSION.RELEASE}")
        runCatching {
            val prefs = com.hyperboom.HyperBoomApp.prefs(this)
            if (prefs.masterEnabled) {
                com.hyperboom.service.BoomRunService.start(this)
                BoomLog.d("Main", "ensure run service started")
            }
        }.onFailure { BoomLog.w("Main", "ensure service failed", it) }
    }
}
