package com.hyperboom.core

import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

/**
 * 极薄的 root 执行层。
 *
 * 只做一件事：把命令交给 `su` 跑，带回 stdout。所有调用都带超时，
 * 避免 su 弹授权框或卡死时把调用线程拖住。
 */
object RootShell {

    /**
     * su 的候选路径。
     *
     * KernelSU 把 su 放在 `/system/bin/su`（overlay 提供），
     * Magisk 也在这里；APatch 可能只有 `/data/adb/ksu/bin/su`。
     * 按顺序取第一个**当前进程可执行**的。
     */
    /**
     * 当前进程能执行的 su 路径。
     *
     * 供其它需要自己起 su 的地方（触摸监听、root 节点树、daemon 拉起）复用，
     * 避免各处都写 `ProcessBuilder("su", ...)` —— 那个写法在新包名下会被
     * exec 阶段拒绝（error=13）。
     */
    fun suPath(): String =
        SU_CANDIDATES.firstOrNull { java.io.File(it).canExecute() } ?: "su"

    private val SU_CANDIDATES = listOf(
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/data/adb/ksu/bin/su",
        "/debug_ramdisk/su",
    )

    data class Result(val ok: Boolean, val output: String, val exitCode: Int)

    /**
     * 可用性缓存，**必须带过期时间**。
     *
     * 旧实现只缓存布尔量、永不过期：
     * - 用户中途授予/撤销 root 后，本进程一直用旧结论；
     * - 更常见的是**开机后第一次查询失败**（su 授权框还没弹出来，
     *   或者刚开机时 su 守护进程还没就绪），于是整个进程生命周期里
     *   `isAvailable()` 都是 false —— 触摸监听永远起不来，
     *   用户必须重启应用甚至开关一次悬浮球才会重新走一遍判定。
     *   这正好对应"重开软件要开关一次悬浮球才能用"的现象。
     */
    @Volatile
    private var cachedAvailable: Boolean? = null

    @Volatile
    private var cachedAt: Long = 0L

    private const val CACHE_TTL_MS = 15_000L

    fun isAvailable(force: Boolean = false): Boolean {
        val now = System.currentTimeMillis()
        val cached = cachedAvailable
        if (!force && cached != null && now - cachedAt < CACHE_TTL_MS) return cached
        val result = exec("id -u", timeoutMs = 4000)
        val available = result.ok && result.output.trim() == "0"
        cachedAvailable = available
        cachedAt = now
        BoomLog.i("Root", "su available=$available")
        return available
    }

    /** 授权状态变化后立刻失效缓存（用户手动点了"重新检测"）。 */
    fun invalidate() {
        cachedAvailable = null
        cachedAt = 0L
    }

    fun exec(command: String, timeoutMs: Long = 8000): Result {
        var process: Process? = null
        return try {
            /*
             * 用**绝对路径**调 su。
             *
             * 实测（包名改成 com.hyperboom 之后）`ProcessBuilder("su")` 直接抛
             * `IOException: Cannot run program "su": error=13, Permission denied`：
             * 这是 exec 阶段被拒，不是授权框被拒 —— 应用进程的 PATH 里
             * `/system/bin` 虽然存在，但某些 ROM 对「按名字 exec su」额外做了拦截，
             * 而明确指定路径时放行。改成绝对路径后即可正常启动。
             *
             * 三条候选路径按顺序试，都不行才报错。
             */
            val suPath = SU_CANDIDATES.firstOrNull { java.io.File(it).canExecute() }
                ?: "su"
            process = ProcessBuilder(suPath, "-c", command)
                .redirectErrorStream(true)
                .start()
            val output = StringBuilder()
            // 必须先把 stdout 读完再 waitFor：命令输出超过管道缓冲时，
            // 反过来等退出会互锁。
            /*
             * 读 stdout 必须带**总时长**上限。
             *
             * `su` 弹授权框时进程不退出也不输出，reader.read() 会永久阻塞。
             * 旧实现把这个读循环放在 waitFor 之前、且没有任何时限，
             * 一旦用户没点授权框，调用线程就永久卡死 ——
             * 而这个线程可能是主线程（A11yLock.lock 从 UI 触发），
             * 于是整个界面卡住、后续所有取词也都排队等着。
             *
             * 这里用"读超时"控制：每次 read 之前检查累计耗时，超了就中止。
             * 用 available() 做非阻塞探测，避免 read 本身阻塞。
             */
            val deadline = System.currentTimeMillis() + timeoutMs
            val reader = BufferedReader(InputStreamReader(process.inputStream))
            val buffer = CharArray(4096)
            var idleSpins = 0
            while (true) {
                while (reader.ready()) {
                    val read = reader.read(buffer)
                    if (read <= 0) break
                    output.append(buffer, 0, read)
                    idleSpins = 0
                }
                if (!process.isAlive) {
                    // 进程已退出：把残留缓冲读干净。
                    while (reader.ready()) {
                        val read = reader.read(buffer)
                        if (read <= 0) break
                        output.append(buffer, 0, read)
                    }
                    break
                }
                if (System.currentTimeMillis() > deadline) {
                    runCatching { process.destroyForcibly() }
                    return Result(false, output.toString() + "\n<read timeout>", -1)
                }
                idleSpins++
                if (idleSpins % 50 == 0 && idleSpins > 0) {
                    BoomLog.w("Root", "slow command still running: ${command.take(60)}")
                }
                Thread.sleep(20)
            }
            runCatching { reader.close() }
            val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                Result(false, output.toString() + "\n<timeout>", -1)
            } else {
                Result(process.exitValue() == 0, output.toString(), process.exitValue())
            }
        } catch (t: Throwable) {
            BoomLog.w("Root", "exec failed: $command", t)
            runCatching { process?.destroyForcibly() }
            Result(false, t.message ?: "exec failed", -1)
        }
    }

    /**
     * 往 root shell 里写临时脚本再执行，避免引号地狱。
     *
     * ## 文件名必须唯一
     * 旧实现固定写 `tmp-cmd.sh`。A11yLock.lock / unlock / healIfNeeded
     * 三个入口都可能同时被触发（用户点开关 + 服务自愈同时发生），
     * 后写的把先写的覆盖掉，于是执行到一半的脚本被换成另一份内容 ——
     * 表现为"点了锁定，结果无障碍反而被解锁了"。
     */
    fun execScript(script: String, timeoutMs: Long = 8000): Result {
        val dir = BoomLog.appFilesDir ?: return Result(false, "no files dir", -1)
        return try {
            val file = File(dir, "tmp-cmd-${System.nanoTime()}-${Thread.currentThread().id}.sh")
            file.writeText(script)
            val result = exec("sh ${file.absolutePath}", timeoutMs)
            file.delete()
            result
        } catch (t: Throwable) {
            Result(false, t.message ?: "script failed", -1)
        }
    }
}
