package com.hyperboom.capture

/** One bounded recovery when our feedback surface makes the source root inaccessible.
 * No retries while dragging, no timer/idle job, no relaunch or UiAutomation reconnect. */
internal object RootAccessRecovery {
    suspend fun <T> read(first: suspend () -> T, needsExposure: (T) -> Boolean,
        stillCurrent: () -> Boolean, recover: suspend () -> T?): T {
        val initial=first()
        if (!needsExposure(initial) || !stillCurrent()) return initial
        return recover()?.takeIf { stillCurrent() } ?: initial
    }
}
