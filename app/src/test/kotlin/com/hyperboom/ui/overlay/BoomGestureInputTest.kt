package com.hyperboom.ui.overlay

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import kotlin.coroutines.startCoroutine
import kotlin.coroutines.suspendCoroutine

/**
 * Drives the production suspend detector, including Compose awaitEachGesture/awaitFirstDown.
 * No Android host, test dispatcher, timers, or duplicate gesture state machine is involved.
 * Cancelling the detector job models disposal of pointerInput; an empty queue suspends and
 * must never be interpreted as UP. PointerEventPass is recorded to cover scroll handoff.
 * This fake tests scope-level detector logic, not Android MotionEvent conversion, Compose
 * platform dispatch/hit paths, real event-pass scheduling, graphicsLayer rendering, or UI.
 */
class BoomGestureInputTest {
    @Test fun downUpTapsExactlyOnce() = runBlocking {
        val input = Input().apply { down(); up() }
        val calls = Calls()
        runDetector(input, calls)
        assertEquals(listOf(0), calls.taps)
        assertTrue(calls.starts.isEmpty())
        assertTrue(calls.moves.isEmpty())
        assertEquals(0, calls.ends)
        assertTrue(input.changes.none { it.isConsumed })
    }

    @Test fun movementInsideHalfTouchSlopStillTapsDownAnchor() = runBlocking {
        // touchSlop=10, detector threshold=5; distance sqrt(3²+3²) remains below it.
        val input = Input().apply { down(); move(3f, 3f); up() }
        val calls = Calls()
        runDetector(input, calls)
        assertEquals(listOf(0), calls.taps)
        assertTrue(calls.starts.isEmpty())
        assertTrue(input.changes.none { it.isConsumed })
    }

    @Test fun horizontalDragSelectsAndUsesNearestHitInBlankSpace() = runBlocking {
        val input = Input().apply {
            down()
            move(6f, 1f) // Cross threshold and decide horizontal drag.
            move(20f, 2f)
            move(100f, 3f) // Outside hitTest: nearestHit must extend the range.
            up()
        }
        val calls = Calls()
        runDetector(input, calls)
        assertTrue(calls.taps.isEmpty())
        assertEquals(listOf(0 to false), calls.starts)
        assertEquals(listOf(Triple(0, 0, false), Triple(0, 2, false), Triple(0, 9, false)), calls.moves)
        assertEquals(listOf(Offset.Zero, Offset(6f, 1f), Offset(20f, 2f), Offset(100f, 3f), null), calls.positions)
        assertEquals(1, calls.ends)
        assertFalse(input.changes[0].isConsumed)
        assertTrue(input.changes[1].isConsumed)
        assertTrue(input.changes[2].isConsumed)
        assertTrue(input.changes[3].isConsumed)
    }

    @Test fun oneMoveThenUpSelectsWholeRange() = runBlocking {
        val input = Input().apply {
            down()
            move(40f, 1f) // The only MOVE crosses both slop and several glyphs.
            up()
        }
        val calls = Calls()
        runDetector(input, calls)
        assertTrue(calls.taps.isEmpty())
        assertEquals(listOf(0 to false), calls.starts)
        // The consumer receives the full anchor-to-hit range even with no second MOVE.
        assertEquals(listOf(Triple(0, 0, false), Triple(0, 4, false)), calls.moves)
        assertEquals(listOf(Offset.Zero, Offset(40f, 1f), null), calls.positions)
        assertEquals(1, calls.ends)
        assertFalse(input.changes[0].isConsumed)
        assertTrue("the threshold-crossing MOVE belongs to drag selection", input.changes[1].isConsumed)
        assertFalse(input.changes[2].isConsumed)
    }

    @Test fun selectedAnchorMakesWholeDragDeselectEvenIfSelectionChanges() = runBlocking {
        val input = Input().apply { down(); move(6f, 0f); move(20f, 0f); up() }
        val calls = Calls().apply { selected = setOf(0) }
        calls.afterStart = { calls.selected = emptySet() }
        runDetector(input, calls)
        assertEquals(listOf(0 to true), calls.starts)
        assertEquals(listOf(Triple(0, 0, true), Triple(0, 2, true)), calls.moves)
        assertTrue(calls.taps.isEmpty())
        assertEquals(1, calls.ends)
    }

