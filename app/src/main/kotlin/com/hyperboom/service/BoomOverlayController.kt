package com.hyperboom.service

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.graphics.Color
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.hyperboom.capture.CaptureResult
import com.hyperboom.core.BoomLog
import com.hyperboom.core.OrbPrefs
import com.hyperboom.core.TouchCanceller
import com.hyperboom.touch.BoomeState
import com.hyperboom.ui.overlay.BoomOverlayContent
import com.hyperboom.ui.overlay.CLOSE_DURATION_MS
import com.hyperboom.ui.overlay.HALO_DURATION_MS
import com.hyperboom.ui.overlay.OverlayHostState
import com.hyperboom.ui.overlay.OverlayToastBar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import com.hyperboom.core.OrbBackdropPresentationGate
import com.hyperboom.core.OrbBackdropAcquisition

/**
 * 浮层宿主。
 *
 * ## 三段式呈现
 * 长按判定 → **圆圈光效**（[HALO_DURATION_MS]）→ 面板展开 → 关闭时**缩回触点**。
 * 全部在同一个窗口内完成，不存在重建闪屏。
 *
 * ## 返回手势
 * `FLAG_NOT_FOCUSABLE` 的窗口收不到任何按键，BACK 会直接落到下层应用
 * （表现就是"返回手势用不了"）。所以面板显示期间**临时**去掉该 flag 并请求焦点，
 * BACK 先到我们这里、触发**退场动画**（不是立刻销毁），动画结束才恢复 flags
 * 把焦点交还下层。这样返回手势也有回程动画，不再是"啪一下消失"。
 *
 * ## 不闪屏的两个约束
 * 1. 窗口 attach 后**常驻**，只用 visibility 切换，不反复 add/remove；
 * 2. 几何量都是固定输入，不做"测量后回写位移"，杜绝自激振荡。
 */
