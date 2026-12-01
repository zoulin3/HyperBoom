package com.hyperboom.core

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.view.WindowInsets
import android.view.WindowManager

/**
 * 软键盘是否正在显示（含**顶边在哪**）。
 *
 * ## 为什么不能只看前台包名
 *
 * 早期用"当前前台是不是输入法包名"来规避，实测完全无效：
 * 输入法是**独立窗口**（type=2011），不是 Activity。
 * 用户点开输入框后，前台 Activity 仍然是原应用（微信、浏览器），
 * 于是 `ForegroundApp.current()` 返回 `com.tencent.mm`，
 * 包名判断永远不成立，长按键盘照样炸。
 *
 * ## 为什么不用 MIUI 的键盘高度广播
 *
 * `miui.intent.action.INPUT_METHOD_VISIBLE_HEIGHT_CHANGED` 是
 * 系统内部广播，实测**第三方应用收不到**（日志里挂了监听但 0 条）。
 * 传送门能收到是因为它自己是系统应用。这条路对我们不可用。
 *
 * ## 为什么不能让 root 侧返回
 *
 * root 侧确实能准确判断（枚举 `TYPE_INPUT_METHOD` 窗口），但那是
 * **异步**的：起 app_process + 连 UiAutomation 要 100ms 起。
 * 而识别球在 `onLongPress` 里同步就画出来了 —— 等结果回来时
 * 球已经在转，"闪一下又没了"比没反应更糟。
 *
 * ## 现在的判据：两种本地同步方式
 *
 * 1. **`WindowManager.getCurrentWindowMetrics()` 的 ime inset**
 *    Android 11+ 可用，不需要权限。但它反映的是**本应用**窗口的
 *    inset —— 我们不是 Activity，拿到的往往是 0。
 * 2. **`InputMethodManager` 的 `isInputMethodShown`**（反射）
 *    隐藏 API，但 root 授权下可用；部分 ROM 有。
 * 3. **兜底：读 `dumpsys` 的 ime inset**（带缓存）
 *    前两条都拿不到时才走它。一次 dumpsys 约 20~40ms，
 *    只在长按判定的关键路径上跑一次，且 1 秒内复用结果。
 */
object KeyboardState {

    private const val TAG = "Keyboard"

    /** dumpsys 结果缓存（避免每次长按都跑一次 shell）。 */
    @Volatile
    private var cachedAt = 0L

    @Volatile
    private var cachedTop = Int.MAX_VALUE

    private const val CACHE_MS = 1_000L

    /**
     * 预热状态：由 `onPressDown` 在**按下瞬间**后台刷新。
     *
     * ## 为什么必须提前
     * `topEdge()` 的 dumpsys 兜底要跑一次 shell（20~40ms），
     * 而 `onLongPress` 在主线程 —— 直接调用会卡住 UI，
     * 用户会觉得"长按后整个屏幕顿一下"。
     *
     * 手指按下到长按成立通常有 300ms 以上，这段时间足够后台
     * 跑一次 dumpsys。长按判定时只读内存里的结果，零阻塞。
     */
    @Volatile
    private var preshotTop = Int.MAX_VALUE

    @Volatile
    private var preshotAt = 0L

    /** 由按下回调调用：后台刷新键盘状态。 */
    fun prefetch(context: Context) {
        val app = context.applicationContext ?: context
        Thread({
            runCatching {
                val top = imeTopViaInsets(app).takeIf { it != Int.MAX_VALUE }
                    ?: imeTopViaDumpsys()
                preshotTop = top
                preshotAt = System.currentTimeMillis()
                if (top != Int.MAX_VALUE) BoomLog.d(TAG, "prefetch ime top = " + top)
            }.onFailure { BoomLog.w(TAG, "prefetch failed: " + it.javaClass.simpleName) }
        }, "hb-kb-prefetch").apply {
            isDaemon = true
            start()
        }
    }

    /** 注册任何可用的监听（当前只有 WindowInsets 变化会用到，预留）。 */
    fun attach(context: Context) {
        // 目前没有需要注册的广播：MIUI 那条第三方收不到。
        BoomLog.i(TAG, "keyboard probe ready (insets + dumpsys fallback)")
    }

