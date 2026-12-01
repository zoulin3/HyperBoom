package com.hyperboom.ui.overlay

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.CancellationException
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import com.hyperboom.core.OrbPrefs
import androidx.compose.runtime.SideEffect

/**
 * 识别球图层 —— 浮层里唯一画球的地方。
 *
 * ## 为什么要单独一层，而不是留在 HaloAt 里
 *
 * 以前球画在 `HaloAt` 内部，而 `HaloAt` 只在"还没展开面板"时存在。
 * 松手那一刻 `expanded` 变 true → `HaloAt` 被整个移除 → 球直接消失，
 * 于是"松手向外扩开 + 渐隐"根本没有机会播。
 *
 * 抽成独立一层之后，球的生死由自己的弹簧状态决定，不再跟 `HaloAt`
 * 的挂载/卸载绑定：松手只是把弹簧目标从 1 改成 burst，
 * 球继续在这层上把退场播完，面板可以同时出现，互不阻塞。
 *
 * ## 状态怎么来
 *
 * - [visible] = "现在该显示球"（长按中 / 取到词但还没松手）；
 * - 它从 true 变 false 的那一刻 = 松手 → 触发外扩渐隐；
 * - 退场播完（[OrbSpring.isDone]）才真正不再绘制。
 *
 * ## 坐标
 *
 * 传进来的是**窗口内坐标**（调用方已减去 windowOrigin）。
 * 内部每帧做一次弹性跟随（和 [OrbBodyDynamics] 的运动模型 同一套逻辑），
 * 所以拖动时球会落后于手指、有惯性，不是钉在触点上。
 */
