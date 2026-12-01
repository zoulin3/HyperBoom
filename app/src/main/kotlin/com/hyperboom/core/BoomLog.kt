package com.hyperboom.core

import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale

/**
 * 统一日志。
 *
 * 设计取舍：
 * - 内存里保留最近 [CAPACITY] 条，供「诊断 → 运行日志」直接展示；
 * - 同时按天落到 files/logs/boom-yyyyMMdd.log，天级别文件最多留 [KEEP_DAYS] 天；
 * - 所有写盘动作都在锁内且做异常吞掉 —— 记日志本身绝不能把业务搞崩。
 */
object BoomLog {

    private const val TAG = "HyperBoom"
    private const val CAPACITY = 400

    /** 调试模式下运行日志也要多留一些，否则刚翻两页就被冲掉。 */
    private const val DEBUG_CAPACITY = 3000
    private const val KEEP_DAYS = 3
    private const val MAX_FILE_BYTES = 512 * 1024L

    /*
     * ==================== 日志输出级别 ====================
     *
     * 0 = 关闭（什么都不记，连 logcat 都不打）；
     * 1 = 调试模式（D/I/W/E 全记）；
     * 2 = 仅报错（只记 W/E）。
     *
     * 这是**进程级**开关：应用启动时从 prefs 读一次，设置页改完立刻生效。
     * 关闭时不写 logcat 也值得做 —— 它同样有开销，且不需要时只会刷屏。
     */
    @Volatile
    private var level = 0

    /** 设置页改级别时调用。 */
    fun applyLevel(value: Int) {
        level = value.coerceIn(0, 2)
    }

    fun currentLevel(): Int = level

    /** 本条是否应该记录。 */
    private fun shouldRecord(entryLevel: String): Boolean = when (level) {
        0 -> false
        2 -> entryLevel == "E" || entryLevel == "W"
        else -> true
    }

    private val timeFormat = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    private val dayFormat = SimpleDateFormat("yyyyMMdd", Locale.US)
    private val memory = Collections.synchronizedList(ArrayDeque<Entry>())
    private val fileLock = Any()

    data class Entry(val at: Long, val level: String, val tag: String, val message: String) {
        fun format(): String = "${timeFormat.format(Date(at))} ${level}/${tag}: $message"
    }

    fun d(tag: String, message: String) = write("D", tag, message)

    fun i(tag: String, message: String) = write("I", tag, message)

    fun w(tag: String, message: String, error: Throwable? = null) =
        write("W", tag, message + (error?.let { " | " + it.stackTraceToString() } ?: ""))

    fun e(tag: String, message: String, error: Throwable? = null) =
        write("E", tag, message + (error?.let { " | " + it.stackTraceToString() } ?: ""))

    private fun write(level: String, tag: String, message: String) {
        /* 级别过滤放在最前面：关掉时不产生任何 Entry、不碰磁盘、不打 logcat。 */
        if (!shouldRecord(level)) return
        synchronized(fileLock) {
            val entry = Entry(System.currentTimeMillis(), level, tag, message)
            /*
             * 不能用 addLast / removeFirst：这两个是 Java 21 的 SequencedCollection
             * 默认方法，Android 上要求 API 35，而 minSdk 是 34。
             * 在 Android 14（API 34）上会抛 NoSuchMethodError —— 而这是日志入口，
             * 等于任何一条日志都能把进程打崩。
             */
            memory.add(entry)
            val capacity = if (DebugTrace.enabled) DEBUG_CAPACITY else CAPACITY
            while (memory.size > capacity) memory.removeAt(0)
            when (level) {
                "E" -> Log.e(TAG, "[$tag] $message")
                "W" -> Log.w(TAG, "[$tag] $message")
                "I" -> Log.i(TAG, "[$tag] $message")
                else -> Log.d(TAG, "[$tag] $message")
            }
            // 调试模式：把运行时日志也镜像进调试日志。
            // 这样"诊断 → 调试日志"一处就能看到全部，不用在两个页面之间对照。
            DebugTrace.event("Boom/$level", "$tag: $message")
            appendToFile(entry)
        }
    }

    /*
     * ==================== 落盘策略：批量、低频 ====================
     *
     * ## 旧实现为什么耗电
     * 每写一条日志就 `appendText` 一次 —— 那是一次 open + write + close，
     * 外加 `pruneOldFiles` 里的 `listFiles()` 目录遍历。
     * 浮层交互期间（拖选、挤压动画）日志量不小，
     * 等于在主线程之外不停地做文件 IO，实测是明显的耗电与卡顿来源。
     *
     * ## 现在
     * 1. 日志先进内存缓冲，**攒够 [FLUSH_EVERY] 条**才落盘一次；
     * 2. 目录清理改为**每 [PRUNE_INTERVAL_MS] 才做一次**，不再每条都扫；
     * 3. 两个动作都在 [flushLock] 里做，避免并发 open 同一个文件。
     *
     * 内存里始终保留最近的 [CAPACITY] 条（诊断页照旧能看），
     * 所以"降频"不影响排障，只是不再每条都碰磁盘。
     */
    private const val FLUSH_EVERY = 24
    private const val PRUNE_INTERVAL_MS = 6L * 3600 * 1000

    private val pending = ArrayList<String>(FLUSH_EVERY)
    private var lastPruneAt = 0L

    private fun appendToFile(entry: Entry) {
        val line = entry.format()
        synchronized(fileLock) {
            pending.add(line)
            if (pending.size < FLUSH_EVERY) return
            flushLocked()
        }
    }

    /** 把缓冲写入磁盘。调用方必须持有 [fileLock]。 */
    private fun flushLocked() {
        if (pending.isEmpty()) return
        runCatching {
            val dir = logDir() ?: return
            val file = File(dir, "boom-${dayFormat.format(Date())}.log")
            if (file.exists() && file.length() > MAX_FILE_BYTES) {
                file.renameTo(File(dir, file.name + ".old"))
            }
            file.appendText(pending.joinToString("\n") + "\n")
            pending.clear()

            /* 目录清理降频：每 6 小时一次足够，不必每条都扫。 */
            val now = System.currentTimeMillis()
            if (now - lastPruneAt > PRUNE_INTERVAL_MS) {
                lastPruneAt = now
                pruneOldFiles(dir)
            }
        }
    }

    /** 主动把缓冲刷盘（崩溃前、诊断页导出时用）。 */
    fun flush() {
        synchronized(fileLock) { flushLocked() }
    }

    private fun pruneOldFiles(dir: File) {
        val cutoff = System.currentTimeMillis() - KEEP_DAYS * 24L * 3600 * 1000
        dir.listFiles()?.forEach { file ->
            if (file.isFile && file.lastModified() < cutoff) file.delete()
        }
    }

    private var cachedDir: File? = null

    private fun logDir(): File? {
        cachedDir?.let { return it }
        val base = appFilesDir ?: return null
        val dir = File(base, "logs")
        if (!dir.exists()) dir.mkdirs()
        cachedDir = dir
        return dir
    }

    /** Application 启动时注入，避免 core 层反向依赖 Application。 */
    @Volatile
    var appFilesDir: File? = null

    /** 供诊断页读取：从旧到新。 */
    fun snapshot(limit: Int = CAPACITY): List<String> =
        synchronized(memory) { memory.takeLast(limit).map { it.format() } }

    /** Explicit UI action only; pending buffered lines must not return after clear. */
    fun clear(): LogClearPolicy.Result = synchronized(fileLock) {
        synchronized(memory) { memory.clear() }
        pending.clear()
        LogClearPolicy.clear(logDir(), "boom")
    }
}
