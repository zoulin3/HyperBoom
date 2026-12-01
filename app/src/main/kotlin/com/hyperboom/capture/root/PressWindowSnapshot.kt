package com.hyperboom.capture.root

import android.graphics.Rect
import com.hyperboom.capture.CaptureBounds
import com.hyperboom.capture.ocr.OcrRegionPolicy
import java.util.regex.Pattern

/**
 * 焦点应用窗口的快照，以及它上方所有遮挡窗口。
 *
 * ## 解决什么问题
 *
 * 截图 OCR 时如果按固定比例瞎裁，会把这几种东西一起认进来：
 * - **状态栏**（时间、电量、信号）
 * - **导航条**（底部手势条）
 * - **软键盘**（按键字母、候选词）
 * - **悬浮窗 / 气泡 / 通知横幅**
 * - **相邻的聊天记录**（用户按的是联系人名字，却把下面的消息一起认了）
 *
 * 上游（HyperDragShare `PressWindowSnapshot`）的做法是：
 * 从 `dumpsys window` 解析出**焦点窗口**和它**上方的所有遮挡窗口**，
 * 裁剪时逐个避让；触点本身被遮挡时，还会找最近的可见区域。
 *
 * ## 为什么必须 fail-closed
 *
 * 任何一环拿不到明确信息就拒绝 —— 不猜。猜错的代价是
 * "把别人的内容认出来"，比"这次没识别"糟糕得多。
 *
 * 这套正则全部对着真机 `dumpsys window` 输出调过，不是凭空写的。
 */
