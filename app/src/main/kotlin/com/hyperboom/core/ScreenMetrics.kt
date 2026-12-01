package com.hyperboom.core

import android.content.Context
import android.graphics.Rect

/**
 * 物理屏幕尺寸（**未旋转**）。
 *
 * ## 为什么不能直接用 resources.displayMetrics
 *
 * 它返回的是**本应用窗口**的可用区域，不是物理屏幕。一旦目标应用
 * 跑在小窗 / 分屏里，或者系统把我们的 window metrics 报成别的值，
 * 这个数就完全变了。
 *
 * 这个坑踩过两次，代价都很大：
 *
 * 1. **触摸坐标全错**：evdev 上报的是硬件固定方向坐标
 *    （x 恒为 0..127999，对应物理宽 1280）。拿错尺寸后 scale 变成
 *    `2772/127999`，x 被放大 2.16 倍，日志里出现 `Touch: down @ 2743,800`
 *    （屏幕只有 1280 宽）。
 *
 * 2. **WMS 裁剪区域永远算不出来**：服务端用这个尺寸做
 *    `usable.intersect(0,0,w,h)`，值错就交集错，
 *    `regionAt()` 一直返回 null，最后只能回退固定比例瞎裁 ——
 *    表现就是"识别到一大堆无关内容"。
 *
 * ## 正确来源
 *
 * `Display.getMode().physicalWidth/physicalHeight` —— 公开 API，
 * 返回**物理分辨率**，不含任何旋转。这正是 evdev 与 WMS
 * 两套坐标系共同对应的范围。
 */
object ScreenMetrics {

    @Volatile
    private var cached: Pair<Int, Int>? = null

    /** 物理屏幕尺寸 (width, height)。 */
    fun physicalSize(context: Context): Pair<Int, Int> {
        cached?.let { return it }
        val size = resolve(context)
        cached = size
        return size
    }

    /** Current display-coordinate dimensions for WMS/screenshot cropping. PhysicalSize
     * remains unrotated for evdev; using it for a landscape crop clips half of the image. */
    fun currentScreenSize(context: Context): Pair<Int,Int> {
        return runCatching {
            val display=context.getSystemService(android.hardware.display.DisplayManager::class.java)
                ?.getDisplay(android.view.Display.DEFAULT_DISPLAY) ?: return@runCatching null
            val metrics=android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            display.getRealMetrics(metrics)
            (metrics.widthPixels to metrics.heightPixels).takeIf { it.first>0 && it.second>0 }
        }.getOrNull() ?: physicalSize(context)
    }

    /** 强制重新读取（屏幕分辨率变化时用）。 */
    fun invalidate() {
        cached = null
    }

    private fun resolve(context: Context): Pair<Int, Int> {
        // 1) Display.getMode() —— 物理分辨率，不随旋转变化
        runCatching {
            val dm = context.getSystemService(android.hardware.display.DisplayManager::class.java)
            val display = dm?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
            val mode = display?.mode
            if (mode != null && mode.physicalWidth > 0 && mode.physicalHeight > 0) {
                return mode.physicalWidth to mode.physicalHeight
            }
        }

        // 2) getRealMetrics：可能跟着旋转，用 min/max 归一成竖屏基准
        runCatching {
            val wm = context.getSystemService(android.view.WindowManager::class.java)
            val display = wm?.defaultDisplay
            if (display != null) {
                val metrics = android.util.DisplayMetrics()
                @Suppress("DEPRECATION")
                display.getRealMetrics(metrics)
                val w = metrics.widthPixels
                val h = metrics.heightPixels
                if (w > 0 && h > 0) {
                    // 本机物理屏是竖屏，宽永远小于高；拿到宽>高说明跟着旋转了
                    return if (w < h) w to h else h to w
                }
            }
        }

        // 3) 最后手段
        val m = context.resources.displayMetrics
        BoomLog.w("Screen", "physical size unavailable, fallback ${m.widthPixels}x${m.heightPixels}")
        return m.widthPixels to m.heightPixels
    }

    /**
     * 物理屏幕尺寸（**无 Context 版本**，给 root 侧守护进程用）。
     *
     * ## 为什么不能复用带 Context 的那个
     *
     * root 侧跑在 `app_process` 里，没有应用 Context，
     * `getSystemService(DisplayManager)` 也拿不到 —— 那是应用框架的能力。
     * 这里直接读 `wm size` 的输出，是 root 唯一稳定拿到的途径。
     *
     * 失败时退回常见的 1080×2400，不抛异常：
     * 尺寸不对只会让长按位置偏，不应该让守护进程直接死掉。
     */
    fun physicalSizeFromRoot(): Pair<Int, Int> {
        runCatching {
            val pb = ProcessBuilder("wm", "size").redirectErrorStream(true).start()
            val out = pb.inputStream.bufferedReader().readText()
            pb.waitFor()
            /*
             * 输出形如：
             *   Physical size: 1280x2772
             *   Override size: 1080x2340     ← 改过分辨率时才有
             * 取 Physical 那一行，没有就取任意一行能解析的。
             */
            val line = out.lineSequence().firstOrNull { it.contains("Physical size") }
                ?: out.lineSequence().firstOrNull { it.contains("x") }
                ?: return@runCatching null
            val m = Regex("(\\d+)x(\\d+)").find(line) ?: return@runCatching null
            val w = m.groupValues[1].toInt()
            val h = m.groupValues[2].toInt()
            if (w > 0 && h > 0) (w to h) else null
        }.getOrNull()?.let { return it }

        BoomLog.w("Screen", "physicalSizeFromRoot unavailable, fallback 1080x2400")
        return 1080 to 2400
    }

