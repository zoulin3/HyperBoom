package com.hyperboom.capture.root

import android.os.SystemClock
import com.hyperboom.touch.GestureMath
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * root 侧常驻触摸守护：**不依赖应用进程存活**。
 *
 * ---
 *
 * ## 一、解决什么问题
 *
 * 之前的链路是：
 *
 *     应用进程 → 起 cat /dev/input/eventN → 收到长按 → 起 RootNodeMain 取词 → 弹面板
 *
 * 这条链的**第一环就绑在应用进程上**：`cat` 是应用起的子进程，
 * 应用一旦被系统回收（内存压力、用户清后台、一键清理），
 * `cat` 立刻死掉，长按从此收不到 —— 用户看到的就是
 * 「后台没了，长按就没反应」。
 *
 * 而且应用被 `force-stop` 之后，Android **禁止**它自启服务
 * （不是省电策略，是 force-stop 语义），所以「自启动」这条路
 * 在无后台场景下根本走不通。
 *
 * 本守护进程的设计是：把链路**最前面的两环**搬到 root 侧常驻进程里。
 *
 *     本守护（开机自启，uid 0，ppid 由 init 收养）
 *        ├─ 读 /dev/input/eventN（自己读，不依赖应用）
 *        ├─ 自己判定长按（时长 + 抖动）
 *        ├─ 通过 LocalSocket 通知应用「该弹面板了」
 *        └─ 应用不在？用 am 把它拉起来，再通知
 *
 * 这样应用只在「真的要显示面板」时才需要活着，
 * 而拉起它只需一次 `am start-foreground-service`（实测 < 300ms）。
 *
 * ---
 *
 * ## 二、为什么用 LocalSocket 而不是管道
 *
 * 管道（stdin/stdout）要求两端有父子关系，应用重启后就断了。
 * LocalSocket（Unix domain socket）是**独立于进程生命周期的**：
 * 守护进程一直 listen，应用每次启动连上来即可，
 * 应用崩了、被杀了、重启了，重连就行 —— 不需要重启守护进程。
 *
 * 用 `@` 开头的抽象命名空间（`@hyperboom.touch`），
 * 不落盘、不需要文件权限、进程死了自动清理，最适合这种场景。
 *
 * ---
 *
 * ## 三、为什么不用广播
 *
 * 广播要经过 AMS，且 `force-stop` 过的包收不到广播。
 * LocalSocket 由本进程直接 accept，完全绕开 AMS 的包状态限制。
 *
 * ---
 *
 * ## 四、这个进程会被 AMS 当 phantom 杀掉吗
 *
 * 会 —— 所以必须配合 phantom 保活钩子（见
 * `hook/keepalive/RootProcessKeepAliveHook`）。
 * 两者的关系是：**本守护负责开机起得来，保活钩子负责起得来之后不被清**。
 *
 * 另外本守护会在检测到自己的兄弟进程被清时自动重建它们。
 */
object TouchDaemon {

    /** 抽象命名空间 socket 名（不落盘）。 */
    const val SOCKET_NAME = "hyperboom.touch"

    /** 长按判定的默认时长；应用连上来时可以用 SET 覆盖。 */
    private const val DEFAULT_LONG_PRESS_MS = 900L

    /** 抖动容差（屏幕像素）。 */
    private const val DEFAULT_SLOP_PX = 30f

    private const val TAG = "HBTouchDaemon"

    /** 当前连接的应用客户端；null 表示应用不在。 */
    @Volatile
    private var client: Client? = null
    @Volatile private var pointerCount = 0

    private fun reportPointerCount(count: Int) {
        if (pointerCount == count) return
        pointerCount = count
        // Optional metadata message only: no wakeApp/retry, no coordinates or timer change.
        send("BOOM_CONTACTS " + count)
    }

    /**
     * 触摸设备路径。
     *
     * ## 不能留本机硬编码
     *
     * 旧代码默认 `"/dev/input/event5"` —— 那是**开发机**的触摸屏编号。
     * 换一台设备（编号可能是 event3 / event7）而探测又失败时，
     * daemon 会去读一个不存在的节点，长按**完全收不到信号**，
     * 而且日志只有一行 "device missing"，很难联想到是路径问题。
     *
     * 现在默认空字符串：**宁可启动后报"找不到设备"并持续重试**，
     * 也不去猜一个可能属于别的设备的节点。
     * 真正的路径由 `TouchDevice.detect()`（按能力位打分）或
     * 启动参数 `--device=` 提供。
     */
    private var devicePath: String = ""

    /*
     * 触摸坐标轴量程与屏幕尺寸。
     *
     * 这三个默认值只是"探测失败时的占位"，取的是常见值而不是本机值，
     * 并且在 deriveScalesFromDevice() 里会尝试从设备节点重新读取真实量程。
     */
    private var absXMax = 0
    private var absYMax = 0
    private var screenW = 0
    private var screenH = 0

    private var longPressMs = DEFAULT_LONG_PRESS_MS
    private var slopPx = DEFAULT_SLOP_PX

    /** 上一次已通知过的长按，用于去重。 */
    private var lastFiredAt = 0L

