package com.hyperboom.core

import android.content.Context
import java.io.File

/**
 * 取消当前触摸流，让系统选择器（胶囊菜单）没机会弹出来。
 *
 * ## 为什么需要
 *
 * 长按选中文字时，系统会自己弹一个浮动菜单（ActionMode / FloatingToolbar）。
 * 我们的面板也会同时弹出，于是屏幕上出现**两套 UI**。
 *
 * 系统菜单是**独立窗口**，一旦创建就只能 `finish()`，从外面碰不到。
 * 唯一有效的办法是抢在它创建之前把当前触摸流取消掉 —— 宿主 View 收到
 * `ACTION_CANCEL`，它内部的长按/选区逻辑被打断，菜单就不会出现。
 *
 * ## 怎么做
 *
 * `InputManager.cancelCurrentTouch()` 是隐藏方法，本机 hiddenapi 状态
 * 为 BLOCKED，反射一定失败。所以走 root：`service call input <transaction>`。
 *
 * ## transaction code 为什么不写死
 *
 * 它是 `IInputManager$Stub.TRANSACTION_cancelCurrentTouch` 的常量值，
 * 不同 ROM / 版本会变（本机实测 71）。写死会调用到别的方法。
 *
 * ## ⚠️ 三条血泪教训（都是实测踩出来的）
 *
 * ### 1. 绝对不能和取词共用 su 通道
 *
 * 最早这里用 `RootShell.exec()`，而 RootShell 有 4 秒读超时 ——
 * 一旦 `service call` 在 system_server 繁忙时阻塞被强杀，
 * **同一时刻 root 取词进程的 UiAutomation 会话会残留没释放**，
 * 之后新的取词进程连上来就是 `UiAutomationService ... already registered!`，
 * 取词全线失败（`reason=session_unavailable`）。
 * 所以这里**单独起短命进程**，不碰 RootShell 的通道。
 *
 * ### 2. 解析必须流式，不能 readText() 全读
 *
 * `dexdump -d framework.jar` 输出 **1151 万行**。原来用 `readText()`
 * 全读进内存再 `lineSequence().toList()`，实测 1.1 秒还解析失败
 * （日志里 `parsed=false`，白跑一趟最后用兜底值）。
 * 现在逐行读、命中就 `destroy` 掉进程，正常几十毫秒结束。
 *
 * ### 3. 解析结果必须落盘 + 启动预热
 *
 * 懒解析意味着**第一次长按**才付出解析代价，用户感受到的就是卡。
 * 现在：
 * - 解析结果写进私有文件，ROM 不变就一直命中，冷启动也零代价；
 * - [prewarm] 在服务启动时后台跑，永远不在用户手势的关键路径上。
 */
object TouchCanceller {

    /** 仅在解析失败且无缓存时兜底。本机实测值。 */
    private const val FALLBACK_CODE = 71

    private const val CACHE_FILE = "touch_cancel_code.txt"

    @Volatile
    private var resolvedCode: Int = -1

    @Volatile
    private var resolveAttempted = false

    /**
     * 预热：解析（或读缓存）transaction code。
     *
     * **必须在后台线程调用**，服务启动时调一次即可。
     * 之后用户长按时 [cancelCurrentTouch] 直接命中缓存，零延迟。
     */
    fun prewarm(context: Context) {
        runCatching { ensureCode(context.applicationContext) }
    }

    /**
     * 取消当前触摸流。
     *
     * **必须在后台线程调用**（`Dispatchers.IO`）。虽然解析已预热、
     * 取消本身只要几十毫秒，但它会起独立进程，仍是阻塞 IO。
     */
    fun cancelCurrentTouch(context: Context? = null): Boolean {
        val code = ensureCode(context) ?: return false
        return runCatching {
            /*
             * 独立起一个 su，不走 RootShell：
             * - 用 ProcessBuilder 直接执行，自己控制等待时间；
             * - 无论成功失败都 destroy 掉，绝不复用别人的会话。
             */
            val process = ProcessBuilder(
                RootShell.suPath(), "-c",
                "service call input $code",
            ).redirectErrorStream(true).start()

            val output = runCatching {
                process.inputStream.bufferedReader().readText()
            }.getOrDefault("")

            /* 最多等 800ms；超时就杀掉，避免拖住任何东西。 */
            val finished = runCatching { process.waitFor(800, java.util.concurrent.TimeUnit.MILLISECONDS) }
                .getOrDefault(false)
            if (!finished) {
                runCatching { process.destroyForcibly() }
                BoomLog.d("TouchCancel", "timeout, killed")
                return@runCatching false
            }

            val ok = SUCCESS.containsMatchIn(output)
            BoomLog.i("TouchCancel", "service call input $code ok=$ok")
            ok
        }.getOrDefault(false)
    }

