package com.hyperboom.touch

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.SystemClock
import com.hyperboom.core.BoomLog
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * 连接 root 侧 [com.hyperboom.capture.root.TouchDaemon] 的客户端。
 *
 * ---
 *
 * ## 一、为什么需要它
 *
 * 触摸监听有两个可能来源：
 *
 * 1. **root daemon**（`TouchDaemon`，ppid=1，开机就在，不依赖应用）；
 * 2. **应用自己**（`TouchMonitor`，`su cat /dev/input/eventN`）。
 *
 * 两者同时存在会**读同一个设备**，同一次长按被判定两遍 ——
 * 用户看到的就是"面板弹两次"或"刚关掉又弹出来"。
 * 所以必须二选一：只要能连上 daemon，应用就**不再**自己监听。
 *
 * ## 二、为什么优先 daemon
 *
 * - daemon 是常驻的，应用被杀也还在，长按能把它叫醒；
 * - 应用侧监听是子进程，应用一死就没了，无后台时完全失效。
 *
 * 所以只要 daemon 在，就应该用 daemon。
 *
 * ## 三、连接策略
 *
 * 抽象命名空间 socket（`@hyperboom.touch`）。连不上就每隔 [RETRY_MS]
 * 重试一次，但**不是无限紧循环**：连不上三次就放弃并返回 null，
 * 让调用方退回应用自己监听 —— 不能因为 daemon 没起来就完全不工作。
 */
object TouchDaemonClient {

    private const val TAG = "TouchDaemonClient"
    const val SOCKET_NAME = "hyperboom.touch"

    /** 连接重试：3 次，每次间隔 200ms。总耗时约 0.6s，用户无感。 */
    private const val MAX_ATTEMPTS = 3
    private const val RETRY_MS = 200L

    /** 触摸回调。 */
    interface Listener {
        /**
         * 手指按下（长按判定**之前**）。
         *
         * ## 为什么必须补这一步
         *
         * 应用侧有几件事必须"按下就开始"、不能等长按成立：
         *
         * 1. **液态玻璃的折射源**：浮层带 FLAG_SECURE，一旦可见，
         *    截图里那块就是黑的。所以必须在浮层出现**之前**截一帧 ——
         *    而浮层是长按成立那一刻同步画出来的；
         * 2. 键盘状态预热、root 节点树预取（这两项走本地 [TouchMonitor]
         *    时本来就有 onPressDown，切到 daemon 之后一直缺失）。
         *
         * 默认实现留空，这样其它 Listener 实现不用改。
         */
        fun onPressDown(x: Float, y: Float) {}

        /** All contacts, not only the primary gesture finger. Event-driven, no polling. */
        fun onPointerCountChanged(count: Int) {}

        /** 长按成立（手指仍按着）。 */
        fun onLongPress(x: Float, y: Float)

        /**
         * 抬手。
         *
         * ## 为什么需要
         *
         * 应用有"按下后拖动、松手才取词"的模式（`expand_on_drag`，默认开）。
         * 它要等抬手才真正发起取词 —— daemon 不发这一步，
         * 应用就会永远停在"光晕转完、什么都没出"的状态。
         */
        fun onRelease(x: Float, y: Float)

        /**
         * 长按成立后、松手前的拖动。
         *
         * daemon 按约 60fps 节流发送，用来让识别球跟着手指走。
         */
        fun onMove(x: Float, y: Float)
    }

    @Volatile
    private var socket: LocalSocket? = null

    @Volatile
    private var reader: Thread? = null

    @Volatile
    private var running = false

    /** 最近一条坐标消息里 daemon 上报的映射旋转；-1 表示未知（旧 daemon）。 */
    @Volatile
    private var lastRotation = -1

    /**
     * 尝试连接 daemon 并开始接收事件。
     *
     * @return true 表示连上了（此后**不要**再启动 [TouchMonitor]）；
     *         false 表示 daemon 不在，调用方应退回自己的监听。
     */
    fun connect(context: Context, listener: Listener): Boolean {
        if (running) return true

        var sock: LocalSocket? = null
        for (attempt in 1..MAX_ATTEMPTS) {
            sock = runCatching {
                val s = LocalSocket()
                s.connect(
                    LocalSocketAddress(
                        SOCKET_NAME,
                        LocalSocketAddress.Namespace.ABSTRACT,
                    ),
                )
                s
            }.getOrNull()
            if (sock != null) break
            if (attempt < MAX_ATTEMPTS) {
                runCatching { Thread.sleep(RETRY_MS) }
            }
        }

        if (sock == null) {
            BoomLog.i(TAG, "daemon not reachable, fallback to local monitor")
            return false
        }

        socket = sock
        running = true

        /*
         * 把当前的时长/容差同步给 daemon。
         *
         * daemon 有自己的默认值（900ms/30px），但用户可能在设置里改过。
         * 不同步的话，"改了长按时长不生效"会再出现一次。
         */
        val p = com.hyperboom.core.Prefs(context)
        runCatching {
            sock.outputStream.write(
                ("SET " + p.longPressMs + " " + p.slopPx + "\n").toByteArray(),
            )
            sock.outputStream.flush()
        }

        reader = Thread({ readLoop(sock, listener) }, "touch-daemon-client").apply {
            isDaemon = true
            start()
        }

        BoomLog.i(TAG, "connected to touch daemon")
        return true
    }

