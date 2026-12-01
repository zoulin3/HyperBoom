package com.hyperboom.core

/**
 * 前台应用探测（无无障碍）。
 *
 * ## 为什么需要
 * 黑名单与输入法排除都要知道"现在前台是哪个包"。
 * 旧实现从 `BoomAccessibilityService.recentForeground()` 拿，
 * 无障碍移除后这条路断了。
 *
 * ## 用 root 读，不用无障碍
 * `dumpsys activity activities` 里的 topResumedActivity 就是前台 Activity 的完整组件名，
 * 从里面切出包名即可。成本是一次 dumpsys（几十毫秒），只在长按判定时才调用，
 * 不做周期轮询。
 *
 * 拿不到时返回 null —— 调用方按"未知"处理，不做黑名单过滤，
 * 而不是猜一个包名把功能误杀。
 */
object ForegroundApp {

    private const val TAG = "HyperBoom/Foreground"

    /** 结果缓存，避免同一手势内重复 dumpsys。 */
    @Volatile
    private var cachedAt = 0L

    @Volatile
    private var cachedPackage: String? = null

    private const val CACHE_MS = 800L

    /**
     * 当前前台包名。
     *
     * @param force 忽略缓存重新查询
     */
    /**
     * 只在缓存不超过 [maxAgeMs] 时返回，否则返回 null（由调用方决定是否强制刷新）。
     *
     * ## 为什么单独开这个口子
     *
     * OCR 兜底路径原来无条件 `current(force = true)`，也就是每次取词都多跑一次
     * `dumpsys activity activities`（实测 100~300ms），而且这次查询还**串行挡在
     * 截图之前**——用户感知就是「OCR 触发慢」。
     *
     * 但调用方（RootNodeClient 的取词）在同一手势里刚刚读过前台应用，
     * 那一次的结果就在缓存里。给一个比 [CACHE_MS] 更宽的窗口（默认 2s，
     * 覆盖「长按判定 + root 取词」这段时间）就能直接采信，
     * 真正的兜底仍是取回结果后的强制校验。
     */
    fun currentIfFresh(maxAgeMs: Long = 2000L): String? {
        val age = System.currentTimeMillis() - cachedAt
        return if (cachedPackage != null && age in 0L..maxAgeMs) cachedPackage else null
    }

    fun current(force: Boolean = false): String? {
        val now = System.currentTimeMillis()
        if (!force && now - cachedAt < CACHE_MS) return cachedPackage

        val pkg = query()
        cachedPackage = pkg
        cachedAt = now
        return pkg
    }

    private fun query(): String? {
        val result = runCatching {
            RootShell.exec(
                "dumpsys activity activities 2>/dev/null | grep -m1 -E 'topResumedActivity|mResumedActivity'",
                3000,
            )
        }.getOrNull() ?: return null

        if (!result.ok) return null
        return parsePackage(result.output)
    }

    /**
     * 从一行 dumpsys 输出里切出包名。
     *
     * 形如：
     * `topResumedActivity=ActivityRecord{2a1b3c u0 com.tencent.mm/.ui.LauncherUI t123}`
     * 取斜杠前的部分；带进程后缀的（`com.foo:remote/`）保留别名前的包名。
     */
    internal fun parsePackage(line: String): String? {
        val marker = line.indexOf("ActivityRecord{")
        val body = if (marker >= 0) line.substring(marker) else line
        // 形如 xxx u0 <pkg>/<activity>
        val slash = body.indexOf('/')
        if (slash < 0) return null
        val before = body.substring(0, slash)
        val pkg = before.trim().split(' ').lastOrNull()?.trim() ?: return null
        if (pkg.isEmpty() || !pkg.contains('.')) return null
        return pkg
    }
}
