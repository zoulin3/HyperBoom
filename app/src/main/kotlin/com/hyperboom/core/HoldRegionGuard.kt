package com.hyperboom.core

/**
 * 按住说话 / 长按控件的**区域规避**。
 *
 * ## 为什么需要它
 *
 * 微信 8.0.78 的聊天页对 UiAutomation **不暴露节点树**（实测：同一 flag 下
 * MT 管理器能读出 22 个节点，微信 `TOTAL=0`），所以按节点语义判断
 * "这个触点是不是落在『按住说话』上"在微信上原理不可行。
 * 传送门也帮不上：它只在长按选词成功后产出事件，语音按钮根本不触发它。
 *
 * 剩下的可靠办法只有一个：**记住那个按钮在屏幕上的位置**。
 * 区域按包名配置，命中就在画球之前直接让行，原生录音照常进行。
 *
 * ## 为什么用相对坐标
 *
 * 用户在不同分辨率/DPI 的设备上配置一次后，换机不该失效。
 * 存的是相对宽高的比例（0..1），取用时再乘当前屏幕尺寸；
 * 同时存配置时的屏幕尺寸，尺寸变化超过阈值就按比例缩放。
 *
 * ## 判定口径
 *
 * 只看"触点是否在区域内"，**不猜语义**。所以：
 * - 命中 = 这是用户指定要放过的区域 → 让行，不弹球、不震动；
 * - 没有命中 = 完全维持原有行为，不影响任何其他应用的取词。
 */
object HoldRegionGuard {

    /** 一条区域规则：属于哪个包、以及相对屏幕的矩形（0..1）。 */
    data class Rule(
        val packageName: String,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    ) {
        /** 归一化矩形是否有效（非空、在 0..1 内）。 */
        val valid: Boolean
            get() = right > left && bottom > top &&
                left >= -0.01f && top >= -0.01f && right <= 1.01f && bottom <= 1.01f
    }

    /**
     * 判断触点是否落在该包的规避区域内。
     *
     * @param rules 已配置的规则（通常是全部）
     * @param packageName 当前前台包名；空白表示未知 → 一律不命中
     * @param x 触点（屏幕像素）
     * @param y 触点（屏幕像素）
     * @param screenWidth 当前屏幕宽（像素）
     * @param screenHeight 当前屏幕高（像素）
     * @return 命中的规则；没命中返回 null
     */
    fun hit(
        rules: List<Rule>,
        packageName: String?,
        x: Float,
        y: Float,
        screenWidth: Int,
        screenHeight: Int,
    ): Rule? {
        if (packageName.isNullOrBlank()) return null
        if (!x.isFinite() || !y.isFinite()) return null
        if (screenWidth <= 0 || screenHeight <= 0) return null
        for (rule in rules) {
            if (!rule.valid) continue
            if (!rule.packageName.equals(packageName, ignoreCase = true)) continue
            val l = rule.left * screenWidth
            val t = rule.top * screenHeight
            val r = rule.right * screenWidth
            val b = rule.bottom * screenHeight
            if (x >= l && x < r && y >= t && y < b) return rule
        }
        return null
    }
}