    @Test fun verticalMovementHandsOffUntilUpThenAcceptsNextTap() = runBlocking {
        val input = Input().apply {
            down(); move(1f, 6f); move(20f, 30f); up()
            down(20f); up()
        }
        val calls = Calls()
        runDetector(input, calls)
        assertEquals(listOf(2), calls.taps)
        assertTrue(calls.starts.isEmpty())
        assertTrue(calls.moves.isEmpty())
        assertTrue(input.changes.none { it.isConsumed })
        assertTrue("awaitEachGesture must drain the scroll gesture", PointerEventPass.Final in input.passes)
    }

    @Test fun consecutiveShortTapsToggleSelectionWithoutLosingAnyUp() = runBlocking {
        val input = Input().apply {
            down(20f); up()
            down(20f); move(23f, 3f); up()
            down(30f); up()
            down(30f); up()
        }
        val calls = Calls()
        runDetector(input, calls)
        assertEquals(listOf(2, 2, 3, 3), calls.taps)
        assertTrue(calls.selected.isEmpty())
        assertTrue(calls.starts.isEmpty())
    }

    @Test fun disposalWhilePressedDoesNotInventTapAndNextDetectorCanTap() = runBlocking {
        for (jitter in listOf(false, true)) {
            val input = Input().apply { down(); if (jitter) move(2f, 2f) }
            val calls = Calls()
            runDetector(input, calls) // Exhaustion suspends; then cancel the actual job.
            assertTrue(calls.taps.isEmpty())
            assertTrue(calls.starts.isEmpty())
            assertEquals(0, calls.ends)
            assertTrue(input.changes.none { it.isConsumed })
        }
        val calls = Calls()
        runDetector(Input().apply { down(); up() }, calls)
        assertEquals(listOf(0), calls.taps)
    }

    @Test fun cancelledGestureDoesNotTapAndSameDetectorAcceptsNextDownUp() = runBlocking {
        val input = Input().apply {
            down(); move(2f, 2f); cancelGesture(); up()
            down(20f); up()
        }
        val calls = Calls()
        runDetector(input, calls)
        assertEquals(listOf(2), calls.taps)
        assertTrue(calls.starts.isEmpty())
        assertEquals(0, calls.ends)
        assertTrue(input.changes.none { it.isConsumed })
    }

    @Test fun cancelledDragCleansUpAndSameDetectorAcceptsNextTap() = runBlocking {
        val input = Input().apply {
            down(); move(6f, 0f); move(20f, 0f); cancelGesture(); up()
            down(30f); up()
        }
        val calls = Calls()
        runDetector(input, calls)
        assertEquals(listOf(3), calls.taps)
        assertEquals(listOf(0 to false), calls.starts)
        assertEquals(1, calls.ends)
        assertEquals(null, calls.positions.last())
    }

    @Test fun disposalDuringDragAlwaysEndsAndClearsPositionWithoutTap() = runBlocking {
        val input = Input().apply { down(); move(6f, 0f); move(20f, 1f) }
        val calls = Calls()
        runDetector(input, calls)
        assertTrue(calls.taps.isEmpty())
        assertEquals(listOf(0 to false), calls.starts)
        assertEquals(1, calls.ends)
        assertEquals(null, calls.positions.last())
        assertEquals(listOf(Triple(0, 0, false), Triple(0, 2, false)), calls.moves)
    }

    @Test fun clearControlConsumesPressAndClearsWithoutTapOrDragThenNextTapWorks() = runBlocking {
        val input = Input().apply {
            down(-10f); move(20f, 0f); up()
            down(20f); up()
        }
        val calls = Calls().apply { selected = setOf(0, 1) }
        runDetector(input, calls)
        assertEquals(1, calls.clears)
        assertEquals(listOf(2), calls.taps)
        assertEquals(setOf(2), calls.selected)
        assertTrue(calls.starts.isEmpty())
        assertTrue(input.changes[0].isConsumed)
        assertTrue(input.changes[1].isConsumed)
    }

    @Test fun disposalOfClearPressDoesNotClearOrTap() = runBlocking {
        val calls = Calls().apply { selected = setOf(1) }
        runDetector(Input().apply { down(-10f) }, calls)
        assertEquals(setOf(1), calls.selected)
        assertEquals(0, calls.clears)
        assertTrue(calls.taps.isEmpty())
    }

    @Test fun editVisualCentersToggleAtHalfReflowWithLiveRowOffsets() = runBlocking {
        assertEditVisualCentersToggle(reflow = 0.5f)
    }

    @Test fun editVisualCentersToggleAtFullReflowWithLiveRowOffsets() = runBlocking {
        assertEditVisualCentersToggle(reflow = 1f)
    }

