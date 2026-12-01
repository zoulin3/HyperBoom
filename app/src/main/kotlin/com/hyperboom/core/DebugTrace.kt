package com.hyperboom.core

import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * 调试模式日志（诊断 → 调试模式）。
 *
 * ## 与 [BoomLog] 的分工
 * - [BoomLog]：正常运行时也留的轻量日志，内存 400 条 + 攒批落盘，用来回答"刚才发生了什么"。
 * - [DebugTrace]：只在调试模式开启后工作，把**能拿到的一切**都记下来 ——
 *   无障碍事件、屏幕状态、选词、弹窗、系统 Selection handles 的间接证据、触摸原始值、
 *   取词链路每一步。目的是"开着调试模式复现一次，日志里就能看到完整现场"。
 *
 * ## 为什么单独一套，而不是把 BoomLog 容量调大
 * 1. 量级不同：无障碍事件每秒可能几十条，长期记录会明显增加 IO 与耗电，
 *    所以必须由开关显式开启，默认零开销（[enabled] 为 false 时连字符串都不拼）。
 * 2. 落盘策略不同：调试要"每条立即落盘"，页面刷新时不能丢最后几条；
 *    BoomLog 是攒 24 条才写一次，现场常常差最后几行。
 * 3. 文件要能整份拿出来：调试文件单独存放，诊断页可直接查看/分享。
 *
 * ## 线程模型
 * 调用的地方很多（无障碍主线程、evdev 读线程、UI 线程、hook 线程），
 * 所以这里只做「拼字符串 + 进内存环形缓冲 + 投递到单线程队列」，
 * 真正的文件 IO 全在 [writer] 单线程按提交顺序执行，不阻塞任何调用方。
 * 任何异常都被吞掉 —— 记日志本身绝不能影响业务。
 */
object DebugTrace {

    private const val TAG = "HB-Debug"

    /** 内存里保留的条数，供页面实时查看。 */
    private const val MEMORY_CAPACITY = 6000

    /** 单天文件上限，超过就把当天文件改名成 .old 重新写。 */
    private const val MAX_FILE_BYTES = 8L * 1024 * 1024

    /** 调试日志保留天数。 */
    private const val KEEP_DAYS = 3

    private const val MAX_READ_CHARS = 400_000

    private const val PRUNE_INTERVAL_MS = 30 * 60 * 1000L

    /** 开关。关闭时不拼接任何字符串，调用方可以放心地在热路径里调用 [event]。 */
    @Volatile
    var enabled: Boolean = false
        private set

    /** Application 启动时注入，避免 core 层反向依赖 Application。 */
    @Volatile
    var appFilesDir: File? = null

