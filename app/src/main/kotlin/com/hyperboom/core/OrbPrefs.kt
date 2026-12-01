package com.hyperboom.core

import android.content.Context

/**
 * 识别球调参值。
 *
 * ## 参数是从哪来的
 *
 * 全部来自可交互 HTML 原型（`demo/orb-glass.html`）里那 12 个滑杆 + 6 个常量。
 * HTML 里改一个数就能看到效果，这里让真机也能直接调，不用重新编译。
 *
 * ## 分组
 *
 * | 组 | 参数 |
 * |---|---|
 * | 尺寸与外观 | sizeDp / milky |
 * | 出场与退场 | growDur / burst / burstDur |
 * | 液态玻璃 | zoom / refraction / chroma / flow |
 * | 水波纹 | waveAmp / waveRange / waveDur |
 * | 背景 | dim |
 * | 呼吸 | beatAmp / beatPeriod |
 * | 手感 | tau / stretchMax / stretchDiv |
 *
 * ## 为什么不把阻尼比暴露成滑杆
 *
 * zetaGrow / zetaBurst / fadePow / burstCreep 这四个是"手感标定值"，
 * 它们互相耦合（改一个，另三个的最优值就变）。放在滑杆上只会让用户
 * 调到自相矛盾的组合。需要改就在下面 DEFAULT 里改一处，预览页会立刻反映。
 */
class OrbPrefs(context: Context) {
    private val sp = context.applicationContext
        .getSharedPreferences("hyperboom_orb", Context.MODE_PRIVATE)

    // ---------------------------------------------------------------- 尺寸与外观
    var sizeDp: Float
        get() = sp.getFloat("orb_size_dp", DEFAULT.sizeDp)
        set(v) = sp.edit().putFloat("orb_size_dp", v.coerceIn(40f, 180f)).apply()

    var milky: Float
        get() = sp.getFloat("orb_milky", DEFAULT.milky)
        set(v) = sp.edit().putFloat("orb_milky", v.coerceIn(0f, 0.8f)).apply()

    // Legacy orb_glass_on/orb_chroma_on/orb_liquid_on values are deliberately ignored.
    // There is one sphere now; optional decoration may not hide the recognition indicator.

    // ---------------------------------------------------------------- 出场与退场
    /** 按住后球"从小到大"长出所需时间（秒）。 */
    var growDur: Float
        get() = sp.getFloat("orb_grow_dur", DEFAULT.growDur)
        set(v) = sp.edit().putFloat("orb_grow_dur", v.coerceIn(0.10f, 1.00f)).apply()

    /** 松手后最终扩到的尺寸倍率（1.00 = 不变大）。 */
    var burst: Float
        get() = sp.getFloat("orb_burst", DEFAULT.burst)
        set(v) = sp.edit().putFloat("orb_burst", v.coerceIn(1.00f, 1.60f)).apply()

    /** 松手外扩 + 渐隐的时长（秒）。 */
    var burstDur: Float
        get() = sp.getFloat("orb_burst_dur", DEFAULT.burstDur)
        set(v) = sp.edit().putFloat("orb_burst_dur", v.coerceIn(0.10f, 1.20f)).apply()

    // ---------------------------------------------------------------- 液态玻璃
    /** 球内放大倍率。1 = 不放大（纯折射）。 */
    var zoom: Float
        get() = sp.getFloat("orb_zoom", DEFAULT.zoom)
        set(v) = sp.edit().putFloat("orb_zoom", v.coerceIn(1f, 2.8f)).apply()

    /** 折射强度：球缘把外侧内容"吸"进来的程度。 */
    var refraction: Float
        get() = sp.getFloat("orb_refraction", DEFAULT.refraction)
        set(v) = sp.edit().putFloat("orb_refraction", v.coerceIn(0f, 1f)).apply()

    /** 边缘色散（RGB 错位），单位近似像素。 */
    var chroma: Float
        get() = sp.getFloat("orb_chroma", DEFAULT.chroma)
        set(v) = sp.edit().putFloat("orb_chroma", v.coerceIn(0f, 9f)).apply()

    /** 液态流动：让折射量随时间轻微起伏，0 = 像玻璃珠。 */
    var flow: Float
        get() = sp.getFloat("orb_flow", DEFAULT.flow)
        set(v) = sp.edit().putFloat("orb_flow", v.coerceIn(0f, 1f)).apply()

