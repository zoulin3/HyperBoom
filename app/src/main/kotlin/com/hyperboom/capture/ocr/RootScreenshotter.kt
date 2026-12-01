package com.hyperboom.capture.ocr

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.hyperboom.core.BoomLog
import com.hyperboom.core.RootShell

/**
 * root 截图。
 *
 * ## 为什么用 `screencap` 而不是 MediaProjection
 *
 * `MediaProjection` 要用户每次授权、要起一个常驻前台服务、还要处理
 * 虚拟屏与旋转，代价远大于收益 —— 我们只在取词失败时截一张、
 * 认完立刻回收。
 *
 * `screencap -p` 由 root 执行，拿到的就是当前合成结果，
 * 不受"应用不允许被截屏"以外的限制（`FLAG_SECURE` 窗口会黑屏，
 * 那种场景本来也不该取词）。
 *
 * ## 为什么读文件而不是读 stdout
 *
 * `screencap -p` 输出 PNG，二进制数据走 `su -c` 管道容易被
 * shell 的行缓冲与换行转换破坏（PNG 里天然含 0x0A/0x0D）。
 * 让它写文件再读，是唯一可靠的方式。
 */
object RootScreenshotter {

    private const val TAG = "Screenshot"

    /**
     * 截图专用线程池（单线程）。
     *
     * ## 为什么不能直接用 Dispatchers.IO
     *
     * 截图之前要先做一次安全判定，而那个判定在 `synchronized` 锁里
     * 可能要跑一次 `dumpsys window`（~70ms）。如果截图和判定在同一个
     * 线程池里，两者会互相排队 —— 实测就是"截图 30ms，等锁 300ms"。
     *
     * 单线程池 + 与判定并发的调用方式，把这点串行开销消掉；
     * 单独建池也避免截图把 IO 池里的其它活堵住。
     */
    private val shotExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "hb-screenshot").apply { isDaemon = true }
    }

    suspend fun captureAsync(region: android.graphics.Rect): com.hyperboom.capture.root.RootNodeClient.Screenshot? =
        kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
            shotExecutor.execute {
                val result = runCatching { captureRegionWithBounds(region) }.getOrNull()
                if (continuation.isActive) continuation.resumeWith(Result.success(result))
            }
        }

    /** 截图落盘的临时路径。放在应用私有目录，不用 `/sdcard`。 */
    private fun tempFile(): java.io.File? {
        val dir = com.hyperboom.core.BoomLog.appFilesDir ?: return null
        return java.io.File(dir, "capture-ocr.png")
    }

    /**
     * 截取整屏。
     *
     * @return 位图；失败返回 null（不抛异常，调用方按"没取到"处理）
     */
    fun capture(): Bitmap? {
        // Also guard the screencap fallback: a helper rejection must not bypass exclusion.
        val exclusion = com.hyperboom.core.SystemUiWindowGuard.exclusionReasonBlocking(forceFresh = true)
        if (exclusion != null) {
            BoomLog.i(TAG, "refused: $exclusion")
            return null
        }
        val file = tempFile() ?: run {
            BoomLog.w(TAG, "no files dir, cannot screencap")
            return null
        }
        val path = file.absolutePath
        val result = RootShell.exec(
            "/system/bin/screencap -p '$path' && chmod 644 '$path'",
            timeoutMs = 6000,
        )
        if (!result.ok) {
            BoomLog.w(TAG, "screencap failed exit=${result.exitCode} out=${result.output.take(160)}")
            return null
        }
        val bitmap = runCatching {
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 })
        }.getOrNull()
        runCatching { file.delete() }
        if (bitmap == null) {
            BoomLog.w(TAG, "decode failed for $path")
            return null
        }
        BoomLog.i(TAG, "screencap ${bitmap.width}x${bitmap.height}")
        return bitmap
    }

    /**
     * 按**指定矩形**截取一块。
     *
     * 这是 OCR 兜底的主入口：矩形由 root 服务端算好
     * （见 `RootNodeMain.safeOcrRegion`），已经过窗口约束、
     * 密码框否决、浮层污染否决。主进程照抄即可，
     * 不要自己按比例估算。
     */
    fun captureRegion(region: android.graphics.Rect): Bitmap? = captureRegionWithBounds(region)?.bitmap

    fun captureRegionWithBounds(region: android.graphics.Rect): com.hyperboom.capture.root.RootNodeClient.Screenshot? {
        val exclusion = com.hyperboom.core.SystemUiWindowGuard.exclusionReasonBlocking()
        if (exclusion != null) {
            BoomLog.i(TAG, "refused region: $exclusion")
            return null
        }
        if (region.isEmpty) {
            BoomLog.w(TAG, "captureRegion: empty rect")
            return null
        }
        /*
         * 优先走 root helper 的 UiAutomation.takeScreenshot()。
         *
         * 比下面的 su screencap 快一倍以上（190~382ms vs 797~1066ms）：
         * 少一次 su 启动、少一次 PNG 编码、少一次落盘读盘。
         * helper 不可用时（会话没起来）才回退到 screencap。
         */
        val viaHelper = com.hyperboom.capture.root.RootNodeClient.screenshotWithBounds(
            com.hyperboom.HyperBoomApp.appContext ?: return null,
            region,
        )
        if (viaHelper != null) {
            BoomLog.i(TAG, "helper screenshot ${viaHelper.bitmap.width}x${viaHelper.bitmap.height} at ${viaHelper.bounds.left},${viaHelper.bounds.top}")
            return viaHelper
        }
        BoomLog.d(TAG, "helper screenshot unavailable, fallback to screencap")
        val full = capture() ?: return null
        return runCatching {
            val w = full.width
            val h = full.height
            if (!Rect(0, 0, w, h).contains(region)) {
                full.recycle()
                return@runCatching null
            }
            val cropped = Bitmap.createBitmap(full, region.left, region.top, region.width(), region.height())
            if (cropped !== full) full.recycle()
            BoomLog.i(TAG, "region crop ${region.width()}x${region.height()} at ${region.left},${region.top}")
            com.hyperboom.capture.root.RootNodeClient.Screenshot(cropped, Rect(region))
        }.getOrElse {
            BoomLog.w(TAG, "region crop failed: ${it.javaClass.simpleName}", it)
            full.recycle()
            null
        }
    }

    /**
     * 截取整屏并裁出触点附近的一块。
     *
     * ## 为什么必须裁
     *
     * 整屏 OCR 在聊天列表、朋友圈这类密集页面上会返回几百行，
     * 我们要的只是"用户按住的那一段"。裁一块再认：
     * - 快（像素少一个量级）；
     * - 准（不会被邻近气泡的文字带偏）。
     *
     * @param maxWidthRatio 裁剪宽度占屏宽比例
     * @param maxHeightRatio 裁剪高度占屏高比例
     */
    fun captureAround(
        x: Float,
        y: Float,
        maxWidthRatio: Float = 0.78f,
        maxHeightRatio: Float = 0.34f,
    ): Bitmap? {
        val full = capture() ?: return null
        return runCatching {
            val w = full.width
            val h = full.height
            val cropW = (w * maxWidthRatio).toInt().coerceIn(1, w)
            val cropH = (h * maxHeightRatio).toInt().coerceIn(1, h)
            val left = (x - cropW / 2f).toInt().coerceIn(0, (w - cropW).coerceAtLeast(0))
            val top = (y - cropH / 2f).toInt().coerceIn(0, (h - cropH).coerceAtLeast(0))
            val rect = Rect(left, top, left + cropW, top + cropH)
            val cropped = Bitmap.createBitmap(full, rect.left, rect.top, rect.width(), rect.height())
            if (cropped !== full) full.recycle()
            BoomLog.i(TAG, "cropped ${rect.width()}x${rect.height()} at ${rect.left},${rect.top}")
            cropped
        }.getOrElse {
            BoomLog.w(TAG, "crop failed: ${it.javaClass.simpleName}", it)
            full.recycle()
            null
        }
    }
}