    private suspend fun assertEditVisualCentersToggle(reflow: Float) =
        kotlinx.coroutines.coroutineScope {
            val layoutRect = Rect(40f, 60f, 60f, 80f)
            val entryRect = Rect(10f, 20f, 30f, 40f)
            val selectedScale = 1.2f
            val initialVisual = editVisualRect(
                layoutRect, entryRect, reflow, rowShift = 24f, dodge = 8f, scale = 1f,
            )
            val selectedVisual = editVisualRect(
                layoutRect, entryRect, reflow, rowShift = 80f, dodge = -6f, scale = selectedScale,
            )
            // Independent concrete coordinates also exercise translation and center scaling.
            assertEquals(
                if (reflow == 0.5f) Rect(33f, 64f, 53f, 84f) else Rect(48f, 84f, 68f, 104f),
                initialVisual,
            )
            assertEquals(
                if (reflow == 0.5f) Rect(17f, 118f, 41f, 142f) else Rect(32f, 138f, 56f, 162f),
                selectedVisual,
            )
            val otherRects = listOf(Rect(0f, 0f, 10f, 10f), Rect(170f, 170f, 190f, 190f))
            var visualRects = listOf(otherRects[0], initialVisual, otherRects[1])
            val oldVisualRects = visualRects
            var selected = setOf(0, 2) // Unrelated selected glyphs must survive both taps.
            val taps = mutableListOf<Int>()
            val snapshots = mutableListOf<Set<Int>>()
            val hitCenters = mutableListOf<Offset>()
            var dragCallbacks = 0
            var detectorStarts = 0
            val input = Input().apply {
                down(initialVisual.center.x, initialVisual.center.y); up()
                down(selectedVisual.center.x, selectedVisual.center.y); up()
            }
            val job = launch(start = CoroutineStart.UNDISPATCHED) {
                detectorStarts++
                input.awaitBoomGestures(
                    hitTest = { x, y ->
                        val point = Offset(x, y)
                        hitCenters += point
                        editHitGlyph(visualRects, point, maxDistance = 0f)
                    },
                    nearestHit = { x, y -> editHitGlyph(visualRects, Offset(x, y)) },
                    onTap = { index ->
                        taps += index
                        selected = if (index in selected) selected - index else selected + index
                        snapshots += selected
                        if (taps.size == 1) {
                            // Simulate the next draw's row avoidance and selected scale.
                            // The already-running detector must read the replacement list.
                            visualRects = listOf(
                                otherRects[0],
                                editVisualRect(
                                    layoutRect, entryRect, reflow,
                                    rowShift = 80f, dodge = -6f,
                                    scale = if (1 in selected) selectedScale else 1f,
                                ),
                                otherRects[1],
                            )
                            assertEquals(selectedVisual, visualRects[1])
                            assertNull(
                                "stale hit data must miss the second visual center",
                                editHitGlyph(oldVisualRects, selectedVisual.center, maxDistance = 0f),
                            )
                            assertEquals(
                                1,
                                editHitGlyph(visualRects, selectedVisual.center, maxDistance = 0f),
                            )
                        }
                    },
                    currentSelection = { selected },
                    onDragStart = { _, _ -> dragCallbacks++ },
                    onDragMove = { _, _, _ -> dragCallbacks++ },
                    onDragEnd = { dragCallbacks++ },
                )
            }
            try {
                assertEquals(0, input.remaining)
                assertTrue(job.isActive)
                assertEquals(1, detectorStarts)
                assertEquals(listOf(initialVisual.center, selectedVisual.center), hitCenters)
                assertEquals(listOf(1, 1), taps)
                assertEquals(listOf(setOf(0, 1, 2), setOf(0, 2)), snapshots)
                assertEquals(setOf(0, 2), selected)
                assertEquals(0, dragCallbacks)
                assertTrue(input.changes.none { it.isConsumed })
            } finally {
                job.cancelAndJoin()
            }
        }

