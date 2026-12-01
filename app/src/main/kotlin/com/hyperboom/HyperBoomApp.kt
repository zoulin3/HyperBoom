package com.hyperboom

import android.app.Application
import android.content.Context
import com.hyperboom.core.BoomLog
import com.hyperboom.core.CrashStore
import com.hyperboom.core.DebugTrace
import com.hyperboom.core.DeviceInfo
import com.hyperboom.core.Prefs

class HyperBoomApp : Application() {

    override fun onCreate() {
        super.onCreate()
        BoomLog.appFilesDir = filesDir
        DebugTrace.appFilesDir = filesDir
        DeviceInfo.appContext = applicationContext
        CrashStore.install(Thread.getDefaultUncaughtExceptionHandler())
        appPrefs = Prefs(this)
        /*
         * 把持久化的大爆炸选中色灌进 [SelectionPalette]。
         *
         * 必须在任何浮层创建之前完成（Application.onCreate 早于所有组件），
         * 否则冷启动后第一次长按会用默认色画一次，用户会看到颜色"跳"一下。
         */
        com.hyperboom.core.SelectionPalette.select(appPrefs?.selectionPalette ?: com.hyperboom.core.SelectionPalette.DEEP_BLUE)
        appContext = applicationContext
        // 进程重启后恢复调试模式：用户开关一次后应一直生效，直到手动关闭。
        DebugTrace.setEnabled(appPrefs?.debugMode == true)
        /*
         * 日志级别要在**任何日志之前**应用，否则启动阶段会先写一批
         * 无论级别都应该丢掉的内容。
         */
        BoomLog.applyLevel(appPrefs?.logLevel ?: 0)
        BoomLog.i(
            "App",
            "start ${DeviceInfo.appVersionLine()} | ${DeviceInfo.summaryLine()}",
        )
        ensureRecommendedScope()
        // 软键盘状态监听：长按判定要在画识别球之前就知道键盘占了多少屏。
        com.hyperboom.core.KeyboardState.attach(this)
    }

    /**
     * 首次启动时把**推荐作用域自动勾上**。
     *
     * ## 为什么默认就要写
     *
     * 用户装完模块最常见的卡点是"装完没反应"——因为 LSPosed 的作用域
     * 是一个个手动勾的，而这里真正需要的那三个包（而且 `system`
     * 在界面里还叫 `android`）没人知道该勾哪个。
     *
     * 推荐清单见 [ScopeWriter.RECOMMENDED]：
     * - `system`：模块挂框架，所有进程都加载 → TextView 钩子全局生效；
     * - `com.android.systemui`：浮层与手势联动；
     * - `com.miui.contentextension`：压制传送门自己的胶囊。
     *
     * ## 只在缺项时写，且放后台线程
     *
     * 读一次数据库确认缺哪些，缺才写 —— 不然每次启动都改一次
     * LSPosed 的配置库，既没必要也有风险。整个动作放 IO 线程，
     * 不阻塞应用启动。
     */
    private fun ensureRecommendedScope() {
        Thread({
            runCatching {
                if (!com.hyperboom.core.RootShell.isAvailable()) {
                    BoomLog.i("App", "no root, skip scope auto-apply")
                    return@Thread
                }
                val missing = com.hyperboom.core.ScopeWriter.missingRecommended()
                if (missing.isEmpty()) {
                    BoomLog.i("App", "recommended scope already complete")
                    return@Thread
                }
                BoomLog.i("App", "applying recommended scope, missing=$missing")
                val result = com.hyperboom.core.ScopeWriter.applyRecommended()
                BoomLog.i(
                    "App",
                    "recommended scope applied ok=${result.ok} total=${result.total} ${result.message}",
                )
            }.onFailure {
                BoomLog.w("App", "scope auto-apply failed: ${it.javaClass.simpleName}", it)
            }
        }, "hb-scope-apply").apply {
            isDaemon = true
            start()
        }
    }

    companion object {
        @Volatile
        private var appPrefs: Prefs? = null

        /** 全局 application context：浮层内部（图标加载等）需要它，不能强转 Activity。 */
        @Volatile
        var appContext: Context? = null
            private set

        fun prefs(context: Context): Prefs {
            appPrefs?.let { return it }
            val created = Prefs(context.applicationContext)
            appPrefs = created
            return created
        }
    }
}
