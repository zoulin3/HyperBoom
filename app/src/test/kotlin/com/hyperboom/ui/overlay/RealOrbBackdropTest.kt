package com.hyperboom.ui.overlay

import com.hyperboom.core.OrbBackdropAcquisition
import com.hyperboom.core.OrbBackdropPresentationGate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class RealOrbBackdropTest {
    private data class Frame(val source: String, val usable: Boolean = true)

    @Test fun completedImageAvoidsWaitingAndRecapturing() = runBlocking<Unit> {
        val real = Frame("current-screen")
        val actual = OrbBackdropAcquisition.acquire(
            take = { real }, awaitPending = { fail("should not wait") },
            capture = { fail("should not recapture"); null },
            usable = { it.usable }, discard = { fail("should not discard") }, active = { true },
        )
        assertSame(real, actual)
    }

    @Test fun coldStartCapturesOneRealFrame() = runBlocking<Unit> {
        var captures = 0
        val real = Frame("cold-current-screen")
        val actual = OrbBackdropAcquisition.acquire(
            take = { null as Frame? }, awaitPending = {},
            capture = { captures++; real }, usable = { it.usable }, discard = {}, active = { true },
        )
        assertSame(real, actual)
        assertEquals(1, captures)
    }

    @Test fun unfinishedPrefetchIsSharedInsteadOfDuplicated() = runBlocking<Unit> {
        val complete = CompletableDeferred<Unit>()
        var slot: Frame? = null
        var captures = 0
        val real = Frame("late-current-screen")
        val job = async(start = CoroutineStart.UNDISPATCHED) {
            OrbBackdropAcquisition.acquire(
                take = { slot.also { slot = null } }, awaitPending = { complete.await() },
                capture = { captures++; Frame("wrong-extra-capture") },
                usable = { it.usable }, discard = {}, active = { true },
            )
        }
        assertFalse(job.isCompleted)
        slot = real
        complete.complete(Unit)
        assertSame(real, job.await())
        assertEquals(0, captures)
        assertNull(slot)
    }

    @Test fun blankPrefetchIsRecycledThenFreshFrameIsCaptured() = runBlocking<Unit> {
        var slot: Frame? = Frame("secure-black", false)
        val discarded = mutableListOf<Frame>()
        val real = Frame("fresh-screen-before-reveal")
        val result = OrbBackdropAcquisition.acquire(
            take = { slot.also { slot = null } }, awaitPending = {}, capture = { real },
            usable = { it.usable }, discard = { discarded += it }, active = { true },
        )
        assertSame(real, result)
        assertEquals(listOf(Frame("secure-black", false)), discarded)
    }

    @Test fun cancelledPresentationDoesNotCaptureAnything() = runBlocking<Unit> {
        val result = OrbBackdropAcquisition.acquire<Frame>(
            take = { fail("cancelled"); null }, awaitPending = { fail("cancelled") },
            capture = { fail("cancelled"); null }, usable = { true }, discard = {}, active = { false },
        )
        assertNull(result)
    }

    @Test fun cancellationDuringPrefetchWaitSkipsFreshCapture() = runBlocking<Unit> {
        val complete = CompletableDeferred<Unit>()
        var active = true
        var captures = 0
        val job = async(start = CoroutineStart.UNDISPATCHED) {
            OrbBackdropAcquisition.acquire<Frame>(
                take = { null }, awaitPending = { complete.await() },
                capture = { captures++; Frame("wrong") }, usable = { true }, discard = {}, active = { active },
            )
        }
        active = false
        complete.complete(Unit)
        assertNull(job.await())
        assertEquals(0, captures)
    }

    @Test fun aLateCaptureAfterCancellationIsRecycled() = runBlocking<Unit> {
        var active = true
        val real = Frame("too-late")
        val discarded = mutableListOf<Frame>()
        val result = OrbBackdropAcquisition.acquire<Frame>(
            take = { null }, awaitPending = {}, capture = { active = false; real },
            usable = { true }, discard = { discarded += it }, active = { active },
        )
        assertNull(result)
        assertEquals(listOf(real), discarded)
    }

    @Test fun failedCaptureNeverInventsATextureOrLoops() = runBlocking<Unit> {
        var attempts = 0
        val result = OrbBackdropAcquisition.acquire<Frame>(
            take = { null }, awaitPending = {}, capture = { attempts++; null },
            usable = { true }, discard = {}, active = { true },
        )
        assertNull(result)
        assertEquals(1, attempts)
    }

    @Test fun blankFreshCaptureIsNotAcceptedAsRealRefraction() = runBlocking<Unit> {
        val blank = Frame("black", false)
        var discarded = 0
        val result = OrbBackdropAcquisition.acquire<Frame>(
            take = { null }, awaitPending = {}, capture = { blank },
            usable = { it.usable }, discard = { discarded++ }, active = { true },
        )
        assertNull(result)
        assertEquals(1, discarded)
    }

    @Test fun captureAndTimeoutCanRevealOnlyOnce() {
        val gate = OrbBackdropPresentationGate()
        val ticket = gate.begin()
        assertTrue(gate.waiting)
        assertTrue(gate.finish(ticket))
        assertFalse(gate.waiting)
        assertFalse(gate.finish(ticket))
    }

    @Test fun oldCaptureCannotRevealANewerGesture() {
        val gate = OrbBackdropPresentationGate()
        val old = gate.begin()
        val current = gate.begin()
        assertFalse(gate.owns(old))
        assertFalse(gate.finish(old))
        assertTrue(gate.owns(current))
        assertTrue(gate.finish(current))
    }

    @Test fun hidingInvalidatesALateCapture() {
        val gate = OrbBackdropPresentationGate()
        val ticket = gate.begin()
        gate.cancel()
        assertFalse(gate.waiting)
        assertFalse(gate.owns(ticket))
        assertFalse(gate.finish(ticket))
    }

    @Test fun waitIsBoundedNotAPermanentBackgroundService() {
        assertTrue(OrbBackdropPresentationGate.MAX_WAIT_MS in 500L..2500L)
    }

    @Test fun upBeforeFirstCompositionPreservesThePhysicalPress() {
        val state = OverlayHostState()
        state.beginOrbHold()
        state.presentPending(100f, 200f)
        state.signalRelease()
        assertEquals(1, state.orbHoldTickFlow.value)
        assertEquals(1, state.releaseTickFlow.value)
        assertFalse(state.orbHoldingFlow.value)
        assertFalse(state.orbPresentationReadyFlow.value)
        state.setOrbPresentationReady(true)
        assertEquals(1, state.orbHoldTickFlow.value)
        assertEquals(1, state.releaseTickFlow.value)
    }

    @Test fun repeatedArmDoesNotCountTwoGestures() {
        val state = OverlayHostState()
        state.beginOrbHold()
        state.beginOrbHold()
        state.presentPending(2f, 3f)
        assertEquals(1, state.orbHoldTickFlow.value)
        state.signalRelease()
        state.signalRelease()
        state.beginOrbHold()
        assertEquals(2, state.orbHoldTickFlow.value)
        assertEquals(1, state.releaseTickFlow.value)
    }

    @Test fun hideClearsPresentationReadiness() {
        val state = OverlayHostState()
        state.setOrbPresentationReady(true)
        state.hide()
        assertFalse(state.orbPresentationReadyFlow.value)
    }

    @Test fun animationMountIsGatedAndUsesThePhysicalCounter() {
        val source = java.io.File("src/main/kotlin/com/hyperboom/ui/overlay/BoomOverlayContent.kt").readText()
        assertTrue(source.contains("orbAnimationState?.shouldMount(orbPresentationReady)"))
        assertTrue(source.contains("if (mountOrb) OrbLayerSlot("))
        assertTrue(source.contains("val holdSignal = orbAnimationState?.holdTick"))
        assertTrue(source.contains("val releaseSignal = orbAnimationState?.pendingReleaseTick"))
        // Early UP remains pending across the readiness gate; completed animation
        // cannot remount over an expanded panel.
        val earlyUp = OrbAnimationState().beginHold().release()
        assertEquals(1, earlyUp.pendingReleaseTick)
        assertTrue(earlyUp.shouldMount(true))
        assertFalse(earlyUp.complete(1).shouldMount(true))
    }

    @Test fun controllerCannotRevealBeforeCaptureReadiness() {
        val source = java.io.File("src/main/kotlin/com/hyperboom/service/BoomOverlayController.kt").readText()
        val reveal = source.substringAfter("private fun reveal(container: FrameLayout) {").substringBefore("/**")
        /*
         * reveal 的第一道闸门现在同时挡两种情况：
         * 背景图还没就绪（backdropGate.waiting），
         * 以及"正以本窗口作为像素来源"（sourceAccessWindow === container，此时下层是干净的）。
         * 旧断言写死了第一种的完整字符串，第二个条件加进来后就对不上了 ——
         * 语义没变（没就绪就不许 reveal），只是条件变多。
         */
        assertTrue(reveal.contains("if (backdropGate.waiting"))
        assertTrue(source.contains("OrbBackdropAcquisition.acquire("))
        assertTrue(source.contains("state.setOrbPresentationReady(true)"))
        assertTrue(source.contains("orbHoldTick = orbHoldTick"))
    }
}