    private suspend fun runDetector(input: Input, calls: Calls) =
        kotlinx.coroutines.coroutineScope {
            val job = launch(start = CoroutineStart.UNDISPATCHED) {
                input.awaitBoomGestures(
                    hitTest = { x, _ -> if (x in 0f..90f) (x / 10).toInt() else null },
                    nearestHit = { x, _ -> (x / 10).toInt().coerceIn(0, 9) },
                    onTap = { index ->
                        calls.taps += index
                        calls.selected = if (index in calls.selected) calls.selected - index else calls.selected + index
                    },
                    currentSelection = { calls.selected },
                    onDragStart = { anchor, deselect ->
                        calls.starts += anchor to deselect
                        calls.afterStart()
                    },
                    onDragMove = { anchor, hit, deselect -> calls.moves += Triple(anchor, hit, deselect) },
                    onDragEnd = { calls.ends++ },
                    onDragPosition = { calls.positions += it },
                    clearHitTest = { x, _ -> x < 0f },
                    onClearSelection = { calls.clears++; calls.selected = emptySet() },
                )
            }
            try {
                // UNDISPATCHED consumes every queued event synchronously before suspending.
                assertEquals("detector must consume the entire input script", 0, input.remaining)
                assertTrue("detector should wait for more input", job.isActive)
            } finally {
                job.cancelAndJoin()
            }
        }

    private class Calls {
        val taps = mutableListOf<Int>()
        val starts = mutableListOf<Pair<Int, Boolean>>()
        val moves = mutableListOf<Triple<Int, Int, Boolean>>()
        val positions = mutableListOf<Offset?>()
        var selected = emptySet<Int>()
        var ends = 0
        var clears = 0
        var afterStart: () -> Unit = {}
    }

    private class Input : PointerInputScope {
        override val density = 1f
        override val fontScale = 1f
        override val size = IntSize(200, 200)
        override val viewConfiguration = object : ViewConfiguration {
            override val longPressTimeoutMillis = 500L
            override val doubleTapTimeoutMillis = 300L
            override val doubleTapMinTimeMillis = 40L
            override val touchSlop = 10f
        }
        private var currentEvent = PointerEvent(emptyList())
            private set
        val changes = mutableListOf<PointerInputChange>()
        val passes = mutableListOf<PointerEventPass>()
        private val events = Channel<Result<PointerEvent>>(Channel.UNLIMITED)
        private var waiting: Continuation<Result<PointerEvent>>? = null
        var remaining = 0
            private set
        private var time = 0L
        private var position = Offset.Zero
        private var pressed = false

        fun down(x: Float = 0f, y: Float = 0f) = event(x, y, true)
        fun move(x: Float, y: Float) = event(x, y, true)
        fun up() = event(position.x, position.y, false)

        fun cancelGesture() {
            // Gesture cancellation while the pointerInput Job remains active.
            check(events.trySend(Result.failure(kotlinx.coroutines.CancellationException("gesture cancelled"))).isSuccess)
            remaining++
        }

        private fun event(x: Float, y: Float, nextPressed: Boolean) {
            val nextPosition = Offset(x, y)
            val change = PointerInputChange(
                id = PointerId(1L),
                uptimeMillis = time + 10L,
                position = nextPosition,
                pressed = nextPressed,
                previousUptimeMillis = time,
                previousPosition = position,
                previousPressed = pressed,
                isInitiallyConsumed = false,
                type = PointerType.Touch,
            )
            changes += change
            check(events.trySend(Result.success(PointerEvent(listOf(change)))).isSuccess)
            remaining++
            time += 10L
            position = nextPosition
            pressed = nextPressed
        }

        private val eventScope = object : AwaitPointerEventScope {
            override val density get() = this@Input.density
            override val fontScale get() = this@Input.fontScale
            override val size get() = this@Input.size
            override val viewConfiguration get() = this@Input.viewConfiguration
            override val currentEvent get() = this@Input.currentEvent

            override suspend fun awaitPointerEvent(pass: PointerEventPass): PointerEvent {
                passes += pass
                val result = events.tryReceive().getOrNull()
                    ?: suspendCoroutine { waiting = it }
                remaining--
                return result.getOrThrow().also { this@Input.currentEvent = it }
            }
        }

        override suspend fun <R> awaitPointerEventScope(
            block: suspend AwaitPointerEventScope.() -> R,
        ): R = suspendCancellableCoroutine { continuation ->
            // Compose's restricted event coroutine requires EmptyCoroutineContext.
            // Bridge pointerInput's Job cancellation explicitly, as the real scope does.
            continuation.invokeOnCancellation { cause ->
                val pending = waiting
                waiting = null
                pending?.resumeWith(Result.failure(cause ?: kotlinx.coroutines.CancellationException("input disposed")))
            }
            block.startCoroutine(eventScope, object : Continuation<R> {
                override val context = EmptyCoroutineContext
                override fun resumeWith(result: Result<R>) {
                    waiting = null
                    continuation.resumeWith(result)
                }
            })
        }
    }
}
