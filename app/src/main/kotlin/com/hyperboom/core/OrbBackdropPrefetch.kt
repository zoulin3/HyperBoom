package com.hyperboom.core

import android.graphics.Bitmap
import android.os.SystemClock
import com.hyperboom.capture.ocr.RootScreenshotter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope

/**
 * One-shot DOWN prefetch of the real full-screen image, before our secure overlay appears.
 * A late capture is awaited by the controller; a cold start with no DOWN capture gets one
 * fresh shot while the animation/window is gated. No decorative-wave replacement or polling.
 * Cancellation discards the in-flight gesture's result. Completed images are consumed once.
 */
object OrbBackdropPrefetch {

    private const val TAG = "OrbBackdrop"

    /**
     * 坐标容差。
     *
     * 位图是**整屏**，球的任何位置都在图里，所以位置本身并不重要。
     * 这里保留一个宽松的上限（400px）只为了挡住"上一次手势遗留的图"，
     * 真正的时效判断靠 [MAX_AGE_MS] 和 generation。
     */
    private const val COORD_TOLERANCE = 400f

    /** 超过这么久就认为作废（用户按了很久才长按成立，但屏幕可能已经变了）。 */
    private const val MAX_AGE_MS = 4000L

    private class Slot(
        val x: Float,
        val y: Float,
        val at: Long,
        val bitmap: Bitmap,
    )

    @Volatile
    private var slot: Slot? = null
    // Weak keys do not keep a second full-screen bitmap alive after the renderer recycles it.
    private val cleanOrigins=java.util.WeakHashMap<Bitmap,com.hyperboom.capture.PressContentWindow>()
    @Synchronized internal fun cleanOrigin(bitmap: Bitmap): com.hyperboom.capture.PressContentWindow? = cleanOrigins[bitmap]
    @Synchronized private fun certify(bitmap: Bitmap,origin: com.hyperboom.capture.PressContentWindow) { cleanOrigins[bitmap]=origin }

    /** 同一手势里只截一次，避免 onPressDown 被连调时重复截图。 */
    @Volatile
    private var inFlight = false

    @Volatile private var prefetchJob: kotlinx.coroutines.Job? = null

    /** Await the existing one-shot capture, not a polling loop or a second screenshot. */
    suspend fun awaitPending() { prefetchJob?.join() }

    /**
     * 手势代号。每次按下 +1，抬手/取消 +1。
     *
     * 长按最短可以配到 400ms（见 `SystemLongPress.RANGE`），
     * 而截图要 190~382ms —— 所以按下就得开始，不能等。
     * 但绝大多数点击都只有几十毫秒：如果按下立刻截，每一次点击
     * 都要跑一次 root 截图，那是明显的浪费。
     *
     * 折中：按下后延迟 [START_DELAY_MS] 再真正开始截。
     * 期间若抬手了（代号变了），后台任务直接放弃 —— 快速点击零开销，
     * 真正的长按仍然来得及。
     */
    @Volatile
    private var generation = 0

    /**
     * 按下后延迟多久开始截。
     *
     * 现在是 **0**：实测 `screencap` 要 370~1543ms，而长按默认只有 700ms ——
     * 再加 120ms 延迟就更来不及。
     *
     * 靠"快速点击也截一次"换来的浪费是可以接受的：
     * 一次截图约 90~400ms，走的是既有的 root helper，
     * 而用户按下的那一瞬间本来就没有别的事在做。
     */
    private const val START_DELAY_MS = 0L

