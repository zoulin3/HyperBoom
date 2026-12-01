package com.hyperboom.ui.overlay

import kotlin.math.exp
import kotlin.math.hypot

/** Numerical form of GlassShader.drawShell, used only if the GPU shader cannot be created. */
internal object OrbShellAppearance {
    const val EXTENT = 1.25f

    /**
     * 波浪轮廓的**径向偏移量**（与 [GlassShader.outlineRadius] 同一观点）。
     *
     * 这里返回 `amp * sin(...)`，调用方把结果**加**到半径上：
     *
     *     r' = r / (1 + amp*w)
     *
     * 与 shader 里的 `r' = r * (1 + amp*w)` 是同一个意思 —— 都是"向外偏移
     * amp*w 个半径"。写成除法而不是乘法，是为了让小半径处（球心附近）
     * 的偏移量连续，不会因为乘法而在中心突然归一化。
     *
     * 位图壳没有逐帧动画，时间项取 0，形态与 shader 同幅度。
     */
    private fun waveOffset(x: Float, y: Float, wave: Float, shape: com.hyperboom.core.OrbShape): Float {
        if (wave <= 0.0001f) return 0f
        val theta = kotlin.math.atan2(y, x)
        val w = when (shape) {
            com.hyperboom.core.OrbShape.CIRCLE -> 0f
            com.hyperboom.core.OrbShape.ORGANIC ->
                0.55f * kotlin.math.sin(3f * theta) + 0.30f * kotlin.math.sin(4f * theta + 1.9f)
            com.hyperboom.core.OrbShape.TRIANGLE ->
                kotlin.math.sin(3f * theta) + 0.12f * kotlin.math.sin(6f * theta + 1.3f)
            com.hyperboom.core.OrbShape.WAVE ->
                0.62f * kotlin.math.sin(9f * theta) +
                    0.26f * kotlin.math.sin(13f * theta + 1.1f) +
                    0.12f * kotlin.math.sin(21f * theta + 2.3f)
        }
        return wave * w
    }

    fun alpha(
        x: Float, y: Float, releaseProgress: Float, wave: Float = 0f,
        shape: com.hyperboom.core.OrbShape = com.hyperboom.core.OrbShape.DEFAULT,
    ): Float {
        val r = hypot(x, y) / (1f + waveOffset(x, y, wave, shape)).coerceAtLeast(1e-3f)
        val soften = OrbReleaseFinish.amount(releaseProgress)
        val rc = r.coerceIn(0f, 1f)
        val glass = 0.014f + 0.15f * rc * rc * rc
        val rim = smooth(mix(0.735f, 0.69f, soften), mix(0.995f, 0.93f, soften), r) *
            (1f - smooth(mix(0.995f, 0.94f, soften), mix(1.05f, 1.19f, soften), r))
        val shell = mix(glass, 1f, rim * mix(0.92f, 0.55f, soften)) +
            exp(-((x + 0.42f) * (x + 0.42f) + (y + 0.52f) * (y + 0.52f)) / 0.15f) * 0.52f
        val light = 0.10f * soften * (1f - smooth(0.35f, 1.35f, r))
        val shape = 1f - smooth(OrbReleaseFinish.edgeInner(releaseProgress), OrbReleaseFinish.edgeOuter(releaseProgress), r)
        return mix(shell, 1f, light).coerceIn(0f, 1f) * shape
    }

    private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t
    private fun smooth(a: Float, b: Float, x: Float): Float {
        val t = ((x - a) / (b - a)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
