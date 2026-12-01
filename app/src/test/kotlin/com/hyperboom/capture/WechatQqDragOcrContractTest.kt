package com.hyperboom.capture

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class WechatQqDragOcrContractTest {
    private fun root()=generateSequence(File(System.getProperty("user.dir"))){it.parentFile}.first{File(it,"app/build.gradle.kts").isFile}
    private fun source(path:String)=File(root(),"app/src/main/kotlin/com/hyperboom/$path").readText()
    @Test fun finalUpPointIsUsedBeforeTriggeringBothReleasePaths() {
        val s=source("service/BoomRunService.kt").substringAfter("override fun onLongPressUp(").substringBefore("override fun onPressCancel(")
        assertTrue(s.indexOf("FinalCaptureTarget.release(") < s.indexOf("triggerCapture(lastDragX"))
        assertTrue(s.contains("lastDragX = end.x"));assertTrue(s.contains("lastDragY = end.y"))
    }
    @Test fun movingDoesNotRunOcrOrCapturePerFrame() {
        val s=source("service/BoomRunService.kt").substringAfter("override fun onLongPressDrag(").substringBefore("override fun onLongPressUp(")
        assertFalse(s.contains("OcrCapture.capture("));assertFalse(s.contains("RootNodeClient.captureEx("));assertFalse(s.contains("triggerCapture("))
    }
    @Test fun movedEndpointSkipsDownTextAndUnavailableNativeWait() {
        val s=source("service/BoomRunService.kt");assertTrue(s.contains("if (forceOcr || targetMoved) null else takePrefetch"))
        assertTrue(s.contains("portalApp && !targetMoved && nativeSignal == null"));assertTrue(s.contains("reason = if (targetMoved) \"drag_endpoint_changed\""))
    }
    @Test fun completeSafetyAuditIsSavedOnlyAfterTraversalCompletion() {
        val s=source("capture/root/RootNodeMain.kt");assertTrue(s.indexOf("if (scan.incomplete) return") < s.indexOf("pressedSafety = com.hyperboom.capture.PressedWindowSafety("))
        assertTrue(s.contains("pressedSafety?.origin != origin) pressedSafety = null"));assertTrue(s.contains("it.reusable(\"no_window\""))
    }
    @Test fun rootlessOcrFallbackStillHasOriginalWindowAndPasswordOcclusionChecks() {
        val s=source("capture/root/RootNodeMain.kt").substringAfter("private fun missingRootFallback(").substringBefore("private fun ocrRegion(")
        assertTrue(s.contains("safety.denial(x,y,density)"));assertTrue(s.contains("safety.passwords.map"));assertTrue(s.contains("nativePopupBounds.map"))
        assertTrue(s.contains("ocrRegion(dump,requested,x,y,origin.bounds.androidRect()"));assertFalse(s.contains("full.width"))
    }
    @Test fun actualLostWindowDoesNotBecomeGuaranteedOcrSuccess() {
        val s=source("capture/root/RootNodeMain.kt");assertTrue(s.contains("if (validation?.valid == false) return"));assertTrue(s.contains("return absent.put(\"reason\", \"no_window\")"))
    }
    @Test fun bothNativeAppsUseExistingOcrOnlyAfterRootAndNativeMiss() {
        val s=source("service/BoomRunService.kt");assertTrue(s.contains("result == null && outcome.canOcr &&"));assertTrue(s.contains("PortalRoutingPolicy.permitsOcr(packageName, outcome.imageContent)"))
        for(pkg in listOf(PortalRoutingPolicy.WECHAT,PortalRoutingPolicy.QQ))assertTrue(PortalRoutingPolicy.permitsOcr(pkg,false))
    }
    @Test fun copyUsesFinalPointAndSameGestureValidationForLargeDrag() {
        val s=source("service/BoomOverlayController.kt");assertTrue(s.contains("OcrBackdropReusePolicy.permits("));assertTrue(s.contains("SystemUiWindowGuard.validateContentOrigin(it,x,y)"))
        assertTrue(s.contains("ocrBackdropOwner === current && ocrGestureGeneration == generation"))
    }
    @Test fun fallbackKeepsOneOfflineEngineAndSafetySetting() {
        val s=source("capture/ocr/OcrCapture.kt");assertTrue(s.contains("Prefs(context).ocrFallbackEnabled"));assertTrue(s.contains("MlKitTextOcr.recognize(bitmap)"))
        assertFalse(s.contains("MLKit"));assertFalse(s.contains("AicrOcrClient"));assertTrue(s.contains("finally"));assertTrue(s.contains("bitmap.recycle()"))
    }

    @Test fun feedbackOrContextMenuCannotBeMisreportedAsPageChangeAfterTraversal() {
        val s=source("capture/root/RootNodeMain.kt")
        assertTrue(s.contains("if (origin != null) {\n            // A toolbar or our own feedback"))
        assertTrue(s.contains("PressContentWindowPolicy.validate(origin,afterDump"))
        assertTrue(s.contains("afterPkg != \"com.hyperboom\""))
    }
    @Test fun landscapeCropUsesCurrentDisplayCoordinatesNotEvdevPortraitSize() {
        assertTrue(source("capture/root/RootNodeClient.kt").contains("ScreenMetrics.currentScreenSize(context)"))
        assertTrue(source("core/ScreenMetrics.kt").contains("display.getRealMetrics(metrics)"))
    }

    @Test fun expiredSnapshotIsRefreshedInsteadOfBecomingPageChangedError() {
        val s=source("core/SystemUiWindowGuard.kt").substringAfter("internal suspend fun validateContentOrigin(").substringBefore("fun exclusionReasonBlocking(")
        assertTrue(s.contains("withContext(Dispatchers.IO)"));assertTrue(s.contains("exclusionReasonBlocking(false)"))
        assertFalse(s.contains("650L"));assertFalse(s.contains("sample ?: return \"window_changed\""))
    }
    @Test fun letterboxedImageRootDoesNotNeedNinetyPercentOfTheScreen() {
        val s=source("capture/root/RootNodeMain.kt")
        assertFalse(s.contains("origin.bounds.area * 0.9"));assertFalse(s.contains("origin.bounds.area*0.9"))
        assertTrue(s.contains("validation?.currentBounds?.androidRect()"))
    }
    @Test fun nativeMenuExemptionRequiresOwnedPixelsInBothServiceAndRecognizer() {
        val service=source("service/BoomRunService.kt");val capture=source("capture/ocr/OcrCapture.kt")
        assertTrue(service.contains("requireCleanPixels = outcome.cleanPixelsRequired"))
        assertTrue(capture.contains("OcrPixelSourcePolicy.permits(requireCleanPixels,clean != null)"))
        assertFalse(OcrPixelSourcePolicy.permits(true,false));assertTrue(OcrPixelSourcePolicy.permits(true,true));assertTrue(OcrPixelSourcePolicy.permits(false,false))
    }
}
