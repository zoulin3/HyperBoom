package com.hyperboom.capture.root

import android.app.UiAutomation
import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Rect
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import org.json.JSONObject
import com.hyperboom.core.SystemUiWindowPolicy
import com.hyperboom.capture.CaptureBounds
import com.hyperboom.capture.PortalRoutingPolicy
import com.hyperboom.capture.ocr.OcrRegionPolicy
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

object RootNodeMain {
    /**
     * 「按住说话」类手势控件的文字标签。
     *
     * 这些位置长按本来有明确语义（录音），在它们上面弹取词面板是纯干扰。
     * 只做**整块文字包含匹配**，不做模糊相似 —— 误杀一句正文里的
     * "按住说话"字样比漏一次判断更让人意外。
     */
    private val HOLD_LABELS = listOf(
        "按住说话",
        "按住 说话",
        "松开发送",
        "上滑取消",
        "按住录音",
        "按住录制",
        "HoldtoTalk",
        "HoldtoRecord",
        "hoLdtoTalk",
        "Holdtotalk",
    )

    /**
     * 字宽 / 行高 的物理比值（与字号无关）。
     *
     * CJK 方块字实测：字宽 ≈ 0.95em、行高 ≈ 1.32em → 约 0.72。
     * 用于 [offsetInBlock] 反推文字块折成了几行。
     */
    private const val CHAR_WIDTH_TO_LINE_HEIGHT = 0.72f

    private const val MAX_NODES = 4000

    /**
     * 空闲多少自动退出并释放 UiAutomation 会话。
     *
     * ## 为什么从 90 秒改成 30 分钟
     *
     * 用户原话：「如果上后台再重新打开一次，第一次识别必定很卡」。
     *
     * 90 秒太短 —— 切出去回个消息、看一眼别的东西，会话就被这里主动释放。
     * 等切回来再长按，要重新 su + app_process + 连 UiAutomation，
     * 实测 1.1 秒，那正是他感觉到的"卡"。
     *
     * ## 为什么不干脆不退出
     *
     * UiAutomation 是**全系统独占**的：长期攥着，别的同类工具
     * （HyperDragShare 等）就连不上。所以仍要有兜底退出，
     * 只是把窗口放到"用户真的不用了"的量级。
     *
     * 30 分钟覆盖绝大多数"切出去一会儿"的场景；真正长期不用时
     * 仍会释放。父进程的宽限期见 [PARENT_GONE_GRACE_MS]，那是另一层保护。
     */
    private const val IDLE_EXIT_MS = 30 * 60_000L

    /**
     * 父进程消失后的宽限期。
     *
     * ## ⚠️ 必须很短（8 秒），不要想当然调大
     *
     * 曾经为了"切后台回来不用重建会话"把这里调到 10 分钟，
     * 结果**把取词彻底搞坏了**：
     *
     * 会话是绑在**客户端进程的 stdin/stdout 管道**上的。
     * 应用进程一死，管道就断了，这个 root 进程再也收不到任何命令，
     * **新进程根本不可能复用它** —— 所谓"复用"从头就是错的。
     *
     * 而它还攥着全系统独占的 UiAutomation，于是新会话必然撞墙：
     *
     * ```
     * root node not ready: no response
     * UiAutomationService ... already registered!
     * ```
     *
     * 用户看到的就是「全部转很久然后不识别」，而且一坏就是十分钟。
     *
     * 现在只留 8 秒：覆盖"管道抖动 / 客户端瞬间重启"，
     * 一旦确认父进程真的没了就立刻释放会话，让下一个进程能接上。
     */
    private const val PARENT_GONE_GRACE_MS = 8_000L

    /** 目标进程是否还活着（用 /proc 判断，不需要任何权限）。 */
    private fun isProcessAlive(pid: Int): Boolean {
        if (pid <= 0) return false
        return try {
            java.io.File("/proc/$pid").exists()
        } catch (_: Throwable) {
            false
        }
    }
    private const val TRAVERSE_BUDGET_MS = 1000L
    /**
     * 取词字数硬上限。
     *
     * 只做上限，不再向周边扩张 —— 早期按 700 字补上下文，把相邻段落、
     * 标题栏、底部按钮全卷了进来，用户看到的就是"识别内容太广"。
     * 参考实现（BigBang）只炸最近那**一个**段落。
     */
    private const val MAX_CHARS = 220

    @JvmStatic
    fun main(args: Array<String>) {
        val serve = args.any { it == "--serve" }
        val parentPid = args.firstOrNull { it.startsWith("--parent=") }
            ?.removePrefix("--parent=")?.toIntOrNull() ?: -1
        Looper.prepareMainLooper()
        val connectionType = Class.forName("android.app.IUiAutomationConnection")
        val connectionCtor = Class.forName("android.app.UiAutomationConnection").getDeclaredConstructor()
        val automationCtor = UiAutomation::class.java
            .getDeclaredConstructor(Looper::class.java, connectionType)
        val connect = UiAutomation::class.java
            .getDeclaredMethod("connectWithTimeout", Int::class.javaPrimitiveType, Long::class.javaPrimitiveType)
        val thread = HandlerThread("HyperBoomRootNode").apply { start() }
        val automation = automationCtor.newInstance(thread.looper, connectionCtor.newInstance()) as UiAutomation
        try {
            connect.invoke(automation, UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES, 2000L)
            val info = automation.serviceInfo
            val requiredFlags = AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            info.flags = info.flags or requiredFlags
            automation.serviceInfo = info
            /*
             * 回读确认 flag 真的生效。
             *
             * 没有这个 flag 时 `getWindows()` 只返回活动窗口一个，
             * 输入法窗口根本不在列表里 —— 输入法规避会静默失效，
             * 表现为"长按键盘照样炸出候选词"，而代码看起来完全正确。
             * 启动时打一行，出问题能立刻定位。
             */
            val applied = automation.serviceInfo.flags and
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS != 0
            System.err.println("interactive windows flag=" + applied)
            System.err.println("node access flags=" + automation.serviceInfo.flags + " required=" + requiredFlags)
        } catch (error: Throwable) {
            val cause = (error as? java.lang.reflect.InvocationTargetException)?.cause ?: error
            System.err.println("connection failed: " + cause)
            /*
             * 连接失败必须真正退出。
             *
             * ## 为什么这行不能省
             * 主线程 Looper 已经在上面 prepareMainLooper() 起来了，
             * 少这一行进程不会结束，只是卡在空转 —— 而客户端每次长按都会
             * 重试连接，于是 /proc 里堆出一串 app_process，每个都攥着
             * 一半初始化状态。日志里 "already registered!" 重复几十次、
             * 设备内存被慢慢吃掉的根因就在这里。
             */
            runCatching { System.out.flush() }
            Runtime.getRuntime().halt(2)
            return
        }
        println(JSONObject().put("ready", true).put("pid", android.os.Process.myPid()))
        System.out.flush()

        /*
         * 看门狗：一段时间没有任何请求就自杀。
         *
         * ## 为什么必须有
         * UiAutomation 会话是**全系统独占**的。这个进程只要活着就攥着它，
         * 别的取词工具（包括本应用重启后的新实例）全部连不上，
         * 报的就是 `UiAutomationService ... already registered!`。
         *
         * 而客户端可能在不通知的情况下消失：应用被强杀、系统清理、
         * 管道还没断但已经没人读写了。那时 readLine() 会一直阻塞，
         * 进程永远不退出，会话也就永远不释放 —— 这是"root 取词突然
         * 全线失效、必须手动杀进程才能恢复"的真正原因。
         */
        val lastActivity = java.util.concurrent.atomic.AtomicLong(SystemClock.uptimeMillis())

        /* 父进程消失的时刻；0 表示父进程正常。 */
        val parentGoneAt = java.util.concurrent.atomic.AtomicLong(0L)
        Thread({
            while (true) {
                Thread.sleep(2_000L)
                /*
                 * 父进程生命线。
                 *
                 * ## 这是"杀后台就不行、等几分钟又好了"的根因
                 * 本进程是 `su -c app_process` 起的，**root 身份、独立于应用**。
                 * 用户杀后台只会杀掉应用进程，这个进程继续活着，
                 * 而它攥着全系统独占的 UiAutomation 会话 ——
                 * 应用重开后连不上，一直要等看门狗 90 秒自杀才恢复，
                 * 用户看到的就是"过几分钟自己又好了"。
                 *
                 * 所以：客户端一死，立刻跟着退出，把会话让出来。
                 */
                /*
                 * ==================== 父进程消失后不要立刻自杀 ====================
                 *
                 * ## 用户报的问题
                 * 「切后台再回来，第一次识别必定很卡。」
                 *
                 * ## 根因
                 * 原来的逻辑是父进程一死就 `halt(0)`，把 UiAutomation 让出来。
                 * 但切后台时系统很可能杀掉了应用进程 —— 于是这个 root 会话
                 * 跟着自杀。等用户切回来，应用是新进程、要**重建会话**，
                 * 而建会话（起 app_process + 连 UiAutomation）正是那 1~2 秒。
                 *
                 * ## 现在
                 * 父进程消失后进入**宽限期**（[PARENT_GONE_GRACE_MS]）：
                 * - 期间有新请求进来 → 说明应用已经回来了，继续服务；
                 * - 宽限期过完仍无人用 → 才真正退出、释放会话。
                 *
                 * 这样"切后台再回来"能直接复用会话，第一次也快。
                 * 而真正长期不用时仍会释放，不会长期占着全系统独占的
                 * UiAutomation。
                 */
                val parent = parentPid
                if (parent > 0 && !isProcessAlive(parent)) {
                    val goneSince = parentGoneAt.get()
                    if (goneSince == 0L) {
                        parentGoneAt.set(SystemClock.uptimeMillis())
                        System.err.println("parent " + parent + " gone, holding session")
                    } else if (SystemClock.uptimeMillis() - goneSince > PARENT_GONE_GRACE_MS) {
                        System.err.println("parent gone too long, releasing UiAutomation")
                        Runtime.getRuntime().halt(0)
                    }
                } else {
                    /* 父进程回来了（或本来就是活的）：清除宽限期标记。 */
                    if (parentGoneAt.get() != 0L) {
                        parentGoneAt.set(0L)
                        System.err.println("parent alive again, keeping session")
                    }
                }
                val idle = SystemClock.uptimeMillis() - lastActivity.get()
                if (idle > IDLE_EXIT_MS) {
                    System.err.println("idle " + idle + "ms, releasing UiAutomation")
                    Runtime.getRuntime().halt(0)
                }
            }
        }, "root-node-life-watchdog").apply {
            isDaemon = true
            start()
        }

        BufferedReader(InputStreamReader(System.`in`, StandardCharsets.UTF_8)).use { input ->
            while (true) {
                val line = input.readLine() ?: break
                lastActivity.set(SystemClock.uptimeMillis())
                val started = SystemClock.uptimeMillis()
                var requestId = ""
                val result = try {
                    val request = JSONObject(line)
                    requestId = request.optString("request_id")
                    when (request.optString("op", "capture")) {
                        /*
                         * 截图操作：在 helper 内用 `UiAutomation.takeScreenshot()`。
                         *
                         * ## 为什么搬到 helper 里
                         *
                         * 原来主进程跑 `su screencap -p` 写 PNG 到文件再读回来，
                         * 实测 797~1066ms：两次跨进程 + PNG 编码 + 磁盘 IO。
                         *
                         * helper 里已经有 UiAutomation 会话，直接
                         * `takeScreenshot()` 拿 Bitmap，190~382ms 就够 ——
                         * 少一次 su 启动、少一次编解码、少一次落盘。
                         */
                        "screenshot" -> screenshot(automation, request)
                        else -> capture(automation, request)
                    }
                } catch (e: Throwable) {
                    JSONObject().put("found", false).put("error", e.javaClass.simpleName)
                }
                if(requestId.isNotEmpty()) result.put("request_id",requestId)
                result.put("elapsed_ms", SystemClock.uptimeMillis() - started)
                println(result)
                System.out.flush()
                if (!serve) break
            }
        }
    }