    // ---------------------------------------------------------------- 水波纹
    /** Unified attached/press/release ripple switch. Keep strengths intact when switched off. */
    var waveEnabled: Boolean
        get() = sp.getBoolean("orb_wave_enabled", DEFAULT.waveEnabled)
        set(v) = sp.edit().putBoolean("orb_wave_enabled", v).apply()

    /** 波纹位移强度（px）。0 = 关闭波纹。 */
    var waveAmp: Float
        get() = sp.getFloat("orb_wave_amp", DEFAULT.waveAmp)
        set(v) = sp.edit().putFloat("orb_wave_amp", v.coerceIn(0f, 60f)).apply()

    /** 松手水波相对于长按水波的位移幅度；最高 80%，始终更轻。 */
    var releaseWaveRatio: Float
        get() = sp.getFloat("orb_release_wave_ratio", DEFAULT.releaseWaveRatio).coerceIn(0f, 0.8f)
        set(v) = sp.edit().putFloat("orb_release_wave_ratio", v.coerceIn(0f, 0.8f)).apply()

    /** 波纹最远半径（× 球半径）。 */
    var waveRange: Float
        get() = sp.getFloat("orb_wave_range", DEFAULT.waveRange)
        set(v) = sp.edit().putFloat("orb_wave_range", v.coerceIn(1.5f, 6f)).apply()

    /** 长按水波外扩的时长（秒）；松手水波与 burstDur 同步。 */
    var waveDur: Float
        get() = sp.getFloat("orb_wave_dur", DEFAULT.waveDur)
        set(v) = sp.edit().putFloat("orb_wave_dur", v.coerceIn(0.10f, 1.20f)).apply()

    /** 松手行波的速度倍率：越大波前和相位推进越快。 */
    var releaseSpeed: Float
        get() = sp.getFloat("orb_release_speed", DEFAULT.releaseSpeed)
        set(v) = sp.edit().putFloat("orb_release_speed", v.coerceIn(0.3f, 2.5f)).apply()

    /** 松手行波的波长倍率：越大峰间距越宽、同时在跑的波峰越少。 */
    var releaseWave: Float
        get() = sp.getFloat("orb_release_wave", DEFAULT.releaseWave)
        set(v) = sp.edit().putFloat("orb_release_wave", v.coerceIn(0.5f, 2.0f)).apply()

    // ---------------------------------------------------------------- 背景与呼吸
    /** 球外（含状态栏）压暗程度。只影响**识别球阶段**。 */
    var dim: Float
        get() = sp.getFloat("orb_dim", DEFAULT.dim)
        set(v) = sp.edit().putFloat("orb_dim", v.coerceIn(0f, 0.75f)).apply()

    /**
     * 面板（大爆炸页）出现后的系统调暗程度。
     *
     * ## 为什么与 [dim] 分开
     *
     * 球阶段的暗是窗口**自己画**的一层（[com.hyperboom.ui.overlay.GlassOrb] 里的 drawRect），
     * 面板阶段的暗是系统的 `FLAG_DIM_BEHIND + dimAmount`，两者机制不同、观感也不同。
     * 共用同一个数只有两种结果：球太淡或面板太黑。
     *
     * 独立之后可以做到"球阶段几乎不暗、面板阶段明显压暗"，
     * 这也正是"面板该把注意力抢过来"的视觉逻辑。
     */
    var panelDim: Float
        get() = sp.getFloat("orb_panel_dim", DEFAULT.panelDim)
        set(v) = sp.edit().putFloat("orb_panel_dim", v.coerceIn(0f, 0.9f)).apply()

    var beatAmp: Float
        get() = sp.getFloat("orb_beat_amp", DEFAULT.beatAmp)
        set(v) = sp.edit().putFloat("orb_beat_amp", v.coerceIn(0f, 0.08f)).apply()

    var beatPeriod: Float
        get() = sp.getFloat("orb_beat_period", DEFAULT.beatPeriod)
        set(v) = sp.edit().putFloat("orb_beat_period", v.coerceIn(0.3f, 3f)).apply()

    // ---------------------------------------------------------------- 手感（形变跟随）
    var tau: Float
        get() = sp.getFloat("orb_tau", DEFAULT.tau)
        set(v) = sp.edit().putFloat("orb_tau", v.coerceIn(0.02f, 0.25f)).apply()

    var stretchDiv: Float
        get() = sp.getFloat("orb_stretch_div", DEFAULT.stretchDiv)
        set(v) = sp.edit().putFloat("orb_stretch_div", v.coerceIn(1200f, 10000f)).apply()

