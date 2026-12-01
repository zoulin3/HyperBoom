package com.hyperboom.capture.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import com.hyperboom.capture.CaptureBounds
import com.hyperboom.capture.CaptureResult
import com.hyperboom.capture.PortalRoutingPolicy
import com.hyperboom.capture.root.RootNodeClient
import com.hyperboom.core.BoomLog
import com.hyperboom.core.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Offline PP-OCRv6 small only. A successful ROOT_NODES result is not required for OCR:
 * image metadata and an empty LOCAL hit route here with a server-validated picture/region.
 * A safety denial never turns into a ratio crop. No OCR runs during ordinary DOWN prefetch.
 */
object OcrCapture {
    private const val TAG = "OcrCapture"
    private val captureMutex = Mutex()

    suspend fun capture(
        context: Context,
        x: Float,
        y: Float,
        packageName: String?,
        passwordRects: List<Rect> = emptyList(),
        ocrRegion: Rect? = null,
        imageContent: Boolean = false,
        /** Reuse this gesture's clean pre-overlay pixels when available; never old images. */
        cleanPixels: (suspend (Rect) -> Bitmap?)? = null,
        requireCleanPixels: Boolean = false,
        /** A missing clean backdrop may take ONE crop with our feedback temporarily hidden. */
        freshPixels: (suspend (Rect) -> RootNodeClient.Screenshot?)? = null,
        /**
         * 同一遍 root 扫描里已经读到的节点原文及其锚点。
         *
         * 非空表示"这段文字本来就在节点树里，只是没落进本地命中半径"。
         * 识别成功之后用它替换像素结果：节点原文有真实标点与断行，
         * 比 OCR 重建出来的文本更接近屏幕上看到的东西。
         * 空串 = 没有节点候选，一切照旧。
         */
        preferNodeText: String = "",
        preferNodeAnchor: Int = -1,
    ): CaptureResult? = withContext(Dispatchers.IO) {
        val requestedAt = android.os.SystemClock.elapsedRealtime()
        captureMutex.withLock { coroutineScope {
            coroutineContext.ensureActive()
            val lockedAt = android.os.SystemClock.elapsedRealtime()
            /*
             * ==================== 前台应用：先用新鲜缓存，避免每次多跑一次 dumpsys ====================
             *
             * 旧实现无条件 force 刷新，每次 OCR 都要多一次 `dumpsys activity activities`
             * （实测 100~300ms），而且它**串行挡在截图之前**，是「OCR 触发慢」的
             * 主要剩余来源之一。
             *
             * 同一手势里前面的 root 取词刚刚读过前台应用，结果就在缓存里；
             * 2 秒内直接采信即可。缓存不新鲜/为空时才真的去强制查询。
             * 安全边界不变：下面仍然要求 `foreground == packageName`，
             * 而且取词结果回传时还有一次强制校验兜底。
             */
            val cachedForeground = com.hyperboom.core.ForegroundApp.currentIfFresh(2000L)
            val foregroundRead = async(Dispatchers.IO) {
                cachedForeground ?: com.hyperboom.core.ForegroundApp.current(force = true)
            }
            val exclusion = com.hyperboom.core.SystemUiWindowGuard.exclusionReason()
            if (exclusion != null) {
                BoomLog.i(TAG, "refused: $exclusion")
                return@coroutineScope null
            }
            if (runCatching { Prefs(context).ocrFallbackEnabled }.getOrDefault(true) == false) {
                BoomLog.i(TAG, "ocr disabled by setting")
                return@coroutineScope null
            }
            if (packageName.isNullOrBlank() || !com.hyperboom.core.AppBlacklist.shouldHandle(context, packageName)) {
                BoomLog.i(TAG, "refused: no source or excluded app")
                return@coroutineScope null
            }
            if (!PortalRoutingPolicy.permitsOcr(packageName, imageContent)) {
                BoomLog.i(TAG, "refused: source policy requires a confirmed picture")
                return@coroutineScope null
            }
            val foreground = foregroundRead.await()
            if (foreground != packageName) {
                BoomLog.i(TAG, "refused: foreground changed (actual=$foreground expected=$packageName)")
                return@coroutineScope null
            }
            if (ocrRegion == null || ocrRegion.isEmpty ||
                !CaptureBounds(ocrRegion.left, ocrRegion.top, ocrRegion.right, ocrRegion.bottom).contains(x, y)
            ) {
                BoomLog.i(TAG, "refused: no validated server region")
                return@coroutineScope null
            }
            val density = context.resources.displayMetrics.density
            val margin = kotlin.math.round(density).toInt().coerceAtLeast(1)
            for (password in passwordRects) {
                val guarded = Rect(password).apply { inset(-margin, -margin) }
                if (guarded.contains(x.toInt(), y.toInt())) {
                    BoomLog.i(TAG, "refused: point inside password field")
                    return@coroutineScope null
                }
                if (Rect.intersects(ocrRegion, guarded)) {
                    BoomLog.i(TAG, "refused: crop region overlaps password field")
                    return@coroutineScope null
                }
            }
            val started = android.os.SystemClock.elapsedRealtime()
            BoomLog.i(TAG, "using server region ${ocrRegion.width()}x${ocrRegion.height()} at ${ocrRegion.left},${ocrRegion.top} image=$imageContent")
            /*
             * ML Kit 的 client 提前建好，与截图像素并发。
             *
             * 模型本身在第一次真正识别时才加载，这里只去掉建 client 的开销；
             * 与 PP-OCR 时代不同，此时不再有「模型校验/复制」这类长时间 IO。
             */
            val engineReady = async(Dispatchers.Default) { MlKitTextOcr.prepare(context) }
            /*
             * 截图与"手势干净像素"查询**并发**开始。
             *
             * 以前是「先查干净像素（可能落空）→ 再截图（~40ms）」，两段串行
             * 加在每一次 OCR 的总耗时里。现在截图提前到同一时刻发起，
             * 走独立线程池（见 RootScreenshotter.captureAsync），互不排队。
             *
             * 顺序上的安全性没有变化：截图结果仍然要经过下面的
             * `OcrPixelSourcePolicy`、几何一致性和密码框相交检查才会被使用。
             */
            val earlyShot = if (freshPixels != null) null else async {
                runCatching { RootScreenshotter.captureAsync(Rect(ocrRegion)) }.getOrNull()
            }
            val clean = cleanPixels?.invoke(Rect(ocrRegion))
            if (!com.hyperboom.capture.OcrPixelSourcePolicy.permits(requireCleanPixels,clean != null)) {
                engineReady.cancel()
                earlyShot?.cancel()
                BoomLog.i(TAG,"refused: native menu present but this gesture has no owned pre-menu pixels")
                return@coroutineScope null
            }
            // From here the bitmap must enter try/finally before any cancellation check.
            val shot = if (clean != null) {
                BoomLog.i(TAG, "pixels=gesture_clean_backdrop")
                RootNodeClient.Screenshot(clean, Rect(ocrRegion))
            } else if (freshPixels != null) freshPixels(Rect(ocrRegion)) else earlyShot?.await()
            // 干净像素命中时提前发起的那张截图用不上，必须回收，否则泄漏一整屏位图。
            if (clean != null) earlyShot?.let { pending ->
                if (pending.isCompleted && !pending.isCancelled) {
                    runCatching { pending.getCompleted() }.getOrNull()?.bitmap?.let { if (!it.isRecycled) it.recycle() }
                } else {
                    pending.cancel()
                }
            }
            if (shot == null) {
                engineReady.cancel()
                BoomLog.w(TAG, "screenshot failed")
                return@coroutineScope null
            }
            val bitmap = shot.bitmap
            try {
                coroutineContext.ensureActive()
                val cropRect = shot.bounds
                if (cropRect != ocrRegion || bitmap.width != cropRect.width() || bitmap.height != cropRect.height()) {
                    BoomLog.i(TAG, "refused: screenshot geometry changed")
                    return@coroutineScope null
                }
                for (password in passwordRects) {
                    val rect = Rect(password).apply { inset(-margin, -margin) }
                    if (Rect.intersects(cropRect, rect)) return@coroutineScope null
                }
                val pixelsAt = android.os.SystemClock.elapsedRealtime()
                engineReady.await()
                val readyAt = android.os.SystemClock.elapsedRealtime()
                 val allLines = recognizeLines(context, bitmap,
                    OcrCandidatePolicy.Focus(x - cropRect.left, y - cropRect.top, density, imageContent))
                val recognizedAt = android.os.SystemClock.elapsedRealtime()
                BoomLog.i(
                    TAG,
                    "perf queue=${lockedAt - requestedAt}ms safety=${started - lockedAt}ms " +
                        "pixels=${pixelsAt - started}ms modelWait=${readyAt - pixelsAt}ms " +
                        "inference=${recognizedAt - readyAt}ms total=${recognizedAt - requestedAt}ms " +
                        "fg=${if (cachedForeground != null) "cached" else "dumpsys"}",
                )
                val selection = OcrTextSelector.select(
                    allLines.map { it.policyLine() },
                    x - cropRect.left, y - cropRect.top, density, imageContent,
                ) ?: run {
                    BoomLog.i(TAG, "no local text recognized")
                    return@coroutineScope null
                }
                val ocrLines = selection.lines.map { line ->
                    MlKitTextOcr.OcrLine(line.text, line.bounds?.let { Rect(it.left, it.top, it.right, it.bottom) }, line.confidence)
                }
                val cleaned = selection.text
                val elapsed = android.os.SystemClock.elapsedRealtime() - started
                BoomLog.i(TAG, "ocr hit pkg=$packageName len=${cleaned.length} selected=${ocrLines.size}/${allLines.size} ${elapsed}ms")
                /*
                 * 节点原文优先。
                 *
                 * OCR 已经证明"这块区域里确实有文字"，而且节点树里也有这段文字的
                 * 原文 —— 那么原文字比像素重建的版本更有价值：标点齐全、不断行、
                 * 生僻字不会认错。只在节点原文长度不小于 OCR 结果时才替换，
                 * 避免用一段残缺的候选把好的识别结果覆盖掉。
                 */
                val useNodeText = preferNodeText.isNotBlank() && preferNodeText.length >= cleaned.length
                if (useNodeText) {
                    BoomLog.i(TAG, "fill from node text len=${preferNodeText.length} ocr=${cleaned.length}")
                }
                CaptureResult(
                    text = if (useNodeText) preferNodeText else cleaned,
                    anchorOffset = if (useNodeText) preferNodeAnchor.coerceIn(0, (preferNodeText.length - 1).coerceAtLeast(0))
                        else anchorOffsetFor(cleaned, ocrLines, x, y, cropRect),
                    source = CaptureResult.Source.OCR,
                    packageName = packageName,
                    x = x,
                    y = y,
                    elapsedMs = elapsed,
                    anchorRect = selection.lines.getOrNull(selection.anchorLine)?.bounds?.let { b ->
                        Rect(b.left + cropRect.left, b.top + cropRect.top, b.right + cropRect.left, b.bottom + cropRect.top)
                    },
                )
            } finally {
                engineReady.cancel()
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        } }
    }

    /**
     * ML Kit 是唯一的图像识别引擎。识别不出来就返回空，不做任何标签替换。
     *
     * [focus] 仍然是必需的入参：它不再用于「少识别几个候选框来省时间」
     * （ML Kit 一次就给出整图所有行），但下游选择文字与锚点仍然依赖触点位置。
     */
    @Suppress("UNUSED_PARAMETER")
    private suspend fun recognizeLines(
        context: Context,
        bitmap: Bitmap,
        focus: OcrCandidatePolicy.Focus,
    ): List<MlKitTextOcr.OcrLine> {
        val lines = MlKitTextOcr.recognize(bitmap)
        if (lines.isNotEmpty()) BoomLog.i(TAG, "engine=mlkit_v2_chinese lines=${lines.size}")
        return lines
    }

    private fun MlKitTextOcr.OcrLine.policyLine() = OcrTextSelector.Line(
        text, bounds?.let { CaptureBounds(it.left, it.top, it.right, it.bottom) }, confidence,
    )

    /** Use BOTH axes, the actual crop origin and the already-cleaned displayed lines. */
    private fun anchorOffsetFor(text: String, lines: List<MlKitTextOcr.OcrLine>, x: Float, y: Float, cropRect: Rect): Int {
        if (lines.isEmpty() || lines.none { it.bounds?.isEmpty == false }) return text.length / 2
        return OcrTextSelector.anchorOffset(lines.map { it.policyLine() }, x - cropRect.left, y - cropRect.top)
            .coerceIn(0, (text.length - 1).coerceAtLeast(0))
    }
}
