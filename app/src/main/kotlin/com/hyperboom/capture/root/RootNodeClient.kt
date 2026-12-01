package com.hyperboom.capture.root

import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import com.hyperboom.capture.CaptureResult
import com.hyperboom.core.BoomLog
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * root 节点树取词的客户端（应用进程侧）。
 *
 * 用 `su -c "CLASSPATH=<本 APK> app_process ... RootNodeMain --serve"` 起一个常驻
 * root 进程，之后每次长按只发一行 JSON，省掉反复拉起 JVM 的开销。
 *
 * 传送门取不到内容（非微信应用、WebView、自绘界面）时走这条路，
 * 作为全局长按取词的回退，而不是让长按直接没反应。
 */
object RootNodeClient {

    private const val TAG = "RootNode"
    private const val TIMEOUT_MS = 4000L
    private const val CONTROL_PROBE_TIMEOUT_MS = 1800L
    private val sessionReadySignal = Object()
    @Volatile private var wechatVersionCheckedAt = 0L
    @Volatile private var cachedWechatVersion = -1L

    private fun wechatVersion(context: Context,pkg: String): Long {
        if(!HoldControlPolicy.supports(pkg)) return -1L
        val now=SystemClock.elapsedRealtime()
        if(now-wechatVersionCheckedAt>5000L) {
            cachedWechatVersion=runCatching { context.packageManager.getPackageInfo(pkg,0).longVersionCode }.getOrDefault(-1L)
            wechatVersionCheckedAt=now
        }
        return cachedWechatVersion
    }

    /** Wait for the startup prewarm already in progress, once; never cold-start a
     * second helper or create an idle polling thread just for a DOWN. */
    private fun awaitWarmSession(): Session? {
        session?.takeIf { it.isAlive() }?.let { return it }
        synchronized(sessionReadySignal) {
            if(session == null && starting) sessionReadySignal.wait(700L)
            return session?.takeIf { it.isAlive() }
        }
    }

    /**
     * 杀掉旧会话后等系统释放 UiAutomation 的时间。
     *
     * 250ms 实测不够：系统回收是异步的，立刻重连会再撞一次
     * `already registered`，白白多等一个 4 秒超时。
     */
    private const val RELEASE_WAIT_MS = 700L

    /**
     * 会话重建后的等待时间。
     *
     * 服务端回 `ready` 只代表 UiAutomation 连上，
     * 此时 `rootInActiveWindow` 可能仍为 null（实测差 4ms 就报 no_window）。
     * 150ms 足够无障碍服务拿到活动窗口，用户几乎无感。
     */
    private const val REBUILD_SETTLE_MS = 150L

    @Volatile
    private var session: Session? = null

    /**
     * 建会话的互斥锁。
     *
     * 见 [start] 注释：原来的 `starting` 布尔标志是非原子检查，
     * 两个线程能同时通过，各自起一个 app_process 撞 UiAutomation。
     */
    private val START_LOCK = Any()

    @Volatile
    private var starting = false

    /**
     * 上次连接失败的时刻。
     *
     * UiAutomation 会话是全系统独占的：HyperDragShare 等同类工具常驻占用时，
     * 我们连不上，而且只要对方在跑就一直连不上。没有这个退避的话，
     * 用户每按一次长按都会拉起一个 app_process 去撞同一堵墙 ——
     * 白耗 100ms 以上、日志刷屏、还可能留下僵尸进程。
     */
    @Volatile
    private var lastFailureAt = 0L

    /** 连接失败后的重试间隔。 */
    /**
     * 连接失败后的重试间隔。
     *
     * ## 从 15 秒降到 2 秒
     * 15 秒太长：用户连按两下，第二下必然撞在退避窗口里，表现为
     * "刚才还能识别，现在突然没反应了，过一会又好了" —— 用户根本
     * 分不清是坏了还是在等。连接失败本身只需要 ~200ms（su 起进程 + 报错），
     * 2 秒足够避免把 CPU 打满，又不会让用户明显感觉到卡顿。
     */
    private const val RETRY_BACKOFF_MS = 2_000L

    /**
     * 取词结果，附带"为什么没取到"的诊断信息。
     *
     * ## 为什么要区分 reason
     *
     * 主进程需要知道失败之后该不该走 OCR 兜底：
     * - `no_text`：连上了、遍历完了，就是没有可读文字 → **该走 OCR**
     *   （微信聊天、自绘界面都是这一种）；
     * - `excluded_input_method` / `no_window` / 会话失败：走 OCR 也没意义，
     *   甚至会把软键盘候选词认出来 → **不该走 OCR**。
     *
     * 只返回 null 的话，调用方分不清这两种，只能一律兜底，
     * 结果就是"长按键盘也炸出候选词"。
     */
    data class Outcome(
        val result: CaptureResult?,
        /** 失败原因；成功时为 null。见 [REASON_NO_TEXT] 等常量。 */
        val reason: String?,
        /** 本帧发现的所有密码框屏幕矩形，供 OCR 做安全判断。 */
        val passwordRects: List<android.graphics.Rect>,
        /**
         * 服务端算好的**安全 OCR 裁剪区域**。
         *
         * 只有 `reason == no_text` 时才可能有值。它已经过窗口约束、
         * 密码框否决、浮层污染否决，主进程直接按这块截就行 ——
         * 不要自己按比例瞎裁，那样会把状态栏、邻座气泡一起认进来。
         */
        val ocrRegion: android.graphics.Rect? = null,
        val imageContent: Boolean = false,
        val windowId: Int = -1,
        val cleanPixelsRequired: Boolean = false,
        val usedPinnedSafety: Boolean = false,
        val controlChecked: Boolean = false,
        val holdControlBounds: android.graphics.Rect? = null,
        val controlDiagnostics: String? = null,
        /**
         * 同一遍扫描里**已经读到的节点文字**（按段落拼好、锚点算好）。
         *
         * 只在 `reason == no_text` 且根侧找到了落在 OCR 裁剪框内的可读节点时才有值。
         * 它的用途是：OCR 命中后替换/补足识别结果 —— 这段文字本来就是节点树里
         * 的原文，标点、断行、生僻字都比像素识别可靠。
         */
        val nodeText: String = "",
        val nodeAnchor: Int = -1,
        /** 节点分布探针（只有请求时才返回），诊断用。 */
        val traverseProbe: String = "",
    ) {
        /**
         * 是否允许走 OCR 兜底。
         *
         * 除了「没取到文字」，**遍历不完整**也允许 —— 前提是根侧确实回传了
         * 一个通过安全检查的 `ocr_region`（见 RootNodeMain 里 incomplete 分支）。
         * 没有区域就是 null，这里自然不放行：不让"扫不完"变成"随便截一块图"。
         */
        val canOcr: Boolean get() = result == null &&
            (reason == REASON_NO_TEXT || reason == REASON_TRAVERSAL_INCOMPLETE) &&
            ocrRegion != null
    }

