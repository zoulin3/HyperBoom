package com.hyperboom.touch

import android.os.Handler
import android.os.Looper
import com.hyperboom.core.BoomLog
import com.hyperboom.core.DebugTrace
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 触摸事件旁路监听（root 读 evdev）。
 *
 * ## 为什么不用悬浮球
 * 悬浮球要"先拖到目标位置再炸"，触点与实际手指位置脱节。
 * 这里直接读内核触摸事件，拿到手指按下那一刻的原始坐标，
 * 因此「长按哪里就在哪里炸开」是天然的。
 *
 * ## 旁路，不拦截
 * 只读、不消费事件。系统的点击/长按/滚动照常工作，不与宿主 App 抢事件。
 *
 * ## 省电
 * 全程零轮询：空闲时只有一个 `cat` 阻塞在 `read()` 上；
 * 长按判定用一次性 `postDelayed`，抬手立即取消。
 *
 * ## 实测踩过的三个坑（都已修）
 * 1. **长按计时必须在按下瞬间重新读取时长**
 *    曾经把 `postDelayed(longPressMs)` 读成实例字段的旧值，
 *    用户在设置里改完时长后要重启服务才生效。
 * 2. **每轮手势必须完整复位**
 *    `endTouch` 早期有一条提前 return 的分支没复位 `downAt`，
 *    导致第二轮按下时 `downAt != 0` 被当成"已经在按"而直接跳过——
 *    但延时任务仍然残留，于是第二次长按**一按下就立刻触发**。
 *    现在无论走哪条分支都统一复位，并显式移除待执行任务。
 * 3. **`ACTION_UP` 之后系统可能补发 TRACKING_ID=-1**
 *    重复进入 `endTouch`，若不复位干净会污染下一轮。
 */
