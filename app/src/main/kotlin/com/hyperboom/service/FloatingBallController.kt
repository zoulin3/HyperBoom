package com.hyperboom.service

import android.content.Context
import android.graphics.PixelFormat
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import com.hyperboom.R
import com.hyperboom.core.BoomLog
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.min

/**
 * 悬浮球：**拖到哪里，就从哪里炸**。
 *
 * ## 视觉
 * `res/drawable/boom_ball.xml`（深墨蓝渐变球 + 细白描边 + 顶部玻璃高光 +
 * 科技蓝中心点，52dp）。**玻璃球不是它** —— 玻璃球是长按之后的识别球
 * （见 `ui/overlay/GlassOrb.kt`），那颗要"球内透明、球外压暗"的透镜语义；
 * 悬浮球是常驻实体按钮，压暗全屏会让桌面一直暗着。
 *
 * ## 手感（这里才是"Q 弹"的来源）
 * 视觉是一张静态 XML，但**运动**必须是有质量的：
 *
 * - **跟手**：指数趋近 `k = 1 - exp(-dt/tau)`。手指瞬间移动 300px 时，
 *   球不会瞬移过去，而是"被拽着走"，落后一点再追上 —— 这是重量感。
 *   必须用 dt 算，写成固定比例的 lerp 会让 60Hz / 120Hz / 掉帧时手感完全不同。
 * - **形变**：按速度方向拉长、垂直方向压扁（squash & stretch）。
 *   球在动的时候"扁一下"，这是弹性的主要视觉线索。
 * - **回弹**：松手贴边用阻尼弹簧 `a = -ω²(p-target) - 2ζω·v`，ζ < 1 才有过冲，
 *   撞到边缘会**弹过头再回来**。每帧拆 [SUB_STEPS] 个子步积分，
 *   否则低阻尼 + 高刚度时数值发散，球直接飞出屏幕。
 * - **按住呼吸**：按下 180ms 后开始极小幅起伏，表示"我收到了"。
 *
 * ## 帧率（为什么上一版拖起来一顿一顿）
 * 上一版在 `ACTION_MOVE` 里直接改窗口坐标。触摸事件上报频率远高于刷新率
 * （这台机器 120Hz+），每个事件都 `updateViewLayout` 一次 = 每帧好几次
 * 跨进程 relayout，主线程被自己的输入回调堵住，于是掉帧。
 *
 * 现在：**触摸事件只记录目标点**，位置全交给 [frameCallback] 每帧算一次，
 * 一帧最多一次 relayout，且整数坐标没变就不调。
 */
