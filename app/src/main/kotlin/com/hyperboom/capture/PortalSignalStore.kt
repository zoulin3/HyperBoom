package com.hyperboom.capture

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Bounded, gesture-local native evidence. Event wait only; no screenshot, polling or idle job. */
internal class PortalSignalStore<T>(private val now: () -> Long) {
    data class Event<T>(
        val source: String,
        val bounds: CaptureBounds?,
        val x: Float,
        val y: Float,
        val producedAt: Long,
        val image: Boolean,
        val payload: T,
    )

    private val events = MutableStateFlow<List<Event<T>>>(emptyList())
    private val lock = Any()

    fun offer(event: Event<T>) {
        if (!PortalRoutingPolicy.supports(event.source) || event.producedAt <= 0L) return
        synchronized(lock) {
            val fresh = events.value.filter { now() - it.producedAt in 0L..PortalRoutingPolicy.MAX_AGE_MS }
            events.value = (fresh.takeLast(3) + event).takeLast(4)
        }
    }

    /** Do not clear a valid capture delivered just before a delayed DOWN socket callback. */
    fun beginGesture(startedAt: Long) = synchronized(lock) {
        events.value = events.value.filter {
            it.producedAt >= startedAt - 100L && now() - it.producedAt in 0L..PortalRoutingPolicy.MAX_AGE_MS
        }
    }

    private fun matches(event: Event<T>, source: String?, x: Float, y: Float, startedAt: Long): Boolean =
        PortalRoutingPolicy.matches(event.source, source, event.producedAt, startedAt, now(), event.x, event.y, x, y, event.bounds) &&
            (!event.image || event.bounds?.contains(x, y) == true)

    fun takeCurrent(source: String?, x: Float, y: Float, startedAt: Long): T? = synchronized(lock) {
        val event = events.value.lastOrNull { matches(it, source, x, y, startedAt) } ?: return@synchronized null
        events.value = events.value.filterNot { it === event }
        event.payload
    }

    suspend fun awaitCurrent(source: String?, x: Float, y: Float, startedAt: Long, waitMs: Long = PortalRoutingPolicy.WAIT_MS): T? {
        takeCurrent(source, x, y, startedAt)?.let { return it }
        if (waitMs <= 0L) return null
        withTimeoutOrNull(waitMs.coerceAtMost(PortalRoutingPolicy.WAIT_MS)) {
            events.first { list -> list.any { matches(it, source, x, y, startedAt) } }
        } ?: return null
        return takeCurrent(source, x, y, startedAt)
    }

    fun clear() = synchronized(lock) { events.value = emptyList() }
}
