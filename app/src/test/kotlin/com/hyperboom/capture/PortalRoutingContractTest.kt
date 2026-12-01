package com.hyperboom.capture

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class PortalRoutingContractTest {
    private fun root(): File = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }.first { File(it, "app/build.gradle.kts").isFile }
    private fun source(name: String) = File(root(), "app/src/main/kotlin/com/hyperboom/$name").readText()

    @Test fun nativeResultReadPrecedesPresentationFilterAndUsesBothApps() {
        val hook = source("hook/portal/WeChatPortalCapture.kt")
        assertTrue(hook.contains("listOf(\"onPickText\", \"onPickImage\")"))
        assertTrue(source("capture/NativePortalEventReader.kt").contains("PortalRoutingPolicy.supports(source)"))
        assertTrue(hook.contains("NativePortalEventReader.read(event, imageMode)"))
        val before = hook.substringAfter("for (name in listOf(\"onPickText\", \"onPickImage\"))").substringBefore("// Native task starts")
        assertTrue(before.indexOf("captureNativeEvent(") in 0 until before.indexOf("chain.proceed()"))
        assertFalse(hook.contains("bitmap.copy("))
        assertFalse(hook.contains("bitmap.recycle("))
    }
    @Test fun taskFlagResetStillFollowsNativeTaskStart() {
        val task = source("hook/portal/WeChatPortalCapture.kt").substringAfter("for (name in listOf(\"startPickTextTask\", \"startPickImageTask\"))")
        assertTrue(task.indexOf("val result = chain.proceed()") in 0 until task.indexOf("resetTaskFlag("))
    }
    @Test fun cachedNativeResultStillRunsRootExclusionValidation() {
        val service = source("service/BoomRunService.kt")
        assertFalse(service.contains("portalText != null -> com.hyperboom.capture.root.RootNodeClient.Outcome("))
        assertTrue(service.contains("PortalRoutingPolicy.permitsNativeText("))
        assertTrue(service.contains("PortalRoutingPolicy.intentionalExclusion(outcome.reason)"))
        assertTrue(service.contains("WeChatPortalRelay.awaitCurrent("))
    }
    @Test fun forceOcrAndNativeImageHintsCannotBypassRootPasswordFilter() {
        val helper = source("capture/root/RootNodeMain.kt")
        val capture = helper.substringAfter("private fun capture(")
        assertTrue(capture.indexOf("excluded_password") in 0 until capture.indexOf("val nativeImage ="))
        assertTrue(capture.contains("if (!PortalRoutingPolicy.permitsOcr(rootPackage.ifEmpty { wantPkg },image))"))
        assertTrue(capture.contains("PortalRoutingPolicy.supports(rootPackage.ifEmpty { wantPkg })"))
        assertTrue(capture.contains("NodeCapturePolicy.isConfirmedPicture(it, density)"))
    }
    @Test fun ocrHasIndependentNativeTextAppGate() {
        val ocr = source("capture/ocr/OcrCapture.kt")
        assertTrue(ocr.contains("PortalRoutingPolicy.permitsOcr(packageName, imageContent)"))
        assertTrue(ocr.indexOf("PortalRoutingPolicy.permitsOcr(") < ocr.indexOf("cleanPixels?.invoke("))
    }
    @Test fun portalImageReceiverStagesOnlyAndDoesNotTriggerRetry() {
        val block = source("service/BoomRelayReceiver.kt").substringAfter("private fun handlePortalImage(").substringBefore("private fun handleBoom(")
        assertTrue(block.contains("WeChatPortalRelay.offerImage("))
        assertFalse(block.contains("retryCapture("))
        assertFalse(block.contains("showText("))
        assertFalse(block.contains("OcrCapture.capture("))
    }
    @Test fun sourceLabelRemainsActualPortalRatherThanPretendingOcrIsPortal() {
        val service = source("service/BoomRunService.kt")
        val receiver = source("service/BoomRelayReceiver.kt")
        assertTrue(receiver.contains("source = CaptureResult.Source.WECHAT_PORTAL"))
        assertTrue(service.contains("var result = portalText ?: outcome.result"))
        assertTrue(source("capture/ocr/OcrCapture.kt").contains("source = CaptureResult.Source.OCR"))
    }
    @Test fun downNoLongerDestroysAnEarlyValidNativeCallback() {
        val service = source("service/BoomRunService.kt")
        val down = service.substringAfter("\n    override fun onPressDown(").substringBefore("\n    override fun onLongPress(")
        assertTrue(down.contains("WeChatPortalRelay.beginGesture(portalGestureStartedAt)"))
        assertFalse(down.contains("WeChatPortalRelay.clear()"))
    }
}
