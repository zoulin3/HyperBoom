package com.hyperboom.core;

import org.junit.Test;
import static org.junit.Assert.*;

public final class SystemUiPressGateTest {
    @Test public void allowedLongPressContinuesExactlyOnce() {
        SystemUiPressGate gate = new SystemUiPressGate();
        gate.reset();
        long token = gate.begin();
        assertNotNull(gate.accept(token));
        assertNull(gate.accept(token));
    }
    @Test public void fastReleaseDuringProbeIsReplayed() {
        SystemUiPressGate gate = new SystemUiPressGate();
        gate.reset();
        long token = gate.begin();
        assertTrue(gate.deferRelease(70, 80, 10, 20));
        SystemUiPressGate.Replay replay = gate.accept(token);
        assertNotNull(replay.release);
        assertEquals(70f, replay.release.x, 0f);
        assertEquals(80f, replay.release.y, 0f);
        assertEquals(10f, replay.release.startX, 0f);
        assertEquals(20f, replay.release.startY, 0f);
    }
    @Test public void latestDragIsReplayedBeforeRelease() {
        SystemUiPressGate gate = new SystemUiPressGate();
        gate.reset();
        long token = gate.begin();
        assertTrue(gate.deferDrag(20, 30));
        assertTrue(gate.deferDrag(70, 80));
        assertTrue(gate.deferRelease(70, 80, 10, 15));
        SystemUiPressGate.Replay replay = gate.accept(token);
        assertEquals(70f, replay.drag.x, 0f);
        assertEquals(80f, replay.drag.y, 0f);
        assertNotNull(replay.release);
    }
    @Test public void rejectedPanelNeverReplaysReleaseOrDrag() {
        SystemUiPressGate gate = new SystemUiPressGate();
        gate.reset();
        long token = gate.begin();
        gate.deferDrag(50, 60);
        gate.deferRelease(50, 60, 10, 20);
        assertTrue(gate.reject(token));
        assertNull(gate.accept(token));
        assertEquals(-1L, gate.begin());
        assertTrue(gate.isRejected());
    }
    @Test public void cancellationInvalidatesLateProbeCompletion() {
        SystemUiPressGate gate = new SystemUiPressGate();
        gate.reset();
        long token = gate.begin();
        gate.reset();
        assertNull(gate.accept(token));
        assertFalse(gate.reject(token));
        assertFalse(gate.isRejected());
    }
    @Test public void oldProbeCannotRejectANewGesture() {
        SystemUiPressGate gate = new SystemUiPressGate();
        long old = gate.reset();
        gate.begin();
        long current = gate.reset();
        gate.begin();
        assertFalse(gate.reject(old));
        assertNotNull(gate.accept(current));
    }
    @Test public void nextDownClearsPanelRejection() {
        SystemUiPressGate gate = new SystemUiPressGate();
        long token = gate.reset();
        gate.reject(token);
        long next = gate.reset();
        assertFalse(gate.isRejected());
        assertEquals(next, gate.begin());
        assertNotNull(gate.accept(next));
    }
    @Test public void duplicateLongPressDoesNotStartSecondProbe() {
        SystemUiPressGate gate = new SystemUiPressGate();
        gate.reset();
        assertTrue(gate.begin() >= 0);
        assertEquals(-1L, gate.begin());
    }
    @Test public void ordinaryReleaseAndDragDoNotBecomeDeferred() {
        SystemUiPressGate gate = new SystemUiPressGate();
        gate.reset();
        assertFalse(gate.deferRelease(10, 20, 10, 20));
        assertFalse(gate.deferDrag(10, 20));
    }
    @Test public void coldStartWithoutDownCanStillBeGated() {
        SystemUiPressGate gate = new SystemUiPressGate();
        long token = gate.begin();
        assertTrue(token >= 0);
        gate.deferRelease(10, 20, 10, 20);
        assertNotNull(gate.accept(token).release);
    }
}
