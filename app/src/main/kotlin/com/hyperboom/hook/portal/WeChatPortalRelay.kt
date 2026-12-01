package com.hyperboom.hook.portal

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import com.hyperboom.hook.BoomProtocol

/** Native text or confirmed-image GEOMETRY → app. Never broadcast/duplicate a Bitmap. */
object WeChatPortalRelay {
    fun deliverText(context: Context, text: String, packageName: String?, x: Float, y: Float,
        bounds: Rect? = null, producedAt: Long = SystemClock.elapsedRealtime()) {
        if (text.isBlank()) return
        deliver(context, Intent(BoomProtocol.ACTION_WECHAT_TEXT).putExtra(BoomProtocol.EXTRA_TEXT, text), packageName, x, y, bounds, producedAt)
    }

    fun deliverImage(context: Context, packageName: String, x: Float, y: Float, bounds: Rect, producedAt: Long) {
        deliver(context, Intent(BoomProtocol.ACTION_PORTAL_IMAGE), packageName, x, y, bounds, producedAt)
    }

    private fun deliver(context: Context, intent: Intent, packageName: String?, x: Float, y: Float, bounds: Rect?, producedAt: Long) {
        runCatching {
            context.sendBroadcast(intent.apply {
                setClassName(BoomProtocol.TARGET_PACKAGE, BoomProtocol.RELAY_RECEIVER)
                putExtra(BoomProtocol.EXTRA_KEY, BoomProtocol.RELAY_KEY)
                putExtra(BoomProtocol.EXTRA_PKG, packageName)
                putExtra(BoomProtocol.EXTRA_X, x)
                putExtra(BoomProtocol.EXTRA_Y, y)
                putExtra(BoomProtocol.EXTRA_CAPTURE_AT, producedAt)
                bounds?.takeUnless { it.isEmpty }?.let {
                    putExtra(BoomProtocol.EXTRA_CHAR_L, it.left)
                    putExtra(BoomProtocol.EXTRA_CHAR_T, it.top)
                    putExtra(BoomProtocol.EXTRA_CHAR_R, it.right)
                    putExtra(BoomProtocol.EXTRA_CHAR_B, it.bottom)
                }
                addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES or Intent.FLAG_RECEIVER_FOREGROUND)
            })
        }.onFailure { PortalLog.w("Portal relay failed ${it.javaClass.simpleName}") }
    }
}