internal class PressWindowSnapshot(
    /** 窗口 token，用于判断"两次快照是不是同一个窗口"。 */
    val token: String,
    val packageName: String,
    val windowName: String,
    /** 焦点窗口的屏幕矩形。 */
    val bounds: Rect,
    /** 焦点窗口**上方**的遮挡矩形列表。 */
    private val occlusions: List<Rect>,
) {

    /**
     * 算出触点附近一块**安全**的裁剪区域。
     *
     * @param x 触点屏幕 x
     * @param y 触点屏幕 y
     * @param width 屏幕宽
     * @param height 屏幕高
     * @return 安全区域；被遮挡且找不到替代、或参数非法时返回 null
     */
    fun regionAt(x: Float, y: Float, width: Int, height: Int): Rect? {
        val screen = CaptureBounds(0, 0, width, height)
        val window = CaptureBounds(bounds.left, bounds.top, bounds.right, bounds.bottom)
        val requested = OcrRegionPolicy.around(x, y, window, screen) ?: return null
        return safeRegion(Rect(requested.left, requested.top, requested.right, requested.bottom), x, y, width, height)
    }

    /** Same occlusion policy for a real picture rectangle; not a fixed-height strip. */
    fun safeRegion(requested: Rect, x: Float, y: Float, width: Int, height: Int): Rect? {
        val safe = OcrRegionPolicy.clip(
            CaptureBounds(requested.left, requested.top, requested.right, requested.bottom),
            CaptureBounds(bounds.left, bounds.top, bounds.right, bounds.bottom),
            CaptureBounds(0, 0, width, height), x, y,
            occlusions.map { CaptureBounds(it.left, it.top, it.right, it.bottom) },
        ) ?: return null
        return Rect(safe.left, safe.top, safe.right, safe.bottom)
    }

    /** 区域必须落在窗口内、且不与任何遮挡物相交。 */
    private fun permits(region: Rect): Boolean {
        if (region.isEmpty || !bounds.contains(region)) return false
        for (obstacle in occlusions) {
            if (Rect.intersects(region, obstacle)) return false
        }
        return true
    }

    /** 两次快照是否指向同一个窗口（token + 名字 + 矩形全比）。 */
    fun sameWindow(other: PressWindowSnapshot?): Boolean =
        other != null && token == other.token &&
            windowName == other.windowName && bounds == other.bounds

    companion object {

        private val WINDOW = Pattern.compile("Window #\\d+ Window\\{([^ ]+) ([^ ]+) ([^}]+)\\}:")
        private val FOCUS = Pattern.compile("mCurrentFocus=Window\\{([^ ]+) ([^ ]+) ([^}]+)\\}")
        private val DISPLAY = Pattern.compile("\\bmDisplayId=(\\d+)\\b")
        private val FRAME_PAIR = Pattern.compile(
            "\\bframe=\\[\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*]\\[\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*]",
        )
        private val FRAME_RECT = Pattern.compile(
            "\\bframe=Rect\\(\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*-\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*\\)",
        )
        private val HANDLE_FRAME = Pattern.compile(
            "(?:\\[|,\\s*)([0-9a-fA-F]+) ([^,]+), frame=\\[Rect\\(\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*-\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*\\)\\].*?displayId=(\\d+)",
        )
        private val TYPE = Pattern.compile("\\bty=([A-Z_]+)\\b")
        private val HEX_FLAGS = Pattern.compile("\\bfl=0x([0-9a-fA-F]+)")
        private val SECURE_FLAG = Pattern.compile("\\bfl=[^\\r\\n]*\\bSECURE\\b")
        private val VIEW_VISIBILITY = Pattern.compile("\\bmViewVisibility=0x([0-9a-fA-F]+)\\b")
        private val ZERO_ALPHA = Pattern.compile("(?:mShownAlpha|mAlpha|alpha)=0(?:\\.0+)?(?:[\\s}]|$)")
        private val OWNER_PACKAGE = Pattern.compile("\\bmOwnerUid=\\d+[^\\r\\n]*?\\bpackage=([^\\s]+)")
        private val NAVIGATION_INSETS = Pattern.compile(
            "InsetsFrameProvider: \\{[^\\r\\n]*?type=navigationBars, source=FRAME,[^\\r\\n]*?insetsSize=Insets\\{left=(\\d+), top=(\\d+), right=(\\d+), bottom=(\\d+)\\}\\}",
        )
        /*
         * 显示尺寸。不同 ROM 写法不同：
         * - 部分 ROM：`displayId=0, mLogicalSize=1280x2772`
         * - 本机（HyperOS 4）：`init=1280x2772 520dpi ... cur=1280x2772`
         *
         * 只用它推算"导航栏没有 frame 时的位置"，是可选路径，
         * 两个都匹配不到也不影响主流程。
         */
        private val DISPLAY_SIZE = Pattern.compile(
            "displayId=0, mLogicalSize=(\\d+)x(\\d+)|init=(\\d+)x(\\d+) ",
        )
        private const val FLAG_SECURE = 0x2000

        /** 解析结果：成功时带快照，失败时带原因。 */
        class ParseResult(val snapshot: PressWindowSnapshot?, val reason: String)

        fun rejected(reason: String) = ParseResult(null, reason)
        fun accepted(snapshot: PressWindowSnapshot) = ParseResult(snapshot, "")

        private class WindowHandle(val bounds: Rect)

        private class WindowData(
            val name: String,
            val ownerPackage: String,
            val display: Int,
            val frame: Rect?,
            val type: String,
            val block: String,
            val surface: Boolean,
            val visible: Boolean,
            val secure: Boolean,
        )

        /**
         * 解析 `dumpsys window` 输出。
         *
         * 逐层校验，任一环不明确就拒绝（fail-closed）。
         */
        fun parseDetailed(dump: String?, pressedToken: String? = null, cleanMenuTokens: Set<String> = emptySet()): ParseResult {
            if (dump.isNullOrEmpty()) return rejected("window_dump_empty")

            // 1. 必须有焦点窗口
            val focusMatcher = if (pressedToken == null) FOCUS.matcher(dump) else WINDOW.matcher(dump)
            var found = focusMatcher.find()
            if (pressedToken != null) while (found && focusMatcher.group(1) != pressedToken) found = focusMatcher.find()
            if (!found) return rejected(if (pressedToken == null) "focus_missing" else "pressed_window_missing")
            val focusToken = focusMatcher.group(1) ?: return rejected("focus_identity_invalid")
            val windowName = focusMatcher.group(3)?.trim() ?: return rejected("focus_identity_invalid")
            val slash = windowName.indexOf('/')
            if (focusToken.isEmpty() || slash <= 0 || slash == windowName.length - 1) {
                return rejected("focus_identity_invalid")
            }
            val packageName = windowName.substring(0, slash)

            // 2. 显示尺寸（导航栏无 frame 时要用它推算）
            val displaySizeMatcher = DISPLAY_SIZE.matcher(dump)
            val displayBounds = if (displaySizeMatcher.find()) {
                // 两个分支：1/2 = mLogicalSize，3/4 = init=
                val w = displaySizeMatcher.group(1) ?: displaySizeMatcher.group(3)
                val h = displaySizeMatcher.group(2) ?: displaySizeMatcher.group(4)
                if (w != null && h != null) Rect(0, 0, w.toInt(), h.toInt()) else null
            } else {
                null
            }

            val handles = readVisibleHandles(dump)

            // 3. 按 `Window #N` 切块
            val blocks = ArrayList<String>()
            val matcher = WINDOW.matcher(dump)
            var start = -1
            while (matcher.find()) {
                if (start >= 0) blocks.add(dump.substring(start, matcher.start()))
                start = matcher.start()
            }
            if (start >= 0) blocks.add(dump.substring(start))
            if (blocks.isEmpty()) return rejected("window_blocks_missing")

            // 4. 找到焦点窗口所在的块
            var focusIndex = -1
            for (i in blocks.indices) {
                val header = WINDOW.matcher(blocks[i])
                if (header.find() && focusToken == header.group(1)) {
                    focusIndex = i
                    break
                }
            }
            if (focusIndex < 0) return rejected("focus_window_missing")

            // 5. 读焦点窗口属性，逐条否决
            val focused = readWindow(blocks[focusIndex], handles)
                ?: return rejected("focus_metadata_invalid")
            if (focused.display != 0) return rejected("focus_not_default_display")
            if (!focused.visible) return rejected("focus_not_visible")
            if (!focused.surface) return rejected("focus_surface_missing")
            if (focused.secure) return rejected("focus_secure")
            if (focused.type != "BASE_APPLICATION" && focused.type != "APPLICATION") {
                return rejected("focus_type_unsupported")
            }
            val frame = focused.frame ?: return rejected("focus_bounds_missing")
            if (frame.isEmpty) return rejected("focus_bounds_missing")

            /*
             * 6. 收集焦点窗口**上方**的所有可见窗口作为遮挡。
             *
             * `dumpsys window` 里窗口顺序是**从上到下**，
             * 所以索引小于 focusIndex 的都在它上面。
             */
            val occlusions = ArrayList<Rect>()
            for (i in 0 until focusIndex) {
                val aboveHeader = WINDOW.matcher(blocks[i])
                if (aboveHeader.find() && aboveHeader.group(1) in cleanMenuTokens) continue
                val above = readWindow(blocks[i], handles)
                    ?: return rejected("occlusion_metadata_invalid")
                if (above.display != 0 || !above.visible || !above.surface) continue
                // MIUI 的透明手势层不是真遮挡，放行
                if (isVerifiedTransparentMiuiGestureStub(above)) continue
                /*
                 * ==================== 哪些系统窗口要排除 ====================
                 *
                 * ## 状态栏 / 导航栏必须**保留**在遮挡列表里
                 *
                 * 它们是 `regionAt` 里"把裁剪框往下压"的关键：
                 * 微信窗口是 `LAYOUT_FULLSCREEN`，frame 从 (0,0) 开始，
                 * 覆盖状态栏区域。如果不把状态栏当遮挡，裁剪框就从 y=0
                 * 起算，把状态栏的时间、电量、信号一起截进去。
                 *
                 * 上游正是靠这一步：状态栏 `(0,0)-(1280,152)` 在列表里，
                 * 触点在 y=183 时 `y >= obstacle.bottom` 成立，
                 * 于是 `region.top = 152`，裁剪框被抬到状态栏下方。
                 *
                 * ## 输入法 / 壁纸必须排除
                 *
                 * - **输入法**：用户长按键盘时 `KeyboardState` 在更早阶段
                 *   就拦掉了，能走到 OCR 说明不在键盘上。而它在 dump 里
                 *   的 frame 常常是"从状态栏下面到屏幕底部"，
                 *   一旦被当成遮挡会判成"触点被遮挡"，四个方向都找不到
                 *   替代区域 → WMS 直接放弃。
                 * - **壁纸**：永远在应用窗口下面，不可能是遮挡。
                 */
                if (isExcludedFromOcclusion(above)) continue
                var obstacle = above.frame
                if (obstacle == null && above.type == "NAVIGATION_BAR") {
                    obstacle = navigationBarFrame(above, displayBounds)
                }
                if (obstacle == null || obstacle.isEmpty) {
                    return rejected("visible_occlusion_bounds_missing")
                }
                occlusions.add(Rect(obstacle))
            }

            return accepted(
                PressWindowSnapshot(focusToken, packageName, windowName, Rect(frame), occlusions),
            )
        }

        private fun readVisibleHandles(dump: String): Map<String, WindowHandle> {
            val out = HashMap<String, WindowHandle>()
            val start = dump.indexOf(" visible windows: [")
            if (start < 0) return out
            var end = dump.indexOf(" display info(s):", start)
            if (end < 0) end = dump.indexOf(" window handles on display(s):", start)
            if (end < 0) end = dump.length
            val matcher = HANDLE_FRAME.matcher(dump.substring(start, end))
            while (matcher.find()) {
                val token = matcher.group(1) ?: continue
                out[token] = WindowHandle(
                    Rect(
                        matcher.group(3)!!.toInt(),
                        matcher.group(4)!!.toInt(),
                        matcher.group(5)!!.toInt(),
                        matcher.group(6)!!.toInt(),
                    ),
                )
            }
            return out
        }

        private fun readWindow(block: String, handles: Map<String, WindowHandle>): WindowData? {
            val header = WINDOW.matcher(block)
            if (!header.find()) return null
            val displayMatcher = DISPLAY.matcher(block)
            var frameMatcher = FRAME_RECT.matcher(block)
            var hasFrame = frameMatcher.find()
            if (!hasFrame) {
                frameMatcher = FRAME_PAIR.matcher(block)
                hasFrame = frameMatcher.find()
            }
            val typeMatcher = TYPE.matcher(block)
            val packageMatcher = OWNER_PACKAGE.matcher(block)
            if (!displayMatcher.find() || !typeMatcher.find() ||
                !block.contains("mHasSurface=") || !block.contains("isOnScreen=") ||
                !block.contains("isVisible=")
            ) {
                return null
            }
            var frame = if (hasFrame) {
                Rect(
                    frameMatcher.group(1)!!.toInt(),
                    frameMatcher.group(2)!!.toInt(),
                    frameMatcher.group(3)!!.toInt(),
                    frameMatcher.group(4)!!.toInt(),
                )
            } else {
                null
            }
            if (frame == null) {
                val handle = handles[header.group(1)]
                if (handle != null) frame = Rect(handle.bounds)
            }
            val surface = block.contains("mHasSurface=true")
            val view = VIEW_VISIBILITY.matcher(block)
            val viewIsVisible = !view.find() || view.group(1)!!.toInt(16) == 0
            val visible = viewIsVisible && block.contains("isOnScreen=true") &&
                block.contains("isVisible=true") &&
                !ZERO_ALPHA.matcher(block).find()
            var secure = SECURE_FLAG.matcher(block).find()
            val flagsMatcher = HEX_FLAGS.matcher(block)
            if (flagsMatcher.find()) {
                secure = secure ||
                    (flagsMatcher.group(1)!!.toLong(16) and FLAG_SECURE.toLong()) != 0L
            }
            val ownerPackage = if (packageMatcher.find()) packageMatcher.group(1) ?: "" else ""
            return WindowData(
                header.group(3)?.trim() ?: "",
                ownerPackage,
                displayMatcher.group(1)!!.toInt(),
                frame,
                typeMatcher.group(1)!!,
                block,
                surface,
                visible,
                secure,
            )
        }

        /**
         * 不参与遮挡判定的窗口。
         *
         * **注意状态栏 / 导航栏不在这个列表里** —— 它们必须保留，
         * 用来把裁剪框压到状态栏下方。详见调用点注释。
         */
        private fun isExcludedFromOcclusion(window: WindowData): Boolean {
            val type = window.type
            if (type == "INPUT_METHOD" || type == "INPUT_METHOD_DIALOG") return true
            if (window.name.contains("Wallpaper", ignoreCase = true)) return true
            /*
             * ==================== 自己的浮层必须排除 ====================
             *
             * 这是实测踩到的最隐蔽的一个坑。
             *
             * 识别球/光晕在长按成立时就弹出来了（用户需要即时反馈），
             * 而它是**全屏的 APPLICATION_OVERLAY**：
             * ```
             * Window #10 com.hyperboom
             *   ty=APPLICATION_OVERLAY  mAttrs={(0,0)(fillxfill)}
             * ```
             * 它在目标应用窗口**上方**，于是 WMS 判定"整个屏幕被遮挡"，
             * `regionAt()` 返回 null，每次都回退到固定比例瞎裁。
             *
             * 表现就是：WMS 代码全对、日志显示"触点被遮挡"、
             * 但那个遮挡物其实是我们自己。
             *
             * 自己的浮层不遮挡"下层应用的内容" —— 我们要截的正是
             * 下层的内容，浮层只是半透明反馈，不会污染截图语义
             * （真正会污染的是别的应用的悬浮窗/气泡）。
             */
            if (window.ownerPackage == "com.hyperboom") return true
            return false
        }

        /**
         * MIUI 的透明边缘手势层。
         *
         * 它们在 `dumpsys` 里看起来是"可见窗口"，但实际是**裁剪的透明
         * 输入层**，不遮挡任何内容。不排除的话，几乎所有长按都会被
         * 误判成"被遮挡"而放弃识别。
         *
         * 只对这**一个精确组合**放行 —— 不是"所有透明窗口都放行"。
         */
        private fun isVerifiedTransparentMiuiGestureStub(window: WindowData): Boolean {
            if (window.ownerPackage != "com.miui.home") return false
            if (window.type != "MAGNIFICATION_OVERLAY") return false
            if (window.name != "GestureStubLeft" && window.name != "GestureStubRight") return false
            val flags = window.block
            return flags.contains("NOT_FOCUSABLE") &&
                flags.contains("NOT_TOUCH_MODAL") &&
                flags.contains("LAYOUT_IN_SCREEN")
        }

        /**
         * 导航栏没有 frame 时，用 insets 推算。
         *
         * 只接受"纯底部"形态（left/top/right 都是 0、bottom 合理），
         * 别的一律拒绝 —— 侧边导航栏、手势条都不猜。
         */
        private fun navigationBarFrame(window: WindowData, displayBounds: Rect?): Rect? {
            if (window.ownerPackage != "com.android.systemui") return null
            if (displayBounds == null || displayBounds.isEmpty) return null
            val insets = NAVIGATION_INSETS.matcher(window.block)
            if (!insets.find()) return null
            val left = insets.group(1)!!.toInt()
            val top = insets.group(2)!!.toInt()
            val right = insets.group(3)!!.toInt()
            val bottom = insets.group(4)!!.toInt()
            if (left != 0 || top != 0 || right != 0) return null
            if (bottom <= 0 || bottom >= displayBounds.height()) return null
            return Rect(
                displayBounds.left,
                displayBounds.bottom - bottom,
                displayBounds.right,
                displayBounds.bottom,
            )
        }
    }
}