    private data class Block(
        val node: NodeCapturePolicy.Node,
        /** 系统接口给出的精确字符下标；null 表示不可用（退回几何估算）。 */
        val preciseAnchor: Int? = null,
    ) {
        val text: String get() = node.value
        val left: Int get() = node.bounds.left
        val top: Int get() = node.bounds.top
        val right: Int get() = node.bounds.right
        val bottom: Int get() = node.bounds.bottom
        val id: Int get() = node.id
    }

    private data class PressRoot(val token: String, val startedAt: Long, val windowId: Int, val node: AccessibilityNodeInfo)
    private var pressedRoot: PressRoot? = null
    private var pressedSafety: com.hyperboom.capture.PressedWindowSafety? = null
    private fun clearPressedRoot() { pressedRoot?.node?.recycle(); pressedRoot = null }

    /**
     * 第二遍遍历的放大预算。
     *
     * ## 为什么需要第二遍
     *
     * QQ 的聊天页 / 空间页节点数远超微信：第一遍 4000 节点 / 1000ms 常常**刚好不够**，
     * 于是 `incomplete = true`，整次取词直接返回 `traversal_incomplete` ——
     * 用户看到的就是「页面信息还没有读取完整 / 节点过多或仍在加载」，而且
     * 这条 reason 不允许 OCR 兜底（见 [RootNodeClient.CaptureOutcome.canOcr]），
     * 结果是一点文字都拿不到。
     *
     * 现在第一遍不完整时，用放大后的预算**在同一棵 root 上接着扫**：
     * - 不清空已得结果，visited 累计，只补扫剩下没走到的部分；
     * - 只多花时间，不改变任何安全判定（密码框、外部窗口照旧收集）；
     * - 只有第一遍失败才会走到这里，正常页面零额外开销；
     * - 仍然不完整才真的返回 traversal_incomplete。
     *
     * 续扫预算 1600ms 而不是旧实现的 2500ms：真机上 QQ 文章页续扫只需要
     * 再走十几个节点（230 → 244），1600ms 绰绰有余，同时给 OCR 兜底留出
     * 3000ms 总窗口里剩下的部分。
     */
    private const val MAX_NODES_RETRY = 12000
    private const val TRAVERSE_BUDGET_RETRY_MS = 1600L

    private class Scan(val controlProbe: Boolean = false, val x: Float = 0f, val y: Float = 0f) {
        var nodeLimit = if (controlProbe) 600 else MAX_NODES
        var budgetMs = if (controlProbe) 180L else TRAVERSE_BUDGET_MS
        val nodes = mutableListOf<NodeCapturePolicy.Node>()
        var visited = 0
        var incomplete = false
        /** 子树被触点剪枝掉的次数（只统计 controlProbe，不改变任何判定）。 */
        var pruned = 0
        /** 按窗口/根出处的节点计数，诊断用。 */
        val perBranch = HashMap<String, Int>()
        val foreignBounds = mutableListOf<Rect>()
    }

    private fun Rect.geometry() = CaptureBounds(left, top, right, bottom)
    private fun CaptureBounds.androidRect() = Rect(left, top, right, bottom)

