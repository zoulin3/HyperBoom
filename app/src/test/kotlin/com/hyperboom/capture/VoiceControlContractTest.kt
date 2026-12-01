package com.hyperboom.capture

import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** Source wiring plus executable policy/state tests, never claimed as physical-touch tests. */
class VoiceControlContractTest {
    private fun root(): File = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
        .first { File(it,"app/build.gradle.kts").isFile }
    private fun main(path: String) = File(root(),"app/src/main/kotlin/com/hyperboom/$path").readText()
    private fun service() = main("service/BoomRunService.kt")

    @Test fun voiceDownGuardPrecedesBackdropAndRootPrefetch() {
        val down=service().substringAfter("override fun onPressDown(x: Float, y: Float) {\n        // A second").substringBefore("private fun isFingerReallyDown()")
        assertTrue(down.indexOf("voiceControlPermits(x,y,\"down_voice\"") < down.indexOf("OrbBackdropPrefetch.prefetch("))
        assertTrue(down.indexOf("voiceControlPermits(x,y,\"down_voice\"") < down.indexOf("prefetchRootNodes(x, y, pkg, origin)"))
        assertTrue(down.contains("holdControlGesture.canBeginHostPress()"))
    }
    @Test fun confirmGuardSettlesBeforeFeedbackAndReplaysQuickUp() {
        val gate=service().substringAfter("override fun onLongPress(x: Float, y: Float) {\n        if (overlay").substringBefore("private fun continueLongPress(")
        assertTrue(gate.indexOf("systemUiDownProbeJob?.join()") < gate.indexOf("voiceControlPermits(voiceX,voiceY"))
        assertTrue(gate.indexOf("voiceControlPermits(voiceX,voiceY") < gate.indexOf("systemUiPressGate.accept(generation)"))
        assertTrue(gate.indexOf("systemUiPressGate.accept(generation)") < gate.indexOf("continueLongPress(x, y)"))
        assertTrue(gate.contains("replay.release?.let { onLongPressUp"))
        assertTrue(gate.contains("if (downGeneration == generation) lastDownX else x"))
    }
    @Test fun probeHasNoMainThreadOrPerFrameNodeReads() {
        val probe=service().substringAfter("private suspend fun voiceControlPermits(").substringBefore("private fun rejectSystemUiGesture(")
        assertTrue(probe.contains("withContext(Dispatchers.IO)"))
        assertTrue(probe.contains("RootNodeClient.inspectHoldControl("))
        assertFalse(probe.contains("while ("));assertFalse(probe.contains("delay("));assertFalse(probe.contains("withFrameNanos"))
        assertFalse(probe.contains("OcrCapture.capture("));assertFalse(probe.contains("TouchCanceller"));assertFalse(probe.contains("showHalo("))
    }
    @Test fun targetedProbeCannotPretendToHaveCompletedPixelSafety() {
        val helper=main("capture/root/RootNodeMain.kt")
        assertTrue(helper.contains("if (!controlsOnly && origin != null && beforeWindowId >= 0)"))
        assertTrue(helper.contains("if (!controlsOnly && safety != null && origin != null)"))
        val terminal=helper.substringAfter("if (controlsOnly) {").substringBefore("val decision =")
        assertTrue(terminal.contains("control_not_hit"));assertFalse(terminal.contains("ocrRegion("));assertFalse(terminal.contains("takeScreenshot("))
    }
    @Test fun targetedProbeIsBounded() {
        val helper=main("capture/root/RootNodeMain.kt")
        assertTrue(helper.contains("if (controlProbe) 600 else MAX_NODES"))
        assertTrue(helper.contains("if (controlProbe) 180L else TRAVERSE_BUDGET_MS"))
        assertTrue(helper.contains("scan.controlProbe && depth > 0 && !controlSubtree"))
        assertTrue(helper.contains("HoldControlPolicy.expandsControlSubtree(fact)"))
    }
    @Test fun realNodeAdapterPreservesParentAndActionSemantics() {
        val helper=main("capture/root/RootNodeMain.kt")
        assertTrue(helper.contains("parentId = nodeId"))
        assertTrue(helper.contains("longClickable=node.isLongClickable,parentId=parentId"))
        assertTrue(helper.contains("visible=node.isVisibleToUser,enabled=node.isEnabled"))
        assertTrue(helper.contains("node.actionList.take(24)"))
        assertTrue(helper.contains("scan.nodes.add(fact)"))
    }
    @Test fun exclusionsLockBeforeClearingPendingCapture() {
        val reject=service().substringAfter("private fun rejectSystemUiGesture(").substringBefore("override fun onStartCommand(")
        assertTrue(reject.indexOf("holdControlGesture.suppress(generation,source)") < reject.indexOf("systemUiPressGate.reject(generation)"))
        assertTrue(reject.contains("WeChatPortalRelay.clear()"));assertTrue(reject.contains("OrbBackdropPrefetch.cancelPending()"))
        assertFalse(reject.contains("cancelCurrentTouch("));assertFalse(reject.contains("showFailure("));assertFalse(reject.contains("vibrateShort("))
    }
    @Test fun cancelledNativeGestureDoesNotResetTheGate() {
        val cancel=service().substringAfter("override fun onPressCancel() {").substringBefore("// A tap/swipe")
        assertTrue(cancel.contains("holdControlGesture.isSuppressed"));assertFalse(cancel.contains("systemUiPressGate.reset()"))
        assertFalse(cancel.contains("triggerCapture("));assertFalse(cancel.contains("showFailure("))
    }
    @Test fun primaryUpDoesNotRestartRecordingLabelCapture() {
        val release=service().substringAfter("override fun onLongPressUp(x: Float, y: Float, startX: Float, startY: Float) {").substringBefore("if (overlay?.blocksNewCaptureGestures")
        assertTrue(release.contains("holdControlGesture.isSuppressed"));assertTrue(release.contains("return"))
        assertFalse(release.contains("triggerCapture("));assertFalse(release.contains("holdControlGesture.begin("))
    }
    @Test fun latePipelineAndOcrRetriesCannotStartOnRejectedGesture() {
        val trigger=service().substringAfter("private fun triggerCapture(").substringBefore("val nowAt =")
        assertTrue(trigger.contains("if (holdControlGesture.isSuppressed || systemUiPressGate.isRejected) return"))
        assertTrue(main("capture/PortalRoutingPolicy.kt").contains("\"excluded_hold_control\""))
    }
    @Test fun takeoverBallAndNativeRelayAreAlsoGuarded() {
        val s=service()
        assertTrue(s.contains("voiceControlPermits(voiceX,voiceY,\"takeover_voice\""))
        assertTrue(s.indexOf("voiceControlPermits(x,y,\"ball_voice\"") < s.indexOf("beginBallCapture(x, y)"))
        assertTrue(s.indexOf("voiceControlPermits(result.x,result.y,\"relay_voice\"") < s.indexOf("ctl.showText(result)"))
    }
    @Test fun optionalContactMessagesDoNotAlterPrimaryCoordinatesOrTimer() {
        val daemon=main("capture/root/TouchDaemon.kt")
        val report=daemon.substringAfter("private fun reportPointerCount(").substringBefore("/**")
        assertTrue(report.contains("send(\"BOOM_CONTACTS \" + count)"))
        assertFalse(report.contains("wakeApp("));assertFalse(report.contains("deliverWithRetry("))
        assertTrue(daemon.contains("contacts.update(currentSlot,value)?.let(::reportPointerCount)"))
        assertTrue(daemon.contains("code == 330 && value == 0"))
        assertTrue(main("touch/TouchDaemonClient.kt").contains("line.startsWith(\"BOOM_CONTACTS \")"))
    }
    @Test fun contactCallbacksHaveNoCaptureOrGuiEffects() {
        val callback=service().substringAfter("override fun onPointerCountChanged(count: Int) {").substringBefore("/** Before feedback")
        assertTrue(callback.contains("holdControlGesture.onPointerCount(count)"))
        assertFalse(callback.contains("triggerCapture("));assertFalse(callback.contains("ensureOverlay("))
        assertTrue(main("touch/TouchMonitor.kt").contains("if (count != reportedPointerCount)"))
    }
    @Test fun metadataClientDoesNotStartColdSessionsOrWaitInCaptureQueue() {
        val client=main("capture/root/RootNodeClient.kt")
        val inspect=client.substringAfter("internal fun inspectHoldControl(").substringBefore("fun capture(")
        assertTrue(inspect.contains("awaitWarmSession()"));assertFalse(inspect.contains("start(context"))
        assertFalse(inspect.contains("screenshot("));assertTrue(inspect.contains("controlProbe=true"))
        assertTrue(client.contains("requestLock.acquire(controlProbe)"));assertTrue(client.contains("CONTROL_PROBE_TIMEOUT_MS = 1800L"))
        assertTrue(client.contains("if (controlProbe) payload.put(\"op\",\"hold_control\")"))
    }
    @Test fun verifiedButtonLookupDoesNotDependOnAncestorPointBounds() {
        val helper=main("capture/root/RootNodeMain.kt")
        assertTrue(helper.contains("root.findAccessibilityNodeInfosByViewId(viewId)"))
        assertTrue(helper.contains("node.windowId == beforeWindowId && !node.isPassword"))
        assertTrue(helper.indexOf("root.findAccessibilityNodeInfosByViewId(viewId)") < helper.indexOf("traverse(root, 0, blocks, passwords"))
        assertTrue(helper.contains("fact.packageName==rootPackage && fact.viewId==viewId"))
    }
    @Test fun unreachableControlBranchDoesNotBecomeVerifiedNegative() {
        val helper=main("capture/root/RootNodeMain.kt")
        val terminal=helper.substringAfter("if (controlsOnly) {\n            if (scan.foreignBounds").substringBefore("val decision =")
        assertTrue(terminal.contains("control_root_unresolved"))
        assertTrue(terminal.contains(".put(\"control_checked\",false)"))
    }
    @Test fun onlyWechatUsesNewVoicePolicyAndNoMediaRulesAreAdded() {
        val policy=main("capture/root/HoldControlPolicy.kt")
        assertTrue(policy.contains("packageName == WECHAT"))
        assertTrue(policy.contains("Character.isWhitespace"));assertTrue(policy.contains("Character.isSpaceChar"));assertTrue(policy.contains("Locale.ROOT"))
        assertFalse(policy.contains("MediaSession"));assertFalse(policy.contains("SurfaceView"));assertFalse(policy.contains(".contains(\"按住说话\")"))
    }
}
