package com.hyperboom.service

import android.graphics.Rect

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.IBinder
import android.os.PowerManager
import com.hyperboom.HyperBoomApp
import com.hyperboom.MainActivity
import com.hyperboom.R
import com.hyperboom.capture.CaptureCompletionGate
import com.hyperboom.capture.CaptureCoordinator
import com.hyperboom.capture.CaptureOutcome
import com.hyperboom.capture.CaptureResult
import com.hyperboom.core.BoomLog
import com.hyperboom.core.DebugTrace
import com.hyperboom.core.Prefs
import com.hyperboom.core.RootShell
import com.hyperboom.core.SystemUiPressGate
import com.hyperboom.core.SystemUiWindowGuard
import com.hyperboom.core.SystemUiWindowPolicy
import com.hyperboom.touch.BoomeState
import com.hyperboom.touch.TouchDevice
import com.hyperboom.touch.TouchMonitor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 常驻前台服务：持有浮层宿主，并可选地跑 root 触摸监听。
 *
 * ## 双触发链路
 * 1. **LSP 模块（首选）**：见 [BoomRelayReceiver]，精确字符位置，不用 root；
 * 2. **root 触摸监听（回退）**：本类里的 [TouchMonitor]。
 *
 * ## 省电
 * - 零轮询：空闲时只有一个 `cat` 阻塞在 `read()`；
 * - 灭屏即停监听；
 * - 通知 IMPORTANCE_LOW，不响不亮屏；
 * - 关掉 root 回退后，本服务只剩浮层宿主，耗电接近零。
 */
class BoomRunService : Service(), TouchMonitor.Listener {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var prefs: Prefs? = null
    private var monitor: TouchMonitor? = null


    /** 本次手势是否已由两段式接管处理过，避免原长按逻辑重复触发。 */
    @Volatile
    private var takenOverThisGesture = false
    private var device: TouchDevice.Info? = null
    private var overlay: BoomOverlayController? = null

    /** 悬浮球：拖到哪里就从哪里炸（绕开长按判定的不确定性）。 */
    private var ball: FloatingBallController? = null

    private var captureJob: Job? = null
    private var captureTimeoutJob: Job? = null
    private var rootPrefetchJob: Job? = null
    private val captureCompletion = CaptureCompletionGate()
    private var lastDownX = 0f
    private var lastDownY = 0f

    /** 长按后拖动到的最后一个位置（没有拖动时等于按下点）。 */
    private var lastDragX = 0f
    private var lastDragY = 0f
    private var longPressActive = false
    @Volatile private var portalGestureStartedAt = 0L
    private val portalRecovery = com.hyperboom.capture.PortalRecoveryPolicy()

    @Volatile
    private var pausedForScreenOff = false

    private var screenReceiver: BroadcastReceiver? = null

    private val systemUiPressGate = SystemUiPressGate()
    private var systemUiDownProbeJob: Job? = null
    private var systemUiLongPressJob: Job? = null
    private val holdControlGesture = com.hyperboom.capture.HoldControlGestureGate()
    private var downGeneration = -1L

    /**
     * 按下那一刻的前台包名。
     *
     * ## 为什么要记下来
     *
     * 黑名单必须挡住**长按本身**（连球都不出），而长按判定发生在按下后
     * ~2.5 秒。那时再调 `ForegroundApp.current()` 已经是过期缓存，
     * 强制刷新又要跑一次 `dumpsys activity`（100~300ms）—— 串行挡在画球前面，
     * 用户感知就是"长按变迟钝"。
     *
     * 而 DOWN 那条链路本来就要读一次前台包名（给预取用），
     * 顺手记在这里，长按判定零 IPC 直接取用。
     */
    @Volatile private var downForegroundPkg: String? = null

    override fun onPointerCountChanged(count: Int) {
        holdControlGesture.onPointerCount(count)
        // Voice lock is retained after the primary finger releases. No host touch
        // injection/cancellation and no capture is triggered by contact-count events.
    }

    /** Before feedback, probe actual original-touch control semantics once. Unknown
     * nodes are not a package-wide ban and never manufacture an OCR-safe outcome. */
    private suspend fun voiceControlPermits(x: Float,y: Float,stage: String,generation: Long,
        sourcePackage: String? = null): Boolean {
        val pkg = sourcePackage ?: contentOrigin?.takeIf { it.generation == generation }?.window?.packageName
            ?: withContext(Dispatchers.IO) { com.hyperboom.core.ForegroundApp.current() }
        if (!com.hyperboom.capture.root.HoldControlPolicy.supports(pkg) || prefs?.rootFallbackEnabled != true) return true
        if (generation != systemUiPressGate.generation() || systemUiPressGate.isRejected || pausedForScreenOff) return false
        if (holdControlGesture.suppressesSource(pkg)) return false
        if (!holdControlGesture.owns(generation) && !holdControlGesture.begin(generation)) return false
        val origin = contentOrigin?.takeIf { it.generation == generation && it.window.packageName == pkg }
        val outcome = withContext(Dispatchers.IO) {
            val started=android.os.SystemClock.elapsedRealtime()
            val checked=com.hyperboom.capture.root.RootNodeClient.inspectHoldControl(this@BoomRunService,x,y,pkg!!,
                origin?.window,origin?.windowId ?: -1)
            com.hyperboom.capture.VoiceGuardDiagnostics.record(this@BoomRunService,generation,stage,checked.reason,
                checked.controlChecked,android.os.SystemClock.elapsedRealtime()-started,checked.controlDiagnostics)
            checked
        }
        if (generation != systemUiPressGate.generation() || systemUiPressGate.isRejected || pausedForScreenOff) return false
        if (com.hyperboom.capture.PortalRoutingPolicy.intentionalExclusion(outcome.reason)) {
            rejectSystemUiGesture(outcome.reason!!,stage,generation,pkg)
            return false
        }
        if (!outcome.controlChecked) BoomLog.d("VoiceControl","$stage: metadata unavailable reason=${outcome.reason}; no guessed exclusion")
        return true
    }

