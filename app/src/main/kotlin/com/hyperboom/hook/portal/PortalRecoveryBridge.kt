package com.hyperboom.hook.portal

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import com.hyperboom.capture.PortalNativeEndpoint
import com.hyperboom.capture.PortalRecoveryPolicy
import com.hyperboom.hook.BoomProtocol
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean

/** Authenticated, event-driven repair in the native service's own process and UID. */
internal object PortalRecoveryBridge {
    private var owner = WeakReference<Context>(null)
    private var receiver: BroadcastReceiver? = null
    private var refreshedAt = 0L
    private val busy = AtomicBoolean(false)

    @Synchronized
    fun attach(service: Context) {
        if (owner.get() === service && receiver != null) return
        owner.get()?.let { old -> receiver?.let { runCatching { old.unregisterReceiver(it) } } }
        val candidate = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != BoomProtocol.ACTION_PORTAL_REFRESH) return
                val source = intent.getStringExtra(BoomProtocol.EXTRA_PKG)
                val at = intent.getLongExtra(BoomProtocol.EXTRA_CAPTURE_AT, 0L)
                val now = SystemClock.elapsedRealtime()
                // Shared sender identity grants visibility on receipt; do not require
                // package visibility before the authenticated sender has contacted us.
                val expectedUid = runCatching { context.packageManager.getApplicationInfo(BoomProtocol.TARGET_PACKAGE, 0).uid }
                    .getOrElse { PortalLog.w("Portal refresh sender lookup failed", it); return }
                if (!PortalRecoveryPolicy.authorized(sentFromUid, expectedUid, source, at, now)) {
                    PortalLog.w("Portal refresh rejected: untrusted sender or expired request")
                    return
                }
                synchronized(PortalRecoveryBridge) {
                    if (refreshedAt > 0L && now - refreshedAt < PortalRecoveryPolicy.COOLDOWN_MS) return
                    if (!busy.compareAndSet(false, true)) return
                    refreshedAt = now
                }
                val pending = goAsync()
                Thread({
                    try {
                        synchronized(PortalRecoveryBridge) {
                            if (owner.get() !== service) return@Thread
                            if (PortalNativeEndpoint.refresh(service)) {
                                PortalLog.i("Portal listener re-registered pkg=$source; WeChat/QQ not restarted")
                            } else {
                                PortalLog.i("Portal listener refresh deferred: native clipboard task active")
                            }
                        }
                    } catch (error: Throwable) {
                        PortalLog.w("Portal listener refresh failed", error)
                    } finally {
                        busy.set(false)
                        pending.finish()
                    }
                }, "HBPortalListenerRefresh").apply { isDaemon = true; start() }
            }
        }
        service.registerReceiver(candidate, IntentFilter(BoomProtocol.ACTION_PORTAL_REFRESH), Context.RECEIVER_EXPORTED)
        owner = WeakReference(service)
        receiver = candidate
        PortalLog.i("Portal authenticated refresh receiver attached")
    }

    @Synchronized
    fun detach(service: Context) {
        if (owner.get() !== service) return
        receiver?.let { runCatching { service.unregisterReceiver(it) } }
        receiver = null
        owner.clear()
    }
}
