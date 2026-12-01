package com.hyperboom.capture

/** Native signals already arrive while root validates the touch. Charge that
 * elapsed time to the existing bounded native wait, rather than adding a fresh
 * 650 ms after every root reply. No background task, polling or shorter TTL.
 */
internal object PortalWaitBudget {
    fun remaining(startedAt: Long, now: Long, maximum: Long = PortalRoutingPolicy.WAIT_MS): Long {
        val elapsed = (now - startedAt).coerceAtLeast(0L)
        return (maximum.coerceAtLeast(0L) - elapsed).coerceAtLeast(0L)
    }
}