    /**
     * 取词失败的原因码（服务端与客户端共用一套字符串）。
     *
     * ## 为什么要有这么多种
     *
     * 失败一律回一句"没取到文字"，用户根本分不清是自己操作问题、
     * 还是开关问题、还是页面刚好在动。区分之后能给出可执行的下一步：
     * 换个位置重按、等待一下再按、去设置里改。
     */
    const val REASON_NO_TEXT = "no_text"
    const val REASON_PASSWORD = "excluded_password"
    const val REASON_UNSAFE_OCR = "unsafe_ocr_region"
    const val REASON_TRAVERSAL_INCOMPLETE = "traversal_incomplete"

    /** 触点落在输入法窗口上。 */
    const val REASON_INPUT_METHOD = "excluded_input_method"

    /** 前台应用在长按黑名单里。 */
    const val REASON_EXCLUDED_APP = "excluded_app"

    /** A displayed system panel: intentional exclusion, never OCR or a failure card. */
    const val REASON_SYSTEM_UI = "excluded_system_ui"

    /** 触点落在「按住说话」这类手势控件上。 */
    const val REASON_HOLD_CONTROL = "excluded_hold_control"

    /** 遍历前后活动窗口变了，结果已作废。 */
    const val REASON_WINDOW_CHANGED = "window_changed"

    /** 拿不到任何应用窗口（界面还没起来 / 已退到后台）。 */
    const val REASON_NO_WINDOW = "no_window"

    /** 触点不在目标应用窗口范围内。 */
    const val REASON_OUTSIDE_WINDOW = "outside_window"

    /** root 会话连不上或正在退避。 */
    const val REASON_SESSION_UNAVAILABLE = "session_unavailable"

    /** root 侧报错没回包。 */
    const val REASON_REQUEST_FAILED = "request_failed"

    /** 请求发出去了但没收到回包。 */
    const val REASON_NO_REPLY = "no_reply"


    /** One metadata probe with a bounded fair wait for a preceding real request.
     * No cold-start, screenshots, second session or automatic repeat loop. */
    internal fun inspectHoldControl(context: Context,x: Float,y: Float,packageName: String,
        pressContentWindow: com.hyperboom.capture.PressContentWindow? = null,preferredWindowId: Int = -1): Outcome {
        if (!HoldControlPolicy.supports(packageName)) return Outcome(null,"control_not_supported",emptyList())
        val current = awaitWarmSession() ?: return Outcome(null,REASON_SESSION_UNAVAILABLE,emptyList())
        val (w,h) = com.hyperboom.core.ScreenMetrics.currentScreenSize(context)
        val started=SystemClock.elapsedRealtime()
        val reply = try {
            current.request(x,y,packageName,com.hyperboom.core.AppBlacklist(context).blocked(),w,h,
                context.resources.displayMetrics.density,false,null,pressContentWindow,preferredWindowId,controlProbe=true,wechatVersionCode=wechatVersion(context,packageName))
        } catch (error: Exception) {
            close(current)
            return Outcome(null,REASON_REQUEST_FAILED,emptyList())
        }
        if (reply == null) {
            // Replies are request-tagged. A slow metadata reply can be discarded by
            // its ID without killing a healthy UiAutomation session on every tap.
            if(!current.isAlive()) close(current)
            return Outcome(null,REASON_NO_REPLY,emptyList())
        }
        return parseReply(reply,x,y,packageName,started)
    }

    fun capture(
        context: Context,
        x: Float,
        y: Float,
        packageName: String?,
        blocked: Collection<String> = emptyList(),
    ): CaptureResult? = captureEx(context, x, y, packageName, blocked).result

