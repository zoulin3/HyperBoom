package com.hyperboom.ui.overlay

import org.junit.Assert.*
import org.junit.Test

/**
 * Regression for "first recognition after the app is killed shows no orb".
 *
 * A cold start used to create two overlay controllers: beginHaloHold() armed the
 * throwaway one and showHalo() used the other, so the UP never emitted a release
 * for the sphere, while the panel (separate path) still appeared.
 */
class OrbHoldReleaseArmingTest {
    @Test fun oneReleasePerPressEvenWhenTwoCallersFire() {
        val state = OverlayHostState()
        state.beginOrbHold()
        state.signalRelease() // real UP
        val afterUp = state.releaseTickFlow.value
        state.signalRelease() // showText's idempotent call
        assertEquals(afterUp, state.releaseTickFlow.value)
        assertEquals(1, afterUp)
    }

    @Test fun releaseStillWorksWhenOnlyThePendingPathIsUsed() {
        val state = OverlayHostState()
        state.beginOrbHold()
        state.signalRelease()
        assertTrue(state.releaseTickFlow.value > 0)
        assertFalse(state.orbHoldingFlow.value)
    }

    @Test fun releaseIsNotLostAfterTheOrbLevelWasConsumedElsewhere() {
        val state = OverlayHostState()
        state.beginOrbHold()
        // Another subsystem already dropped the level without releasing.
        state.presentPending(10f, 20f)
        state.signalRelease()
        assertEquals(1, state.releaseTickFlow.value)
    }

    @Test fun secondGestureGetsItsOwnRelease() {
        val state = OverlayHostState()
        repeat(3) {
            state.beginOrbHold()
            state.signalRelease()
        }
        assertEquals(3, state.releaseTickFlow.value)
    }

    @Test fun hideDisarmsSoAStaleUpCannotStartARelease() {
        val state = OverlayHostState()
        state.beginOrbHold()
        state.hide()
        val before = state.releaseTickFlow.value
        state.signalRelease()
        assertEquals(before, state.releaseTickFlow.value)
        assertFalse(state.orbHoldingFlow.value)
    }

    @Test fun completionIsScopedToTheCurrentReleaseTick() {
        val state = OverlayHostState()
        state.beginOrbHold()
        state.signalRelease()
        val tick = state.releaseTickFlow.value
        state.markOrbReleaseFinished(tick - 1)
        assertEquals(0, state.orbReleaseFinishedTickFlow.value)
        state.markOrbReleaseFinished(tick)
        assertEquals(tick, state.orbReleaseFinishedTickFlow.value)
    }
}
