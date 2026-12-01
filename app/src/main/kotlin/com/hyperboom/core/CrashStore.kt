package com.hyperboom.core

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 崩溃记录。
 *
 * 记录的是「本进程内的未捕获异常」，因此只能覆盖 Java/Kotlin 崩溃，
 * 原生崩溃（SIGSEGV 等）由系统 tombstone 负责，这一层不做。
 * 每条记录包含时间、线程、完整堆栈与当时的设备快照，供「问题反馈」直接粘贴。
 */
object CrashStore {

    private const val MAX_RECORDS = 20
    private const val MAX_FILE_BYTES = 256 * 1024L
    private val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    private fun dir(): File? {
        val base = BoomLog.appFilesDir ?: return null
        val d = File(base, "crash")
        if (!d.exists()) d.mkdirs()
        return d
    }

    private fun file(): File? = dir()?.let { File(it, "crashes.txt") }

    /** 安装全局兜底：只记录，不吞异常，交回系统默认处理器。 */
    fun install(previous: Thread.UncaughtExceptionHandler?) {
        val fallback = previous ?: Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { record(thread, error) }
            fallback?.uncaughtException(thread, error)
        }
    }

    fun record(thread: Thread, error: Throwable) {
        val text = buildString {
            appendLine("========== ${stamp.format(Date())} ==========")
            appendLine("thread: ${thread.name}  pid: ${android.os.Process.myPid()}")
            appendLine("device: ${DeviceInfo.summaryLine()}")
            appendLine("app: ${DeviceInfo.appVersionLine()}")
            appendLine(error.stackTraceToString())
        }
        BoomLog.e("Crash", "uncaught on ${thread.name}: ${error.javaClass.name}: ${error.message}")
        val f = file() ?: return
        synchronized(this) {
            if (f.exists() && f.length() > MAX_FILE_BYTES) f.delete()
            f.appendText(text)
            trim(f)
        }
    }

    private fun trim(f: File) {
        val blocks = f.readText().split("========== ").filter { it.isNotBlank() }
        if (blocks.size <= MAX_RECORDS) return
        val kept = blocks.takeLast(MAX_RECORDS)
        f.writeText(kept.joinToString("") { "========== $it" })
    }

    fun entries(): List<String> {
        val f = file() ?: return emptyList()
        if (!f.exists()) return emptyList()
        return f.readText()
            .split(Regex("(?=^========== )", RegexOption.MULTILINE))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .reversed()
    }

    fun latest(): String? = entries().firstOrNull()

    fun clear() {
        file()?.delete()
    }
}