    private val timeFormat = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    }

    private val dayFormat = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("yyyyMMdd", Locale.US)
    }

    private val memoryLock = Any()
    private val memory = ArrayList<String>(MEMORY_CAPACITY)

    private val writeLock = Any()
    private val writeGeneration = LogWriteGeneration()
    private var lastPruneAt = 0L

    private val writer = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "hb-debug-trace").apply { isDaemon = true }
    }

    private val sequence = AtomicLong(0)
    private val writtenCount = AtomicLong(0)
    private val failedCount = AtomicLong(0)
    private val droppedCount = AtomicLong(0)

    /** 记录一条调试日志（开关关闭时直接返回，零成本）。 */
    fun event(category: String, message: String) {
        if (!enabled) return
        append(category, message)
    }

    /** 不加开关判断的写入，用于开关切换本身需要留痕的场合。 */
    fun append(category: String, message: String) {
        val ticket = writeGeneration.current()
        val now = System.currentTimeMillis()
        val stamp = runCatching { timeFormat.get()?.format(Date(now)) }.getOrNull() ?: now.toString()
        val line = buildString {
            append(stamp)
            append(" #").append(sequence.incrementAndGet())
            append(' ').append(category.uppercase(Locale.US)).append(": ")
            append(message)
        }
        synchronized(memoryLock) {
            if (!writeGeneration.accepts(ticket)) return
            memory += line
            if (memory.size > MEMORY_CAPACITY) {
                memory.subList(0, memory.size - MEMORY_CAPACITY).clear()
            }
        }
        if (!enabled) return
        runCatching {
            writer.execute { runCatching { writeToFile(line, ticket) }.onFailure { failedCount.incrementAndGet() } }
        }.onFailure { droppedCount.incrementAndGet() }
    }

    /** 开关切换：留一条边界记录，方便确认从哪一刻开始有完整现场。 */
    fun setEnabled(value: Boolean) {
        if (enabled == value) return
        enabled = value
        append("DEBUG", "调试模式${if (value) "开启" else "关闭"} pid=${android.os.Process.myPid()}")
        Log.i(TAG, "debug mode ${if (value) "on" else "off"}")
    }

    fun isEnabled(): Boolean = enabled

    /** 内存中的最近若干条（从旧到新）。 */
    fun snapshot(limit: Int = 2000): List<String> = synchronized(memoryLock) {
        if (limit <= 0) memory.toList() else memory.takeLast(limit)
    }

    fun count(): Int = synchronized(memoryLock) { memory.size }

    /**
     * 读已经落盘的完整日志（按天文件从旧到新拼接，只保留最后 [MAX_READ_CHARS] 字符）。
     * 用于"查看完整日志"：内存只有最近几条，翻旧现场必须读文件。
     */
    fun readFileTail(maxChars: Int = MAX_READ_CHARS): String = runCatching {
        synchronized(writeLock) {
            val dir = logDir()
            if (dir == null) {
                "（调试日志目录不可用）"
            } else {
                val files = dir.listFiles { file: File ->
                    file.isFile && file.name.startsWith("debug-") &&
                        (file.name.endsWith(".log") || file.name.endsWith(".log.old"))
                }?.sortedBy { it.name }.orEmpty()
                if (files.isEmpty()) {
                    "（还没有落盘的调试日志）"
                } else {
                    val text = buildString {
                        files.forEach { file ->
                            append("---- ").append(file.name).append(" (").append(file.length()).append(" B) ----\n")
                            append(runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("（读取失败）"))
                            if (!endsWith("\n")) append('\n')
                        }
                    }
                    if (text.length > maxChars) text.takeLast(maxChars) else text
                }
            }
        }
    }.getOrElse { "读取调试日志失败：" + it.javaClass.simpleName }

    /** 诊断页展示的一行摘要。 */
    fun statistics(): String = runCatching {
        val files = logDir()?.listFiles { file: File ->
            file.isFile && file.name.startsWith("debug-") && file.name.endsWith(".log")
        }.orEmpty()
        buildString {
            append(if (enabled) "调试模式已开启" else "调试模式未开启")
            append(" · 内存 ").append(count()).append(" 条")
            append(" · 已落盘 ").append(files.size).append(" 个文件/").append(files.sumOf { it.length() } / 1024).append(" KB")
            if (droppedCount.get() > 0) append(" · 丢弃 ").append(droppedCount.get())
            if (failedCount.get() > 0) append(" · 写失败 ").append(failedCount.get())
        }
    }.getOrDefault("调试日志统计不可用")

    /** Clear only runtime/debug files, while invalidating queued pre-clear writes. */
    fun clear(): LogClearPolicy.Result {
        val result = synchronized(writeLock) {
            writeGeneration.invalidate()
            synchronized(memoryLock) { memory.clear(); sequence.set(0) }
            writtenCount.set(0)
            failedCount.set(0)
            droppedCount.set(0)
            LogClearPolicy.clear(logDir(), "debug")
        }
        if (enabled) append("DEBUG", "调试日志已清空")
        return result
    }

    private fun logDir(): File? {
        val base = appFilesDir ?: return null
        val dir = File(base, "logs")
        if (!dir.exists()) runCatching { dir.mkdirs() }
        return dir
    }

    private fun writeToFile(line: String, ticket: Long) {
        synchronized(writeLock) {
            if (!writeGeneration.accepts(ticket)) return
            val dir = logDir() ?: return
            val file = File(dir, "debug-${dayFormat.get()?.format(Date()) ?: "unknown"}.log")
            if (file.exists() && file.length() > MAX_FILE_BYTES) {
                runCatching { file.renameTo(File(dir, file.name + ".old")) }
            }
            file.appendText(line + "\n", Charsets.UTF_8)
            writtenCount.incrementAndGet()
            val now = System.currentTimeMillis()
            if (now - lastPruneAt > PRUNE_INTERVAL_MS) {
                lastPruneAt = now
                pruneOldFiles(dir)
            }
        }
    }

    private fun pruneOldFiles(dir: File) {
        val cutoff = System.currentTimeMillis() - KEEP_DAYS * 24L * 3600 * 1000
        runCatching {
            dir.listFiles()?.forEach { file ->
                if (file.isFile && file.lastModified() < cutoff) file.delete()
            }
        }
    }
}
