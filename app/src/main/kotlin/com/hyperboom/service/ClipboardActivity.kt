package com.hyperboom.service

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View

/**
 * 只做一件事：以**前台 Activity** 身份把文本写进剪贴板，然后立刻结束。
 *
 * ## 为什么非要多一个 Activity
 *
 * Android 10+ 的剪贴板写入有一条硬规则：调用方必须是**当前有焦点的应用**
 * （或默认输入法、shell/system）。我们的浮层是 `TYPE_APPLICATION_OVERLAY`，
 * 在 HyperOS 上即使把 `FLAG_NOT_FOCUSABLE` 去掉、`requestFocus()` 成功，
 * 系统判定"焦点应用"时仍常常算到下面那个应用头上 ——
 * `setPrimaryClip` 于是被**静默丢弃**（不抛异常，也没有回调）。
 *
 * 这条规则没法靠重试、靠回读校验或靠 root 子命令绕过：
 * - 回读 `getPrimaryClip()` 受同一条规则限制，会误判；
 * - `cmd clipboard` 在多数 ROM 上不存在，语义还不一致。
 *
 * Activity 天然满足"前台 + 有窗口焦点"，写入会被接受。
 * 所以这里用一个**全透明、无动画、不进最近任务**的 Activity 专职做这件事，
 * 用户视觉上只会看到一句"已复制"。
 *
 * ## 为什么不能直接在 onCreate 里写
 *
 * `onCreate` 只代表 Activity 对象建好了，**窗口还没被 attach、也没拿到焦点**。
 * 早期版本就是在这里直接 `setPrimaryClip`：靠启动时序"碰巧"能成功，
 * 一旦系统慢一点或焦点还没落下来，写入又会被静默丢弃 ——
 * 表现就是"复制偶发失效"，而且失败时还会弹一句失败提示。
 *
 * 现在改成：等 [View.onWindowFocusChanged] 报 true（真正拿到窗口焦点）再写；
 * 若 800ms 内一直没回调（个别 ROM 不回调），退到 `onResume` 后再试一次。
 * 两条路都只写一次，由 [done] 保证不会重复弹提示。
 */
class ClipboardActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private val done = java.util.concurrent.atomic.AtomicBoolean(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        /*
         * Activity 本身不画任何界面：给一个空 View 只是为了让窗口真的 attach
         * （有的 ROM 不为 null 内容视图的 Activity 触发焦点回调）。
         */
        setContentView(View(this))
        val text = intent?.getStringExtra(EXTRA_TEXT).orEmpty()
        if (text.isEmpty()) {
            finishQuietly()
            return
        }
        /* 兜底：即便焦点回调一直不来，也不能让这个 Activity 挂着。 */
        handler.postDelayed({
            if (!done.get()) performCopy(text)
        }, FOCUS_FALLBACK_MS)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        val text = intent?.getStringExtra(EXTRA_TEXT).orEmpty()
        if (text.isNotEmpty()) performCopy(text)
    }

    override fun onResume() {
        super.onResume()
        /*
         * 有些 ROM 的透明 Activity 不会触发 onWindowFocusChanged，
         * 这里补一次；[done] 保证只真正执行一次。
         */
        val text = intent?.getStringExtra(EXTRA_TEXT).orEmpty()
        if (text.isNotEmpty()) {
            handler.postDelayed({ performCopy(text) }, RESUME_DELAY_MS)
        }
    }

    /**
     * 写入并校验。
     *
     * 这个 Activity 此刻是前台且有焦点，`getPrimaryClip()` 的回读是**可信**的
     * （与浮层里做回读不同 —— 那里没有焦点，回读恒为 null 会误判）。
     */
    private fun performCopy(text: String) {
        if (!done.compareAndSet(false, true)) return
        val started = SystemClock.elapsedRealtime()
        val ok = runCatching {
            val cm = getSystemService(ClipboardManager::class.java) ?: return@runCatching false
            cm.setPrimaryClip(ClipData.newPlainText("boom", text))
            val clip = cm.primaryClip ?: return@runCatching false
            clip.itemCount > 0 && clip.getItemAt(0).text?.toString() == text
        }.getOrDefault(false)

        /*
         * 反馈统一由**浮层提示条**给出（"已复制"）。
         *
         * 这里不弹系统 Toast：本应用是前台服务 + 悬浮窗形态，
         * HyperOS 会拦截这类上下文的 Toast，用户看不到。
         * 之所以在这里把结果回报给服务，是因为 Activity 是最终执行者，
         * 只有它知道到底写成功没有。
         */
        /*
         * 同进程直连，不发广播。
         *
         * 本项目已有教训：targetSdk 34+ 对自定义 action 的动态注册要求
         * 显式导出标记，稍不注意整个注册就抛异常、回调全丢。
         * 既然服务与这个 Activity 在同一个进程，直接回调最可靠。
         */
        runCatching { CopyFeedback.deliver(ok) }
        com.hyperboom.core.BoomLog.i(
            "Clipboard",
            "activity copy ok=$ok chars=${text.length} cost=${SystemClock.elapsedRealtime() - started}ms",
        )
        finishQuietly()
    }

    private fun finishQuietly() {
        runCatching {
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_TEXT = "text"


        /** 等窗口焦点的上限：超时就先写一次（总比完全不写强）。 */
        private const val FOCUS_FALLBACK_MS = 800L

        /** onResume 后的补偿延时，给 WMS 一点时间把焦点落下来。 */
        private const val RESUME_DELAY_MS = 120L

        /**
         * 启动这个 Activity 的 Intent。
         *
         * 三个 flag 各自的作用：
         * - `NEW_TASK`：从服务/浮层上下文启动 Activity 必须带；
         * - `NO_ANIMATION`：不要转场动画，避免"闪一下"；
         * - `EXCLUDE_FROM_RECENTS`：不要在最近任务里留一个空白卡片。
         *
         * 能这样从后台起 Activity，是因为本应用持有「显示在其他应用上层」权限，
         * 属于系统的后台启动豁免情形。
         */
        fun intent(context: Context, text: String): Intent =
            Intent(context, ClipboardActivity::class.java)
                .putExtra(EXTRA_TEXT, text)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS,
                )
    }
}