    /**
     * 同 [capture]，但返回失败原因与密码框位置。
     */
    internal fun captureEx(
        context: Context,
        x: Float,
        y: Float,
        packageName: String?,
        blocked: Collection<String> = emptyList(),
        forceOcr: Boolean = false,
        portalImageBounds: android.graphics.Rect? = null,
        pressContentWindow: com.hyperboom.capture.PressContentWindow? = null,
        preferredWindowId: Int = -1,
        /** 诊断：让 root 侧回传本次遍历的节点分布。默认关闭，对取词零影响。 */
        probeTraverse: Boolean = false,
    ): Outcome {
        /*
         * 首次连接失败时立刻再试一次。
         *
         * 最常见的一次性失败原因是上一轮留下的进程刚刚释放会话
         * （杀后台 / 看门狗自杀的瞬间）。清掉残留后马上重连基本都能成功，
         * 没必要让用户干等一个退避周期 —— 否则表现就是"时好时坏"。
         */
        val current = session ?: start(context) ?: start(context, ignoreBackoff = true)
            ?: return Outcome(null, REASON_SESSION_UNAVAILABLE, emptyList())
        val started = SystemClock.elapsedRealtime()
        /*
         * 屏幕尺寸必须传**物理屏**，不能用 resources.displayMetrics。
         *
         * 服务端拿这个值做 `usable.intersect(0,0,w,h)` 来算 WMS 裁剪框。
         * 传成窗口尺寸（小窗/分屏时完全不同）会让交集失败，
         * `regionAt()` 一直返回 null —— 表现就是
         * `wms: no safe region` 然后回退固定比例瞎裁，
         * 于是"识别到一大堆无关内容"。
         */
        val (screenW, screenH) = com.hyperboom.core.ScreenMetrics.currentScreenSize(context)
        val density = context.resources.displayMetrics.density
        val reply = try {
            current.request(
                x, y, packageName.orEmpty(), blocked,
                screenW, screenH, density, forceOcr, portalImageBounds, pressContentWindow, preferredWindowId, wechatVersionCode=wechatVersion(context,packageName.orEmpty()),
                probeTraverse=probeTraverse,
            )
        } catch (error: Exception) {
            /*
             * ==================== 写管道失败：立刻重建会话再试一次 ====================
             *
             * ## 实测到的必现失败
             *
             * 真机日志：
             *   12:10:32.902  RootNode: idle 91980ms, releasing UiAutomation
             *   12:13:15.966  capture failed: IOException: Stream closed
             *   12:13:15.970  Capture: miss reason=request_failed
             *   12:13:21.390  CAPTURE: success          ← 第二次才好
             *
             * 服务端有**空闲 90 秒自杀**的省电设计（IDLE_EXIT_MS）。
             * 它退出后管道就断了，但客户端还攥着旧 Session 不放，
             * 下一次取词往死管道里写 → Stream closed → 失败。
             *
             * 用户感受就是"同一个地方，有时能识别有时不能，再试一次又好了"
             * —— 其实取决于**距上次使用隔了多久**。
             *
             * ## 修法
             *
             * 写失败说明会话已死，丢掉重建并**当场重试一次**。
             * 重建通常 30~100ms，用户无感，比让他再按一次好得多。
             */
            BoomLog.w(TAG, "capture failed: " + error.javaClass.simpleName + ": " + error.message)
            close(current)

            val rebuilt = start(context, ignoreBackoff = true)
            if (rebuilt == null) {
                BoomLog.w(TAG, "session rebuild failed after write error")
                return Outcome(null, REASON_REQUEST_FAILED, emptyList())
            }
            /*
             * ==================== 重建后必须等窗口就绪 ====================
             *
             * ## 实测踩到的坑
             *
             * 真机日志（QQ 里长按）：
             *   19:13:23.631  capture failed: IOException: Stream closed
             *   19:13:24.062  RootNode: root node ready pid=24451
             *   19:13:24.066  RootNode: no content reason=no_window
             *   19:13:24.069  Capture: miss reason=no_window
             *
             * `root node ready` 和 `no content` 只隔 **4 毫秒**。
             *
             * 服务端回 `ready` 只表示 UiAutomation 连上了，
             * 但 `rootInActiveWindow` 这时往往还是 null ——
             * 无障碍服务需要一小段时间才能拿到当前活动窗口。
             *
             * 于是重建会话后的第一次请求**必然**报 `no_window`，
             * 用户看到的就是"这次炸不开，再按一次才好"。
             *
             * ## 修法
             *
             * 重建后先等一小段（实测 150ms 足够窗口就绪），再发请求。
             * 只加在**重建**这条冷路径上，正常路径零开销。
             */
            runCatching { Thread.sleep(REBUILD_SETTLE_MS) }

            val retryReply = try {
                rebuilt.request(
                    x, y, packageName.orEmpty(), blocked,
                    screenW, screenH, density, forceOcr, portalImageBounds, pressContentWindow, preferredWindowId, wechatVersionCode=wechatVersion(context,packageName.orEmpty()),
                    probeTraverse=probeTraverse,
                )
            } catch (retryError: Exception) {
                BoomLog.w(
                    TAG,
                    "retry failed: " + retryError.javaClass.simpleName + ": " + retryError.message,
                )
                close(rebuilt)
                return Outcome(null, REASON_REQUEST_FAILED, emptyList())
            }
            if (retryReply == null) {
                close(rebuilt)
                return Outcome(null, REASON_REQUEST_FAILED, emptyList())
            }
            return parseReply(retryReply, x, y, packageName, started)
        }
        if (reply == null) {
            /*
             * 没回应 = 服务端已经退出（空闲看门狗自杀、被系统清理、
             * 或者应用被强杀后管道半死）。必须把这条会话彻底丢掉，
             * 否则下一次还会往一个死管道里写，永远拿不到结果。
             *
             * 这就是"刚安装能用，用一会儿就时好时坏"的直接原因：
             * 看门狗释放了会话，客户端却还攥着旧 Session 不放。
             */
            BoomLog.i(TAG, "no reply, dropping dead session")
            close(current)
            return Outcome(null, REASON_NO_REPLY, emptyList())
        }
        return parseReply(reply, x, y, packageName, started)
    }

