package com.hyperboom.ui.overlay

import org.junit.Assert.*
import org.junit.Test

class OrbAnimationStateTest {
    @Test fun initialStateHasNoAnimationOrHistoricalUp() {
        val s = OrbAnimationState()
        assertFalse(s.active); assertFalse(s.shouldMount(true)); assertEquals(0, s.pendingReleaseTick)
    }
    @Test fun holdIsArmedOnlyOnceForBeginAndPresentPending() {
        val s = OrbAnimationState().beginHold()
        assertEquals(s, s.beginHold()); assertEquals(1, s.holdTick)
    }
    @Test fun upBeforeFirstCompositionRemainsPending() {
        val s = OrbAnimationState().beginHold().release()
        assertFalse(s.holding); assertTrue(s.active); assertEquals(1, s.pendingReleaseTick)
        assertTrue(s.shouldMount(true))
    }
    @Test fun gatedMountDoesNotConsumeUp() {
        val s = OrbAnimationState().beginHold().release()
        repeat(100) { assertFalse(s.shouldMount(false)); assertEquals(1, s.pendingReleaseTick) }
        assertTrue(s.shouldMount(true)); assertEquals(1, s.pendingReleaseTick)
    }
    @Test fun duplicateUpAndShowTextDoNotRestartRelease() {
        val s = OrbAnimationState().beginHold().release()
        assertEquals(s, s.release()); assertEquals(1, s.releaseTick)
    }
    @Test fun currentAcknowledgementStopsActualRenderer() {
        val s = OrbAnimationState().beginHold().release().complete(1)
        assertFalse(s.active); assertFalse(s.shouldMount(true)); assertEquals(0, s.pendingReleaseTick)
        assertEquals(1, s.completedReleaseTick)
    }
    @Test fun lateSuccessAfterAnimationFinishedDoesNotRemount() {
        val s = OrbAnimationState().beginHold().release().complete(1)
        repeat(20) { assertFalse(s.shouldMount(true)); assertEquals(0, s.pendingReleaseTick) }
    }
    @Test fun nextHoldDoesNotReplayPreviousUp() {
        val s = OrbAnimationState().beginHold().release().complete(1).beginHold()
        assertTrue(s.holding); assertTrue(s.active); assertEquals(2, s.holdTick)
        assertEquals(0, s.pendingReleaseTick); assertEquals(1, s.releaseTick)
    }
    @Test fun nextGestureEarlyUpHasItsOwnOwner() {
        val s = OrbAnimationState().beginHold().release().complete(1).beginHold().release()
        assertEquals(2, s.pendingReleaseTick); assertEquals(s.holdTick, s.releasedHoldTick)
    }
    @Test fun oldAcknowledgementCannotStopNewHeldGesture() {
        val s = OrbAnimationState().beginHold().release().beginHold()
        assertEquals(s, s.complete(1)); assertTrue(s.active)
    }
    @Test fun oldAcknowledgementCannotStopNewReleasedGesture() {
        val s = OrbAnimationState().beginHold().release().beginHold().release()
        assertEquals(s, s.complete(1)); assertTrue(s.active); assertEquals(2, s.pendingReleaseTick)
    }
    @Test fun failureStopsHeldSphereWithoutManufacturingUp() {
        val s = OrbAnimationState().beginHold().stop()
        assertFalse(s.holding); assertFalse(s.active); assertEquals(0, s.releaseTick)
        assertFalse(s.shouldMount(true))
    }
    @Test fun failureStopsReleasedSphereAndItsWaves() {
        val s = OrbAnimationState().beginHold().release().stop()
        assertFalse(s.active); assertEquals(0, s.pendingReleaseTick); assertFalse(s.shouldMount(true))
    }
    @Test fun fallbackCompletionPreventsPanelOverlayStaleFrame() {
        val s = OrbAnimationState().beginHold().release()
        val stopped = s.complete(s.releaseTick).stop()
        assertFalse(stopped.shouldMount(true)); assertEquals(s.releaseTick, stopped.completedReleaseTick)
    }
    @Test fun dismissalThenNewGestureDoesNotReuseOldOwnership() {
        val s = OrbAnimationState().beginHold().release().stop().beginHold().release()
        assertEquals(2, s.holdTick); assertEquals(2, s.pendingReleaseTick)
    }
    @Test fun collapsedMultipleGesturesOnlyExposeLatestRelease() {
        val s = OrbAnimationState().beginHold().release().beginHold().release().beginHold().release()
        assertEquals(3, s.holdTick); assertEquals(3, s.pendingReleaseTick)
        assertEquals(s, s.complete(2)); assertFalse(s.complete(3).shouldMount(true))
    }
    @Test fun acknowledgementWhileHoldingIsRejected() {
        val s = OrbAnimationState().beginHold()
        assertEquals(s, s.complete(1)); assertEquals(s, s.complete(0))
    }
    @Test fun longRealHoldHasNoTimeLimitOrBackgroundClock() {
        val s = OrbAnimationState().beginHold()
        repeat(10000) { assertEquals(0, s.pendingReleaseTick); assertTrue(s.shouldMount(true)) }
    }
}
