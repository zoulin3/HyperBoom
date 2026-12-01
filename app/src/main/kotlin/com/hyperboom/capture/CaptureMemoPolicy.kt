package com.hyperboom.capture

/**
 * 取词结果短时缓存。
 *
 * ## 为什么需要它
 *
 * 反复长按同一段文字是很常见的操作：
 * - 复制完想再取一次；
 * - 选错了，取消重按；
 * - 关掉面板后又想看看同一处。
 *
 * 每次都会把整条链路（root 遍历 + 截图 + OCR）重跑一遍，而屏幕内容
 * 在几百毫秒内根本没变。缓存能把这几种情况直接降到 0 成本。
 *
 * ## 什么时候**不能**用缓存
 *
 * 这是整套机制里唯一有风险的地方：拿着旧结果去显示新内容。
 * 所以判据写得保守 —— 只要有任何一项对不上就老实重跑：
 *
 * 1. **同一个包**：换了前台应用，屏幕上必然是别的东西；
 * 2. **同一坐标**（容差 [SLOP_PX]）：相差太远说明用户换地方了；
 * 3. **足够新**（[TTL_MS]）：超过这个时间，内容可能已经滚动/刷新；
 * 4. **屏幕尺寸没变**：旋转、分屏会改变坐标语义；
 * 5. **安全代际相同**：系统弹窗、密码框这些状态变化会推高代际，
 *    代际变了说明系统 UI 状态不一样，旧结果不可信。
 *
 * ## 为什么不做"内容指纹校验"
 *
 * 理想的缓存应该验证"当前屏幕像素与上次一致"，但那需要额外截一张图 ——
 * 一张截图约 40ms，省下来的时间就被吃掉了。用时间窗 + 坐标 + 包名
 * 这三个廉价信号，已经能覆盖绝大多数重复取词场景。
 */
object CaptureMemoPolicy {

    /** 缓存有效期。 */
    const val TTL_MS = 8_000L

    /** 坐标容差（px）：两次长按落在同一处。 */
    const val SLOP_PX = 36f

    /** 一次缓存条目。 */
    data class Entry(
        val at: Long,
        val x: Float,
        val y: Float,
        val packageName: String,
        val screenWidth: Int,
        val screenHeight: Int,
        val generation: Long,
        val text: String,
        val anchor: Int,
    )

    /**
     * 这条缓存还能不能用。
     *
     * 所有条件必须**同时**满足；任何一项拿不到确定的值都返回 false（宁可不命中）。
     */
    fun usable(
        entry: Entry?,
        now: Long,
        x: Float,
        y: Float,
        packageName: String,
        screenWidth: Int,
        screenHeight: Int,
        generation: Long,
    ): Boolean {
        if (entry == null) return false
        if (entry.text.isBlank()) return false
        /* 时间窗：非负且不超过 TTL。负数说明时钟回拨，直接判不可用。 */
        val age = now - entry.at
        if (age < 0L || age > TTL_MS) return false
        if (entry.packageName != packageName) return false
        if (entry.packageName.isEmpty()) return false
        if (entry.screenWidth != screenWidth || entry.screenHeight != screenHeight) return false
        if (entry.generation != generation) return false
        if (kotlin.math.abs(entry.x - x) > SLOP_PX) return false
        if (kotlin.math.abs(entry.y - y) > SLOP_PX) return false
        return true
    }
}
