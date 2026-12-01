package com.hyperboom.core

import android.content.Context
import java.io.File

/**
 * LSPosed 的两段状态：**已启用** 与 **已重启生效**。
 *
 * ## 为什么必须分开
 *
 * LSPosed 的模块是在 **zygote fork 进程时**注入的。用户刚在 LSPosed 里勾上
 * 本模块、勾好作用域，如果不重启手机，zygote 里还是旧表，模块根本不会进任何
 * 进程 —— 但 LSPosed 界面上明明显示「已启用」，用户会以为能用。
 *
 * 所以状态有三个：
 *
 * | 状态 | 含义 | 能不能用 |
 * |---|---|---|
 * | [State.NOT_ENABLED] | LSPosed 里没勾本模块 | 不能用 |
 * | [State.ENABLED_NOT_REBOOTED] | 勾了但还没重启，zygote 没加载 | **不能用，要提示重启** |
 * | [State.ACTIVE] | 已生效 | 能用 |
 *
 * ## 判定依据
 *
 * 1. **配置库**（`/data/adb/lspd/config/modules_config.db`）
 *    —— 有没有登记这个包名、enabled 是否为 1。这代表「已启用」。
 * 2. **运行时标记**（[PATH]）
 *    —— 模块真的在某个进程里跑起来时会写。这代表「已重启生效」。
 *
 * 两个都成立才是 [State.ACTIVE]。
 */
object HookMark {

    /** 模块生效时写下的标记（由 system_server 里的钩子写）。 */
    private const val PATH = "/data/local/tmp/hyperboom_hook.mark"

    /** 用户「启用」的时间点记录：启用后必须有比它更新的标记，才算重启过。 */
    private const val ENABLED_AT_PATH = "/data/local/tmp/hyperboom_enabled_at"

    enum class State {
        /** LSPosed 里没启用本模块。 */
        NOT_ENABLED,

        /** 已启用但还没重启，zygote 未加载。 */
        ENABLED_NOT_REBOOTED,

        /** 已生效。 */
        ACTIVE,
    }

    /** 模块侧调用：把自己生效的事实写下来。 */
    fun mark(where: String) {
        runCatching {
            File(PATH).writeText("${System.currentTimeMillis()} $where pid=${android.os.Process.myPid()}")
        }
    }

    /** 标记文件的最后写入时间；没有则为 0。 */
    private fun markTime(): Long = runCatching {
        val file = File(PATH)
        if (!file.exists()) return 0L
        file.readText().trim().substringBefore(' ').toLongOrNull() ?: 0L
    }.getOrDefault(0L)

    /** 记录「用户刚刚启用」的时刻（用于判断之后有没有重启过）。 */
    private fun touchEnabledAt() {
        runCatching {
            val f = File(ENABLED_AT_PATH)
            if (!f.exists()) f.writeText(System.currentTimeMillis().toString())
        }
    }

    private fun enabledAt(): Long = runCatching {
        val f = File(ENABLED_AT_PATH)
        if (!f.exists()) return 0L
        f.readText().trim().toLongOrNull() ?: 0L
    }.getOrDefault(0L)

    /** 配置库里是否登记并启用。null = 读不到（无 root 等），不因此判失败。 */
    private fun enabledInLsposed(context: Context): Boolean? = runCatching {
        val db = "/data/adb/lspd/config/modules_config.db"
        val exists = RootShell.exec("ls $db", timeoutMs = 2000)
        if (!exists.ok) return null
        val dump = RootShell.exec("strings $db 2>/dev/null | grep -c ${context.packageName}", 4000)
        if (!dump.ok) return null
        val count = dump.output.trim().toIntOrNull() ?: return null
        count > 0
    }.getOrNull()

    /**
     * 当前状态。
     *
     * 关键点：**标记必须晚于「启用时刻」**才算真的重启过。
     * 否则会出现「以前生效过、这次改了配置还没重启」被误判成已生效。
     */
    fun state(context: Context): State {
        val enabled = enabledInLsposed(context)
        val marked = markTime()

        if (enabled == false) return State.NOT_ENABLED

        /* 已启用（或读不到配置库）：看标记是否在启用之后出现。 */
        if (marked > 0L && marked >= enabledAt()) return State.ACTIVE

        /*
         * 有标记但早于启用时刻 → 是上一次开机留下的，这次还没重启。
         * 没标记 → 从来没过。
         * 两种情况都要提示重启。
         */
        if (enabled == true || marked > 0L) {
            touchEnabledAt()
            return State.ENABLED_NOT_REBOOTED
        }
        return State.NOT_ENABLED
    }

    /** 首次进入时调用：如果检测到「刚启用」，记下时刻，等重启后比对。 */
    fun noteEnabledNow(context: Context) {
        if (enabledInLsposed(context) == true && markTime() < enabledAt()) touchEnabledAt()
    }

    /** 清掉所有标记（设置页「重新引导」用，让状态重新判断）。 */
    fun reset() {
        runCatching { File(PATH).delete() }
        runCatching { File(ENABLED_AT_PATH).delete() }
    }

    /** 诊断用。 */
    fun describe(context: Context): String = buildString {
        append("状态=").append(
            when (state(context)) {
                State.ACTIVE -> "已生效"
                State.ENABLED_NOT_REBOOTED -> "已启用未重启"
                State.NOT_ENABLED -> "未启用"
            },
        )
        append(" · 配置库=").append(
            when (enabledInLsposed(context)) {
                true -> "已登记"
                false -> "未登记"
                null -> "读不到"
            },
        )
        append(" · 标记=").append(if (markTime() > 0) "有" else "无")
    }
}
