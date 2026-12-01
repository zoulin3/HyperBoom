package com.hyperboom.ui.overlay

import com.hyperboom.core.OrbPrefs
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow

/**
 * 识别球的出场 / 退场动画。
 *
 * ## 一整套逻辑都是从 HTML 原型搬过来的
 *
 * `demo/orb-glass.html` 里那套弹簧 + 单调钳制 + 立即渐隐，已经在浏览器里
 * 逐帧数值验证过（`check-burst.js` / `check-anim.js`）。这里**逐行照搬**，
 * 不做"优化"，避免两边观感漂移。
 *
 * ## 三个状态
 *
 * | 状态 | 尺寸目标 | 时长 | 说明 |
 * |---|---|---|---|
 * | HOLDING  | 1                     | growDur  | 从小到大长出来，过冲 7.5% |
 * | RELEASING| burst×（含 creep 上撑） | burstDur | 向外扩一点点 + 立即渐隐 |
 * | IDLE     | 0                     | —        | 贴地即停 |
 *
 * ## 为什么用弹簧而不是缓动曲线
 *
 * 缓动曲线（easeOutBack 之类）起手速度不为 0，第一帧就到 20%+，
 * 看起来是"啪一下出现"。弹簧从 0 起振、初速 0，第一帧只有 2%，
 * 才有"从小到大"的过程。
 */
internal class OrbSpring(private var orb: OrbPrefs.Orb) {

    var scale: Float = 0f
        private set
    private var vel: Float = 0f

    /** 松手外扩期间到过的最大尺寸，用于单调钳制（只许变大）。 */
    private var burstMax: Float = 0f

    var phase: Phase = Phase.IDLE
        private set

    /** 松手后经过的时间，驱动渐隐与外扩上撑。 */
    var releaseT: Float = 0f
        private set

    /** Zero while holding/rounding; styling starts only with the actual enlargement. */
    val releaseProgress: Float
        get() = if (phase == Phase.RELEASING)
            (releaseT / maxOf(0.05f, orb.burstDur)).coerceIn(0f, 1f) else 0f

    /** 松手那一刻的不透明度。中途松手时 < 1，从这个值接着淡，不会跳回不透明。 */
    private var releaseAlpha0: Float = 1f

    enum class Phase { IDLE, HOLDING, RELEASING }

    fun updatePrefs(next: OrbPrefs.Orb) {
        orb = next
    }

    /** 长按成立：球从 0 起振。 */
    fun startHold() {
        phase = Phase.HOLDING
        scale = 0f
        vel = 0f
        burstMax = 0f
        releaseT = 0f
        releaseAlpha0 = 1f
    }

    /**
     * 松手：从当前尺寸开始外扩，透明度从这里起算。
     *
     * ## 为什么要防"还没起振就松手"
     *
     * 面板可能很快就展开（取词快 + 光晕时长早过），
     * visible 的下降沿可能和上升沿落在同一帧甚至更早。
     * 这时 phase 还是 IDLE —— 直接 finish() 会留下"球从没出现过"
     * 但 alive 仍为 true 的状态，看起来就是"球没了"。
     *
     * 现在：IDLE 时把 phase 置成 RELEASING 并从 0 尺寸出发，
     * 弹簧会立刻收敛到 done，帧循环正常收尾。
     */
    fun startRelease() {
        if (phase == Phase.IDLE) {
            /* 还没起振：直接进入退场，下一帧就会判定 done 并收干净 */
            phase = Phase.RELEASING
            scale = 0f
            vel = 0f
            burstMax = 0f
            releaseT = orb.burstDur
            releaseAlpha0 = 0f
            return
        }
        if (phase != Phase.HOLDING) {
            finish()
            return
        }
        phase = Phase.RELEASING
        releaseT = 0f
        /*
         * 外扩从当前尺寸起步：burstMax 先设成当前 scale，
         * 后面的单调钳制才有正确的起始点。
         */
        burstMax = scale
        releaseAlpha0 = alphaForHold()
    }

    fun finish() {
        phase = Phase.IDLE
        scale = 0f
        vel = 0f
        burstMax = 0f
        releaseT = 0f
        releaseAlpha0 = 1f
    }

    /**
     * 一帧的推进。
     *
     * `dt` 单位秒。半隐式欧拉并拆两小步 —— 和 HTML 里一致，
     * 掉帧或切后台时不会发散成负数。
     */
    fun step(dt: Float) {
        if (phase == Phase.IDLE) return

        var want: Float
        var dur: Float
        var zeta: Float
        var omegaK: Float

        when (phase) {
            Phase.HOLDING -> {
                want = 1f
                dur = maxOf(0.05f, orb.growDur)
                zeta = OrbPrefs.ZETA_GROW
                omegaK = OrbPrefs.OMEGA_K
            }
            Phase.RELEASING -> {
                /*
                 * 目标不是定值，而是随进度上爬：
                 * burst × (1 + creep·u)。
                 * 于是球在整个外扩时长里一直缓慢往外涨，不会半路停住。
                 */
                dur = maxOf(0.05f, orb.burstDur)
                val u = min(1f, releaseT / dur)
                want = maxOf(1f, orb.burst) * (1f + OrbPrefs.BURST_CREEP * u)
                zeta = OrbPrefs.ZETA_BURST
                omegaK = OrbPrefs.BURST_OMEGA_K
                releaseT += dt
            }
            Phase.IDLE -> return
        }

        val omega = omegaK / dur
        val steps = 2
        val h = dt / steps
        repeat(steps) {
            val a = -omega * omega * (scale - want) - 2f * zeta * omega * vel
            vel += a * h
            scale += vel * h
        }

        /*
         * 松手外扩**只许变大，不许回缩**。
         *
         * 低阻尼弹簧冲到顶一定会反弹，那样球会"涨一下又缩一下"，
         * 和"向外展开"的直觉相反。这里把位移钳成单调：
         * 一旦开始回落就定在当前值，速度清零。
         */
        if (phase == Phase.RELEASING) {
            if (scale < burstMax) {
                scale = burstMax
                if (vel < 0f) vel = 0f
            } else {
                burstMax = scale
            }
        }

        /* IDLE 兜底：贴地即停，别让弹簧在地下弹 */
        if (phase == Phase.IDLE && scale <= 0f) {
            scale = 0f
            vel = 0f
        }
    }