    /** 成功判定：状态字节必须是 0。`ffffffff` 是异常码，算失败。 */
    private val SUCCESS =
        Regex("Result:\\s*Parcel\\(\\s*(?:0x[0-9a-fA-F]+:\\s*)?00000000")

    /**
     * 取 transaction code：内存 → 磁盘缓存 → 解析。
     */
    private fun ensureCode(context: Context?): Int? {
        val cached = resolvedCode
        if (cached > 0) return cached
        if (resolveAttempted) return resolvedCode.takeIf { it > 0 }
        synchronized(this) {
            if (resolvedCode > 0) return resolvedCode
            if (resolveAttempted) return resolvedCode.takeIf { it > 0 }
            resolveAttempted = true

            val app = context ?: com.hyperboom.HyperBoomApp.appContext

            /* 1) 磁盘缓存：ROM 不变就永远有效，冷启动也零代价。 */
            val fromDisk = app?.let { readCache(it) }
            if (fromDisk != null && fromDisk > 0) {
                resolvedCode = fromDisk
                BoomLog.i("TouchCancel", "transaction=$fromDisk from cache")
                return fromDisk
            }

            /* 2) 现场解析。 */
            val parsed = parseFromFrameworkJar()
            resolvedCode = parsed ?: FALLBACK_CODE
            BoomLog.i("TouchCancel", "transaction=$resolvedCode parsed=" + (parsed != null))
            if (parsed != null && app != null) runCatching { writeCache(app, parsed) }
            return resolvedCode.takeIf { it > 0 }
        }
    }

    private fun cacheFile(context: Context): File =
        File(context.filesDir, CACHE_FILE)

    private fun readCache(context: Context): Int? = runCatching {
        val f = cacheFile(context)
        if (!f.isFile) return null
        f.readText().trim().toIntOrNull()?.takeIf { it > 0 }
    }.getOrNull()

    private fun writeCache(context: Context, code: Int) {
        runCatching { cacheFile(context).writeText(code.toString()) }
    }

    /**
     * 从 framework.jar 解析 `TRANSACTION_cancelCurrentTouch` 常量。
     *
     * ## 为什么流式
     *
     * `dexdump -d` 对 51MB 的 framework.jar 输出 1151 万行。
     * 原来 `readText()` 全读 → 内存爆炸式增长 + 1.1 秒 + 最后解析失败。
     *
     * 现在逐行 `readLine()`，一旦命中就立刻 `destroyForcibly()`
     * 掐掉管道，dexdump 会因 EPIPE 退出，不会把剩余行算完。
     */
    private fun parseFromFrameworkJar(): Int? {
        var process: Process? = null
        return runCatching {
            val dexDump = "/apex/com.android.art/bin/dexdump"
            process = ProcessBuilder(
                RootShell.suPath(), "-c",
                "if [ -x $dexDump ]; then $dexDump -d /system/framework/framework.jar; fi",
            ).redirectErrorStream(true).start()

            val reader = process!!.inputStream.bufferedReader()
            var found = -1
            var pending = 0
            while (true) {
                val line = reader.readLine() ?: break
                if (found > 0 && pending > 0) {
                    /* 命中字段后，往后最多再看 8 行找 value。 */
                    val m = VALUE.find(line)
                    if (m != null) {
                        found = m.groupValues[1].toIntOrNull() ?: found
                        break
                    }
                    pending--
                    continue
                }
                if (line.contains("TRANSACTION_cancelCurrentTouch")) {
                    found = 1
                    pending = 8
                }
            }
            found.takeIf { it > 0 }
        }.getOrNull().also {
            runCatching { process?.destroyForcibly() }
        }
    }

    private val VALUE = Regex("value\\s*:\\s*(\\d+)")
}
