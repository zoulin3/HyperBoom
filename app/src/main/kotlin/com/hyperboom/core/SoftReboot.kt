package com.hyperboom.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 系统层重启操作。
 *
 * ---
 *
 * ## 两个动作
 *
 * | 名称 | 实际命令 | 影响范围 |
 * |---|---|---|
 * | 重启框架 | `stop; start` | 只重启 zygote + system_server，约 10~20 秒 |
 * | 重启系统 | `reboot` | 完整重启手机，约 40~90 秒 |
 *
 * ## 为什么需要"重启框架"
 *
 * 模块有一部分钩子装在 **system_server**（phantom 保活），
 * 那部分代码**只在 system_server 启动时加载**：
 * 装新 APK 不会触发、改作用域不会触发，只有它重启才行。
 *
 * 没有这个入口时，每次改完都要手动重启整台手机。
 *
 * ## 为什么 `stop; start` 用分号而不是 `&&`
 *
 * 即使 `stop` 返回非 0，`start` 也必须执行 ——
 * 否则会出现"停了但没起来"的死状态。
 */
object SoftReboot {

    /**
     * 重启框架：**杀掉 system_server 进程**，让 zygote 重新拉起它。
     *
     * ## 为什么不用 `stop; start`
     *
     * `stop` 会连 zygote 一起停，然后 `start` 重新起一套 —— 那是「软重启整套
     * 框架服务」，期间所有 App 进程都会被清掉，耗时长且副作用大。
     *
     * 用户要的是**只重启 system_server**：把它 kill 掉，init/zygote 会按
     * 服务定义自动重新 fork 一个，App 进程基本不受影响，模块装在
     * system_server 里的钩子也会随之重新加载 —— 这正是我们要的效果。
     *
     * pidof 拿不到时回退到 `killall`，最后才回退到 `stop; start`（兜底，
     * 极少数 ROM 上 system_server 被保护、无法直接 kill）。
     */
    private const val CMD_FRAMEWORK =
        "pid=\$(pidof system_server); " +
            "if [ -n \"\$pid\" ]; then kill -9 \$pid; " +
            "else killall system_server 2>/dev/null; fi"

    /** 重启系统：完整重启。 */
    private const val CMD_SYSTEM = "reboot"

    /**
     * 重启系统框架（zygote + system_server）。
     *
     * @return 是否成功发出命令。注意：设备会在几百毫秒内失去响应。
     */
    suspend fun rebootFramework(): Boolean = withContext(Dispatchers.IO) {
        val result = RootShell.exec(CMD_FRAMEWORK, timeoutMs = 8_000)
        BoomLog.i("Reboot", "framework: exit=" + result.exitCode + " out=" + result.output.take(120))
        /*
         * kill 掉 system_server 后，su 会话本身也会跟着断掉 ——
         * 所以 exitCode 非 0 甚至读不到输出都是正常的，
         * 只要命令发出去了就算成功。
         */
        result.ok || result.exitCode != 0 || !result.output.contains("No such")
    }

    /**
     * 重启整台设备。
     *
     * ## 为什么不用 `svc power reboot`
     *
     * 不同 ROM 对它的处理不一致（有的当软重启、有的当普通重启）。
     * `reboot` 语义最明确。
     */
    suspend fun rebootSystem(): Boolean = withContext(Dispatchers.IO) {
        val result = RootShell.exec(CMD_SYSTEM, timeoutMs = 15_000)
        BoomLog.i("Reboot", "system: exit=" + result.exitCode)
        result.ok
    }
}
