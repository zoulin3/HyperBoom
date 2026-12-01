package com.hyperboom.core

import java.io.File
import java.util.concurrent.atomic.AtomicLong

/** Narrow file ownership: no recursion, exported files, reports, models or
 * credentials. Matching a prefix alone is not enough to delete a file.
 */
object LogClearPolicy {
    data class Result(val deleted: Int = 0, val failed: Int = 0) {
        val ok: Boolean get() = failed == 0
        operator fun plus(other: Result) = Result(deleted + other.deleted, failed + other.failed)
    }
    fun owns(name: String, prefix: String): Boolean =
        prefix in setOf("boom", "debug") && name.startsWith("$prefix-") &&
            (name.endsWith(".log") || name.endsWith(".log.old"))

    fun clear(directory: File?, prefix: String): Result {
        if (directory == null || !directory.exists()) return Result()
        if (!directory.isDirectory) return Result(failed = 1)
        val files = directory.listFiles() ?: return Result(failed = 1)
        var deleted = 0
        var failed = 0
        for (file in files) {
            if (!file.isFile || !owns(file.name, prefix)) continue
            if (runCatching { file.delete() }.getOrDefault(false)) deleted++ else failed++
        }
        return Result(deleted, failed)
    }
}

/** A queued write from before clear must not resurrect yesterday's log file. */
class LogWriteGeneration {
    private val generation = AtomicLong(0)
    fun current(): Long = generation.get()
    fun accepts(ticket: Long): Boolean = generation.get() == ticket
    fun invalidate(): Long = generation.incrementAndGet()
}