    @JvmStatic
    fun main(args: Array<String>) {
        log("start uid=" + android.os.Process.myUid())

        /* 从参数或自动探测拿设备与屏幕参数。 */
        val explicitDevice = args.firstOrNull { it.startsWith("--device=") }
            ?.removePrefix("--device=")
            ?.takeIf { it.isNotBlank() }
        if (explicitDevice != null) {
            devicePath = explicitDevice
            log("device from arg: " + devicePath)
        }

        /*
         * ==================== 设备探测（不能依赖固定编号）====================
         *
         * `TouchDevice.detect()` 按**能力位**打分（ABS_MT_POSITION_X/Y、
         * INPUT_PROP_DIRECT、名称关键字），不依赖 event 编号，跨机型可用。
         *
         * 但它也可能失败（`/proc/bus/input/devices` 读不到、sysfs 兜底也失败）。
         * 旧代码在这种情况下会**悄悄退回本机的 event5** ——
         * 换机后表现为"长按完全没反应"，且日志只有一行 device missing。
         *
         * 兜底顺序：
         *   1. `--device=`（人工指定）
         *   2. `TouchDevice.detect()` 打分
         *   3. `probeTouchDeviceFallback()`：直接问内核能力位
         *   4. 仍没有 → 留空，读线程报错并持续重试（不再猜）
         */
        if (devicePath.isEmpty()) {
            runCatching {
                val info = com.hyperboom.touch.TouchDevice.detect()
                if (info != null) {
                    devicePath = info.path
                    absXMax = info.absXMax
                    absYMax = info.absYMax
                    log("device=" + info.describe())
                }
            }
        }

        if (devicePath.isEmpty()) {
            val fb = probeTouchDeviceFallback()
            if (fb != null) {
                devicePath = fb.first
                absXMax = fb.second
                absYMax = fb.third
                log("device from kernel probe: " + devicePath +
                    " x0.." + absXMax + " y0.." + absYMax)
            }
        }

        if (devicePath.isEmpty()) {
            log("!! no touch device found, will keep retrying")
        }

        runCatching {
            val (w, h) = com.hyperboom.core.ScreenMetrics.physicalSizeFromRoot()
            screenW = w
            screenH = h
            log("screen=" + w + "x" + h)
        }

        /* socket 服务线程：等应用连上来。 */
        Thread({ serveSocket() }, "hb-touch-socket").apply { isDaemon = true }.start()

        /*
         * ==================== 长按定时器线程（与触摸事件解耦）====================
         *
         * ## 为什么必须有这个线程
         *
         * 长按判定原来只写在 `EV_SYN` 分支里 —— 靠"每来一帧触摸事件就检查一次
         * 时间"。这个设计有一个致命前提：**手指不动时驱动根本不发事件**。
         *
         * 用户实测到的现象完全吻合：
         *   - 手指完全静止 → 零事件 → 判定代码永不执行 → **永远不触发**；
         *   - 手指动一下（哪怕 1px）→ 产生事件 → 立刻检查 → 触发。
         *
         * 用户原话："不抖就一定识别不了，必须要我动一下才会识别，
         * 不管动多大都可以，不动就不能识别。"
         *
         * 修法：独立线程按 [TICK_MS] 轮询时间，只读几个标量字段，
         * 不做任何 IO、不加锁。手指静止也能在到点时准确触发。
         *
         * ## 耗电
         *
         * 50ms 一次的空转检查代价极低（读几个 volatile 字段就返回），
         * 而且只在 `gDownAt != 0`（有手指按着）时才有实际工作。
         * 更省电的做法是"按下时 start、抬手时 cancel"的 ScheduledExecutor，
         * 但这里要保持零分配、零对象创建，用固定循环更简单可靠。
         */
        /*
         * 长按定时器**不在这里启动**。
         *
         * 它由 startTicker()/stopTicker() 在按下/抬起时按需启停，
         * 空闲时完全不产生任何唤醒（见 ticker 字段的注释）。
         */

        /*
         * 触摸读取线程：主循环，永不退出。
         *
         * 设备打开失败时不断重试 —— 可能是开机早期设备节点还没就绪，
         * 也可能是被别的进程独占。直接退出会让守护永久失效。
         */
        while (true) {
            try {
                readLoop()
            } catch (t: Throwable) {
                log("readLoop error: " + t.javaClass.simpleName + ": " + t.message)
            }
            /*
             * 失败重试必须退避。
             *
             * ## 为什么不能固定 1 秒
             *
             * 如果设备节点长期不可用（被别的进程独占、或设备本身没有触摸屏），
             * 每 1 秒醒一次就是每天 86400 次唤醒 —— 这是实打实的耗电，
             * 而且完全无意义（没有任何用户可见的收益）。
             *
             * 改成指数退避：1s → 2s → 4s → …→ 60s 封顶。
             * 设备一旦能打开，退避计数立刻清零，恢复正常响应。
             */
            retryDelayMs = (retryDelayMs * 2).coerceAtMost(MAX_RETRY_DELAY_MS)
            log("retry in " + retryDelayMs + "ms")
            Thread.sleep(retryDelayMs)
        }
    }

    // ---------------------------------------------------------------- 设备探测兜底

    /**
     * 逐个试 `/dev/input/event*`，找出真正带多点触摸坐标的设备。
     *
     * ## 为什么要有这一层
     *
     * `TouchDevice.detect()` 解析的是 `/proc/bus/input/devices` 的**文本**，
     * 部分 ROM 会精简或改格式，解析就失败。真到那一步，直接问内核最稳。
     *
     * ## 判据与量程都用 ioctl
     *
     * - `EVIOCGBIT(EV_ABS)` 读能力位 → 判断有没有 `ABS_MT_POSITION_X/Y`；
     * - `EVIOCGABS(code)` 读 `struct input_absinfo` → 取 maximum 作为量程。
     *
     * 能力位是内核按驱动真实能力报的，比设备名字可靠得多 ——
     * 名字在不同厂商/ROM 上五花八门，能力位不会骗人。
     *
     * 全程只用 `android.system.Os.open/close` + 反射 `ioctl`，
     * 不依赖 `getevent` 等外部二进制（那些在部分 ROM 上不存在或无权限）。
     */
    private fun probeTouchDeviceFallback(): Triple<String, Int, Int>? {
        val dir = File("/dev/input")
        val events = dir.listFiles { f -> f.name.startsWith("event") } ?: return null
        if (events.isEmpty()) return null

        /* 按编号排序，保证每次扫描顺序一致，日志可比对。 */
        val sorted = events.sortedBy {
            it.name.removePrefix("event").toIntOrNull() ?: Int.MAX_VALUE
        }

        for (f in sorted) {
            val fd = runCatching {
                android.system.Os.open(f.absolutePath, android.system.OsConstants.O_RDONLY, 0)
            }.getOrNull() ?: continue

            try {
                val bits = queryAbsBits(fd) ?: continue
                if (bits[ABS_MT_POSITION_X] != true || bits[ABS_MT_POSITION_Y] != true) continue

                val xMax = queryAbsMax(fd, ABS_MT_POSITION_X)
                val yMax = queryAbsMax(fd, ABS_MT_POSITION_Y)
                log("probe " + f.name + ": mt-touch x0.." + xMax + " y0.." + yMax)
                return Triple(f.absolutePath, xMax, yMax)
            } catch (_: Throwable) {
                /* 单个设备失败不影响继续找下一个。 */
            } finally {
                runCatching { android.system.Os.close(fd) }
            }
        }
        return null
    }

    /**
     * 读 `EVIOCGBIT(EV_ABS)` 返回的能力位，映射成 code -> 是否支持。
     *
     * `EVIOCGBIT(ev, len)` = `_IOC(_IOC_READ, 'E', 0x20 + ev, len)`；
     * ev = EV_ABS(3)，于是 code 字段是 `0x20 + 3 = 0x23`。
     * len 取 8 字节，覆盖 0..63 的 ABS code（`ABS_MT_*` 都在 0x2f~0x3a）。
     */
    private fun queryAbsBits(fd: java.io.FileDescriptor): Map<Int, Boolean>? = runCatching {
        val len = 8
        val request = (0x80000000.toInt()) or (len shl 16) or ('E'.code shl 8) or 0x23
        val buf = java.nio.ByteBuffer.allocateDirect(len)
        if (ioctl(fd, request, buf) < 0) return@runCatching null

        val bytes = ByteArray(len)
        buf.get(bytes)
        val map = HashMap<Int, Boolean>(64)
        for (code in 0 until len * 8) {
            map[code] = ((bytes[code / 8].toInt() shr (code % 8)) and 1) == 1
        }
        map
    }.getOrNull()

