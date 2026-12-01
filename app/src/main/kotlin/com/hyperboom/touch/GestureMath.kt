package com.hyperboom.touch

/**
 * 原始 evdev 坐标 → 屏幕坐标（**含旋转换算**）。
 *
 * ## 为什么必须有这一层
 *
 * evdev 上报的是**硬件固定方向**的坐标，不会跟着屏幕旋转变化：
 * 本机 `goodix_ts` 的 x 恒为 `0..127999`、y 恒为 `0..277199`，
 * 对应物理屏 1280×2772 的**竖屏**方向。
 *
 * 一旦用户把屏幕转成横屏，系统的屏幕坐标系变成 2772 宽 × 1280 高，
 * 而硬件坐标轴没变 —— 直接线性缩放就会把「横屏上方」映射到「竖屏右侧」，
 * 长按炸开的位置整个错位（差一次 90° 旋转）。
 *
 * 之前的实现只有线性缩放、**没有任何旋转处理**，
 * 所以横屏长按必然炸错位置。这里按上游《完整.txt》§3.5 的
 * `mapRawPoint` 补齐四个旋转分支。
 *
 * ## 尺寸约定
 *
 * [physicalW] / [physicalH] 传的是**未旋转**的物理尺寸
 * （来自 `ScreenMetrics.physicalSize`，永远是竖屏基准 1280×2772）。
 * 旋转到横屏时宽高在内部交换 —— 不能在外面交换，
 * 否则 `rawMaxX/rawMaxY` 与尺寸的对应关系会再次错位。
 *
 * 这也是规格书特别标注的一条：**`absXMax/absYMax` 在旋转时不交换**，
 * 因为硬件坐标轴固定；只在映射公式里换。
 */
object GestureMath {

    /** 归一化到 0..1；NaN / 越界一律夹住，避免把脏值带进浮层坐标。 */
    fun clamp01(value: Float): Float =
        if (value.isNaN()) 0f else value.coerceIn(0f, 1f)

    /**
     * 映射一个原始触点。
     *
     * @param rawX / [rawY] 原始 ABS 值
     * @param rawMaxX / [rawMaxY] 该轴的 ABS 最大值
     * @param physicalW / [physicalH] **未旋转**的物理屏幕尺寸
     * @param rotation `Display.getRotation()`：0/1/2/3 对应 0°/90°/180°/270°
     * @return `[x, y]` 屏幕像素坐标（已按当前旋转方向换算）
     */
    fun mapRawPoint(
        rawX: Float,
        rawY: Float,
        rawMaxX: Int,
        rawMaxY: Int,
        physicalW: Int,
        physicalH: Int,
        rotation: Int,
    ): FloatArray {
        val nx = clamp01(rawX / maxOf(1, rawMaxX).toFloat())
        val ny = clamp01(rawY / maxOf(1, rawMaxY).toFloat())

        /*
         * 横屏（90°/270°）时屏幕宽高与物理尺寸相反。
         * 减 1 是规格书的写法：保证最大值落在 last pixel 而不是越界一像素。
         */
        val landscape = rotation == 1 || rotation == 3
        val width = maxOf(1, (if (landscape) physicalH else physicalW) - 1).toFloat()
        val height = maxOf(1, (if (landscape) physicalW else physicalH) - 1).toFloat()

        return when (rotation) {
            // 90°：硬件 y 轴 → 屏幕 x 轴，硬件 x 轴反向 → 屏幕 y 轴
            1 -> floatArrayOf(ny * width, (1f - nx) * height)
            // 180°：两轴同时反向
            2 -> floatArrayOf((1f - nx) * width, (1f - ny) * height)
            // 270°：硬件 y 轴反向 → 屏幕 x 轴，硬件 x 轴 → 屏幕 y 轴
            3 -> floatArrayOf((1f - ny) * width, nx * height)
            // 0° 及未知值：直接缩放
            else -> floatArrayOf(nx * width, ny * height)
        }
    }
}