class TouchMonitor(
    private val listener: Listener,
) {

    interface Listener {
        fun onPressDown(x: Float, y: Float)
        fun onPointerCountChanged(count: Int) {}
        fun onLongPress(x: Float, y: Float)

        /**
         * 本次长按的**触点尺寸**（内核 ABS_MT_TOUCH_MAJOR 原始值）。
         *
         * 服务侧用它区分拇指肚与指尖。默认返回 0（= 未知），
         * 这样不实现也不会影响既有行为。
         *
         * 为什么不放进 onLongPress 的参数：接口改动会波及所有实现，
         * 而需要的只是"读一下当前值"，独立方法更轻。
         */
        fun currentTouchMajor(): Float = 0f
        fun onLongPressDrag(x: Float, y: Float)
        fun onLongPressUp(x: Float, y: Float, startX: Float, startY: Float)
        fun onPressCancel()
    }

    companion object {
        /** 浮层标志最多可信这么久；超过就是状态没清干净，不能再屏蔽判定。 */
        private const val OVERLAY_STALE_MS = 20_000L

        // arm64 struct input_event: timeval(16) + type(2) + code(2) + value(4)
        private const val EVENT_SIZE = 24
        private const val EV_SYN = 0
        private const val EV_KEY = 1
        private const val EV_ABS = 3
        private const val SYN_REPORT = 0
        private const val BTN_TOUCH = 0x14a
        private const val ABS_X = 0x00
        private const val ABS_Y = 0x01
        private const val ABS_MT_SLOT = 0x2f

        /**
         * 触点**长轴尺寸**（内核原始值）。
         *
         * ## 为什么必须从这里拿
         * Android 的 InputDispatcher 默认**不向应用分发触摸面积**：
         * `dumpsys input` 里能看到 `mInputDispatcherMajor: false`，
         * 所以应用层 `MotionEvent.getMajorRadius()` 永远返回 0 ——
         * 无论用什么 hook 都一样，这是系统级限制。
         *
         * 但内核 evdev 层是有真实值的（`ABS_MT_TOUCH_MAJOR`，
         * 本机能力范围 0..3053）。root 直接读事件节点就能拿到，
         * 这是唯一可靠的触点面积来源。
         */
        private const val ABS_MT_TOUCH_MAJOR = 0x30

        /** 触点**宽度**，部分设备只上报这个而不上报 TOUCH_MAJOR。 */
        private const val ABS_MT_WIDTH_MAJOR = 0x32

        private const val ABS_MT_POSITION_X = 0x35
        private const val ABS_MT_POSITION_Y = 0x36
        private const val ABS_MT_TRACKING_ID = 0x39
    }

    @Volatile var screenWidth = 0
    @Volatile var screenHeight = 0
    @Volatile var absXMax = 0
    @Volatile var absYMax = 0

    /**
     * 当前屏幕旋转方向（`Display.getRotation()` 的 0/1/2/3）。
     *
     * ## 为什么是 provider 而不是字段
     *
     * 旋转随时会变，缓存住就会在用户转屏后一直用旧方向。
     * 每次映射现读一次，代价只是一次 getter。
     *
     * evdev 坐标是**硬件固定方向**，不随旋转变；屏幕坐标系会变，
     * 所以必须按当前 rotation 换算（见 [GestureMath.mapRawPoint]）。
     */
    @Volatile var rotationProvider: () -> Int = { 0 }
    /**
     * 长按时长（毫秒）。
     *
     * ## 为什么是 provider 而不是字段
     * 用户报"长按时长配置没用"。根因：旧实现靠 `BoomRunService.refresh()`
     * 把新时长推给监听器，而 refresh 走 `startService`，
     * 在后台/被限制时**静默失败**，于是一直用旧值。
     * 改成每次按下时现读 Prefs —— 改完设置下一按就生效，零 IPC。
     */
    @Volatile var longPressProvider: () -> Int = { 2500 }

    /** 兼容旧调用点：等价于设置 provider。 */
    var longPressMs: Int
        get() = longPressProvider()
        set(value) { longPressProvider = { value } }

    @Volatile var slopProvider: () -> Int = { 60 }
    @Volatile var slopPx = 24
    /**
     * 是否暂时屏蔽判定。
     *
     * 只应在**面板展开中**返回 true。历史实现直接用 `overlayVisible`，
     * 一旦某个异常路径没把该标志清掉，判定就永久失效 ——
     * 用户看到的就是"弹窗有时候弹不出来"。
     * 这里额外加时间看门狗：超过 [OVERLAY_STALE_MS] 一律视为已失效。
     */
    @Volatile var blocked: () -> Boolean = { false }

    private val running = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var process: Process? = null
    private var readThread: Thread? = null

    private val lock = Any()

    // evdev 解析态
    private var slot = 0
    private var trackingId = -1

    /**
     * 当前仍按在屏幕上的所有触点（按 slot 记录 trackingId，-1 表示该 slot 空闲）。
     *
     * ## 为什么必须跟踪多指
     * 旧实现只认 `slot == 0`，任何 `slot != 0` 的事件直接 return。
     * 于是第二根手指点击（用户用另一只手指点选区外以取消选择）完全不进状态机：
     * 选区被点掉了，我们的 `held` 仍然报 true —— 日志里
     * `cleared=true held=true` 那行就是这么来的。
     *
     * 两段式接管要用"手指是否还按着"做判据，这个值必须是**全局**的
     * （任一指头还在按就算按着），不能只看第一根。
     */
    private val activeSlots = HashMap<Int, Int>()

    /** 是否还有任意手指按在屏幕上。 */
    fun anyFingerDownNow(): Boolean = synchronized(lock) { activeSlots.isNotEmpty() }

    /** 本帧内出现过的"按下/抬手"意图，等 SYN_REPORT 统一提交。 */
    private var pendingDown = false
    private var pendingUp = false

    @Volatile private var rawX = 0
    @Volatile private var rawY = 0

    /** event-error rate limit state, see onEventError(). */
    private var lastEventErrorAt = 0L
    private var eventErrorCount = 0

    /**
     * 当前触点的**尺寸**（ABS_MT_TOUCH_MAJOR 原始值）。
     *
     * 用于区分"拇指肚大面积按压"和"指尖小面积点按"。
     * 只有 root 读 evdev 这条路能拿到（应用层 API 永远返回 0，
     * 见 [ABS_MT_TOUCH_MAJOR] 的注释）。
     */
    @Volatile private var touchMajor = 0f

    /** 按下时刻的触点尺寸，供长按判定使用。 */
    @Volatile private var downTouchMajor = 0f

    // 手势态
    private var downAt = 0L
    private var downRawX = 0
    private var downRawY = 0
    private var maxDistance = 0f
    private var longPressFired = false
    private var longPressScreenX = 0f
    private var longPressScreenY = 0f

    private val longPressRunnable = Runnable {
        var fireX = 0f
        var fireY = 0f
        val shouldFire = synchronized(lock) {
            if (downAt == 0L || longPressFired) return@synchronized false
            longPressFired = true
            val p = mapLocked(downRawX, downRawY)
            longPressScreenX = p.first
            longPressScreenY = p.second
            fireX = p.first
            fireY = p.second
            true
        }
        if (shouldFire) {
            BoomLog.i("Touch", "long press @ ${fireX.toInt()},${fireY.toInt()}")
            runCatching { listener.onLongPress(fireX, fireY) }
        }
    }

    /** 当前监听使用的设备节点，供自愈重连复用。 */
    @Volatile private var devicePath: String? = null

    fun start(devicePath: String): Boolean {
        if (running.get()) return true
        stopped = false
        reconnectAttempt = 0
        this.devicePath = devicePath
        return startInternal(devicePath)
    }

    /** 真正拉起 cat 与读取线程。start() 与自愈重连共用这一份实现。 */
    private fun startInternal(devicePath: String): Boolean {
        running.set(true)
        val proc = try {
            ProcessBuilder(com.hyperboom.core.RootShell.suPath(), "-c", "exec cat $devicePath")
                .start()
                .also { process = it }
        } catch (t: Throwable) {
            BoomLog.e("Touch", "spawn cat failed", t)
            running.set(false)
            return false
        }

        Thread {
            runCatching {
                proc.errorStream.bufferedReader().forEachLine {
                    if (it.isNotBlank()) BoomLog.w("Touch", "stderr: $it")
                }
            }
        }.apply { isDaemon = true; name = "boom-touch-err" }.start()

        readThread = Thread({ readLoop(proc) }, "boom-touch-read").apply {
            isDaemon = true
            start()
        }
        BoomLog.i("Touch", "monitor started on $devicePath")
        return true
    }

    /**
     * 监听是否**真的**还活着。
     *
     * ## 为什么不能只看 BoomeState.monitorRunning
     * 那个标志只是内存里的布尔量。以下三种情况都会让它与实际脱节：
     * 1. `su -c cat /dev/input/eventN` 子进程被系统回收，但标志还是 true；
     * 2. `readLoop` 在异常分支里 `running.set(false)` 之前就被打断；
     * 3. 服务进程被杀后重启，标志回到 false 而用户以为"已经开好了"。
     *
     * 判据：`running` 为 true **且** `cat` 进程仍然存活。
     * Process.isAlive 在进程已被回收时返回 false，正好用来兜住第 1 种。
     */
    fun isAlive(): Boolean {
        if (!running.get()) return false
        val proc = process ?: return false
        return runCatching { proc.isAlive }.getOrDefault(false)
    }

    fun stop() {
        /* 先立"主动停止"，否则流结束会触发自愈重连。 */
        stopped = true
        mainHandler.removeCallbacks(reconnectRunnable)
        running.set(false)
        mainHandler.removeCallbacks(longPressRunnable)
        runCatching { process?.destroyForcibly() }
        process = null
        readThread = null
        resetGesture()
        BoomeState.reset()
        BoomLog.i("Touch", "monitor stopped")
    }

    /** 更新时长与容差；下一轮手势立刻生效（计时器在按下时才读取）。 */
    fun updateTiming(longPress: Int, slop: Int) {
        longPressMs = longPress
        slopPx = slop
        BoomLog.d("Touch", "timing = ${longPress}ms / ${slop}px")
    }

    /** 统一复位所有手势状态，任何出口都必须调用。 */
    private fun resetGesture() {
        mainHandler.removeCallbacks(longPressRunnable)
        synchronized(lock) {
            downAt = 0L
            longPressFired = false
            maxDistance = 0f
            longPressScreenX = 0f
            longPressScreenY = 0f
        }
    }

    private fun readLoop(proc: Process) {
        val input = proc.inputStream
        val buffer = ByteArray(EVENT_SIZE)
        var pending = 0
        try {
            while (running.get()) {
                val read = input.read(buffer, pending, EVENT_SIZE - pending)
                if (read <= 0) break
                pending += read
                if (pending < EVENT_SIZE) continue
                pending = 0
                val type = le16(buffer, 16)
                val code = le16(buffer, 18)
                val value = le32(buffer, 20)
                if (type !in 0..0x1f || code > 0x3ff) continue
                /*
                 * 单条事件处理绝不能拖垮整条监听链路。
                 *
                 * ## 为什么必须在这里兜住
                 * 旧实现把 handleEvent 直接暴露在外层 try 里，于是任何一处
                 * 内部异常（格式化、越界、并发修改……）都会跳出 while：
                 * 读取线程结束、cat 变成没人读的孤儿进程，
                 * 长按监听从此永久失效且毫无提示 ——
                 * 用户体感是"刚打开能用，点几下之后就再也不响了"。
                 *
                 * 触摸是流式数据，丢一条不影响下一条，
                 * 所以按事件粒度兜异常并继续读才是正确的降级方式。
                 */
                runCatching { handleEvent(type, code, value) }
                    .onFailure { onEventError(it) }
            }
        } catch (t: Throwable) {
            if (running.get()) BoomLog.e("Touch", "read loop ended", t)
        } finally {
            /*
             * 无论怎么退出都主动回收 cat 子进程。
             * 旧实现只置 running=false，进程留着却没人读 fd，
             * 反复重连会越攒越多 root 子进程。
             */
            runCatching { proc.destroyForcibly() }
            if (running.get()) {
                BoomLog.w("Touch", "evdev stream closed")
                running.set(false)
                BoomeState.monitorRunning = false
                scheduleReconnect()
            }
        }
    }

    /**
     * 断线自愈：读取流意外结束时自动重连。
     *
     * ## 为什么不靠服务侧巡检
     * 服务侧的 isAlive() 只在 startInForeground / 亮屏时才跑一次，
     * 用户可能长时间停留在同一个应用里不动 ——
     * 这期间监听死了也没人发现，看起来就是"长按突然不管用了"。
     *
     * 这里在流结束点直接安排重连，用指数退避避免设备被拔掉时疯狂重试。
     */
    /**
     * **主动停止**标志。
     *
     * 必须和 running 分开：流意外结束时 running 也会变 false，
     * 只靠 running 判断的话，自愈重连会被自己刚设的状态立刻挡掉。
     * 只有 stop() 会把它置 true，代表"不要再连了"。
     */
    @Volatile private var stopped = false

    private var reconnectAttempt = 0

    private val reconnectRunnable = Runnable {
        val path = devicePath
        if (path == null || stopped) return@Runnable
        if (running.get()) return@Runnable
        val ok = runCatching { startInternal(path) }.getOrDefault(false)
        if (ok) {
            reconnectAttempt = 0
            BoomeState.monitorRunning = true
            BoomLog.i("Touch", "reconnected to $path")
            DebugTrace.event("TOUCH", "reconnected to $path")
        } else {
            reconnectAttempt++
            scheduleReconnect()
        }
    }

    private fun scheduleReconnect() {
        if (devicePath == null || stopped) return
        val delay = (500L shl reconnectAttempt.coerceAtMost(4)).coerceAtMost(8000L)
        mainHandler.removeCallbacks(reconnectRunnable)
        mainHandler.postDelayed(reconnectRunnable, delay)
        BoomLog.w("Touch", "stream closed, reconnect in ${delay}ms (attempt=$reconnectAttempt)")
        DebugTrace.event("TOUCH", "stream closed -> reconnect in ${delay}ms attempt=$reconnectAttempt")
    }

    /**
     * 事件处理异常的限频记录。
     *
     * 坏事件可能每帧都来，逐条打栈会把日志和磁盘刷爆，
     * 所以按秒合并成一行，并带上这一秒内的次数。
     */
    private fun onEventError(t: Throwable) {
        val now = System.currentTimeMillis()
        eventErrorCount++
        if (now - lastEventErrorAt < 1000L) return
        lastEventErrorAt = now
        val n = eventErrorCount
        eventErrorCount = 0
        BoomLog.e("Touch", "event handling failed (x$n), loop continues", t)
        DebugTrace.event(
            "TOUCH",
            "event error x$n: ${t.javaClass.simpleName}: ${t.message}",
        )
    }

    /**
     * 处理一条 evdev 事件。
     *
     * ## 为什么按下/抬手要延迟到 SYN_REPORT
     * 内核上报一次触摸帧的顺序是：
     *   ABS_MT_SLOT → ABS_MT_TRACKING_ID → ABS_MT_POSITION_X → ABS_MT_POSITION_Y → SYN_REPORT
     *
     * 也就是 **坐标在 TRACKING_ID 之后才到**。
     * 旧实现一收到 `TRACKING_ID >= 0` 就立刻 `beginTouch()`，
     * 此时 rawX/rawY 还是**上一次手势**留下的值 —— 于是：
     * - 长按位置算错（"点的地方和炸开的地方不一样"）；
     * - 若上次手势结束点刚好在屏幕边缘，容差判定与坐标都会失真，
     *   下一次长按时好时坏（"有时可以有时不行"）。
     *
     * 修法：帧内只记"想按下/想抬手"，等 SYN_REPORT 把整帧收全了再真正执行。
     */
    private fun handleEvent(type: Int, code: Int, value: Int) {
        when (type) {
            EV_ABS -> when (code) {
                ABS_MT_SLOT -> slot = value
                ABS_MT_TRACKING_ID -> {
                    /*
                     * 先维护"全指集合"，再决定要不要走主指逻辑。
                     *
                     * 集合必须对所有 slot 生效：两段式接管判断的是
                     * "还有没有手指按着"，而不是"第一根手指还按着"。
                     */
                    if (value >= 0) {
                        activeSlots[slot] = value
                    } else {
                        activeSlots.remove(slot)
                    }
                    /* 主指（slot 0）之外的手指只更新集合，不参与长按判定。 */
                    if (slot != 0) return
                    if (value >= 0) {
                        trackingId = value
                        // 不立刻按下，等本帧坐标到齐。
                        pendingDown = true
                    } else {
                        trackingId = -1
                        pendingUp = true
                    }
                }
                ABS_MT_POSITION_X -> if (slot == 0) rawX = value
                ABS_MT_POSITION_Y -> if (slot == 0) rawY = value
                ABS_MT_TOUCH_MAJOR -> if (slot == 0) touchMajor = value.toFloat()
                ABS_MT_WIDTH_MAJOR -> if (slot == 0) {
                    /* 只有设备不上报 TOUCH_MAJOR 时才用宽度兜底。 */
                    if (touchMajor == 0f) touchMajor = value.toFloat()
                }
                ABS_X -> if (trackingId < 0) rawX = value
                ABS_Y -> if (trackingId < 0) rawY = value
            }

            EV_KEY -> if (code == BTN_TOUCH) {
                /*
                 * BTN_TOUCH 是"屏幕上有没有任何触点"的聚合信号。
                 * 它归零时所有手指都离开了，集合必须一并清空 ——
                 * 否则个别设备不发 TRACKING_ID=-1 时会残留脏状态，
                 * 让 held 永远为 true。
                 */
                if (value == 0) synchronized(lock) { activeSlots.clear() }
                // 同样等 SYN_REPORT 统一提交，避免和 TRACKING_ID 重复触发。
                if (value == 1) pendingDown = true else pendingUp = true
            }

            EV_SYN -> if (code == SYN_REPORT) onSynReport()
        }
    }

    /** 当前触点的内核尺寸值（供 Listener 查询）。 */
    fun touchMajorNow(): Float = downTouchMajor

    /**
     * 本次按压过程中的**最大位移**（px）。
     *
     * ## 这就是"抖动"判据
     * 拇指肚接触面积大、重心稳，按下后手指几乎不动 → 位移很小；
     * 指尖接触点小，按下的瞬间着力点容易偏移 → 位移明显偏大。
     *
     * 本机触摸屏**不上报触点面积**（已实测：ABS_MT_TOUCH_MAJOR 事件 0 次），
     * 所以用这个物理上确实存在的差异来区分拇指肚与指尖。
     */
    fun maxDistanceNow(): Float = maxDistance

    /**
     * 本次按压已经持续的时长（ms）。
     *
     * 长按触发时它自然 ≥ 触发阈值；用户希望"拇指按得更久才炸"时，
     * 可以在这里再叠加一个**更长的**时长门槛。
     */
    fun heldMsNow(): Long {
        if (downAt == 0L) return 0L
        return System.nanoTime() / 1_000_000 - downAt
    }

    private fun beginTouch() {
        var sx = 0f
        var sy = 0f
        // 关键：每次按下都现读时长与容差（用户可能刚改过设置）
        val timeout = longPressProvider().coerceIn(120, 8000).toLong()

        val started = synchronized(lock) {
            if (downAt != 0L) return@synchronized false
            if (blocked()) return@synchronized false
            downAt = System.nanoTime() / 1_000_000
            downRawX = rawX
            downRawY = rawY
            /*
             * 记录**按下瞬间**的触点尺寸。
             *
             * 必须在 DOWN 时抓：手指按稳后 TOUCH_MAJOR 会回落，
             * 到长按触发时再读就变成更小的值，判断会偏"指尖"。
             */
            downTouchMajor = touchMajor
            maxDistance = 0f
            longPressFired = false
            val p = mapLocked(downRawX, downRawY)
            sx = p.first
            sy = p.second
            true
        }
        if (!started) return

        val x = sx
        val y = sy
        // 先清掉可能的残留任务，再挂新的 —— 防止上一轮的计时器把这一轮提前触发。
        mainHandler.removeCallbacks(longPressRunnable)
        mainHandler.postDelayed(longPressRunnable, timeout)
        mainHandler.post { runCatching { listener.onPressDown(x, y) } }
        BoomLog.d("Touch", "down @ ${x.toInt()},${y.toInt()} timeout=${timeout}ms")
        DebugTrace.event(
            "TOUCH",
            "down raw=(${downRawX},${downRawY}) screen=(${x.toInt()},${y.toInt()}) " +
                "major=${downTouchMajor.toInt()} timeout=${timeout}ms " +
                "scale=(${"%.3f".format(xScaleLocked())},${"%.3f".format(yScaleLocked())})",
        )
    }

    private var reportedPointerCount = -1

    private fun onSynReport() {
        val count = synchronized(lock) { activeSlots.size }
        if (count != reportedPointerCount) {
            reportedPointerCount = count
            mainHandler.post { runCatching { listener.onPointerCountChanged(count) } }
        }
        // 先把本帧攒下的按下/抬手意图提交。此时坐标已经收全，可以安全取用。
        val doDown = pendingDown
        val doUp = pendingUp
        pendingDown = false
        pendingUp = false
        if (doDown) beginTouch()
        if (doUp) endTouch()
        if (doDown || doUp) {
            // 这一帧只用于起止，不再参与位移判定。
            return
        }

        var cancel = false
        var dragX = 0f
        var dragY = 0f
        var isDrag = false

        synchronized(lock) {
            if (downAt == 0L) return
            val movedX = (rawX - downRawX).toFloat() * xScaleLocked()
            val movedY = (rawY - downRawY).toFloat() * yScaleLocked()
            val moved = kotlin.math.hypot(movedX, movedY)
            if (moved > maxDistance) maxDistance = moved

            if (!longPressFired) {
                if (maxDistance > slopProvider()) {
                    downAt = 0L
                    cancel = true
                }
            } else {
                val p = mapLocked(rawX, rawY)
                dragX = p.first
                dragY = p.second
                isDrag = true
            }
        }

        if (cancel) {
            mainHandler.removeCallbacks(longPressRunnable)
            mainHandler.post { runCatching { listener.onPressCancel() } }
            DebugTrace.event(
                "TOUCH",
                "move->cancel moved=${"%.1f".format(maxDistance)}px > slop=${"%.1f".format(slopProvider().toFloat())}px " +
                    "raw=(${rawX},${rawY})",
            )
            return
        }
        if (isDrag) {
            /*
             * 拖动事件**合并投递**，不是每帧 post 一个。
             *
             * ## 用户报的"拖识别球很卡"
             * evdev 一个 SYN 就是一帧，这台机 120~240Hz。以前每帧
             * `mainHandler.post { onLongPressDrag(...) }` —— 主线程稍忙一点，
             * 队列里就堆几十个 Runnable，每个都带一次 Compose 状态写，
             * 球于是一顿一顿地"追"手指。
             *
             * 现在只保留**最新坐标**：已经有一个待执行的投递时，
             * 后续事件只更新字段、不再入队。执行时读到的永远是最新位置，
             * 中间那些已经过时的帧直接丢掉 —— 手感立刻变成连续的。
             */
            dragPendingX = dragX
            dragPendingY = dragY
            if (dragQueued.compareAndSet(false, true)) {
                mainHandler.post(dragDispatch)
            }
        }
    }

    /** 待投递的最新拖动坐标（由 evdev 线程写、主线程读）。 */
    @Volatile
    private var dragPendingX = 0f

    @Volatile
    private var dragPendingY = 0f

    /** 是否已经有一个待执行的 [dragDispatch]，保证队列里最多一个。 */
    private val dragQueued = java.util.concurrent.atomic.AtomicBoolean(false)

    private val dragDispatch = Runnable {
        dragQueued.set(false)
        runCatching { listener.onLongPressDrag(dragPendingX, dragPendingY) }
    }

    /**
     * 抬手。**所有分支都复位**，这是"第二次秒炸"的修复点。
     */
    private fun endTouch() {
        var cancel = false
        var fired = false
        var upX = 0f
        var upY = 0f
        var startX = 0f
        var startY = 0f
        var wasDown = false

        synchronized(lock) {
            wasDown = downAt != 0L
            if (wasDown) {
                if (longPressFired) {
                    fired = true
                    val p = mapLocked(rawX, rawY)
                    upX = p.first
                    upY = p.second
                    startX = longPressScreenX
                    startY = longPressScreenY
                } else {
                    cancel = true
                }
            }
            // 无条件复位，不因为 wasDown==false 就跳过。
            downAt = 0L
            longPressFired = false
            trackingId = -1
            maxDistance = 0f
        }
        // 无论是否触发过，都清掉待执行的长按任务。
        mainHandler.removeCallbacks(longPressRunnable)

        // 同一次抬手可能被 BTN_TOUCH=0 与 TRACKING_ID=-1 连续触发两次：
        // 第一次已复位 downAt，第二次 wasDown==false。这种情况**什么都不做**，
        // 否则会补发一个 onPressCancel，把刚刚触发的长按撤销掉
        // —— 这就是"有时能触发有时不行"的一个来源。
        if (!wasDown) return

        DebugTrace.event(
            "TOUCH",
            "up fired=$fired cancel=$cancel up=(${upX.toInt()},${upY.toInt()}) " +
                "start=(${startX.toInt()},${startY.toInt()})",
        )

        if (fired) {
            mainHandler.post { runCatching { listener.onLongPressUp(upX, upY, startX, startY) } }
        } else if (cancel) {
            mainHandler.post { runCatching { listener.onPressCancel() } }
        }
    }

    /** 原始 x 轴 → 屏幕的线性比例（不含旋转，只用于日志展示）。 */
    private fun xScaleLocked(): Float =
        if (absXMax > 0 && screenWidth > 0) screenWidth.toFloat() / absXMax else 1f

    /** 原始 y 轴 → 屏幕的线性比例（不含旋转，只用于日志展示）。 */
    private fun yScaleLocked(): Float =
        if (absYMax > 0 && screenHeight > 0) screenHeight.toFloat() / absYMax else 1f

    /**
     * 原始坐标 → 屏幕坐标，**含旋转换算**。
     *
     * ## 为什么不能再只是线性缩放
     *
     * `screenWidth/screenHeight` 是**未旋转**的物理尺寸（1280×2772）。
     * 横屏时系统的屏幕坐标系是 2772×1280，而 evdev 的坐标轴不变，
     * 纯线性缩放会把长按点整个搬到错误的一侧（差一次 90°）。
     *
     * 换算交给 [GestureMath.mapRawPoint]，这里只负责把当前旋转读进来。
     * `absXMax/absYMax` 与物理尺寸的对应关系**不随旋转变化**，
     * 所以不能在旋转时交换这两个值。
     */
    private fun mapLocked(rx: Int, ry: Int): Pair<Float, Float> {
        val w = screenWidth.takeIf { it > 0 } ?: 1080
        val h = screenHeight.takeIf { it > 0 } ?: 2400
        val rotation = runCatching { rotationProvider() }.getOrDefault(0)
        val p = GestureMath.mapRawPoint(
            rawX = rx.toFloat(),
            rawY = ry.toFloat(),
            rawMaxX = absXMax,
            rawMaxY = absYMax,
            physicalW = w,
            physicalH = h,
            rotation = rotation,
        )
        /*
         * 夹取范围要按**当前旋转**后的可见区域算，
         * 否则横屏时 y 会被夹到竖屏高度（1280 以上全被压扁）。
         */
        val maxX = if (rotation == 1 || rotation == 3) h.toFloat() else w.toFloat()
        val maxY = if (rotation == 1 || rotation == 3) w.toFloat() else h.toFloat()
        return p[0].coerceIn(0f, maxX) to p[1].coerceIn(0f, maxY)
    }

    private fun le16(b: ByteArray, offset: Int): Int =
        (b[offset].toInt() and 0xFF) or ((b[offset + 1].toInt() and 0xFF) shl 8)

    private fun le32(b: ByteArray, offset: Int): Int =
        (b[offset].toInt() and 0xFF) or
            ((b[offset + 1].toInt() and 0xFF) shl 8) or
            ((b[offset + 2].toInt() and 0xFF) shl 16) or
            ((b[offset + 3].toInt() and 0xFF) shl 24)
}

/** 供服务与 UI 共享的轻量运行态。 */
object BoomeState {
    @Volatile var monitorRunning: Boolean = false
    @Volatile var touchDevice: String? = null
    @Volatile var overlayVisible: Boolean = false
    @Volatile var lastTriggerAt: Long = 0L
    @Volatile var lastTriggerText: String = ""
    @Volatile var lastTriggerSource: String? = null
    @Volatile var lastTriggerPackage: String? = null

    /** 光晕出现的时刻：用于保证光晕至少展示 HALO_DURATION_MS。 */
    @Volatile var lastHaloAt: Long = 0L

    /** 最近一次触发点：图片卡「识别文字」重跑 OCR 要用回同一处。 */
    @Volatile var lastTriggerX: Float = 0f
    @Volatile var lastTriggerY: Float = 0f

    fun reset() {
        monitorRunning = false
        overlayVisible = false
    }
}
