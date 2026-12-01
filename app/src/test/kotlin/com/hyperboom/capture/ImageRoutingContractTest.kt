package com.hyperboom.capture

import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** Wiring checks complement executable geometry/selection tests; not a substitute for them. */
class ImageRoutingContractTest {
    private fun root(): File = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
        .first { File(it, "app/build.gradle.kts").isFile }
    private fun main(path: String) = File(root(), "app/src/main/kotlin/com/hyperboom/$path").readText()

    @Test fun allNodeEntrypointsApplyOneSelectionPolicy() {
        val helper = main("capture/root/RootNodeMain.kt")
        assertTrue(helper.contains("NodeCapturePolicy.select(blocks.map { it.node }, x, y, density)"))
        assertTrue(helper.contains("className = node.className"))
        assertTrue(helper.contains("description = node.contentDescription"))
        assertTrue(helper.contains(".put(\"node_origin\", nearest.node.origin)"))
        assertTrue(helper.contains(".put(\"ocr_kind\", if (image) \"image\" else \"region\")"))
    }
    @Test fun ordinaryDownDoesNotRunOcrOrCacheAnImageLabel() {
        val service = main("service/BoomRunService.kt")
        val prefetch = service.substringAfter("private fun prefetchRootNodes(").substringBefore("private fun takePrefetch(")
        assertTrue(prefetch.contains("RootNodeClient.captureEx("))
        assertFalse(prefetch.contains("OcrCapture.capture("))
        assertTrue(prefetch.contains("CaptureResult.Kind.TEXT"))
        assertTrue(service.contains("RootPrefetchPolicy.permits("))
        assertTrue(service.contains("hit.generation, systemUiPressGate.generation()"))
    }
    @Test fun forceOcrStillQueriesRealWindowAndPasswordSafety() {
        val service = main("service/BoomRunService.kt")
        assertFalse(service.contains("forceOcr -> com.hyperboom.capture.root.RootNodeClient.Outcome("))
        assertTrue(service.contains("x,y,packageName,blocked,forceOcr=forceOcr"))
        assertTrue(service.contains("outcome.canOcr &&"))
        val helper = main("capture/root/RootNodeMain.kt")
        assertTrue(helper.contains("traverse(root, 0, blocks, passwords"))
        assertTrue(helper.contains("scan.incomplete"))
        assertTrue(helper.contains("unsafe_ocr_region"))
    }
    @Test fun ocrHasOneEngineAndNoUnsafeRatioFallback() {
        val capture = main("capture/ocr/OcrCapture.kt")
        assertTrue(capture.contains("MlKitTextOcr.recognize(bitmap)"))
        assertTrue(capture.contains("OcrCandidatePolicy.Focus(x - cropRect.left, y - cropRect.top, density, imageContent)"))
        assertFalse(capture.contains("AicrOcrClient"))
        assertFalse(capture.contains("captureAround("))
        assertTrue(capture.contains("refused: no validated server region"))
        assertTrue(capture.contains("cropRect != ocrRegion"))
    }
    @Test fun rootRequestsKeepWriteAndReplyInSameLock() {
        val client = main("capture/root/RootNodeClient.kt")
        val request = client.substringAfter("fun request(").substringBefore("fun screenshot(")
        assertTrue(client.contains("private val requestLock = RootRequestLane()"))
        assertTrue(request.contains("requestLock.acquire(controlProbe)"))
        val inside = request.substringAfter("return try {").substringBefore("finally { requestLock.release() }")
        assertTrue(inside.indexOf("replies.clear()") < inside.indexOf("output.write("))
        assertTrue(inside.indexOf("output.write(") < inside.indexOf("output.flush()"))
        assertTrue(inside.indexOf("output.flush()") < inside.indexOf("awaitTaggedReply("))
        assertTrue(inside.contains("else TIMEOUT_MS)"))
        val screenshot = client.substringAfter("fun screenshot(region:").substringBefore("fun isAlive()")
        assertTrue(screenshot.indexOf("requestLock.acquire(false)") < screenshot.indexOf("output.write("))
        assertTrue(screenshot.contains("finally { requestLock.release() }"))
    }
    @Test fun cleanPixelsAreBoundToSameGestureWithoutAnotherFrameLoop() {
        val controller = main("service/BoomOverlayController.kt")
        val service = main("service/BoomRunService.kt")
        assertTrue(service.contains("overlay?.syncOcrGesture(generation)"))
        assertTrue(controller.contains("OcrBackdropReusePolicy.permits(current.generation,generation"))
        val reuse=main("capture/OcrBackdropReusePolicy.kt")
        assertTrue(reuse.contains("storedGeneration != currentGeneration"))
        assertTrue(controller.contains("ocrGestureGeneration == ocrOwner.generation"))
        val copy = controller.substringAfter("suspend fun copyCleanOcrRegion(").substringBefore("private suspend fun awaitHiddenCommit")
        assertFalse(copy.contains("while ("))
        assertFalse(copy.contains("withFrameNanos"))
        assertFalse(copy.contains("RootNodeClient.screenshot"))
        assertTrue(copy.contains("state.copyOrbBackdropRegion(region)"))
        val layer = main("ui/overlay/OrbOverlayLayer.kt")
        assertTrue(layer.contains("OrbFrameLifetime.shouldContinue(holdingNow, alive, wave.running(), releaseWave.running())"))
    }
    @Test fun bitmapAlwaysEntersFinallyBeforeCancellationCanDiscardIt() {
        val capture = main("capture/ocr/OcrCapture.kt")
        val bitmap = capture.substringAfter("val bitmap = shot.bitmap")
        assertTrue(bitmap.indexOf("try {") in 0 until bitmap.indexOf("coroutineContext.ensureActive()"))
        assertTrue(bitmap.contains("finally {"))
        assertTrue(bitmap.contains("bitmap.recycle()"))
    }
}
