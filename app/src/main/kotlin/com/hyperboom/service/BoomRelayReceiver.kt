package com.hyperboom.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import com.hyperboom.HyperBoomApp
import com.hyperboom.capture.CaptureResult
import com.hyperboom.capture.PortalRoutingPolicy
import com.hyperboom.core.BoomLog
import com.hyperboom.hook.BoomProtocol

/**
 * 接收 LSP 模块（运行在传送门进程里）发来的取词结果。
 *
 * 这是 HyperBoom 传送门取词的投递出口：
 * 发送方是 `hook/portal/WeChatPortalRelay.kt`，
 * 它用 `setClassName` 显式投递，不依赖隐式广播解析。
 *
 * ## 2026-11-29 审计：删掉了两条死分支
 *
 * | 分支 | 诊断 |
 * |---|---|
 * | `ACTION_BOOM` / `handleBoom` | 全仓无发送者。`BoomModule` 已不安装任何
 *   LSP 取词钩子（见其 `onPackageReady` 末尾），历史统计里 `LSP_TEXT` 命中 0 次 |
 * | `ACTION_REQUEST_CONFIG` / `replyConfig` | 同样无发送者；它下发的
 *   `EXTRA_THUMB_THRESHOLD` 被误填成"额外按住毫秒数"，是该链路从未工作的直接原因之一 |
 *
 * 保留这两条会让读者以为存在一条精确字符下标取词路径，实际取词只走
 * root 节点树（`capture/root/`）与传送门原生回调（`hook/portal/`）。
 *
 * 注意：[BoomProtocol.RELAY_KEY] 只是过滤无关广播的固定标记，不是密钥。
 * 真正的发送方限制由 `AndroidManifest.xml` 里的
 * `com.hyperboom.permission.RELAY` 与 `android:permission` 承担。
 */
class BoomRelayReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            BoomProtocol.ACTION_WECHAT_TEXT -> handleWeChatText(context, intent)
            BoomProtocol.ACTION_PORTAL_IMAGE -> handlePortalImage(context, intent)
        }
    }

    /**
     * 微信传送门取词结果。
     *
     * 传送门只给"整段文字 + 内容矩形"，**没有字符下标**。
     * 所以这里把 `anchorOffset` 设成整段中点 —— 分词后
     * `markerTileIndex` 会从那个位置开始找最近的词块，
     * 圆点大致落在用户按的那一带。
     *
     * 有真实触点坐标时（`EXTRA_X/Y`）会一并带上，
     * 浮层侧优先用坐标定位，比 anchorOffset 更准。
     */
    private fun portalBounds(intent: Intent): Rect? = Rect(
        intent.getIntExtra(BoomProtocol.EXTRA_CHAR_L, 0),
        intent.getIntExtra(BoomProtocol.EXTRA_CHAR_T, 0),
        intent.getIntExtra(BoomProtocol.EXTRA_CHAR_R, 0),
        intent.getIntExtra(BoomProtocol.EXTRA_CHAR_B, 0),
    ).takeUnless { it.isEmpty }

    private fun handleWeChatText(context: Context, intent: Intent) {
        if (intent.getStringExtra(BoomProtocol.EXTRA_KEY) != BoomProtocol.RELAY_KEY) return
        val text = intent.getStringExtra(BoomProtocol.EXTRA_TEXT).orEmpty().trim()
        val pkg = intent.getStringExtra(BoomProtocol.EXTRA_PKG)
        if (text.isBlank() || !PortalRoutingPolicy.supports(pkg) || !com.hyperboom.core.AppBlacklist.shouldHandle(context, pkg)) return
        val x = intent.getFloatExtra(BoomProtocol.EXTRA_X, -1f)
        val y = intent.getFloatExtra(BoomProtocol.EXTRA_Y, -1f)
        val bounds = portalBounds(intent)
        // No screen-center fallback: valid paragraph bounds can match the actual press later.
        if ((!x.isFinite() || !y.isFinite() || x < 0f || y < 0f) && bounds == null) return
        val at = intent.getLongExtra(BoomProtocol.EXTRA_CAPTURE_AT, android.os.SystemClock.elapsedRealtime())
        val result = CaptureResult(
            text = text, anchorOffset = text.length / 2,
            source = CaptureResult.Source.WECHAT_PORTAL,
            packageName = pkg, x = x, y = y, elapsedMs = 0, anchorRect = bounds,
        )
        WeChatPortalRelay.offer(result, bounds, at)
        BoomRunService.start(context)
    }

    private fun handlePortalImage(context: Context, intent: Intent) {
        if (intent.getStringExtra(BoomProtocol.EXTRA_KEY) != BoomProtocol.RELAY_KEY) return
        val pkg = intent.getStringExtra(BoomProtocol.EXTRA_PKG) ?: return
        if (!PortalRoutingPolicy.supports(pkg) || !com.hyperboom.core.AppBlacklist.shouldHandle(context, pkg)) return
        val bounds = portalBounds(intent) ?: return
        val x = intent.getFloatExtra(BoomProtocol.EXTRA_X, -1f)
        val y = intent.getFloatExtra(BoomProtocol.EXTRA_Y, -1f)
        val at = intent.getLongExtra(BoomProtocol.EXTRA_CAPTURE_AT, 0L)
        if (at <= 0L) return
        // Native IMAGE is a classification signal, NOT permission to open UI before long press.
        WeChatPortalRelay.offerImage(pkg, bounds, x, y, at)
        BoomRunService.start(context)
    }
}