    /**
     * 把 root 侧返回的 JSON 转成 [Outcome]。
     *
     * 抽出来是为了让「写失败后重试」那条路径能复用同一套解析，
     * 不用把几十行解析代码写两遍（写两遍必然会有一处漏改）。
     */
    private fun parseReply(
        reply: org.json.JSONObject,
        x: Float,
        y: Float,
        packageName: String?,
        started: Long,
    ): Outcome {
        val passwords = parsePasswords(reply.optJSONArray("passwords"))
        val region = parseRegion(reply.optJSONObject("ocr_region"))
        val imageContent = reply.optString("ocr_kind") == "image"
        val windowId = reply.optInt("window_id", -1)
        if (!reply.optBoolean("found")) {
            val reason = reply.optString("reason", reply.optString("error", "?"))
            BoomLog.i(
                TAG,
                "no content reason=$reason passwords=${passwords.size} region=${region != null} image=$imageContent hint=${reply.optString("ocr_hint")}",
            )
            return Outcome(null, reason, passwords, region, imageContent, windowId,reply.optBoolean("clean_pixels_required",false),
                reply.optString("ocr_hint")=="pinned_window_accessibility_root_missing",
                reply.optBoolean("control_checked",false),parseRegion(reply.optJSONObject("hold_control")),reply.optJSONObject("control_diagnostics")?.toString(),
                nodeText = reply.optString("node_text"), nodeAnchor = reply.optInt("node_anchor", -1),
                traverseProbe = reply.optJSONObject("probe")?.toString().orEmpty())
        }
        val text = reply.optString("text")
        if (text.isBlank()) return Outcome(null, REASON_NO_TEXT, passwords, region, imageContent, windowId,
            nodeText = reply.optString("node_text"), nodeAnchor = reply.optInt("node_anchor", -1),
            traverseProbe = reply.optJSONObject("probe")?.toString().orEmpty())
        val elapsed = SystemClock.elapsedRealtime() - started
        BoomLog.i(TAG, "root hit pkg=" + reply.optString("pkg") + " len=" + text.length + " origin=" + reply.optString("node_origin") + " " + elapsed + "ms")
        return Outcome(
            result = CaptureResult(
                text = text,
                anchorOffset = reply.optInt("anchor", 0),
                source = CaptureResult.Source.ROOT_NODES,
                packageName = packageName,
                x = x,
                y = y,
                elapsedMs = elapsed,
            ),
            reason = null,
            passwordRects = passwords,
            windowId = windowId,
        )
    }

    /**
     * 通过 root helper 截图（比 `su screencap` 快一倍以上）。
     *
     * ## 为什么要走 helper
     *
     * 旧实现是主进程 `su screencap -p` 写 PNG 文件再读回来：
     * 两次跨进程 + PNG 编码 + 磁盘 IO，实测 797~1066ms。
     *
     * helper 里已有 UiAutomation 会话，`takeScreenshot()` 直接拿 Bitmap，
     * 裁剪和 JPEG 编码也在里面做，只回传 Base64 —— 实测 190~382ms。
     *
     * @param region 裁剪区域（已由 WMS 算好）；null 表示整屏
     * @return 位图；失败返回 null（调用方应回退到 `su screencap`）
     */
    data class Screenshot(val bitmap: android.graphics.Bitmap, val bounds: android.graphics.Rect)

    fun screenshot(context: Context, region: android.graphics.Rect? = null): android.graphics.Bitmap? =
        screenshotWithBounds(context, region)?.bitmap

    fun screenshotWithBounds(
        context: Context,
        region: android.graphics.Rect? = null,
    ): Screenshot? {
        val current = session ?: start(context) ?: start(context, ignoreBackoff = true)
            ?: return null
        return try {
            current.screenshot(region)
        } catch (error: Exception) {
            BoomLog.w(TAG, "screenshot failed: " + error.javaClass.simpleName)
            close(current)
            null
        }
    }

    /** 解析服务端算好的 OCR 裁剪区域。 */
    private fun parseRegion(json: JSONObject?): android.graphics.Rect? {
        json ?: return null
        val left = json.optInt("left", -1)
        val top = json.optInt("top", -1)
        val right = json.optInt("right", -1)
        val bottom = json.optInt("bottom", -1)
        if (right <= left || bottom <= top) return null
        return android.graphics.Rect(left, top, right, bottom)
    }