    /**
     * 记录消息里带的 daemon 旋转（`BOOM_UP x y <rotation>`）。
     *
     * 缺字段时显式写 -1：宁可让上层知道"未知"，
     * 也不要保留上一条消息的旧值，否则一次旋转切换后会一直读错。
     */
    private fun publishRotation(parts: List<String>) {
        lastRotation = parts.getOrNull(3)?.toIntOrNull() ?: -1
    }

    /**
     * 最近一条坐标消息里 daemon 上报的映射旋转（0/1/2/3），-1 表示未知。
     *
     * 接口里不能放可变字段，所以由这个 object 统一持有；
     * 服务侧需要用它判断两侧旋转是否一致（横屏坐标错位排查）。
     */
    fun sourceRotation(): Int = lastRotation

    private fun readLoop(sock: LocalSocket, listener: Listener) {
        try {
            BufferedReader(InputStreamReader(sock.inputStream)).use { input ->
                while (running) {
                    val line = input.readLine() ?: break
                    /*
                     * 协议：`BOOM <x> <y>`
                     *
                     * 只用空格分隔，不用 JSON —— root 侧手写 JSON 容易出错，
                     * 而这条消息只有三个字段，没必要。
                     */
                    when {
                        line.startsWith("BOOM_CONTACTS ") -> {
                            val count = line.substringAfter(' ').toIntOrNull()
                            if (count != null && count in 0..64) runCatching { listener.onPointerCountChanged(count) }
                        }
                        /*
                         * 按下（长按判定之前）。
                         *
                         * 必须排在 `BOOM ` 之前判断 —— 否则 "BOOM_DOWN 1 2"
                         * 会先被 `startsWith("BOOM ")` 匹配成一次长按成立
                         * （好在那条分支要求 `BOOM ` 带空格，而这里是 `BOOM_`，
                         * 实际不会误匹配；但顺序写对更省心）。
                         */
                        line.startsWith("BOOM_DOWN ") -> {
                            val parts = line.split(" ")
                            if (parts.size >= 3) {
                                val x = parts[1].toFloatOrNull()
                                val y = parts[2].toFloatOrNull()
                                if (x != null && y != null) {
                                    publishRotation(parts)
                                    runCatching { listener.onPressDown(x, y) }
                                        .onFailure { BoomLog.w(TAG, "onPressDown threw", it) }
                                }
                            } else {
                                BoomLog.w(TAG, "BOOM_DOWN malformed: $line")
                            }
                        }
                        line.startsWith("BOOM_MOVE ") -> {
                            val parts = line.split(" ")
                            if (parts.size >= 3) {
                                val x = parts[1].toFloatOrNull()
                                val y = parts[2].toFloatOrNull()
                                if (x != null && y != null) {
                                    publishRotation(parts)
                                    runCatching { listener.onMove(x, y) }
                                }
                            }
                        }
                        line.startsWith("BOOM_UP ") -> {
                            val parts = line.split(" ")
                            if (parts.size >= 3) {
                                val x = parts[1].toFloatOrNull()
                                val y = parts[2].toFloatOrNull()
                                if (x != null && y != null) {
                                    publishRotation(parts)
                                    runCatching { listener.onRelease(x, y) }
                                }
                            }
                        }
                        line.startsWith("BOOM ") -> {
                            val parts = line.split(" ")
                            if (parts.size >= 3) {
                                val x = parts[1].toFloatOrNull()
                                val y = parts[2].toFloatOrNull()
                                if (x != null && y != null) {
                                    runCatching { listener.onLongPress(x, y) }
                                }
                            }
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            BoomLog.w(TAG, "read loop ended: " + t.javaClass.simpleName)
        } finally {
            BoomLog.i(TAG, "disconnected from touch daemon")
            running = false
        }
    }

    fun disconnect() {
        running = false
        runCatching { socket?.close() }
        socket = null
        reader = null
    }

    fun isConnected(): Boolean = running
}
