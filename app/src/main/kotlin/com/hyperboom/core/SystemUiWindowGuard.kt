package com.hyperboom.core

import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Event-driven WMS preflight. No idle polling, window listener, or animation/frame callback.
 * All IPC runs on IO. A short cache only coalesces adjacent checks in the same capture phase;
 * LONG_PRESS and the final publication explicitly require a new snapshot.
 */
object SystemUiWindowGuard {
    private data class Sample(val at: Long, val reason: String?, val dump: String?)
    @Volatile private var sample: Sample? = null
    private val lock = Any()
    private const val COALESCE_MS = 120L

    suspend fun exclusionReason(forceFresh: Boolean = false): String? =
        withContext(Dispatchers.IO) { exclusionReasonBlocking(forceFresh) }

    internal data class DownWindow(val reason: String?, val origin: com.hyperboom.capture.PressContentWindow?)

    /** Freeze the DOWN sample under the same lock, before a later long-press check can overwrite it. */
    internal suspend fun downWindow(pkg: String?, x: Float, y: Float, startedAt: Long): DownWindow =
        withContext(Dispatchers.IO) {
            synchronized(lock) {
                val reason = exclusionReasonBlocking(true)
                DownWindow(reason,if (reason == null) contentOrigin(pkg,x,y,startedAt) else null)
            }
        }

    /** Reuses the fresh DOWN preflight: no additional dumpsys and no main-thread blocking. */
    internal fun contentOrigin(pkg: String?, x: Float, y: Float, startedAt: Long): com.hyperboom.capture.PressContentWindow? {
        val current = sample ?: return null
        if (current.reason != null || SystemClock.elapsedRealtime()-current.at !in 0L..650L) return null
        return com.hyperboom.capture.PressContentWindowPolicy.begin(current.dump,pkg,x,y,startedAt)
    }

    /** Publication calls this only AFTER its fresh system-window check. */
    internal suspend fun validateContentOrigin(origin: com.hyperboom.capture.PressContentWindow, x: Float, y: Float): String? =
        withContext(Dispatchers.IO) {
            synchronized(lock) {
                // Expired cache is not evidence of a page change. Read one fresh snapshot
                // off the main thread, then validate that very sample under the same lock.
                val reason = exclusionReasonBlocking(false)
                if (reason != null) reason else com.hyperboom.capture.PressContentWindowPolicy.validate(
                    origin,sample?.dump,x,y,SystemClock.elapsedRealtime()).reason
            }
        }

    /** Certify that the existing screenshot was acquired BEFORE any native app menu.
     * Reuses the DOWN identity and makes one bounded post-acquisition metadata check;
     * quick cancelled taps never reach this path. No pixels or user text are retained here. */
    internal fun certifyPreMenuPixels(origin: com.hyperboom.capture.PressContentWindow?,x: Float,y: Float): Boolean = synchronized(lock) {
        if (origin==null || exclusionReasonBlocking(true)!=null) return@synchronized false
        val v=com.hyperboom.capture.PressContentWindowPolicy.validate(origin,sample?.dump,x,y,SystemClock.elapsedRealtime())
        v.valid && v.nativePopupTokens.isEmpty()
    }

    /** Caller must already be on an IO/background thread. */
    fun exclusionReasonBlocking(forceFresh: Boolean = false): String? = synchronized(lock) {
        val now = SystemClock.elapsedRealtime()
        val cached = sample
        if (!forceFresh && cached != null && now - cached.at in 0L..COALESCE_MS) {
            return@synchronized cached.reason
        }
        val result = RootShell.exec("/system/bin/dumpsys -t 1 window -a", 1500L)
        val reason = if (result.ok) {
            SystemUiWindowPolicy.exclusionReason(result.output, 0)
        } else {
            SystemUiWindowPolicy.STATE_UNAVAILABLE
        }
        sample = Sample(SystemClock.elapsedRealtime(), reason, result.output.takeIf { result.ok })
        reason
    }
}