@Composable
internal fun OrbOverlayLayer(
    /**
     * 按住信号：每次**递增**表示新手势开始。
     *
     * 0 表示从来没有按过；每次长按成立时 +1，球立刻从 0 起振。
     * 用递增的整数而不是布尔值，见下方注释。
     */
    /**
     * 现在是否处于"按住"阶段。
     *
     * 比递增计数更直接：它就是个电平，组合函数体里立刻能看到最新值，
     * 不依赖 SideEffect 自增再触发下一帧。
     */
    isHolding: Boolean,
    holdSignal: Int,
    /**
     * 松手信号：每次**递增**表示松手。
     *
     * 和 [holdSignal] 分开传，是因为"松手"和"开始按住"在数据上是两件事：
     * 松手时上层会同步清空 pending、随后再 expand，用单一布尔值算不出来。
     */
    releaseSignal: Int,
    /** 目标点（窗口内坐标）。 */
    targetX: Float,
    targetY: Float,
    /** 球下方那块画面；null 时退回 Canvas 玻璃观感。 */
    backdrop: Bitmap?,
    /** 窗口原点在屏幕上的位置，液态玻璃按屏幕坐标采样要用。 */
    windowOrigin: Pair<Int, Int>,
    onReleaseFinished: (Int) -> Unit = {},
) {
    // Only the release phase is bounded; a real held gesture has no time limit.
    val MAX_RELEASE_MS = 5000L
    val MIN_INTRO_SECONDS = 0.16f

    val ctx = LocalContext.current
    val prefs = remember(ctx) { OrbPrefs(ctx) }
    val orb = prefs.snapshot()
    val orbNow by rememberUpdatedState(orb)

    val spring = remember { OrbSpring(orb) }
    val wave = remember { WaveTimeline() }
    val releaseWave = remember { WaveTimeline() }
    spring.updatePrefs(orb)

    /* 展示用的状态。每帧写入，但不直接参与重组判断（见下方绘制门限注释）。 */
    var scale by remember { mutableFloatStateOf(0f) }
    var alpha by remember { mutableFloatStateOf(0f) }
    var releaseProgress by remember { mutableFloatStateOf(0f) }
    var drawX by remember { mutableFloatStateOf(targetX) }
    var drawY by remember { mutableFloatStateOf(targetY) }
    var waveState by remember { mutableStateOf(WaveState.NONE) }
    var releaseWaveState by remember { mutableStateOf(WaveState.NONE) }
    /*
     * 波纹是否在推进。单独用布尔，是因为 WaveState 里三个 0 无法区分
     * "没波纹" 和 "波纹刚起手"（起手那一帧 fade 还很接近 0）。
     */
    var waveRunning by remember { mutableStateOf(false) }
    var alive by remember { mutableStateOf(false) }
    val holdingNow by rememberUpdatedState(isHolding)
    val releaseNow by rememberUpdatedState(releaseSignal)
    val releaseFinishedNow by rememberUpdatedState(onReleaseFinished)
    // Current UP must not be marked consumed at mount. Parent already filters
    // historical releases by hold ownership and unmounts completed gestures.
    val lastReleaseHandled = remember { intArrayOf(0) }
    val releaseAwaitingCompletion = remember { intArrayOf(0) }
    val pendingRelease = remember { intArrayOf(0) }
    // Generation-scoped acknowledgement from the displayed body's actual round-back animation.
    val roundedForHold = remember { intArrayOf(-1) }
    val introElapsed = remember { floatArrayOf(0f) }
    val releaseStartedAt = remember { longArrayOf(0L) }

    /*
     * 目标点：普通数组，不用 Compose state。
     *
     * 在组合函数体里给 state 赋值是反模式（每次组合都写一次、额外触发无效化）。
     * 这里只有帧循环读它，用普通数组 + SideEffect 同步就够。
     */
    val goal = remember { floatArrayOf(targetX, targetY) }
    SideEffect {
        goal[0] = targetX
        goal[1] = targetY
    }

    /*
     * ==================== 入场 / 退场：显式入口，不靠 visible 边沿 ====================
     *
     * ## 为什么不能用"visible 的边沿"
     *
     * 松手时 `showText` 会在同一帧里做三件事：
     *
     *     state.present(result)   // pending = null, expanded = false, payload = Result
     *     ... 32ms 后 ...
     *     state.expand()          // expanded = true
     *
     * 而球在早先已因 `pending != null` 显示过，`pending` 被 present() 清掉了。
     * 如果继续用 "payload==null && pending!=null || payload is Result && !expanded"
     * 算 visible，那么 present() 和 expand() 之间会**保持 true**（走 Result 分支），
     * expand 一到又立刻变 false —— 边沿被夹在几十毫秒里，
     * 球要么看不到退场、要么根本没起振就被掐掉。
     *
     * ## 现在的做法
     *
     * 改成两个显式信号：
     * - [holdSignal] 递增 = 新手势开始按住 → 立刻从 0 起振；
     * - [releaseSignal] 递增 = 松手 → 开始外扩渐隐。
     *
     * 计数器而不是布尔值，是因为它天然"每次变化都是一次事件"，
     * 不会因为两次松手之间状态没回调而丢失。Compose 侧用
     * `LaunchedEffect(counter)` 即可，无需自己比对上一次的值。
     */
    /*
     * 按住期间的入场动画：由 holdSignal 的**变化**触发一次。
     *
     * 注意这里不再负责"让球出现"—— 出现靠下面的 alive 电平保证。
     * 这样即使这个 effect 因为重组被取消/延后，球也一定会被画出来。
     */
    /*
     * 电平兜底：只要上层说"现在按着"，这一层就必须是活的。
     *
     * ## 为什么必须有这一条
     *
     * 上一版只靠 holdSignal 的 LaunchedEffect 把 alive 置 true。
     * 而那次 effect 最快也要下一帧才跑，可本次组合里
     * `if (!alive) return` 已经把整层摘掉了；如果在此之前
     * 又恰好发生一次重组（很常见），alive 会被反复判成 false，
     * 球就再也不出现 —— 这就是"识别球又没了"。
     *
     * 直接在组合期同步赋值，不存在时序窗口。
     */
    if (isHolding && !alive) {
        alive = true
    }
    /*
     * ==================== 帧循环：只在需要时跑，结束就退出 ====================
     *
     * ## 为什么不能写成 `LaunchedEffect(Unit) { while(true) { withFrameNanos {...} } }`
     *
     * 那样会让浮层进程里有一个**永不停止的 120Hz 帧回调**：
     * 球早就消失了它还在每帧注册下一次回调，而每帧又写多个 Compose state
     * → 整个浮层子树（面板、词块、选择状态）持续重组。
     *
     * 实测后果就是用户报的"松手识别卡死"：松手要跑取词 + 展开面板，
     * 正好撞上这个永不停歇的重组流，主线程被占满，面板迟迟出不来。
     *
     * 现在以 `alive` 为 key：球不在时这个协程根本不存在，零开销。
     */
    /*
     * 帧循环。
     *
     * ## key 用 holdSignal 而不是 alive
     *
     * 上一版用 `LaunchedEffect(alive)`。问题：按住时 alive 由组合期赋值，
     * 和 effect 的启动之间有一帧的空档；一旦这期间 spring 已判定 done，
     * effect 会立刻 break 退出，球就停在 scale=0 再也不动 ——
     * 表现就是"球没了"。
     *
     * 用 holdSignal 作 key：每一次按住都是一个新的循环实例，不会因为
     * alive 的瞬时波动被提前掐断。
     */
    // Keep advancing while held. A timeout is only a fallback for a stalled release.
    // Keyed only on the gesture counter: including isHolding restarted this loop on every
    // press/release flip, which dropped in-flight frames and made the orb missing more often.
    LaunchedEffect(holdSignal) {
        if (holdSignal == 0) return@LaunchedEffect
        // One owner / one effect: initialization cannot race the first UP.
        drawX = goal[0]
        drawY = goal[1]
        lastReleaseHandled[0] = 0
        releaseAwaitingCompletion[0] = 0
        pendingRelease[0] = 0
        roundedForHold[0] = -1
        introElapsed[0] = 0f
        releaseStartedAt[0] = 0L
        spring.startHold()
        wave.triggerPress(orbNow)
        releaseWave.reset()
        waveState = WaveState.NONE
        releaseWaveState = WaveState.NONE
        waveRunning = false
        scale = 0f
        alpha = 0f
        releaseProgress = 0f
        alive = true
        var last = 0L
        var loggedFrames = 0
        while (true) {
            val stillAnimating = runCatching {
                withFrameNanos { now ->
                    val dt = if (last == 0L) 0.016f
                    else ((now - last) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    last = now

                    // Follow damping is applied once, by the renderer's shared body physics.
                    drawX = goal[0]
                    drawY = goal[1]

                    introElapsed[0] += dt
                    val observedRelease = releaseNow
                    if (!holdingNow && observedRelease > lastReleaseHandled[0]) {
                        lastReleaseHandled[0] = observedRelease
                        pendingRelease[0] = observedRelease
                    }
                    val queuedRelease = pendingRelease[0]
                    // The round-back acknowledgement is the normal gate. The elapsed
                    // fallback prevents a missed callback from deadlocking the release
                    // (which would leave the sphere frozen and the panel waiting).
                    val roundReady = roundedForHold[0] == holdSignal || introElapsed[0] >= 0.8f
                    if (queuedRelease > 0 && introElapsed[0] >= MIN_INTRO_SECONDS && roundReady) {
                        pendingRelease[0] = 0
                        releaseAwaitingCompletion[0] = queuedRelease
                        releaseStartedAt[0] = android.os.SystemClock.uptimeMillis()
                        spring.startRelease()
                        releaseWave.triggerRelease(orbNow)
                        com.hyperboom.core.BoomLog.i("OrbTransition", "release start tick=$queuedRelease intro=${introElapsed[0]} scale=${spring.scale} alpha=${spring.alpha()} rounded=${roundedForHold[0] == holdSignal}")
                    }
                    val animationDt = OrbPanelHandoff.animationDelta(dt, spring.phase)
                    spring.step(animationDt)
                    // Accelerate both waves with the sphere on release, including any remaining press tail.
                    wave.step(animationDt, orbNow)
                    releaseWave.step(animationDt, orbNow)
                    scale = spring.scale
                    alpha = spring.alpha()
                    releaseProgress = spring.releaseProgress
                    waveState = if (wave.running()) WaveState(wave.front, wave.amp, wave.fade) else WaveState.NONE
                    releaseWaveState = if (releaseWave.running())
                        WaveState(releaseWave.front, releaseWave.amp, releaseWave.fade) else WaveState.NONE
                    waveRunning = wave.running() || releaseWave.running()

                    if (holdingNow && loggedFrames < 3) {
                        loggedFrames++
                        com.hyperboom.core.BoomLog.d(
                            "OrbLayer",
                            "holding frame: scale=$scale alpha=$alpha phase=${spring.phase} alive=$alive",
                        )
                    }

                    /*
                     * 退出条件必须把波纹算进去。
                     *
                     * 球的生命（spring）比波纹短：burstDur≈0.46s，waveDur≈0.62s。
                     * 以前这里只看 spring.isDone()，球一到点就把 alive 置 false、
                     * 整层 `if (!alive && !isHolding) return` 直接摘掉 ——
                     * 剩下那 0.16s 的波纹根本没机会画出来，看起来就是"卡住不动"。
                     */
                    if (!holdingNow && OrbPanelHandoff.shouldReveal(spring.phase, spring.releaseProgress)) {
                        /*
                         * Hand off AND stop painting immediately.
                         *
                         * The orb layer is the last child of the overlay root, i.e. it draws on
                         * top of the panel. Keeping it alive for the ripple tail meant the frozen
                         * backdrop texture (ripple sampling) was composited over the freshly
                         * appearing panel: a full-screen frozen frame that visibly stalls.
                         * Releasing the handoff tick synchronously closes the same-frame window
                         * where the panel appears before the layer hides.
                         */
                        scale = 0f
                        alpha = 0f
                        wave.reset()
                        releaseWave.reset()
                        waveState = WaveState.NONE
                        releaseWaveState = WaveState.NONE
                        waveRunning = false
                        alive = false
                        val completedTick = releaseAwaitingCompletion[0]
                        if (completedTick > 0) {
                            releaseAwaitingCompletion[0] = 0
                            com.hyperboom.core.BoomLog.i("OrbTransition", "panel overlap tick=$completedTick progress=${spring.releaseProgress}")
                            releaseFinishedNow(completedTick)
                        }
                    }
                    // Fallback stop path; the handoff above normally already yielded.
                    if (!holdingNow && alive && spring.isDone()) {
                        scale = 0f
                        alpha = 0f
                        if (!wave.running() && !releaseWave.running()) {
                            alive = false
                            waveRunning = false
                        }
                    }
                }
                true
            }.getOrElse {
                if (it is CancellationException) throw it
                com.hyperboom.core.BoomLog.w("OrbLayer", "frame loop failed, aborting", it)
                false
            }

            if (!stillAnimating) {
                /* 推进出过错：收干净，不留半死状态 */
                alive = false
                scale = 0f
                alpha = 0f
                waveRunning = false
                wave.reset()
                releaseWave.reset()
                releaseWaveState = WaveState.NONE
                val abortedTick = releaseAwaitingCompletion[0]
                if (abortedTick > 0) {
                    releaseAwaitingCompletion[0] = 0
                    releaseFinishedNow(abortedTick)
                }
                break
            }

            val elapsed = if (releaseStartedAt[0] > 0L)
                android.os.SystemClock.uptimeMillis() - releaseStartedAt[0] else 0L
            if (!holdingNow && elapsed > MAX_RELEASE_MS) {
                com.hyperboom.core.BoomLog.w(
                    "OrbLayer",
                    "release loop timed out after ${elapsed}ms " +
                        "(holding=$isHolding alive=$alive) — forcing stop",
                )
                alive = false
                scale = 0f
                alpha = 0f
                waveRunning = false
                wave.reset()
                releaseWave.reset()
                releaseWaveState = WaveState.NONE
                val abortedTick = releaseAwaitingCompletion[0]
                if (abortedTick > 0) {
                    releaseAwaitingCompletion[0] = 0
                    releaseFinishedNow(abortedTick)
                }
                break
            }

            // holdingNow is the live state. Captured isHolding could remain true forever
            // inside this gesture-keyed effect and keep scheduling frames AFTER handoff.
            if (!OrbFrameLifetime.shouldContinue(holdingNow, alive, wave.running(), releaseWave.running())) {
                com.hyperboom.core.BoomLog.d("OrbLayer", "frame loop stopped hold=$holdSignal")
                break
            }
        }
    }

    /*
     * 只要还活着就交给子组件画。
     *
     * 以前这里是 `if (!alive || scale <= 0.001f || alpha <= 0.003f) return`，
     * 结果开局那一两帧 scale≈0 时整棵子树被跳过 —— 一旦帧循环因为
     * 窗口不可见而没及时推进，就会**永远**停在 scale=0，球再也不出现。
     * 宁可传一个极小的 scale 让下层自己判"太小就不画"，
     * 也不要在这里把整层摘掉。
     */
    /*
     * 球已经淡出但波纹还在跑时，这一层不能摘 —— 摘了波纹就没了。
     * 波纹本身是有限时长的（waveDur ≤ 1.2s），并不会让这层长期挂着。
     */
    // Not alive means the panel has taken over; never draw a stale frame on top of it.
    if (!alive && !isHolding) return

    Box(modifier = Modifier.fillMaxSize()) {
        LiquidGlassOrb(
            /* 液态玻璃按屏幕坐标采样，所以这里补回窗口原点 */
            targetX = drawX + windowOrigin.first,
            targetY = drawY + windowOrigin.second,
            scale = scale,
            alpha = alpha,
            dim = 1f,
            backdrop = backdrop,
            wave = waveState,
            releaseWave = releaseWaveState,
            waveActive = waveRunning,
            orbParams = orb,
            isHolding = isHolding,
            gestureKey = holdSignal,
            onRoundComplete = { roundedForHold[0] = holdSignal },
            releaseProgress = releaseProgress,
            screenShift = Offset(
                windowOrigin.first.toFloat(),
                windowOrigin.second.toFloat(),
            ),
        )

    }
}
