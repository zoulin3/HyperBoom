package com.hyperboom.ui.overlay

import com.hyperboom.core.OrbPrefs
import org.junit.Assert.*
import org.junit.Test

/** Lifecycle regression: live hold state, no unconditional restart and no idle frame callback. */
class OrbFrameLoopGuardTest {
    private fun source() = java.io.File("src/main/kotlin/com/hyperboom/ui/overlay/OrbOverlayLayer.kt")
        .also { assertTrue("Must inspect the actual source", it.isFile) }.readText()

    @Test fun activeHoldKeepsItsAnimationWithoutStartingAnotherLoop() {
        assertTrue(OrbFrameLifetime.shouldContinue(true, false, false, false))
        assertTrue(OrbFrameLifetime.shouldContinue(true, true, false, false))
        assertFalse(source().contains("frameLoopKey++"))
        assertFalse(source().contains("repairedForKey"))
    }

    @Test fun releaseHandoffStopsEvenIfTheEffectOriginallyStartedWhileHolding() {
        var actualHolding = true
        val originallyHolding = actualHolding
        assertTrue(OrbFrameLifetime.shouldContinue(actualHolding, true, false, false))
        actualHolding = false
        assertTrue(originallyHolding) // This stale value must NOT gate the real exit.
        assertFalse(OrbFrameLifetime.shouldContinue(actualHolding, false, false, false))
    }

    @Test fun remainingVisibleAnimationRunsButNeverRunsWhenEverythingHasStopped() {
        assertTrue(OrbFrameLifetime.shouldContinue(false, true, false, false))
        assertTrue(OrbFrameLifetime.shouldContinue(false, false, true, false))
        assertTrue(OrbFrameLifetime.shouldContinue(false, false, false, true))
        assertFalse(OrbFrameLifetime.shouldContinue(false, false, false, false))
    }

    @Test fun actualExitUsesRememberUpdatedStateNotTheCapturedParameter() {
        val text = source()
        assertTrue(text.contains("val holdingNow by rememberUpdatedState(isHolding)"))
        assertTrue(text.contains("OrbFrameLifetime.shouldContinue(holdingNow, alive, wave.running(), releaseWave.running())"))
        assertFalse(text.contains("if (!isHolding && !alive && !holdingNow"))
        assertFalse(text.contains("LaunchedEffect(holdSignal, frameLoopKey)"))
    }

    @Test fun introAndReleaseStayVisibleWithTheRecordedSlowerGrowSetting() {
        val spring = OrbSpring(OrbPrefs.DEFAULT.copy(growDur = 0.53642887f))
        spring.startHold()
        repeat(30) { spring.step(1f / 120f) }
        assertTrue(spring.scale > 0.5f)
        assertTrue(spring.alpha() > 0.8f)
        spring.startRelease()
        assertTrue(spring.scale > 0.5f)
        assertTrue(spring.alpha() > 0.8f)
    }

    @Test fun handoffStillStopsBothWavesBeforeNotifyingPanel() {
        val block = source().substringAfter("if (!holdingNow && OrbPanelHandoff.shouldReveal(")
            .substringBefore("// Fallback stop path")
        assertTrue(block.contains("wave.reset()"))
        assertTrue(block.contains("releaseWave.reset()"))
        assertTrue(block.indexOf("alive = false") in 0 until block.indexOf("releaseFinishedNow(completedTick)"))
    }
}
