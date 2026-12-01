package com.hyperboom.core

/**
 * Reuse this gesture's completed/in-flight capture, otherwise capture once before reveal.
 * Kept independent of Android pixels so cold starts, cancellation and ownership are testable.
 */
object OrbBackdropAcquisition {
    suspend fun <T : Any> acquire(
        take: () -> T?,
        awaitPending: suspend () -> Unit,
        capture: () -> T?,
        usable: (T) -> Boolean,
        discard: (T) -> Unit,
        active: () -> Boolean,
    ): T? {
        fun accept(value: T?): T? {
            if (value == null) return null
            if (active() && usable(value)) return value
            discard(value)
            return null
        }
        if (!active()) return null
        accept(take())?.let { return it }
        if (!active()) return null
        awaitPending()
        if (!active()) return null
        accept(take())?.let { return it }
        if (!active()) return null
        // Exactly one fresh attempt; never sample an old frame or a placeholder.
        return accept(capture())
    }
}
