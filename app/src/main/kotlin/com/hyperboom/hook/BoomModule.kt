package com.hyperboom.hook

import android.util.Log
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import io.github.libxposed.api.XposedModuleInterface
import com.hyperboom.hook.keepalive.RootProcessKeepAliveHook
import com.hyperboom.hook.keepalive.TouchDaemonLauncher
import com.hyperboom.hook.portal.PortalSuppressHooks
import com.hyperboom.hook.portal.WeChatPortalCapture
import com.hyperboom.hook.portal.WeChatPortalRelay

/**
 * HyperBoom 的 XPosed 模块入口。
 *
 * ## 当前实际安装的钩子（2026-11-29 审计核对）
 *
 * | 装在哪个进程 | 装什么 | 作用 |
 * |---|---|---|
 * | system_server | [RootProcessKeepAliveHook] | 挡住 AMS phantom 进程配额裁剪 |
 * | system_server | [TouchDaemonLauncher] | 开机拉起 root 触摸 daemon |
 * | 传送门 `com.miui.contentextension` | [PortalSuppressHooks] | 掐掉系统自己的取词胶囊 |
 * | 传送门同名进程 | [WeChatPortalCapture] | 微信/QQ 原生 Binder 回调取词 |
 * | **其他任意 App** | **什么都不装** | 见下方"LSP 取词已移除" |
 *
 * ## 取词来源现在只有两条
 *
 * 1. **root 节点树**（`capture/root/`，不经过本模块）：
 *    `su app_process` + `UiAutomation` 读窗口节点，覆盖 Compose / Canvas / 游戏。
 * 2. **传送门原生回调**（[WeChatPortalCapture]）：微信/QQ 长按取词，
 *    经 `WeChatPortalRelay` 显式广播投递给主应用。
 *
 * ## LSP 精确取词已整体移除（勿再据此排查）
 *
 * 历史上这里还装两套东西：`TextViewBoomHook`（旁听宿主
 * `TextView.onTouchEvent`，用 `Layout` 算精确字符下标）与
 * `ActionMode` 劫持。实测它们**从未产出过可用结果**
 * （取词来源统计：ROOT_NODES 198 次 / OCR 51 次 / **LSP_TEXT 0 次**），
 * 且根因之一是 `BoomRelayReceiver.replyConfig()` 把"额外按住毫秒数"
 * 误当成拇指面积阈值下发。该链路连同 `BoomProtocol.ACTION_BOOM*`
 * 常量、接收端分支已一并删除。
 *
 * 所以 **`onPackageReady` 对普通 App 直接 return 是预期行为**，
 * 不是漏装。若将来要恢复某类进程的钩子，需同时更新本文档表格。
 */
class BoomModule : XposedModule() {

    private companion object {
        const val TAG = "HyperBoom"
        const val SELF_PACKAGE = "com.hyperboom"
    }

