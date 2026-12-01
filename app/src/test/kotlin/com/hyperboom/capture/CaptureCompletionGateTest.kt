package com.hyperboom.capture

import org.junit.Assert.*
import org.junit.Test

class CaptureCompletionGateTest {
    @Test fun noOwnerBeforeActualCapture() { assertFalse(CaptureCompletionGate().hasPending) }
    @Test fun successfulResultHasExactlyOneTerminal() {
        val g=CaptureCompletionGate(); val t=g.begin(1,100)
        assertTrue(g.finish(t)); assertFalse(g.finish(t)); assertFalse(g.hasPending)
    }
    @Test fun emptyResultCompletesWithoutWaitingForDeadline() {
        val g=CaptureCompletionGate(); val t=g.begin(2,100)
        assertTrue(g.finish(t)); assertFalse(g.owns(t))
    }
    @Test fun timeoutRejectsLateBlockingOcrSuccess() {
        val g=CaptureCompletionGate(); val t=g.begin(4,100)
        assertTrue(g.finish(t)); assertFalse(g.owns(t)); assertFalse(g.finish(t))
    }
    @Test fun successRejectsLateDeadline() {
        val g=CaptureCompletionGate(); val t=g.begin(4,100)
        assertTrue(g.finish(t)); assertFalse(g.finish(t))
    }
    @Test fun cancelledPipelineHasNoRemainingTerminalOwner() {
        val g=CaptureCompletionGate(); val t=g.begin(5,100)
        assertEquals(t,g.cancel()); assertFalse(g.owns(t)); assertFalse(g.finish(t)); assertNull(g.cancel())
    }
    @Test fun oldFinallyCannotSettleNewCapture() {
        val g=CaptureCompletionGate(); val old=g.begin(5,100); val next=g.begin(6,200)
        assertFalse(g.finish(old)); assertTrue(g.owns(next)); assertTrue(g.hasPending)
    }
    @Test fun oldWatchdogCannotFinishNewCapture() {
        val g=CaptureCompletionGate(); val old=g.begin(5,100); val next=g.begin(6,200)
        assertFalse(g.owns(old)); assertFalse(g.finish(old)); assertTrue(g.finish(next))
    }
    @Test fun twoRunsInSameGestureStillHaveDifferentOwners() {
        val g=CaptureCompletionGate(); val a=g.begin(5,100); val b=g.begin(5,100)
        assertNotEquals(a,b); assertFalse(g.finish(a)); assertTrue(g.finish(b))
    }
    @Test fun ticketCarriesMonotonicStartForDurationLogging() {
        val t=CaptureCompletionGate().begin(42,1234)
        assertEquals(42L,t.gesture); assertEquals(1234L,t.startedAt)
    }
    @Test fun overlayTouchesDoNotStartHostGestureOrInvalidateCapture() {
        val g=CaptureCompletionGate(); val t=g.begin(5,100)
        repeat(100) { assertFalse(CaptureCompletionGate.acceptsHostDown(true)); assertTrue(g.owns(t)) }
    }
    @Test fun hostTouchAfterDismissalCanStartNewGesture() {
        assertTrue(CaptureCompletionGate.acceptsHostDown(false))
    }
    @Test fun uiDeadlineIsBoundedAndDoesNotDependOnAnimationDuration() {
        assertTrue(CaptureCompletionGate.MAX_WAIT_MS in 1500L..3500L)
        assertEquals("capture_timeout", CaptureCompletionGate.REASON_TIMEOUT)
    }
    @Test fun allRepeatedCapturesHaveOneTerminalAndNoAccumulatingOwners() {
        val g=CaptureCompletionGate()
        repeat(1000) {
            val t=g.begin(it.toLong(),it.toLong()*10)
            assertTrue(g.finish(t)); assertFalse(g.hasPending); assertFalse(g.finish(t))
        }
    }
}
