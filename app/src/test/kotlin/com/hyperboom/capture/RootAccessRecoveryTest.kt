package com.hyperboom.capture

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class RootAccessRecoveryTest {
    private fun source(path:String):String {
        val root=generateSequence(File(System.getProperty("user.dir"))){it.parentFile}.first{File(it,"app/build.gradle.kts").isFile}
        return File(root,"app/src/main/kotlin/com/hyperboom/$path").readText()
    }
    @Test fun goodRootDoesNotHideFeedbackOrQueryTwice()= runBlocking {
        var retries=0;val result=RootAccessRecovery.read(first={"text"},needsExposure={it=="no_window"},stillCurrent={true},recover={retries++;"new"})
        assertEquals("text",result);assertEquals(0,retries)
    }
    @Test fun hiddenRootIsRecoveredExactlyOnceAtSameFinalTarget()= runBlocking {
        var retries=0;val result=RootAccessRecovery.read(first={"no_window"},needsExposure={true},stillCurrent={true},recover={retries++;"valid_final_text"})
        assertEquals("valid_final_text",result);assertEquals(1,retries)
    }
    @Test fun secondMissingRootDoesNotBecomeAnUnboundedLoop()= runBlocking {
        var retries=0;val result=RootAccessRecovery.read(first={"no_window"},needsExposure={true},stillCurrent={true},recover={retries++;"no_window"})
        assertEquals("no_window",result);assertEquals(1,retries)
    }
    @Test fun cancelledGestureNeverRunsRecovery()= runBlocking {
        var retries=0;RootAccessRecovery.read(first={"no_window"},needsExposure={true},stillCurrent={false},recover={retries++;"text"})
        assertEquals(0,retries)
    }
    @Test fun cancelledLateResultIsNotAccepted()= runBlocking {
        var current=true;val result=RootAccessRecovery.read(first={"no_window"},needsExposure={true},stillCurrent={current},recover={current=false;"late_text"})
        assertEquals("no_window",result)
    }
    @Test fun unableToExposeSurfaceDoesNotPretendToReadContent()= runBlocking {
        assertEquals("no_window",RootAccessRecovery.read(first={"no_window"},needsExposure={true},stillCurrent={true},recover={null}))
    }
    @Test fun safetyDenialIsNotRetriedAsMissingWindow()= runBlocking {
        var retries=0;val result=RootAccessRecovery.read(first={"excluded_password"},needsExposure={it=="no_window"},stillCurrent={true},recover={retries++;"text"})
        assertEquals("excluded_password",result);assertEquals(0,retries)
    }
    @Test fun realRecoveryIsGenericAndOnlyAfterFingerReleased() {
        val s=source("service/BoomRunService.kt").substringAfter("var sourceRecoveryUsed=false").substringBefore("val rootStartedAt")
        assertTrue(s.contains("!sourceRecoveryUsed && !fingerDown"));assertTrue(s.contains("withSourceWindowExposed(systemUiGeneration)"))
        assertFalse(s.contains("PortalRoutingPolicy.supports"));assertTrue(s.contains("x,y,packageName,blocked"))
    }
    @Test fun exposedSurfaceRestoreCannotResurrectOldClosedCapture() {
        val s=source("service/BoomOverlayController.kt").substringAfter("suspend fun <T> withSourceWindowExposed(").substringBefore("private suspend fun awaitHiddenCommit")
        assertTrue(s.contains("finally"));assertTrue(s.contains("NonCancellable+Dispatchers.Main.immediate"))
        assertTrue(s.contains("root===container && ownsCapturePresentation(generation)"));assertTrue(s.contains("state.expandedFlow.value"))
        assertFalse(s.contains("while("));assertFalse(s.contains("Thread.sleep"));assertTrue(s.contains("awaitHiddenCommit(container)"))
    }
    @Test fun aMissingCleanBackdropCapturesOnlyWhileOurFeedbackIsHidden() {
        val service=source("service/BoomRunService.kt").substringAfter("freshPixels = { region").substringBefore("cleanPixels = { region")
        assertTrue(service.contains("RootScreenshotter.captureRegionWithBounds(region)"))
        assertTrue(service.contains("controller.withSourceWindowExposed(systemUiGeneration) { shot() }"))
        val ocr=source("capture/ocr/OcrCapture.kt")
        // 默认截图现在与干净像素查询并发发起，但 freshPixels 仍然优先且只走一次。
        assertTrue(ocr.contains("if (freshPixels != null) freshPixels(Rect(ocrRegion)) else earlyShot?.await()"))
        assertTrue(ocr.contains("RootScreenshotter.captureAsync(Rect(ocrRegion))"))
        // 并发截图拿到的位图在干净像素命中时必须回收，不能泄漏。
        assertTrue(ocr.contains("if (clean != null) earlyShot?.let { pending ->"))
    }
    @Test fun cachedMetadataAlwaysRequiresOwnedOriginalPixelsEvenWithoutMenu() {
        val s=source("capture/root/RootNodeMain.kt").substringAfter("private fun missingRootFallback(").substringBefore("private fun ocrRegion(")
        assertTrue(s.contains("put(\"clean_pixels_required\",true)"))
    }
}