class FloatingBallController(
    private val context: Context,
    @Suppress("unused") private val scope: kotlinx.coroutines.CoroutineScope,
    private val onBoomAt: (x: Float, y: Float) -> Unit,
) {

    private val wm = context.getSystemService(WindowManager::class.java)
    private val density = context.resources.displayMetrics.density

    /** 球直径；`boom_ball.xml` 的描边/高光就是按 52dp 调的。 */
    private val ballSize = (BALL_SIZE_DP * density).toInt()

    /**
     * 窗口比球大一圈。
     *
     * 形变（拉伸 + 压扁 + 按下放大）会让图形超出球本身，
     * 窗口刚好等于球时边缘会被裁掉，看起来像"缺一块"。
     * 多出来的空间是透明的，不参与绘制。
     */
    private val windowSize = (BALL_SIZE_DP * WINDOW_RATIO * density).toInt()

    private val ballRadius = ballSize / 2f

    private var root: FrameLayout? = null
    private var ball: ImageView? = null
    private var params: WindowManager.LayoutParams? = null
    private var isShown = false

    // ---- 运动状态（球心屏幕坐标）----
    private var cx = 0f
    private var cy = 0f
    private var vx = 0f
    private var vy = 0f
    private var targetX = 0f
    private var targetY = 0f

    // ---- 手势 ----
    private var dragging = false
    private var moved = false
    private var pointerX = 0f
    private var pointerY = 0f
    private var downRawX = 0f
    private var downRawY = 0f
    private var grabDx = 0f
    private var grabDy = 0f
    private var pressHold = 0f
    private var beating = false

    // ---- 视觉插值 ----
    private var angleDeg = 0f
    private var growCur = 1f
    private var pressAmt = 0f
    private var pulsePhase = 0f

    // ---- 帧循环 ----
    private var running = false
    private var lastFrameNs = 0L

    /** 上一次真正推给 WMS 的窗口坐标；相等就跳过 relayout。 */
    private var lastAppliedX = Int.MIN_VALUE
    private var lastAppliedY = Int.MIN_VALUE

    // ---- 屏幕尺寸缓存 ----
    private var cachedW = 0
    private var cachedH = 0

    val showing: Boolean get() = isShown

    /* ==================== 生命周期 ==================== */

    fun show() {
        if (isShown) return
        val wm = wm ?: return
        if (root != null) return
        runCatching {
            invalidateScreenSize()
            val (sw, sh) = screenSize()

            val container = FrameLayout(context)
            val view = ImageView(context).apply {
                setBackgroundResource(R.drawable.boom_ball)
            }
            container.addView(
                view,
                FrameLayout.LayoutParams(ballSize, ballSize, Gravity.CENTER),
            )

            cx = sw - ballRadius - dp(10)
            cy = sh / 2f
            targetX = cx
            targetY = cy

            val p = WindowManager.LayoutParams(
                windowSize,
                windowSize,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    // 窗口比球大，贴边时有一半会挂到屏幕外，必须允许越界
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
            }

            container.setOnTouchListener { _, event -> handleTouch(event) }

            wm.addView(container, p)
            root = container
            ball = view
            params = p
            isShown = true
            applyWindow(force = true)
            render(1f, 1f, 0f)
            BoomLog.i("Ball", "shown at (${cx.toInt()},${cy.toInt()}) size=${BALL_SIZE_DP.toInt()}dp")
        }.onFailure { BoomLog.e("Ball", "show failed", it) }
    }

    fun hide() {
        val r = root ?: return
        root = null
        ball = null
        params = null
        isShown = false
        lastAppliedX = Int.MIN_VALUE
        lastAppliedY = Int.MIN_VALUE
        stopLoop()
        runCatching { wm?.removeView(r) }
        BoomLog.i("Ball", "hidden")
    }

    fun destroy() = hide()

    /* ==================== 触摸 ==================== */

    /**
     * 触摸回调**只记录意图**，一像素都不改窗口。
     *
     * 真正的位移在 [frameCallback] 里按 dt 积分，
     * 这样无论底层上报多少 Hz，一帧最多一次窗口 relayout。
     */
    private fun handleTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = true
                moved = false
                beating = false
                pressHold = 0f
                /* 每次按下刷新一次屏幕尺寸：旋转屏幕后下一次手势就对了。 */
                invalidateScreenSize()
                pointerX = event.rawX
                pointerY = event.rawY
                downRawX = event.rawX
                downRawY = event.rawY
                /* 抓取偏移：手指相对球心的向量，避免一按球就跳到手指下面。 */
                grabDx = cx - event.rawX
                grabDy = cy - event.rawY
                vx = 0f
                vy = 0f
                startLoop()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                pointerX = event.rawX
                pointerY = event.rawY
                if (abs(event.rawX - downRawX) > TAP_SLOP_PX ||
                    abs(event.rawY - downRawY) > TAP_SLOP_PX
                ) {
                    moved = true
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                dragging = false
                beating = false
                if (moved) {
                    /*
                     * 球必须先让开再炸。
                     *
                     * 松手瞬间球正压在炸开点上：
                     * - 无障碍遍历会把球自己算进候选节点；
                     * - 截图 OCR 会把球画进位图。
                     * 表现就是"炸出来是球的圆圈"。所以直接瞬移贴边（不走弹簧）、
                     * 立刻推一次窗口，再触发取词。
                     */
                    snapToEdge(instant = true)
                    applyWindow(force = true)
                    val boomX = event.rawX
                    val boomY = event.rawY
                    BoomLog.i("Ball", "boom at ($boomX,$boomY)")
                    root?.post { onBoomAt(boomX, boomY) }
                } else {
                    /* 原地松手：只回吸边缘，用弹簧（能看见"弹"回来）。 */
                    snapToEdge(instant = false)
                    startLoop()
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                beating = false
                snapToEdge(instant = false)
                startLoop()
                return true
            }
        }
        return false
    }

    /** 吸到最近的左右边缘，纵向保持原位（只夹在屏幕内）。`instant` = 跳过弹簧。 */
    private fun snapToEdge(instant: Boolean) {
        val (sw, sh) = screenSize()
        val margin = dp(8)
        val edgeX = if (cx < sw / 2f) margin + ballRadius else sw - margin - ballRadius
        val edgeY = cy.coerceIn(
            margin + ballRadius,
            (sh - margin - ballRadius).coerceAtLeast(margin + ballRadius),
        )
        targetX = edgeX
        targetY = edgeY
        if (instant) {
            cx = edgeX
            cy = edgeY
            vx = 0f
            vy = 0f
        }
        BoomLog.d("Ball", "snap -> (${edgeX.toInt()},${edgeY.toInt()})")
    }

    /* ==================== 帧循环 ==================== */

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            val dt = if (lastFrameNs == 0L) {
                1f / 60f
            } else {
                ((frameTimeNanos - lastFrameNs) / 1_000_000_000.0).toFloat().coerceIn(0f, 0.05f)
            }
            lastFrameNs = frameTimeNanos
            step(dt)
            if (running) Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun startLoop() {
        if (running) return
        running = true
        lastFrameNs = 0L
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun stopLoop() {
        if (!running) return
        running = false
        lastFrameNs = 0L
        Choreographer.getInstance().removeFrameCallback(frameCallback)
    }

    private fun step(dt: Float) {
        val (sw, sh) = screenSize()

        // ---------- 位移 ----------
        if (dragging) {
            /* 钳制「想去的位置」而不是钳制结果，否则贴边时速度被清零、回弹失效。 */
            val wantX = (pointerX + grabDx)
                .coerceIn(ballRadius, (sw - ballRadius).coerceAtLeast(ballRadius))
            val wantY = (pointerY + grabDy)
                .coerceIn(ballRadius, (sh - ballRadius).coerceAtLeast(ballRadius))

            val k = 1f - exp(-dt / TAU)
            val prevX = cx
            val prevY = cy
            cx += (wantX - cx) * k
            cy += (wantY - cy) * k
            if (dt > 1e-4f) {
                vx = (cx - prevX) / dt
                vy = (cy - prevY) / dt
            }
        } else {
            val w = OMEGA
            val c = 2f * ZETA * w
            val kk = w * w
            val h = dt / SUB_STEPS
            repeat(SUB_STEPS) {
                val ax = -kk * (cx - targetX) - c * vx
                val ay = -kk * (cy - targetY) - c * vy
                vx += ax * h
                vy += ay * h
                cx += vx * h
                cy += vy * h
            }
        }

        // ---------- 形变 ----------
        val speed = hypot(vx, vy)
        /* 速度单位是 px/s，STRETCH_DIV 是按 CSS px 调的，要乘 density 归一。 */
        val stretch = min(speed / (STRETCH_DIV * density), STRETCH_MAX)
        if (speed > 26f * density) {
            angleDeg = Math.toDegrees(atan2(vy, vx).toDouble()).toFloat()
        }

        /* 按下放大走缓动，不能写成二值，否则按下那一帧会硬跳。 */
        growCur += ((if (dragging) GROW else 1f) - growCur) * min(dt / 0.16f, 1f)

        // ---------- 按住呼吸 ----------
        if (dragging && !moved) {
            pressHold += dt
            if (pressHold >= PRESS_DELAY_S) beating = true
        }
        val pressTarget = if (beating) 1f else 0f
        pressAmt += (pressTarget - pressAmt) * min(dt / 0.18f, 1f)
        if (pressAmt < 0.004f) {
            pressAmt = 0f
            pulsePhase = 0f
        } else {
            pulsePhase += dt / BEAT_PERIOD
            if (pulsePhase >= 1f) pulsePhase -= 1f
        }
        /* (1 - cos) 两端斜率为 0，循环接缝处完全平滑；sin 会在接缝处顿一下。 */
        val beat = (1f - cos(pulsePhase * TWO_PI)) * 0.5f
        val pulse = 1f + BEAT_AMP * beat * pressAmt

        // ---------- 应用 ----------
        val sx = (1f + stretch) * growCur * pulse
        val sy = (1f - stretch * 0.82f) * growCur * pulse
        render(sx, sy, angleDeg)
        applyWindow()

        // ---------- 收敛判定 ----------
        val settled = !dragging &&
            abs(cx - targetX) < 0.5f && abs(cy - targetY) < 0.5f &&
            hypot(vx, vy) < 8f * density
        if (settled) {
            cx = targetX
            cy = targetY
            vx = 0f
            vy = 0f
            render(1f, 1f, angleDeg)
            applyWindow()
            if (pressAmt < 0.004f) {
                pressAmt = 0f
                stopLoop()
            }
        }
    }

    /**
     * 形变只动 View 的渲染属性（scale/rotation），
     * 不碰布局、不碰窗口 —— 全部在渲染线程完成，零 IPC。
     *
     * 顺序很重要：必须**先转再缩放**（View 的 matrix 就是 rotate ∘ scale），
     * 缩放才会发生在速度轴上，球看起来是"朝运动方向被拉长"。
     */
    private fun render(scaleX: Float, scaleY: Float, rotationDeg: Float) {
        val v = ball ?: return
        if (v.scaleX != scaleX) v.scaleX = scaleX
        if (v.scaleY != scaleY) v.scaleY = scaleY
        if (v.rotation != rotationDeg) v.rotation = rotationDeg
    }

    private fun applyWindow(force: Boolean = false) {
        val p = params ?: return
        val r = root ?: return
        val nx = (cx - windowSize / 2f).toInt()
        val ny = (cy - windowSize / 2f).toInt()
        if (!force && nx == lastAppliedX && ny == lastAppliedY) return
        lastAppliedX = nx
        lastAppliedY = ny
        p.x = nx
        p.y = ny
        runCatching { wm?.updateViewLayout(r, p) }
    }

    /* ==================== 工具 ==================== */

    private fun dp(value: Int): Int = (value * density).toInt()

    private fun invalidateScreenSize() {
        cachedW = 0
        cachedH = 0
    }

    /*
     * 屏幕尺寸必须缓存。
     *
     * `currentWindowMetrics` 是跨进程调用，帧循环里每帧查一次会明显拖慢，
     * 缓存后只在展示时和每次按下时刷新，旋转屏幕也能跟上。
     */
    private fun screenSize(): Pair<Int, Int> {
        if (cachedW > 0 && cachedH > 0) return cachedW to cachedH
        val fromWm = runCatching {
            val b = wm?.currentWindowMetrics?.bounds
            if (b != null) b.width() to b.height() else null
        }.getOrNull()
        val result = if (fromWm != null && fromWm.first > 0 && fromWm.second > 0) {
            fromWm
        } else {
            val m = context.resources.displayMetrics
            m.widthPixels to m.heightPixels
        }
        cachedW = result.first
        cachedH = result.second
        return result
    }

    private companion object {
        /** 球直径，对应 `boom_ball.xml` 里按 52dp 调的描边与高光。 */
        const val BALL_SIZE_DP = 52f

        /** 窗口 = 球 × 该倍数，多出来的是形变余量（透明，不参与绘制）。 */
        const val WINDOW_RATIO = 1.45f

        /** 超过这个位移才算拖动，否则视为原地点击。 */
        const val TAP_SLOP_PX = 12f

        // ---- 物理 ----
        /** 跟手时间常数：越大越"重"，越小越"贴手"。 */
        const val TAU = 0.055f

        /** 弹簧角频率与阻尼比。ζ < 1 才有过冲 —— Q 弹就靠这个。 */
        const val OMEGA = 17f
        const val ZETA = 0.36f
        const val SUB_STEPS = 4

        // ---- 形变 ----
        const val STRETCH_MAX = 0.13f
        const val STRETCH_DIV = 4200f
        const val GROW = 1.06f

        // ---- 呼吸 ----
        const val BEAT_PERIOD = 0.80f
        const val BEAT_AMP = 0.022f
        const val PRESS_DELAY_S = 0.180f

        val TWO_PI = (2.0 * Math.PI).toFloat()
    }
}
