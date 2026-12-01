package com.hyperboom.core

/**
 * 识别球的外轮廓样式。
 *
 * ## 只换形状，不换材质
 *
 * 三个样式的差别**只有一个数**：喂给 `GlassShader.outlineRadius()` 的
 * `uOutlineWave` 幅度，以及那个函数内部用哪组公式。折射、色散、高光、
 * 边缘增亮、水波纹、压暗层全部共用同一套代码，所以换样式时球的内部
 * 成像不会变一点点 —— 变的只是"外轮廓画成什么样"。
 *
 * ## 为什么是这三个
 *
 * - [CIRCLE]：最保守。用户如果觉得任何形变都别扭，可以退回完美正圆；
 * - [TRIANGLE]：带棱角的三角轮廓。三个大鼓包把圆顶成三角，
 *   是最"跳"的一档，牺牲圆润换辨识度；
 * - [ORGANIC]：默认。3+4 低频、幅度 5%，参考液态 blob 的有机形态 ——
 *   整体还是圆的，只是像被轻轻捏了一下，没有尖角也没有内凹。
 * - [WAVE]：波浪。9+13+21 三个互质高频、幅度 1.8%，起伏浅而密，
 *   像水面细纹。
 */
enum class OrbShape(val label: String, val summary: String) {
    CIRCLE("正圆", "完美圆形，任何形变都没有"),
    TRIANGLE("三角", "带棱角的三角轮廓，起伏强烈"),
    ORGANIC("有机", "整体偏圆、低频轻压，默认样式"),
    WAVE("波浪", "密集细碎的多重波纹，起伏浅而多");

    companion object {
        val DEFAULT = ORGANIC

        /** 存储用的稳定标识；枚举改名不会影响已保存的设置。 */
        fun fromKey(key: String?): OrbShape =
            entries.firstOrNull { it.name.equals(key, ignoreCase = true) } ?: DEFAULT
    }
}