    /**
     * 按下瞬间调用（IO 线程执行）。
     *
     * 不阻塞主线程；失败只是"没有液态折射"，不影响光晕。
     */
    internal fun prefetch(scope: CoroutineScope, context: android.content.Context, x: Float, y: Float,
        origin: com.hyperboom.capture.PressContentWindow? = null) {
        if (inFlight) return
        inFlight = true
        val myGen = ++generation
        val job = scope.launch(Dispatchers.IO, start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                /* 先等一下：普通点击在这段时间里就已经抬起了，直接放弃 */
                kotlinx.coroutines.delay(START_DELAY_MS)
                if (generation != myGen) {
                    BoomLog.d(TAG, "skip: gesture ended before capture")
                    return@launch
                }

                val started = SystemClock.elapsedRealtime()
                /*
                 * 优先走 root helper 的 `UiAutomation.takeScreenshot()`：
                 * 实测 87~400ms，比 `screencap -p`（370~1543ms）快一倍以上。
                 * 少一次 PNG 编码 + 落盘读盘，正是"来不及"的关键。
                 * helper 不可用时才回退 screencap。
                 */
                val bmp = com.hyperboom.capture.root.RootNodeClient.screenshot(context, null)
                    ?: runCatching { RootScreenshotter.capture() }.getOrNull()
                if (bmp == null) {
                    BoomLog.d(TAG, "prefetch failed (no screenshot)")
                    return@launch
                }
                val cost = SystemClock.elapsedRealtime() - started
                val preMenu = generation==myGen && com.hyperboom.core.SystemUiWindowGuard.certifyPreMenuPixels(origin,x,y)
                if (preMenu && origin!=null) certify(bmp,origin)

                synchronized(this@OrbBackdropPrefetch) {
                    if (generation != myGen) {
                        recycleQuietly(bmp)
                        BoomLog.d(TAG, "discard: capture belongs to a cancelled gesture")
                        return@launch
                    }
                    val old = slot?.bitmap
                    slot = Slot(x, y, SystemClock.elapsedRealtime(), bmp)
                    if (old !== bmp) recycleQuietly(old)
                }
                BoomLog.i(TAG, "prefetched ${bmp.width}x${bmp.height} in ${cost}ms")
            } finally {
                inFlight = false
            }
        }
        prefetchJob = job
        job.start()
    }

    /**
     * Cold-start fallback: called on IO while the presentation gate keeps our window hidden.
     * The animation is not mounted yet, so neither the sphere nor the press wave is spent
     * offscreen. Never hide a playing sphere just to obtain a texture.
     */
    internal fun captureNow(context: android.content.Context, x: Float, y: Float,
        origin: com.hyperboom.capture.PressContentWindow? = null): Bitmap? {
        val bmp = com.hyperboom.capture.root.RootNodeClient.screenshot(context, null)
            ?: runCatching { RootScreenshotter.capture() }.getOrNull()
            ?: return null
        if (com.hyperboom.core.SystemUiWindowGuard.certifyPreMenuPixels(origin,x,y) && origin!=null) certify(bmp,origin)
        BoomLog.i(TAG, "captureNow ${bmp.width}x${bmp.height}")
        return bmp
    }

    /**
     * 长按成立时取用。
     *
     * 取走后槽位清空 —— 一张图只服务一次长按，
     * 免得下一次按在别处还拿到这张。
     */
    @Synchronized
    fun take(x: Float, y: Float): Bitmap? {
        val s = slot ?: return null
        slot = null

        val age = SystemClock.elapsedRealtime() - s.at
        if (age > MAX_AGE_MS) {
            BoomLog.d(TAG, "discard: too old (${age}ms)")
            recycleQuietly(s.bitmap)
            return null
        }
        val dx = kotlin.math.abs(s.x - x)
        val dy = kotlin.math.abs(s.y - y)
        if (dx > COORD_TOLERANCE || dy > COORD_TOLERANCE) {
            BoomLog.d(TAG, "discard: moved too far (${dx.toInt()},${dy.toInt()})")
            recycleQuietly(s.bitmap)
            return null
        }
        BoomLog.d(TAG, "hit, age=${age}ms")
        return s.bitmap
    }

    /**
     * 手指抬起 / 手势取消：让还在跑的预取任务自行放弃。
     *
     * 注意**不清空已经截到的图** —— 长按成立后抬手是正常流程
     * （拖完松手还要取词），这时图正要用，清掉就白截了。
     */
    fun cancelPending() {
        generation++
    }

    /** 手势取消 / 服务停止时清掉，别把 14MB 一直挂着。 */
    @Synchronized
    fun clear() {
        generation++
        val s = slot ?: return
        slot = null
        recycleQuietly(s.bitmap)
    }

    private fun recycleQuietly(bmp: Bitmap?) {
        if (bmp != null && !bmp.isRecycled) runCatching { bmp.recycle() }
    }
}
