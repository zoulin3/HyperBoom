package com.hyperboom.service

import android.app.BroadcastOptions
import android.content.Context
import android.content.Intent
import com.hyperboom.core.BoomLog
import com.hyperboom.hook.BoomProtocol
import com.hyperboom.hook.portal.PortalSuppressHooks

/** A one-shot service-to-portal signal, not an app restart, UI action or synthetic gesture. */
internal object PortalRecoveryClient {
    fun request(context: Context, source: String, at: Long) {
        runCatching {
            val options = BroadcastOptions.makeBasic()
            options.setShareIdentityEnabled(true)
            context.sendBroadcast(Intent(BoomProtocol.ACTION_PORTAL_REFRESH)
                .setPackage(PortalSuppressHooks.PORTAL_PACKAGE)
                .putExtra(BoomProtocol.EXTRA_PKG, source)
                .putExtra(BoomProtocol.EXTRA_CAPTURE_AT, at), null, options.toBundle())
            BoomLog.i("NativePortal", "listener refresh requested after consecutive misses pkg=$source; no app restart")
        }.onFailure { BoomLog.w("NativePortal", "listener refresh request failed: ${it.javaClass.simpleName}") }
    }
}