    /**
     * 在 helper 内截图并裁剪，返回 **Base64 编码的 JPEG**。
     *
     * ## 为什么不返回 PNG
     * PNG 无损但体积大 3~5 倍，跨进程传 Base64 会慢很多；
     * OCR 对压缩不敏感，JPEG 95% 完全够用。
     *
     * ## 为什么在这里裁
     * 裁剪矩形由调用方给出（已经过 WMS 遮挡计算），
     * 传整屏回去再裁等于多传 90% 的像素。
     */
    private fun screenshot(automation: UiAutomation, request: JSONObject): JSONObject {
        val absent = JSONObject().put("found", false)
        val exclusion = SystemUiWindowPolicy.exclusionReason(SystemUiWindowPolicy.readNativeWindowDump(), 0)
        if (exclusion != null) return absent.put("reason", exclusion)
        val started = SystemClock.uptimeMillis()

        val full = runCatching { automation.takeScreenshot() }.getOrNull()
        if (full == null) {
            System.err.println("screenshot: takeScreenshot returned null")
            return absent.put("reason", "screenshot_failed")
        }
        val shotMs = SystemClock.uptimeMillis() - started

        val cropLeft = request.optInt("left", -1)
        val cropTop = request.optInt("top", -1)
        val cropRight = request.optInt("right", -1)
        val cropBottom = request.optInt("bottom", -1)
        val wantCrop = cropRight > cropLeft && cropBottom > cropTop

        var cropped: android.graphics.Bitmap? = null
        return try {
            val region = if (wantCrop) {
                val rect = Rect(cropLeft, cropTop, cropRight, cropBottom)
                // 裁剪框必须落在屏幕内，否则说明坐标已经不对了
                if (!Rect(0, 0, full.width, full.height).contains(rect) || rect.isEmpty) {
                    return absent.put("reason", "crop_out_of_screen")
                }
                rect
            } else {
                Rect(0, 0, full.width, full.height)
            }

            cropped = if (region.width() == full.width && region.height() == full.height) {
                full
            } else {
                android.graphics.Bitmap.createBitmap(
                    full, region.left, region.top, region.width(), region.height(),
                )
            }

            val bytes = java.io.ByteArrayOutputStream()
            if (!cropped!!.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, bytes)) {
                return absent.put("reason", "encode_failed")
            }
            val totalMs = SystemClock.uptimeMillis() - started
            System.err.println(
                "screenshot: ${region.width()}x${region.height()} shot=${shotMs}ms total=${totalMs}ms",
            )
            JSONObject()
                .put("found", true)
                .put("left", region.left)
                .put("top", region.top)
                .put("right", region.right)
                .put("bottom", region.bottom)
                .put("width", cropped!!.width)
                .put("height", cropped!!.height)
                .put("shot_ms", shotMs)
                .put("crop", JSONObject().put("left", region.left).put("top", region.top)
                    .put("right", region.right).put("bottom", region.bottom))
                .put("image_base64", android.util.Base64.encodeToString(bytes.toByteArray(), android.util.Base64.NO_WRAP))
        } catch (error: Throwable) {
            System.err.println("screenshot failed: " + error.javaClass.simpleName)
            absent.put("reason", "screenshot_error")
        } finally {
            // cropped 与 full 可能是同一个对象，只能回收一次
            if (cropped != null && cropped !== full && !cropped!!.isRecycled) {
                runCatching { cropped!!.recycle() }
            }
            if (!full.isRecycled) runCatching { full.recycle() }
        }
    }

    private fun capture(automation: UiAutomation, request: JSONObject): JSONObject {
        val absent = JSONObject().put("found", false)
        val controlsOnly = request.optString("op") == "hold_control"
        /*
         * 诊断开关：返回「本次扫描到的节点分布」，而不是只返回取词结果。
         *
         * 节点树慢的根因通常只有一个 —— **遍历到了多少节点**。
         * 这个开关让我们在现场直接量一遍，不用靠猜：
         * 同一次长按既拿取词结果，又能看到 visited / 各节点耗时，
         * 从而判断瓶颈是「树太大」还是「单节点 IPC 太贵」。
         */
        val probe = request.optBoolean("probe_traverse", false)
        val verifiedVoiceIds = WeChatVoiceResource.verifiedIds(request.optString("pkg"),request.optLong("wechat_version_code",-1L))
        val x = request.optDouble("x", 0.0).toFloat()
        val y = request.optDouble("y", 0.0).toFloat()
        val screenW = request.optInt("width", 0)
        val screenH = request.optInt("height", 0)
        val wantPkg = request.optString("pkg", "")
        val blocked = request.optJSONArray("blocked")
        if (blocked != null && wantPkg.isNotEmpty()) {
            for (i in 0 until blocked.length()) {
                if (blocked.optString(i) == wantPkg) return absent.put("reason", "excluded_app")
            }
        }
        /*
         * ==================== 窗口枚举（顺序有硬性要求）====================
         *
         * `clearCache()` 必须在 `getWindows()` 之前调用，而这两步又必须
         * 在 `getRootInActiveWindow()` 之前完成 —— 否则拿到的可能是
         * 上一帧的窗口列表，输入法刚弹出/刚收起时会误判。
         *
         * `getWindows()` 依赖 serviceInfo 里的
         * `FLAG_RETRIEVE_INTERACTIVE_WINDOWS`（见 main() 里设置的 flags），
         * 没有这个 flag 只会返回当前活动窗口一个，输入法窗口根本不在列表里，
         * 规避就形同虚设。
         */
        // Foreground package is still the app underneath a shade/control center.
        // Check the actual default-display system windows before reading any node.
        val windowDump = SystemUiWindowPolicy.readNativeWindowDump()
        val exclusion = SystemUiWindowPolicy.exclusionReason(windowDump, 0)
        if (exclusion != null) return absent.put("reason", exclusion)
        val encodedOrigin = request.optJSONObject("press_content_window")
        val origin = encodedOrigin?.let { encoded ->
            val visible = encoded.optJSONArray("initially_visible")
            com.hyperboom.capture.PressContentWindow(encoded.optString("token"),encoded.optString("pkg"),encoded.optInt("uid",-1),
                encoded.optString("name"),CaptureBounds(encoded.optInt("left"),encoded.optInt("top"),encoded.optInt("right"),encoded.optInt("bottom")),
                encoded.optLong("started_at"),encoded.optString("activity").takeIf { it.isNotBlank() },
                (0 until minOf(visible?.length() ?: 0,160)).map { visible!!.optString(it) }.toSet())
        }
        if (origin == null || pressedRoot?.let { it.token != origin.token || it.startedAt != origin.startedAt } == true) clearPressedRoot()
        if (origin == null || pressedSafety?.origin != origin) pressedSafety = null
        val validation = origin?.let {
            if (it.packageName != wantPkg) com.hyperboom.capture.PressContentWindowPolicy.Validation(false,"window_changed",emptyList())
            else com.hyperboom.capture.PressContentWindowPolicy.validate(it,windowDump,x,y,SystemClock.elapsedRealtime())
        }
        if (validation?.valid == false) return absent.put("reason",validation.reason)
        val preferredId = encodedOrigin?.optInt("preferred_window_id",-1)?.takeIf { it >= 0 } ?: pressedRoot?.windowId ?: -1
        automation.clearCache()
        val windows = automation.windows

        /*
         * ==================== 输入法定点规避（第一优先级）====================
         *
         * 长按落在软键盘上时绝对不能出词：
         * - 那里没有"用户想读的文字"，只有按键字母和候选词；
         * - 会把候选词、拼音串炸出来，看起来像乱码；
         * - 还可能顺手把输入框里没发出去的半句话读走。
         *
         * ## 判据
         * 遍历所有 `TYPE_INPUT_METHOD` 窗口的屏幕区域，触点命中任意一个
         * 就直接判为排除，**连节点树都不用遍历**。
         *
         * ## 为什么用 float 显式比较，而不是 Rect.contains
         * `Rect.contains(int, int)` 要求先 `toInt()`，触点 x=639.7 会被
         * 截成 639。窗口左边界正好是 639 时，实际在窗外却被判成窗内；
         * 反过来右边界 959 时，959.0 在窗外、959.4 也在窗外，但截断后
         * 两者都变成 959 —— 边界行为不可预测。
         *
         * 这里与上游一致，直接用 float 做半开区间比较：
         * `x >= left && x < right && y >= top && y < bottom`。
         *
         * ## 为什么每次新建 Rect
         * 早期实现复用一个 `Rect` 实例给两个循环，靠"每次循环开头重新
         * getBoundsInScreen"来保证正确。这很脆弱：一旦某个分支提前
         * continue 忘了赋值，就会拿上一个窗口的矩形做判断。
         * 每次新建的代价可以忽略（窗口数量个位数）。
         */
        var target: AccessibilityNodeInfo? = null
        var targetLayer: Int? = null
        val windowBounds = Rect()
        val windowOcclusions = mutableListOf<Rect>()
        try {
            for (window in windows) {
                if (window.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue
                val inputBounds = Rect()
                window.getBoundsInScreen(inputBounds)
                if (!inputBounds.isEmpty) windowOcclusions.add(Rect(inputBounds))
                if (x >= inputBounds.left && x < inputBounds.right &&
                    y >= inputBounds.top && y < inputBounds.bottom
                ) {
                    return absent.put("reason", "excluded_input_method")
                }
            }

            /*
             * ==================== 定位目标应用窗口 ====================
             *
             * 只认 `TYPE_APPLICATION`：浮层、对话框、输入法都不是"用户
             * 正在读的那个界面"。触点必须落在窗口内，包名还要与前台一致
             * （防止把上层浮窗的内容当成本应用的）。
             */
            val candidates = if (origin == null) windows else windows.sortedWith(
                compareBy<AccessibilityWindowInfo> { if (it.id==preferredId) 0 else 1 }.thenByDescending {
                    val b=Rect();it.getBoundsInScreen(b);b.width().toLong()*b.height()
                })
            for (window in candidates) {
                if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION && window.id != preferredId) continue
                val appBounds = Rect()
                window.getBoundsInScreen(appBounds)
                if (x < appBounds.left || x >= appBounds.right ||
                    y < appBounds.top || y >= appBounds.bottom
                ) {
                    continue
                }
                if (origin != null) {
                    val title = window.title?.toString().orEmpty()
                    if (title.startsWith("PopupWindow:")) continue
                    if (window.id != preferredId && validation?.nativePopupFocused == true && window.isFocused) continue
                    // Accessibility bounds may cover only the image/letterboxed content.
                    // WMS supplies the actual app frame; never require a 90%-screen node.
                }
                val r = window.root ?: continue
                val pkg = r.packageName?.toString().orEmpty()
                if (wantPkg.isNotEmpty() && pkg != wantPkg) {
                    r.recycle()
                    continue
                }
                target = r
                targetLayer = window.layer
                windowBounds.set(validation?.currentBounds?.androidRect() ?: origin?.bounds?.androidRect() ?: appBounds)
                break
            }
            // UiAutomation geometry is an independent safety source when WMS metadata is incomplete.
            val layer = targetLayer
            if (layer != null) for (window in windows) {
                if (window.layer <= layer || window.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue
                val aboveRoot = window.root
                try {
                    val abovePkg = aboveRoot?.packageName?.toString().orEmpty()
                    if (abovePkg == "com.hyperboom" || aboveRoot?.isVisibleToUser == false) continue
                    val obstacle = Rect()
                    window.getBoundsInScreen(obstacle)
                    if (!obstacle.isEmpty) windowOcclusions.add(obstacle)
                } finally {
                    aboveRoot?.recycle()
                }
            }
        } finally {
            /*
             * 窗口对象必须回收，但**不能回收 target 的 root** ——
             * 它是从 window.root 拿到的独立引用，后面还要用它遍历。
             */
            for (window in windows) window.recycle()
        }
        // Active-window fallback alone would point at the new toolbar, not the content.
        val cachedRoot = if (target == null && origin != null) pressedRoot?.takeIf {
            it.token == origin.token && it.startedAt == origin.startedAt
        }?.let { retained ->
            val live = AccessibilityNodeInfo.obtain(retained.node)
            if (runCatching { live.refresh() }.getOrDefault(false)) live else { live.recycle(); null }
        } else null
        val root = target ?: cachedRoot ?: run {
            val active = automation.rootInActiveWindow ?: return@run null
            if (origin == null) return@run active
            val activeBounds = Rect().also { active.getBoundsInScreen(it) }.geometry()
            val sameSource = active.packageName?.toString() == wantPkg
            val knownContentId = active.windowId == preferredId && preferredId >= 0
            val safeUnfocusedContent = validation?.nativePopupFocused != true &&
                activeBounds.contains(x,y) && activeBounds.intersects(origin.bounds)
            if (sameSource && (knownContentId || safeUnfocusedContent)) active else { active.recycle(); null }
        }
        if (root == null) {
            // Losing accessibility focus under a native toolbar does NOT mean WMS lost
            // the app. Reuse only a completed, same-gesture safety audit, never stale text.
            val safety = pressedSafety?.takeIf {
                it.reusable("no_window",origin,validation?.valid == true,SystemClock.elapsedRealtime())
            }
            if (!controlsOnly && safety != null && origin != null) {
                return missingRootFallback(windowDump.orEmpty(),origin,safety,x,y,screenW,screenH,
                    request.optDouble("density",1.0).toFloat(),windowOcclusions,validation?.nativePopupBounds.orEmpty(),validation?.nativePopupTokens.orEmpty())
            }
            System.err.println("no accessible content root: pinned=${origin != null} preferred=$preferredId windows=${windows.size}")
            return absent.put("reason", "no_window")
        }
        // The active root fallback may belong to SystemUI, not wantPkg. Reject its real
        // source before traverse(), including plugin-owned control-center contents.
        val rootPackage = runCatching { root.packageName?.toString().orEmpty() }.getOrDefault("")
        if (SystemUiWindowPolicy.isSystemUiPackage(rootPackage)) {
            root.recycle()
            return absent.put("reason", SystemUiWindowPolicy.EXCLUDED_SYSTEM_UI)
        }
        if (blocked != null && rootPackage.isNotEmpty()) {
            for (i in 0 until blocked.length()) {
                if (blocked.optString(i) == rootPackage) {
                    root.recycle()
                    return absent.put("reason", "excluded_app")
                }
            }
        }
        /*
         * windowBounds 兜底。
         *
         * 上面只对 TYPE_APPLICATION 窗口赋值。微信这类应用的主窗口
         * 有时报成别的类型（或者 rootInActiveWindow 拿到的窗口
         * 不在 windows 列表里），此时 windowBounds 是空矩形，
         * safeOcrRegion 会因为 window.isEmpty 直接返回 null，
         * 精准裁剪就永远不生效。
         *
         * 拿不到窗口矩形时退回整屏 —— 至少能算出区域，
         * 再靠"与密码框相交就否决"这道关卡保证安全。
         */
        if (wantPkg.isNotEmpty() && rootPackage.isNotEmpty() && rootPackage != wantPkg) {
            root.recycle()
            return absent.put("reason", "window_changed")
        }
        if (origin != null) windowBounds.set((validation?.currentBounds ?: origin.bounds).androidRect())
        if (windowBounds.isEmpty) root.getBoundsInScreen(windowBounds)
        if (windowBounds.isEmpty) {
            root.recycle()
            return absent.put("reason", "no_window")
        }
        if (!windowBounds.geometry().contains(x, y)) {
            root.recycle()
            return absent.put("reason", "outside_window")
        }
        /*
         * ==================== 窗口身份复核（遍历前后各取一次）====================
         *
         * ## 解决「按到的是上一页的文字」
         *
         * 遍历整棵节点树要 20~200ms。这段时间里用户可能已经滑走了、
         * 切了窗口、或者应用自己弹了个新页面。结果是：
         * 手指明明按在新页面上，炸出来的却是旧页面的文字，
         * 位置还对不上 —— 用户理解为"炸错了"。
         *
         * 判据只能是**遍历后再取一次活动窗口**：windowId 或包名变了就丢弃。
         * 不能靠"按下的瞬间"判断，因为那时窗口是对的。
         *
         * 遍历期间应用可能退到后台，此时拿不到活动窗口；
         * 拿不到就是拿不到，同样按 window_changed 处理，宁可不出词。
         */
        val beforeWindowId = runCatching { root.windowId }.getOrDefault(-1)
        if (origin != null && beforeWindowId >= 0) {
            clearPressedRoot()
            pressedRoot = PressRoot(origin.token,origin.startedAt,beforeWindowId,AccessibilityNodeInfo.obtain(root))
            absent.put("window_id",beforeWindowId)
            System.err.println("pressed content window pinned id=$beforeWindowId popup=${validation?.nativePopupBounds?.size ?: 0}")
        }
        val beforePkg = runCatching { root.packageName?.toString().orEmpty() }.getOrDefault("")

        val started = SystemClock.uptimeMillis()
        val blocks = mutableListOf<Block>()
        /*
         * 密码框矩形：既要用来剔除相交的文字块，也要回传给主进程
         * 让 OCR 兜底知道哪块区域绝对不能截图。
         */
        val passwords = mutableListOf<Rect>()
        val scan = Scan(controlsOnly,x,y)
        val density = request.optDouble("density", 1.0).toFloat()
        try {
            // A WeChat root may expose bounds for its content pane only, while the
            // real ChatFooter button lives outside that rectangle. Indexed lookup
            // reaches the verified button without a guessed parent-bounds traversal.
            for (viewId in verifiedVoiceIds) {
                val indexed = runCatching { root.findAccessibilityNodeInfosByViewId(viewId) }.getOrDefault(emptyList())
                indexed.forEachIndexed { index,node ->
                    try {
                        if(index < 8 && node.windowId == beforeWindowId && !node.isPassword) {
                            val bounds=Rect().also { node.getBoundsInScreen(it) }
                            val fact=snapshotControlNode(node,-100-index,null,rootPackage,bounds)
                            if(fact.packageName==rootPackage && fact.viewId==viewId) scan.nodes.add(fact)
                        }
                    } finally { node.recycle() }
                }
            }
            traverse(root, 0, blocks, passwords, started, scan, density, rootPackage)
            /*
             * ==================== 续扫，而不是重扫 ====================
             *
             * ## 旧实现为什么慢
             *
             * 第一遍撞到 4000 节点 / 1000ms 预算后，旧代码把 blocks、nodes、
             * foreignBounds 全部清空，再用 12000 节点 / 2500ms **从头**扫一遍。
             *
             * 真机数据（QQ 公众号文章页）：
             *
             *     traversal incomplete at visited=230; retrying with larger budget
             *     retry done visited=244 incomplete=false blocks=50
             *
             * 差 14 个节点就扫完了，却要从根重走 —— 白烧一整个遍历，
             * 于是一次长按 root=2324ms，四次里有四次直接 3000ms 超时。
             *
             * ## 现在
             *
             * 不清空任何已得结果，直接**放宽预算继续扫同一棵树**：
             * `visited` 保持累加，所以第一遍的 230 个节点直接被计入第二遍的额度，
             * 只需要再走剩下的那十几个。语义上第二遍只是"同一遍扫描的超时延长"。
             *
             * 完整性判定与旧实现完全等价：只有真的走完（visited 未超限且未超时）
             * 才会把 incomplete 置回 false，安全审计的结论一个字都没变。
             */
            if (scan.incomplete && !controlsOnly) {
                System.err.println(
                    "traversal budget hit at visited=${scan.visited} " +
                        "(${SystemClock.uptimeMillis() - started}ms); continuing with larger budget",
                )
                scan.incomplete = false
                scan.nodeLimit = MAX_NODES_RETRY
                scan.budgetMs = TRAVERSE_BUDGET_RETRY_MS
                /*
                 * 时间基准**重置**而不是沿用 started：续扫的预算是"再给多少"，
                 * 不是"整次总共多少"。否则沿用原 started 会让第二遍一开始就超时。
                 * visited 不重置，所以节点额度是累计的，不会重复计入。
                 */
                traverse(root, 0, blocks, passwords, SystemClock.uptimeMillis(), scan, density, rootPackage)
                System.err.println(
                    "continue done visited=${scan.visited} incomplete=${scan.incomplete} blocks=${blocks.size} " +
                        "total=${SystemClock.uptimeMillis() - started}ms",
                )
            }
        } finally {
            root.recycle()
        }
        /*
         * 节点分布诊断。
         *
         * 只在开启探针时计算，且只做一次分组统计 —— 不参与任何取词判定。
         * 输出 format: visited/节点数/耗时/剪枝次数/各分支节点数/top 类名,
         * 用来判断"节点树慢"到底慢在整棵树太大，还是慢在单个节点的 IPC。
         */
        val traverseMs = SystemClock.uptimeMillis() - started
        if (probe) {
            val classes = scan.nodes.groupingBy { it.className.substringAfterLast('.').take(24) }
                .eachCount().entries.sortedByDescending { it.value }.take(8)
                .joinToString(",") { it.key + ":" + it.value }
            val branches = scan.perBranch.entries.joinToString(",") { it.key + ":" + it.value }
            absent.put("probe", JSONObject().put("visited", scan.visited).put("nodes", scan.nodes.size)
                .put("blocks", blocks.size).put("incomplete", scan.incomplete).put("ms", traverseMs)
                .put("pruned", scan.pruned).put("branches", branches).put("classes", classes))
            System.err.println(
                "probe traverse visited=${scan.visited} nodes=${scan.nodes.size} blocks=${blocks.size} " +
                    "ms=${traverseMs} incomplete=${scan.incomplete} pruned=${scan.pruned} " +
                    "branches=[$branches] classes=[$classes]",
            )
        }
        if(controlsOnly) {
            val facts=org.json.JSONArray()
            scan.nodes.asSequence().filter { it.bounds.contains(x,y) }.take(12).forEach { node ->
                facts.put(JSONObject().put("class",node.className.take(120)).put("visible",node.visible)
                    .put("enabled",node.enabled).put("clickable",node.clickable).put("longClickable",node.longClickable)
                    .put("verifiedVoiceId",node.viewId in verifiedVoiceIds)
                    .put("voiceLabel",HoldControlPolicy.isVoiceLabel(node.text)||HoldControlPolicy.isVoiceLabel(node.description))
                    .put("actionCount",node.actions.size))
            }
            absent.put("control_diagnostics",JSONObject().put("visited",scan.visited).put("incomplete",scan.incomplete)
                .put("targetFacts",facts).put("verifiedAdapter",verifiedVoiceIds.isNotEmpty()))
        }
        val passwordJson = passwordArray(passwords)
        if (scan.incomplete) {
            // Partial scans cannot certify absence of password/hold-control nodes.
            // Reuse only a completed safety audit and owned pixels from THIS gesture.
            val safety = pressedSafety?.takeIf {
                !controlsOnly && it.windowId == beforeWindowId &&
                    it.reusable("traversal_incomplete", origin,
                        validation?.valid == true, SystemClock.elapsedRealtime())
            }
            if (origin != null && safety != null) {
                return missingRootFallback(windowDump.orEmpty(), origin, safety, x, y,
                    screenW, screenH, density,
                    windowOcclusions + scan.foreignBounds,
                    validation?.nativePopupBounds.orEmpty(),
                    validation?.nativePopupTokens.orEmpty())
                    .put("ocr_hint", "completed_gesture_audit_traversal_incomplete")
            }
            return absent.put("reason", "traversal_incomplete")
                .put("passwords", passwordJson).put("window_id", beforeWindowId)
        }
        if (!controlsOnly && origin != null && beforeWindowId >= 0) {
            // A targeted voice probe is NOT a completed whole-window pixel safety audit.
            val controls = if (HoldControlPolicy.supports(rootPackage)) {
                HoldControlPolicy.matches(scan.nodes,rootPackage,verifiedVoiceIds).map { it.bounds }
            } else legacyHoldControls(blocks,density)
            pressedSafety = com.hyperboom.capture.PressedWindowSafety(origin,beforeWindowId,SystemClock.elapsedRealtime(),
                passwords.map { it.geometry() },controls,scan.foreignBounds.map { it.geometry() })
        }
        windowOcclusions.addAll(scan.foreignBounds)
        /*
         * 遍历结束后，把所有与密码框相交的块剔除。
         *
         * ## 为什么必须连祖先一起删
         * 父容器的 getText() 是拼接文本，包含密码字段的内容。
         * 只跳过密码节点本身，父节点照样把密码吐出来 ——
         * 这是实打实的隐私泄露，不是精度问题。
         */
        if (passwords.isNotEmpty()) {
            blocks.removeAll { block ->
                val rect = Rect(block.left, block.top, block.right, block.bottom)
                passwords.any { Rect.intersects(rect, it) }
            }
        }
        /*
         * ==================== 窗口身份复核（遍历后）====================
         *
         * 遍历前记下了 windowId 与包名，这里再取一次活动窗口核对。
         * 不一致说明这段时间里页面换了 —— 此时 blocks 里装的是**旧页面**的文字，
         * 交出去只会炸在错误的位置上。直接丢弃，报 window_changed。
         *
         * 拿不到活动窗口（应用退到后台 / 系统正在切换）也按被换页处理。
         */
        /*
         * ## 判据必须宽松，否则会大面积误伤（实测踩过）
         *
         * 第一版写的是「windowId 或包名任一不同就作废」，结果在真机上
         * 正常长按也频繁报 `reason=window_changed` —— 用户看到的就是
         * "同一个地方，有时能识别有时说识别不到，再试一次又好了"。
         *
         * 原因是：
         * - `rootInActiveWindow` 在遍历后**可能返回 null**（无障碍服务
         *   正在刷新缓存、或恰好有窗口层级变化），这并不代表页面换了；
         * - `windowId` 在同一页面内也可能因为弹窗/输入法焦点变化而变；
         * - 只有**包名变化**才真正意味着"用户看的已经不是同一个应用"。
         *
         * 现在的判据：
         * - 拿不到活动窗口 → **不作废**（拿不到不等于换了）；
         * - 包名变了 → 作废（真的换了应用/页面栈）；
         * - windowId 变了但包名没变 → **不作废**（同应用内正常变化）。
         *
         * 宁可偶尔用旧一帧的文字，也不要频繁拒绝正常的长按。
         */
        if (origin != null) {
            // A toolbar or our own feedback can become ACTIVE without replacing content.
            // Compare the original WMS identity instead of the transient active root package.
            val afterDump = SystemUiWindowPolicy.readNativeWindowDump()
            val afterExclusion = SystemUiWindowPolicy.exclusionReason(afterDump,0)
            if (afterExclusion != null) return absent.put("reason",afterExclusion)
            val current = com.hyperboom.capture.PressContentWindowPolicy.validate(origin,afterDump,x,y,SystemClock.elapsedRealtime())
            if (!current.valid) return absent.put("reason",current.reason)
        } else runCatching {
            val after = automation.rootInActiveWindow ?: return@runCatching false
            try {
                val afterPkg = after.packageName?.toString().orEmpty()
                /*
                 * 只有包名真的变了才判定换页。
                 *
                 * beforePkg 为空（遍历前没取到）时也不作废 ——
                 * 没有基准就没法比较，不能凭空判失败。
                 */
                beforePkg.isNotEmpty() && afterPkg.isNotEmpty() && afterPkg != "com.hyperboom" && afterPkg != beforePkg
            } finally {
                runCatching { after.recycle() }
            }
        }.getOrNull()?.let { changed ->
            if (changed) {
                System.err.println(
                    "window_changed: pkg $beforePkg -> changed",
                )
                return absent.put("reason", "window_changed")
            }
        }
        // Password/foreign-node guards precede voice semantics, as in the normal capture path.
        if (passwords.any { it.geometry().expanded(maxOf(1, kotlin.math.round(density).toInt())).contains(x, y) }) {
            return absent.put("reason", "excluded_password").put("passwords", passwordJson)
        }
        val voice = HoldControlPolicy.hit(scan.nodes,rootPackage,x,y,verifiedVoiceIds)
        val legacyHit = !HoldControlPolicy.supports(rootPackage) &&
            legacyHoldControls(blocks,density).any { it.contains(x,y) }
        if (voice != null || legacyHit) {
            val reply = absent.put("reason",HoldControlPolicy.REASON).put("window_id",beforeWindowId)
                .put("control_checked",true)
            if (voice != null) reply.put("hold_control",JSONObject()
                .put("left",voice.bounds.left).put("top",voice.bounds.top)
                .put("right",voice.bounds.right).put("bottom",voice.bounds.bottom)
                .put("evidence",voice.evidence))
            return reply
        }
        if (controlsOnly) {
            if (scan.foreignBounds.any { it.geometry().contains(x,y) }) return absent.put("reason","unsafe_ocr_region")
            /*
             * ==================== 为什么这里不再提前返回 ====================
             *
             * 旧代码：没有任何节点的 bounds 含触点 → 直接 control_root_unresolved 放行。
             *
             * 真机教训（微信 8.0.78 / vc131，voice-guard.jsonl 最后 25 条）：
             * 几乎全是 control_root_unresolved，nodeFacts.visited=1、targetFacts=[]。
             * 微信聊天页根节点只给内容窗 bounds，语音按钮在 ChatFooter 里，常常不在
             * 任何已上报的 bounds 内；自绘 ViewGroup 还会直接上报父容器或空矩形。
             * 于是 none{contains} 恒为真 → 这里就 return 了 → 下面的
             * HoldControlPolicy.hit 一次都没执行过。规避逻辑没坏，是根本没机会跑。
             *
             * 现在的判据：只要探针真的走到这里，并且遍历拿到了节点，就交给
             * matches 判定；命中即让行，未命中才算阴性。遍历什么都没拿到
             * （nodes 为空，典型是根都不可读）才保留 unresolved，因为那时没有证据。
             */
            if (scan.nodes.isEmpty()) {
                return absent.put("reason","control_root_unresolved").put("control_checked",false).put("window_id",beforeWindowId)
            }
            // 微信按钮的可点击矩形通常比实际触摸区小一圈，严格 contains 会漏掉压边的按压，
            // 所以这里用 6dp 容差做相交判定。
            val tolerance = maxOf(1, kotlin.math.round(density * 6).toInt())
            val probeHit = HoldControlPolicy.matches(scan.nodes,rootPackage,verifiedVoiceIds)
                .firstOrNull { m -> m.bounds.expanded(tolerance).contains(x,y) }
            if (probeHit != null) {
                return absent.put("reason",HoldControlPolicy.REASON).put("window_id",beforeWindowId)
                    .put("control_checked",true)
                    .put("hold_control",JSONObject().put("left",probeHit.bounds.left).put("top",probeHit.bounds.top)
                        .put("right",probeHit.bounds.right).put("bottom",probeHit.bounds.bottom)
                        .put("evidence",probeHit.evidence))
            }
            // Metadata-only terminal: no paragraph extraction, region calculation or pixels.
            return absent.put("reason","control_not_hit").put("control_checked",true).put("window_id",beforeWindowId)
        }
        val decision = NodeCapturePolicy.select(blocks.map { it.node }, x, y, density)
        val forceOcr = request.optBoolean("force_ocr", false)
        System.err.println(
            "node route=${decision.route} reason=${decision.reason} origin=${decision.node?.origin ?: "none"} " +
                "class=${decision.node?.className ?: "none"} visited=${scan.visited} candidates=${blocks.size} " +
                "row=${decision.node?.listRow == true}",
        )
        /*
         * 一次性只读诊断：候选为 0 时，把扫描到的节点原始事实写进调试日志。
         *
         * 只拼接字符串打 stderr，不改变任何取词决策，也不额外申请截图。
         * 目的：区分"节点里确实没有文字"和"文字被 isReadable 过滤掉了"。
         */
        if (blocks.isEmpty() && scan.nodes.isNotEmpty()) {
            val sample = scan.nodes.asSequence()
                .filter { it.value.isNotBlank() || it.bounds.contains(x, y) }
                .take(25)
                .joinToString(" || ") { n ->
                    "cls=" + n.className.substringAfterLast('.') +
                        " t=" + n.text.take(24).replace('\n', ' ') +
                        " d=" + n.description.take(24).replace('\n', ' ') +
                        " b=" + n.bounds.left + "," + n.bounds.top + "," + n.bounds.right + "," + n.bounds.bottom +
                        " vis=" + n.visible + " clk=" + n.clickable + " ch=" + n.childCount +
                        " row=" + n.listRow + " hit=" + n.bounds.contains(x, y)
                }
            System.err.println(
                "no candidates at ${x.toInt()},${y.toInt()} pkg=" + rootPackage +
                    " want=" + wantPkg + " visited=" + scan.visited + " nodes=" + scan.nodes.size +
                    " incomplete=" + scan.incomplete + " || " + sample,
            )
        }
        val onlyPictures = PortalRoutingPolicy.supports(rootPackage.ifEmpty { wantPkg })
        val nativeImage = request.optJSONObject("portal_image")?.takeIf { onlyPictures }?.let {
            CaptureBounds(it.optInt("left"), it.optInt("top"), it.optInt("right"), it.optInt("bottom"))
        }?.takeIf { it.contains(x, y) }
        if (forceOcr || nativeImage != null || decision.route != NodeCapturePolicy.Route.TEXT) {
            val concreteImage = decision.route == NodeCapturePolicy.Route.IMAGE_OCR &&
                decision.node?.let { NodeCapturePolicy.isConfirmedPicture(it, density) } == true
            val image = nativeImage != null || (decision.route == NodeCapturePolicy.Route.IMAGE_OCR && (!onlyPictures || concreteImage))
            if (!PortalRoutingPolicy.permitsOcr(rootPackage.ifEmpty { wantPkg },image)) return absent.put("reason", "no_text")
                .put("passwords", passwordJson).put("window_id", beforeWindowId)
                .put("ocr_kind", "none").put("ocr_hint", "portal_text_pending_not_a_picture")
            val screen = CaptureBounds(0, 0, screenW, screenH)
            val requested = nativeImage ?: if (image) decision.node?.bounds else
                OcrRegionPolicy.around(x, y, windowBounds.geometry(), screen)
            val region = requested?.let {
                ocrRegion(
                    windowDump.orEmpty(), it, x, y, windowBounds, screen,
                    rootPackage.ifEmpty { wantPkg }, windowOcclusions, passwords, density, origin?.token,
                    validation?.nativePopupTokens.orEmpty(),validation?.nativePopupBounds.orEmpty(),
                )
            }
            if (region == null) return absent.put("reason", "unsafe_ocr_region").put("passwords", passwordJson)
            /*
             * 把本区域内**已经读到的节点文字**一并回传。
             *
             * 这不是"再来一次取词"：节点已经在这遍扫描里了，这里只是把它们
             * 按同一套段落规则拼起来交回主进程。OCR 命中后主进程拿它做回填，
             * 于是"文字本来就在节点树里、只是离触点远了点"这种情况
             * 不会再落到 OCR 的识别质量上。
             *
             * 候选为空（真的自绘/图片页）时字段为空，主进程行为与以前完全一致。
             */
            val fillStart = android.os.SystemClock.elapsedRealtime()
            val regionBounds = CaptureBounds(region.left, region.top, region.right, region.bottom)
            val fillAnchor = NodeCapturePolicy.fill(
                scan.nodes, regionBounds, x, y, density, rootPackage.ifEmpty { wantPkg },
            )
            val fill = fillAnchor?.let { anchor ->
                val group = scan.nodes.filter { node ->
                    node.origin == "text" && NodeCapturePolicy.sameTextScope(node, anchor) &&
                        NodeCapturePolicy.isReadable(node, density) &&
                        regionBounds.contains(
                            ((node.bounds.left + node.bounds.right) / 2f),
                            ((node.bounds.top + node.bounds.bottom) / 2f),
                        )
                }
                NodeCapturePolicy.paragraphText(group, anchor, x, y, MAX_CHARS)
            }
            if (fill != null) {
                System.err.println(
                    "node fill candidates=${fill.first.length} chars in ${android.os.SystemClock.elapsedRealtime() - fillStart}ms branch=" + fillAnchor?.branch,
                )
            }
            return absent.put("reason", "no_text")
                .put("passwords", passwordJson)
                .put("window_id", beforeWindowId)
                .put("ocr_kind", if (image) "image" else "region")
                .put("ocr_hint", if (forceOcr) "forced" else decision.reason)
                .put("clean_pixels_required",validation?.nativePopupTokens?.isNotEmpty()==true)
                .put("node_text", fill?.first.orEmpty())
                .put("node_anchor", fill?.second ?: -1)
                .put("ocr_region", JSONObject().put("left", region.left).put("top", region.top)
                    .put("right", region.right).put("bottom", region.bottom))
        }
        val nearest = blocks.firstOrNull { it.id == decision.node?.id }
            ?: return absent.put("reason", "no_text").put("passwords", passwordJson)
        val readable = blocks.filter {
            NodeCapturePolicy.isReadable(it.node, density) && it.node.origin == "text"
        }
        val expanded = if (nearest.node.origin == "text") mergeParagraph(readable, nearest) else listOf(nearest)
        val finalText = expanded.joinToString("\n") { it.text }.take(MAX_CHARS)
        if (finalText.isBlank()) return absent.put("reason", "no_text")
        /*
         * ==================== 计算 anchor（长按点对应的字符下标）====================
         *
         * ## 为什么不能取块中心
         *
         * 早期实现是 `anchor += nearest.text.length / 2` —— 直接取**整个文字块
         * 的中间**。一个文字块常常是整段话（聊天里一个气泡可能有 50 个字），
         * 用户按在第 3 个字上，anchor 却被算成第 25 个字。
         *
         * 浮层的原点标记是**按 anchor 反查词块**再取该词块中心的
         * （见 BoomSplitPanel.markerPos），所以 anchor 偏了，
         * 圆点就会跑到段落中间 —— 用户看到的就是
         * "我按的是这里，炸开后圆点却在别处"。
         *
         * ## 现在按触点横向位置线性估算
         *
         * 文字块是横向排布的一行（`traverse` 只收有 text 的叶子节点，
         * 一个节点通常对应一行）。设块宽度 W、触点相对块左边的偏移 dx，
         * 那么 `dx / W` 就是"按在整行的第几成位置"，
         * 乘以字数就是字符下标。
         *
         * 这个估算的误差取决于字符宽度是否均匀（中文等宽、英文不等宽），
         * 但比"永远取中间"精确得多 —— 尤其在长段落上，
         * 误差从"半个段落"降到"一两个字"。
         *
         * ## 边界处理
         * - 触点落在块左侧之外：取 0（第一个字）
         * - 触点落在块右侧之外：取最后一个字
         * - 块宽度为 0（异常数据）：退回中心
         */
        var anchor = 0
        for (b in expanded) {
            if (b.id == nearest.id) break
            anchor += b.text.length + 1
        }
        /*
         * 优先用系统给出的精确下标；拿不到才退回几何估算。
         *
         * `nearest.node.id` 只是遍历序号，拿不回节点对象，所以这里在
         * traverse 阶段就把精确值存进 Block（见 Block.preciseAnchor）。
         */
        anchor += nearest.preciseAnchor ?: offsetInBlock(nearest, x, y)
        return JSONObject()
            .put("found", true)
            .put("passwords", passwordJson)
            .put("text", finalText)
            .put("anchor", anchor.coerceIn(0, (finalText.length - 1).coerceAtLeast(0)))
            .put("x", x.toDouble())
            .put("y", y.toDouble())
            .put("pkg", rootPackage.ifEmpty { wantPkg })
            .put("window_id", beforeWindowId)
            .put("node_origin", nearest.node.origin)
            .put("node_class", nearest.node.className)
    }

    private fun legacyHoldControls(blocks: List<Block>, density: Float): List<CaptureBounds> =
        blocks.filter { block -> NodeCapturePolicy.isReadable(block.node,density) &&
            HOLD_LABELS.any { block.text.replace(" ","").replace("\u00A0","").contains(it) }
        }.map { it.node.bounds }

    /** The real traversal and APK synthetic probe share this Android accessibility adapter. */
    internal fun snapshotControlNode(node: AccessibilityNodeInfo,id: Int,parentId: Int?,source: String,
        bounds: Rect,depth: Int = 0,childCount: Int = node.childCount,listRow: Boolean = false,rowId: Int? = null): NodeCapturePolicy.Node =
        NodeCapturePolicy.Node(id=id,bounds=bounds.geometry(),
            text = node.text?.toString()?.trim().orEmpty(),description = node.contentDescription?.toString()?.trim().orEmpty(),
            className = node.className?.toString().orEmpty(),depth=depth,childCount=childCount,
            clickable=node.isClickable,editable=node.isEditable,listRow=listRow,rowId=rowId,
            longClickable=node.isLongClickable,parentId=parentId,
            packageName=node.packageName?.toString().orEmpty().ifEmpty { source },
            visible=node.isVisibleToUser,enabled=node.isEnabled,viewId=node.viewIdResourceName.orEmpty(),
            actions=node.actionList.take(24).map { NodeCapturePolicy.Action(it.id,it.label?.toString()?.take(200).orEmpty()) })

    /**
     * 这个节点**有可能**是列表项 / 列表容器吗？
     *
     * 用来决定要不要付 `collectionItemInfo` / `collectionInfo` 那次跨进程查询。
     * 这两次查询在几百个节点的页面上是真金白银的开销，而绝大多数节点
     * （TextView、ImageView、Button）根本不可能有这些信息。
     *
     * 判据故意放宽：只要类名像容器/列表，或者就是常见的 ViewGroup 基类，
     * 就照旧去问 —— 宁可多问几个，也不能漏掉真正的列表项，
     * 否则段落合并的边界会算错。
     */
    private fun isListCandidate(className: String): Boolean {
        if (className.isEmpty()) return true
        return listOf("List", "Grid", "Adapter", "Recycler", "ViewGroup", "Layout", "Scroll", "ViewPager")
            .any { className.contains(it, true) }
    }

    private fun traverse(
        node: AccessibilityNodeInfo,
        depth: Int,
        out: MutableList<Block>,
        passwords: MutableList<Rect>,
        started: Long,
        scan: Scan,
        density: Float,
        source: String,
        directListChild: Boolean = false,
        inheritedRowId: Int? = null,
        parentId: Int? = null,
        controlSubtree: Boolean = false,
    ) {
        if (depth > 64 || scan.visited >= scan.nodeLimit ||
            SystemClock.uptimeMillis() - started > scan.budgetMs
        ) {
            scan.incomplete = true
            return
        }
        scan.visited++
        val nodeId = scan.visited
        val className = node.className?.toString().orEmpty()
        val childCount = node.childCount
        /*
         * collectionItemInfo 只在判断"列表行"时需要，用于段落合并的边界。
         * 但它是一次跨进程查询：在 QQ / 美团这种几百个节点的页面上，
         * 每个节点都问一次是实打实的成本。先看类名/父子关系能否直接断定，
         * 只有可能是列表项时才真的去问。
         */
        val listRow = directListChild || (isListCandidate(className) &&
            runCatching { node.collectionItemInfo != null }.getOrDefault(false))
        val rowId = if (listRow) nodeId else inheritedRowId
        val isCollection = listOf("ListView", "RecyclerView", "GridView", "AdapterView")
            .any { className.contains(it, true) } ||
            (isListCandidate(className) && runCatching { node.collectionInfo != null }.getOrDefault(false))
        /*
         * 真机教训：这里曾经只写 `val rect = Rect()` 就往下用，几何从头到尾没被读出来。
         * 后果是 snapshotControlNode 写进 Node.bounds 的永远是空矩形，于是
         * NodeCapturePolicy.isReadable 的第一句 `bounds.isEmpty -> false` 把所有
         * 有文字的 TextView 全部否决，select() 只能判 no_local_text，最终落到 OCR。
         * 表现就是"root 节点树看起来没了，只剩传送门/OCR"。
         * 必须在这个位置真的向无障碍层要一次屏幕矩形。
         */
        val rect = Rect()
        node.getBoundsInScreen(rect)
        // Descend only the touched branch, plus the padded descendants of a real hit
        // button/voice-described control. Never scan the entire contact/chat list here.
        //
        // 但"触碰分支"不能只用 contains 判定：微信聊天页常见 leaf 的 bounds 完全不含触点
        // （自绘 ViewGroup 上报父容器矩形、或上报空矩形），此时 contains 恒 false，
        // 从 depth=1 起整棵子树被剪掉 —— 真机日志 visited=1 就是这个原因。
        // 现在的判据：矩形与触点做小容差相交即可下钻；矩形为空（未上报几何）也继续下钻，
        // 由 visited/nodeLimit/budgetMs 三个预算兜底，不会扫整个聊天列表。
        if (scan.controlProbe && depth > 0 && !controlSubtree && !rect.isEmpty) {
            val margin = maxOf(1, kotlin.math.round(density * 8).toInt())
            if (!rect.geometry().expanded(margin).contains(scan.x,scan.y)) { scan.pruned++; return }
        }
        if (node.isPassword) {
            passwords.add(Rect(rect))
            return
        }
        val pkg = node.packageName?.toString().orEmpty()
        if (node.isVisibleToUser && pkg.isNotEmpty() && source.isNotEmpty() && pkg != source) {
            if (!rect.isEmpty) scan.foreignBounds.add(Rect(rect))
            return
        }
        val fact = snapshotControlNode(node,nodeId,parentId,source,rect,depth,childCount,listRow,rowId)
        scan.nodes.add(fact)
        scan.perBranch[source] = (scan.perBranch[source] ?: 0) + 1
        if (node.isVisibleToUser && !rect.isEmpty) {
            if (NodeCapturePolicy.isVisual(fact) || NodeCapturePolicy.isImage(fact, density) || NodeCapturePolicy.isReadable(fact, density)) {
                val duplicate = out.any {
                    it.text == fact.value && it.node.origin == fact.origin &&
                        it.node.className == fact.className && it.node.bounds == fact.bounds
                }
                /*
                 * 只在**触点确实在这个节点内且文字是它自己的**时问系统精确下标：
                 * 父容器的 text 是拼接出来的，下标与子节点对不上，问了反而更错。
                 */
                if (!duplicate) {
                    val candidate = Block(fact)
                    val estimate = if (rect.contains(scan.x.toInt(), scan.y.toInt())) {
                        offsetInBlock(candidate, scan.x, scan.y)
                    } else {
                        null
                    }
                    val precise = if (estimate != null) {
                        preciseOffset(node, scan.x, scan.y, estimate)
                    } else {
                        null
                    }
                    out.add(Block(fact, precise))
                }
            }
        }
        for (i in 0 until childCount) {
            if (scan.incomplete) break
            val child = node.getChild(i) ?: continue
            try {
                traverse(child, depth + 1, out, passwords, started, scan, density, source,
                    directListChild = isCollection, inheritedRowId = rowId, parentId = nodeId,
                    controlSubtree = controlSubtree || (scan.controlProbe && fact.bounds.contains(scan.x,scan.y) &&
                        HoldControlPolicy.expandsControlSubtree(fact)))
            } finally {
                child.recycle()
            }
        }
    }

    private fun mergeParagraph(blocks: List<Block>, nearest: Block): List<Block> {
        val group = mutableListOf(nearest)
        var changed = true
        while (changed) {
            changed = false
            for (b in blocks) {
                if (group.any { it.id == b.id }) continue
                if (group.any { sameParagraph(it, b) }) {
                    group.add(b)
                    changed = true
                }
            }
        }
        return group.sortedWith(compareBy({ it.top }, { it.left }))
    }

    /**
     * 把 dumpsys 原文存到 `/data/local/tmp/hb-wms-fail.txt`。
     *
     * ## 为什么要存
     *
     * 长按发生的那一刻，前台是**目标应用**；事后在 shell 里再 dump，
     * 前台早就变了（可能是本应用自己），拿到的窗口列表完全不同，
     * 排查会得出错误结论 —— 这个坑已经踩过。
     *
     * 只在 WMS 失败时写，覆盖上一次，不累积、不占空间。
     */
    private fun dumpForDiagnosis(dump: String, reason: String) {
        runCatching {
            val file = java.io.File("/data/local/tmp/hb-wms-fail.txt")
            file.writeText("# $reason\n" + dump)
            System.err.println("wms: dump saved to " + file.absolutePath)
        }.onFailure { System.err.println("wms: dump save failed") }
    }

    internal fun verifySyntheticOcrRegion(dump: String,requested: CaptureBounds,x: Float,y: Float,
        window: CaptureBounds,screen: CaptureBounds,source: String,token: String,
        cleanMenuTokens: Set<String>,cleanMenuBounds: List<CaptureBounds>,passwords: List<CaptureBounds> = emptyList()): Rect? =
        ocrRegion(dump,requested,x,y,window.androidRect(),screen,source,cleanMenuBounds.map { it.androidRect() },
            passwords.map { it.androidRect() },1f,token,cleanMenuTokens,cleanMenuBounds)

    /** Native menu may hide the root. Its completed DOWN safety audit authorizes only this
     * gesture's final local crop while current WMS still validates the ORIGINAL app window. */
    private fun missingRootFallback(dump: String,origin: com.hyperboom.capture.PressContentWindow,
        safety: com.hyperboom.capture.PressedWindowSafety,x: Float,y: Float,screenW: Int,screenH: Int,density: Float,
        currentOcclusions: List<Rect>,nativePopupBounds: List<CaptureBounds>,nativePopupTokens: Set<String> = emptySet()): JSONObject {
        val result = JSONObject().put("found",false).put("window_id",safety.windowId)
            .put("passwords",passwordArray(safety.passwords.map { it.androidRect() }))
        safety.denial(x,y,density)?.let { return result.put("reason",it) }
        val screen = CaptureBounds(0,0,screenW,screenH)
        val requested = OcrRegionPolicy.around(x,y,origin.bounds,screen)
            ?: return result.put("reason","outside_window")
        val obstacles = currentOcclusions + safety.foreignBounds.map { it.androidRect() } + nativePopupBounds.map { it.androidRect() }
        val region = ocrRegion(dump,requested,x,y,origin.bounds.androidRect(),screen,origin.packageName,
            obstacles,safety.passwords.map { it.androidRect() },density,origin.token,nativePopupTokens,nativePopupBounds)
            ?: return result.put("reason","unsafe_ocr_region")
        System.err.println("missing root uses same-gesture validated window for OCR at ${x.toInt()},${y.toInt()}")
        return result.put("reason","no_text").put("ocr_kind","region").put("ocr_hint","pinned_window_accessibility_root_missing")
            // Cached safety is tied to the original pixel frame, not an uninspected fresh screenshot.
            .put("clean_pixels_required",true)
            .put("ocr_region",JSONObject().put("left",region.left).put("top",region.top).put("right",region.right).put("bottom",region.bottom))
    }

    /** Picture bounds or a local region, constrained by BOTH WMS and accessibility geometry. */
    private fun ocrRegion(
        dump: String,
        requested: CaptureBounds,
        x: Float,
        y: Float,
        window: Rect,
        screen: CaptureBounds,
        source: String,
        occlusions: List<Rect>,
        passwords: List<Rect>,
        density: Float,
        pressedToken: String? = null,
        nativePopupTokens: Set<String> = emptySet(),
        nativePopupBounds: List<CaptureBounds> = emptyList(),
    ): Rect? {
        if (source.isEmpty()) return null
        val parsed = PressWindowSnapshot.parseDetailed(dump,pressedToken,nativePopupTokens)
        val snapshot = parsed.snapshot
        // These are actual denials, not a missing parser feature: never fall through.
        if (parsed.reason in setOf("focus_secure", "focus_not_visible", "focus_surface_missing", "focus_not_default_display")) {
            System.err.println("ocr region denied: ${parsed.reason}")
            return null
        }
        var candidate = requested
        if (snapshot != null && snapshot.packageName == source) {
            candidate = snapshot.safeRegion(requested.androidRect(), x, y, screen.width, screen.height)?.geometry()
                ?: return null
        } else {
            System.err.println("ocr region uses validated accessibility window: wms=${parsed.reason}")
        }
        val safe = OcrRegionPolicy.clip(
            candidate, window.geometry(), screen, x, y,
            // Only newly attached native menus can be omitted, and the reply then
            // REQUIRES owned pre-menu pixels. Fresh screenshots never get this exemption.
            occlusions.map { it.geometry() }.filterNot { obstacle ->
                nativePopupTokens.isNotEmpty() && nativePopupBounds.any { it.contains(obstacle) }
            }, passwords.map { it.geometry() }, density,
        ) ?: return null
        System.err.println("ocr region ${safe.width}x${safe.height} at ${safe.left},${safe.top} source=$source")
        return safe.androidRect()
    }

    /**
     * 触点在某个文字块内对应的**字符下标**（相对块首）。
     *
     * ## 为什么不能只按 x 比例算
     *
     * 旧实现是 `(x - left) / width * text.length`，**完全没看 y**。
     * 这个公式只在「整块文字就是屏幕上一行」时成立。
     *
     * 但一个 TextView 节点常常装着**一整段会折行的文字**：
     * 块高 800px 里有十几行，用户按在第 2 行第 3 个字上，
     * 而 x 只给出该行的横向比例，乘上整段 220 个字 ——
     * 算出的下标必然落在段落很靠后的位置。
     *
     * 用户看到的就是：**字少时圆点对，字一多就乱**。
     *
     * ## 按折行估算：先定位行，再定位行内位置
     *
     * 服务端的 `AccessibilityNodeInfo` 里没有 `Layout` 对象，
     * 拿不到真正的 `getLineForVertical`，只能靠节点自身的
     * 宽、高、字数反推行数。三个量满足：
     *
     *     W = 每行字数 × 字宽
     *     H = 行数 × 行高
     *     字数 ≈ 行数 × 每行字数
     *
     * 消掉「每行字数」后得到：
     *
     *     行数 = sqrt(H × 字数 × k / W)     其中 k = 字宽 / 行高
     *
     * `k` 是字体的物理比例，与字号无关：CJK 方块字实测约 0.72
     * （字宽 ≈ 0.95em、行高 ≈ 1.32em）。取 0.72 时，
     * 单行、两行、十一行、二十行四种情形反推的行数都落在合理值上
     * （误差在 ±1 行内），足够把下标从「半段」收敛到「一两行」。
     *
     * 行数算出后：
     *   1. 行高 = 块高 / 行数；
     *   2. 触点 y → 第几行；
     *   3. 触点 x → 该行内第几个字；
     *   4. 下标 = 行首下标 + 行内偏移。
     *
     * ## 已知误差
     *
     * - 中英混排每行字数不等，行边界会偏半行到一行；
     * - 段落末尾没排满的行被当成满行；
     * - 字数极少（< 4）时行数公式不稳，直接走单行分支。
     *
     * 这些误差都在「一两个词」的量级，比旧实现的「半个段落」好得多。
     *
     * 返回 [0, text.length-1]。
     */
    /**
     * 用系统接口拿到**精确**字符下标；拿不到返回 null。
     *
     * ## 为什么必须用系统接口
     *
     * 之前一直用几何估算（块宽 / 行数 / 字数反推）。实测用户反馈：
     * "有些会对，有些偏左，有些正好" —— 因为估算法依赖三个假设：
     * 字符等宽、每行字数相同、块宽等于单行满宽。
     * 一旦遇到中英混排、自适应行宽、不同字号，其中一个假设破了，
     * 下标就会偏（通常是偏左：把每行字数算少了，同样的 x 落到更靠前的字）。
     *
     * AccessibilityNodeInfo 提供了真正的排版信息：
     * - `textSelectionStart/End`：节点上如果有选区，直接给出字符区间；
     * - 若节点可执行 `ACTION_SET_SELECTION`，可以先设到"触点附近"再读回，
     *   但那样会改变用户界面状态，**这里不做**。
     *
     * 但 `textSelectionStart` 有个致命歧义：**系统选择器的高亮也是选区**。
     * 只要那段文字被高亮，它的起点就固定在高亮开始处 ——
     * 用户按在这一段的任何位置，标记都会被拽到高亮区域，与触点无关。
     *
     * 所以采信规则交给 [CaretAgreement]：
     * - 非折叠选区（start != end）= 高亮，**一律不采信**；
     * - 折叠光标只有在与几何估算一致（相差不超过一个字）时才采信，
     *   否则同样视为"上一次交互留下的旧光标"。
     */
    private fun preciseOffset(
        node: AccessibilityNodeInfo,
        x: Float,
        y: Float,
        estimate: Int,
    ): Int? = runCatching {
        val text = node.text?.toString() ?: return@runCatching null
        if (text.isEmpty()) return@runCatching null
        val bounds = Rect().also { node.getBoundsInScreen(it) }
        if (bounds.isEmpty || !bounds.contains(x.toInt(), y.toInt())) return@runCatching null
        CaretAgreement.accept(
            selectionStart = node.textSelectionStart,
            selectionEnd = node.textSelectionEnd,
            textLength = text.length,
            estimate = estimate,
        )
    }.getOrNull()

    private fun offsetInBlock(block: Block, x: Float, y: Float): Int {
        val text = block.text
        if (text.isEmpty()) return 0
        val width = (block.right - block.left).toFloat()
        val height = (block.bottom - block.top).toFloat()
        if (width <= 0f) return text.length / 2

        /* 触点相对块左边/上边的比例，分别用于行内定位与行定位。 */
        val ratioX = ((x - block.left) / width).coerceIn(0f, 1f)

        /*
         * 字数太少或块太矮时，行数估算没有意义（分母/开方都不稳），
         * 直接按单行处理 —— 这也是旧实现的行为，不引入回归。
         */
        if (text.length < 4 || height <= 0f) {
            return (ratioX * text.length).toInt().coerceIn(0, text.length - 1)
        }

        /* 行数 = sqrt(H × 字数 × k / W)，k 为字宽/行高。 */
        val estimatedLines = kotlin.math.sqrt(
            height * text.length * CHAR_WIDTH_TO_LINE_HEIGHT / width,
        )
        if (!estimatedLines.isFinite() || estimatedLines <= 1.2f) {
            /* 估算为单行：与旧实现等价。 */
            return (ratioX * text.length).toInt().coerceIn(0, text.length - 1)
        }

        val lineCount = kotlin.math.round(estimatedLines).toInt().coerceIn(2, text.length)
        val lineHeight = height / lineCount
        if (lineHeight <= 0f) {
            return (ratioX * text.length).toInt().coerceIn(0, text.length - 1)
        }

        /* 触点 y → 行号（半开区间，落在块底时夹到最后一行）。 */
        val lineIndex = ((y - block.top) / lineHeight).toInt().coerceIn(0, lineCount - 1)

        /* 每行大致放多少个字；用向上取整避免最后一行算不满。 */
        val perLine = kotlin.math.ceil(text.length.toDouble() / lineCount)
            .toInt().coerceAtLeast(1)
        val lineStart = (lineIndex * perLine).coerceIn(0, text.length - 1)
        /*
         * ==================== 行内位置要用**单行宽度**，不能用整块宽度 ====================
         *
         * 旧实现是 `inLine = ratioX * perLine`，而 ratioX 是
         * `(x - block.left) / 整块宽度`。
         *
         * 一个 TextView 常装着**一大段多行文字**：块宽 1000px、每行只有 800px 左右，
         * 触点落在第 3 行中间（x 距左边 400px）时，ratioX = 0.4，
         * 乘每行 20 字得到第 8 个字 —— 而真实位置是第 10 个字附近，
         * 且用户越往右按偏差越大。
         *
         * 表现就是用户报的「root 节点树的指纹总往左偏」：
         * 标记落在实际字符的左边。
         *
         * 正确做法：先把它换算成**行内**的横向比例：
         *
         *     inLineRatio = (x - block.left) / 单行宽度
         *     单行宽度    = 整块宽度 / 每行字数 × 该行实际字数
         *
         * 推导：
         * - 平均字宽 w = 整块宽度 W / 每行字数（块宽约等于一行的满宽）
         * - 该行实际字宽 = 该行字数 n × w
         * - 行内比例 t = (x - left) / (n × w) = ratioX × perLine / n
         *
         * 行数不止一行时，最后一行往往更短，用它的字数会让 t 偏大；
         * 所以对"最后一行"取 perLine 与剩余字数的较小值，既不过冲也不偏左。
         */
        val remaining = (text.length - lineStart).coerceAtMost(perLine)
        val avgCharWidth = width / perLine.toFloat()
        val lineWidth = (remaining * avgCharWidth).coerceAtLeast(1f)
        val inLine = (((x - block.left) / lineWidth).coerceIn(0f, 1f) * remaining)
            .toInt().coerceIn(0, remaining - 1)

        return (lineStart + inLine).coerceIn(0, text.length - 1)
    }

    /** 把密码框矩形打包成 JSON 数组，供主进程做 OCR 安全判断。 */
    private fun passwordArray(rects: List<Rect>): org.json.JSONArray {
        val array = org.json.JSONArray()
        for (rect in rects) {
            array.put(
                org.json.JSONObject()
                    .put("l", rect.left)
                    .put("t", rect.top)
                    .put("r", rect.right)
                    .put("b", rect.bottom),
            )
        }
        return array
    }

    private fun sameParagraph(a: Block, b: Block): Boolean {
        if (!NodeCapturePolicy.sameTextScope(a.node, b.node)) return false
        val gapY = if (b.top >= a.bottom) b.top - a.bottom else a.top - b.bottom
        if (gapY > 12) return false
        val overlap = minOf(a.right, b.right) - maxOf(a.left, b.left)
        val narrower = minOf(a.right - a.left, b.right - b.left).coerceAtLeast(1)
        return overlap >= narrower / 2
    }

}