    /**
     * 键盘顶边的屏幕 y 坐标；键盘没显示时返回 [Int.MAX_VALUE]。
     *
     * 触点 y >= 该值即视为"按在键盘上"。
     */
    fun topEdge(context: Context): Int {
        // 1) WindowMetrics 的 ime inset（最快，不需要任何权限）
        val viaInsets = imeTopViaInsets(context)
        if (viaInsets != Int.MAX_VALUE) return viaInsets

        /*
         * 2) 按下时后台预热的结果。
         *
         * 有效窗口给 2 秒：一次按压从 DOWN 到长按成立通常 300ms~2.5s，
         * 超过 2 秒说明这是很久以前的状态，不能再信。
         */
        val now = System.currentTimeMillis()
        if (now - preshotAt < 2_000L) return preshotTop

        // 3) 最后兜底：同步查一次（带 1 秒缓存，避免连续长按反复跑 shell）
        if (now - cachedAt < CACHE_MS) return cachedTop
        val top = imeTopViaDumpsys()
        cachedTop = top
        cachedAt = now
        if (top != Int.MAX_VALUE) BoomLog.d(TAG, "ime top via dumpsys = $top")
        return top
    }

    /** 键盘是否可见。 */
    fun isVisible(context: Context): Boolean = topEdge(context) != Int.MAX_VALUE

    /** 触点是否落在键盘区域。 */
    fun contains(context: Context, x: Float, y: Float): Boolean {
        val top = topEdge(context)
        if (top == Int.MAX_VALUE) return false
        val screenH = runCatching { context.resources.displayMetrics.heightPixels }.getOrDefault(0)
        return y >= top && y <= screenH
    }

    // ------------------------------------------------------------ 判据 1

    private fun imeTopViaInsets(context: Context): Int = runCatching {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return Int.MAX_VALUE
        val app = context.applicationContext ?: return Int.MAX_VALUE
        val wm = app.getSystemService(WindowManager::class.java) ?: return Int.MAX_VALUE
        val metrics = wm.currentWindowMetrics
        val insets = metrics.windowInsets.getInsets(WindowInsets.Type.ime())
        if (insets.bottom <= 0) return Int.MAX_VALUE
        val bounds = metrics.bounds
        // 键盘高度不合理（超过屏幕一半）说明拿到的不是键盘
        if (insets.bottom > bounds.height() / 2) return Int.MAX_VALUE
        bounds.bottom - insets.bottom
    }.getOrDefault(Int.MAX_VALUE)

    // ------------------------------------------------------------ 判据 2

    /**
     * 从 `dumpsys window` 里读 ime 的 visibleFrame。
     *
     * 输出形如：
     * ```
     * InsetsSource id=3 type=ime frame=[0,1687][1280,2772] ... visible=true
     * ```
     * 只有 `visible=true` 才算键盘弹出；此时顶边就是 `[0,1687]` 里的 1687。
     *
     * ## 为什么用 grep 缩小输出
     * 完整 `dumpsys window` 有几千行、几十 KB，解析慢且容易误匹配。
     * 只抓 `type=ime` 那一行，一条就够。
     */
    private fun imeTopViaDumpsys(): Int = runCatching {
        val result = RootShell.exec(
            "dumpsys window 2>/dev/null | grep -m2 'type=ime'",
            1500,
        )
        if (!result.ok || result.output.isBlank()) return Int.MAX_VALUE
        for (line in result.output.lineSequence()) {
            if (!line.contains("type=ime")) continue
            // 必须 visible=true，否则只是声明了区域但没弹出
            if (!line.contains("visible=true")) continue
            // 提取 visibleFrame=[0,1687][1280,2772]
            val match = Regex(
                "visibleFrame=\\[\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*]\\[\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*]",
            ).find(line) ?: continue
            val top = match.groupValues[2].toIntOrNull() ?: continue
            val bottom = match.groupValues[4].toIntOrNull() ?: continue
            if (bottom <= top) continue
            return top
        }
        Int.MAX_VALUE
    }.getOrDefault(Int.MAX_VALUE)
}
