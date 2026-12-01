package com.hyperboom.diag

import com.hyperboom.core.BoomLog
import com.hyperboom.core.DebugTrace
import com.hyperboom.core.LogMaintenance
import java.io.File

/** Synthetic log files only. Never points at app data or clears the user's
 * actual logs. CLI probe has no Activity, service, display or input operation.
 */
object LogClearProbeMain {
    @JvmStatic fun main(args: Array<String>) {
        try {
            require(args.size == 1 && args[0].contains("log-clear-fixture")) { "isolated fixture path required" }
            val root = File(args[0]).apply { check(isDirectory || mkdirs()) }
            val logs = File(root,"logs").apply { mkdirs() }
            BoomLog.appFilesDir = root
            DebugTrace.appFilesDir = root
            BoomLog.applyLevel(1)
            DebugTrace.setEnabled(true)
            val preserved = File(root,"logs-export").apply { mkdirs() }
            File(preserved,"exported.txt").writeText("preserve-export")
            File(root,"settings.fixture").writeText("preserve-config")
            File(logs,"det.onnx").writeText("preserve-model")
            File(logs,"boom-20260101.log").writeText("old-runtime")
            File(logs,"debug-20260101.log.old").writeText("old-debug")
            repeat(1000) { DebugTrace.event("FIXTURE", "pre-clear-marker-$it") }
            repeat(50) { BoomLog.i("FIXTURE", "old-runtime-marker-$it") }
            BoomLog.flush()
            val result = LogMaintenance.clearAll()
            check(result.ok) { "clear returned partial failure" }
            // A finite queue-drain check, not polling or an app background loop.
            Thread.sleep(250)
            check(File(preserved,"exported.txt").readText()=="preserve-export")
            check(File(root,"settings.fixture").readText()=="preserve-config")
            check(File(logs,"det.onnx").readText()=="preserve-model")
            check(!File(logs,"boom-20260101.log").exists())
            check(!File(logs,"debug-20260101.log.old").exists())
            check(BoomLog.snapshot().none { it.contains("old-runtime-marker") })
            check(DebugTrace.snapshot().none { it.contains("pre-clear-marker") })
            val remaining=logs.listFiles().orEmpty().filter{it.extension=="log"||it.name.endsWith(".log.old")}
            check(remaining.none { it.readText().contains("pre-clear-marker") || it.readText().contains("old-runtime-marker") })
            BoomLog.i("FIXTURE","post-clear-marker")
            BoomLog.flush()
            check(BoomLog.snapshot().any { it.contains("post-clear-marker") })
            check(BoomLog.currentLevel()==1 && DebugTrace.enabled)
            println("LOG_CLEAR_PROBE_PASS checks=12 queue=1000 no_gui=true user_logs_untouched=true")
            System.out.flush()
            Runtime.getRuntime().halt(0)
        } catch(error:Throwable) {
            System.err.println("LOG_CLEAR_PROBE_FAILED ${error.javaClass.simpleName}: ${error.message}")
            error.printStackTrace();System.err.flush();Runtime.getRuntime().halt(1)
        }
    }
}
