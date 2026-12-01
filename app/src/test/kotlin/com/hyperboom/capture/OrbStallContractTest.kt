package com.hyperboom.capture

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class OrbStallContractTest {
    private fun source(relative: String): String {
        val base=File("src/main/kotlin/com/hyperboom")
        return File(base,relative).readText()
    }
    @Test fun lateMountDoesNotAssumeCurrentReleaseWasConsumed() {
        val s=source("ui/overlay/OrbOverlayLayer.kt")
        assertTrue(s.contains("intArrayOf(0)"))
        assertFalse(s.contains("intArrayOf(releaseSignal)"))
        assertTrue(s.contains("val observedRelease = releaseNow"))
        assertTrue(s.contains("pendingRelease[0] = observedRelease"))
    }
    @Test fun onlyOneGestureEffectInitializesAndAdvancesSphere() {
        val s=source("ui/overlay/OrbOverlayLayer.kt")
        assertEquals(1,Regex("LaunchedEffect\\(holdSignal\\) \\{").findAll(s).count())
        assertFalse(s.contains("LaunchedEffect(releaseSignal)"))
    }
    @Test fun rendererReceivesAnAtomicGestureOwnedSnapshot() {
        val c=source("service/BoomOverlayController.kt")
        val s=source("ui/overlay/BoomOverlayContent.kt")
        assertTrue(c.contains("state.orbAnimationFlow.collectAsState()"))
        assertTrue(c.contains("orbAnimationState = orbAnimationState"))
        assertTrue(s.contains("orbAnimationState?.pendingReleaseTick"))
        assertTrue(s.contains("orbAnimationState?.shouldMount(orbPresentationReady)"))
    }
    @Test fun missedAcknowledgementActuallyStopsRendererBeforePanel() {
        val c=source("service/BoomOverlayController.kt")
        val start=c.indexOf("if (completed == null)")
        val expand=c.indexOf("state.expand()",start)
        assertTrue(c.substring(start,expand).contains("state.finishOrbReleaseFallback(releaseTick)"))
    }
    @Test fun failureCancelsAnimationAndBackdropInsteadOfOnlyEndingHold() {
        val c=source("service/BoomOverlayController.kt")
        val block=c.substring(c.indexOf("fun showFailure(message: String)"),c.indexOf("private fun reveal"))
        for (v in listOf("expandJob?.cancel()","haloTimeoutJob?.cancel()","cancelOrbBackdropRequest()","state.stopOrbAnimation()","state.clearOrbBackdrop()")) assertTrue(v,block.contains(v))
    }
    @Test fun lateOrCompletedAnimationCannotMountOnResultOrFailurePanel() {
        val s=source("ui/overlay/OverlayHostState.kt")
        assertTrue(s.substring(s.indexOf("fun expand()"),s.indexOf("fun pageText")).contains("stopOrbAnimation()"))
        assertTrue(s.substring(s.indexOf("fun presentFailure"),s.indexOf("fun hide()")).contains("stopOrbAnimation()"))
    }
    @Test fun overlayDownIsIgnoredBeforeResetOrAnyPrefetch() {
        val s=source("service/BoomRunService.kt")
        val a=s.indexOf("\n    override fun onPressDown")
        val gate=s.indexOf("CaptureCompletionGate.acceptsHostDown",a)
        assertTrue(gate<s.indexOf("systemUiPressGate.reset()",a))
        assertTrue(gate<s.indexOf("KeyboardState.prefetch",a))
        val prefetch=s.indexOf("prefetchRootNodes(x, y, pkg, origin)",a)
        assertTrue("The DOWN node prefetch must still exist",prefetch>=0)
        assertTrue("Ignore our overlay DOWN before any host node prefetch",gate<prefetch)
    }
    @Test fun overlayCancelCannotInvalidateInFlightRootOrOcr() {
        val s=source("service/BoomRunService.kt")
        val a=s.indexOf("\n    override fun onPressCancel")
        assertTrue(s.indexOf("blocksNewCaptureGestures",a)<s.indexOf("systemUiPressGate.reset()",a))
    }
    @Test fun mainCaptureJobIsTrackedAndAlwaysSettled() {
        val s=source("service/BoomRunService.kt")
        val a=s.indexOf("private fun triggerCapture")
        val b=s.indexOf("private fun isOnKeyboard",a)
        val c=s.substring(a,b)
        assertTrue(c.contains("captureJob = scope.launch"))
        assertTrue(c.contains("catch (cancelled: CancellationException)"))
        assertTrue(c.contains("throw cancelled"))
        assertTrue(c.contains("} finally {"))
        assertTrue(c.contains("settleIncompleteCapture(ticket, abortReason)"))
    }
    @Test fun timeoutCompetesByTicketBeforePublishingAndCancelsBlockingJob() {
        val s=source("service/BoomRunService.kt")
        val a=s.indexOf("captureTimeoutJob = scope.launch")
        val b=s.indexOf("captureJob = scope.launch",a)
        val c=s.substring(a,b)
        assertTrue(c.contains("delay(CaptureCompletionGate.MAX_WAIT_MS)"))
        assertTrue(c.contains("finishCapture(ticket, \"TIMEOUT\""))
        assertTrue(c.contains("captureJob?.cancel()"))
        assertTrue(c.contains("overlay?.showFailure"))
    }
    @Test fun nullAndSuccessHaveExplicitDistinctTerminals() {
        val s=source("service/BoomRunService.kt")
        assertTrue(s.contains("finishCapture(ticket, \"EMPTY\", outcome.reason)"))
        assertTrue(s.contains("finishCapture(ticket, \"SUCCESS\")"))
    }
    @Test fun backupHaloTimerDoesNotSilentlyHideUnfinishedCapture() {
        val s=source("service/BoomOverlayController.kt")
        val c=s.substring(s.indexOf("private fun scheduleHaloTimeout()"),s.indexOf("fun showText"))
        assertTrue(c.contains("showFailure(")); assertFalse(c.contains("dismissImmediate()"))
    }
    @Test fun prefetchDoesNotQueueUnlimitedRootRequests() {
        val s=source("service/BoomRunService.kt")
        assertTrue(s.contains("rootPrefetchJob?.isActive == true || captureCompletion.hasPending"))
    }
    @Test fun noNewIdleFrameLoopOrPolling() {
        val orb=source("ui/overlay/OrbOverlayLayer.kt").replace(Regex("/\\*[^*]*(?:\\*(?!/)[^*]*)*\\*/"), "")
        assertFalse(orb.contains("LaunchedEffect(Unit) { while"))
        assertTrue(orb.contains("OrbFrameLifetime.shouldContinue(holdingNow"))
        assertTrue(orb.contains("alive = false"))
        val gate=source("capture/CaptureCompletionGate.kt")
        assertFalse(gate.contains("CoroutineScope")); assertFalse(gate.contains("while ("))
    }
}
