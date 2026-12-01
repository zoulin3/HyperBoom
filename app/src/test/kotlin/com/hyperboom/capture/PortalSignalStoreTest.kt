package com.hyperboom.capture

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PortalSignalStoreTest {
    private var now = 1500L
    private val text = CaptureBounds(100, 300, 900, 500)
    private fun event(payload: String, source: String = PortalRoutingPolicy.WECHAT, bounds: CaptureBounds? = text,
        at: Long = 1200L, image: Boolean = false) = PortalSignalStore.Event(source, bounds, 150f, 350f, at, image, payload)
    private fun store() = PortalSignalStore<String> { now }

    @Test fun textIsConsumedOnlyOnce() {
        val s = store();s.offer(event("native paragraph"))
        assertEquals("native paragraph", s.takeCurrent(PortalRoutingPolicy.WECHAT, 800f, 400f, 1000L))
        assertNull(s.takeCurrent(PortalRoutingPolicy.WECHAT, 800f, 400f, 1000L))
    }
    @Test fun earlyResultSurvivesDelayedDownWithinSchedulingAllowance() {
        val s = store();s.offer(event("native paragraph", at = 950L));s.beginGesture(1000L)
        assertEquals("native paragraph", s.takeCurrent(PortalRoutingPolicy.WECHAT, 150f, 350f, 1000L))
    }
    @Test fun previousGestureIsClearedAtNewDown() {
        val s = store();s.offer(event("old", at = 800L));s.beginGesture(1000L)
        assertNull(s.takeCurrent(PortalRoutingPolicy.WECHAT, 150f, 350f, 1000L))
    }
    @Test fun otherSourceCannotOverwriteCurrentGestureResult() {
        val s = store();s.offer(event("wechat"));s.offer(event("qq", source = PortalRoutingPolicy.QQ))
        assertEquals("wechat", s.takeCurrent(PortalRoutingPolicy.WECHAT, 150f, 350f, 1000L))
        assertEquals("qq", s.takeCurrent(PortalRoutingPolicy.QQ, 150f, 350f, 1000L))
    }
    @Test fun queueHasAHardFourEventBound() {
        val s = store()
        repeat(5) { s.offer(event("$it", bounds = CaptureBounds(100 + it * 200, 300, 250 + it * 200, 500)).copy(x = 150f + it * 200)) }
        assertNull(s.takeCurrent(PortalRoutingPolicy.WECHAT, 150f, 350f, 1000L))
        assertEquals("4", s.takeCurrent(PortalRoutingPolicy.WECHAT, 950f, 350f, 1000L))
    }
    @Test fun lateNativeArrivalCompletesBoundedEventWait() = runBlocking {
        val s = store()
        val pending = async(start = CoroutineStart.UNDISPATCHED) { s.awaitCurrent(PortalRoutingPolicy.WECHAT, 800f, 400f, 1000L) }
        assertFalse(pending.isCompleted)
        s.offer(event("late native"))
        assertEquals("late native", pending.await())
    }
    @Test fun cancellationLeavesNoContinuingWaitOrCapturedGesture() = runBlocking {
        val s = store()
        val pending = async(start = CoroutineStart.UNDISPATCHED) { s.awaitCurrent(PortalRoutingPolicy.WECHAT, 150f, 350f, 1000L) }
        pending.cancelAndJoin()
        assertTrue(pending.isCancelled)
        s.offer(event("next event"))
        assertEquals("next event", s.takeCurrent(PortalRoutingPolicy.WECHAT, 150f, 350f, 1000L))
    }
    @Test fun unmatchedWaitReturnsNullAfterFixedTimeout() = runBlocking {
        val s = store();s.offer(event("wrong source", source = PortalRoutingPolicy.QQ))
        assertNull(s.awaitCurrent(PortalRoutingPolicy.WECHAT, 150f, 350f, 1000L))
    }
    @Test fun imageCannotBeConsumedFromOutsideItsActualBounds() {
        val s = store();s.offer(event("image", image = true))
        assertNull(s.takeCurrent(PortalRoutingPolicy.WECHAT, 150f, 520f, 1000L))
        assertEquals("image", s.takeCurrent(PortalRoutingPolicy.WECHAT, 150f, 350f, 1000L))
    }
    @Test fun clearingStoreRemovesPendingImageEvidence() {
        val s = store();s.offer(event("image", image = true));s.clear()
        assertNull(s.takeCurrent(PortalRoutingPolicy.WECHAT, 150f, 350f, 1000L))
    }
    @Test fun signalAgeUsesTheSuppliedMonotonicClock() {
        val s = store();s.offer(event("old"));now = 5701L
        assertNull(s.takeCurrent(PortalRoutingPolicy.WECHAT, 150f, 350f, 1000L))
    }
}