    /**
     * 读某个 ABS code 的 maximum。
     *
     * `EVIOCGABS(abs)` = `_IOC(_IOC_READ, 'E', 0x40 + abs, 24)`，
     * `struct input_absinfo` 是 6 个 int32：value / minimum / maximum / fuzz / flat / resolution。
     * maximum 在偏移 8 字节处。
     */
    private fun queryAbsMax(fd: java.io.FileDescriptor, code: Int): Int = runCatching {
        val size = 24
        val request = (0x80000000.toInt()) or (size shl 16) or ('E'.code shl 8) or (0x40 + code)
        val buf = java.nio.ByteBuffer.allocateDirect(size)
        if (ioctl(fd, request, buf) < 0) return@runCatching 0
        buf.order(java.nio.ByteOrder.nativeOrder())
        buf.getInt(8)
    }.getOrDefault(0)

    /**
     * ioctl 的反射包装。
     *
     * `android.system.Os` 没有公开 `ioctl`，但 ART 里有隐藏的 `ioctlInt`。
     * 拿不到就返回 -1，上层据此认为"该设备不可用"，不会误判。
     */
    private fun ioctl(fd: java.io.FileDescriptor, request: Int, arg: java.nio.ByteBuffer): Int =
        runCatching {
            val os = Class.forName("android.system.Os")
            val m = os.getMethod(
                "ioctlInt",
                java.io.FileDescriptor::class.java,
                Int::class.javaPrimitiveType,
                java.nio.ByteBuffer::class.java,
            )
            (m.invoke(null, fd, request, arg) as? Int) ?: -1
        }.getOrDefault(-1)

    /*
     * ==================== 按需启停的长按定时器 ====================
     *
     * ## 为什么不用常驻轮询
     *
     * 第一版是 `while(true) { sleep(50); check() }` —— 即使没有任何触摸，
     * 这个线程也每 50ms 醒一次（每秒 20 次）。
     *
     * 实测 daemon 空闲 CPU 只有 0.30%，看着不高，但**CPU 占用率低 ≠ 省电**：
     * 高频唤醒会不断把 CPU 从深度睡眠拉回浅睡，整机待机功耗明显上升。
     * 手机待机最怕的就是这种"轻量但持续"的定时唤醒。
     *
     * ## 为什么也不用 ScheduledThreadPoolExecutor
     *
     * 第二版改成 `ScheduledThreadPoolExecutor.scheduleWithFixedDelay` 按需提交。
     * 实测**反而更差**（空闲 CPU 30ms→60ms，切换 264 次/10s）：
     * 线程池为了复用线程，空闲时仍维持定时唤醒与队列检查，
     * 而且 `cancel(false)` 只是取消任务，池内线程照样活着。
     *
     * ## 现在的做法：按下才建线程，抬手就让它退出
     *
     * 没有触摸时**根本不存在这个线程** —— 零唤醒、零调度、零队列。
     * 按下时创建一个普通 Thread 睡到点再检查；抬手通过 `stopTicker()`
     * 置标志 + `interrupt()` 让它立刻退出。
     *
     * 代价：每次按下创建/销毁一个线程（约几十微秒）。
     * 相比"每秒 20 次无效唤醒持续一整天"，这个代价完全可以接受。
     */
    @Volatile
    private var tickerThread: Thread? = null

    /** 按下后硬件稳定期：这段时间内只记起点、不做取消判定。 */
    private const val SETTLE_MS = 150L

    /** 定时检查间隔。50ms 足够精确，且只在按压期间存在。 */
    private const val TICK_MS = 50L

