package com.hyperboom.capture

/** Exactly one terminal owner for each capture. A one-shot UI deadline competes
 * with root/OCR completion; late blocking IO and an older finally cannot publish.
 * There is no timer, polling, coroutine or Android dependency in this policy.
 */
class CaptureCompletionGate {
    data class Ticket(val run: Long, val gesture: Long, val startedAt: Long)

    private var sequence = 0L
    private var pending: Ticket? = null

    @Synchronized fun begin(gesture: Long, startedAt: Long): Ticket {
        val ticket = Ticket(++sequence, gesture, startedAt)
        pending = ticket
        return ticket
    }

    @Synchronized fun owns(ticket: Ticket): Boolean = pending == ticket

    @Synchronized fun finish(ticket: Ticket): Boolean {
        if (pending != ticket) return false
        pending = null
        return true
    }

    @Synchronized fun cancel(): Ticket? = pending.also { pending = null }

    @get:Synchronized val hasPending: Boolean get() = pending != null

    companion object {
        const val MAX_WAIT_MS = 3000L
        const val REASON_TIMEOUT = "capture_timeout"
        const val REASON_ABORTED = "capture_aborted"

        /** Touches on our pending/result/failure surface are not new host gestures. */
        fun acceptsHostDown(overlayOwnsPresentation: Boolean): Boolean = !overlayOwnsPresentation
    }
}