class BoomOverlayController(
    private val context: Context,
    private val scope: CoroutineScope,
) : LifecycleOwner, ViewModelStoreOwner, SavedStateRegistryOwner {

    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val state = OverlayHostState()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var root: FrameLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var contentVisible = false
    private var expandJob: Job? = null
    private var closeJob: Job? = null
    private var haloTimeoutJob: Job? = null

    /**
     * 按住状态的硬上限看门狗。
     *
     * ## 为什么必须有它
     *
     * `beginHaloHold()` 会把 `haloTimeoutJob` 取消掉（按住期间不设超时，
     * 允许用户慢慢瞄准），收球完全依赖 `endHaloHold()` —— 也就是**依赖 UP/CANCEL 事件送达**。
     *
     * 真机上 UP 事件会丢：root daemon 漏报、手势被上游吞掉（TouchCanceller/系统胶囊）、
     * 或者应用那一刻正忙。一旦丢了，`haloHeld` 永远是 true，
     * `scheduleHaloTimeout()` 走到 `if (haloHeld) return@launch` 直接返回，
     * 于是**球一直挂在屏幕上，只有熄屏（前台服务暂停）才被清掉** —— 用户报的就是这个。
     *
     * 看门狗与任何事件无关：按住超过 [HOLD_HARD_LIMIT_MS] 就当作「UP 丢了」强制收球。
     */
    private var holdWatchdogJob: Job? = null
    private var orbBackdropJob: Job? = null
    private var orbBackdropTimeoutJob: Job? = null
    private val sourceAccessMutex = kotlinx.coroutines.sync.Mutex()
    private var sourceAccessWindow: FrameLayout? = null
    private val backdropGate = OrbBackdropPresentationGate()
    private data class OcrBackdropOwner(val packageName: String?, val x: Float, val y: Float, val at: Long, val generation: Long,
        val cleanOrigin: com.hyperboom.capture.PressContentWindow? = null)
    @Volatile private var ocrPressSource: com.hyperboom.capture.PressContentWindow? = null
    internal fun bindOcrSource(origin: com.hyperboom.capture.PressContentWindow?,generation: Long) {
        if (ocrGestureGeneration==generation) ocrPressSource=origin
    }
    @Volatile private var ocrBackdropOwner: OcrBackdropOwner? = null
    @Volatile private var ocrGestureGeneration = Long.MIN_VALUE

    /** A new DOWN invalidates OCR ownership, even if an older animation is still visible. */
    fun syncOcrGesture(generation: Long) {
        if (generation == ocrGestureGeneration) return
        ocrGestureGeneration = generation
        ocrBackdropOwner = null
        ocrPressSource = null
    }
    private val orbPrefs = com.hyperboom.core.OrbPrefs(context)
    private var statusBarDimView: View? = null

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val store = ViewModelStore()
    private val savedStateController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val viewModelStore: ViewModelStore get() = store
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    /** showHalo calls handled by this instance; diagnostics only. */
    private var ctlCalls = 0

    var isAttached: Boolean = false
        private set

    /** True when addView failed; the service must build a fresh controller next time. */
    var windowCreationFailed: Boolean = false
        private set

    /**
     * 输入法的挂载点（见 [ensureWindow] 里的创建处）。
     *
     * `showSoftInput` 需要一个**可编辑的 View**，传容器进去系统直接返回 false。
     * 这个 EditText 不可见，只负责让输入法有事可做。
     */
    private var imeAnchor: android.widget.EditText? = null

    /**
     * EditText 上一次已知的内容。
     *
     * 用它和 EditText 当前内容做 diff，得到"用户这次改了什么"。
     * 不用 EditText 自己的 `text` 做基准，是因为同步写入时它会被我们改掉。
     */
    private var imeShadow: String = ""

    /** 正在把编辑页状态写进 EditText，此时 TextWatcher 不应回灌。 */
    private var syncingIme: Boolean = false

    val isShowing: Boolean get() = isAttached && state.visible

    private companion object {
        /** 外部变暗强度：0.6 足够压住背景又不会看不清下层轮廓。 */
        const val DIM_AMOUNT = 0.6f

        /**
         * 松手到面板展开之间的最小间隔。
         *
         * 一个 vsync 是 8.3ms（120Hz）/ 16.6ms（60Hz），给 32ms 余量
         * 保证球的退场边沿一定被处理到，而不是和 expand 撞在同一帧。
         */
        const val MIN_EXPAND_DELAY_MS = 32L

        /** 光晕等待取词的上限；超时说明取词失败，直接收起而不是干等。 */
        const val HALO_TIMEOUT_MS = 3500L

        /**
         * 按住状态的硬上限（毫秒）。
         *
         * 12 秒足够「长按 + 慢慢瞄准 + 拖动取词」；超过它一定是 UP 事件丢了，
         * 不是用户真的还在按。到点强制收球，而不是让球无限挂着。
         */
        const val HOLD_HARD_LIMIT_MS = 12_000L

        /** [moveHalo] 里重置超时的最小间隔（毫秒）。触摸 200Hz 时别每帧都重建协程。 */
        const val MOVE_RESCHEDULE_GAP_MS = 400L
    }

    init {
        savedStateController.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
    }

    /**
     * 基础 flags：**不可触摸**。
     *
     * 布局是 MATCH_PARENT 的全屏窗口，可触摸就会吃掉整屏触摸。
     *
     * ## 光晕阶段为什么要改成可触摸
     * 这是用户明确要求的两件事叠加后的结论：
     * 1. "识别球出现时，背景文本不能被上下滑动" —— 光晕阶段若 NOT_TOUCHABLE，
     *    手指继续拖，事件全落到下面的应用，正文跟着滚，球下面的内容一直在变，
     *    取词自然取到错的东西；
     * 2. "不用无障碍" —— 那就不能靠无障碍去吞事件，只能靠窗口自己吃掉。
     *
     * 所以光晕阶段也用 [setTouchable] 放开（见 [showHalo]），
     * **退场阶段**仍然保持 NOT_TOUCHABLE（否则关闭动画期间用户点不回去）。
     */
    private fun baseFlags(): Int =
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
            /*
             * 不要 FLAG_LAYOUT_NO_LIMITS。
             *
             * 带上它窗口会铺到导航条/手势区之外，
             * 用户从屏幕底部上滑时，事件先被这个全屏窗口接住，
             * 于是"上滑直接回到桌面"（当前应用被盖住、手势又没落到系统上）。
             * 去掉后窗口只占可用区域，系统手势区仍然归系统。
             */
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            /*
             * ## 截图安全（用户报"截图后浮层还留在图里"）
             *
             * FLAG_SECURE 会让系统在**截屏 / 录屏 / 投屏**时把本窗口排除在外，
             * 系统截图拿到的是"下面的应用"，不含我们的浮层。
             *
             * 副作用要说清楚：带上这个标志后，用户自己手动截图
             * 也拍不到浮层（这恰好是想要的效果 —— 浮层是临时工具，
             * 不该污染截图）。预览缩略图里同样不会出现。
             *
             * 这不影响浮层本身的显示和交互，只是"不进截图"。
             */
            WindowManager.LayoutParams.FLAG_SECURE

    private var touchable = false

    /** 系统调光是否可用（API 31+ 才有 dimAmount 的稳定行为）。 */
    /** 当前是否处于"外部变暗"状态。 */
    private var dimmed = false

    private val dimSupported: Boolean
        get() = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S

    /**
     * 切换"外部变暗"。
     *
     * 用系统的 FLAG_DIM_BEHIND + dimAmount，而不是自己盖一层遮罩 View：
     * 遮罩 View 会参与触摸分发，之前"上滑滑不动"就是这类问题的变种。
     * 系统调光完全不碰事件流。
     *
     * ## 2026-11-29 修正：编辑页不允许系统调光
     *
     * 用户报「状态栏还是有个底框」。查下来有两个压暗来源，
     * 我在 BoomOverlayContent 里只处理了**内层遮罩**那一个，
     * **系统级 FLAG_DIM_BEHIND 这一层完全没管**：
     *
     * `FLAG_DIM_BEHIND` 让 WindowManager 在本窗口**下方**再叠一层黑 ——
     * 包括状态栏那一条。这层黑不在我们的 Compose 树里，
     * 无论内层怎么改都盖不掉它。
     *
     * 编辑页本身是不透明全屏界面，不需要压暗背景，
     * 所以这里直接跳过系统调光，避免状态栏被压暗一档。
     */
    private fun setDimmed(dimmed: Boolean) {
        if (!dimSupported) return
        /*
         * 编辑态一律不调光。
         *
         * `editSessionActive` 由控制器在进入/退出编辑时维护；
         * 进入编辑后所有 setDimmed(true) 都会被降级为"不调光"。
         */
        val effective = dimmed && !editSessionActive
        val wm = windowManager ?: return
        val params = layoutParams ?: return
        val container = root ?: return
        val base = baseFlagsWithTouch()
        val desired = if (effective) {
            base or WindowManager.LayoutParams.FLAG_DIM_BEHIND
        } else {
            base
        }
        /*
         * 用**面板自己的**暗度，不用球阶段那个。
         *
         * 两者机制不同：球阶段的暗是浮层里画的一层矩形（GlassOrb.drawRect），
         * 面板阶段是系统 FLAG_DIM_BEHIND。共用一个值只有两种结果 ——
         * 要么球太淡、要么面板太黑。分开之后球几乎不暗、面板明显压暗，
         * 层次才对（面板出现才该把注意力抢过来）。
         */
        val amount = if (effective) orbPrefs.panelDim.coerceIn(0f, 1f) else 0f
        this.dimmed = effective
        if (params.flags == desired && params.dimAmount == amount) {
            updateStatusBarDim(effective, amount)
            return
        }
        params.flags = desired
        params.dimAmount = amount
        runCatching { wm.updateViewLayout(container, params) }
            .onFailure { BoomLog.w("Overlay", "dim update failed", it) }
        updateStatusBarDim(effective, amount)
    }

    /**
     * 是否正处于编辑会话中。
     *
     * 编辑页是**全屏不透明**界面，不需要暗化背景；
     * 而且系统级 `FLAG_DIM_BEHIND` 会连带压暗状态栏，
     * 造成"状态栏有个更暗的底框"。
     */
    @Volatile
    private var editSessionActive: Boolean = false

    /**
     * 状态栏沉浸压暗。
     *
     * ## 之前为什么不成功
     *
     * 旧写法只盖住 `status_bar_height` 那么高的一条。但这台机器
     * 状态栏上方还有 152px 的挖孔/裁剪区（displayCutout top inset），
     * 那条遮罩根本到不了最顶部，最上面一截仍然是亮的 ——
     * 用户看到的"还是不一样"就是这个。
     *
     * ## 现在
     *
     * 遮罩高度改成 **状态栏高度 + 挖孔 inset**，并用
     * `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS` + `LAYOUT_NO_LIMITS`
     * 让它真的能画到屏幕最顶端；坐标从 `currentWindowMetrics`
     * 拿真实屏宽，避免在带侧边 cutout 的机型上留边。
     * 窗口不接触摸、不进截图，只负责把最上面那一块压暗。
     */
    private fun updateStatusBarDim(enabled: Boolean, amount: Float) {
        val wm = windowManager ?: return
        val alpha = amount.coerceIn(0f, 1f)
        if (!enabled || alpha <= 0.001f) {
            statusBarDimView?.let { runCatching { wm.removeView(it) } }
            statusBarDimView = null
            return
        }
        /*
         * 颜色必须和 Canvas 里那块静态压暗层**完全一致**：
         * DIM_COLOR(0xFF11141B) 以 alpha = amount 铺一次，
         * 就是 Color.argb(amount*255, 0x11, 0x14, 0x1B)。
         *
         * 之前用的是 (17,20,27) 且状态栏那一条还叠了系统 dim，
         * 于是同一屏上出现两种暗度 —— 用户看到的就是「状态栏还是不一样」。
         */
        val color = Color.argb((alpha * 255f).toInt(), 0x11, 0x14, 0x1B)
        statusBarDimView?.let {
            it.setBackgroundColor(color)
            return
        }

        /*
         * ==================== 沉浸式状态栏：盖住上面一整块 ====================
         *
         * 之前只盖 `status_bar_height` 那么高的一条，这台机状态栏上方
         * 还有 152px 的挖孔/裁剪区，那条遮罩到不了屏幕最顶端，
         * 最上面一截仍然是亮的。
         *
         * 现在高度 = **状态栏底边位置 + 一点余量**，这个值取
         * `WindowMetrics.windowInsets.getInsets(systemBars).top`，
         * 它已经包含了状态栏与挖孔里更高的那个，正是「状态栏下沿」。
         * 系统资源里的 `status_bar_height` 作为兜底（个别机型 inset 读到 0）。
         *
         * 必须 LAYOUT_NO_LIMITS + LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS，
         * 否则带刘海/挖孔的机型会把窗口裁到安全区以下，顶部仍露白。
         */
        val res = context.resources
        val idH = res.getIdentifier("status_bar_height", "dimen", "android")
        val statusBar = if (idH != 0) res.getDimensionPixelSize(idH) else dp(48)
        val insetTop = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            runCatching {
                wm.currentWindowMetrics.windowInsets
                    .getInsetsIgnoringVisibility(
                        android.view.WindowInsets.Type.displayCutout() or
                            android.view.WindowInsets.Type.systemBars(),
                    )
                    .top
            }.getOrDefault(0)
        } else {
            0
        }
        val height = maxOf(statusBar, insetTop) + dp(1)

        val view = View(context).apply { setBackgroundColor(color) }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                /*
                 * 这一层要和主浮层暗得一模一样。主浮层带 FLAG_SECURE，
                 * 若这里不带，系统截图里会出现「状态栏不暗、下面暗」的割裂，
                 * 录屏/投屏同理。
                 */
                WindowManager.LayoutParams.FLAG_SECURE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            fitInsetsTypes = 0
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                @Suppress("DEPRECATION")
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
        runCatching {
            wm.addView(view, lp)
            statusBarDimView = view
            BoomLog.d("Overlay", "status bar dim ${height}px (bar=$statusBar inset=$insetTop) alpha=$alpha")
        }.onFailure { BoomLog.w("Overlay", "status bar dim add failed", it) }
    }

    private fun dp(v: Int): Int =
        (v * context.resources.displayMetrics.density).toInt()

    /**
     * Same real refraction on warm and cold gestures. Reuse a completed/in-flight DOWN
     * capture; if absent or blank, make one fresh capture BEFORE revealing our secure layer.
     * Presentation readiness gates the child animation, not merely window visibility.
     */
    private fun requestOrbBackdrop(x: Float, y: Float, container: FrameLayout) {
        cancelOrbBackdropRequest()
        val ticket = backdropGate.begin()
        val ocrOwner = OcrBackdropOwner(com.hyperboom.core.ForegroundApp.current(), x, y, android.os.SystemClock.elapsedRealtime(), ocrGestureGeneration)
        val prefetched = com.hyperboom.core.OrbBackdropPrefetch.take(x, y)
        if (prefetched != null && !isBlankCapture(prefetched)) {
            backdropGate.finish(ticket)
            state.setOrbBackdrop(prefetched)
            if (ocrGestureGeneration == ocrOwner.generation) ocrBackdropOwner = ocrOwner.copy(cleanOrigin=com.hyperboom.core.OrbBackdropPrefetch.cleanOrigin(prefetched))
            state.setOrbPresentationReady(true)
            BoomLog.i("Overlay", "real orb backdrop ready ticket=$ticket source=prefetch")
            return
        }
        prefetched?.let { runCatching { it.recycle() } }
        state.clearOrbBackdrop()
        val wasVisible = contentVisible || container.visibility == View.VISIBLE
        container.visibility = View.GONE
        contentVisible = false
        BoomeState.overlayVisible = false
        updateStatusBarDim(false, 0f)
        BoomLog.i("Overlay", "real orb backdrop waiting ticket=$ticket; animation gated")

        orbBackdropTimeoutJob = scope.launch(Dispatchers.Main.immediate) {
            delay(OrbBackdropPresentationGate.MAX_WAIT_MS)
            if (!backdropGate.finish(ticket)) return@launch
            orbBackdropJob?.cancel()
            // Security/capture failure is explicit, not a fabricated texture or endless wait.
            state.setOrbPresentationReady(true)
            BoomLog.w("Overlay", "real backdrop unavailable after bounded wait ticket=$ticket")
            if (state.visible && root === container) reveal(container)
        }
        orbBackdropJob = scope.launch(Dispatchers.IO) {
            var acquired: android.graphics.Bitmap? = null
            try {
                if (wasVisible) awaitHiddenCommit(container)
                acquired = OrbBackdropAcquisition.acquire(
                    take = { com.hyperboom.core.OrbBackdropPrefetch.take(x, y) },
                    awaitPending = { com.hyperboom.core.OrbBackdropPrefetch.awaitPending() },
                    capture = { com.hyperboom.core.OrbBackdropPrefetch.captureNow(context, x, y,ocrPressSource) },
                    usable = { !isBlankCapture(it) },
                    discard = { runCatching { it.recycle() } },
                    active = { backdropGate.owns(ticket) },
                )
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                BoomLog.w("Overlay", "real backdrop capture failed ticket=$ticket", error)
            } finally {
                // Blocking root IO can finish after timeout/cancel: reject it AND recycle it.
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    if (backdropGate.finish(ticket)) {
                        orbBackdropTimeoutJob?.cancel()
                        if (state.visible && root === container) {
                            val image = acquired
                            if (image != null) {
                                state.setOrbBackdrop(image)
                                if (ocrGestureGeneration == ocrOwner.generation) ocrBackdropOwner = ocrOwner.copy(cleanOrigin=com.hyperboom.core.OrbBackdropPrefetch.cleanOrigin(image))
                                acquired = null // Ownership transferred to OverlayHostState.
                                BoomLog.i("Overlay", "real orb backdrop ready ticket=$ticket source=await-or-capture")
                            } else {
                                BoomLog.w("Overlay", "real backdrop unavailable ticket=$ticket; no fake refraction")
                            }
                            state.setOrbPresentationReady(true)
                            reveal(container)
                        }
                    }
                    acquired?.let { runCatching { it.recycle() } }
                    acquired = null
                }
            }
        }
    }

    /** OCR reuses the already-required clean gesture image, avoiding our own secure sphere/dim pixels.
     * No extra screenshot, no new frame loop, and no full-screen retained duplicate. */
    internal suspend fun copyCleanOcrRegion(region: Rect, x: Float, y: Float, packageName: String?, generation: Long,
        pressContentWindow: com.hyperboom.capture.PressContentWindow? = null,
        requirePreMenuPixels: Boolean = false): android.graphics.Bitmap? =
        withContext(Dispatchers.IO) {
            val owner = ocrBackdropOwner
            // If acquisition is still pending, await that bounded existing request once.
            if (owner == null) orbBackdropJob?.join()
            val current = ocrBackdropOwner ?: return@withContext null
            if (requirePreMenuPixels && (pressContentWindow==null || current.cleanOrigin!=pressContentWindow)) return@withContext null
            val verifiedBounds = pressContentWindow?.takeIf {
                it.packageName == packageName && com.hyperboom.core.SystemUiWindowGuard.validateContentOrigin(it,x,y) == null
            }?.bounds
            if (pressContentWindow != null && verifiedBounds == null) return@withContext null
            if (!com.hyperboom.capture.OcrBackdropReusePolicy.permits(current.generation,generation,current.packageName,packageName,
                    current.at,android.os.SystemClock.elapsedRealtime(),current.x,current.y,x,y,verifiedBounds) ||
                generation != ocrGestureGeneration ||
                com.hyperboom.core.ForegroundApp.current(force = true) != packageName
            ) return@withContext null
            state.copyOrbBackdropRegion(region) {
                ocrBackdropOwner === current && ocrGestureGeneration == generation
            }
        }

    /** Recover a hidden source root AFTER the real UP, once per required node/pixel read.
     * Hide only OUR secure feedback window, wait its two committed frames, read once,
     * and restore only if this same gesture still owns the surface. Never restarts an app
     * or a sphere animation; cancellation cannot resurrect a closed/result window. */
    internal suspend fun <T> withSourceWindowExposed(generation: Long,read: suspend () -> T): T? {
        sourceAccessMutex.lock()
        try {
            var changed=false
            val container=withContext(Dispatchers.Main.immediate) {
                if (!ownsCapturePresentation(generation) || state.expandedFlow.value) return@withContext null
                val current=root ?: return@withContext null
                if (current.visibility==View.VISIBLE) {
                    sourceAccessWindow=current
                    current.visibility=View.GONE
                    contentVisible=false
                    BoomeState.overlayVisible=false
                    updateStatusBarDim(false,0f)
                    changed=true
                }
                current
            } ?: return null
            try {
                if (changed) awaitHiddenCommit(container)
                if (!ownsCapturePresentation(generation)) return null
                return read()
            } finally {
                withContext(NonCancellable+Dispatchers.Main.immediate) {
                    if (sourceAccessWindow===container) sourceAccessWindow=null
                    if (changed && root===container && ownsCapturePresentation(generation) && !state.expandedFlow.value) {
                        reveal(container)
                    }
                }
            }
        } finally { sourceAccessMutex.unlock() }
    }

    /** Two one-shot vsyncs only when replacing a visible old overlay; never idle polling. */
    private suspend fun awaitHiddenCommit(container: FrameLayout) = withContext(Dispatchers.Main.immediate) {
        repeat(2) {
            suspendCancellableCoroutine<Unit> { continuation ->
                val callback = Runnable { if (continuation.isActive) continuation.resume(Unit) }
                container.postOnAnimation(callback)
                continuation.invokeOnCancellation { container.removeCallbacks(callback) }
            }
        }
    }

    private fun cancelOrbBackdropRequest() {
        ocrBackdropOwner = null
        backdropGate.cancel()
        orbBackdropTimeoutJob?.cancel()
        orbBackdropTimeoutJob = null
        orbBackdropJob?.cancel()
        orbBackdropJob = null
        state.setOrbPresentationReady(false)
    }

    /** Sparse luminance probe: a black secure frame averages near zero. */
    private fun isBlankCapture(bmp: android.graphics.Bitmap): Boolean {
        if (bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) return true
        /*
         * Only a readable bitmap can be judged. getPixel() throws on HARDWARE bitmaps;
         * treating "unreadable" as "blank" would discard good captures and silently drop
         * the refraction for every gesture.
         */
        if (bmp.config == android.graphics.Bitmap.Config.HARDWARE) return false
        var sum = 0L
        var n = 0
        runCatching {
            val stepX = (bmp.width / 12).coerceAtLeast(1)
            val stepY = (bmp.height / 20).coerceAtLeast(1)
            var y = stepY / 2
            while (y < bmp.height) {
                var x = stepX / 2
                while (x < bmp.width) {
                    val c = bmp.getPixel(x, y)
                    sum += ((c shr 16 and 0xFF) + (c shr 8 and 0xFF) + (c and 0xFF)) / 3
                    n++
                    x += stepX
                }
                y += stepY
            }
        }
        // Not enough usable samples: do not claim the capture is blank.
        if (n < 16) return false
        return (sum / n) < 6L
    }

    /** 当前 flags + 触摸/焦点开关，不含 DIM。 */
    private fun baseFlagsWithTouch(): Int {
        var flags = baseFlags()
        if (touchable) flags = flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        /*
         * 只要出现过"需要聚焦"的意图（WebView 输入框被点过），
         * 就一直保持可聚焦，直到浮层销毁。
         *
         * 这里不能只依赖 backGrabbable：那个值会被 dismiss() 复位，
         * 而复位后如果面板还没真正隐藏，窗口就变回不可聚焦 ——
         * 用户下一次点输入框又踩空档。
         */
        if (backGrabbable || forceFocusable) {
            flags = flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        }
        return flags
    }

    private fun setTouchable(enabled: Boolean) {
        if (touchable == enabled) return
        touchable = enabled
        pushFlags()
    }

    private fun pushFlags() {
        val wm = windowManager ?: return
        val params = layoutParams ?: return
        val container = root ?: return
        var flags = baseFlagsWithTouch()
        // 保留当前调光状态，否则任何一次 flags 更新都会把"外部变暗"抹掉。
        if (dimmed) flags = flags or WindowManager.LayoutParams.FLAG_DIM_BEHIND
        if (params.flags == flags) return
        params.flags = flags
        runCatching { wm.updateViewLayout(container, params) }
            .onFailure { BoomLog.w("Overlay", "updateViewLayout failed", it) }
    }

    private fun ensureWindow(): FrameLayout? {
        root?.let { return it }
        val wm = windowManager ?: run {
            BoomLog.e("Overlay", "windowManager null")
            return null
        }
        return try {
            /*
             * 用 BackInterceptLayout 而不是朴素 FrameLayout：
             * 返回手势必须在窗口层拦截。`setOnKeyListener` 只在容器自己
             * 持有焦点时才回调，而 WebView / 输入框一拿焦点就收不到了 ——
             * 用户看到的"只有点 X 才有动画"就是这个原因。
             */
            val container = BackInterceptLayout(context)
            /*
             * 三个 Owner 必须设在**要 addView 的容器**上，而且要早于任何子 View attach。
             * 崩溃栈 `ViewTreeLifecycleOwner not found from android.widget.FrameLayout{cff7a6f ... 0,0-0,0}`
             * 就是 ComposeView 先 attach、Owner 还没设好导致的。
             * 这里保持"先设 Owner → 再 addView"的顺序，不做任何调整。
             */
            container.setViewTreeLifecycleOwner(this)
            container.setViewTreeViewModelStoreOwner(this)
            container.setViewTreeSavedStateRegistryOwner(this)
            container.visibility = View.GONE

            container.isFocusableInTouchMode = true
            /*
             * 编辑态下返回键只退编辑，不关面板。
             *
             * 这一级必须排在最前面：编辑是最深的一层，
             * 用户按返回的意图几乎一定是"改完了/不改了，回到选词页"。
             */
            container.onBackPressed = {
                /*
                 * 分级返回（四级）：
                 * 0. 正在编辑 → 提交修改、退回选词页；
                 * 1. 正在小窗搜索 → 播"搜索页退出"过渡，回到词块页；
                 * 2. 已斩词 → 先还原原词；
                 * 3. 有选中 → 取消选中，停在这一页；
                 * 4. 否则关闭浮层 → 播"缩回触点"退场动画。
                 *
                 * ## 为什么编辑排最前
                 * 编辑是最深的一层。用户按返回的意图几乎一定是
                 * "改完了/不改了，回到选词页"，而不是把整个面板关掉 ——
                 * 后者会让刚编辑的内容连同面板一起消失。
                 *
                 * ## 为什么斩词排在取消选中之前
                 * 斩开是比选中更"深"的一层状态，
                 * 直接清选中会让用户丢掉刚斩开的那组字，还得重新选一次。
                 */
                when {
                    state.editSession.value != null -> {
                        /*
                         * 返回键退出编辑也必须走**先播退场动画、后销毁会话**。
                         *
                         * 之前这里直接 `endEdit()`，于是 `editSession` 当场变 null，
                         * 编辑页分支立刻被拆掉 —— 面板里那个「退出」按钮有动画，
                         * 按返回键却是瞬间跳回选词页。
                         * 两条出口必须做同一件事，否则修一条等于没修。
                         */
                        state.markEditExiting()
                        scope.launch {
                            kotlinx.coroutines.delay(
                                com.hyperboom.ui.overlay.EditExit_TIMING_MS,
                            )
                            val done = state.endEdit()
                            if (done != null) state.commitEditedText(done)
                        }
                        /*
                         * 返回键退出编辑，同样必须撤销"强制可聚焦"。
                         *
                         * ## 为什么这里漏了会出事
                         *
                         * 上一版只在面板里的「退出」按钮回调里调了 releaseForcedFocus，
                         * 但用户退出编辑的常见方式恰恰是**按返回键**。
                         * 走这条路径时 forceFocusable 一直是 true，
                         * 浮层窗口持续可聚焦、持续抢窗口焦点 ——
                         * 用户在底下真实应用里点什么都没反应，
                         * 必须把浮层整个关掉重进才好。
                         *
                         * 两条退出路径必须做同一件事，否则修了一条等于没修。
                         */
                        releaseForcedFocus()
                        BoomeState.lastTriggerAt = System.currentTimeMillis()
                    }
                    state.searchFlow.value != null -> requestCloseSearch()
                    state.splitActive.value -> {
                        state.requestRestoreSplit()
                        BoomeState.lastTriggerAt = System.currentTimeMillis()
                    }
                    state.clearSelection() -> BoomeState.lastTriggerAt =
                        System.currentTimeMillis()
                    else -> dismiss()
                }
                true
            }

            val view = ComposeView(context).apply {
                setContent {
                    val visible by state.visibleFlow.collectAsState()
                    val expanded by state.expandedFlow.collectAsState()
                    val closing by state.closingFlow.collectAsState()
                    val payload by state.payloadFlow.collectAsState()
                    val pending by state.pendingFlow.collectAsState()
                    val search by state.searchFlow.collectAsState()
                    val searchClosing by state.searchClosingFlow.collectAsState()
                    val chipSelection by state.chipSelection.collectAsState()
                    val restoreSplitSignal by state.restoreSplitSignal.collectAsState()
                    val editSession by state.editSession.collectAsState()
                    val editExiting by state.editExiting.collectAsState()
                    /*
                     * ==================== 焦点兜底 ====================
                     *
                     * 只要编辑会话从"有"变"无"，就撤销强制可聚焦。
                     *
                     * 前面在两个显式退出点都调了 releaseForcedFocus，
                     * 但退出路径不止那两条（无焦点点击外部、面板 dismiss、
                     * 进程内回调里 endEdit…）。漏掉任何一条，用户就会
                     * 遇到"退出编辑后真实应用点不动"。
                     *
                     * 与其逐个补，不如盯着**状态本身**：
                     * 编辑会话消失 = 不再需要键盘 = 必须还回焦点。
                     * 这条兜底与具体入口无关，以后新增退出方式也不会漏。
                     */
                    androidx.compose.runtime.LaunchedEffect(editSession == null) {
                        if (editSession == null) releaseForcedFocus()
                    }
                    /* 转场残影：切编辑前快照的词块，用来播飞散动画。 */
                    val ghosts by state.ghosts.collectAsState()
                    /*
                     * 液态玻璃的折射源。null = 还没截到 / 拿不到，
                     * 这时 HaloAt 会自动退回 Canvas 玻璃观感。
                     */
                    val orbBackdrop by state.orbBackdropFlow.collectAsState()
                    /* 松手计数器：球靠它开始外扩渐隐 */
                    val releaseTick by state.releaseTickFlow.collectAsState()
                    val orbHolding by state.orbHoldingFlow.collectAsState()
                    val orbHoldTick by state.orbHoldTickFlow.collectAsState()
                    val orbPresentationReady by state.orbPresentationReadyFlow.collectAsState()
                    val orbAnimationState by state.orbAnimationFlow.collectAsState()
                    val toastState by state.toastFlow.collectAsState()
                    if (visible) {
                        BoomOverlayContent(
                            payload = payload,
                            pending = pending,
                            windowOrigin = state.windowOrigin.value,
                            expanded = expanded,
                            closing = closing,
                            search = search,
                            searchClosing = searchClosing,
                            onCloseSearch = { requestCloseSearch() },
                            onDismiss = { dismiss() },
                            onCopy = { text -> copyToClipboard(text) },
                            onShare = { text -> shareText(text) },
                            onSearch = { text, kind -> openSearch(text, kind) },
                            onOpenApp = { pkg -> openApp(pkg) },
                            onAppInfo = { pkg -> openAppInfo(pkg) },
                            onRetryOcr = { retryOcr() },
                            onPagePrevious = { state.pageText("before") },
                            onPageNext = { state.pageText("after") },
                            chipSelection = chipSelection,
                            restoreSplitSignal = restoreSplitSignal,
                            onSplitActiveChange = state::updateSplitActive,
                            editSession = editSession,
                            // 退场动画的信号源：漏传这一行，编辑页永远拿不到
                            // editExiting=true，退场几何倒放就永远不会触发。
                            editExiting = editExiting,
                            onEnterEdit = { text ->
                                editSessionActive = true
                                state.beginEdit(text)
                            },
                            onEditSessionChange = { next ->
                                state.updateEdit(next)
                                /*
                                 * 编辑页每一处改动（键盘输入、光标条移动、
                                 * 工具栏按钮）都要把挂载点重新对齐。
                                 *
                                 * 否则用光标条把光标挪到别处后，EditText
                                 * 里的光标还停在原位置，键盘退格会删错地方。
                                 */
                                syncImeAnchor()
                            },
                            onExitEdit = { keep ->
                                /*
                                 * 退出编辑：
                                 * - keep=true  → 提交修改。文本变了就回写选词页重新分词；
                                 * - keep=false → 放弃修改，直接回到选词页。
                                 *
                                 * 注意返回键那一级也要能走到这里（见 onBackPressed），
                                 * 否则用户按返回时会被当成"退出整个浮层"，
                                 * 正在编辑的内容连同面板一起没了。
                                 */
                                /*
                                 * 先播退场动画，再真正销毁会话。
                                 *
                                 * 直接 `endEdit()` 会当场把 editSession 置 null，
                                 * 编辑页分支立刻被拆掉，退场动画没有任何机会播 ——
                                 * 用户看到的就是"啪一下跳回选词页"。
                                 *
                                 * 所以先 `markEditExiting()`（编辑页仍在，开始收起），
                                 * 等 260ms 后（见 BOOM_EDIT_EXIT_MS）再 `endEdit()`。
                                 */
                                state.markEditExiting()
                                /*
                                 * 退场动画 260ms 后再真正销毁会话。
                                 *
                                 * 时间到之前 editSession 仍非 null，编辑页照常渲染，
                                 * 只是几何量从展开态倒放回小卡片。
                                 * 用协程而不是 Handler，避免和已有的 scope 生命周期脱节。
                                 */
                                scope.launch {
                                    kotlinx.coroutines.delay(
                                        com.hyperboom.ui.overlay.EditExit_TIMING_MS,
                                    )
                                    val committed = state.endEdit()
                                    /* 退出编辑：恢复常规调光行为。 */
                                    editSessionActive = false
                                    if (keep && committed != null) {
                                        state.commitEditedText(committed)
                                    }
                                }
                                /*
                                 * 退出编辑必须撤销"强制可聚焦"。
                                 *
                                 * 否则浮层窗口仍然是可聚焦状态，
                                 * 继续抢焦点 → 底下真实应用点什么都没反应，
                                 * 用户必须把浮层彻底关掉再进一次才好。
                                 */
                                dismissEditInput()
                                releaseForcedFocus()
                            },
                            onRequestKeyboard = { launchEditInput() },
                            onDismissKeyboard = { dismissEditInput() },
                            ghosts = ghosts,
                            /*
                             * 进场残影播完**不清空** ghosts。
                             *
                             * 退出时要把逐字卡飞回这些词块位置，所以这份坐标
                             * 必须保留到 endEdit 真正销毁会话时（见 OverlayHostState）。
                             * 这里只重置"残影层已播完"的标志，让退出时能重新播一遍。
                             */
                            onGhostsDone = { /* 保留 ghosts，见上 */ },
                            onCaptureGhosts = { seeds -> state.captureGhosts(seeds) },
                            orbBackdrop = orbBackdrop,
                            releaseTick = releaseTick,
                            orbHolding = orbHolding,
                            orbHoldTick = orbHoldTick,
                            orbPresentationReady = orbPresentationReady,
                            orbAnimationState = orbAnimationState,
                            onOrbReleaseFinished = state::markOrbReleaseFinished,
                            /*
                             * 按住状态卡死时的强制复位。
                             *
                             * pending 如果因为异常路径没被清掉，球层的帧循环
                             * 就永远退不出去（120Hz 写 Compose state，占满主线程）。
                             * 这里把球收掉并清空 pending，让状态机回到可用了状态。
                             */
                            onForcedRelease = {
                                runCatching {
                                    state.signalRelease()
                                    dismissImmediate()
                                }.onFailure {
                                    BoomLog.w("Overlay", "forced release failed", it)
                                }
                            },
                            onChipSelectionChange = { state.updateChipSelection(it) },
                            /*
                             * WebView 里的输入框被点击 → 强制窗口可聚焦。
                             *
                             * 不能只调 setBackGrabbable(true)：那个方法有
                             * `if (backGrabbable == enabled) return` 的短路，
                             * 面板展开时它早已是 true，再次调用直接返回，
                             * 窗口 flags 一点没改 —— 这就是"点地址栏闪退"的根因。
                             */
                            onNeedWindowFocus = { ensureWindowFocusable() },
                        )
                    }
                    /*
                     * ==================== 浮层内提示条（"已复制"）====================
                     *
                     * 放在 `if (visible)` **外面**：即使面板刚收起、甚至浮层只剩一层
                     * 透明底，提示也要能画出来 —— 用户点复制的瞬间，面板往往已经开始退场。
                     *
                     * 为什么不用系统 Toast：本应用是前台服务 + 悬浮窗，HyperOS 会拦截
                     * 来自后台/服务上下文的 Toast，用户经常完全看不到反馈。
                     */
                    OverlayToastBar(toast = toastState, onDismiss = state::clearToast)
                }
            }
            container.addView(
                view,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
            /*
             * ==================== 输入法的挂载点 ====================
             *
             * `InputMethodManager.showSoftInput()` 只对**可编辑的 View** 生效：
             * 传一个 FrameLayout 进去，系统会直接返回 false。
             * 所以需要在容器里放一个真正的 `EditText`。
             *
             * 它**不可见**（1×1、alpha=0、无光标），用户看到的文本流仍由
             * Compose 画在浮层里；它的唯一职责是让输入法有事可做。
             *
             * 为什么要盖在 ComposeView **之上**：输入法焦点跟着 View 走，
             * 放在下面会被 ComposeView 抢走触摸与焦点。
             */
            imeAnchor = android.widget.EditText(context).apply {
                alpha = 0f
                isCursorVisible = false
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                /* 关闭自动纠错/大写，中文输入法下这些会干扰。 */
                inputType = android.text.InputType.TYPE_CLASS_TEXT or
                    android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                    android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                addTextChangedListener(object : android.text.TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                    override fun afterTextChanged(s: android.text.Editable?) {
                        /*
                         * 内容由 [syncImeAnchor] 写入时不要回灌，
                         * 否则会把「同步」当成「用户输入」，无限递归。
                         */
                        if (syncingIme) return
                        val delta = editDiff(imeShadow, s?.toString().orEmpty())
                        imeShadow = s?.toString().orEmpty()
                        if (delta.removed <= 0 && delta.added.isEmpty()) return
                        var session = state.editSession.value ?: return
                        runCatching {
                            /*
                             * 删除与插入**都从 EditText 的真实光标处**回放，
                             * 而不是无脑走 insert/deleteBefore。
                             *
                             * 因为 [syncImeAnchor] 会把 EditText 的内容和光标
                             * 同步成与编辑页一致，所以这里的"删掉一段"
                             * 就是编辑页上"光标左右各删了哪些"，位置自然正确。
                             */
                            session = applyImeDelta(session, delta)
                            state.updateEdit(session)
                            /* 回灌：把编辑页的结果再同步回 EditText（含光标）。 */
                            syncImeAnchor()
                        }.onFailure { BoomLog.w("Overlay", "ime edit failed", it) }
                    }
                })
            }
            container.addView(
                imeAnchor,
                FrameLayout.LayoutParams(1, 1),
            )

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                baseFlags(),
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                alpha = 1f
                /*
                 * ==================== 输入法能否弹出的决定性一项 ====================
                 *
                 * 之前"窗口可聚焦（flags 已无 NOT_FOCUSABLE）、WebView 却拿不到焦点、
                 * showSoftInput 一直返回 false"，根因就在这一行缺失。
                 *
                 * `TYPE_APPLICATION_OVERLAY` 窗口的 softInputMode 默认是
                 * `STATE_UNSPECIFIED`。输入法服务据此判断"这个窗口不需要输入"，
                 * 于是无论怎么 requestFocus / showSoftInput 都会被拒绝。
                 *
                 * 必须**在 addView 时就带上**（事后 updateViewLayout 改它经常不生效），
                 * 并显式声明 STATE_VISIBLE。
                 *
                 * 不设 ADJUST_RESIZE：浮层是全屏 overlay，跟着键盘缩会让面板
                 * 突然变矮、视觉跳动；让它盖住键盘更符合悬浮层的预期。
                 */
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
                /*
                 * 让系统栏区域不归我们管：
                 * 状态栏和导航条仍由系统处理，底部上滑手势照常回到桌面/多任务，
                 * 不会被浮层的全屏窗口吞掉。
                 */
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                    /*
                     * ==================== 状态栏重叠的根因 ====================
                     *
                     * 这里原本是 `fitInsetsTypes = 0` —— 意思是"窗口不受任何系统栏
                     * inset 影响"，窗口从 y=0 开始铺满整屏。
                     *
                     * 对大爆炸面板无所谓：面板自己居中、留了边距，碰不到状态栏。
                     * 但编辑页把工具条放在最顶上，于是工具条被状态栏和刘海**直接盖住**，
                     * 用户看到的"撤销/重做"压着时钟、点不到。
                     *
                     * 改成只避开**系统栏**（状态栏 + 导航条 + 刘海），
                     * 输入法不参与计算 —— 浮层盖住键盘是我们的既定行为，
                     * 跟着键盘缩放会让面板突然变矮、视觉跳动。
                     *
                     * 这样窗口的可用区域就是"状态栏之下、导航条之上"，
                     * 编辑页顶栏落在安全区内，不再和状态栏打架。
                     */
                    /*
                     * ==================== 根因：窗口被裁到状态栏之下了 ====================
                     *
                     * 这里一度写成 `fitInsetsTypes = systemBars() or displayCutout()`，
                     * 意思是"窗口躲开状态栏/刘海"。结果窗口从状态栏下沿才开始，
                     * 编辑态面板即使铺满整块"窗口"也**顶不到屏幕最顶端** ——
                     * 状态栏那一条始终是下层应用/桌面的颜色透出来。
                     * 用户看到的"状态栏区域透明"就是这么来的，跟面板自己的
                     * 背景色、Compose 布局、圆角都无关。
                     *
                     * 现在归零：窗口从 y=0 铺满整屏，一直盖到挖孔区顶部
                     * （配合 LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS）。
                     * 于是编辑态满屏面板的白底直接垫在状态栏图标下面。
                     *
                     * 触摸不受影响：窗口仍带 NOT_TOUCH_MODAL，
                     * 且系统手势区（底部上滑）由 FLAG_NOT_TOUCHABLE 之外的既有逻辑处理，
                     * 和这里是否避开 inset 无关。
                     */
                    fitInsetsTypes = 0
                    @Suppress("DEPRECATION")
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                }
                /*
                 * ==================== 状态栏：保留给系统，但垫纯白 ====================
                 *
                 * 用户定稿：状态栏那一块**留给系统**（时间、信号、电量照常显示），
                 * 我们的页面整体下移到状态栏之下，绝不和状态栏文字重叠；
                 * 但状态栏区域的背景要是**纯白**，不能透出下面的应用/桌面。
                 *
                 * 做法：
                 * - 窗口本身仍从 y=0 铺满整屏（fitInsetsTypes = 0），
                 *   这样才有机会在状态栏那一块画出白色底；
                 * - Compose 侧（BoomOverlayContent）按状态栏高度整体下移可用区域，
                 *   面板只画在状态栏之下（见 statusBarInsetDp）。
                 *
                 * 这里额外给窗口铺一层不透明底色，保证状态栏那一条不是透明的。
                 */
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                    // 状态栏区域由 Compose 侧的白色顶带负责，窗口本身保持半透明，
                    // 避免把整个下层应用也遮白。
                }
                /*
                 * 外部调暗（用户要求"弹出悬浮窗口后外部应用的要变暗背景"）。
                 *
                 * `dimAmount` 让系统在**本窗口下方**再叠一层黑，
                 * 这是系统级效果，比我们自己画一层半透明遮罩更好：
                 * - 不会吃掉触摸（遮罩层是 View 的话会拦截事件）；
                 * - 不额外占一层合成，省电；
                 * - 变暗范围严格跟随窗口。
                 *
                 * 注意必须同时保证窗口是**不透明背景**才有意义：
                 * 这里 FLAG_DIM_BEHIND 配合下面的 dimAmount 使用，
                 * 具体暗度在 setDimmed() 里按显示/隐藏切换。
                 */
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                    // 不在 addView 阶段预设调暗；由 setDimmed() 统一创建系统层和状态栏层。
                    dimAmount = 0f
                }
                /*
                 * ==================== 状态栏发灰的根因 ====================
                 *
                 * 窗口从未显式设过 alpha，系统按默认值 **0.8** 混合整个窗口
                 * （dumpsys 里 `alpha=0.8` 就是它）。于是 Compose 在
                 * 状态栏那一块画的"纯白顶带"，实际是 80% 白 + 20% 下层应用色
                 * —— 用户看到的就是"状态栏那里是灰的、不是沉浸式"。
                 *
                 * 面板自己是不透明背景，0.8 看不出来；只有顶带这一条
                 * 铺在状态栏下面、没有别的东西垫底，才暴露出这个问题。
                 *
                 * 置 1f：窗口完全不透明，顶带才是真白。
                 * 不影响面板外观（面板各有自己的不透明底色），
                 * 也不会盖住下层应用 —— 窗口内容之外的区域本来就是
                 * Compose 根 Box 的透明区，不参与绘制。
                 */
                alpha = 1f
            }

            wm.addView(container, params)
            // 测量窗口内容区在屏幕上的真实原点：HyperOS 下 APPLICATION_OVERLAY
            // 会被状态栏裁掉一段（frame 从 y=152 开始），不补偿就会整体偏上。
            container.post { measureWindowOrigin(container) }
            root = container
            layoutParams = params
            isAttached = true
            BoomeState.overlayVisible = false
            BoomLog.d("Overlay", "window created (kept alive)")
            container
        } catch (t: Throwable) {
            BoomLog.e("Overlay", "create window failed (overlay permission?)", t)
            windowCreationFailed = true
            null
        }
    }

    /**
     * 记录窗口内容区在屏幕上的原点。
     *
     * 用 `getLocationOnScreen` 拿到的是**内容视图**左上角，
     * 已经扣除了窗口被系统裁掉的状态栏高度，正是 Compose 坐标系的原点。
     */
    private fun measureWindowOrigin(container: View) {
        val loc = IntArray(2)
        container.getLocationOnScreen(loc)
        state.windowOrigin.value = loc[0] to loc[1]
        BoomLog.d("Overlay", "window origin = (${loc[0]},${loc[1]})")
    }

    /**
     * 长按判定**瞬间**调用：先在触点画出旋转光环，不等取词结果。
     *
     * 这是"看不到圆圈动画"的修复点。旧时序是
     * 长按 → 取词(100~600ms) → 显示光晕，
     * 用户按下后先有一段空白期，光晕只在收尾闪一下。
     * 现在改成 长按 → 立刻光晕 → 取到词再展开。
     */
    fun showHalo(x: Float, y: Float) {
        // One current renderer for all entry points. Backdrop readiness below controls
        // the first visible animation frame; no discarded/secondary orb controller.
        ctlCalls++
        BoomLog.i(
            "Overlay",
            "showHalo @${x.toInt()},${y.toInt()} ctlCalls=$ctlCalls " +
                "holding=${state.orbHoldingFlow.value} pending=${state.pendingFlow.value != null} " +
                "visible=${state.visible} attached=$isAttached " +
                "backdrop=${state.orbBackdropFlow.value != null}",
        )
        val container = ensureWindow() ?: return
        @Suppress("UNUSED_EXPRESSION")
        closeJob?.cancel()

        /*
         * ==================== 幂等：同一点不重播动画 ====================
         *
         * 用户报"识别球动画会重复两次"。
         *
         * ## 根因
         * 同一次长按会**调用两次** showHalo：
         * 1. `onLongPress` 里先画光晕（让用户立刻看到反应）；
         * 2. `triggerCapture` 里再兜一次（防止重试场景没画过）。
         *
         * 旧实现只用一个 `sameSpot` 来判断要不要重置**计时器**，
         * 但 `presentPending` 和 `reveal` 每次都照常执行 ——
         * 而 `reveal` 会把窗口状态重新推一遍，
         * Compose 侧的入场动画因此**重新开始**，
         * 视觉上就是光圈弹了两次。
         *
         * ## 修法
         * 同一点且窗口已经在显示光晕时，**直接返回**，
         * 一个副作用都不做：不重设坐标、不重新 reveal、
         * 不动计时器。第二次调用变成纯空操作。
         *
         * 判据用 8px（而不是 4px）：手指在同一次按压里
         * 微小的坐标抖动不应该被当成"新的一次"。
         */
        /*
         * 无论下面走不走完整流程，都算「本次手势画过光晕」——
         * showText 靠这个标记决定要不要补播，避免球弹两次。
         */
        haloShownThisGesture = true
        BoomLog.i(
            "Overlay",
            "showHalo @${x.toInt()},${y.toInt()} visible=${state.visible} " +
                "pending=${state.pendingFlow.value != null} expanded=${state.expandedFlow.value} " +
                "attached=$isAttached backdrop=${state.orbBackdropFlow.value != null}",
        )

        val already = state.pendingFlow.value
        val sameSpot = already != null &&
            kotlin.math.abs(already.first - x) < 8f &&
            kotlin.math.abs(already.second - y) < 8f
        if (sameSpot && state.visible) {
            /* 已经在同一位置显示中：完全幂等，直接返回。 */
            return
        }

        measureWindowOrigin(container)
        /*
         * Belt and braces for the cold-start report: the panel has its own path and can
         * appear while the sphere never armed. Arm the hold here as well, so the orb is
         * guaranteed to have an owner for this gesture no matter which entry point the
         * daemon wake-up took.
         */
        if (!state.orbHoldingFlow.value) {
            BoomLog.w("Overlay", "showHalo reached without an armed hold; arming now")
            state.beginOrbHold()
        }
        state.presentPending(x, y)
        /*
         * 光晕一出现就把整层变成**可触摸**：把下面的应用挡在门外。
         *
         * ## 用户报的"识别球在的时候，背景文本还能上下滑动"
         * 光晕阶段以前是 NOT_TOUCHABLE，手指抬起再划、或者还在同一个手势里划，
         * 事件都会落到下层 ScrollView / RecyclerView 上：
         * - 正文滚走了，球下面已经不是你瞄准的那句话；
         * - 滚动手势还会让已有的取词结果作废。
         *
         * 变成可触摸后，这一层自己吃事件（Compose 根节点没有手势处理器，
         * 事件到此为止），下层完全收不到。**零轮询、零无障碍**，
         * 只是一次 flags 更新，比任何"监听 + 拦截"都省电。
         *
         * 光晕消失时的收尾不用担心：`dismiss` / `dismissImmediate` / `hideNow`
         * 三条出口都已经 `setTouchable(false)`。
         */
        setTouchable(true)
        /*
         * 再把**已经在进行中的**那一次手势掐掉。
         *
         * ## 为什么光"可触摸"还不够
         * 手指是长按 2.5 秒之后才继续拖的 —— 这一串事件在按下那一刻
         * 就已经分配给了下面的应用。改窗口 flags 只能拦住**之后**的新触摸，
         * 拦不住这条已经开始的流，所以正文还会跟着滚。
         *
         * `TouchCanceller` 走 root 的 `service call input cancelCurrentTouch`：
         * 宿主的 View 立刻收到 `ACTION_CANCEL`，长按/滚动逻辑当场终止。
         * 这是本项目已有的能力（取词完抑制系统胶囊用的就是它），
         * 只在开始/结束时各调一次，**不轮询、不碰无障碍**。
         *
         * 我们自己的触摸判定读的是内核 evdev（旁路），不受这次取消影响 ——
         * 继续拖动照样能移动球，抬手照样能取词。
         */
        scope.launch(Dispatchers.IO) {
            runCatching { TouchCanceller.cancelCurrentTouch(context) }
                .onFailure { BoomLog.d("Overlay", "halo touch cancel failed: " + it.javaClass.simpleName) }
        }

        // Whole-screen real source supports dragging anywhere. When missing, capture
        // before reveal AND before mounting the animation; never hide a playing sphere.
        if (!sameSpot) {
            BoomeState.lastHaloAt = System.currentTimeMillis()
            /* 按住期间不排超时（由 begin/endHaloHold 控制）。 */
            if (!haloHeld) scheduleHaloTimeout()
        }
        expandJob?.cancel()
        // A prefetch hit is immediate. Cold/missed prefetch keeps the window and the
        // animation gated until the one-shot real capture completes.
        requestOrbBackdrop(x, y, container)
        reveal(container)
    }

    /**
     * 长按后不松手拖动：圆圈跟着手指走。
     *
     * 只在光晕阶段（还没展开面板）生效 ——
     * 面板一旦展开，拖动属于面板内的选词，不能再挪圆圈。
     */
    /**
     * 手指是否仍按着（长按后未松手）。
     *
     * 长按触发时置 true，松手/取消时置 false。
     * 光晕超时逻辑靠它判断"现在是在等取词，还是用户还在瞄准"。
     */
    @Volatile
    private var haloHeld = false

    /** 开始按住（长按触发瞬间）。 */
    fun beginHaloHold() {
        haloHeld = true
        state.beginOrbHold()
        /* 按住期间不设超时：用户可能慢慢瞄准。 */
        haloTimeoutJob?.cancel()
        startHoldWatchdog()
    }

    /**
     * 启动按住看门狗：UP 事件丢失时兜底收球。
     *
     * 只在真的「还在按住」时才动手；已经收过球（`haloHeld == false`）就什么都不做，
     * 避免和正常的 UP 收尾打架。
     */
    private fun startHoldWatchdog() {
        holdWatchdogJob?.cancel()
        holdWatchdogJob = scope.launch {
            delay(HOLD_HARD_LIMIT_MS)
            if (!haloHeld) return@launch
            BoomLog.w(
                "Overlay",
                "hold watchdog fired after ${HOLD_HARD_LIMIT_MS}ms: UP event lost, forcing release",
            )
            /*
             * 先发 release 让球播退场动画；如果此时还没有结果面板，
             * 直接把整层收掉 —— 否则一块空的浮层会挡住下面应用。
             */
            runCatching {
                endHaloHold()
                if (!state.expandedFlow.value && state.pendingFlow.value == null) {
                    dismissImmediate()
                }
            }.onFailure { BoomLog.w("Overlay", "watchdog release failed", it) }
        }
    }

    /** 松手：恢复超时兜底，避免真的卡住。 */
    /**
     * 本次手势是否已经画过光晕。
     *
     * 由 [showHalo] 置 true，手势结束时复位。用来防止
     * 「onLongPress 画一次 + showText 又画一次」导致球弹两次。
     */
    @Volatile
    private var haloShownThisGesture = false

    /** 手势结束（抬手 / 取消）时复位标记，让下一次长按能正常播光晕。 */
    fun resetHaloGestureFlag() {
        haloShownThisGesture = false
    }

    /** True even while backdrop capture gates the physical window. Overlay taps
     * must neither invalidate its in-flight capture nor enqueue host prefetches. */
    val blocksNewCaptureGestures: Boolean get() = state.visible

    fun ownsCapturePresentation(generation: Long): Boolean =
        state.visible && ocrGestureGeneration == generation

    fun endHaloHold() {
        holdWatchdogJob?.cancel()
        holdWatchdogJob = null
        // Start the exit on the real UP. A pending halo also counts: on a cold start
        // beginHaloHold() and showHalo() may come from different code paths, and the
        // sphere must still exit even if this instance's haloHeld flag was not set.
        if (haloHeld || state.pendingFlow.value != null) state.signalRelease()
        haloHeld = false
        if (state.pendingFlow.value != null && !state.expandedFlow.value) {
            scheduleHaloTimeout()
        }
    }

    fun moveHalo(x: Float, y: Float) {
        if (state.expandedFlow.value) return
        if (state.pendingFlow.value == null) return
        state.movePending(x, y)
        /*
         * ## 拖动期间**不要**每个事件都重置光晕超时
         *
         * 这一段以前每次拖动都调 `scheduleHaloTimeout()`，
         * 而它内部是 `job.cancel()` + `scope.launch { delay(3500) }`。
         * 触摸上报 200+ Hz，等于每秒取消/新建两百个协程 ——
         * 用户报的"拖动识别球帧率很低"有一半是这里造成的。
         *
         * 而且它其实**完全没用**：手指按着的时候 `haloHeld == true`，
         * 那个 delay 到点后第一行就 return 了。真正需要兜底的只有
         * "手指抬起之后还没出结果"这一种情况，由 [endHaloHold] 负责。
         *
         * 所以这里只在"没按住"（LSP 链路等异常时序）时才重置，且限频。
         */
        if (!haloHeld) {
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastMoveRescheduleAt > MOVE_RESCHEDULE_GAP_MS) {
                lastMoveRescheduleAt = now
                scheduleHaloTimeout()
            }
        }
    }

    /** [moveHalo] 里重置超时的最小间隔，避免高频触摸事件打满主线程。 */
    private var lastMoveRescheduleAt = 0L

    /**
     * 光晕超时兜底。
     *
     * 取词可能失败（无障碍没连、附近没字、OCR 超时）。
     * 旧实现里失败后浮层就**永远停在光晕状态**，
     * 而它是全屏窗口 —— 用户会觉得"屏幕卡住了、滑不动"。
     * 这里挂一个一次性超时：到点还没出结果就自动收起。
     */
    private fun scheduleHaloTimeout() {
        haloTimeoutJob?.cancel()
        haloTimeoutJob = scope.launch {
            delay(HALO_TIMEOUT_MS)
            /* 用户还按着 → 不判定为失败，继续等他瞄准。 */
            if (haloHeld) return@launch
            if (state.pendingFlow.value != null && !state.expandedFlow.value) {
                BoomLog.w("Overlay", "halo timeout, capture gave no result, show failure")
                showFailure("识别没有完成\n请对准当前区域重新长按。")
            }
        }
    }

    /**
     * 展示取词结果。
     *
     * ## 修复"圆圈有时不出现 / 重复打开 / 第二次才转一圈"
     *
     * 旧实现有三个叠加的时序问题：
     * 1. **LSP 链路从不调 showHalo**：模块直接投递结果，
     *    于是 `lastHaloAt == 0`，光晕压根没画过，用户看到的是"直接打开"。
     * 2. `state.present()` 会把 `pendingFlow` 清空 → 光晕被替换成面板，
     *    再由下面的延时逻辑展开，视觉上像"打开了一次又重开一次"。
     * 3. `lastHaloAt` 在上一轮没有被重置，第二次长按算出的 remain 为 0，
     *    于是"第二次才转一圈"（第一次光晕时长被算成已过）。
     *
     * 现在的规则：
     * - 如果这次还没有光晕（`pendingFlow == null`），**先补画光晕**，
     *   保证"必定先有圆圈"这一条对两条链路都成立；
     * - 光晕至少展示 [HALO_DURATION_MS]，从**本次**开始计时，
     *   而不是沿用上一轮的时间戳；
     * - 计时结束后一次性 `expand()`，不重建内容，因此不会重复打开。
     */
    fun showText(result: CaptureResult) {
        val container = ensureWindow() ?: return
        // Only successful text reaches this entry; failures/password denials use showFailure.
        com.hyperboom.core.CaptureHistoryStore.get(context).recordSuccess(result)
        measureWindowOrigin(container)
        closeJob?.cancel()
        BoomeState.lastTriggerAt = System.currentTimeMillis()

        val hadHalo = haloShownThisGesture || state.pendingFlow.value != null
        expandJob?.cancel()
        haloTimeoutJob?.cancel()

        if (hadHalo) {
            // 如果 UP 已启动退场，此调用是幂等的，不会把动画从头再播。
            state.signalRelease()
            state.present(result)
        } else {
            // 无光晕的直投路径先挂载球，不能在同一帧把 pending 清掉。
            showHalo(result.x, result.y)
            BoomeState.lastHaloAt = System.currentTimeMillis()
            haloShownThisGesture = true
        }
        reveal(container)

        expandJob = scope.launch {
            val ready = withTimeoutOrNull(OrbBackdropPresentationGate.MAX_WAIT_MS + 300L) {
                state.orbPresentationReadyFlow.first { it }
            }
            if (!state.visible) return@launch
            if (ready == null) {
                // Missing backdrop readiness is not permission to leave a live sphere
                // or silently abandon a valid text result.
                BoomLog.w("OrbTransition", "backdrop acknowledgement timed out; stopping orb")
                cancelOrbBackdropRequest()
                state.stopOrbAnimation()
                state.expand()
                setTouchable(true)
                setBackGrabbable(true)
                setDimmed(true)
                reveal(container)
                return@launch
            }
            if (!hadHalo) {
                delay(HALO_DURATION_MS)
                state.signalRelease()
                state.present(result)
            }
            val releaseTick = state.releaseTickFlow.value
            // 等实际帧循环完成，不用按下时间推算，也不再固定 32ms 就出面板。
            val fallbackMs = (maxOf(orbPrefs.burstDur, orbPrefs.waveDur).coerceIn(0.05f, 1.2f) * 1000f).toLong() + 1000L
            val completed = withTimeoutOrNull(fallbackMs) {
                state.orbReleaseFinishedTickFlow.first { it >= releaseTick }
            }
            if (completed == null) {
                BoomLog.w("OrbTransition", "release acknowledgement timed out tick=$releaseTick; renderer stopped")
                state.finishOrbReleaseFallback(releaseTick)
            }
            // 最终透明帧先提交，再显示面板，避免两者同帧重叠。
            // Frame-loop completion already confirms the sphere has faded; hand over immediately.
            if (state.releaseTickFlow.value != releaseTick || !state.visible) return@launch
            state.expand()
            setTouchable(true)
            setBackGrabbable(true)
            setDimmed(true)
            BoomeState.lastHaloAt = 0L
            BoomLog.i("OrbTransition", "panel expand after release tick=$releaseTick confirmed=${completed != null}")
        }
        expandJob?.invokeOnCompletion {
            if (!state.expandedFlow.value) BoomeState.lastHaloAt = 0L
        }
    }

    /**
     * 自检/调试入口：不经过长按，直接把词块面板和搜索页拉起来。
     *
     * 只在 `adb shell am start-foreground-service -a com.hyperboom.TEST_SEARCH`
     * 这条路径上调用，正常使用流程不受影响。有了它，浮层里的输入法问题
     * 可以在真机浮层上直接复现和验证，而不是靠肉眼猜。
     */
    fun debugShowSearch(result: CaptureResult, query: String, url: String) {
        showText(result)
        scope.launch {
            delay(700)
            state.openSearch(query, com.hyperboom.service.SearchEngines.KIND_WEB, url)
            // 搜索页一出现就要可点、可聚焦，否则输入法无法 attach。
            setTouchable(true)
            setBackGrabbable(true)
            setDimmed(true)
            runCatching { ensureWindowFocusable() }
        }
    }

    /** 带过渡动画地退出搜索页（点 X 与返回手势共用）。 */
    private fun requestCloseSearch() {
        if (state.searchFlow.value == null) return
        if (state.searchClosingFlow.value) return
        state.beginSearchClosing()
        closeJob?.cancel()
        closeJob = scope.launch {
            delay(CLOSE_DURATION_MS + 30)
            state.closeSearch()
        }
    }

    fun showFailure(message: String) {
        val container = ensureWindow() ?: return
        expandJob?.cancel()
        haloTimeoutJob?.cancel()
        closeJob?.cancel()
        cancelOrbBackdropRequest()
        state.stopOrbAnimation()
        state.clearOrbBackdrop()
        haloHeld = false
        haloShownThisGesture = false
        BoomeState.lastHaloAt = 0L
        // 和 showText 保持一致：失败卡也要用当前窗口原点做坐标补偿，
        // 否则某些时机（窗口刚被系统挪动过）会画偏。
        measureWindowOrigin(container)
        state.presentFailure(message)
        setTouchable(true)
        setBackGrabbable(true)
        setDimmed(true)
        reveal(container)
    }

    /** 等 Compose 画好一帧再让窗口可见，避免露出透明底那一帧。 */
    /**
     * 让窗口可见。
     *
     * ## 不能再用 OnPreDrawListener（这是"圆圈有时不显示"的真正根因）
     * 旧实现等 `onPreDraw` 才把窗口设为 VISIBLE。但窗口此时是 `GONE`，
     * **GONE 的 View 根本不参与绘制遍历，onPreDraw 永远不会回调** ——
     * 于是可见性被推迟到某个偶然时机（下一次布局/其它事件）才生效。
     * 表现就是：有时正常显示光晕，有时直接跳到面板、甚至一闪不出。
     *
     * 现在直接置 VISIBLE。不需要担心"露出透明底那一帧"：
     * 窗口本身是 TRANSLUCENT，Compose 内容在下一帧就会画好，
     * 而这段时间里屏幕上是完全透明的，用户看不到任何中间态。
     */
    private fun reveal(container: FrameLayout) {
        if (backdropGate.waiting || sourceAccessWindow===container) return // Capture/root access sees a clean source.
        // 光晕的背景由静态 Canvas 绘制，状态栏补齐同一暗度，不叠加系统 dim。
        updateStatusBarDim(true, orbPrefs.dim.coerceIn(0f, 1f))
        if (contentVisible) return
        contentVisible = true
        BoomeState.overlayVisible = true
        container.visibility = View.VISIBLE
        // 探针：确认真机 logcat 里能看到本进程的 D 级日志。
        android.util.Log.d("HBProbe", "reveal visible=true")
    }

    /** 探针：进入编辑态时无条件打一条，用于确认状态真的切过去了。 */
    private fun probeEditState(tag: String, session: Any?) {
        android.util.Log.d(
            "HBProbe",
            "$tag editSession=" + (session?.let { "present" } ?: "null"),
        )
    }

    /**
     * 面板期间让窗口能收 BACK。
     *
     * 打开：去掉 NOT_FOCUSABLE 并请求焦点；
     * 关闭：恢复原 flags，把焦点交还下层。
     */
    private var backGrabbable = false

    /*
     * 这里曾有一个 `seizeFocusToDismissSelection()`：临时去掉 NOT_FOCUSABLE
     * 抢焦点，想借此逼宿主结束 ActionMode 从而收掉 selection handles。
     *
     * 实测（Compose 应用）确认它是**拉锯**而不是解决：
     *   抢焦点 → 选择器消失（窗口数 5→2）
     *   → 80ms 后焦点还回去 → 宿主立刻重建（窗口数 2→5）
     * 结果菜单反复闪现，比不清更糟，因此整体移除。
     *
     * Compose 的选区存在应用自己的 SelectionManager 里，无障碍层读不到
     * （日志恒为 `range=0..0`）也改不了；纯无障碍方案到此为边界。
     */

    /**
     * 强制让窗口变成**可聚焦**，供 WebView 内的输入框使用。
     *
     * ## 为什么单独需要这个方法
     * 用户报的"点地址栏就闪退"是一个反复复发的老 bug，根因不在输入法，
     * 而在**窗口 flags 与内存状态脱钩**：
     *
     * `setBackGrabbable(true)` 开头有一句 `if (backGrabbable == enabled) return`。
     * 面板展开时这个值已经是 true，于是用户点输入框再次调用时**直接返回**，
     * 窗口 flags 一个字节都没改。可此时真实 flags 很可能因为别处调过
     * `pushFlags()` / `dismiss()` 已经退回 `FLAG_NOT_FOCUSABLE`。
     *
     * 结果就是：WebView 收到点击 → 申请 InputConnection → 窗口不可聚焦
     * → IME attach 失败 → HyperOS 直接把进程杀掉。
     * 而这个错位取决于调用时序，所以表现为"间歇性闪退、修好又复发"。
     *
     * ## 做法
     * 无条件重算并**比对真实 flags**，不一致就写入，不看内存布尔值。
     * 同时把"可聚焦"这个意图固化成 [forceFocusable]，
     * 后续任何 `pushFlags()` 都不会把它撤掉。
     */
    /**
     * 弹出编辑模式的键盘 —— **直接弹在浮层自己的窗口上**。
     *
     * ## 为什么不再用 EditInputActivity
     *
     * 之前是通过一个透明 Activity 承接输入法。真机日志证明这条路走不通：
     *
     * ```
     * 11:11.512 [EditInput] onCreate
     * 11:11.522 VRI ime:[0,0,0,1085]        ← 键盘确实弹了
     * 11:13.543 [Overlay] hidden (window kept)  ← 1.5s 后浮层被隐藏
     * 11:15.609 [EditInput] onPause          ← Activity 被压到后台
     * ```
     *
     * Activity 启动会把它的 Task 提到最前（`moveTaskToFront`），
     * 而悬浮窗是 `TYPE_APPLICATION_OVERLAY`，层级永远在 Activity 之上。
     * MIUI 于是判定浮层不再属于前台场景，执行 `EXIT_FLOAT_WINDOW`，
     * 我们自己再把容器 `View.GONE`。结果是编辑页消失、键盘悬空 ——
     * 用户看到的就是「点了没反应」。
     *
     * ## 现在的做法
     *
     * 编辑模式本来就是**全屏接管**：进入后浮层盖满屏幕，用户不可能
     * 与底下的应用交互。所以"浮层可聚焦会抢触摸"这个顾虑在这里不成立 ——
     * 而那正是 [ensureWindowFocusable] 唯一的代价。
     *
     * 因此：置可聚焦 → 让 Compose 侧那个隐藏输入框拿到焦点 → 弹键盘。
     * 退出编辑时 [releaseForcedFocus] 会把标志还原，宿主应用恢复正常。
     */
    private fun launchEditInput() {
        BoomLog.i("Overlay", "launchEditInput: focusing overlay for IME")
        /* 让窗口可聚焦，并撤销 NOT_FOCUSABLE。 */
        ensureWindowFocusable()
        val anchor = imeAnchor ?: run {
            BoomLog.w("Overlay", "launchEditInput: no ime anchor")
            return
        }
        /*
         * 必须延到下一帧。
         *
         * `ensureWindowFocusable` 里的 `updateViewLayout` 是异步生效的：
         * 同一帧内窗口仍是 NOT_FOCUSABLE，此时 requestFocus 会被系统拒绝。
         */
        anchor.post {
            runCatching {
                /*
                 * 先把编辑页的文本与光标灌进挂载点。
                 *
                 * 不同步的话 EditText 是空的，退格时差值为 0 ——
                 * 用户只能删自己刚打的字，删不掉原有的（见 [syncImeAnchor]）。
                 */
                syncImeAnchor()
                anchor.requestFocus()
                val imm = context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                imm?.showSoftInput(anchor, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                BoomLog.i("Overlay", "launchEditInput: showSoftInput requested")
            }.onFailure { BoomLog.w("Overlay", "showSoftInput failed", it) }
        }
    }

    /**
     * 收起编辑模式的键盘。
     *
     * 键盘现在挂在浮层自己的窗口上，所以可以直接用挂载点的 token 收起，
     * 不必再结束任何 Activity。
     */
    private fun dismissEditInput() {
        val anchor = imeAnchor ?: return
        runCatching {
            val imm = context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            imm?.hideSoftInputFromWindow(anchor.windowToken, 0)
            /*
             * 清空挂载点。
             *
             * 它只是输入法的中介，内容没有任何意义；留着的话下一次进编辑时
             * 第一次输入的 diff 会以旧内容为基准，算出错误的增量。
             */
            anchor.setText("")
            BoomLog.i("Overlay", "dismissEditInput: hideSoftInput requested")
        }.onFailure { BoomLog.w("Overlay", "hideSoftInput failed", it) }
    }

    /**
     * 从旧文本到新文本，**增删各是多少**。
     *
     * ## 为什么需要算删除
     *
     * 输入法的按键有两类：产生字符的（字母、候选词、空格）和**不产生字符**的
     * （退格、`deleteSurroundingText`）。前者表现为文本变长，后者只表现为变短。
     * 旧实现只看「新增了多少」，于是键盘上的退格完全没反应。
     *
     * ## 为什么能只用长度差判断删除次数
     *
     * 输入法改写 EditText 时，光标始终在**末尾**（我们的 EditText 不可见、
     * 光标也没有被用户移动），所以用户按一次退格 = 末尾少一个码点。
     * 这里返回"少了几个码点"，调用方按这个次数调 `deleteBefore`。
     *
     * 用码点而不是 char 计数：emoji 占两个 char，删一次是少一个**码点**。
     *
     * @return [Delta.removed] 被删掉的码点数；[Delta.added] 新增的字符串。
     */
    private fun editDiff(before: String, after: String): ImeDelta = computeImeDelta(before, after)

    /**
     * 把编辑页的文本与光标同步进输入法挂载点。
     *
     * ## 为什么必须同步
     *
     * 用户报「他可以删新增的字符，但不能删本来就在那儿的」。
     *
     * 根因：EditText 一直是**空**的，只是输入法的中转站。打一个字进去，
     * 它变长一个字 → 差值算出 1 个新增 → 插到编辑页光标处。
     * 但再按退格时，EditText 已经空了，差值是 0 —— 什么都不会发生。
     * 于是"只能删自己刚打的，删不掉原有的"。
     *
     * 现在把 EditText 的内容与光标**始终对齐编辑页**：
     * 退格时它的内容真的变短，diff 才能算出"编辑页上该删几个"。
     */
    private fun syncImeAnchor() {
        val anchor = imeAnchor ?: return
        val session = state.editSession.value ?: return
        val want = session.text
        val wantCursor = session.cursorOffset.coerceIn(0, want.length)
        if (anchor.text.toString() == want && anchor.selectionStart == wantCursor) return
        syncingIme = true
        runCatching {
            anchor.setText(want)
            anchor.setSelection(wantCursor)
            imeShadow = want
        }.onFailure {
            BoomLog.w("Overlay", "syncImeAnchor failed", it)
        }
        syncingIme = false
    }

    /**
     * 把输入法的增删差分**在光标处**回放到编辑会话上。
     *
     * 与直接调 `insert` / `deleteBefore` 的区别：
     * 那两个函数只作用于光标位置，而输入法可能改了光标**前后**任意一段
     * （候选词替换、多字删除）。这里按 diff 给出的区间就地替换，
     * 位置永远与用户在键盘上看到的一致。
     */
    private fun applyImeDelta(
        session: com.hyperboom.ui.overlay.EditSessionState,
        delta: ImeDelta,
    ): com.hyperboom.ui.overlay.EditSessionState {
        val text = session.text
        val cursor = session.cursorOffset.coerceIn(0, text.length)
        /*
         * `removed` 个码点、从光标往前数。diff 只给了"删了多少"，
         * 位置以编辑页光标为准 —— 输入法的退格就是删光标前的内容。
         */
        var start = cursor
        repeat(delta.removed) {
            start = com.hyperboom.ui.overlay.EditSessionState
                .previousEditableOffset(text, start)
        }
        val next = text.substring(0, start) + delta.added + text.substring(cursor)
        return com.hyperboom.ui.overlay.EditOps.applyEditText(
            session, next, start + delta.added.length,
        ) ?: session
    }

    fun ensureWindowFocusable() {
        /*
         * 先把调用点与三个前置条件都记下来。
         *
         * 之前这里一旦提前 return 就毫无痕迹，导致"键盘不弹"查不下去 ——
         * 分不清是没调用、还是调了但窗口对象缺失。
         */
        com.hyperboom.core.DebugTrace.event(
            "OVERLAY",
            "ensureWindowFocusable enter root=${root != null} wm=${windowManager != null} " +
                "params=${layoutParams != null} attached=$isAttached",
        )
        val container = root ?: return
        val wm = windowManager ?: return
        val params = layoutParams ?: return
        forceFocusable = true
        runCatching {
            /*
             * 直接基于当前真实 flags 计算，而不是走 pushFlags() 那条
             * "先看内存状态再决定改不改"的路径 —— 那正是脱钩的来源。
             */
            /* 基于**真实** flags 计算：去掉 NOT_FOCUSABLE，并确保可触摸。 */
            val desired = params.flags and
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv() and
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            if (params.flags != desired) {
                params.flags = desired
                wm.updateViewLayout(container, params)
            }
            /*
             * softInputMode 已在 addView 时设好（见 ensureWindow），
             * 这里只处理 flags。
             */
            if (params.flags != desired) {
                params.flags = desired
                wm.updateViewLayout(container, params)
            }

            container.isFocusable = true
            container.isFocusableInTouchMode = true
            container.requestFocus()
            BoomLog.d("Overlay", "ensureWindowFocusable: flags=0x${params.flags.toString(16)}")
            com.hyperboom.core.DebugTrace.event(
                "OVERLAY",
                "ensureWindowFocusable flags=0x${params.flags.toString(16)}",
            )
        }.onFailure {
            BoomLog.w("Overlay", "ensureWindowFocusable failed", it)
        }
    }

    /**
     * 是否被强制要求可聚焦。
     *
     * 一旦为 true，[baseFlagsWithTouch] 就不再叠加 `FLAG_NOT_FOCUSABLE`，
     * 避免后续任何一次 `pushFlags()` 把输入能力撤掉。
     */
    @Volatile
    private var forceFocusable = false

    /**
     * 撤销"强制可聚焦"，并把窗口标志刷回去。
     *
     * ## 为什么必须有这个
     *
     * [forceFocusable] 一旦置上就永远不会自己复位 —— 注释里写明了原因
     * （怕面板隐藏后窗口变回不可聚焦，用户再点输入框踩空档）。
     *
     * 但编辑模式是**临时**的：为了让它弹键盘，[ensureWindowFocusable] 会把
     * 整个浮层窗口改成可聚焦。退出编辑后这个状态没人复位，于是浮层
     * 仍然可聚焦、仍然抢着窗口焦点 —— 用户在底下那个真实应用里
     * **点什么都没反应**，必须把浮层整个关掉重进一次才好。
     *
     * 这就是"退出编辑后真实应用用不了、要重新进一次"的根因。
     */
    private fun releaseForcedFocus() {
        if (!forceFocusable) return
        forceFocusable = false
        pushFlags()
        com.hyperboom.core.DebugTrace.event("OVERLAY", "releaseForcedFocus")
    }

    private fun setBackGrabbable(enabled: Boolean) {
        val container = root ?: return
        backGrabbable = enabled
        pushFlags()
        /*
         * requestFocus 必须延到下一帧。
         *
         * 调用点紧接着 `pushFlags()`（updateViewLayout 是异步生效的）。
         * 在同一帧里 requestFocus 时窗口还是 NOT_FOCUSABLE，
         * 系统直接丢弃这次请求 —— 于是"搜索页输入框点不出键盘"。
         * 这里 post 一帧，等窗口的可聚焦属性真正落地后再要焦点。
         */
        container.post {
            if (backGrabbable) {
                container.isFocusableInTouchMode = true
                container.requestFocus()
            } else {
                container.clearFocus()
            }
        }
    }

    /**
     * 关闭：**先播退场动画**（缩回触点 210ms），动画结束再隐藏窗口。
     *
     * 这是"返回手势动画太丑"的修复点：旧实现在 BACK 回调里直接 `GONE`，
     * 面板没有任何回程。现在统一走 [state.beginClosing] → 延时 → 隐藏。
     */
    fun dismiss() {
        if (!isAttached) return
        if (!contentVisible) return
        if (state.closing) return
        expandJob?.cancel()
        /*
         * ## 这里为什么**不能**清选区
         *
         * 曾经在这里调 clearSelectionQuietly()，想顺手把宿主的高亮收掉。
         * 结果引入了一处必崩：
         *
         *   at AccessibilityNodeInfo.performAction
         *   at SelectionClearer.clearOn/·walk   ← 递归遍历整棵无障碍树
         *   at CaptureCoordinator.clearSelection
         *   at BoomOverlayController.dismiss
         *   at ViewGroup.dispatchTouchEvent      ← **跑在触摸分发链上**
         *
         * dismiss() 既会被"关闭按钮"调用，也会被触摸事件触发。
         * 在触摸分发里同步遍历整棵树 + 逐节点 performAction，
         * 会直接把主线程拖住（无障碍跨进程调用，每个节点一次 binder），
         * 树稍大就 ANR / 被系统杀掉。
         *
         * 清选区只在接管那一刻做过一次就够了（见 BoomRunService.runTakeover），
         * 关面板时完全没有必要再来一遍。
         */
        // 立刻交还按键与触摸，否则退场期间返回键和滑动都会被吃掉。
        setBackGrabbable(false)
        setTouchable(false)
        // 退场同时取消调暗，避免"面板没了但屏幕还是暗的"。
        setDimmed(false)
        state.beginClosing()
        closeJob?.cancel()
        closeJob = scope.launch {
            delay(CLOSE_DURATION_MS + 30)
            hideNow()
            /*
             * 退场结束后**主动清掉** overlayVisible。
             *
             * hideNow 里已经清了一次，但历史上有异常路径漏掉这一步，
             * 而 TouchMonitor.blocked 依赖这个标志 —— 一旦卡住，
             * 之后所有长按都被静默丢弃，用户看到的就是
             * "滑不动 / 再长按也没反应"。这里双保险，成本为零。
             */
            BoomeState.overlayVisible = false
        }
    }

    /** 立即隐藏（灭屏、前台切换、服务销毁用，不需要动画）。 */
    fun dismissImmediate() {
        expandJob?.cancel()
        closeJob?.cancel()
        setBackGrabbable(false)
        setTouchable(false)
        setDimmed(false)
        hideNow()
    }

    private fun hideNow() {
        cancelOrbBackdropRequest()
        haloTimeoutJob?.cancel()
        /* 折射源必须跟着清：旧图留着，下次长按会折射到别处的文字 */
        state.clearOrbBackdrop()
        statusBarDimView?.let { runCatching { windowManager?.removeView(it) } }
        statusBarDimView = null
        setTouchable(false)
        state.hide()
        val container = root ?: return
        if (!contentVisible) return
        contentVisible = false
        BoomeState.overlayVisible = false
        container.visibility = View.GONE
        BoomLog.d("Overlay", "hidden (window kept)")
    }

    fun destroy() {
        cancelOrbBackdropRequest()
        expandJob?.cancel()
        state.clearOrbBackdrop()
        statusBarDimView?.let { runCatching { windowManager?.removeView(it) } }
        statusBarDimView = null
        closeJob?.cancel()
        state.hide()
        val r = root
        root = null
        contentVisible = false
        isAttached = false
        BoomeState.overlayVisible = false
        if (r != null) runCatching { windowManager?.removeView(r) }
        BoomLog.d("Overlay", "destroyed")
    }

    // ------------------------------------------------------------ 动作

    /**
     * 复制到剪贴板。
     *
     * ## 为什么旧实现会「看起来复制成功、其实没复制」
     *
     * Android 10+ 对剪贴板写入有前台上限：**应用没有焦点窗口时，
     * `setPrimaryClip` 不抛异常，只被系统静默拒绝**（логcat 里是
     * "Denying clipboard access to ... application is not in focus"）。
     * 旧代码包在 `runCatching` 里，无论成功失败都弹「已复制」——
     * 用户在 QQ 里点了复制、粘贴出来还是旧内容，就是这个原因。
     *
     * ## 现在的顺序
     *
     * 1. 写入后**回读校验**（同样需要焦点，能读回来说明确实写进去了）；
     * 2. 失败则先把浮层窗口切成可聚焦（拿到焦点系统才允许写）再试一次；
     * 3. 仍失败就走 root 兜底（`cmd clipboard set-text`）；
     * 4. 全都失败才提示失败 —— 绝不再假报成功。
     */
    /**
     * 复制到剪贴板。
     *
     * ## 两次踩坑的完整根因
     *
     * Android 10+ 对剪贴板有**焦点限制**：应用没有焦点窗口时，
     * `setPrimaryClip` 不抛异常、只被系统静默拒绝。
     *
     * 第一次修的时候，我用「写入后回读校验」来判断成功 —— **这是错的**：
     * 回读（`getPrimaryClip`）受同一条焦点规则限制，没焦点时返回 null。
     * 于是明明写成功了，我也判成失败，接着又走了一个 `cmd clipboard set-text`
     * 的 root 兜底。那个子命令在部分 ROM 上不存在或语义不同，
     * 等于在**一次成功的复制之后又去动剪贴板**，把内容弄丢 ——
     * 用户看到的「复制又用不了了」就是这么来的。
     *
     * ## 现在的判据
     *
     * 1. 先把浮层窗口切成可聚焦，并**等它真正拿到焦点**（WMS 是异步的）；
     * 2. 写入后用 [ClipboardManager.OnPrimaryClipChangedListener] 判断成败 ——
     *    只要系统真的接受了这次写入，监听器就会回调，**不依赖读权限**；
     * 3. 不再有任何"兜底写入"：宁可如实提示失败，也不在成功之后再动剪贴板。
     *
     * 写入与等待都在 IO 线程，主线程只负责最后的提示。
     */
    private fun copyToClipboard(text: String) {
        if (text.isBlank()) {
            toast("没有可复制的内容")
            return
        }
        /*
         * 先记一份应用内副本。
         *
         * 系统剪贴板这条链路可能整段失败（没有焦点、HyperOS 拦截、
         * ClipboardActivity 也没抢到），但**应用内**的复制语义不该跟着丢：
         * 用户复制完回到编辑页点粘贴必须能粘上。
         * 放到最前面，成功失败都留一份，见 [BoomClipboard]。
         */
        com.hyperboom.ui.overlay.BoomClipboard.remember(text)
        scope.launch {
            /*
             * 快路径：只有**浮层已经持有焦点**时才值得试。
             *
             * 判据用 `hasWindowFocus()` 而不是"试一下看能不能写"：
             * 没有焦点时写入会被静默丢弃，等回调要等到超时 ——
             * 旧实现总共要等 60+260+80+360≈760ms，用户点了复制要愣一下才见反馈，
             * 而结果往往还是"失败、转 Activity"。直接判焦点，成功路径只剩几十毫秒。
             */
            var ok = false
            if (root?.hasWindowFocus() == true) {
                ok = withContext(Dispatchers.IO) { writeAndAwaitClipChange(text, 120) }
            }
            if (ok) {
                /*
                 * 统一文案「已复制」：用户只要求这一句。
                 *
                 * 用浮层内提示而不是系统 Toast —— 后者在 HyperOS 上
                 * 会被后台/服务上下文限制，用户看不到。
                 */
                state.showToast("已复制")
                BoomLog.i("Overlay", "copied ${text.length} chars")
                return@launch
            }
            /*
             * ==================== 浮层写不进去 → 交给前台 Activity ====================
             *
             * 走到这里说明浮层窗口没有焦点（或写入被拒），系统不认我们的"焦点应用"身份。
             * 与其继续重试或抢焦点，不如启用 [ClipboardActivity]：
             * 它以前台 Activity 身份写入，结果（"已复制"/"复制失败"）由它自己提示，
             * 这里不再重复弹提示，避免两处结论打架。
             */
            BoomLog.w("Overlay", "overlay clipboard refused, falling back to ClipboardActivity")
            val started = runCatching {
                context.startActivity(ClipboardActivity.intent(context, text))
                true
            }.getOrDefault(false)
            if (!started) {
                state.showToast("复制失败：系统拒绝了剪贴板写入")
            }
        }
    }

    /**
     * 写入并等待系统确认（剪贴板变更回调）。
     *
     * 判据用监听器而不是回读：回读需要读权限（同样受焦点限制），
     * 会在成功时返回 null 造成误判。监听器只在系统**真的接受**写入时回调。
     *
     * 阻塞等待，必须在 IO 线程调用。
     */
    private fun writeAndAwaitClipChange(text: String, timeoutMs: Long): Boolean = runCatching {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return@runCatching false
        val changed = java.util.concurrent.atomic.AtomicBoolean(false)
        val listener = ClipboardManager.OnPrimaryClipChangedListener { changed.set(true) }
        cm.addPrimaryClipChangedListener(listener)
        try {
            cm.setPrimaryClip(ClipData.newPlainText("boom", text))
            val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs
            while (android.os.SystemClock.elapsedRealtime() < deadline && !changed.get()) {
                Thread.sleep(8)
            }
            changed.get()
        } finally {
            runCatching { cm.removePrimaryClipChangedListener(listener) }
        }
    }.getOrDefault(false)

    private fun shareText(text: String) {
        runCatching {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val chooser = Intent.createChooser(send, null).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY)
            }
            /*
             * 先起分享面板，再收浮层。
             *
             * 旧顺序是 dismissImmediate() → startActivity()：
             * 浮层消失到分享面板出现之间有一段空白帧，
             * 用户会觉得"点分享后屏幕闪了一下"。
             * 反过来先拉起分享面板，浮层被系统盖住后再动画收起，
             * 过渡就连续了。
             */
            context.startActivity(chooser)
            scope.launch {
                delay(80)
                dismissImmediate()
            }
        }.onFailure {
            BoomLog.w("Overlay", "share failed", it)
            dismissImmediate()
        }
    }

    /**
     * 搜索引擎。
     *
     * 不内嵌 WebView：浮层是服务窗口，塞 WebView 会引入重量级依赖和生命周期坑，
     * 而且用户通常已有默认浏览器。直接按引擎模板拼 URL 交给系统浏览器。
     * 三档：网页搜索 / 词典 / 百科，和原版 all_search、all_dict 对应。
     */
    private fun openSearch(text: String, kind: Int) {
        val p = com.hyperboom.HyperBoomApp.prefs(context)
        val url = SearchEngines.buildUrl(
            text = text,
            kind = kind,
            webIndex = p.webSearchEngine,
            dictIndex = p.dictSearchEngine,
            wikiIndex = 0,
        )
        /*
         * 在**同一个浮层窗口内**打开搜索页，直接叠在选词面板之上。
         *
         * ## 架构说明
         * 搜索页与选词面板是同一个 overlay 窗口里的两层 Composable
         * （见 BoomOverlayContent 的 search 分支），
         * 所以它是"真正悬浮在选词窗上的小窗"，不需要另起 Activity、
         * 也不需要在下层画一个虚拟的选词框。
         *
         * ## 关于历史上的闪退
         * 之前 WebView 在 overlay 里崩过，当时的结论是"必须用 Activity"。
         * 但 dropbox 里的真实堆栈是：
         *   `ViewTreeLifecycleOwner not found from android.widget.FrameLayout`
         * —— 这是 **Compose 宿主生命周期缺失**，不是 Chromium 问题。
         * 根因已修（container 上三个 Owner 先设、再 addView），
         * 所以内嵌这条路是通的，之前绕道 Activity 属于误判。
         */
        state.openSearch(query = text, kind = kind, url = url)
        setTouchable(true)
        /*
         * 进搜索页就把窗口切到可聚焦：用户点搜索栏时，
         * WebView 会立刻向输入法申请输入连接，
         * 若窗口此刻还是 NOT_FOCUSABLE，IME attach 会失败。
         * 提前切好，中间不存在空档。
         */
        setBackGrabbable(true)
    }

    private fun openApp(packageName: String) {
        if (packageName.isBlank()) return
        runCatching {
            val intent = context.packageManager.getLaunchIntentForPackage(packageName)
            if (intent != null) {
                dismissImmediate()
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            } else {
                openAppInfo(packageName)
            }
        }.onFailure { BoomLog.w("Overlay", "open app failed", it) }
    }

    private fun openAppInfo(packageName: String) {
        if (packageName.isBlank()) return
        runCatching {
            dismissImmediate()
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    .setData(Uri.parse("package:$packageName"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.onFailure { BoomLog.w("Overlay", "open app info failed", it) }
    }

    /** "识别文字"：用最近一次截图重跑 OCR，结果直接替换当前面板。 */
    private fun retryOcr() {
        val last = BoomeState.lastTriggerX
        val lastY = BoomeState.lastTriggerY
        if (last <= 0f || lastY <= 0f) return
        dismissImmediate()
        // 必须强制走 OCR：普通取词会先试无障碍，而这里出现图片卡
        // 正是因为那个位置本来就没有可读文字。不加 force，
        // 重试会得到一模一样的结果，按钮看起来就像坏的。
        BoomRunService.retryCapture(context, last, lastY, forceOcr = true)
    }

    /**
     * 浮层内轻提示（"已复制"）。
     *
     * 供服务侧把复制结果等反馈交给浮层显示 —— `state` 是私有的，
     * 外部不应直接摸状态机。
     */
    fun showOverlayToast(message: String) { state.showToast(message) }

    private fun toast(message: String) {
        runCatching { Toast.makeText(context, message, Toast.LENGTH_SHORT).show() }
    }

}

/*
 * ============================================================================
 * 输入法增量的纯函数部分（从 BoomOverlayController 拆出，便于单测）
 * ==========================================================================*/

/**
 * 从旧文本到新文本，**增删各是多少**。
 *
 * ## 为什么需要算删除
 *
 * 输入法的按键有两类：产生字符的（字母、候选词、空格）和**不产生字符**的
 * （退格、`deleteSurroundingText`）。前者表现为文本变长，后者只表现为变短。
 * 早期实现只看「新增了多少」，于是键盘上的退格完全没反应 ——
 * 用户报的「键盘的 delete 用不了」就是这个。
 *
 * ## 为什么能只用长度差判断删除次数
 *
 * 输入法改写 EditText 时，光标始终在**末尾**（我们的 EditText 不可见、
 * 光标也没有被用户移动），所以用户按一次退格 = 末尾少一个码点。
 * 这里返回「少了几个码点」，调用方按这个次数调 `deleteBefore`。
 *
 * 用码点而不是 char 计数：emoji 占两个 char，删一次是少一个**码点**。
 */
internal fun computeImeDelta(before: String, after: String): ImeDelta {
    /* 公共前缀。 */
    var head = 0
    val shortest = minOf(before.length, after.length)
    while (head < shortest && before[head] == after[head]) head++
    /* 公共后缀，不能越过前缀已经拿掉的部分。 */
    var tail = 0
    while (tail < (shortest - head) &&
        before[before.length - 1 - tail] == after[after.length - 1 - tail]
    ) tail++

    val removedText = before.substring(head, before.length - tail)
    val addedText = after.substring(head, after.length - tail)
    val removed = removedText.codePointCount(0, removedText.length)
    return ImeDelta(removed = removed, added = addedText)
}

/** [computeImeDelta] 的结果。 */
internal data class ImeDelta(val removed: Int, val added: String)