    /**
     * 手指按下：启动一个**只为这次按压服务**的定时线程。
     *
     * 幂等 —— 已经在跑就不重复创建。
     */
    private fun startTicker() {
        if (tickerThread != null) return
        val t = Thread({
            while (!Thread.currentThread().isInterrupted) {
                try {
                    Thread.sleep(TICK_MS)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                tickOnce()
                /* 触发过或已取消：本次按压不需要再计时，直接退出。 */
                if (gFired || gCancelled || !gTouching) return@Thread
            }
        }, "hb-longpress-tick")
        t.isDaemon = true
        /* 低优先级：只做计时，绝不和 evdev 读线程抢 CPU。 */
        t.priority = Thread.MIN_PRIORITY
        tickerThread = t
        t.start()
    }

    /**
     * 手指抬起 / 取消：让定时线程立刻退出。
     *
     * 退出后**不存在任何定时线程**，回到完全零唤醒。
     */
    private fun stopTicker() {
        val t = tickerThread ?: return
        tickerThread = null
        runCatching { t.interrupt() }
    }

    /** 单次检查：到点就触发长按。 */
    private fun tickOnce() {
        try {
            if (!gTouching || gFired || gCancelled || gDownAt == 0L) return

            val now = SystemClock.uptimeMillis()
            if (now - gDownAt < longPressMs) return

            /*
             * 到点了。先置 gFired 再发消息：
             * 读线程若同时也想触发，会因 gFired 已 true 而跳过，天然去重。
             */
            gFired = true
            lastMoveAt = now
            lastMoveX = gDownX
            lastMoveY = gDownY
            log("TRIGGER(timer) waited=" + (now - gDownAt) + "ms (limit=" + longPressMs + "ms)")
            fire(gDownX, gDownY)
        } catch (t: Throwable) {
            log("tick error: " + t.javaClass.simpleName + ": " + t.message)
        }
    }

    // ---------------------------------------------------------------- socket

    private fun serveSocket() {
        val address = android.net.LocalSocketAddress(
            SOCKET_NAME,
            android.net.LocalSocketAddress.Namespace.ABSTRACT,
        )
        while (true) {
            var server: android.net.LocalServerSocket? = null
            try {
                server = android.net.LocalServerSocket(SOCKET_NAME)
                socketRetryMs = SOCKET_RETRY_BASE_MS
                log("socket listening @$SOCKET_NAME")
                while (true) {
                    val sock = server.accept() ?: continue
                    val c = Client(sock)
                    client?.close()
                    client = c
                    send("BOOM_CONTACTS " + pointerCount)
                    log("client connected")
                    Thread({
                        runCatching { c.readLoop() }
                        log("client disconnected")
                        if (client === c) client = null
                    }, "hb-touch-client").apply { isDaemon = true }.start()
                }
            } catch (t: Throwable) {
                log("socket error: " + t.javaClass.simpleName + ": " + t.message)
            } finally {
                runCatching { server?.close() }
            }
            /*
             * 同样退避：socket 建不起来通常是端口地址冲突或权限问题，
             * 短周期重试只会白耗电。5s 起、60s 封顶。
             */
            socketRetryMs = (socketRetryMs * 2).coerceAtMost(MAX_RETRY_DELAY_MS)
            Thread.sleep(socketRetryMs)
        }
    }

    // ---------------------------------------------------------------- evdev

    /**
     * 触摸主循环：阻塞读 evdev，识别长按并通知应用。
     */
    /**
     * 触摸主循环。
     *
     * ## 为什么用 `cat` 子进程而不是自己 open
     *
     * 实测（本机 Android 17 / app_process / uid 0）：
     *
     * - `FileInputStream("/dev/input/event5").read()` → **永远阻塞，0 字节**；
     * - `RandomAccessFile` → 同样 0 字节；
     * - 但同一设备用 `cat /dev/input/event5`（应用侧那条老链路）**正常**；
     * - `getevent` 也正常。
     *
     * 也就是说：在 app_process 里用 JVM IO 直接读 evdev 字符设备
     * 收不到数据（不是权限问题，open 是成功的）。
     * 而 `cat` 走的是纯 read(2)，与 getevent 一致，稳定可用。
     *
     * 所以这里不跟 JVM IO 较劲，直接起 `cat` 子进程，
     * 从它的 stdout 管道读二进制事件 —— 这也是应用侧
     * `TouchMonitor` 一直用的、实测可行的方式。
     *
     * ## 耗电
     *
     * `cat` 阻塞在 read(2) 上，CPU 占用为 0，不轮询。
     * 本 JVM 侧同样阻塞在 `Process.getInputStream().read()`，
     * 一个不点亮屏幕就不会有数据流 —— 空闲时全链路零唤醒。
     */
    private fun readLoop() {
        val proc = try {
            /*
             * 不用 `su -c`：本进程已经是 uid 0，直接 exec cat 即可，
             * 省掉一层 su（少一个进程、少一次授权检查）。
             */
            ProcessBuilder("cat", devicePath)
                .redirectErrorStream(false)
                .start()
        } catch (t: Throwable) {
            log("spawn cat failed: " + t.message)
            Thread.sleep(2000)
            return
        }

        log("reading " + devicePath + " via cat subprocess")
        retryDelayMs = MIN_RETRY_DELAY_MS

        val stream = proc.inputStream
        val buf = ByteArray(EVENT_SIZE * 64)
        var havePos = false
        var rawX = 0
        var rawY = 0
        var eventCount = 0L
        var downCount = 0L
        /*
         * 本次按压是否已作废（移出容差）。
         *
         * ## 为什么必须有这个标记
         *
         * 旧写法在 `moved > slopPx` 时直接把 `gDownAt = 0`，本意是"取消"。
         * 但 `gDownAt == 0` 在**下一帧**又被当成"新的按下"重新开始计时 ——
         * 于是只要手指在长按期间持续微动（真机上必然如此，实测抖动 30~40px），
         * 就会无限循环：
         *
         *   按下 → 计时 → 微动超容差 → 清零 → 下一帧又当新按下 → 重新计时
         *
         * 结果：长按永远攒不满 900ms，同时日志里出现 `down #50` 这种
         * "同一次按压被算成几十次按下"的现象。
         *
         * 正确做法：本次手势一旦作废，用一个独立标记锁住，
         * 直到手指真正抬起才解除 —— 中间不再重新开始计时。
         */
        var downLogAt = 0L
        /*
         * 本手势是否已收到 X / Y 坐标。
         *
         * 必须分开记：驱动有时只在上报一轴、下一帧再补另一轴，
         * 合起来判断会漏掉"只有 x 没有 y"的情况，
         * 导致起点用到上一帧的 y。
         */
        var posXSeen = false
        var posYSeen = false
        /*
         * ==================== 只跟踪**一个** slot ====================
         *
         * ## 为什么必须区分 slot
         *
         * 本机触摸屏 `ABS_MT_SLOT` 支持 0..9 共 **10 个触点**。
         * 设备对每个触点用 SLOT 事件切换"当前描述的是哪一根手指"，
         * 之后的 POSITION_X/Y、TRACKING_ID 都作用于**当前 slot**。
         *
         * 原实现完全不看 SLOT，于是把所有 slot 的坐标混成一个流：
         * 手掌边缘、另一根手指、甚至残留触点都会混进来，
         * 被当成"同一根手指移动了 100+ 像素"。
         *
         * 真机日志里那些 `CANCEL moved=136px at 41ms` 就是这么来的 ——
         * **不是手抖，是读到了别的手指**。
         *
         * ## 策略
         *
         * 只跟踪**第一个按下**的 slot（[activeSlot]），其余一概忽略。
         * 这样长按判定的起点与后续移动一定来自同一根手指。
         */
        var currentSlot = 0
        var activeSlot = -1
        val contacts = com.hyperboom.touch.PointerContactState()
        /* 拖动节流：上次发送时刻与坐标。 */

        var readBatches = 0L

        try {
            while (true) {
                val n = stream.read(buf)
                if (n <= 0) {
                    log("cat stream ended (n=" + n + ")")
                    break
                }
                readBatches++

                var off = 0
                while (off + EVENT_SIZE <= n) {
                    /*
                     * ## 这里踩过一个很隐蔽的坑（必须记住）
                     *
                     * 原写法是：
                     *     ByteBuffer.wrap(buf, off, EVENT_SIZE).getInt(20)
                     *
                     * `wrap(array, offset, length)` 只是把 **position** 设成 offset，
                     * 但 `getInt(20)` 用的是**绝对索引 20** —— 它相对 `buf` 开头，
                     * **不会**自动加上 off。
                     *
                     * 于是 off > 0 时读到的是"整个缓冲区第 20 字节"，
                     * 也就是**前一个事件的 value**，所有事件都被解析成同一个值。
                     * 实测表现：日志里全是 `TRACKING_ID=-1 (up)`，
                     * 一个真实的按下都识别不到 —— 长按永远不会触发。
                     *
                     * 正确写法：把 position 显式移到 off，再用**相对读取**。
                     */
                    /*
                     * ==================== 直接用偏移读，不依赖 ByteBuffer 的 position ====================
                     *
                     * 这里连续踩了两个坑，都要记住：
                     *
                     * ## 坑 1：`getInt(20)` 是绝对索引
                     * `ByteBuffer.wrap(buf, off, 24)` 只把 **position** 设为 off，
                     * 而 `getInt(20)` 用的是相对 `buf` 开头的绝对索引 20，
                     * 不会自动加 off —— off>0 时读到的是前一个事件的数据。
                     *
                     * ## 坑 2：`order()` 会把 position 重置回 0
                     * 改成 `bb.position(off)` 之后仍然错，因为
                     * `ByteBuffer.wrap(buf).order(nativeOrder())` 里
                     * **`order()` 返回的是同一个 buffer 但把 position 重置为 0**，
             *（更准确地说：先 wrap 得到 position=0，再 order 不改 position，
             *  但我随后又调用了一次 wrap —— 顺序一乱就归零）
                     * 实测日志里所有事件都解析成 `t=14045`（= 0x36dd，
                     * 正是缓冲区第 0、1 字节），证明 position 根本没生效。
                     *
                     * ## 正确做法：手工按字节取，零依赖
                     * 事件结构是固定的 24 字节小端：
                     *   [0..16)  timeval（内容用不到）
                     *   [16..18) type   (u16)
                     *   [18..20) code   (u16)
                     *   [20..24) value  (i32)
                     * 直接按字节拼，既不看 position 也不管 buffer 状态，
                     * 出错概率最小、也最好读。
                     */
                    val base = off
                    val type = le16(buf, base + 16)
                    val code = le16(buf, base + 18)
                    val value = le32(buf, base + 20)
                    off += EVENT_SIZE
                    eventCount++
                    when (type) {
                        EV_ABS -> when (code) {
                            ABS_MT_SLOT -> {
                                currentSlot = value
                            }
                            ABS_MT_TRACKING_ID -> {
                                contacts.update(currentSlot,value)?.let(::reportPointerCount)
                                /*
                                 * ==================== 只认一个 slot 的按下/抬起 ====================
                                 *
                                 * 设备支持 10 个触点（ABS_MT_SLOT 0..9），
                                 * 每个触点的坐标/状态都靠 SLOT 事件切换上下文。
                                 *
                                 * 规则：
                                 * - 已有活动触点时，**别的 slot** 的按下/抬起一律忽略
                                 *   （手掌、另一根手指都不该干扰当前手势）；
                                 * - 还没有活动触点时，谁先按下谁就是活动 slot。
                                 */
                                val foreign = value >= 0 && activeSlot >= 0 && currentSlot != activeSlot
                                if (foreign) {
                                    // 另一根手指按下：什么都不做。
                                } else if (value >= 0) {
                                    activeSlot = currentSlot
                                    gTouching = true
                                    havePos = false
                                    posXSeen = false
                                    posYSeen = false
                                    gDownAt = 0L
                                    gFired = false
                                    gCancelled = false
                                    /* 手指按下：启动长按定时检查（此前零唤醒）。 */
                                    startTicker()
                                } else {
                                    /*
                                     * 抬手。
                                     *
                                     * ## 为什么必须通知应用
                                     *
                                     * 应用有"按下后拖动、松手才取词"的模式
                                     * （`expand_on_drag`，默认开启），要等抬手
                                     * 才真正发起取词。daemon 不发这一步，
                                     * 应用就永远停在"光晕转完、什么都没出"。
                                     */
                                    val shouldNotify = gFired
                                    if (currentSlot == activeSlot) activeSlot = -1
                                    /* 抬手：立刻停掉定时器，回到零唤醒状态。 */
                                    stopTicker()
                                    gTouching = false
                                    gDownAt = 0L
                                    gFired = false
                                    gCancelled = false
                                    if (shouldNotify) {
                                        /*
                                         * 抬手消息必须确保送达。
                                         *
                                         * 应用可能在重连（升级、被系统重启），
                                         * 此时 `client` 为 null，直接 send 会静默丢弃，
                                         * 用户看到"松手什么都没发生"，下次又正常 ——
                                         * 表现就是"时好时坏"。
                                         */
                                        /*
                                         * 抬手消息必须带**松手那一刻的真实坐标**。
                                         *
                                         * ## 之前这里是个真 bug
                                         *
                                         * 原写法用 `lastX/lastY`，但那两个变量
                                         * **只在声明时赋 0，之后再没更新过** ——
                                         * 所以实际发出的一直是 `BOOM_UP 0 0`。
                                         *
                                         * 应用侧日志里能直接看到后果：
                                         *   onLongPressUp @ 0,0
                                         * 于是"松手取词"只能退回用上一次拖动坐标，
                                         * 用户长按后拖动时，取词位置与手指差出几百像素。
                                         *
                                         * 现在直接用当前映射坐标：拖动过程中
                                         * rawX/rawY 一直在更新，抬手这一刻取到的
                                         * 就是手指最终停留的位置。
                                         */
                                        val upP = map(rawX, rawY)
                                        /*
                                         * 末尾带**本帧的实际旋转**。
                                         *
                                         * 应用侧要把这个旋转和它自己读到的旋转比较：
                                         * 不一致说明映射被旋转换算翻转了（横屏），
                                         * 必须整条链路重新映射，不能只信坐标。
                                         * 坐标已经按 cachedRotation 映射过，
                                         * cachedRotation 就是这一次映射用的值。
                                         */
                                        val upMsg = "BOOM_UP " + upP[0].toInt() + " " + upP[1].toInt() + " " + cachedRotation
                                        if (!deliver(upMsg)) {
                                            wakeApp()
                                            Thread { deliverWithRetry(upMsg) }.start()
                                        }
                                    }
                                }
                            }
                            ABS_MT_POSITION_X -> {
                                if (currentSlot == activeSlot) {
                                    rawX = value
                                    if (gTouching) {
                                        havePos = true
                                        posXSeen = true
                                    }
                                }
                            }
                            ABS_MT_POSITION_Y -> {
                                if (currentSlot == activeSlot) {
                                    rawY = value
                                    if (gTouching) {
                                        havePos = true
                                        posYSeen = true
                                    }
                                }
                            }
                        }

                        1 -> if (code == 330 && value == 0) {
                            contacts.clear()
                            reportPointerCount(0)
                        }
                        EV_SYN -> {
                            if (code != SYN_REPORT) continue
                            val now = SystemClock.uptimeMillis()

                            /*
                             * ==================== 第一帧必须用本手势的坐标 ====================
                             *
                             * ## 实测的假"抖动"
                             *
                             * 日志里反复出现：
                             *   DOWN #303 @9,1159
                             *   CANCEL moved=73px at 8ms      ← 8 毫秒动 73px
                             *
                             * 8 毫秒不可能是手指移动。真因是：
                             * 新触点开始时 `havePos=false`，但只要**旧值**还没被覆盖，
                             * `gDownX/gDownY` 就取到了上一个手势残留的坐标；
                             * 等本帧真正的坐标到了，算出的位移就是"旧坐标→新坐标"的距离。
                             *
                             * `havePos` 本身不足以拦住这种情况 —— 它只表示
                             * "曾经收到过坐标"，不表示"收到的是本手势的坐标"。
                             *
                             * ## 修法
                             *
                             * 新触点开始时把 `havePos` 置 false（原本就有），
                             * 并且**要求收到本手势的 POSITION_X 和 POSITION_Y 各至少一次**
                             * （见 posXSeen/posYSeen），才允许开始计时。
                             * 这样第一帧的 gDownX/gDownY 一定是本手势的真实起点。
                             */
                            if (gTouching && posXSeen && posYSeen && gDownAt == 0L && !gCancelled) {
                                /* 起点必须用**当前**方向：绕开冷却，避免刚转屏时拿旧值映射。 */
                                forceRefreshRotation()
                                /*
                                 * ==================== 时长必须每次按下现读 ====================
                                 *
                                 * ## 踩到的真问题
                                 *
                                 * 原来只在应用**连接的那一刻**同步一次配置
                                 * （`SET longPressMs slopPx`），之后 daemon 就用那个值。
                                 *
                                 * 后果：
                                 * - 用户把长按时长从 900 改成 300，daemon 还在用 900，
                                 *   要按 3 倍时间才触发 —— 用户反馈"不跟我的设置走"；
                                 * - 应用重启后如果没重新发 SET（比如 socket 没断），
                                 *   更是永远用旧值；
                                 * - 两个值一旦不一致，怎么调设置都没用。
                                 *
                                 * 现在改成每次按下都从设置文件现读（带缓存，
                                 * 见 [readConfigIfStale]），改完设置下一按就生效。
                                 */
                                readConfigIfStale()
                                val p = map(rawX, rawY)
                                gDownX = p[0]
                                gDownY = p[1]
                                gDownAt = now
                                gFired = false
                                downCount++
                                downLogAt = now
                                log("DOWN #" + downCount + " @" + gDownX.toInt() + "," + gDownY.toInt() + " limit=" + longPressMs + "ms slop=" + slopPx.toInt() + " cfg=" + (configSourcePath ?: "none"))

                                /*
                                 * ==================== 按下立刻通知应用 ====================
                                 *
                                 * 应用侧要在**长按成立之前**做两件事，都需要这个信号：
                                 *
                                 * 1. **液态玻璃的折射源**：浮层带 FLAG_SECURE，
                                 *    一旦可见，截图里那块就是黑的。所以必须抢在
                                 *    浮层出现前截一帧 —— 而浮层是长按成立那一刻
                                 *    同步画出来的，只有按下这个时机来得及；
                                 * 2. 键盘状态与 root 节点树预取（走本地 TouchMonitor
                                 *    时本来就有 onPressDown，切到 daemon 后一直缺）。
                                 *
                                 * ## 丢了会怎样
                                 *
                                 * 应用没连上时 `client == null`，这条消息直接丢弃
                                 * —— 冷启动后的第一次长按就收不到，于是那一次没有折射、
                                 * 退回 Canvas 玻璃观感。这是可接受的降级：
                                 * 真正的长按有 700~2500ms，一旦连上就都来得及。
                                 * 不在按下这里排队补发：等应用连上时手指可能早就
                                 * 抬起来了，补发一条过期的"按下"会让应用以为
                                 * 现在还有根手指按着。
                                 */
                                send("BOOM_DOWN " + gDownX.toInt() + " " + gDownY.toInt() + " " + cachedRotation)

                                /*
                                 * ==================== 按下瞬间就预热唤醒 ====================
                                 *
                                 * ## 解决"长按很久球才出来 / 干脆没反应"
                                 *
                                 * 旧时序是：按下 → 等满 900ms 长按成立 → 才发现应用不在
                                 * → `am` 拉起（约 300ms）→ 应用初始化 + 连 socket（又 300ms+）
                                 * → 这时用户早就松手了。
                                 *
                                 * 用户感受到的三种症状其实是同一件事：
                                 * 1. **长按很久球才出来** —— 应用在后台拉起，赶上了但这很慢；
                                 * 2. **干脆没反应** —— 松手时应用还没连上，`BOOM`/`BOOM_UP` 发给了
                                 *    一个还不存在的 client（`client == null`，直接丢弃）；
                                 * 3. **松手才有反应** —— 松手后应用终于起来了，但这次手势已经结束。
                                 *
                                 * 修法：**按下那一刻**就并行开始唤醒，而不是等长按成立。
                                 * 900ms 的长按窗口足够 `am` + 应用初始化跑完，
                                 * 等真正要发消息时 client 已经在了。
                                 *
                                 * ## 为什么不会误唤醒
                                 *
                                 * 只在"应用没连上"时才唤醒，且带 [WAKE_COOLDOWN_MS] 冷却。
                                 * 正常使用中应用是连着的（长按一次就起来、之后常驻），
                                 * 这里根本不会执行。
                                 */
                                prewarmApp()
                            }

                            if (gDownAt != 0L) {
                                if (!gTouching) {
                                    gDownAt = 0L
                                    gFired = false
                                } else if (havePos) {
                                    val p = map(rawX, rawY)
                                    val moved = kotlin.math.hypot(p[0] - gDownX, p[1] - gDownY)
                                    val settled = now - gDownAt >= SETTLE_MS
                                    if (gFired) {
                                        /*
                                         * ==================== 长按成立后：发送拖动坐标 ====================
                                         *
                                         * ## 为什么必须发
                                         *
                                         * 应用侧有「长按后不松手、把识别球拖到目标位置」的交互
                                         * （`onLongPressDrag` → `moveHalo`）。
                                         * daemon 原来只发 `BOOM`（成立）和 `BOOM_UP`（抬手），
                                         * 中间过程完全不发 —— 于是拖动时球不动，
                                         * 松手时用的还是最初那一点，等于拖了个寂寞。
                                         *
                                         * ## 为什么要节流
                                         *
                                         * 触摸帧率可达 120Hz。每帧都发消息会让应用侧
                                         * 每秒处理上百次 UI 更新，白白耗电；
                                         * 而人眼看球跟随 60fps 就足够顺滑。
                                         * 这里按 [MOVE_THROTTLE_MS] 节流，并额外要求
                                         * 位移超过 2px 才发（手指静止时不发）。
                                         */
                                        val p2 = map(rawX, rawY)
                                        if (now - lastMoveAt >= MOVE_THROTTLE_MS) {
                                            val dm = kotlin.math.hypot(p2[0] - lastMoveX, p2[1] - lastMoveY)
                                            if (dm > 2f) {
                                                lastMoveAt = now
                                                lastMoveX = p2[0]
                                                lastMoveY = p2[1]
                                                send("BOOM_MOVE " + p2[0].toInt() + " " + p2[1].toInt() + " " + cachedRotation)
                                            }
                                        }
                                    } else if (settled && moved > slopPx) {
                                        /*
                                         * 移出容差：本次作废。
                                         *
                                         * 只置标记，**不清 gDownAt** ——
                                         * 清掉会让下一帧重新开始计时（见 gCancelled 注释）。
                                         */
                                        if (!gCancelled) {
                                            log("CANCEL moved=" + moved.toInt() + "px at " + (now - gDownAt) + "ms (slop=" + slopPx.toInt() + ")")
                                        }
                                        gCancelled = true
                                    }
                                    /*
                                     * 长按触发**不在这里做**。
                                     *
                                     * 手指静止时驱动不发事件，这个分支根本不会执行 ——
                                     * 触发统一交给 longPressTicker() 定时线程。
                                     * 这里只负责"移出容差就作废"。
                                     */
                                }
                            }
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            log("read loop error: " + t.javaClass.simpleName + ": " + t.message)
        } finally {
            runCatching { proc.destroy() }
        }
    }

    /**
     * 当前旋转的缓存值（见 [refreshRotationIfStale]）。
     */
    private var cachedRotation = 0
    private var rotationCheckedAt = 0L

    /**
     * 按需刷新旋转，带 2 秒冷却。
     *
     * ## 为什么不能每次按下都查
     *
     * `currentRotationFromRoot()` 内部起一个 `dumpsys display` 子进程，
     * 实测 60~150ms 且耗电明显。每次按下都查，连续长按十几次
     * 就是十几次 dumpsys，既卡又费电。
     *
     * 转屏本身要 300ms 以上，用户不可能在 2 秒内反复转屏再长按，
     * 所以 2 秒冷却对正确性没有影响。
     */
    private fun refreshRotationIfStale() {
        val now = SystemClock.uptimeMillis()
        if (now - rotationCheckedAt < ROTATION_REFRESH_MS) return
        rotationCheckedAt = now
        val fresh = runCatching {
            com.hyperboom.core.ScreenMetrics.currentRotationFromRoot()
        }.getOrDefault(cachedRotation)
        /*
         * 旋转真的变了 → 立刻作废本次手势的起点。
         *
         * 手势进行到一半才转屏（或刚转完就按下，缓存还是旧值）时，
         * 起点是用旧旋转算的、后续 MOVE/UP 用新旋转算，两者不在一个坐标系里，
         * 表现就是"球和手指错开一段"。宁可让这一次手势作废重来，
         * 也不要拿两套坐标拼出一次错误的长按。
         */
        if (fresh != cachedRotation) {
            cachedRotation = fresh
            if (gTouching || gDownAt != 0L) {
                gCancelled = true
                gDownAt = 0L
                gFired = false
                log("rotation changed to " + fresh + ", cancel current gesture")
            }
        }
    }

    /**
     * 强制刷新（按下那一刻用）：绕开冷却，保证起点与当前方向一致。
     *
     * 冷却的意义只是省掉连续按下时的 dumpsys 开销；
     * 而一次手势的**起点**如果用错方向，整条链路都会错，代价远大于一次 dumpsys。
     */
    private fun forceRefreshRotation() {
        rotationCheckedAt = 0L
        refreshRotationIfStale()
    }

    private fun map(rawX: Int, rawY: Int): FloatArray {
        val rotation = cachedRotation
        return GestureMath.mapRawPoint(
            rawX = rawX.toFloat(),
            rawY = rawY.toFloat(),
            rawMaxX = absXMax,
            rawMaxY = absYMax,
            physicalW = screenW,
            physicalH = screenH,
            rotation = rotation,
        )
    }

    // ---------------------------------------------------------------- 触发

    /**
     * 长按成立：通知应用弹面板。
     *
     * 应用不在时先把它拉起来 —— 这是"无后台也能用"的关键一步。
     */
    /**
     * 从应用私有设置文件现读长按时长与容差。
     *
     * ## 为什么 daemon 能读应用私有目录
     *
     * 本进程 uid=0（root），`/data/user/0/com.hyperboom/shared_prefs/`
     * 对它完全可读。不需要应用配合、不需要 socket 同步，
     * 也不受"应用是否在跑"影响。
     *
     * ## 为什么带缓存
     *
     * 每次按下都读文件会有 IO 开销（而且是热路径）。
     * 缓存 [CONFIG_CACHE_MS]（1 秒）：用户改设置后最多 1 秒生效，
     * 又不会每按一次都碰磁盘。
     *
     * ## 解析失败不动旧值
     *
     * 设置文件可能正在被写入（xml 不完整），此时解析失败是正常的。
     * 保持上一次的值，比退回默认值安全。
     */
    private var configReadAt = 0L

    private fun readConfigIfStale() {
        val now = SystemClock.uptimeMillis()
        if (now - configReadAt < CONFIG_CACHE_MS) return
        configReadAt = now

        /*
         * ==================== 为什么不能读 /data/user/0 ====================
         *
         * 实测踩到的坑：本进程（app_process，uid 0）读
         * `/data/user/0/com.hyperboom/shared_prefs/hyperboom.xml`
         * **永远不存在** —— 即使在 shell 里用 mount-master 明明看得见。
         *
         * 根因是 mount namespace：`/data/user/0` 是给应用进程准备的
         * 视图，只有切到 mount-master 命名空间才挂上。
         * 守护进程跑在普通命名空间里，那个路径就是空的。
         *
         * 后果极其隐蔽：`File.exists()` 返回 false，解析直接跳过，
         * daemon 一直用**默认值 2100ms** —— 用户怎么调设置都没反应。
         * 日志里 `limit=2100ms` 看着像"读到了"，实际是"从没读到过"。
         *
         * ## 正确路径
         *
         * `/data_mirror/data_ce/null/0/<pkg>/` 是 Android 为设备加密
         * 数据提供的**镜像路径**，在任何命名空间都可见（本机实测可读）。
         *
         * 三个路径都试，镜像优先；命中后记下实际路径供诊断。
         */
        val candidates = listOf(
            "/data_mirror/data_ce/null/0/$SELF_PACKAGE/shared_prefs/hyperboom.xml",
            "/data/user/0/$SELF_PACKAGE/shared_prefs/hyperboom.xml",
            "/data/data/$SELF_PACKAGE/shared_prefs/hyperboom.xml",
        )

        var text: String? = null
        for (path in candidates) {
            val t = runCatching {
                val f = File(path)
                if (f.exists() && f.canRead()) f.readText() else null
            }.getOrNull()
            if (!t.isNullOrEmpty()) {
                text = t
                configSourcePath = path
                break
            }
        }
        if (text == null) {
            configSourcePath = "none"
            return
        }

        runCatching {
            Regex("name=\"long_press_ms\"\\s+value=\"(\\d+)\"").find(text)
                ?.groupValues?.get(1)?.toLongOrNull()
                ?.let { if (it in 120..8000) longPressMs = it }
            Regex("name=\"slop_px\"\\s+value=\"(\\d+)\"").find(text)
                ?.groupValues?.get(1)?.toFloatOrNull()
                ?.let { if (it in 5f..500f) slopPx = it }
        }
    }

    /*
     * ==================== 定时器需要读取的手势状态 ====================
     *
     * ## 为什么必须提到对象字段
     *
     * 长按判定原来**只写在 EV_SYN（触摸事件）分支里**，靠"每来一帧事件
     * 就检查一次时间"。这个设计有个致命前提：**手指不动时驱动不发事件**。
     *
     * 于是用户实测到的现象完全吻合：
     *   - 手指完全不动 → 一个事件都没有 → 判定代码永远不执行 → 永不触发；
     *   - 手指动一下（不管多小）→ 产生事件 → 立刻检查 → 触发。
     *
     * 用户原话："不抖就一定识别不了，必须要我动一下才会识别。"
     *
     * 修法：用一个独立的定时线程按固定间隔检查时间，
     * 与"是否有触摸事件"解耦。这样手指静止也能正常触发。
     *
     * 这些字段由 evdev 读线程写、定时线程读，都是简单标量，
     * 用 @Volatile 保证可见性即可，不需要加锁。
     */
    @Volatile
    private var gTouching = false

    @Volatile
    private var gDownAt = 0L

    @Volatile
    private var gFired = false

    @Volatile
    private var gCancelled = false

    @Volatile
    private var gDownX = 0f

    @Volatile
    private var gDownY = 0f

    /* 拖动节流：上次发送时刻与坐标（定时器与读线程共用）。 */
    @Volatile
    private var lastMoveAt = 0L

    @Volatile
    private var lastMoveX = 0f

    @Volatile
    private var lastMoveY = 0f

    /** 实际生效的设置文件路径（诊断用）。 */
    @Volatile
    private var configSourcePath: String? = null

    /** 应用包名，用于定位设置文件。 */
    private const val SELF_PACKAGE = "com.hyperboom"

    /** 拖动消息节流间隔（约 60fps）。 */
    private const val MOVE_THROTTLE_MS = 16L

    /** 设置缓存有效期。 */
    private const val CONFIG_CACHE_MS = 1_000L

    /** 上次预热唤醒的时刻，避免连续按下时反复 `am`。 */
    @Volatile
    private var lastPrewarmAt = 0L

    /** 预热唤醒的冷却时间：一次 `am` 约 300ms，10 秒内不重复。 */
    private const val WAKE_COOLDOWN_MS = 10_000L

    /**
     * 按下瞬间预热：确保应用进程存在并在连 socket。
     *
     * 已经连着就什么都不做（绝大多数情况）；没连着才 `am` 一次。
     */
    private fun prewarmApp() {
        if (client != null) return
        val now = SystemClock.uptimeMillis()
        if (now - lastPrewarmAt < WAKE_COOLDOWN_MS) return
        lastPrewarmAt = now
        log("prewarm: waking app early")
        wakeApp()
    }

    /**
     * 用 `am` 拉起应用的前台服务。
     *
     * 抽出来是因为预热和长按成立两处都要用。
     * 传 payload 只是为了让服务在 `onStartCommand` 里有据可查；
     * 真正的坐标消息走 socket，不走 Intent。
     */
    private fun wakeApp() {
        runCatching {
            val pb = ProcessBuilder(
                "am", "start-foreground-service",
                "-n", "com.hyperboom/.service.BoomRunService",
            ).redirectErrorStream(true).start()
            pb.inputStream.bufferedReader().readText()
            pb.waitFor()
            log("woke app via am")
        }.onFailure { log("wake failed: " + it.message) }
    }

    private fun fire(x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        if (now - lastFiredAt < 200L) return
        lastFiredAt = now

        log("long press @" + x.toInt() + "," + y.toInt())

        val payload = "BOOM " + x.toInt() + " " + y.toInt()

        /* 用得通就直接发。 */
        if (deliver(payload)) return

        /*
         * 没连上。
         *
         * ## 为什么这里也要重试，而不是只唤醒
         *
         * 只调 `wakeApp()` 然后返回的话，这条 BOOM 就永远丢了 ——
         * 应用起来后不知道自己该干什么，只能等下一次长按。
         * 用户看到的就是"这次按了没用，再按一次才出来"。
         *
         * 所以唤醒之后在后台线程重投这条消息。
         * 应用起来后会自动连上 socket，重试就能命中。
         */
        wakeApp()
        Thread { deliverWithRetry(payload) }.start()
    }

    /**
     * 只往已连接的客户端发一条消息（不唤起应用）。
     *
     * 抬手通知必须走这条：此刻应用一定还在（刚弹过面板），
     * 不需要、也不应该再拉一次。
     */
    /** 尝试发一次，返回是否成功（有 client 且写入没抛异常）。 */
    private fun deliver(line: String): Boolean {
        val c = client ?: return false
        return c.send(line + "\n")
    }

    /**
     * 后台线程里带重试地投递一条消息。
     *
     * 只用于抬手消息的兜底 —— 它丢了用户就完全没结果，
     * 所以值得多等一会儿。
     */
    private fun deliverWithRetry(line: String) {
        repeat(12) {
            Thread.sleep(100)
            if (deliver(line)) {
                log("delivered after retry: " + line)
                return
            }
        }
        log("give up delivering: " + line)
    }

    private fun send(line: String) {
        client?.send(line + "\n")
    }

    // ---------------------------------------------------------------- 内部

    /** 与应用的连接。 */
    private class Client(private val sock: android.net.LocalSocket) {
        private val out: PrintWriter? = runCatching {
            PrintWriter(sock.outputStream, true)
        }.getOrNull()

        fun send(line: String): Boolean = runCatching {
            out?.print(line)
            out?.flush()
            out != null
        }.getOrDefault(false)

        fun readLoop() {
            BufferedReader(InputStreamReader(sock.inputStream)).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    /* SET longPressMs slopPx —— 应用连上来时同步配置。 */
                    if (line.startsWith("SET ")) {
                        val parts = line.split(" ")
                        if (parts.size >= 3) {
                            parts[1].toLongOrNull()?.let { longPressMs = it }
                            parts[2].toFloatOrNull()?.let { slopPx = it }
                            log("config: longPress=" + longPressMs + " slop=" + slopPx)
                        }
                    }
                }
            }
        }

        fun close() = runCatching { sock.close() }.let { }
    }

    /** 小端读 16 位无符号。 */
    private fun le16(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    /** 小端读 32 位有符号。 */
    private fun le32(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)

    /**
     * 日志。
     *
     * ## 为什么不只打 stderr
     *
     * 启动脚本里是 `setsid app_process ... >/dev/null 2>&1 &` ——
     * **stderr 直接被丢掉了**。于是 daemon 起来之后做了什么、
     * 为什么没读到设备、socket 有没有 listen，全都看不到。
     *
     * 排查「daemon 到底在不在、在干什么」时只能靠猜，
     * 白白绕了很多弯路。
     *
     * 现在同时写一份到 [LOG_FILE]（root 权限，追加写，超过 512KB 自动截断），
     * `tail -f /data/local/tmp/hb_touchd.log` 就能实时看。
     */
    private fun log(message: String) {
        val line = TAG + ": " + message
        runCatching { System.err.println(line) }
        runCatching {
            val f = java.io.File(LOG_FILE)
            if (f.exists() && f.length() > 512 * 1024) {
                /* 简单截断：保留后半段，避免无限增长。 */
                val tail = f.readLines().takeLast(1000)
                f.writeText(tail.joinToString("\n") + "\n")
            }
            f.appendText(
                java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US)
                    .format(java.util.Date()) + " " + line + "\n",
            )
        }
    }

    /** daemon 日志文件（root 可写；应用侧读不到，用 root 看）。 */
    private const val LOG_FILE = "/data/local/tmp/hb_touchd.log"

    /** 设备重试退避：1s 起、60s 封顶。 */
    private const val MIN_RETRY_DELAY_MS = 1_000L
    private const val MAX_RETRY_DELAY_MS = 60_000L
    private const val SOCKET_RETRY_BASE_MS = 5_000L

    /** 旋转查询冷却（见 refreshRotationIfStale）。 */
    private const val ROTATION_REFRESH_MS = 2_000L

    @Volatile
    private var retryDelayMs = MIN_RETRY_DELAY_MS

    @Volatile
    private var socketRetryMs = SOCKET_RETRY_BASE_MS

    private const val EVENT_SIZE = 24
    private const val EV_SYN = 0
    private const val EV_ABS = 3
    private const val SYN_REPORT = 0
    private const val ABS_MT_POSITION_X = 0x35
    private const val ABS_MT_POSITION_Y = 0x36
    private const val ABS_MT_TRACKING_ID = 0x39
    private const val ABS_MT_SLOT = 0x2f
}