    var stretchMax: Float
        get() = sp.getFloat("orb_stretch_max", DEFAULT.stretchMax)
        set(v) = sp.edit().putFloat("orb_stretch_max", v.coerceIn(0f, 0.35f)).apply()

    /**
     * 外轮廓样式。
     *
     * 只影响 `uOutlineWave` 的幅度与公式，材质（折射/色散/高光/水波）完全共用，
     * 所以换样式不会改动球内的成像。
     */
    var shape: com.hyperboom.core.OrbShape
        get() = com.hyperboom.core.OrbShape.fromKey(sp.getString("orb_shape", null))
        set(v) = sp.edit().putString("orb_shape", v.name).apply()

    fun snapshot(): Orb = Orb(
        sizeDp = sizeDp,
        milky = milky,
        growDur = growDur,
        burst = burst,
        burstDur = burstDur,
        zoom = zoom,
        refraction = refraction,
        chroma = chroma,
        flow = flow,
        waveAmp = waveAmp,
        waveEnabled = waveEnabled,
        releaseWaveRatio = releaseWaveRatio,
        waveRange = waveRange,
        waveDur = waveDur,
        releaseSpeed = releaseSpeed,
        releaseWave = releaseWave,
        dim = dim,
        panelDim = panelDim,
        beatAmp = beatAmp,
        beatPeriod = beatPeriod,
        tau = tau,
        stretchDiv = stretchDiv,
        stretchMax = stretchMax,
        shape = shape,
    )

    data class Orb(
        val sizeDp: Float,
        val milky: Float,
        val growDur: Float,
        val burst: Float,
        val burstDur: Float,
        val zoom: Float,
        val refraction: Float,
        val chroma: Float,
        val flow: Float,
        val waveAmp: Float,
        val waveRange: Float,
        val waveDur: Float,
        val dim: Float,
        val panelDim: Float,
        val beatAmp: Float,
        val beatPeriod: Float,
        val tau: Float,
        val stretchDiv: Float,
        val stretchMax: Float,
        val releaseWaveRatio: Float = 0.40f,
        val waveEnabled: Boolean = true,
        val releaseSpeed: Float = 1.00f,
        val releaseWave: Float = 1.00f,
        /** 外轮廓样式：只换形状，不换材质。 */
        val shape: com.hyperboom.core.OrbShape = com.hyperboom.core.OrbShape.DEFAULT,
    )

    companion object {
        /**
         * 大括号里这些数字都是从 HTML 原型标定完直接搬过来的，
         * 每一项都对应原型里的一帧一帧量过的观感，不要凭感觉改。
         */
        val DEFAULT = Orb(
            sizeDp = 104f,
            milky = 0.30f,
            growDur = 0.34f,
            burst = 1.08f,
            burstDur = 0.46f,
            zoom = 1.55f,
            refraction = 0.50f,
            chroma = 3.2f,
            flow = 0.45f,
            waveAmp = 26f,
            waveEnabled = true,
            releaseWaveRatio = 0.40f,
            waveRange = 3.2f,
            waveDur = 0.62f,
            releaseSpeed = 1.00f,
            releaseWave = 1.00f,
            dim = 0.30f,
            panelDim = 0.55f,
            beatAmp = 0.018f,
            beatPeriod = 1.5f,
            tau = 0.070f,
            stretchDiv = 3600f,
            stretchMax = 0.17f,
        )

        // ============================================================
        // 手感标定常量。不暴露成滑杆（原因见类注释），要改就改这里。
        // ============================================================

        /** 长出时的阻尼比。< 1 会有过冲，0.62 对应约 7.5% 的果冻感。 */
        const val ZETA_GROW = 0.62f

        /** 松手外扩的阻尼比。比长出更低，才有"q弹"那一下。 */
        const val ZETA_BURST = 0.35f

        /** 时长 → 刚度系数：ω = OMEGA_K / 时长。按"90% 稳定时间≈时长"标定。 */
        const val OMEGA_K = 3.4f

        /** 外扩的刚度系数。8.7 对应"峰值出现在约 0.35×时长"。 */
        const val BURST_OMEGA_K = 8.7f

        /** 外扩期间的继续上撑系数，让球在整个时长里都在缓慢变大。 */
        const val BURST_CREEP = 0.08f

        /** 渐隐指数。2.5 表示起手就明显在淡（前 1/3 掉约 68%）。 */
        const val FADE_POW = 2.5f

        /** 收回（异常路径）的阻尼比，避免回弹。 */
        const val ZETA_STOP = 0.90f
    }
}