    /** Exclusion is intentional: no vibration, failure card, hidden sphere, or OCR retry. */
    private fun rejectSystemUiGesture(
        reason: String,
        stage: String,
        generation: Long = systemUiPressGate.generation(),
        sourcePackage: String? = null,
    ) {
        if (reason == com.hyperboom.capture.root.RootNodeClient.REASON_HOLD_CONTROL) {
            val source = sourcePackage ?: contentOrigin?.takeIf { it.generation == generation }?.window?.packageName
                ?: com.hyperboom.core.ForegroundApp.current()
            holdControlGesture.suppress(generation,source)
        }
        if (!systemUiPressGate.reject(generation)) return
        BoomLog.i("SystemUiGuard", "$stage: $reason; gesture=$generation suppressed")
        cancelActiveCapture("$stage:$reason")
        longPressActive = false
        takenOverThisGesture = false
        prefetched = null
        WeChatPortalRelay.clear()
        com.hyperboom.core.OrbBackdropPrefetch.cancelPending()
        overlay?.endHaloHold()
        overlay?.dismissImmediate()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                BoomLog.i("Service", "stop requested")
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_REFRESH -> {
                startInForeground()
                applySettingsToMonitor()
                return START_STICKY
            }
            /*
             * 自检入口：把浮层和搜索页直接拉起来。
             * 用法：am start-foreground-service -a com.hyperboom.TEST_SEARCH
             */
            /*
             * OCR 自检入口（命令行可触发，不依赖手动长按）。
             *
             * 用法：
             *   am start-foreground-service -a com.hyperboom.TEST_OCR \
             *       -n com.hyperboom/.service.BoomRunService \
             *       --ei x 600 --ei y 1200
             *
             * 直接从 x/y 截一块图跑 OCR，把结果写进日志并弹一张面板。
             * 用来在终端层面验证 PP-OCRv6 small 链路是否通 ——
             * 不需要真的用手指长按。
             */
            ACTION_TEST_OCR -> {
                startInForeground()
                val tx = intent.getIntExtra("x", 640).toFloat()
                val ty = intent.getIntExtra("y", 1400).toFloat()
                BoomLog.i("Service", "TEST_OCR at ${tx.toInt()},${ty.toInt()}")
                /*
                 * 走**完整链路**：root 节点树 → 安全区域 → OCR。
                 *
                 * 不要直接调 OcrCapture —— 那样拿不到服务端算好的
                 * ocrRegion，会退回固定比例裁剪，认出一堆无关文字。
                 * 自检的目的就是验证真实链路，不能抄近路。
                 */
                scope.launch {
                    val fg = com.hyperboom.core.ForegroundApp.current(force = true)
                    val outcome = withContext(Dispatchers.IO) {
                        com.hyperboom.capture.root.RootNodeClient.captureEx(
                            this@BoomRunService, tx, ty, fg,
                            com.hyperboom.core.AppBlacklist(this@BoomRunService).blocked(),
                        )
                    }
                    var r = outcome.result
                    BoomLog.i(
                        "Service",
                        "TEST_OCR root reason=${outcome.reason} region=${outcome.ocrRegion}",
                    )
                    if (outcome.canOcr && com.hyperboom.capture.PortalRoutingPolicy.permitsOcr(fg, outcome.imageContent)) {
                        r = com.hyperboom.capture.ocr.OcrCapture.capture(
                            this@BoomRunService, tx, ty, fg,
                            outcome.passwordRects, outcome.ocrRegion, outcome.imageContent,
                        )
                    }
                    if (r == null) {
                        BoomLog.w("Service", "TEST_OCR no text")
                    } else {
                        BoomLog.i("Service", "TEST_OCR hit ${r.describe()}")
                        runCatching { ensureOverlay()?.showText(r) }
                    }
                }
                return START_STICKY
            }
            ACTION_TEST_SEARCH -> {
                startInForeground()
                runCatching {
                    ensureOverlay()?.debugShowSearch(
                        CaptureResult(
                            text = "HyperBoom 搜索面板输入法自检：点搜索栏应该能弹出键盘",
                            anchorOffset = 0,
                            source = CaptureResult.Source.LSP_TEXT,
                            packageName = null,
                            x = 640f,
                            y = 1200f,
                            elapsedMs = 0,
                        ),
                        "HyperBoom 输入法自检",
                        "https://www.bing.com/search?q=HyperBoom",
                    )
                }.onFailure { BoomLog.w("Service", "debug search failed", it) }
                return START_STICKY
            }
            else -> startInForeground()
        }
        return START_STICKY
    }

    /** 当前生效的 daemon listener（连接成功后指向它，见 [applyDaemonRotation]）。 */
    @Volatile private var daemonListener: com.hyperboom.touch.TouchDaemonClient.Listener? = null

    /**
     * daemon 最近一次映射坐标用的旋转；-1 表示未知（旧 daemon 没带这个字段）。
     *
     * 只用于调试轨迹，不参与坐标计算 —— 坐标已经由 daemon 映射好了。
     */
    @Volatile private var daemonRotation = -1

    /** 上一次已写进调试轨迹的旋转值，避免每帧重复一条。 */
    @Volatile private var tracedRotation = -100

    /**
     * 记录 daemon 上报的映射旋转。
     *
     * 横屏乱飞的根因之一就是两侧旋转不一致（daemon 按 90° 换轴、
     * 应用按另一次读数裁剪）。这里**不新增常驻日志**：
     * 只在用户自己开着的调试模式里留一条轨迹，
     * 关闭状态下 `DebugTrace.event` 立即返回，零成本。
     */
    private fun applyDaemonRotation() {
        val reported = com.hyperboom.touch.TouchDaemonClient.sourceRotation()
        if (reported < 0 || reported > 3) return
        daemonRotation = reported
        if (tracedRotation == reported) return
        tracedRotation = reported
        com.hyperboom.core.DebugTrace.event("ROTATE", "daemon=$reported local=${currentRotation()}")
    }

    /**
     * 冷启动兜底。
     *
     * ## 这是"重开软件后要开关一次悬浮球才能用"的第二个根因
     *
     * 旧链路里，`startMonitoring()` 只在两处被调用：
     * - `startInForeground()` 末尾；
     * - `onScreenOn()`。
     *
     * 而 `startInForeground()` 的 `startMonitoring()` 前面有一句
     * `if (monitor?.let { BoomeState.monitorRunning } == true) return`
     * —— 这句在**服务进程被杀后重启**的场景是致命的：
     * `BoomeState` 是进程内单例，进程重启后 `monitorRunning` 已经回到 false，
     * 但 `BoomeState.touchDevice` 之类状态、以及用户看到的球，
     * 都还停留在"上次已经开好"的印象里。
     *
     * 更糟的是：进程被杀时 `TouchMonitor` 里的 `su -c cat /dev/input/eventN`
     * 子进程**跟着被回收**，但 `BoomeState.monitorRunning` 在部分时机
     * 会被 `readLoop` 的 finally 写成 false 之外，还可能因为
     * `running` 标志与真实进程不一致而卡住 —— 表现为
     * 「状态页显示运行中，但长按完全没反应」。
     *
     * 修法：**服务每次真正进入前台都做一次实况校验**，
     * 只要监听进程不在就重建，不依赖任何内存标志。
     */
    override fun onCreate() {
        super.onCreate()
        runningInstance = this
        prefs = HyperBoomApp.prefs(this)
        createChannel()
        registerScreenReceiver()
        registerForegroundWatcher()
        BoomLog.i("Service", "created")

        /*
         * 预热 TouchCanceller 的 transaction code。
         *
         * ## 为什么必须在启动时做
         *
         * 解析要拿 dexdump 处理 framework.jar，输出 1151 万行。
         * 如果留到第一次长按才解析，那次手势就会额外多等 1 秒多 ——
         * 用户的原话是"第一次触发的时候很卡，识别球会卡一会大概 1 到 2 秒"。
         *
         * 日志里的证据：
         * ```
         * 08:34:26.456  Capture hit ... 32ms        ← 取词 32ms 就完了
         * 08:34:27.451  TouchCancel: parsed=false   ← 这里又耗了 995ms
         * ```
         *
         * 现在：解析结果落盘缓存 + 服务启动即预热，
         * 用户手势路径上只剩一次 `service call`（几十毫秒）。
         *
         * 放独立线程，绝不阻塞 onCreate。
         */
        Thread({
            runCatching { com.hyperboom.core.TouchCanceller.prewarm(this) }
                .onFailure { BoomLog.d("Service", "touch cancel prewarm failed: " + it.javaClass.simpleName) }

            /*
             * 预热 root 取词会话。
             *
             * ## 为什么必须提前建
             *
             * 用户反馈：「切后台再回来，第一次识别必定很卡，识别球卡 1~2 秒」。
             *
             * 建会话（su + app_process + UiAutomation 连接）实测 1.1 秒：
             * ```
             * 08:32:33.456  down
             * 08:32:34.672  root node ready pid=11179    ← 1.22 秒
             * ```
             * 而会话热着的时候只要 30ms：
             * ```
             * 06:46:33.040  root node ready
             * 06:46:33.072  root hit ... 31ms
             * ```
             *
             * 服务启动即建好，用户第一次长按就不必再等。
             *
             * 只调 start()，不调 captureEx() —— 后者会抢会话锁，
             * 之前那样做反而把取词搞坏过（见 RootNodeClient.prewarm 注释）。
             */
            runCatching {
                if (com.hyperboom.core.RootShell.isAvailable()) {
                    val ok = com.hyperboom.capture.root.RootNodeClient.prewarm(this)
                    BoomLog.i("Service", "root session prewarm ok=" + ok)
                }
            }.onFailure { BoomLog.d("Service", "root prewarm failed: " + it.javaClass.simpleName) }

            /*
             * 预热 OCR 引擎。
             *
             * ## 为什么 `prepare()` 不够
             *
             * 取词链路里原本只调 `MlKitTextOcr.prepare(context)`，它只是
             * `TextRecognition.getClient(...)` —— 构造一个 java 对象而已。
             * 真正的模型加载发生在**第一次 `process()`** 里，几百毫秒。
             *
             * 于是"开机后第一次长按"永远比后面慢一截，而这一次恰好是
             * 用户感知最明显的一次（后面再取都在几百毫秒内）。
             *
             * `warmUp()` 用一张 640×160 的**合成图**跑完整推理，
             * 把模型和 native 库都拉起来。图是画出来的，
             * 不碰任何屏幕内容，也不经过截图链路。
             *
             * 放在 root 会话预热之后：root 那条更慢（~1.2 秒），
             * 先让它起跑，OCR 在这条线程里接着做，两者不互相等。
             */
            runCatching {
                com.hyperboom.capture.ocr.MlKitTextOcr.warmUp(this)
            }.onFailure { BoomLog.d("Service", "ocr warmUp failed: " + it.javaClass.simpleName) }
        }, "hb-touchcancel-warm").apply {
            isDaemon = true
            start()
        }
    }

    /**
     * 当前触摸监听是否**真的**在跑（进程 + 标志双校验）。
     *
     * 只信内存标志是错的：进程被杀、`su` 子进程被回收、
     * 或者 `readLoop` 因异常退出后标志可能残留为 true。
     */
    private fun isMonitorReallyRunning(): Boolean {
        val mon = monitor ?: return false
        if (!BoomeState.monitorRunning) return false
        return mon.isAlive()
    }

    private fun startInForeground() {
        runCatching { startForeground(NOTIFICATION_ID, buildNotification()) }
            .onFailure { BoomLog.e("Service", "startForeground failed", it) }

        /*
         * 悬浮球统一在这里同步。
         *
         * 这是"球一直不显示"的第二个坑：旧代码只在 startMonitoring() 里调 updateBall()，
         * 而 startInForeground() 末尾有一句
         *     if (monitor 已在运行) return      // ← 直接返回，不会再进 startMonitoring
         * 服务常驻时每次 ACTION_REFRESH 都走这条路，
         * 于是改设置、重启服务都不会重新创建/移除球。
         * 放在这里可以保证：只要服务在前台，球的状态就一定是最新的。
         */
        updateBall()

        // 冷启动：先补显示排队的那次炸开，再谈监听。
        val pending = takePendingBoom()
        if (pending != null) {
            BoomLog.i("Service", "delivering pending boom len=${pending.text.length}")
            scope.launch {
                delay(260) // 等 window token 就绪
                deliverBoom(pending)
            }
        }

        if (isMonitorReallyRunning()) {
            BoomLog.d("Service", "monitor alive, skip restart")
            return
        }
        /*
         * 标志说在跑、实际已经死了：必须先彻底停一遍再重建，
         * 否则旧 TouchMonitor 的 readThread 还在等一个已经结束的流，
         * 新的一起又拿不到 fd，两边互相干扰，长按就一直没反应。
         */
        if (monitor != null) {
            BoomLog.w("Service", "monitor stale (flag=${BoomeState.monitorRunning}), restart")
            stopMonitoring("stale on foreground start")
        }
        startMonitoring()

        /*
         * ==================== 已放弃：预热 root 会话 ====================
         *
         * 试过在服务启动时就调一次 captureEx 来"预热"会话，
         * 实测**直接把取词搞坏了**：
         *
         * ```
         * 08:25:00.070  root session warmed in 389ms
         * 08:25:50.009  root session warmed in 8011ms   ← 一次 8 秒
         * ```
         *
         * 原因：`captureEx` 内部对会话是加锁串行的，预调用会占住那把锁；
         * 而它传的坐标 (-1,-1)、包名 null 也会走完整的窗口遍历路径，
         * 在应用尚未完全起来时反复失败并进入退避。
         *
         * 结果：真正的长按反而拿不到锁 / 撞上退避，表现为"直接不识别"。
         *
         * 所以这里保持不预热 —— 首次慢一点（1~2 秒）也比不能用好。
         * 真正该做的是让会话**别频繁重建**，见 RootNodeMain 里的父进程宽限期。
         */
    }

    /** 统一的投递入口：LSP 与 root 两条链路都走这里。 */
    private fun deliverBoom(result: CaptureResult) {
        scope.launch {
            // 黑名单：默认全部启用，只排除用户明确不要的应用。
            if (!com.hyperboom.core.AppBlacklist.shouldHandle(this@BoomRunService, result.packageName)) {
                BoomLog.i("Service", "skip blocked pkg=${result.packageName}")
                return@launch
            }
            // Root-free LSP still uses its real source package blacklist above. With the
            // physical root monitor enabled, also reject overlays above that source app.
            val exclusion = if (prefs?.rootFallbackEnabled == true) {
                SystemUiWindowGuard.exclusionReason(forceFresh = true)
            } else null
            if (exclusion != null) {
                rejectSystemUiGesture(exclusion, "relay")
                return@launch
            }
            if (holdControlGesture.suppressesSource(result.packageName)) return@launch
            if (com.hyperboom.capture.root.HoldControlPolicy.supports(result.packageName) &&
                !voiceControlPermits(result.x,result.y,"relay_voice",systemUiPressGate.generation(),result.packageName)) return@launch
            val ctl = ensureOverlay()
            if (ctl == null) {
                BoomLog.e("Service", "deliverBoom: no overlay (悬浮窗权限?)")
                return@launch
            }
            BoomeState.lastTriggerText = result.text
            BoomeState.lastTriggerSource = result.source.name
            BoomeState.lastTriggerPackage = result.packageName
            BoomeState.lastTriggerX = result.x
            BoomeState.lastTriggerY = result.y
            ctl.showText(result)
            BoomLog.i("Service", "overlay shown: ${result.describe()}")
        }
    }

    private fun startMonitoring() {
        val p = prefs ?: return
        /*
         * 悬浮球必须在**所有提前 return 之前**创建。
         *
         * ## 为什么之前完全看不到球
         * 旧代码把 updateBall() 放在函数末尾，而它前面有四条 return：
         * masterEnabled=false / 灭屏暂停 / **rootFallbackEnabled=false** / root 不可用。
         * 用户跑的是 LSP 模式（root 监听关闭），第 3 条就 return 了，
         * 于是 updateBall() 从未执行 —— 球自然一个都不出现。
         *
         * 悬浮球只依赖悬浮窗权限，和 root / LSP / 触摸监听都无关，
         * 所以放最前面，任何模式下都该显示。
         */
        updateBall()

        if (!p.masterEnabled) {
            BoomLog.i("Service", "master off, staying idle (no touch listener)")
            updateNotification()
            return
        }
        if (pausedForScreenOff && p.pauseOnScreenOff) {
            BoomLog.d("Service", "screen off, listener intentionally paused")
            updateNotification()
            return
        }
        if (!p.rootFallbackEnabled) {
            // LSP 模式下不需要 root 监听：省电且不与宿主抢事件。
            BoomLog.i("Service", "root fallback disabled, LSP-only mode")
            updateNotification()
            return
        }
        if (!RootShell.isAvailable()) {
            BoomLog.e("Service", "root unavailable")
            updateNotification()
            return
        }

        /*
         * ==================== 优先用 root daemon 的触摸源 ====================
         *
         * ## 为什么必须先试 daemon
         *
         * 触摸监听有两个可能来源：
         *
         * 1. **root daemon**（`TouchDaemon`，ppid=1，开机就在，不依赖应用）；
         * 2. **应用自己**（下面的 `TouchMonitor`，`su cat /dev/input/eventN`）。
         *
         * 两者同时存在会**读同一个设备**，同一次长按被判两遍 ——
         * 实测：daemon 的 cat 和应用自己的 cat 各持一个 event5 fd，
         * 用户看到的就是"面板弹两次"或"刚关掉又自己弹出来"。
         *
         * 所以只要能连上 daemon，就**不再**自己监听。
         *
         * ## 为什么 daemon 更优
         *
         * - daemon 常驻、被 init 收养，应用被杀还在，长按能把它叫醒；
         * - 应用侧监听是子进程，应用一死就没了，无后台时完全失效。
         *
         * 连不上（daemon 没起来 / 被系统清了）就退回应用自己监听，
         * 保证功能不会因为 daemon 缺席而完全不可用。
         */
        daemonListener = object : com.hyperboom.touch.TouchDaemonClient.Listener {
            /*
             * ## 两个回调都必须切回主线程
             *
             * daemon 的回调发生在 **socket 读线程**上。而
             * `onLongPress` 会走到 `ensureOverlay()` 构造
             * `BoomOverlayController`，它注册 `LifecycleRegistry` /
             * `SavedStateRegistry` —— 两者都强制要求主线程。
             *
             * 不切线程的实测后果（真机日志原样）：
             *   IllegalStateException: Method addObserver
             *   must be called on the main thread
             * 面板永远创建不出来，用户看到"长按没反应"，
             * 但取词其实成功了 —— 这个症状非常有误导性。
             *
             * 走本地 `TouchMonitor` 时不存在这问题，因为它的回调
             * 本来就是主线程 Handler 发出的；换成 daemon 之后
             * 线程模型变了，这一层必须补上。
             */
            private val main = android.os.Handler(android.os.Looper.getMainLooper())

            /*
             * 按下：长按成立**之前**的信号。
             *
             * ## 为什么 daemon 路径必须要它
             *
             * 应用在 onPressDown 里做三件"必须提前"的事：
             *
             * 1. **液态玻璃折射源截图** —— 浮层带 FLAG_SECURE，
             *    可见之后截到的就是黑的，而浮层是长按成立那一刻同步画出来的；
             * 2. 键盘状态预热（决定要不要在键盘上画球）；
             * 3. root 节点树预取。
             *
             * 走本地 TouchMonitor 时这三件一直在做；走 daemon 时
             * 因为协议里没有"按下"这条消息，它们**从来不会执行** ——
             * 表现就是球一直是旧的 Canvas 玻璃观感，从不折射。
             */
            override fun onPointerCountChanged(count: Int) {
                main.post { this@BoomRunService.onPointerCountChanged(count) }
            }
            override fun onPressDown(x: Float, y: Float) {
                applyDaemonRotation()
                main.post { this@BoomRunService.onPressDown(x, y) }
            }

            override fun onLongPress(x: Float, y: Float) {
                applyDaemonRotation()
                main.post { this@BoomRunService.onLongPress(x, y) }
            }

            /*
             * 抬手必须转发给 onLongPressUp。
             *
             * 用户默认开启「按下后拖动、松手才取词」（expand_on_drag），
             * 真正的取词动作发生在抬手那一刻。daemon 若不发抬手，
             * 应用就永远停在"光晕转完、什么都不出"。
             */
            override fun onRelease(x: Float, y: Float) {
                applyDaemonRotation()
                main.post { this@BoomRunService.onLongPressUp(x, y, x, y) }
            }

            /*
             * 拖动：把识别球跟着手指挪。
             *
             * daemon 已按约 60fps 节流，这里直接转发即可。
             * 必须走 `onLongPressDrag` 而不是自己动窗口 ——
             * 那里还会更新 `lastDragX/Y`，松手时取词用的正是这个坐标。
             */
            override fun onMove(x: Float, y: Float) {
                applyDaemonRotation()
                main.post { this@BoomRunService.onLongPressDrag(x, y) }
            }
        }

        /*
         * ==================== daemon 不在就拉起来 ====================
         *
         * ## 为什么需要这一步
         *
         * `TouchDaemon` 是 root 侧常驻进程，理论上开机就该在。
         * 但实测它会被这些情况干掉：
         *
         * - **安装/升级 APK** —— 系统会终止相关进程，装完 daemon 就没了；
         * - 系统内存压力下被 LMKD 回收；
         * - root 管理器重启、su 会话异常。
         *
         * 而它一旦不在，长按就完全没反应，用户以为功能坏了。
         *
         * ## 为什么不只靠开机自启
         *
         * 开机自启（`TouchDaemonLauncher`，挂在 system_server）只覆盖"重启手机"，
         * 覆盖不了上面这些日常场景。应用每次启动/刷新时顺手检查一次，
         * 成本极低（一次 `ps` 查进程名），却能自愈绝大多数情况。
         *
         * ## 顺序：先连，连不上再拉起，再连一次
         *
         * daemon 正常在跑时走第一条路，**完全不执行任何 su 命令**，
         * 不增加任何开销。只有真的不在才拉起。
         */
        if (com.hyperboom.touch.TouchDaemonClient.connect(this, daemonListener!!)) {
            BoomLog.i("Service", "touch from root daemon (local listener skipped)")
            BoomeState.monitorRunning = true
            BoomeState.touchDevice = "daemon"
            updateNotification()
            return
        }

        /*
         * 连不上：说明 daemon 不在。**在后台线程**拉起并重连。
         *
         * ## 为什么必须切到后台线程
         *
         * `startMonitoring()` 是从 `startInForeground()` 同步调用的，
         * 可能在主线程上执行。而拉起 daemon 要做两件慢事：
         *
         * 1. `su -c ...` —— 起 su 进程并等它退出，几十到几百毫秒；
         * 2. 等 daemon 建好 socket —— 再几百毫秒。
         *
         * 在主线程做这些会直接卡住界面（甚至 ANR）。
         * 所以这里只投递一个后台任务，当前线程立刻继续往下走
         * （退回应用自己的 TouchMonitor，功能不中断）。
         *
         * 后台任务连上之后，再把触摸源切回 daemon。
         */
        BoomLog.i("Service", "touch daemon absent, launching in background")
        Thread({
            runCatching {
                val launched = com.hyperboom.hook.keepalive.TouchDaemonLauncher.launch()
                BoomLog.i("Service", "daemon launch requested: $launched")
                if (!launched) return@runCatching

                /* 等 daemon 建好 socket（实测 200~350ms，留足余量）。 */
                Thread.sleep(600)
                if (com.hyperboom.touch.TouchDaemonClient.connect(this, daemonListener!!)) {
                    BoomLog.i("Service", "touch from root daemon (after relaunch)")
                    BoomeState.monitorRunning = true
                    BoomeState.touchDevice = "daemon"
                    /*
                     * 切到 daemon 之后要停掉本地监听，否则两个源同时喂事件，
                     * 一次长按会被处理两遍（面板弹两次）。
                     */
                    runCatching { monitor?.stop() }
                    runCatching { updateNotification() }
                }
            }
        }, "hb-daemon-relaunch").apply { isDaemon = true }.start()

        val info = device ?: TouchDevice.detect()
        if (info == null) {
            BoomLog.e("Service", "no touch device found")
            updateNotification()
            return
        }
        device = info

        /*
         * ==================== 屏幕尺寸必须用**物理全屏** ====================
         *
         * ## 为什么不能用 resources.displayMetrics
         *
         * `displayMetrics` 返回的是**本应用窗口**的可用区域，不是物理屏幕。
         * 一旦微信跑在小窗 / 分屏里，或者系统把微信的 window metrics
         * 报成别的尺寸，这个值就完全变了。
         *
         * 实测故障：日志里出现 `Touch: down @ 2743,800` —— x 冲到 2743，
         * 而物理屏宽只有 1280。因为 scale 算成了 `2772 / 127999`，
         * 相当于把宽度当成了 2772（竖屏高度），x 被放大了 2.16 倍。
         *
         * 后果不止是坐标错：`WeChatPortal: position mismatch (417,1215) > 120`
         * 全是这个原因 —— 传送门给的坐标是对的，我们的坐标被放大后对不上，
         * 于是每次都被拒收，看起来就是"传送门这条路用不了了"。
         *
         * ## 正确来源：WindowManager 的 physical size
         *
         * evdev 上报的是**硬件坐标系**，与物理屏幕一一对应，
         * 与当前哪个应用在前台、窗口多大完全无关。
         * 所以缩放必须按物理全屏算。
         *
         * 两个来源兜底：
         * 1. `WindowManager.getCurrentWindowMetrics().bounds` —— 窗口级，
         *    在 Service 里通常就是全屏（我们没有自己的 Activity）；
         * 2. `Display.getRealMetrics()`（已废弃但兼容好）。
         */
        val (screenW, screenH) = physicalScreenSize()
        val mon = TouchMonitor(this)
        mon.screenWidth = screenW
        mon.screenHeight = screenH
        mon.absXMax = info.absXMax
        mon.absYMax = info.absYMax
        /*
         * 旋转必须**每次映射现读**。
         *
         * evdev 的坐标轴是硬件固定方向（x 恒 0..127999 对应物理宽），
         * 屏幕坐标系却会跟着转屏变（横屏时逻辑宽高互换）。
         * 这里缓存住就会在用户转屏后一直用旧方向，
         * 表现为横屏长按炸在完全错误的位置（差一次 90°）。
         *
         * 用 provider 而不是字段：`getRotation()` 是一次廉价 getter，
         * 每次按下/移动读一次没有性能问题，但能保证永远是最新值。
         */
        mon.rotationProvider = { currentRotation() }
        BoomLog.i(
            "Service",
            "touch scale base: screen=${screenW}x$screenH abs=${info.absXMax}x${info.absYMax}",
        )
        // 时长与容差都用 provider 现读：改设置立刻生效，不依赖 refresh IPC。
        mon.longPressProvider = { prefs?.longPressMs ?: 2500 }
        mon.slopProvider = { prefs?.slopPx ?: 24 }
        // 只在浮层可见时屏蔽判定；并加时间看门狗，避免标志卡死导致永久不触发。
        /*
         * ## 这里原本有一个很隐蔽的"刚关掉面板再长按没反应"
         *
         * 旧判据是 `overlayVisible && (now - lastTriggerAt < 20s)`。
         * 表面看没问题，但 `lastTriggerAt` 在**取消选中**时也会被刷新
         * （BoomOverlayController 里为了防误杀故意这么做）。
         * 于是流程变成：长按 → 面板 → 按返回取消选中 → 面板还开着
         * → 此时 overlayVisible 仍为 true 且 lastTriggerAt 刚刷新
         * → 手指再长按被判定为"浮层遮挡中"直接丢弃。
         * 用户体感就是"偶尔长按没反应，多点几次才行"。
         *
         * 现在只看**窗口是否真的可见**，不再叠加时间窗：
         * 窗口一旦隐藏，overlayVisible 会被控制器显式置 false，
         * 那才是唯一可靠的判据。时间窗只作为"标志卡死"的兜底，
         * 且放宽到 8 秒。
         */
        mon.blocked = {
            BoomeState.overlayVisible &&
                System.currentTimeMillis() - BoomeState.lastTriggerAt < 8_000L
        }

        if (!mon.start(info.path)) {
            BoomLog.e("Service", "monitor start failed")
            updateNotification()
            return
        }
        monitor = mon
        BoomeState.monitorRunning = true
        BoomeState.touchDevice = info.path
        BoomLog.i("Service", "monitoring ${info.describe()}")
        updateNotification()
    }

    /**
     * 物理屏幕尺寸（未旋转，与 evdev 硬件坐标系一一对应）。
     *
     * 具体实现见 [com.hyperboom.core.ScreenMetrics] —— 抽出去是为了
     * 让主进程、root 服务端、OCR 三处用**同一个值**。
     *
     * 之前三处各读各的（`resources.displayMetrics` / WindowMetrics），
     * 值不一致导致：
     * - 触摸坐标被放大 2.16 倍（`Touch: down @ 2743,800`）；
     * - WMS 裁剪框永远算不出来（`wms: no safe region`）。
     */
    private fun physicalScreenSize(): Pair<Int, Int> =
        com.hyperboom.core.ScreenMetrics.physicalSize(this)

    /**
     * 当前屏幕旋转（Surface.ROTATION_0/90/180/270 → 0/1/2/3）。
     *
     * 读失败一律返回 0（竖屏）。
     *
     * ## 为什么不缓存
     *
     * 转屏是重力感应自动触发的，用户什么都不用做。一旦缓存，
     * 就只能靠回调去失效，而 Service 侧收转屏广播可能延迟甚至丢失 ——
     * 漏一次，横屏长按就会一直炸错位置直到重启服务。
     * 现读一次 getRotation() 是常数开销，不值得为它引入失效逻辑。
     */
    private fun currentRotation(): Int = runCatching {
        val dm = getSystemService(android.hardware.display.DisplayManager::class.java)
        dm?.getDisplay(android.view.Display.DEFAULT_DISPLAY)?.rotation ?: 0
    }.getOrDefault(0)

    private fun applySettingsToMonitor() {
        val p = prefs ?: return
        // provider 已改为现读 Prefs，这里只需记录一次，便于诊断。
        BoomLog.d("Service", "settings now ${p.longPressMs}ms slop=${p.slopPx}px")
        if (!p.masterEnabled) {
            stopMonitoring("master off")
            overlay?.dismissImmediate()
        } else if (monitor == null) {
            startMonitoring()
        }
        updateNotification()
    }

    /**
     * 无障碍连接丢失时的自愈入口。
     *
     * 只在"确实断了"这一事件上触发一次 root 重新锁定，
     * 不做周期检查（省电要求）。
     */
    private fun stopMonitoring(reason: String) {
        monitor?.stop()
        monitor = null
        BoomeState.monitorRunning = false
        BoomLog.i("Service", "monitor stopped: $reason")
    }

    // ------------------------------------------------------------ 灭屏检测

    private fun registerScreenReceiver() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> onScreenOff()
                    Intent.ACTION_SCREEN_ON -> onScreenOn()
                }
            }
        }
        /*
         * ## 这里**只注册系统广播**
         *
         * targetSdk 34+ 要求为自定义 action 的动态注册显式声明
         * RECEIVER_EXPORTED / RECEIVER_NOT_EXPORTED，否则
         * registerReceiver 直接抛 SecurityException。
         *
         * 旧实现把搜索关闭的自定义 action 塞进这个 filter，
         * 结果整个注册都失败（异常被 runCatching 吞掉）：
         * - 灭屏/亮屏回调没了；
         * - "点 X 回到选词窗"的广播也永远收不到 ——
         *   这正是用户说的"点 X 就直接全退了，回不到上一层"。
         *
         * 现在：系统 action 只留 SCREEN_OFF / SCREEN_ON（属于受保护广播，
         * 无需导出标记）；搜索窗关闭改为**同进程直连**
         * （见 [onSearchWindowClosed]），不再依赖广播。
         */
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        runCatching { registerReceiver(receiver, filter) }
            .onSuccess { screenReceiver = receiver }
            .onFailure { BoomLog.w("Service", "screen receiver register failed", it) }

        val pm = getSystemService(PowerManager::class.java)
        if (pm?.isInteractive == false) pausedForScreenOff = true

        /*
         * 复制结果回报：由 [ClipboardActivity] 写入后同进程直连回来，
         * 在这里转成浮层提示条（系统 Toast 会被 HyperOS 拦掉）。
         */
        CopyFeedback.attach { ok ->
            val controller = overlay
            if (ok) {
                controller?.showOverlayToast("已复制")
                BoomLog.i("Service", "clipboard copied via activity")
            } else {
                controller?.showOverlayToast("复制失败：系统拒绝了剪贴板写入")
                BoomLog.w("Service", "clipboard activity write refused")
            }
        }
    }

    /**
     * 前台应用变化时收起浮层。
     *
     * 场景：面板开着，用户按 Home / 返回手势退出到桌面 —— 面板若继续留着，
     * 会一直盖在桌面上无法操作，看起来就是"浮窗不消失"。
     * 这里只要前台包名变了且不再是弹出时的那个应用，就收起面板。
     */
    /**
     * 前台包名变化时，是否真的该收起浮层。
     *
     * ## 用户报的"一截屏悬浮框就没了"
     *
     * 截屏本身不是应用切换：系统会短暂把截图编辑页
     * （MIUI 上是 `com.miui.securitycenter`、`com.miui.screenrecorder`、
     * `com.miui.gallery` 的截图预览）拉到前台，
     * 有时还会经过 SystemUI 的截图服务。
     * 旧规则只看"包名变了且不是宿主"，于是把这次系统级跳转
     * 当成用户离开了原应用，直接把面板关掉 —— 截完图回来面板已经没了。
     *
     * 现在的判定顺序：
     * 1. 不是"别的应用"（空、自身、宿主）→ 不收；
     * 2. 命中截图/系统 UI 白名单 → 不收；
     * 3. 其余才算真正切换应用。
     *
     * 白名单只覆盖**系统级瞬时界面**，不包含普通第三方应用，
     * 所以"切到微信就该收起"这个原有行为不受影响。
     */
    private fun shouldDismissForForeground(pkg: String, origin: String?): Boolean {
        if (pkg == packageName) return false
        if (origin == null || pkg == origin) return false
        if (TRANSIENT_FOREGROUND_PACKAGES.any { pkg == it || pkg.startsWith(it) }) {
            BoomLog.d("Service", "foreground -> $pkg is transient system ui, keep overlay")
            return false
        }
        return true
    }

    /**
     * 前台变化监听。
     *
     * 无障碍移除后没有系统回调可用，这里保留判定逻辑本身
     * （[shouldDismissForForeground] 等调用方仍在用），
     * 但不再订阅事件 —— 当前只在长按时按需查询前台包名。
     */
    private fun registerForegroundWatcher() {
        val onForeground: (String) -> Unit = { pkg ->
            val shown = overlay?.isShowing == true
            if (shown) {
                val origin = BoomeState.lastTriggerPackage
                val sinceTrigger = System.currentTimeMillis() - BoomeState.lastTriggerAt
                /*
                 * 三条防误杀规则，全部来自实测日志：
                 * 1. 触发后 FOREGROUND_GRACE_MS 内一律不关。日志证据：
                 *      overlay shown: LSP/TEXT pkg=com.miuix.editor
                 *      foreground -> com.coolapk.market, dismiss overlay
                 *    长按瞬间宿主会切换一次窗口（输入法 / 气泡 / 同应用多窗口），
                 *    前台回调立刻把刚弹出的浮层关掉 —— 用户看到的就是"弹不出来"。
                 * 2. 切到桌面 = 明确退出，立即关。
                 * 3. 切到别的应用才算退出；自家应用不算（用户可能点进来设置）。
                 */
                if (sinceTrigger < FOREGROUND_GRACE_MS) {
                    BoomLog.d(
                        "Service",
                        "foreground -> $pkg ignored (grace ${sinceTrigger}ms)",
                    )
                } else if (pkg == LAUNCHER_PACKAGE) {
                    /*
                     * 上滑回到桌面：**必须带动画关闭**。
                     * 之前用 dismissImmediate()，窗口直接 GONE，
                     * 用户看到的是"浮层凭空消失"，和点 X 的收回动画不一致。
                     * 这里改成 dismiss()（缩回触点 + 淡出），
                     * 由控制器内部 210ms 后才真正隐藏窗口。
                     */
                    BoomLog.i("Service", "foreground -> launcher, animated dismiss")
                    overlay?.dismiss()
                } else if (shouldDismissForForeground(pkg, origin)) {
                    BoomLog.i("Service", "foreground -> $pkg (foreign), animated dismiss")
                    overlay?.dismiss()
                } else {
                    BoomLog.d("Service", "foreground -> $pkg kept (transient/system ui)")
                }
            }
        }
    }

    /**
     * 同步悬浮球的显隐。
     *
     * 悬浮球是"拖到哪就从哪炸"的入口，用来绕开长按判定的不确定性。
     * 受设置项 [Prefs.showBall] 控制；关掉就完全不创建窗口。
     */
    private fun updateBall() {
        val p = prefs ?: run {
            BoomLog.w("Ball", "prefs null, skip")
            return
        }
        BoomLog.d("Ball", "updateBall showBall=${p.showBall} existing=${ball?.showing}")
        if (!p.showBall) {
            ball?.hide()
            ball = null
            return
        }
        val existing = ball
        if (existing != null && existing.showing) return
        val created = FloatingBallController(this, scope) { x, y ->
            // 松手点即炸开点：直接用这个坐标取词（见 boomFromBall）。
            boomFromBall(x, y)
        }
        ball = created
        created.show()
        BoomLog.i("Ball", "create requested, showing=${created.showing}")
    }

    /**
     * 悬浮球松手 → 直接在落点取词。
     *
     * ## 为什么不再注入长按
     *
     * 以前这条路是"用 root 在那一点注入一次真实的按下→抬起，让传送门去取词"。
     * 传送门已经不再是取词来源，注入就失去了意义 —— 它只会让系统
     * 自己弹一次胶囊（然后被我们压掉），白白多两次 IPC 和一段等待。
     *
     * 现在直接走 [triggerCapture]：和长按取词完全同一条链路，
     * 悬浮球只是"跳过判定、直接给坐标"的入口。
     */
    private fun boomFromBall(x: Float, y: Float) {
        if (!holdControlGesture.canBeginHostPress()) return
        val generation = systemUiPressGate.reset()
        holdControlGesture.begin(generation)
        scope.launch {
            val exclusion = SystemUiWindowGuard.exclusionReason(forceFresh = true)
            if (generation != systemUiPressGate.generation()) return@launch
            if (exclusion != null) {
                rejectSystemUiGesture(exclusion, "ball", generation)
                return@launch
            }
            if (!voiceControlPermits(x,y,"ball_voice",generation)) return@launch
            beginBallCapture(x, y)
        }
    }

    private fun beginBallCapture(x: Float, y: Float) {
        DebugTrace.event("BALL", "release @(${x.toInt()},${y.toInt()}) → capture")
        BoomeState.lastTriggerX = x
        BoomeState.lastTriggerY = y
        if (prefs?.haptic == true) vibrateShort()
        val ctl = ensureOverlay()
        ctl?.beginHaloHold()
        ctl?.showHalo(x, y)
        triggerCapture(x, y)
    }

    private fun hideBall() {
        ball?.hide()
        ball = null
    }

    private fun onScreenOff() {
        DebugTrace.event("SCREEN", "灭屏")
        val p = prefs ?: return
        pausedForScreenOff = true
        holdControlGesture.resetLifecycle()
        cancelActiveCapture("screen_off")
        /*
         * 灭屏必须清掉手势残留状态。
         *
         * TouchMonitor.stop() 内部会 resetGesture()，
         * 但如果灭屏时 monitor 已经是 null（LSP 模式），
         * longPressActive 这类**服务自身**的状态没人清 ——
         * 亮屏后第一次按下的 onLongPressUp 会带着灭屏前的
         * longPressActive=true 直接触发一次"幽灵炸开"。
         */
        longPressActive = false
        if (!p.pauseOnScreenOff) return
        if (monitor != null) {
            stopMonitoring("screen off (power saving)")
        }
        updateNotification()
        overlay?.dismissImmediate()
    }

    private fun onScreenOn() {
        pausedForScreenOff = false
        DebugTrace.event("SCREEN", "亮屏")
        val p = prefs ?: return
        /*
         * 亮屏后必须**先同步悬浮球**，再考虑监听。
         *
         * 旧实现只在满足 masterEnabled + monitor==null + rootFallback 时
         * 才走 startMonitoring()。而 updateBall() 在 startMonitoring 内部，
         * 于是 LSP 模式（root 监听关闭）亮屏后球永远不会重建 ——
         * 用户从兜里掏出来发现球没了，必须重进 App 开关一次。
         */
        updateBall()
        if (p.masterEnabled && !isMonitorReallyRunning() && p.rootFallbackEnabled) {
            BoomLog.i("Service", "screen on, resuming listener")
            startMonitoring()
        }
    }

    /**
     * 被系统回收（非用户主动 stop）时请求重启。
     *
     * ## 为什么需要
     * 用户从最近任务里划掉应用后，HyperOS 会把前台服务一起清掉。
     * 之后 `MainActivity` 再打开时**不会**自动重新 `startForegroundService`，
     * 于是"重开软件 → 长按没反应 → 去开关一次悬浮球才有反应"。
     * 悬浮球开关会走 `BoomRunService.refresh()`，而 refresh 内部
     * （旧实现）在服务已死时 `startService` 失败、静默退出，
     * 真正的恢复来自下一次 `start()` —— 所以看起来"开关一下就好了"。
     *
     * 这里在 `onDestroy` 里判断：只要不是用户明确 STOP，
     * 就用 START_STICKY + 通知栏 PendingIntent 之外的方式请求重建。
     */
    override fun onDestroy() {
        CopyFeedback.detach()
        cancelActiveCapture("service_destroy")
        BoomLog.i("Service", "destroying")
        if (runningInstance === this) runningInstance = null
        screenReceiver?.let { runCatching { unregisterReceiver(it) } }
        screenReceiver = null
        hideBall()
        stopMonitoring("service destroy")
        overlay?.dismissImmediate()
        overlay = null
        com.hyperboom.core.OrbBackdropPrefetch.clear()
        scope.cancel()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        super.onDestroy()
    }

    /**
     * 用户从最近任务划掉应用时的处理。
     *
     * 不返回 sticky 就彻底死了 —— 用户重开 App 时，`MainActivity`
     * 必须主动确保服务在跑（见 MainActivity.onStart）。
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        BoomLog.w("Service", "task removed, service kept")
        super.onTaskRemoved(rootIntent)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ------------------------------------------------------------ 手势回调

            /* ==================== 根节点树预取 ==================== */

    /** 预取结果：坐标 + 命中时的节点树快照（JSON 原文，长按时才解析）。 */
    @Volatile
    private var prefetched: RootPrefetch? = null
    private data class ContentOrigin(val generation: Long, val window: com.hyperboom.capture.PressContentWindow, val windowId: Int = -1)
    @Volatile private var contentOrigin: ContentOrigin? = null

    private data class RootPrefetch(
        val x: Float,
        val y: Float,
        val at: Long,
        val generation: Long,
        /** 预取到的取词结果。 */
        val result: com.hyperboom.capture.CaptureResult,
        val outcome: com.hyperboom.capture.root.RootNodeClient.Outcome,
        /** 这次预取里 root 遍历本身花了多久（只用于日志与"够不够快"的判断）。 */
        val rootMs: Long = 0L,
    )

    private fun prefetchRootNodes(x: Float, y: Float, pkg: String?, origin: com.hyperboom.capture.PressContentWindow?) {
        val p = prefs ?: return
        if (!p.rootFallbackEnabled) return
        if (pkg == null) return
        if (!com.hyperboom.core.AppBlacklist.shouldHandle(this, pkg)) return

        // A cancelled blocking root read still occupies its IO thread/socket.
        // Do not enqueue a prefetch for every tap behind that read.
        if (rootPrefetchJob?.isActive == true || captureCompletion.hasPending) return
        val generation = systemUiPressGate.generation()
        rootPrefetchJob = scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            if (generation != systemUiPressGate.generation() || systemUiPressGate.isRejected) return@launch
            runCatching {
                /*
                 * 复用 RootNodeClient 的正式取词接口（captureEx）。
                 *
                 * 它内部已有「会话不存在就先 start，失败再忽略退避重试一次」
                 * 的处理，直接调即可；结果放进 prefetched 供长按取用。
                 */
                val prefetchStartedAt = android.os.SystemClock.elapsedRealtime()
                val outcome = com.hyperboom.capture.root.RootNodeClient.captureEx(
                    context = this@BoomRunService,
                    x = x,
                    y = y,
                    packageName = pkg,
                    blocked = com.hyperboom.core.AppBlacklist(this@BoomRunService).blocked(),
                    pressContentWindow = origin,
                )
                val rootFinishedAt = android.os.SystemClock.elapsedRealtime() - prefetchStartedAt
                // captureEx applies the SAME node/image/local-distance rules as the live path.
                // Image/no-local-text outcomes only carry geometry: no OCR is started on DOWN.
                if (origin != null && outcome.windowId >= 0 && generation == systemUiPressGate.generation() &&
                    contentOrigin?.window == origin) contentOrigin = ContentOrigin(generation,origin,outcome.windowId)
                val result = outcome.result ?: return@runCatching
                if (result.kind != CaptureResult.Kind.TEXT || result.source != CaptureResult.Source.ROOT_NODES) return@runCatching
                if (generation != systemUiPressGate.generation() || systemUiPressGate.isRejected) {
                    return@runCatching
                }
                /*
                 * 过慢的预取直接丢掉。
                 *
                 * 预取的价值是"长按成立时结果已经在那儿"；如果它自己就花了
                 * 一个长按周期以上（美团这类页面的遍历可以到 2~3 秒），
                 * 留着它只会让长按后的第二次取词排队等同一个 IO，
                 * 实测就是 total 3000ms 超时。超过 [SLOW_PREFETCH_MS]
                 * 就不入库，长按后按正常路径重取。
                 */
                if (rootFinishedAt > SLOW_PREFETCH_MS) {
                    BoomLog.i("Prefetch", "discard slow prefetch ${rootFinishedAt}ms > ${SLOW_PREFETCH_MS}ms")
                    return@runCatching
                }
                prefetched = RootPrefetch(x, y, android.os.SystemClock.elapsedRealtime(), generation, result, outcome,
                    rootMs = rootFinishedAt)
                BoomLog.d(
                    "Prefetch",
                    "root nodes ready @${x.toInt()},${y.toInt()} len=${result.text.length} root=${rootFinishedAt}ms",
                )
            }.onFailure { BoomLog.d("Prefetch", "failed: " + it.javaClass.simpleName) }
        }
    }

    /** 取用预取结果：坐标与时效都对得上才返回，否则 null。 */
    private fun takePrefetch(x: Float, y: Float, packageName: String?): RootPrefetch? {
        val hit = prefetched ?: return null
        prefetched = null
        if (!com.hyperboom.capture.RootPrefetchPolicy.permits(
                hit.result.packageName, packageName, hit.generation, systemUiPressGate.generation(),
                hit.at, android.os.SystemClock.elapsedRealtime(), hit.x, hit.y, x, y,
            )) return null
        /*
         * 第二次闸门：预取到的必须是**完整可用的文字**。
         *
         * RootPrefetchPolicy 判的是"是不是同一次手势里同一个人按的同一处"，
         * 它管不了结果本身可不可信；CaptureReusePolicy 才判这个。
         * 两道都过才允许跳过重新取词。
         */
        val moved = com.hyperboom.capture.FinalCaptureTarget.moved(lastDownX, lastDownY, x, y, resources.displayMetrics.density)
        if (!com.hyperboom.capture.CaptureReusePolicy.reusable(
                hit.outcome, moved, hit.result.packageName == packageName,
                android.os.SystemClock.elapsedRealtime() - hit.at,
            )) {
            BoomLog.i("Capture", "prefetch dropped: result not reusable (moved=$moved) pkg=$packageName")
            return null
        }
        return hit
    }


    override fun onPressDown(x: Float, y: Float) {
        // A second finger/primary-finger replacement cannot restart a rejected native
        // recording gesture. Only an all-up -> new DOWN contact cluster unlocks it.
        if (!holdControlGesture.canBeginHostPress()) return
        if (!CaptureCompletionGate.acceptsHostDown(overlay?.blocksNewCaptureGestures == true)) {
            BoomLog.d("Capture", "overlay DOWN ignored; capture gesture preserved")
            return
        }
        cancelActiveCapture("new_host_press")
        // Invalidate the preceding DOWN screenshot before voice metadata gets its
        // bounded priority turn. Do not let every quick tap starve the preflight.
        com.hyperboom.core.OrbBackdropPrefetch.cancelPending()
        systemUiLongPressJob?.cancel()
        systemUiDownProbeJob?.cancel()
        val generation = systemUiPressGate.reset()
        holdControlGesture.begin(generation)
        downGeneration = generation
        portalGestureStartedAt = android.os.SystemClock.elapsedRealtime()
        WeChatPortalRelay.beginGesture(portalGestureStartedAt)
        overlay?.syncOcrGesture(generation)
        contentOrigin = null
        prefetched = null
        /*
         * 清空上一次手势的前台包名。
         *
         * 必须**同步**清掉：长按判定要读它来做黑名单拦截，如果这次 DOWN
         * 的探针协程还没跑完就复用了上一次的值，就会用上一个应用的黑名单
         * 结论去拦（或放过）当前手势 —— 比如刚从黑名单应用切到正常应用，
         * 长按会被误拦。
         */
        downForegroundPkg = null
        lastDownX = x
        lastDownY = y
        longPressActive = false
        fingerDown = true
        fingerDownAt = System.currentTimeMillis()
        takenOverThisGesture = false

        /*
         * 按下瞬间后台预热键盘状态。
         *
         * 长按判定要在**画球之前**知道键盘占了多少屏（见 onLongPress），
         * 而那个判断要用 dumpsys（20~40ms）。放在这里后台跑，
         * 等 300ms 后长按成立时结果已经就绪，主线程零阻塞。
         */
        /* 新手势开始：复位「本次手势画过光晕」标记。 */
        ensureOverlay()?.resetHaloGestureFlag()

        com.hyperboom.core.KeyboardState.prefetch(this)

        /*
         * ==================== 根节点树预取 ====================
         *
         * ## 为什么要预取
         *
         * 长按判定要等 longPressMs（默认 2500ms）。之前是**长按成立之后**
         * 才去 root 查节点树，那 35~80ms 的查询时间直接叠加在用户等待里。
         *
         * 根节点树反映的是「当前屏幕上的文字」，手指按下到长按成立的这
         * 2.5 秒里，屏幕内容基本不会变（用户没动），所以完全可以提前查。
         *
         * ## 怎么做
         *
         * 按下时（后台线程）发起一次查询，结果放进 [PrefetchSlot]；
         * 长按成立时如果坐标对得上（容差 60px，防止按下后又挪了位置），
         * 直接取用，**跳过一次 root 往返**。
         *
         * 失败不影响主流程：没有可用预取就照旧现场查。
         */
        // Root and backdrop prefetches both wait for the system-panel check below.

        /*
         * ==================== 液态玻璃折射源预取 ====================
         *
         * 必须**在这里**截，不能等长按成立 —— 详见 [OrbBackdropPrefetch] 的注释：
         * 光晕是长按判定时同步画出来的，而浮层带 FLAG_SECURE，
         * 一旦可见，截到的就是"压暗 + 黑洞"。按下这一刻屏幕才是干净的。
         *
         * 按下到长按成立默认有 2500ms，截一张 190~382ms，绰绰有余。
         * 失败不影响任何东西，只是球里没有折射。
         * */
        // One renderer, one DOWN image. Do not read the shade/control-center pixels.
        systemUiDownProbeJob = scope.launch {
            val pkg = withContext(Dispatchers.IO) { com.hyperboom.core.ForegroundApp.current() }
            downForegroundPkg = pkg
            val downWindow = SystemUiWindowGuard.downWindow(pkg,x,y,portalGestureStartedAt)
            val exclusion = downWindow.reason
            if (generation != systemUiPressGate.generation()) return@launch
            if (exclusion != null) {
                rejectSystemUiGesture(exclusion, "down", generation)
                return@launch
            }
            if (!fingerDown || systemUiPressGate.isRejected) return@launch
            if (generation != systemUiPressGate.generation() || !fingerDown) return@launch
            val origin = downWindow.origin
            if (origin != null) contentOrigin = ContentOrigin(generation,origin)
            overlay?.bindOcrSource(origin,generation)
            // Voice DOWN is metadata-only and precedes background screenshots as well
            // as haptics/halo. A confirmed recorder never enters those capture paths.
            if (!voiceControlPermits(x,y,"down_voice",generation,pkg)) return@launch
            if (generation != systemUiPressGate.generation() || !fingerDown || systemUiPressGate.isRejected) return@launch
            /*
             * ==================== 黑名单：在预取之前挡，而不是在长按之后挡 ====================
             *
             * `prefetchRootNodes` 内部确实有 shouldHandle，但按下的这一刻还有
             * 两件事发生在它前面：OrbBackdropPrefetch 的截图，以及它之前的
             * 大量 IO。真机日志（黑名单应用 com.larus.nova）：
             *
             *     13:48:51.737  long press skipped, pkg=... (blacklist/ime)   ← 长按被拦了
             *     13:48:52.941  CAPTURE: start @(889,2102) fg=com.larus.nova  ← 取词照样起来
             *
             * 长按路径拦住了，按下路径没拦：球不弹，但后台仍在截屏、扫节点树。
             * 用户看到的就是"黑名单失效"。
             *
             * 判据与长按路径完全一致（同一个 shouldHandle），所以两条链路
             * 对同一个应用的行为不会再分叉。放在 OrbBackdropPrefetch 之前，
             * 连一张截图都不会截。
             */
            if (!com.hyperboom.core.AppBlacklist.shouldHandle(this@BoomRunService, pkg)) {
                BoomLog.d("Service", "DOWN prefetch skipped, pkg=$pkg (blacklist/ime)")
                return@launch
            }
            // Pin original root/window identity before a native long-press PopupWindow appears.
            // This is node metadata only, never text-region OCR on DOWN.
            com.hyperboom.core.OrbBackdropPrefetch.prefetch(scope, this@BoomRunService, x, y,origin)
            prefetchRootNodes(x, y, pkg, origin)
        }
    }

    /**
     * 手指是否**真的**还按在屏幕上（任意一根）。
     *
     * 不能只看 `fingerDown`：那个字段只反映 slot 0。
     * 用户完全可以用另一只手点选区外取消选择，此时第一根手指仍按着、
     * 但"选中那个动作"其实已经结束了 —— 日志里
     * `cleared=true held=true` 就是这个现象。
     *
     * 优先用 TouchMonitor 的全指集合，拿不到再退回单指标记。
     */
    private fun isFingerReallyDown(): Boolean {
        val mon = monitor
        if (mon != null) {
            val any = runCatching { mon.anyFingerDownNow() }.getOrDefault(false)
            if (!any) return false
        }
        return fingerDown
    }

    override fun onLongPress(x: Float, y: Float) {
        if (overlay?.blocksNewCaptureGestures == true) return
        BoomLog.d("Service", "onLongPress @ ${x.toInt()},${y.toInt()}")
        /*
         * ==================== 顺序：先同步挡掉，再画球 ====================
         *
         * 曾经把"画光晕 + 震动"提到这里，想省掉 70~100ms 的等待。结果真机上
         * 长按软键盘时球先亮 90ms，然后 `isOnKeyboard` 才判出来并收球 ——
         * 用户看到的就是"一长按就出球、还没松手又没了"，像是键盘屏蔽失效。
         *
         * 所以现在把**零 IPC 的同步规避**放回最前面，它们必须在任何可见反馈之前：
         * - 输入法：`isOnKeyboard` 只读内存里的 ime 顶边，不跑命令；
         * - 实验区域：`holdRegionHit` 同理；
         * - 黑名单：用 DOWN 时记下的包名，不跑 dumpsys。
         *
         * 命中就**什么都不做** —— 不画球、不震动、不取消原生触摸，
         * 让宿主应用自己处理这次长按。剩下的（WMS 快照、语音控件）
         * 仍然在后台协程里做，那时反馈已经落地，不会再有"等半天才出球"。
         */
        if (isOnKeyboard(x, y)) {
            BoomLog.i("Service", "long press on keyboard @(${x.toInt()},${y.toInt()}), pre-halo skip")
            return
        }
        if (holdRegionHit(x, y) != null) {
            BoomLog.i("Service", "hold region hit @(${x.toInt()},${y.toInt()}), pre-halo skip")
            return
        }
        /*
         * ==================== 黑名单：必须在画球之前 ====================
         *
         * ## 用户的期望
         * 勾进黑名单的应用里，"完全规避" —— 连识别球都不该出现，
         * 长按应该原样交给宿主应用。之前只做到"不弹识别窗"，球还是闪一下。
         *
         * ## 之前为什么球还是会出来
         * 黑名单判定写在 `continueLongPress` 里，而那是**后台协程**，
         * 执行顺序上晚于这里同步画出的光晕。真机日志：
         *
         *     15:14:02.495  Service: onLongPress @ 285,1757
         *     15:14:02.713  Overlay: showHalo @285,1757 visible=true   ← 球已经画了
         *
         * ## 为什么这里不跑 dumpsys
         * `downForegroundPkg` 是 DOWN 阶段读前台应用时顺手记下的
         * （那条链路本来就要读，给预取用）。长按判定直接取它，零 IPC。
         * 只有极少数没走到 DOWN 记录的情况才退回缓存查询。
         *
         * 判据与长按路径、预取路径完全同一个 `shouldHandle`，
         * 三条链路对同一个应用的行为不会再分叉。
         */
        val blockPkg = downForegroundPkg
            ?: runCatching { com.hyperboom.core.ForegroundApp.currentIfFresh(3000L) }.getOrNull()
        if (blockPkg != null && !com.hyperboom.core.AppBlacklist.shouldHandle(this, blockPkg)) {
            BoomLog.i("Service", "long press skipped pre-halo, pkg=$blockPkg (blacklist/ime)")
            return
        }
        val generation = systemUiPressGate.begin()
        if (generation < 0L) return
        showPreCheckFeedback(x, y)
        systemUiLongPressJob = scope.launch {
            try {
                // The original DOWN probe must settle before any feedback can be accepted.
                systemUiDownProbeJob?.join()
                if (generation != systemUiPressGate.generation() || systemUiPressGate.isRejected) return@launch
                // A new snapshot is mandatory: a panel can expand after DOWN without
                // changing the foreground Activity. No main-thread dumpsys or waiting.
                val exclusion = SystemUiWindowGuard.exclusionReason(forceFresh = true)
                if (exclusion != null) {
                    rejectSystemUiGesture(exclusion, "long_press", generation)
                    return@launch
                }
                if (pausedForScreenOff) return@launch
                val voiceX = if (downGeneration == generation) lastDownX else x
                val voiceY = if (downGeneration == generation) lastDownY else y
                // Recheck the same original touch/window after the label can change to
                // "release to send". This remains before vibration, halo and takeover.
                if (!voiceControlPermits(voiceX,voiceY,"long_voice",generation)) return@launch
                val replay = systemUiPressGate.accept(generation) ?: return@launch
                continueLongPress(x, y)
                replay.drag?.let { onLongPressDrag(it.x, it.y) }
                // Preserve a quick LONG_PRESS -> UP while the background check runs.
                replay.release?.let { onLongPressUp(it.x, it.y, it.startX, it.startY) }
            } finally {
                if (generation == systemUiPressGate.generation()) systemUiLongPressJob = null
            }
        }
    }

    /**
     * 长按成立时**立刻**能给出的视觉/触觉反馈（早于任何同步 IPC）。
     *
     * 只做两件事：短震动 + 把光晕放上去。后续如果安全校验失败，
     * 失败路径会自己收球；这不影响任何取词判定。
     */
    private fun showPreCheckFeedback(x: Float, y: Float) {
        val ctl = ensureOverlay()
        overlayLiveThisPress = ctl != null
        if (ctl == null) {
            BoomLog.e("Service", "long press without overlay controller: sphere cannot be shown")
        }
        // 标记"按住中"，并在同一条调用里把球放上去，避免光晕被超时逻辑提前收掉。
        ctl?.beginHaloHold()
        ctl?.showHalo(x, y)
        longPressActive = true
        lastDragX = x
        lastDragY = y
        if (prefs?.haptic == true) vibrateShort()
    }

    private fun continueLongPress(x: Float, y: Float) {

        /*
         * ==================== 软键盘规避（必须在画球之前）====================
         *
         * ## 为什么必须在这里、而不是等 root 返回
         *
         * root 侧确实会按 `TYPE_INPUT_METHOD` 窗口排除（见 RootNodeMain），
         * 但那条路是**异步**的：要起一次 app_process、连 UiAutomation、
         * 枚举窗口，100ms 起。而识别球在这一行下面**同步**就画出来了。
         *
         * 于是用户看到的是：长按键盘 → 球立刻出现 → 100ms 后 root 说
         * "这是输入法" → 走失败分支收球。整个动作就是"球闪一下又没了"，
         * 观感比完全没反应更糟。
         *
         * 所以必须在**画球之前**用本地、同步、零 IPC 的判据挡掉。
         * 判据见 [com.hyperboom.core.KeyboardState]：按下时后台预热
         * dumpsys 的 ime inset，长按判定时只读内存，零阻塞。
         */
        if (isOnKeyboard(x, y)) {
            BoomLog.i("Service", "long press on keyboard @(${x.toInt()},${y.toInt()}), skip")
            longPressActive = false
            ensureOverlay()?.endHaloHold()
            return
        }

        /*
         * ==================== 区域规避（实验性，同步、零 IPC）====================
         *
         * 微信聊天页不暴露节点树（MT 对照 22 节点 vs 微信 0 节点），
         * 传送门又只在长按选词后才产出事件 —— 两条语义判据在
         * "按住说话"这个按钮上都拿不到证据。所以只能按位置让行：
         * 用户把『按住说话』所在的矩形标下来，命中就不弹球、不震动、
         * 不取消原生触摸流，微信的录音行为完全不受影响。
         *
         * 判据必须在这里：与键盘判定同样早于识别球、震动和触摸取消，
         * 否则球已经画出来了再收，观感就是"闪一下"。
         */
        val regionHit = holdRegionHit(x, y)
        if (regionHit != null) {
            BoomLog.i("Service", "hold region hit ${regionHit.packageName} @(${x.toInt()},${y.toInt()}), skip")
            longPressActive = false
            ensureOverlay()?.endHaloHold()
            return
        }

        /*
         * 已经被两段式接管过：这次手势不再走普通长按。
         *
         * 时序上接管（~450ms）总是早于普通长按（~1000ms），
         * 所以这里多半是同一手势的"后到一步"，必须跳过，
         * 否则光晕会被重复播放两次。
         */
        if (takenOverThisGesture) {
            BoomLog.d("Takeover", "long press skipped, already taken over")
            return
        }

        /*
         * 系统选词正在观察中：把这次长按让给两段式。
         *
         * 判据不是时间，而是"选择器此刻是否可见"：
         * - 可见 → 用户是在选文字，宽限期后由接管逻辑接手；
         * - 不可见 → 图片、空白、不上报选区的 App，立刻按老路径炸开。
         *
         * 这样图片识别那条路完全不受影响。
         */
        val p = prefs ?: return
        /*
         * 黑名单 / 输入法排除。
         *
         * ## 之前黑名单完全没效果的原因
         * `AppBlacklist.shouldHandle` 只在 `deliverBoom`（LSP 投递路径）
         * 里被调用；长按（root fd 监听）这条主路径**从来没检查**。
         * 于是用户在黑名单里勾了应用，长按照样弹出浮层。
         * 这里补上，两条链路行为才一致。
         */
        val fg = com.hyperboom.core.ForegroundApp.current()
        if (!com.hyperboom.core.AppBlacklist.shouldHandle(this, fg)) {
            BoomLog.i("Service", "long press skipped, pkg=$fg (blacklist/ime)")
            return
        }

        /*
         * ==================== 拇指按压判定（方案 B：时长 + 抖动）====================
         *
         * ## 为什么不用触点面积
         * 本机触摸屏（goodix_ts）**不实现面积上报**，已实测确认：
         * - 触控 IC 声明支持 ABS_MT_TOUCH_MAJOR（0~255），
         *   但驱动从不填充该字段（575 行原始事件里 0 次）；
         * - Android 的 InputDispatcher 也不向应用下发表面积
         *   （`dumpsys input` 里 `mInputDispatcherMajor: false`），
         *   所以 MotionEvent.getMajorRadius() 恒为 0；
         * - 小米私有的 large_area_detect 传感器能注册但永不出事件。
         *
         * 这是驱动层面的缺失，软件无法绕过。
         *
         * ## 方案 B：用物理上确实存在的差异替代
         * 拇指肚 vs 指尖有两点可靠区别：
         * 1. **按压时长** —— 拇指肚按住时人自然停留更久；
         * 2. **位移抖动** —— 拇指肚接触面大、重心稳，按下后几乎不动；
         *    指尖着力点小，按下瞬间容易偏移。
         *
         * 两个判据都来自本机一定能读到的数据（时长与坐标），
         * 不依赖任何传感器能力。
         */
        val heldMs = monitor?.heldMsNow() ?: 0L
        val jitter = monitor?.maxDistanceNow() ?: 0f

        /*
         * 时间与位移判据已经在 TouchMonitor 内部完成
         * （长按时长 = longPressMs，抖动 = slopPx），
         * 这里只记录一次实测值，便于排查，不再重复判断。
         *
         * 之前这里有"额外停留"和"抖动容差"两个叠加判据，
         * 与设置页那两个基础项语义重复，已合并删除。
         */
        BoomLog.d("Service", "long press: held=${heldMs}ms jitter=${jitter.toInt()}px")

        longPressActive = true

        /*
         * ==================== 第 1 步：检测系统选择器（只查不接管）====================
         *
         * ## 为什么改用主动查询而不是事件
         * 实测：订阅 `TYPE_VIEW_TEXT_SELECTION_CHANGED` 后，
         * 在浏览器/微信长按选中文字，**该事件一条都收不到**。
         * 很多 App（WebView 内部、自绘控件）不走 TextView 的事件通道。
         *
         * 改用 `AccessibilityNodeInfo.textSelectionStart/End`：
         * `start != end` 即说明该节点上有选区，
         * 也就是系统选择器（ActionMode + 两个 handle）已经显示。
         * 这是查询，不受 App 是否发事件影响。
         *
         * 只在长按触发时查一次，结果**只写日志**，不改变任何行为。
         */

        /* 拖动终点先对齐按下点：没拖动就是原地取词。 */
        lastDragX = x
        lastDragY = y
        BoomeState.lastTriggerAt = System.currentTimeMillis()
        BoomLog.i("Service", "long press @ ${x.toInt()},${y.toInt()}")

        if (prefs?.haptic == true) vibrateShort()
        // 先把光晕画出来，再取词 —— 顺序反了用户就会觉得"圆圈没出现"。
        /*
         * 标记"按住中"：让光晕超时逻辑暂停。
         * 否则用户长按后慢慢瞄准，3.5 秒一到圆圈就被超时收掉，
         * 而取词其实还在跑（松手照样出结果）。
         */
        val ctl = ensureOverlay()
        overlayLiveThisPress = ctl != null
        if (ctl == null) {
            // The panel still opens through the capture path, so a null controller shows up
            // as "panel works, sphere missing". Make that impossible to miss in the log.
            BoomLog.e("Service", "long press without overlay controller: sphere cannot be shown")
        }
        ctl?.beginHaloHold()
        ctl?.showHalo(x, y)
        if (!p.expandOnDrag) triggerCapture(x, y)
    }

    override fun onLongPressDrag(x: Float, y: Float) {
        if (holdControlGesture.isSuppressed || systemUiPressGate.isRejected) return
        if (systemUiPressGate.deferDrag(x, y)) return
        if (!longPressActive) {
            BoomLog.d("Service", "drag ignored (not active) @ ${x.toInt()},${y.toInt()}")
            return
        }
        /*
         * 长按后不松手拖动 → 圆圈跟着手指走（像拖一个悬浮球）。
         *
         * ## 为什么值得做
         * 长按的那一刻很难一次就按准想要的字：
         * 差半个字、差一行都是常事。以前只能松手、等面板出来、发现不对、
         * 关掉、再重新长按 —— 一次取词变成三次操作。
         * 现在按住不放就能把圆圈拖到目标字上，松手才取词，
         * 和"先瞄准再射击"的直觉一致。
         *
         * 这里只移动圆圈，**不重新取词**：
         * 拖动中每帧取词会疯狂消耗无障碍遍历 + OCR，
         * 而且用户还没松手，结果也没人看。松手时才真正取（见 onLongPressUp）。
         */
        lastDragX = x
        lastDragY = y
        ensureOverlay()?.moveHalo(x, y)
    }

    override fun onLongPressUp(x: Float, y: Float, startX: Float, startY: Float) {
        if (holdControlGesture.isSuppressed || systemUiPressGate.isRejected) {
            fingerDown = false
            // Do not unlock on a primary UP or re-run capture at the release/cancel label.
            return
        }
        if (overlay?.blocksNewCaptureGestures == true && !longPressActive) return
        if (systemUiPressGate.deferRelease(x, y, startX, startY)) {
            fingerDown = false
            return
        }
        /*
         * 入口日志：诊断"炸不开"的关键一行。
         *
         * ## 为什么必须有
         *
         * `expandOnDrag`（默认开）下，取词**只在这里触发**。
         * 如果 daemon 的 BOOM_UP 消息丢了、或者这条回调没进来，
         * 表现就是：长按成立 → 浮层建好 → 光晕转完 → 超时消失，
         * 全程没有一次 CAPTURE —— 用户说"炸不开"。
         *
         * 之前这个函数入口没有任何日志，所以从日志上完全看不出
         * UP 到底有没有到达，只能靠猜。现在补上。
         */
        BoomLog.i("Service", "onLongPressUp @ ${x.toInt()},${y.toInt()} active=$longPressActive takeover=$takenOverThisGesture")
        // MOVE delivery is throttled; use the exact final UP position, not its last frame.
        if (longPressActive || takenOverThisGesture) {
            com.hyperboom.capture.FinalCaptureTarget.release(x,y,lastDragX,lastDragY)?.let { end ->
                lastDragX = end.x
                lastDragY = end.y
            }
        }
        /* 抬手：手指不再按着，两段式接管判据随之失效。 */
        fingerDown = false
        if (takenOverThisGesture) {
            takenOverThisGesture = false
            /*
             * 接管过的手势：光晕已经在 runTakeover 里画好了，
             * 这里只需要按原来的"松手才取词"语义收尾。
             */
            longPressActive = false
            ensureOverlay()?.endHaloHold()
            val p2 = prefs
            if (p2 != null && p2.expandOnDrag) {
                triggerCapture(lastDragX, lastDragY)
            }
            return
        }
        /*
         * 抬手：取词进行中，**先不恢复**冻结 ——
         * 取词需要读下层应用的界面，
         * 但取完词面板会盖在上面，那时才恢复（见 dismiss）。
         *
         * 这里只做一件事：把超时计时放宽，
         * 让"用户松手后慢慢看面板"这段时间不被 60 秒超时打断。
         */

        if (!longPressActive) {
            return
        }
        longPressActive = false
        /* 松手：恢复光晕超时兜底。 */
        ensureOverlay()?.endHaloHold()
        val p = prefs ?: return
        if (p.expandOnDrag) {
            /*
             * 「按下后再拖动松开」模式下，要按**松手时的位置**取词。
             *
             * 用户已经把圆圈拖到目标字上了，如果还用按下时的坐标，
             * 等于完全无视他刚才那一段拖动 —— 拖了个寂寞。
             * lastDragX/Y 由 onLongPressDrag 持续更新，没拖动过则等于按下点。
             */
            triggerCapture(lastDragX, lastDragY)
        }
    }

    override fun onPressCancel() {
        if (holdControlGesture.isSuppressed) {
            // Movement/cancellation is not proof that ALL fingers are up. Keep this
            // native gesture locked; do not clear the system gate or show an error card.
            systemUiLongPressJob?.cancel()
            systemUiDownProbeJob?.cancel()
            if (holdControlGesture.allPointersReleased) fingerDown = false
            return
        }
        // A tap/swipe on our own surface is not cancellation of the host capture.
        if (overlay?.blocksNewCaptureGestures == true && !longPressActive) return
        cancelActiveCapture("host_press_cancelled")
        systemUiPressGate.reset()
        systemUiLongPressJob?.cancel()
        systemUiDownProbeJob?.cancel()
        prefetched = null
        /*
         * 手势在长按成立前就取消了（抬手 / 被系统打断）：
         * 让还在跑的折射源预取任务自行放弃，别白跑一次 root 截图。
         *
         * 注意只作废"正在跑的"，已经截到的图不清 —— 那可能正被
         * 已经成立的长按用着。
         */
        com.hyperboom.core.OrbBackdropPrefetch.cancelPending()
        longPressActive = false
        fingerDown = false
        ensureOverlay()?.endHaloHold()
        ensureOverlay()?.resetHaloGestureFlag()
        /*
         * 手势被取消（手指移动超出 slop、被系统打断）**不等于用户松手**。
         *
         * 只收光晕与状态，不取词：面板该不该出，由真正的抬手
         * （onLongPressUp）决定。这里不做任何取词动作。
         */
    }

    // ------------------------------------------------------------ 取词（root 回退路径）

    /**
     * 最近一次真正发起取词的时间与坐标，用于**去重**。
     *
     * ## 用户报的"某些应用里悬浮球会弹两次识别中的球"
     *
     * 同一次操作可能经由两条链路各到达一次：
     * 1. 悬浮球松手回调；
     * 2. 触摸监听判定成长按。
     *
     * 以前 `captureJob?.cancel()` 只取消前一个协程，
     * 但 `showHalo` 每次都会重播光圈 —— 用户看到"弹两次"。
     */
    private var lastCaptureAt = 0L
    private var lastCaptureX = 0f
    private var lastCaptureY = 0f

    /** 去重时间窗：同一次手势两条链路到达间隔上限。 */
    private val CAPTURE_DEDUPE_MS = 350L

    /**
     * 上一次成功的取词结果。
     *
     * ## 为什么要它
     * 「复制完再取一次」「选错了取消重按」「关掉面板又点回来」这三种操作
     * 非常常见，而屏幕内容在这几百毫秒里根本没变。以前每次都要重跑
     * root 遍历 + 截图 + OCR，白白花掉一两秒。
     *
     * 命中与否由 [com.hyperboom.capture.CaptureMemoPolicy] 判定 ——
     * 包名、坐标、屏幕尺寸、安全代际、8 秒时间窗全部对上才用，
     * 任何一项不同就老实重跑。
     */
    private var lastCaptureMemo: com.hyperboom.capture.CaptureMemoPolicy.Entry? = null

    /**
     * 预取慢于这个值就丢弃。
     *
     * ## 为什么从 900ms 放宽到 2400ms
     *
     * 旧值是 900ms，但真机上 QQ / 美团这类页面的 root 遍历本来就要
     * 1.1~2.6 秒（日志：`root hit ... 2324ms`、`root hit ... 2853ms`）。
     * 阈值收得比真实耗时还紧，等于**永远丢弃**：预取白跑一遍，
     * 长按后又从头再跑一遍，正好撞上 3000ms 超时。
     *
     * 2400ms 的依据：整次取词窗口是 3000ms，长按前的预取如果能在
     * 2400ms 内完成，长按成立时结果还在手上，剩下的 OCR 兜底仍有 600ms 余量。
     * 超过 2400ms 的那次遍历，等长按成立时也早就没意义了，才真的该丢。
     *
     * 注意：放宽阈值不会让"用错结果"的风险变大 ——
     * 采信与否由 CaptureReusePolicy 独立把关（同一次手指、没拖动、6 秒内、
     * 非 pinned 安全放行），这里只决定"留不留着备用"。
     */
    private val SLOW_PREFETCH_MS = 2400L

    /** 去重坐标容差（px）：按下点与松手点在同一处的判定。 */
    private val CAPTURE_DEDUPE_SLOP = 40f

    /**
     * 两段式接管：系统选词已出现且用户仍在按住 → 关掉选词，改出我们的识别球。
     *
     * ## 关闭系统选择器的办法
     * `ACTION_CLEAR_SELECTION` 实测无效（日志里 `cleared=0`），返回键会退页面，
     * 注入点击会打断长按手势 —— 三条都不行。
     *
     * 实际有效的是**转移焦点**：把我们的浮层显示出来并取得焦点，
     * 系统检测到焦点离开编辑控件，会自行结束 ActionMode 并销毁两个 handle。
     * 日志里观察到过"浮层显示 → handle 窗口消失 → 浮层隐藏 → handle 重建"，
     * 说明这条路方向是对的，只是要保证接管后浮层**不再隐藏**，
     * 否则系统会把菜单又弹回来。
     *
     * 顺序很关键：先亮浮层（抢焦点）→ 再清选区（兜底）→ 再取词。
     */
    private fun runTakeover(x: Float, y: Float) {
        val generation = systemUiPressGate.generation()
        scope.launch {
            val exclusion = SystemUiWindowGuard.exclusionReason(forceFresh = true)
            if (generation != systemUiPressGate.generation() || systemUiPressGate.isRejected) return@launch
            if (exclusion != null) {
                rejectSystemUiGesture(exclusion, "takeover", generation)
                return@launch
            }
            val voiceX = if (downGeneration == generation) lastDownX else x
            val voiceY = if (downGeneration == generation) lastDownY else y
            if (!voiceControlPermits(voiceX,voiceY,"takeover_voice",generation)) return@launch
            continueTakeover(x, y)
        }
    }

    private fun continueTakeover(x: Float, y: Float) {
        if (takenOverThisGesture) return
        takenOverThisGesture = true
        longPressActive = true

        val p = prefs ?: return
        lastDragX = x
        lastDragY = y
        BoomeState.lastTriggerAt = System.currentTimeMillis()
        BoomLog.i("Takeover", "takeover @ ${x.toInt()},${y.toInt()}")
        DebugTrace.event("TAKEOVER", "show halo + suppress selection @(${x.toInt()},${y.toInt()})")

        if (prefs?.haptic == true) vibrateShort()

        /*
         * 1) 先显示光晕：它同时完成两件事 ——
         *    给用户即时反馈，以及把焦点从编辑控件上抢走，
         *    从而让系统自己收掉 selection handles 与 ActionMode。
         */
        val ctl = ensureOverlay()
        ctl?.beginHaloHold()
        ctl?.showHalo(x, y)

        /*
         * 2) 清选区。
         *
         * ## 为什么不再"抢焦点"
         * 曾经用 `seizeFocusToDismissSelection()` 抢焦点来逼系统收掉 ActionMode。
         * 实测（日志里窗口数 2→5→2→3→4 反复跳动）它是**拉锯**：
         * 抢到焦点 → 选择器消失 → 焦点还回去 → 宿主立刻重建选择器。
         * 结果是菜单反复闪现，比不清更糟。所以那条路已移除。
         *
         * ## 现在只做能力范围内的事
         * `SelectionClearer` 按节点能力分流，纯无障碍、零注入：
         * - **View 体系**（TextView/EditText/WebView）：节点上有真实选区，能清干净；
         * - **Compose 自绘文本**：选区存在应用自己的 `SelectionManager` 里，
         *   无障碍层既读不到（`range=0..0`）也改不了 —— 这类应用清不掉，
         *   属于纯无障碍方案的边界。此时至少保证**行为稳定**：
         *   不闪、不抢焦点、不干扰用户。
         */
        /* 3) 最后取词。等一帧，让选词收起的动画不至于和光晕打架。 */
        if (!p.expandOnDrag) {
            scope.launch {
                delay(120)
                triggerCapture(x, y)
            }
        }
    }

    /**
     * 取词：**只有 root 节点树一条路**。
     *
     * ## 传送门已从取词链路整体移除
     *
     * 以前这里是"传送门暂存区优先 → root 节点树回退"，两条时间线并存。
     * 传送门那条路带来两个绕不开的问题：
     *
     * 1. **开关无效**：它的进程 UID 与主应用不同，读不到主应用的私有
     *    prefs，`portal_enabled` 永远是默认值 true；
     * 2. **只能识别一次**：原生浮窗被压制后它收不到 257 抬手事件，
     *    `sIsTaskFinished` 停在 false，下一次长按在第一行就被丢弃。
     *
     * 现在只剩 root 节点树：`su app_process` + `UiAutomation` 读窗口节点，
     * 覆盖原生控件、WebView、Compose 自绘文本。结果确定、无跨进程状态。
     *
     * ## 仍然保留的拦截
     *
     * 输入法在**进任何取词链路之前**就挡掉：长按软键盘是最容易误触的
     * 场景，用户想按退格、切语言，按久一点就会炸出候选词甚至输入框
     * 里的半句话。root 侧也会按窗口类型排除，但那要先起一次
     * app_process（100ms 起），白等一趟。
     */
    private fun cancelActiveCapture(reason: String) {
        val ticket = captureCompletion.cancel()
        captureTimeoutJob?.cancel()
        captureTimeoutJob = null
        captureJob?.cancel()
        captureJob = null
        if (ticket != null) BoomLog.i("Capture", "terminal=CANCELLED run=${ticket.run} gesture=${ticket.gesture} reason=$reason")
    }

    private fun captureStillCurrent(ticket: CaptureCompletionGate.Ticket): Boolean =
        captureCompletion.owns(ticket) && ticket.gesture == systemUiPressGate.generation() &&
            !systemUiPressGate.isRejected && !pausedForScreenOff

    private fun finishCapture(ticket: CaptureCompletionGate.Ticket, terminal: String, reason: String? = null): Boolean {
        if (!captureCompletion.finish(ticket)) return false
        captureTimeoutJob?.cancel()
        captureTimeoutJob = null
        val elapsed = android.os.SystemClock.elapsedRealtime() - ticket.startedAt
        BoomLog.i("Capture", "terminal=$terminal run=${ticket.run} gesture=${ticket.gesture} elapsed=${elapsed}ms reason=${reason ?: "none"}")
        return true
    }

    private fun settleIncompleteCapture(ticket: CaptureCompletionGate.Ticket, reason: String) {
        val stillCurrent = captureStillCurrent(ticket)
        val ctl = overlay
        val ownsPresentation = ctl?.ownsCapturePresentation(ticket.gesture) == true
        if (!finishCapture(ticket, if (stillCurrent && ownsPresentation) "ERROR" else "CANCELLED", reason)) return
        if (stillCurrent && ownsPresentation) {
            ctl?.showFailure(com.hyperboom.capture.CaptureMessages.line(CaptureCompletionGate.REASON_ABORTED))
        } else if (ownsPresentation) {
            // Never remove a newer gesture's window or publish on a changed page.
            ctl?.dismissImmediate()
        }
    }

    private fun triggerCapture(x: Float, y: Float, forceOcr: Boolean = false) {
        if (holdControlGesture.isSuppressed || systemUiPressGate.isRejected) return

        /*
         * ==================== 同一次手势去重 ====================
         *
         * ## 用户报的 bug
         *
         * 「长按后**立刻松手**，识别球会弹两次；长按后过一会再松手，只弹一次。」
         *
         * ## 根因
         *
         * 同一次按压会经由两条路各到达一次：
         * 1. `onLongPress` 里 `expandOnDrag == false` 时**立刻** triggerCapture；
         * 2. `onLongPressUp` 里 `expandOnDrag == true` 时**松手**再 triggerCapture。
         *
         * 另外 daemon 的 UP 消息和触摸监听的长按判定之间有时序竞态，
         * 快速松手时两者间隔很短，会连着进两次。
         *
         * 之前这里只有 `lastCaptureAt/X/Y` 三个字段**声明了却没用过** ——
         * 也就是说去重从来没生效。现在真正接上：
         * - 同一坐标（容差 40px）
         * - 距上次不到 350ms
         * 视为同一次手势，直接丢弃第二次。
         *
         * 350ms 这个窗口的取法：正常用户「长按成立 → 松手」的最短间隔约
         * 50~150ms，而真正的两次独立长按至少隔半秒以上。取 350ms 能把
         * 误触窗口覆盖住，又不会吞掉用户真的想再来一次的操作。
         */
        val nowAt = System.currentTimeMillis()
        if (!forceOcr &&
            nowAt - lastCaptureAt < CAPTURE_DEDUPE_MS &&
            kotlin.math.abs(x - lastCaptureX) < CAPTURE_DEDUPE_SLOP &&
            kotlin.math.abs(y - lastCaptureY) < CAPTURE_DEDUPE_SLOP
        ) {
            BoomLog.i("Capture", "duplicate trigger dropped @${x.toInt()},${y.toInt()} (+${nowAt - lastCaptureAt}ms)")
            return
        }
        lastCaptureAt = nowAt
        lastCaptureX = x
        lastCaptureY = y

        BoomeState.lastTriggerX = x
        BoomeState.lastTriggerY = y
        val packageName = com.hyperboom.core.ForegroundApp.current()
        DebugTrace.event(
            "CAPTURE",
            "start @(${x.toInt()},${y.toInt()}) fg=$packageName",
        )
        if (isInputMethodPackage(packageName)) {
            BoomLog.i("Capture", "skip input method pkg=$packageName")
            ensureOverlay()?.endHaloHold()
            return
        }
        val systemUiGeneration = systemUiPressGate.generation()
        /*
         * ==================== 命中缓存 ====================
         *
         * 同一处、短时间内再取一次，屏幕根本没变。
         * 直接把上次的结果重新展示，完全跳过 root 遍历与 OCR。
         *
         * 必须在下面 `begin(ticket)` 之前返回：缓存命中不占用
         * CaptureCompletionGate 的资源，也不该取消任何正在跑的取词。
         * 真正的安全判定仍在上游做完了（系统窗、黑名单、语音），
         * 走到这里说明这次手势本身是允许的。
         */
        val memo = lastCaptureMemo
        if (!forceOcr && com.hyperboom.capture.CaptureMemoPolicy.usable(
                memo, System.currentTimeMillis(), x, y, packageName.orEmpty(),
                resources.displayMetrics.widthPixels,
                resources.displayMetrics.heightPixels,
                systemUiGeneration,
            )
        ) {
            val hit = memo!!
            BoomLog.i("Capture", "memo hit len=${hit.text.length} @${x.toInt()},${y.toInt()}")
            DebugTrace.event("CAPTURE", "memo_hit len=${hit.text.length}")
            lastCaptureAt = System.currentTimeMillis()
            lastCaptureX = x
            lastCaptureY = y
            val overlayNow = ensureOverlay()
            val shown = overlayNow?.let {
                it.endHaloHold()
                it.showText(
                    com.hyperboom.capture.CaptureResult(
                        text = hit.text,
                        anchorOffset = hit.anchor,
                        /*
                         * 复用上次结果时来源标为 ROOT_NODES：
                         * 缓存本身不是一种取词方式，只是同一次节点树结果的重放，
                         * 标成新枚举会让下游统计与过滤逻辑无谓地多一个分支。
                         */
                        source = com.hyperboom.capture.CaptureResult.Source.ROOT_NODES,
                        packageName = packageName,
                        x = x,
                        y = y,
                        elapsedMs = 0L,
                    ),
                )
                true
            } ?: false
            if (!shown) BoomLog.i("Capture", "memo hit but overlay unavailable")
            return
        }
        val targetMoved = com.hyperboom.capture.FinalCaptureTarget.moved(lastDownX,lastDownY,x,y,resources.displayMetrics.density)
        val origin = contentOrigin?.takeIf { it.generation == systemUiGeneration && it.window.packageName == packageName }
        cancelActiveCapture("superseded_capture")
        val ticket = captureCompletion.begin(systemUiGeneration, android.os.SystemClock.elapsedRealtime())
        // This deadline is independent of blocking IO. It settles the UI once,
        // cancels the job, and rejects a late root/OCR result by ticket ownership.
        captureTimeoutJob = scope.launch {
            delay(CaptureCompletionGate.MAX_WAIT_MS)
            if (!captureStillCurrent(ticket)) {
                settleIncompleteCapture(ticket, "deadline_owner_changed")
                return@launch
            }
            if (overlay?.ownsCapturePresentation(ticket.gesture) != true) {
                finishCapture(ticket, "CANCELLED", "overlay_closed")
                captureJob?.cancel()
                return@launch
            }
            // Only a constant failure message is published at the UI deadline.
            // Never queue more blocking root IPC here: the ball must stop NOW.
            // Actual content publication retains the fresh window/foreground checks.
            if (finishCapture(ticket, "TIMEOUT", CaptureCompletionGate.REASON_TIMEOUT)) {
                captureJob?.cancel()
                overlay?.showFailure(com.hyperboom.capture.CaptureMessages.line(CaptureCompletionGate.REASON_TIMEOUT))
            }
        }
        captureJob = scope.launch {
            var abortReason = "pipeline_aborted"
            try {
                val exclusion = SystemUiWindowGuard.exclusionReason()
                if (exclusion != null) {
                    rejectSystemUiGesture(exclusion, "capture", systemUiGeneration)
                    return@launch
                }
                if (!captureStillCurrent(ticket)) { abortReason = "superseded_gesture"; return@launch }
                if (!com.hyperboom.core.AppBlacklist.shouldHandle(this@BoomRunService, packageName)) {
                    rejectSystemUiGesture(com.hyperboom.capture.root.RootNodeClient.REASON_EXCLUDED_APP, "capture_exclusion", systemUiGeneration)
                    return@launch
                }
                val blocked = com.hyperboom.core.AppBlacklist(this@BoomRunService).blocked()

                val portalApp = com.hyperboom.capture.PortalRoutingPolicy.supports(packageName)
                val nativeWaitStartedAt = android.os.SystemClock.elapsedRealtime()
                val gestureStartedAt = portalGestureStartedAt
                var nativeSignal = if (portalApp) WeChatPortalRelay.takeCurrent(packageName, x, y, gestureStartedAt) else null
                var portalText: CaptureResult? = null

                // ---------- 第一条：root 节点树 ----------
                /*
                 * forceOcr = true 时跳过节点文字命中，但仍查询安全窗口与图片边界。
                 *
                 * 图片卡上的"识别文字"按钮走的就是这条路：那个位置之所以
                 * 出现图片卡，正是因为节点树在那里没读到文字。再查一次
                 * 节点树只会得到一模一样的结果，按钮看起来就像坏的。
                 */
                /*
                 * 先看**按下时的预取**有没有命中。
                 *
                 * 长按要等 longPressMs（默认 2.5 秒），这期间屏幕内容没变，
                 * 所以按下时已经在后台查好了一份结果。命中就省掉这次
                 * root 往返（35~80ms），用户按满时长后几乎立刻见到结果。
                 */
                val prefetchedHit = if (forceOcr || targetMoved) null else takePrefetch(x, y, packageName)
                if (prefetchedHit != null) {
                    BoomLog.i("Capture", "hit PREFETCH pkg=$packageName len=${prefetchedHit.result.text.length} root=${prefetchedHit.rootMs}ms")
                    DebugTrace.event("CAPTURE", "prefetch hit")
                }

                var sourceRecoveryUsed=false
                suspend fun readCurrentSource(imageBounds: Rect?): com.hyperboom.capture.root.RootNodeClient.Outcome {
                    suspend fun read() = withContext(Dispatchers.IO) {
                        com.hyperboom.capture.root.RootNodeClient.captureEx(
                            this@BoomRunService,x,y,packageName,blocked,forceOcr=forceOcr,
                            portalImageBounds=imageBounds,pressContentWindow=origin?.window,
                            preferredWindowId=origin?.windowId ?: -1,
                        )
                    }
                    return com.hyperboom.capture.RootAccessRecovery.read(
                        first={ read() },
                        needsExposure={ miss -> !sourceRecoveryUsed && !fingerDown &&
                            (miss.reason==com.hyperboom.capture.root.RootNodeClient.REASON_NO_WINDOW || miss.usedPinnedSafety) },
                        stillCurrent={ captureStillCurrent(ticket) },
                        recover={
                            sourceRecoveryUsed=true
                            BoomLog.i("Capture","recover source access after UP pkg=$packageName final=${x.toInt()},${y.toInt()}; hide our feedback once")
                            overlay?.withSourceWindowExposed(systemUiGeneration) { read() }
                        },
                    )
                }
                val rootStartedAt = android.os.SystemClock.elapsedRealtime()
                var outcome = when {
                    /*
                     * 预取已经拿到文字 → 直接采信，不再跑一遍节点树。
                     *
                     * 美团这类页面的遍历实测 2329ms（911 个节点触到预算后走第二遍），
                     * 长按后重跑一遍等于把最贵的活做两次：日志里 root=2329ms、
                     * total=2563ms，其中绝大部分是重复劳动。
                     *
                     * 采信条件见 CaptureReusePolicy：有文字、没拖动、同一次手指、
                     * 同一个应用、6 秒内，且不是靠"遍历不完整"勉强放行的结果。
                     * 有一条不满足就照旧重新取词，所以不会让场景变差。
                     */
                    prefetchedHit != null -> prefetchedHit.outcome
                    else -> readCurrentSource(nativeSignal?.imageBounds)
                }
                val rootFinishedAt = android.os.SystemClock.elapsedRealtime()
                // Even a cached native paragraph must pass real keyboard/blacklist/hold-control
                // and password checks. Native delivery never manufactures a successful Outcome.
                if (com.hyperboom.capture.PortalRoutingPolicy.intentionalExclusion(outcome.reason)) {
                    rejectSystemUiGesture(outcome.reason!!, "capture_exclusion", systemUiGeneration)
                    return@launch
                }
                fun permittedNativeText(signal: WeChatPortalRelay.Signal?): CaptureResult? {
                    val native = signal?.textResult ?: return null
                    val bounds = signal.contentBounds?.let {
                        com.hyperboom.capture.CaptureBounds(it.left, it.top, it.right, it.bottom)
                    }
                    val passwords = outcome.passwordRects.map {
                        com.hyperboom.capture.CaptureBounds(it.left, it.top, it.right, it.bottom)
                    }
                    return native.copy(x = x, y = y).takeIf {
                        com.hyperboom.capture.PortalRoutingPolicy.permitsNativeText(
                            outcome.reason, outcome.imageContent, bounds, passwords, x, y,
                        )
                    }
                }
                portalText = permittedNativeText(nativeSignal)
                // At short holds the native callback may arrive after our first cache lookup.
                // Wait on a StateFlow once, not a timer/polling loop and not an immediate OCR fallback.
                // Native move-control 258 aborts its pick. A matching cached paragraph is
                // still usable, but an unmatched moved endpoint must not wait for a new pick.
                if (portalApp && !targetMoved && nativeSignal == null && !outcome.imageContent && outcome.result == null &&
                    outcome.reason == com.hyperboom.capture.root.RootNodeClient.REASON_NO_TEXT
                ) {
                    nativeSignal = WeChatPortalRelay.awaitCurrent(packageName, x, y, gestureStartedAt,
                        com.hyperboom.capture.PortalWaitBudget.remaining(nativeWaitStartedAt, android.os.SystemClock.elapsedRealtime()))
                    if (!captureStillCurrent(ticket)) { abortReason = "superseded_gesture"; return@launch }
                    if (nativeSignal?.isImage == true) {
                        outcome = readCurrentSource(nativeSignal?.imageBounds)
                    }
                    if (com.hyperboom.capture.PortalRoutingPolicy.intentionalExclusion(outcome.reason)) {
                        rejectSystemUiGesture(outcome.reason!!, "capture_exclusion", systemUiGeneration)
                        return@launch
                    }
                    portalText = permittedNativeText(nativeSignal)
                }
                val nativeFinishedAt = android.os.SystemClock.elapsedRealtime()
                // A valid root hit is independently usable: no native wait/restart is required.
                // Only repeated native-dependent misses may refresh the listener for the NEXT press.
                if (portalRecovery.observe(packageName, ticket.run, nativeFinishedAt,
                        nativeReceived = nativeSignal != null, rootReadable = outcome.result != null,
                        confirmedImage = outcome.imageContent,
                        reason = if (targetMoved) "drag_endpoint_changed" else outcome.reason)) {
                    PortalRecoveryClient.request(this@BoomRunService, packageName!!, nativeFinishedAt)
                }
                var result = portalText ?: outcome.result
                if (portalText != null) {
                    BoomLog.i("Capture", "native portal text pkg=$packageName; skip OCR because native text succeeded")
                    DebugTrace.event("CAPTURE", "native portal ${portalText?.describe()}")
                }

                /*
                 * ---------- 第二条：截图 OCR 兜底 ----------
                 *
                 * ## 为什么只认 no_text
                 *
                 * `no_text` 的含义是"能连上、能遍历完，就是触点附近没有可读文字"。
                 * 微信聊天、自绘界面、Canvas 游戏都是这一种 —— 它们的文字根本
                 * 不在节点树里，只能截图认。
                 *
                 * 其它 reason 一律不兜底：
                 * - `excluded_input_method`：认出来的是软键盘候选词，垃圾；
                 * - `excluded_app`：用户明确不想在这个应用取词；
                 * - `no_window` / `session_unavailable` / `no_reply`：链路本身有问题，
                 *   截图也解决不了，反而白等一次 su + OCR（1~2 秒）。
                 *
                 * 这是上游《完整.txt》§9.2 改造 7 的做法：
                 *   原逻辑：传送门优先 → root 节点树 → 截图 OCR
                 *   新逻辑：root 节点树 → 截图 OCR
                 */
                if (!captureStillCurrent(ticket)) { abortReason = "superseded_gesture"; return@launch }
                if (result == null && outcome.canOcr && com.hyperboom.capture.PortalRoutingPolicy.permitsOcr(packageName, outcome.imageContent)) {
                    BoomLog.i("Capture", "root/native miss, trying OCR pkg=$packageName final=${x.toInt()},${y.toInt()} moved=$targetMoved image=${outcome.imageContent}")
                    DebugTrace.event("CAPTURE", "root local miss → OCR")
                    result = com.hyperboom.capture.ocr.OcrCapture.capture(
                        this@BoomRunService,
                        x,
                        y,
                        packageName,
                        outcome.passwordRects,
                        outcome.ocrRegion,
                        outcome.imageContent,
                        requireCleanPixels = outcome.cleanPixelsRequired,
                        freshPixels = { region ->
                            if (!captureStillCurrent(ticket)) null else {
                                suspend fun shot() = withContext(Dispatchers.IO) {
                                    com.hyperboom.capture.ocr.RootScreenshotter.captureRegionWithBounds(region)
                                }
                                val controller=overlay
                                if (controller==null) shot() else controller.withSourceWindowExposed(systemUiGeneration) { shot() }
                            }
                        },
                        cleanPixels = { region ->
                            if (systemUiGeneration != systemUiPressGate.generation() || systemUiPressGate.isRejected) null
                            else overlay?.copyCleanOcrRegion(region, x, y, packageName, systemUiGeneration, origin?.window,outcome.cleanPixelsRequired)
                        },
                        /*
                         * 回填：同一遍扫描里已经读到的节点原文。
                         *
                         * 只作用于 OCR **已经命中**的结果 —— 用节点原文替换
                         * 像素识别出来的同一段话，标点、断行、生僻字都更准。
                         * 节点候选为空时这里是空串，行为与以前完全一致。
                         */
                        preferNodeText = outcome.nodeText,
                        preferNodeAnchor = outcome.nodeAnchor,
                    )
                    if (outcome.nodeText.isNotBlank() && result?.source == com.hyperboom.capture.CaptureResult.Source.OCR) {
                        DebugTrace.event("CAPTURE", "ocr filled from node text len=${outcome.nodeText.length}")
                    }
                }

                val ocrFinishedAt = android.os.SystemClock.elapsedRealtime()
                // A root exclusion is never "no_text": it must not fall through to OCR
                // or show an error card under the system panel. Recheck slow captures too.
                if (SystemUiWindowPolicy.isExclusion(outcome.reason)) {
                    rejectSystemUiGesture(outcome.reason!!, "root", systemUiGeneration)
                    return@launch
                }
                val (publicationExclusion, currentPackage) = coroutineScope {
                    val foregroundRead = async(Dispatchers.IO) { com.hyperboom.core.ForegroundApp.current(force = true) }
                    val windowExclusion = SystemUiWindowGuard.exclusionReason(forceFresh = true)
                    windowExclusion to foregroundRead.await()
                }
                if (publicationExclusion != null) {
                    rejectSystemUiGesture(publicationExclusion, "publish", systemUiGeneration)
                    return@launch
                }
                if (!captureStillCurrent(ticket)) { abortReason = "superseded_gesture"; return@launch }
                val safetyFinishedAt = android.os.SystemClock.elapsedRealtime()
                BoomLog.i("CapturePerf", "run=${ticket.run} root=${rootFinishedAt - rootStartedAt}ms nativeWait=${nativeFinishedAt - rootFinishedAt}ms ocr=${ocrFinishedAt - nativeFinishedAt}ms publishSafety=${safetyFinishedAt - ocrFinishedAt}ms total=${safetyFinishedAt - ticket.startedAt}ms")
                if (!captureStillCurrent(ticket)) { abortReason = "superseded_gesture"; return@launch }
                val originFailure = origin?.window?.let { SystemUiWindowGuard.validateContentOrigin(it,x,y) }
                if (originFailure != null) {
                    abortReason = originFailure
                    if (finishCapture(ticket,"CANCELLED",originFailure)) overlay?.showFailure(com.hyperboom.capture.CaptureMessages.line(originFailure))
                    return@launch
                }
                if (currentPackage != packageName) {
                    abortReason = "foreground_changed"
                    if (finishCapture(ticket, "CANCELLED", abortReason)) overlay?.dismissImmediate()
                    return@launch
                }
                if (overlay != null && overlay?.ownsCapturePresentation(ticket.gesture) != true) {
                    abortReason = "overlay_closed"
                    finishCapture(ticket, "CANCELLED", abortReason)
                    return@launch
                }
                if (result == null) {
                    if (!finishCapture(ticket, "EMPTY", outcome.reason)) return@launch
                    BoomLog.i("Capture", "miss @(${x.toInt()},${y.toInt()}) pkg=$packageName reason=${outcome.reason}")
                    /*
                     * 取词失败必须立刻收球。
                     *
                     * ## 之前为什么球要转满 3.5 秒
                     * 失败分支只调了 endHaloHold()（解除"按住不放"的暂停），
                     * 真正的收起依赖 haloTimeoutJob 里的 HALO_TIMEOUT_MS 兜底。
                     * 于是用户松手后什么都炸不开，还得盯着一个空转的圈看 3.5 秒，
                     * 主观感受就是"卡死了"。
                     *
                     * 失败就是失败，当场收掉，别让用户等。
                     */
                    ensureOverlay()?.endHaloHold()
                    val controller = ensureOverlay()
                    if (controller == null) return@launch
                    controller.showFailure(
                        com.hyperboom.capture.CaptureMessages.title(outcome.reason) + "\n" +
                            com.hyperboom.capture.CaptureMessages.hint(outcome.reason),
                    )
                    return@launch
                }
                // Do not label a failed/null presenter SUCCESS. Presentation errors
                // stay owned by this ticket and are settled by the outer finally.
                val controller = ensureOverlay()
                if (controller == null) { abortReason = "overlay_unavailable"; return@launch }
                controller.endHaloHold()
                controller.showText(result)
                if (!finishCapture(ticket, "SUCCESS")) return@launch
                /*
                 * 记下这次结果，供短时间内重复长按同一点时直接复用。
                 *
                 * 只记**成功且非空**的结果：失败/空结果的成因往往是
                 * "那一瞬间还没渲染好"，缓存它只会让用户下次更慢拿到正确结果。
                 */
                if (result.text.isNotBlank()) {
                    lastCaptureMemo = com.hyperboom.capture.CaptureMemoPolicy.Entry(
                        at = System.currentTimeMillis(),
                        x = x,
                        y = y,
                        packageName = packageName.orEmpty(),
                        screenWidth = resources.displayMetrics.widthPixels,
                        screenHeight = resources.displayMetrics.heightPixels,
                        generation = systemUiGeneration,
                        text = result.text,
                        anchor = result.anchorOffset,
                    )
                    BoomLog.i("Capture", "memo stored len=${result.text.length}")
                }
                BoomLog.i("Capture", "hit ${result.describe()}")
                DebugTrace.event("CAPTURE", "success ${result.describe()}")
                val shown = true

                /*
                 * ==================== 取消系统触摸流 ====================
                 *
                 * 长按选中文字时系统会自己弹一个浮动菜单（ActionMode），
                 * 那是独立窗口，一旦创建就没法从外面关掉。
                 *
                 * 唯一有效的办法是**此时**取消当前触摸流：
                 * 宿主 View 收到 ACTION_CANCEL，它内部的长按/选区逻辑被打断，
                 * 菜单就不会出现（如果还没创建的话）。
                 *
                 * ## 为什么放在 showText 之后
                 * 面板没显示就把触摸取消了，用户会两手空空白等一次长按 ——
                 * 那比"两套 UI 并存"还糟。所以只在**确认显示成功**后才取消。
                 */
                /*
                 * ⚠️ 必须切到 IO 线程。
                 *
                 * ## 血泪教训（实测）
                 *
                 * 这里原来直接同步调用。而本协程的 scope 是
                 * `Dispatchers.Main.immediate` —— 于是整个取消动作
                 * （包括首次的 transaction code 解析）**全部跑在主线程**。
                 *
                 * 首次解析要拿 dexdump 处理 framework.jar，输出 1151 万行，
                 * 实测耗时 1.1 秒。日志里的直接证据：
                 *
                 * ```
                 * 08:34:26.456  Capture hit ... 32ms        ← 取词 32ms 就完了
                 * 08:34:27.451  TouchCancel: parsed=false   ← 主线程被冻 995ms
                 * ```
                 *
                 * 用户看到的就是"识别球卡住 1~2 秒"。
                 *
                 * 现在解析改成流式读 + 启动时预热，且这里切到 IO，
                 * 主线程一次都不会被占用。
                 */
                if (shown) {
                    withContext(Dispatchers.IO) {
                        runCatching { com.hyperboom.core.TouchCanceller.cancelCurrentTouch(this@BoomRunService) }
                            .onFailure { BoomLog.d("Capture", "cancel touch failed: " + it.javaClass.simpleName) }
                    }
                }
            } catch (cancelled: CancellationException) {
                abortReason = "job_cancelled"
                throw cancelled
            } catch (error: Exception) {
                abortReason = "exception:${error.javaClass.simpleName}"
                BoomLog.w("Capture", "capture failed run=${ticket.run}", error)
            } finally {
                // No-op after SUCCESS/EMPTY/TIMEOUT/exclusion; otherwise settle
                // this owner explicitly and never affect a newer capture.
                settleIncompleteCapture(ticket, abortReason)
            }
        }
    }

    /**
     * 触点是否落在软键盘上。
     *
     * ## 两层判据
     *
     * 1. **前台包名是输入法**：最省事，但只在"输入法自己是前台 Activity"
     *    的场景成立（极少）。输入法是独立窗口（type=2011），
     *    正常情况下前台仍是原应用 —— 所以这条只作为快速通路；
     * 2. **触点 y 落在键盘顶边以下**：真正的判据。键盘顶边由
     *    [KeyboardState.topEdge] 给出（MIUI 高度广播 / WindowInsets）。
     *
     * 拿不到键盘高度时返回 false —— 宁可放行让 root 侧兜底，
     * 也不要误杀正常长按。
     */
    /**
     * 区域规避判定（实验性）。
     *
     * 同步、零 IPC：只读内存里的规则和屏幕尺寸，与 [isOnKeyboard] 同级。
     * 命中返回规则，调用方直接让行；未命中返回 null，完全不影响原流程。
     */
    private fun holdRegionHit(x: Float, y: Float): com.hyperboom.core.HoldRegionGuard.Rule? {
        val prefs = com.hyperboom.core.Prefs(this)
        if (!prefs.holdRegionEnabled) return null
        val rules = prefs.holdRegionRules
        if (rules.isEmpty()) return null
        val pkg = com.hyperboom.core.ForegroundApp.current()
        if (pkg.isNullOrBlank()) return null
        /*
         * 必须用**当前显示尺寸**（跟着旋转走），不能用 resources.displayMetrics。
         *
         * 规则里的 l/t/r/b 是 0..1 相对屏幕的比例，命中时拿触点做归一化。
         * resources.displayMetrics 是**应用自己的窗口**尺寸：横屏时它可能
         * 还是竖屏的 1280×2772（或者被系统报成别的值），归一化出来的比例
         * 就整体错位 —— 用户的"实验性区域"在横屏下命中完全不对的区域。
         */
        val (w, h) = com.hyperboom.core.ScreenMetrics.currentScreenSize(this)
        return com.hyperboom.core.HoldRegionGuard.hit(rules, pkg, x, y, w, h)
    }

    private fun isOnKeyboard(x: Float, y: Float): Boolean {
        if (isInputMethodPackage(com.hyperboom.core.ForegroundApp.current())) return true
        val top = com.hyperboom.core.KeyboardState.topEdge(this)
        if (top == Int.MAX_VALUE) return false
        return y >= top
    }

    /**
     * 当前前台是不是输入法。
     *
     * 除了比对已安装输入法列表，还要单独认一下系统默认输入法 ——
     * 有些输入法（如小米定制版搜狗）在 `InputMethodInfo` 里注册的服务包名
     * 与它真正弹窗的包名不完全一致，只看列表会漏。
     */
    private fun isInputMethodPackage(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        if (packageName == "com.hyperboom") return false
        val default = runCatching {
            android.provider.Settings.Secure.getString(
                contentResolver,
                android.provider.Settings.Secure.DEFAULT_INPUT_METHOD,
            )
        }.getOrNull()
        if (default != null && default.substringBefore('/') == packageName) return true
        return runCatching {
            val imm = getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            imm?.inputMethodList?.any { it.packageName == packageName } == true
        }.getOrDefault(false)
    }

    // True when this press produced a live overlay controller; read on release.
    @Volatile private var overlayLiveThisPress = false

    private fun ensureOverlay(): BoomOverlayController? {
        /*
         * Reuse the existing controller even when its window is not attached yet.
         *
         * `isAttached` only becomes true inside ensureWindow(), which runs later in
         * showHalo(). On a cold start (app killed, daemon wakes it) two consecutive
         * calls used to create TWO controllers: beginHaloHold() armed the throwaway
         * one, showHalo() used the second, so `haloHeld` was false there. The hold
         * release signal was therefore never emitted for that gesture, the sphere
         * stayed at scale 0 and the panel (which has its own path) still appeared.
         * That is exactly "first recognition after being killed shows no orb".
         * The field is explicitly cleared on service stop, which is the only place
         * a rebuild is actually required.
         */
        overlay?.let {
            if (!it.windowCreationFailed) {
                it.syncOcrGesture(systemUiPressGate.generation())
                return it
            }
        }
        /*
         * 这里**必须**把异常打出来。
         *
         * 旧写法 `runCatching { ... }.getOrNull()` 把异常整个吞掉，
         * 日志只剩一行 "overlay controller create failed" ——
         * 完全看不出是权限问题、窗口类型问题，还是 Compose 初始化问题。
         * 实测排查时被这行坑了很久，所以改成显式记录。
         */
        var failure: Throwable? = null
        val ctl = runCatching { BoomOverlayController(this, scope) }
            .onFailure { failure = it }
            .getOrNull()
        if (ctl == null) {
            BoomLog.e(
                "Service",
                "overlay controller create failed: " +
                    (failure?.let { it.javaClass.simpleName + ": " + it.message } ?: "unknown"),
                failure,
            )
            return null
        }
        BoomLog.i("Service", "overlay controller created (replacing=${overlay != null})")
        overlay = ctl
        ctl.syncOcrGesture(systemUiPressGate.generation())
        return ctl
    }

    private fun vibrateShort() {
        runCatching {
            val vibrator = getSystemService(android.os.Vibrator::class.java) ?: return
            if (!vibrator.hasVibrator()) return
            vibrator.vibrate(android.os.VibrationEffect.createOneShot(16, 110))
        }
    }

    // ------------------------------------------------------------ 通知

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.app_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "长按炸开的常驻运行提示（静默，不打扰）"
            setShowBadge(false)
            enableVibration(false)
            enableLights(false)
            setSound(null, null)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, BoomRunService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(notificationText())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "停止", stop).build())
            .build()
    }

    private fun notificationText(): String {
        val p = prefs
        return when {
            p == null || !p.masterEnabled -> "已关闭 · 点按进入设置开启"
            pausedForScreenOff -> "灭屏已暂停监听 · 亮屏自动恢复"
            /*
             * ==================== 判断依据必须包含 daemon ====================
             *
             * ## 用户报的假告警
             *
             * "通知显示未获取 root"，但设置页明明写着"已获取 root"。
             *
             * 原因：原来这里只判断 `monitor != null` —— 那是**应用自己起的
             * TouchMonitor**。而现在正常路径是走 root daemon
             * （`BoomeState.touchDevice == "daemon"`，`monitor` 恒为 null），
             * 于是永远落到下一行报"未就绪 · 请检查 root 权限"。
             *
             * 也就是说：功能完全正常，通知却在报错。
             *
             * 现在先看 `BoomeState.monitorRunning`（daemon 连上时也会置 true），
             * 再退回具体的来源名。
             */
            BoomeState.monitorRunning -> {
                val src = BoomeState.touchDevice
                if (src.isNullOrBlank()) {
                    "长按屏幕文字即可炸开"
                } else {
                    "长按屏幕文字即可炸开 · $src"
                }
            }
            p.rootFallbackEnabled -> "未就绪 · 请检查 root 权限"
            else -> "LSP 模式 · 长按文本即可炸开"
        }
    }

    private fun updateNotification() {
        runCatching {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            nm.notify(NOTIFICATION_ID, buildNotification())
        }
    }

    /** 手指是否按在屏幕上（长按期间为 true）。 */
    @Volatile
    private var fingerDown = false

    /** 手指按下的时刻，用于算已按住多久。 */
    @Volatile
    private var fingerDownAt = 0L

    companion object {
        /**
         * 手指此刻是否仍按着。
         *
         * ## 为什么需要这个
         * "系统选择器出现后，用户是否还在按住"是两段式接管的核心判据：
         * - 出现即松手 → 用户想复制，我们不介入；
         * - 出现后仍按着 → 用户想炸开，我们接管。
         *
         * 这个状态由 TouchMonitor 的按下/抬起回调维护，
         * 与无障碍事件是两条独立信号源，互不干扰。
         */
        fun isFingerDown(): Boolean = runningInstance?.fingerDown == true

        /** 调试模式用：本应用浮层与悬浮球的当前状态，一行文字。 */
        fun overlayDebugState(): String {
            val inst = runningInstance ?: return "service=null"
            val ov = inst.overlay
            return "service=on overlayAttached=${ov?.isAttached} overlayShowing=${ov?.isShowing} " +
                "ball=${inst.ball != null} monitor=${inst.monitor != null} pausedScreenOff=${inst.pausedForScreenOff}"
        }

        /** 手指已持续按住的毫秒数（未按下时返回 0）。 */
        fun fingerHeldMs(): Long {
            val inst = runningInstance ?: return 0L
            val at = inst.fingerDownAt
            if (!inst.fingerDown || at == 0L) return 0L
            return System.currentTimeMillis() - at
        }

        const val ACTION_START = "com.hyperboom.START"
        const val ACTION_STOP = "com.hyperboom.STOP"
        const val ACTION_REFRESH = "com.hyperboom.REFRESH"

        /** 自检：直接拉起浮层 + 搜索页，用来验证浮层里的输入法链路。 */
        const val ACTION_TEST_SEARCH = "com.hyperboom.TEST_SEARCH"

        /** OCR 自检：直接从给定坐标截图识别，不需要手指长按。 */
        const val ACTION_TEST_OCR = "com.hyperboom.TEST_OCR"
        private const val CHANNEL_ID = "boom_run"
        /** 触发后这段时间内忽略前台变化，避免宿主自己切窗口把浮层关掉。 */
        private const val FOREGROUND_GRACE_MS = 1200L

        /** HyperOS 桌面包名，切到它必收起浮层。 */
        private const val LAUNCHER_PACKAGE = "com.miui.home"

        /**
         * 截屏 / 录屏 / 系统级瞬时界面。
         *
         * 这些界面出现**不代表用户离开了原应用**，
         * 只是系统为了完成一次操作临时抢了前台。
         * 把它们算作"切应用"会导致"一截屏浮层就消失"。
         */
        private val TRANSIENT_FOREGROUND_PACKAGES = listOf(
            // MIUI 截图预览 / 截图编辑
            "com.miui.securitycenter",
            "com.miui.screenrecorder",
            // 截图后点"发送/编辑"会进相册
            "com.miui.gallery",
            "com.google.android.apps.photos",
            // 系统 UI（截图动画、权限弹窗等）
            "com.android.systemui",
            // 原生截图编辑
            "com.android.gallery3d",
        )
        private const val NOTIFICATION_ID = 3401

        @Volatile
        private var runningInstance: BoomRunService? = null

        @Volatile
        private var pendingBoom: CaptureResult? = null

        /** 暂存请求的时间戳；过期就丢掉，避免"很久以后再弹一次"的幽灵浮层。 */
        @Volatile
        private var pendingAt: Long = 0L

        private const val PENDING_TTL_MS = 8000L

        /**
         * 重复触发的去重窗口（毫秒）。
         *
         * 悬浮球松手与长按判定可能对同一次操作各触发一次取词，
         * 该窗口用于把第二次丢弃，避免光晕重播两次。
         */
        private const val DUPLICATE_TRIGGER_WINDOW_MS = 350L

        private fun takePendingBoom(): CaptureResult? {
            val p = pendingBoom
            val at = pendingAt
            pendingBoom = null
            pendingAt = 0L
            if (p == null) return null
            // 超过 TTL 的请求说明服务启动失败了很久，此时弹出只会让人莫名其妙。
            if (System.currentTimeMillis() - at > PENDING_TTL_MS) {
                BoomLog.w("Service", "drop stale pending boom")
                return null
            }
            return p
        }

        /**
         * LSP 模块跨进程送来的炸开请求。
         *
         * ## 时序坑（实测踩过）
         * 首次长按时服务往往还没起来，直接丢掉就会出现
         * `presentExternal: service not running`，用户看不到任何浮层。
         * 因此这里暂存请求，拉起服务后由 [startInForeground] 消费。
         */
        fun presentExternal(context: Context, result: CaptureResult) {
            val instance = runningInstance
            if (instance == null) {
                BoomLog.i("Service", "service cold, queue pending boom")
                pendingBoom = result
                pendingAt = System.currentTimeMillis()
                start(context)
                return
            }
            instance.deliverBoom(result)
        }

        fun start(context: Context) {
            val intent = Intent(context, BoomRunService::class.java).setAction(ACTION_START)
            runCatching { context.startForegroundService(intent) }
                .onFailure { BoomLog.e("Service", "start failed", it) }
        }

        fun stop(context: Context) {
            val intent = Intent(context, BoomRunService::class.java).setAction(ACTION_STOP)
            runCatching { context.startService(intent) }
        }

        /** 图片卡「识别文字」：用同一坐标重跑一次取词（会走 OCR 分支）。 */
        fun retryCapture(context: Context, x: Float, y: Float, forceOcr: Boolean = false) {
            val instance = runningInstance
            if (instance == null) {
                start(context)
                return
            }
            instance.triggerCapture(x, y, forceOcr)
        }

        fun refresh(context: Context) {
            val intent = Intent(context, BoomRunService::class.java).setAction(ACTION_REFRESH)
            runCatching { context.startService(intent) }
                .onFailure { BoomLog.d("Service", "refresh skipped: not running") }
        }
    }
}
