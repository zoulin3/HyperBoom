package com.hyperboom.hook

/**
 * 传送门与主应用之间的广播协议常量。
 *
 * ---
 *
 * ## 来源
 *
 * 这个对象原本定义在 `BoomBridge.kt` 里。那个文件是 **LSP 精确取词**
 * 的投递通道，已随该链路一起删除（实测从未产出过结果）。
 *
 * 现在这个文件只保留**仍在工作**的传送门链路常量：
 * - [ACTION_WECHAT_TEXT] / [ACTION_PORTAL_IMAGE]：传送门原生取词结果 →
 *   主应用（发送方见 `hook/portal/WeChatPortalRelay.kt`）
 * - [ACTION_PORTAL_REFRESH]：主应用 → 传送门进程的监听器修复请求
 *   （发送方见 `capture/PortalSignalStore.kt`，接收方见
 *   `hook/portal/PortalRecoveryBridge.kt`）
 *
 * ## 2026-11-29 审计：已删除的死常量
 *
 * | 常量 | 删除理由 |
 * |---|---|
 * | `ACTION_BOOM` / `ACTION_BOOM_IMAGE` | 全仓无发送者。`BoomModule`
 *   已不再安装任何 LSP 取词钩子，见其 `onPackageReady` 末尾 |
 * | `ACTION_REQUEST_CONFIG` / `ACTION_CONFIG` | 同上。`lspSeen` 判定
 *   随之失去意义，一并移除 |
 * | `EXTRA_LONG_PRESS` / `EXTRA_SLOP` / `EXTRA_THUMB_THRESHOLD` | 只服务于
 *   上面那条已死的配置下发链路 |
 *
 * 保留的协议现在只剩两条真实存在的跨进程消息，任何新增 action 都必须
 * 同时满足：有真实发送者 + 在 `AndroidManifest.xml` 的 `intent-filter`
 * 里声明（或由 [WeChatPortalRelay] 显式 `setClassName` 投递）。
 */
object BoomProtocol {

    /* ---------------- action ---------------- */

    /** 微信/QQ 传送门截到的文字（保留旧 action 名兼容模块）。 */
    const val ACTION_WECHAT_TEXT = "com.hyperboom.WECHAT_TEXT"
    /** Native WeChat/QQ picture evidence; receiver only stages, never immediately triggers OCR. */
    const val ACTION_PORTAL_IMAGE = "com.hyperboom.PORTAL_IMAGE"
    /** Authenticated on-demand listener refresh; never restarts or touches WeChat. */
    const val ACTION_PORTAL_REFRESH = "com.hyperboom.PORTAL_REFRESH"

    /* ---------------- extra key ---------------- */

    /**
     * 广播过滤标记。
     *
     * 只是固定字符串，用来区分"我们自己的广播"和别人的 ——
     * **不是密钥、不是 token**，不要当安全机制用。
     * 真正的发送方限制见 `AndroidManifest.xml` 里
     * `com.hyperboom.permission.RELAY` 与 `BoomRelayReceiver` 的 `android:permission`。
     */
    const val EXTRA_KEY = "key"
    const val RELAY_KEY = "hyperboom"

    const val EXTRA_TEXT = "text"
    const val EXTRA_PKG = "pkg"
    const val EXTRA_X = "x"
    const val EXTRA_Y = "y"
    const val EXTRA_CAPTURE_AT = "capture_elapsed_realtime"
    const val EXTRA_CHAR_L = "char_l"
    const val EXTRA_CHAR_T = "char_t"
    const val EXTRA_CHAR_R = "char_r"
    const val EXTRA_CHAR_B = "char_b"

    /* ---------------- 组件名 ---------------- */

    /** 本应用包名。 */
    const val TARGET_PACKAGE = "com.hyperboom"

    /** 接收广播的组件全名。 */
    const val RELAY_RECEIVER = "com.hyperboom.service.BoomRelayReceiver"
}