    /** 按住时透明度跟尺寸绑定：长到约 59% 就完全不透明。 */
    private fun alphaForHold(): Float = min(1f, maxOf(0f, scale) * 1.7f)

    /**
     * 当前不透明度。
     *
     * 松手阶段**按时间**淡出，和尺寸脱钩 ——
     * 因为这时候尺寸是一路变大的，再让尺寸控制透明度就永远淡不掉。
     *
     * 指数用 FADE_POW=2.5（不是 1）：前 1/3 就掉 68%，
     * 观感是"一松手就开始散"，而不是"先长满再变淡"。
     */
    fun alpha(): Float = when (phase) {
        Phase.RELEASING -> {
            /*
             * ==================== 淡出曲线 ====================
             *
             * 原来是 (1-u)^2.5：前 1/3 就掉掉 68%，球还没放大就没影了，
             * 观感是"啪一下消失"而不是"放大着淡出去"。
             *
             * 现在用 smoothstep 的反向：
             *   alpha = 1 - smoothstep(0, 1, u)
             * 放大开始即渐淡：1/4 时保留 84.375%，中点为 50%，末尾平滑归零，
             * 和放大过程同步推进 —— 边长大边变淡，最后一刻自然消失。
             */
            val u = min(1f, releaseT / maxOf(0.05f, orb.burstDur))
            val fade = 1f - (u * u * (3f - 2f * u))
            releaseAlpha0 * fade
        }
        Phase.IDLE -> 0f
        Phase.HOLDING -> alphaForHold()
    }

    /** 当前半径（px）。弹簧输出直接就是尺寸比例，过冲 >1 时球会稍微鼓一下。 */
    fun radiusPx(density: Float): Float = (orb.sizeDp / 2f) * density * maxOf(0f, scale)

    /** 退场是否已经结束（球看不见、外扩也走完）。 */
    fun isDone(): Boolean =
        phase == Phase.IDLE || (phase == Phase.RELEASING && releaseT >= orb.burstDur)
}

/**
 * 单次水波的时间轴。按下和松手使用独立实例，短按释放时不会截断按下水波。
 * 松手水波的幅度小于按下水波，并与球的外扩淡出时长同步。
 */
internal class WaveTimeline {

    private var waveT: Float = -1f
    private var amplitudeScale: Float = 1f
    private var durationOverride: Float? = null

    /**
     * 本帧是否真的在推进。
     *
     * 上层用它决定"球都淡没了要不要还画一帧"——没有这条，
     * [front]/[amp]/[fade] 三个 0 没法区分"没波纹"和"波纹刚起手"。
     */
    val active: Boolean
        get() = waveT >= 0f

    var front: Float = 0f
        private set
    var amp: Float = 0f
        private set
    var fade: Float = 0f
        private set

    fun trigger(amplitudeScale: Float = 1f, durationSeconds: Float? = null) {
        reset()
        this.amplitudeScale = amplitudeScale.coerceIn(0f, 1f)
        durationOverride = durationSeconds
        if (this.amplitudeScale > 0f) waveT = 0f
    }

    fun triggerPress(orb: OrbPrefs.Orb) {
        if (orb.waveEnabled) trigger() else reset()
    }

    fun triggerRelease(orb: OrbPrefs.Orb) {
        if (orb.waveEnabled) trigger(orb.releaseWaveRatio.coerceIn(0f, 0.8f), orb.burstDur)
        else reset()
    }

    fun reset() {
        waveT = -1f
        front = 0f
        amp = 0f
        fade = 0f
    }

    fun running(): Boolean = waveT >= 0f

    fun step(dt: Float, orb: OrbPrefs.Orb) {
        // Turning the total switch off also cancels a ripple already in flight.
        if (!orb.waveEnabled) {
            reset()
            return
        }
        if (waveT < 0f) return
        waveT += dt

        val dur = maxOf(0.05f, durationOverride ?: orb.waveDur)
        val u = min(1f, waveT / dur)

        /* easeOutCubic：波前先快后慢，像真的水波而不是匀速外移 */
        val e = 1f - (1f - u).pow(3)
        front = orb.waveRange * e
        amp = orb.waveAmp * amplitudeScale

        /* 起手 12% 淡入、尾巴 35% 淡出 —— 开头不突跳，结尾不硬停 */
        fade = minOf(minOf(1f, u / 0.12f), minOf(1f, (1f - u) / 0.35f))

        if (u >= 1f) reset()
    }
}
