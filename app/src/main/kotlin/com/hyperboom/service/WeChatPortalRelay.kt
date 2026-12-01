package com.hyperboom.service

import android.graphics.Rect
import android.os.SystemClock
import com.hyperboom.capture.CaptureBounds
import com.hyperboom.capture.CaptureResult
import com.hyperboom.capture.PortalRoutingPolicy
import com.hyperboom.core.BoomLog
import com.hyperboom.capture.PortalSignalStore

/** Gesture-local native text/image signal for WeChat and QQ. Staging NEVER opens a panel. */
object WeChatPortalRelay {
    data class Signal(
        val sourcePackage: String,
        val textResult: CaptureResult?,
        val imageBounds: Rect?,
        val contentBounds: Rect?,
        val x: Float,
        val y: Float,
        val producedAt: Long,
    ) {
        val isImage: Boolean get() = textResult == null && imageBounds?.isEmpty == false
    }

    private val store = PortalSignalStore<Signal> { SystemClock.elapsedRealtime() }

    private fun stage(signal: Signal) {
        store.offer(PortalSignalStore.Event(
            signal.sourcePackage, signal.contentBounds?.let { CaptureBounds(it.left, it.top, it.right, it.bottom) },
            signal.x, signal.y, signal.producedAt, signal.isImage, signal,
        ))
    }

    fun offer(result: CaptureResult, bounds: Rect? = result.anchorRect, at: Long = SystemClock.elapsedRealtime()) {
        val pkg = result.packageName ?: return
        if (!PortalRoutingPolicy.supports(pkg)) return
        stage(Signal(pkg, result, null, bounds?.let { Rect(it) }, result.x, result.y, at))
        BoomLog.i("NativePortal", "staged text pkg=$pkg len=${result.text.length} bounds=$bounds")
    }

    fun offerImage(pkg: String, bounds: Rect, x: Float, y: Float, at: Long) {
        if (!PortalRoutingPolicy.supports(pkg) || bounds.isEmpty) return
        stage(Signal(pkg, null, Rect(bounds), Rect(bounds), x, y, at))
        BoomLog.i("NativePortal", "staged image pkg=$pkg bounds=$bounds")
    }

    fun beginGesture(startedAt: Long) { store.beginGesture(startedAt) }

    fun takeCurrent(packageName: String?, x: Float, y: Float, gestureStartedAt: Long): Signal? =
        store.takeCurrent(packageName, x, y, gestureStartedAt)

    /** Event-driven bounded wait; no polling, no blocking main thread, no continuing idle job. */
    suspend fun awaitCurrent(packageName: String?, x: Float, y: Float, gestureStartedAt: Long, waitMs: Long = PortalRoutingPolicy.WAIT_MS): Signal? =
        store.awaitCurrent(packageName, x, y, gestureStartedAt, waitMs)

    fun clear() { store.clear() }
}