    /** 解析服务端回传的密码框矩形。 */
    private fun parsePasswords(array: JSONArray?): List<android.graphics.Rect> {
        if (array == null || array.length() == 0) return emptyList()
        val out = ArrayList<android.graphics.Rect>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            out.add(
                android.graphics.Rect(
                    item.optInt("l"),
                    item.optInt("t"),
                    item.optInt("r"),
                    item.optInt("b"),
                ),
            )
        }
        return out
    }

    @Synchronized
    /**
     * 启动（或复用）root 取词会话。
     *
     * ## 并发安全：必须整段互斥
     *
     * 这里原来是 `if (starting) return null` + `starting = true` 的非原子检查，
     * 两个线程可以同时通过检查，各自起一个 `app_process` ——
     * 第二个必然撞上：
     *
     * ```
     * 08:57:06.139  root node not ready: no response
     * 08:57:06.380  UiAutomationService ... already registered!
     * ```
     *
     * `already registered` 之后进入 2 秒退避，用户连按几下就全在退避里，
     * 表现为「转很久然后不识别」。
     *
     * 现在整段 `synchronized`，同一时刻只有一个线程在建会话；
     * 后到的线程稍微等一下就能直接拿到已建好的 session。
     */
    private fun start(context: Context, ignoreBackoff: Boolean = false): Session? {

        /* 快速路径：已有可用会话直接返回，不进锁。 */
        session?.let { existing ->
            if (existing.isAlive()) return existing
        }

        synchronized(START_LOCK) {

            /* 进锁后再看一次：可能前一个线程刚建好。 */
            session?.let { existing ->
                if (existing.isAlive()) return existing
                BoomLog.i(TAG, "stale session detected, reconnecting")
                close(existing)
            }
        val sinceFailure = SystemClock.elapsedRealtime() - lastFailureAt
        if (!ignoreBackoff && lastFailureAt > 0L && sinceFailure < RETRY_BACKOFF_MS) {
            BoomLog.d(TAG, "root node backing off " + (RETRY_BACKOFF_MS - sinceFailure) + "ms")
            return null
        }
        starting = true
        try {
            val apk = try {
                context.packageManager.getApplicationInfo(context.packageName, 0).sourceDir
            } catch (error: PackageManager.NameNotFoundException) {
                BoomLog.w(TAG, "apk unavailable", error)
                return null
            }
            /*
             * 把本进程 PID 传进去，让 root 进程能感知"客户端已死"。
             *
             * root 进程是 su 起的、独立于应用的生命周期：杀后台不会带走它，
             * 它会一直占着 UiAutomation 会话，导致重开应用后取词全线失效，
             * 直到看门狗超时才恢复（用户感知就是"过几分钟又好了"）。
             */
            val command = "CLASSPATH='" + apk.replace("'", "'\\''") +
                "' /system/bin/app_process /system/bin " +
                RootNodeMain::class.java.name + " --serve --parent=" + android.os.Process.myPid()
            val process = ProcessBuilder(com.hyperboom.core.RootShell.suPath(), "-c", command).start()
            val created = Session(process)
            val ready = created.awaitReady()
            if (ready == null || !ready.optBoolean("ready")) {
                val error = ready?.optString("error").orEmpty()
                BoomLog.w(TAG, "root node not ready: " + error.ifEmpty { "no response" })
                created.close()
                /*
                 * 会话被占时主动清掉遗留的 app_process。
                 *
                 * UiAutomation 全系统独占，只要有一个旧进程攥着它，
                 * 我们永远连不上，而且重启应用也没用 ——
                 * 用户看到的就是"root 取词突然全线失效，只能手动杀进程"。
                 * 这里在失败后清理**自己的**残留（按类名精确匹配，
                 * 不动其他工具的进程），下一次尝试就能拿到会话。
                 */
                /*
                 * ⚠️ 不要只判断 `error.contains("already registered")`。
                 *
                 * `already registered` 是服务端往 **stderr** 打的，
                 * 走的是 ready 消息里的 `error` 字段 —— 但实测拿到的
                 * `error` 是**空字符串**（服务端没等到会话就先超时了），
                 * 于是 `root node not ready: no response`，
                 * 而清理永远不触发，退避一直生效：
                 *
                 * ```
                 * 08:57:06.139  root node not ready: no response
                 * 08:57:06.380  (stderr) ... already registered!
                 * 08:57:06.140  root node backing off 1999ms
                 * ```
                 *
                 * 结果就是用户说的「全部转很久然后不识别」。
                 *
                 * 所以：**首次连接失败一律清理一次**再重试。
                 * 清理是按类名精确匹配自己的进程，不会误伤别的工具。
                 */
                if (true) {
                    /*
                     * ==================== UiAutomation 会话残留 ====================
                     *
                     * UiAutomation 是**全系统独占**的。旧进程被杀之后，
                     * 系统释放这个会话不是瞬时的 —— 立刻重连仍然会撞上
                     * `already registered`。
                     *
                     * 实测（今晚）：只 pkill 不等待，下一次取词必然再失败一次，
                     * 用户感知就是"识别不出来 / 很慢"。
                     *
                     * 所以这里：先杀干净 → **等 250ms 让系统释放** → 再重试一次。
                     */
                    /*
                     * ==================== 清理顺序：孤儿 → 卡死 ====================
                     *
                     * 上一版只调 [killOrphanSessions]，它按 `--parent=` 校验，
                     * 只杀父进程已死的。实测的死循环正是它漏掉的情况：
                     *
                     *     root node not ready: no response       <- 4s 超时
                     *     cleared stale root node processes      <- 一个也没杀
                     *     stderr: ... already registered!        <- 旧进程仍占着会话
                     *
                     * 旧进程的 --parent= 就是当前进程（它还活着），孤儿判定永远为假；
                     * 而它卡在 READY 之前，却继续攥着全系统独占的 UiAutomation。
                     *
                     * 现在：先清孤儿，再清「父进程是我、但这次没连上的」卡死会话。
                     * [killStaleSessions] 只杀**不是本次 created** 的那些，
                     * 不会误伤刚建好的会话（那是更早版本全杀的坑）。
                     *
                     * 等待从 250ms 提到 RELEASE_WAIT_MS：系统释放 UiAutomation
                     * 是异步的，250ms 常常不够，立刻重连会再撞一次，白等 4 秒。
                     */
                    var killed = 0
                    runCatching { killed += killOrphanSessions() }
                        .onFailure { BoomLog.w(TAG, "orphan cleanup failed", it) }
                    runCatching { killed += killStaleSessions(keep = created) }
                        .onFailure { BoomLog.w(TAG, "stale cleanup failed", it) }
                    BoomLog.i(TAG, "cleared " + killed + " stale session(s), waiting for release")
                    runCatching { Thread.sleep(RELEASE_WAIT_MS) }

                    /* 释放后重试；成功就继续用，失败才上报。 */
                    val retry = start(context, ignoreBackoff = true)
                    if (retry != null) {
                        BoomLog.i(TAG, "reconnected after cleanup")
                        return retry
                    }
                    /*
                     * 杀过还连不上 = 会话被别的进程长期占着。
                     * 继续每 4 秒重试只会让手势一直等，用户看到的就是卡住不动。
                     */
                    if (killed > 0) {
                        BoomLog.w(TAG, "root session still occupied after cleanup, backoff longer")
                        lastFailureAt = SystemClock.elapsedRealtime()
                        return null
                    }
                }
                lastFailureAt = SystemClock.elapsedRealtime()
                return null
            }
            BoomLog.i(TAG, "root node ready pid=" + ready.optInt("pid"))
            session = created
            synchronized(sessionReadySignal) { sessionReadySignal.notifyAll() }
            return created
        } catch (error: Exception) {
            BoomLog.w(TAG, "root node start failed: " + error.javaClass.simpleName, error)
            return null
        } finally {
            starting = false
            synchronized(sessionReadySignal) { sessionReadySignal.notifyAll() }
        }
        }
    }

    private fun close(target: Session) {
        if (session === target) session = null
        target.close()
    }

    /**
     * 预热 root 会话：只把 `app_process` 拉起来、连上 UiAutomation，不取词。
     *
     * ## 为什么需要
     *
     * 用户的反馈是「切后台再回来，第一次识别必定很卡，识别球卡 1~2 秒」。
     *
     * 根因有两层：
     * 1. [RootNodeMain] 空闲 90 秒会主动退出释放 UiAutomation ——
     *    切后台久了会话就没了；
     * 2. 重建会话（su + app_process + UiAutomation 连接）实测要 **1.1 秒**
     *    （日志：`08:32:33.456 down` → `08:32:34.672 root node ready`）。
     *
     * 所以不在用户手势路径上建会话，改成服务启动时提前建好。
     *
     * ## 为什么不用 captureEx 预热（踩过的坑）
     *
     * 之前试过调 `captureEx(-1,-1,null)` 预热，结果**把取词搞坏了**：
     * ```
     * 08:25:00.070  root session warmed in 389ms
     * 08:25:50.009  root session warmed in 8011ms   ← 一次 8 秒
     * ```
     * 因为 `captureEx` 内部对会话加锁串行，预热会长期占住那把锁，
     * 而且坐标 (-1,-1) 会走完整窗口遍历、在应用没起来时反复失败进退避。
     *
     * 现在只调 [start]，不碰取词主路径、不抢锁。
     *
     * **必须在后台线程调用。**
     */
    fun prewarm(context: Context): Boolean {
        if (session?.isAlive() == true) return true

        /*
         * ==================== 先清理「别人的」旧会话 ====================
         *
         * ## 用户报的问题
         * 「删后台第一次识别，不会卡住了，但是识别会很慢，之后第二次以上就正常了。」
         *
         * ## 日志实证（09:12）
         * ```
         * 09:12:32~33   应用进程重建（20166 → 20301）
         * 09:12:33.776  prewarm → already registered!   ← 旧进程还攥着 UiAutomation
         * 09:12:35.298  用户长按，会话不可用
         * 09:12:37.526  not ready（等 4 秒超时）
         * 09:12:37.579  才清理残留
         * 09:12:38.108  终于建好        ← 第一次共耗 2.8 秒
         * ```
         *
         * ## 为什么旧进程还活着
         *
         * 本进程（root 侧）有父进程生命线：父进程消失后先等
         * [com.hyperboom.capture.root.RootNodeMain] 的宽限期再释放会话。
         * 应用被系统杀掉重建时，**旧 root 进程不知道新进程已经是"自己人"**，
         * 它只认自己那个已死的 `--parent=` PID，于是在宽限期里继续攥着
         * 全系统独占的 UiAutomation —— 新进程只能干等它超时。
         *
         * ## 正确做法
         *
         * 新进程启动时，把**父进程不是自己**的旧 RootNodeMain 直接清掉，
         * 不等它自我超时。按类名精确匹配，不动别的工具（HyperDragShare 等）的进程。
         *
         * 只杀"父进程已死"的：如果另一个还活着的 HyperBoom 进程正用着会话
         * （理论上不存在，因为单进程），杀了会互相打架，所以带 `--parent=` 校验。
         */
        runCatching { killOrphanSessions() }
            .onFailure { BoomLog.d(TAG, "orphan cleanup failed: " + it.javaClass.simpleName) }

        return start(context, ignoreBackoff = true) != null
    }

    /**
     * 清掉「父进程已死」的孤儿 RootNodeMain 会话。
     *
     * ## 为什么必须清
     *
     * 应用被系统杀掉重建时，旧 root 进程不知道自己那个 `--parent=` 已经死了，
     * 它会在 [com.hyperboom.capture.root.RootNodeMain] 的宽限期里继续攥着
     * **全系统独占**的 UiAutomation。新进程只能干等它超时，
     * 用户感受就是「删后台第一次识别很慢」（实测 2.8 秒）。
     *
     * ## 为什么不直接 pkill 全杀
     *
     * 会把**本进程刚建好**的会话一起干掉，于是又进入重建循环。
     * 所以必须校验 `--parent=`：只杀父进程已不存在的。
     *
     * 按类名精确匹配，不动 HyperDragShare 等其他工具的 app_process。
     *
     * @return 杀掉的进程数
     */
    private fun killOrphanSessions(): Int {
        val myPid = android.os.Process.myPid()
        val ps = ProcessBuilder(com.hyperboom.core.RootShell.suPath(), "-c", "ps -A -o pid,args")
            .redirectErrorStream(true).start().inputStream.bufferedReader().readText()

        var killed = 0
        ps.lineSequence().forEach { line ->
            if (!line.contains("com.hyperboom.capture.root.RootNodeMain")) return@forEach
            val parentPid = PARENT_ARG.find(line)?.groupValues?.get(1)?.toIntOrNull()
                ?: return@forEach
            /* 自己的会话：留着。 */
            if (parentPid == myPid) return@forEach
            /* 父进程还活着 = 别的活跃客户端，别动。 */
            if (java.io.File("/proc/" + parentPid).exists()) return@forEach
            val pid = line.trim().substringBefore(' ').toIntOrNull() ?: return@forEach
            runCatching {
                ProcessBuilder(com.hyperboom.core.RootShell.suPath(), "-c", "kill -9 " + pid)
                    .start().waitFor()
                killed++
            }
        }
        if (killed > 0) {
            BoomLog.i(TAG, "cleared " + killed + " orphan root node session(s)")
            /* 给系统 200ms 释放 UiAutomation，否则立刻重连仍撞 already registered。 */
            runCatching { Thread.sleep(200) }
        }
        return killed
    }

    /**
     * 清掉「父进程是本进程、但这次连接没成功」的卡死会话。
     *
     * ## 为什么需要（和 [killOrphanSessions] 的区别）
     *
     * [killOrphanSessions] 只处理**父进程已死**的孤儿。可实际遇到的是另一种：
     *
     * ```
     * root node not ready: no response
     * cleared stale root node processes, waiting for release   <- 一个都没杀
     * stderr: ... UiAutomationService ... already registered!
     * (4s 后) root node not ready: no response                 <- 无限循环
     * ```
     *
     * 旧会话的 `--parent=` 就是当前进程本身（活得好好的），孤儿判定永远为假；
     * 但它卡在自己的 READY 之前，仍攥着全系统独占的 UiAutomation，
     * 于是新建的会话只能撞 `already registered` —— 取词全线失效。
     *
     * ## 为什么不直接全杀
     *
     * 更早的版本 pkill 全杀过，会连**本进程刚建好**的会话一起干掉，
     * 又回到重建循环。所以这里显式排除本次 [keep] 那个进程。
     *
     * @param keep 本次刚创建、尚未判定失败的会话，绝不能杀。
     * @return 杀掉的进程数
     */
    private fun killStaleSessions(keep: Session?): Int {
        val keepPids = keep?.childPids() ?: emptySet()
        val myPid = android.os.Process.myPid()
        val ps = ProcessBuilder(com.hyperboom.core.RootShell.suPath(), "-c", "ps -A -o pid,args")
            .redirectErrorStream(true).start().inputStream.bufferedReader().readText()

        var killed = 0
        ps.lineSequence().forEach { line ->
            if (!line.contains("com.hyperboom.capture.root.RootNodeMain")) return@forEach
            val parentPid = PARENT_ARG.find(line)?.groupValues?.get(1)?.toIntOrNull()
                ?: return@forEach
            /* 只处理挂在当前进程下的 */
            if (parentPid != myPid) return@forEach
            val pid = line.trim().substringBefore(' ').toIntOrNull() ?: return@forEach
            /* 本次刚建的那个不能杀，否则自己把自己拆了 */
            if (pid in keepPids) return@forEach
            runCatching {
                ProcessBuilder(com.hyperboom.core.RootShell.suPath(), "-c", "kill -9 " + pid)
                    .start().waitFor()
                killed++
            }
        }
        if (killed > 0) {
            BoomLog.i(TAG, "killed " + killed + " stuck session(s) under own parent")
            runCatching { Thread.sleep(200) }
        }
        return killed
    }

    /** 从 ps 行里取 `--parent=<pid>`。 */
    private val PARENT_ARG = Regex("--parent=(\\d+)")

    fun shutdown() {
        session?.let { close(it) }
    }

    class Session(private val process: Process) {

        /**
         * 这个会话可能占用的进程号。
         *
         * `su -c "CLASSPATH=... app_process ..."` 会起两层：su 的 sh 包一层，
         * 真正的 app_process 是它的子进程。两者都算「本次刚建的」，
         * 清理时必须一起排除，否则会把自己刚建好的会话杀掉。
         */
        fun childPids(): Set<Int> {
            val out = LinkedHashSet<Int>()
            /*
             * Process.pid() 是 API 34+ 才有的；minSdk 虽是 34，
             * 但 ART 实现仍可能走旧路径，用反射读 `pid` 字段最稳。
             */
            val directPid = runCatching {
                Process::class.java.getDeclaredField("pid").apply { isAccessible = true }
                    .get(process) as Int
            }.getOrNull() ?: return emptySet()
            out.add(directPid)
            /* Linux 上 app_process 是 sh 的子进程：找父 PID 指向它的进程 */
            runCatching {
                java.io.File("/proc").listFiles()?.forEach { dir ->
                    val pid = dir.name.toIntOrNull() ?: return@forEach
                    val stat = java.io.File(dir, "stat")
                    if (!stat.exists()) return@forEach
                    val text = runCatching { stat.readText() }.getOrNull() ?: return@forEach
                    val close = text.lastIndexOf(')')
                    if (close < 0) return@forEach
                    val ppid = text.substring(close + 1).trim().split(' ').getOrNull(1)?.toIntOrNull()
                    if (ppid == directPid) out.add(pid)
                }
            }
            return out
        }

        private val requestLock = RootRequestLane()
        private val requestSequence = AtomicLong()

        private fun requestTag(): String = android.os.Process.myPid().toString()+":"+requestSequence.incrementAndGet()

        private fun awaitTaggedReply(tag: String,timeoutMs: Long): JSONObject? {
            val end=SystemClock.elapsedRealtime()+timeoutMs
            while(true) {
                val remaining=end-SystemClock.elapsedRealtime()
                if(remaining<=0L) return null
                val reply=replies.poll(remaining,TimeUnit.MILLISECONDS) ?: return null
                if(RootReplyIdentity.matches(tag,reply.optString("request_id"))) return reply
                // This is a bounded event wait for an outstanding request, NOT idle polling.
            }
        }
        private val replies = LinkedBlockingQueue<JSONObject>()
        private val closed = AtomicBoolean(false)
        private val output: OutputStream = process.outputStream

        init {
            Thread({ pump(process.inputStream) }, "hb-root-node-out").apply {
                isDaemon = true
                start()
            }
            Thread({ pumpError() }, "hb-root-node-err").apply {
                isDaemon = true
                start()
            }
        }

        private fun pump(stream: InputStream) {
            try {
                BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isBlank()) continue
                        runCatching { replies.offer(JSONObject(line)) }
                    }
                }
            } catch (_: Exception) {
            }
        }

        private fun pumpError() {
            try {
                BufferedReader(InputStreamReader(process.errorStream, StandardCharsets.UTF_8)).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        BoomLog.d(TAG, "stderr: " + line.take(200))
                    }
                }
            } catch (_: Exception) {
            }
        }

        fun awaitReady(): JSONObject? = replies.poll(TIMEOUT_MS, TimeUnit.MILLISECONDS)

        internal fun request(
            x: Float,
            y: Float,
            pkg: String,
            blocked: Collection<String>,
            screenWidth: Int,
            screenHeight: Int,
            density: Float,
            forceOcr: Boolean,
            portalImageBounds: android.graphics.Rect?,
            pressContentWindow: com.hyperboom.capture.PressContentWindow?,
            preferredWindowId: Int,
            controlProbe: Boolean = false,
            wechatVersionCode: Long = -1L,
            probeTraverse: Boolean = false,
        ): JSONObject? {
            val tag=requestTag()
            val payload = JSONObject().put("request_id",tag).put("wechat_version_code",wechatVersionCode)
                .put("x", x.toDouble())
                .put("y", y.toDouble())
                .put("pkg", pkg)
                /*
                 * 窗口尺寸与密度：服务端算 OCR 裁剪框要用。
                 *
                 * 服务端在 app_process 里拿不到"当前应用窗口"的
                 * 显示指标，必须由主进程带过去；缺了就只能放弃
                 * 精准区域，退回固定比例瞎裁。
                 */
                .put("width", screenWidth)
                .put("height", screenHeight)
                .put("density", density)
                .put("force_ocr", forceOcr)
            if (controlProbe) payload.put("op","hold_control")
            if (probeTraverse) payload.put("probe_traverse", true)
            if (portalImageBounds != null && !portalImageBounds.isEmpty && com.hyperboom.capture.PortalRoutingPolicy.supports(pkg)) {
                payload.put("portal_image", JSONObject()
                    .put("left", portalImageBounds.left).put("top", portalImageBounds.top)
                    .put("right", portalImageBounds.right).put("bottom", portalImageBounds.bottom))
            }
            if (pressContentWindow != null && pressContentWindow.packageName == pkg) {
                val origin = pressContentWindow
                payload.put("press_content_window", JSONObject()
                    .put("token",origin.token).put("pkg",origin.packageName).put("uid",origin.ownerUid)
                    .put("name",origin.windowName).put("started_at",origin.startedAt)
                    .put("activity",origin.activityToken ?: "")
                    .put("left",origin.bounds.left).put("top",origin.bounds.top)
                    .put("right",origin.bounds.right).put("bottom",origin.bounds.bottom)
                    .put("initially_visible",JSONArray(origin.initiallyVisible.toList()))
                    .put("preferred_window_id",preferredWindowId))
            }
            if (blocked.isNotEmpty()) {
                val array = JSONArray()
                blocked.forEach { array.put(it) }
                payload.put("blocked", array)
            }
            val acquired = requestLock.acquire(controlProbe)
            if (!acquired) return JSONObject().put("found",false).put("reason","control_probe_busy")
            return try {
                replies.clear()
                output.write((payload.toString() + "\n").toByteArray(StandardCharsets.UTF_8))
                output.flush()
                awaitTaggedReply(tag,if (controlProbe) CONTROL_PROBE_TIMEOUT_MS else TIMEOUT_MS)
            } finally { requestLock.release() }
        }

        /**
         * 请求服务端截图并裁剪，返回解码后的 Bitmap。
         *
         * @param region 裁剪区域；null 表示整屏
         * @return 位图；失败返回 null
         */
        fun screenshot(region: android.graphics.Rect?): Screenshot? {
            val tag=requestTag()
            val payload = JSONObject().put("op", "screenshot").put("request_id",tag)
            if (region != null && !region.isEmpty) {
                payload
                    .put("left", region.left)
                    .put("top", region.top)
                    .put("right", region.right)
                    .put("bottom", region.bottom)
            }
            requestLock.acquire(false)
            val reply = try {
                replies.clear()
                output.write((payload.toString() + "\n").toByteArray(StandardCharsets.UTF_8))
                output.flush()
                awaitTaggedReply(tag,TIMEOUT_MS)
            } finally { requestLock.release() }
            if (reply == null) return null
            if (!reply.optBoolean("found")) {
                BoomLog.w(TAG, "screenshot rejected: " + reply.optString("reason", "?"))
                return null
            }
            val base64 = reply.optString("image_base64")
            if (base64.isBlank()) return null
            return runCatching {
                val bytes = android.util.Base64.decode(base64, android.util.Base64.NO_WRAP)
                val bitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@runCatching null
                val actual = parseRegion(reply.optJSONObject("crop"))
                if (actual == null || actual.width() != bitmap.width || actual.height() != bitmap.height ||
                    (region != null && region != actual)
                ) {
                    bitmap.recycle()
                    BoomLog.w(TAG, "screenshot geometry changed; refusing stale crop")
                    null
                } else Screenshot(bitmap, actual)
            }.getOrNull()
        }

        /** 服务端是否还活着。空闲看门狗自杀后这里会变成 false。 */
        fun isAlive(): Boolean = !closed.get() && process.isAlive

        fun close() {
            if (!closed.compareAndSet(false, true)) return
            runCatching { output.close() }
            runCatching { process.destroy() }
        }
    }
}
