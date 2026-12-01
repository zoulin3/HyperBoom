package com.hyperboom.core

/** One bounded capture per presentation. No polling, periodic work or animation clock. */
class OrbBackdropPresentationGate {
    private var sequence = 0
    private var pending = false

    @get:Synchronized
    val waiting: Boolean get() = pending

    @Synchronized fun begin(): Int {
        sequence += 1
        pending = true
        return sequence
    }

    @Synchronized fun owns(ticket: Int): Boolean = pending && ticket == sequence

    /** Capture completion and timeout compete; only one can reveal this presentation. */
    @Synchronized fun finish(ticket: Int): Boolean {
        if (!pending || ticket != sequence) return false
        pending = false
        return true
    }

    @Synchronized fun cancel() {
        sequence += 1
        pending = false
    }

    companion object {
        const val MAX_WAIT_MS = 2000L
    }
}
