package com.hyperboom.ui.overlay

import com.hyperboom.core.OrbShape

/**
 * 识别球外轮廓的幅度与公式选择。
 *
 * ## 只改形态，不改材质
 *
 * 这里产出的只是一个"幅度"数值，喂给 `GlassShader.outlineRadius()`。
 * 折射、色散、高光、边缘增亮、水波纹、压暗层读到的 r / q 与原来同量纲
 * （r=1 始终是球缘），所以换样式时球内的成像一个像素都不会变，
 * 变的只是**外轮廓画成什么样**。
 *
 * ## 三个样式的数值来源
 *
 * - [OrbShape.CIRCLE] 幅度 0 → 着色器提前返回 1.0，精确退化成正圆；
 * - [OrbShape.WAVE]
 *   最早那版波浪：`0.62·sin(3θ) + 0.38·sin(2θ)`，(3+2) 低频、
 *   幅度 5.5%。起伏偏大偏鼓包，最容易看出"变形"；
 * - [OrbShape.ORGANIC] 默认：`0.55·sin(3θ) + 0.30·sin(4θ)`，
 *   (3+4) 低频、幅度 4.5%。整体还是圆的，像被轻轻捏了一下，
 *   没有尖角也没有内凹 —— 参考液态 blob 的形态。
 *
 * 频率不能更高：球在手机上只有 40dp 左右，波长小于 2dp 的起伏
 * 眼睛解析不出来，只会糊成毛边。
 */
internal object OrbOutlineWave {

    /** 各形状的常态幅度。0 会让外轮廓完全退化成正圆。 */
    fun amplitude(shape: OrbShape): Float = when (shape) {
        OrbShape.CIRCLE -> 0f
        /*
         * 三角要够"顶"才看得出棱角：12% 的位移才让三处鼓包真正凸出来。
         * 这个值明显大于其它三档，是刻意的 —— 这一档就是用圆润换辨识度。
         */
        OrbShape.TRIANGLE -> 0.12f
        OrbShape.ORGANIC -> 0.045f
        /* 波浪起伏浅而密：和备份那一版一致，1.8%。 */
        OrbShape.WAVE -> 0.018f
    }

    /**
     * 退场阶段的幅度。
     *
     * 松手放大时球正化成一片柔光，边缘再带起伏会像在抽搐，
     * 所以随 [releaseProgress] 线性收敛到 0 —— 最后一帧是干净的正圆。
     */
    fun amplitude(shape: OrbShape, releaseProgress: Float): Float {
        val p = releaseProgress.coerceIn(0f, 1f)
        return amplitude(shape) * (1f - p)
    }

    /** 向后兼容：没有形状信息时按有机形态处理（与默认样式一致）。 */
    fun amplitude(releaseProgress: Float): Float = amplitude(OrbShape.DEFAULT, releaseProgress)
}
