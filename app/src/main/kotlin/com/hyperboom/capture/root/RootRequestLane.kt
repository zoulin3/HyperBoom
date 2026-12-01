package com.hyperboom.capture.root

import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/** A bounded, fair wait at real request time. No idle worker, polling, or second UiAutomation. */
internal class RootRequestLane {
    private val lock = ReentrantLock(true)
    fun acquire(controlProbe: Boolean): Boolean = if (controlProbe) {
        lock.tryLock(CONTROL_QUEUE_WAIT_MS,TimeUnit.MILLISECONDS)
    } else { lock.lock();true }
    fun release() { lock.unlock() }
    companion object { const val CONTROL_QUEUE_WAIT_MS = 450L }
}

/** Timed-out probes cannot donate an untagged reply to the next text/screenshot request. */
internal object RootReplyIdentity {
    fun matches(expected: String, actual: String): Boolean = expected.isNotEmpty() && expected == actual
}