    /**
     * 当前屏幕旋转（**无 Context 版本**，给 root 侧守护进程用）。
     *
     * ## 必须读 mViewports 里的 orientation，不能读 rotation=
     *
     * 旧实现用 `Regex("rotation=(\\d)")` 取第一个匹配。实测在有刘海的手上
     * `dumpsys display` 里那个 `rotation=0` 出自 **DisplayDeviceInfo 的设备描述**
     * （圆角、DisplayShape、cutoutPathParserInfo 都带这个字段），它是
     * **面板的固有朝向**，不随用户转屏改变。
     *
     * 结果：无论横屏竖屏，这里都返回 0 —— daemon 永远按竖屏映射。
     * 横屏时系统逻辑画面是 2772×1280，而映射按 1280×2772 的竖屏换轴，
     * 于是触点被送到 y=1385 这类**超出横屏高度 1280**的位置：
     * 球直接被画到屏幕外，用户看到的就是"横屏根本看不到球"。
     *
     * `DisplayViewport.orientation` 才是当前显示方向，取值 0/1/2/3 与
     * `Display.getRotation()` 一致。
     *
     * 读不到一律返回 0（竖屏）—— 宁可偏，也不要因为一次解析失败让守护退出。
     */
    fun currentRotationFromRoot(): Int {
        return runCatching {
            val pb = ProcessBuilder("dumpsys", "display").redirectErrorStream(true).start()
            val out = pb.inputStream.bufferedReader().readText()
            pb.waitFor()

            /* mViewports 里 INTERNAL 那条才有意义；分割行后逐条找。 */
            val viewport = out.lineSequence()
                .firstOrNull { it.contains("mViewports=") && it.contains("type=INTERNAL") }
            if (viewport != null) {
                Regex("orientation=(\\d)").find(viewport)?.let {
                    return@runCatching it.groupValues[1].toInt()
                }
            }
            /* 兜底：整份输出里第一个 orientation=（前面没有 mViewports 时也能用）。 */
            Regex("orientation=(\\d)").find(out)?.let {
                return@runCatching it.groupValues[1].toInt()
            }
            /* 老格式兜底：符号名。绝不能再用 rotation=，那是面板固有朝向。 */
            when {
                out.contains("ROTATION_90") -> 1
                out.contains("ROTATION_180") -> 2
                out.contains("ROTATION_270") -> 3
                else -> 0
            }
        }.getOrDefault(0)
    }

    /**
     * 横屏时系统**逻辑画面**的尺寸（给 root 侧用，无 Context）。
     *
     * `wm size` 报的是物理面板尺寸（1280×2772），**不跟旋转**。
     * 横屏时真正可用的是 2772×1280 —— 取自 screenshot 尺寸或
     * DisplayViewport 的 deviceWidth/Height。
     *
     * 返回的是「当前画面」尺寸，调用方拿它做范围判断/裁剪才对得上。
     */
    fun currentFrameSizeFromRoot(): Pair<Int, Int> {
        return runCatching {
            val pb = ProcessBuilder("dumpsys", "display").redirectErrorStream(true).start()
            val out = pb.inputStream.bufferedReader().readText()
            pb.waitFor()
            val viewport = out.lineSequence()
                .firstOrNull { it.contains("mViewports=") && it.contains("type=INTERNAL") }
            if (viewport != null) {
                val w = Regex("deviceWidth=(\\d+)").find(viewport)?.groupValues?.get(1)?.toIntOrNull()
                val h = Regex("deviceHeight=(\\d+)").find(viewport)?.groupValues?.get(1)?.toIntOrNull()
                if (w != null && h != null && w > 0 && h > 0) return@runCatching w to h
            }
            null
        }.getOrNull() ?: run {
            val (w, h) = physicalSizeFromRoot()
            if (currentRotationFromRoot().let { it == 1 || it == 3 }) h to w else w to h
        }
    }

    /** 整屏矩形。 */
    fun physicalBounds(context: Context): Rect {
        val (w, h) = physicalSize(context)
        return Rect(0, 0, w, h)
    }
}
