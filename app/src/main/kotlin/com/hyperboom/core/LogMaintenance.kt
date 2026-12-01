package com.hyperboom.core

/** Call on a worker thread. Logger settings remain unchanged and future events
 * continue recording normally. No device/system log or source content is read.
 */
object LogMaintenance {
    fun clearAll(): LogClearPolicy.Result = BoomLog.clear() + DebugTrace.clear()
}