    private fun info(message: String) {
        runCatching { log(Log.INFO, TAG, message) }
    }

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        info("module loaded in ${param.processName}")
    }

    /**
     * system_server 启动时的钩子入口 —— phantom 保活只能装在这里。
     *
     * ## 为什么不能用 onPackageReady
     *
     * 实测踩到的坑：`onPackageReady` 在 system_server 里**只会为它承载的
     * 子包**触发（`com.android.providers.settings`、`com.android.server.telecom`、
     * `com.mediatek.location.lppe.main` …），**永远不会**以 `system`
     * 或 `android` 的名义触发一次。
     *
     * 也就是说在 `onPackageReady` 里写 `if (pkg == "system")` 是死代码 ——
     * 日志验证过：模块本身确实注入成功（`module loaded in system`），
     * 但那个分支一次都没进，保活 hook 自然装不上。
     *
     * `onSystemServerStarting` 是 libxposed 专门为系统框架提供的入口，
     * 参数直接给出 system_server 的 ClassLoader，
     * `PhantomProcessList` 这些类只有它能拿到。
     */
    override fun onSystemServerStarting(param: XposedModuleInterface.SystemServerStartingParam) {
        val kept = runCatching {
            RootProcessKeepAliveHook.install(this, param.classLoader, SELF_PACKAGE)
        }.getOrElse {
            info("[HB] keepalive failed: " + it.javaClass.simpleName + ": " + it.message)
            0
        }
        info("[HB] keepalive hooks in system_server: " + kept)
        /*
         * 写一个跨进程标记，供应用启动时判断「LSPosed 到底生效没有」。
         * 能走到这里就说明模块确实被注入进 system_server 并运行了。
         */
        runCatching { com.hyperboom.core.HookMark.mark("system_server") }

        /*
         * ==================== 顺手把 touch daemon 拉起来 ====================
         *
         * 这一步替代 KernelSU / Magisk 的 `/data/adb/service.d/` 开机脚本。
         *
         * 为什么放在这里：system_server 是开机流程里必然存在、且最早
         * 完成初始化的关键进程之一；模块已经注入它（作用域 `system`），
         * 所以这段代码天然会在**每次开机**执行一次，不需要用户装额外框架、
         * 也不需要写引导脚本。
         *
         * daemon 起来后会 setsid 脱离，父进程变成 init ——
         * 之后即使 system_server 自己重启，daemon 也不受影响。
         */
        runCatching {
            val launched = TouchDaemonLauncher.launch()
            info("[HB] touch daemon launch requested: " + launched)
        }.onFailure {
            info("[HB] touch daemon launch failed: " + it.javaClass.simpleName)
        }
    }

    override fun onPackageReady(param: PackageReadyParam) {
        val pkg = param.packageName

        // 本应用自己不挂：避免炸自己界面、避免 hook 回环。
        if (pkg == SELF_PACKAGE) {
            info("skip self")
            return
        }

        /*
         * 用**进程名**判断，而不是只看 onPackageReady 传来的包名。
         *
         * ## 实测发现
         * 传送门进程里会为多个包名分别触发 onPackageReady
         * （日志里能看到 `com.miui.contentextension` 之后紧跟
         * `com.miui.contentcatcher` —— 后者的代码就运行在前者进程里）。
         *
         * 如果只按包名判断，`com.miui.contentcatcher` 那次会掉进
         * 普通 App 分支，往传送门进程里装 `TextViewBoomHook` /
         * `ActionMode` 钩子。那是给宿主 App 用的，装在这里既没有意义，
         * 又会白白多一批钩子。
         */
        val processName = runCatching {
            Class.forName("android.app.ActivityThread")
                .getMethod("currentProcessName").invoke(null) as? String
        }.getOrNull()

        val inPortal = pkg == PortalSuppressHooks.PORTAL_PACKAGE ||
            processName == PortalSuppressHooks.PORTAL_PACKAGE

        if (inPortal) {
            if (pkg != PortalSuppressHooks.PORTAL_PACKAGE) {
                info("[HB] skip non-portal hooks for $pkg in portal process")
                return
            }
            // Keep the native popup suppressed; text/image capture is installed separately.
            var installed = runCatching {
                PortalSuppressHooks.install(this, param.classLoader)
            }.getOrElse {
                info("portal suppress failed in $pkg: ${it.javaClass.simpleName}: ${it.message}")
                0
            }

            // Native onPickText/onPickImage for WeChat + QQ, staged in our own process.
            installed += runCatching {
                /*
                 * 安装会推迟到 Application onCreate 之后（见 WeChatPortalCapture.install）。
                 * 这里只是挂一个 bootstrap，不需要 Context。
                 */
                /*
                 * 投递逻辑放在 WeChatPortalCapture 内部 —— 那里才有 Context。
                 * 这里只是挂 bootstrap。
                 */
                WeChatPortalCapture.install(this, param.classLoader)
            }.getOrElse {
                info("portal capture failed: ${it.javaClass.simpleName}: ${it.message}")
                0
            }

            info("[HB] portal hooks in $pkg: $installed")
            return
        }

        /*
         * ==================== LSP 取词已整体移除 ====================
         *
         * 这里原本装两套东西：
         *   1. `TextViewBoomHook` —— 旁听宿主 TextView.onTouchEvent，
         *      用 Layout 算精确字符下标；
         *   2. `installActionModeHook` —— 劫持长按选词菜单，按按压面积分流。
         *
         * 实测（全部历史日志）它们**一次都没有产出过可用的取词结果**：
         *
         *   - 早期每次长按都被 `ActionModeHijack.shouldIntercept` 判成
         *     `fingertip press` 直接拦掉（日志十几条）；
         *   - 后来 `thumb` 阈值被误传成 0 关掉了过滤，但依然零产出；
         *   - 取词来源统计：ROOT_NODES 198 次 / OCR 51 次 / LSP_TEXT **0 次**。
         *
         * 而根因之一是个明确的配置 bug：
         * `BoomRelayReceiver.replyConfig()` 把 `thumbHoldExtraMs`（额外按住
         * 毫秒数）当成拇指面积阈值下发给了 `EXTRA_THUMB_THRESHOLD`。
         *
         * 既然这套链路从未成功工作，且 ROOT_NODES 已覆盖全部场景，
         * 直接删除比继续修更划算 —— 少一套钩子、少一批跨进程广播、
         * 也少一类"偶尔行为诡异"的来源。
         *
         * 保留 `BoomBridge.attach` 吗？不保留。
         * 它是这套链路的投递通道，一并删除。
         */
        info("[HB] no per-app hooks installed in $pkg (LSP capture removed)")
    }
}
