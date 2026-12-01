package com.hyperboom.core

import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class LogClearPolicyTest {
    private fun fixture(block:(File)->Unit) {
        val root=Files.createTempDirectory("hb-log-policy-").toFile()
        try { block(root) } finally { root.deleteRecursively() }
    }
    @Test fun onlyKnownLogPrefixesAndExtensionsAreOwned() {
        assertTrue(LogClearPolicy.owns("boom-20261103.log","boom"))
        assertTrue(LogClearPolicy.owns("debug-20261103.log.old","debug"))
        assertFalse(LogClearPolicy.owns("debug-secret.txt","debug"))
        assertFalse(LogClearPolicy.owns("model.onnx","debug"))
        assertFalse(LogClearPolicy.owns("boom-20261103.log","debug"))
        assertFalse(LogClearPolicy.owns("other-20261103.log","other"))
    }
    @Test fun runtimeAndRotationFilesRemovedButDebugPreserved() = fixture { root ->
        listOf("boom-20261103.log","boom-20261103.log.old","debug-20261103.log").forEach { File(root,it).writeText("fixture") }
        val result=LogClearPolicy.clear(root,"boom")
        assertTrue(result.ok);assertEquals(2,result.deleted)
        assertTrue(File(root,"debug-20261103.log").isFile)
    }
    @Test fun debugAndRotationFilesRemovedButReportsPreserved() = fixture { root ->
        listOf("debug-20261102.log","debug-20261103.log.old","crash.txt","boom-20261103.log").forEach { File(root,it).writeText("fixture") }
        val result=LogClearPolicy.clear(root,"debug")
        assertEquals(2,result.deleted);assertTrue(result.ok)
        assertTrue(File(root,"crash.txt").isFile);assertTrue(File(root,"boom-20261103.log").isFile)
    }
    @Test fun exportedFilesModelsAndSubdirectoriesAreNeverCleared() = fixture { root ->
        val export=File(root,"logs-export").apply{mkdirs()}
        val file=File(export,"hyperboom-debug-20261103.txt").apply{writeText("keep")}
        File(root,"det.onnx").writeText("keep")
        val nested=File(root,"debug-folder.log").apply{mkdirs()}
        File(nested,"debug-test.log").writeText("keep")
        val result=LogClearPolicy.clear(root,"debug")
        assertEquals(0,result.deleted);assertTrue(file.isFile)
        assertTrue(File(root,"det.onnx").isFile);assertTrue(File(nested,"debug-test.log").isFile)
    }
    @Test fun noFilesIsSuccessfulAndIdempotent() = fixture { root ->
        assertTrue(LogClearPolicy.clear(root,"boom").ok)
        assertEquals(LogClearPolicy.Result(),LogClearPolicy.clear(root,"boom"))
    }
    @Test fun absentDirectoryDoesNotDeleteAnything() {
        assertEquals(LogClearPolicy.Result(),LogClearPolicy.clear(null,"debug"))
    }
    @Test fun aFileInPlaceOfDirectoryIsReportedNotOverwritten() = fixture { root ->
        val file=File(root,"fixture").apply{writeText("keep")}
        assertFalse(LogClearPolicy.clear(file,"boom").ok);assertEquals("keep",file.readText())
    }
    @Test fun combinedResultDoesNotPretendPartialFailureSucceeded() {
        val result=LogClearPolicy.Result(2,0)+LogClearPolicy.Result(3,1)
        assertFalse(result.ok);assertEquals(5,result.deleted);assertEquals(1,result.failed)
    }
    @Test fun queuedWriteBeforeClearIsRejectedEvenWhenItRunsLater() {
        val generation=LogWriteGeneration();val queued=generation.current()
        generation.invalidate();assertFalse(generation.accepts(queued))
    }
    @Test fun newEventsAfterClearStillHaveValidWriteOwner() {
        val generation=LogWriteGeneration();generation.invalidate()
        assertTrue(generation.accepts(generation.current()))
    }
    @Test fun repeatedClearCannotReplayEarlierQueueGenerations() {
        val generation=LogWriteGeneration();val old=generation.current()
        repeat(100){generation.invalidate()}
        assertFalse(generation.accepts(old));assertTrue(generation.accepts(generation.current()))
    }
}
