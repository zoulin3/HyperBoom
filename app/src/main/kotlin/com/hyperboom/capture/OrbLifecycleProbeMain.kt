package com.hyperboom.capture

import android.os.SystemClock
import com.hyperboom.ui.overlay.OverlayHostState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/** Headless final-APK lifecycle check. No window, screenshot, input injection,
 * device preference mutation or real capture; only synthetic state transitions.
 */
object OrbLifecycleProbeMain {
    @JvmStatic fun main(args: Array<String>) {
        var checks = 0
        fun verify(value: Boolean, name: String) {
            check(value) { "ORB_LIFECYCLE_PROBE_FAIL $name" }
            checks++
        }
        val state = OverlayHostState()
        state.beginOrbHold()
        state.presentPending(100f, 200f)
        state.signalRelease() // BEFORE first renderer/readiness, the reported race.
        verify(state.orbHoldTickFlow.value == 1, "idempotent-arm")
        verify(!state.orbHoldingFlow.value, "physical-up")
        verify(state.orbAnimationFlow.value.pendingReleaseTick == 1, "early-up-retained")
        verify(!state.orbAnimationFlow.value.shouldMount(false), "backdrop-gate")
        state.setOrbPresentationReady(true)
        verify(state.orbAnimationFlow.value.shouldMount(true), "late-mount-current-release")
        verify(state.orbAnimationFlow.value.pendingReleaseTick == 1, "mount-must-not-consume-up")
        state.signalRelease()
        verify(state.releaseTickFlow.value == 1, "showText-duplicate-up")
        state.markOrbReleaseFinished(1)
        verify(!state.orbAnimationFlow.value.active, "renderer-removed-on-completion")
        verify(!state.orbAnimationFlow.value.shouldMount(true), "no-completed-remount")
        val start = SystemClock.elapsedRealtime()
        runBlocking { state.orbReleaseFinishedTickFlow.first { it >= 1 } }
        verify(SystemClock.elapsedRealtime() - start < 500L, "late-result-ack-is-immediate")
        val result = CaptureResult(
            text = "synthetic lifecycle check",
            anchorOffset = 0,
            source = CaptureResult.Source.ROOT_NODES,
            packageName = "synthetic.test",
            x = 100f, y = 200f, elapsedMs = 0,
        )
        state.present(result)
        verify(!state.orbAnimationFlow.value.active, "result-does-not-rearm-sphere")
        state.expand()
        verify(!state.orbAnimationFlow.value.shouldMount(true), "expanded-panel-has-no-orb")
        state.beginOrbHold()
        verify(state.orbHoldTickFlow.value == 2, "new-gesture-owner")
        verify(state.orbAnimationFlow.value.pendingReleaseTick == 0, "historical-up-filtered")
        state.markOrbReleaseFinished(1)
        verify(state.orbAnimationFlow.value.active, "old-completion-cannot-kill-new-hold")
        state.signalRelease()
        state.finishOrbReleaseFallback(2)
        verify(!state.orbAnimationFlow.value.active, "fallback-stops-real-renderer")
        verify(state.orbReleaseFinishedTickFlow.value == 2, "fallback-ack")
        state.beginOrbHold()
        state.presentPending(200f, 300f)
        state.presentFailure("synthetic empty result")
        verify(!state.orbHoldingFlow.value, "failure-ends-hold")
        verify(!state.orbAnimationFlow.value.active, "failure-unmounts-sphere-and-wave")
        verify(state.pendingFlow.value == null, "failure-clears-pending")
        verify(state.expandedFlow.value, "failure-card-not-delayed")
        state.hide()
        verify(!state.visible, "dismissal")
        verify(!state.orbPresentationReadyFlow.value, "hide-clears-readiness")
        verify(!state.orbAnimationFlow.value.shouldMount(true), "hidden-no-frame-owner")
        val completion = CaptureCompletionGate()
        val timeout = completion.begin(1, 100)
        verify(completion.finish(timeout), "deadline-first-terminal")
        verify(!completion.finish(timeout), "late-ocr-rejected")
        val old = completion.begin(2, 200)
        val current = completion.begin(3, 300)
        verify(!completion.finish(old), "old-finally-rejected")
        verify(completion.owns(current), "new-capture-retained")
        verify(!CaptureCompletionGate.acceptsHostDown(true), "overlay-down-does-not-reset")
        verify(completion.finish(current), "current-success")
        verify(!completion.hasPending, "no-idle-task-owner")
        println("ORB_LIFECYCLE_PROBE_PASS checks=$checks no_gui=true actual_apk_state=true")
    }
}
