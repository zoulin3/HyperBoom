package com.hyperboom.capture.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.os.SystemClock
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.hyperboom.core.BoomLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

/** Bundled offline ML Kit Chinese OCR, the only image recognition engine. */
object MlKitTextOcr {
    private const val TAG = "MlKitOcr"
    private const val NOTIFICATION_ID = 0x4842
    data class OcrLine(val text: String, val bounds: Rect?, val confidence: Float = 0f)
    data class Health(val message: String = "尚未检测 · ML Kit 离线识别", val checking: Boolean = false)
    private val mutableHealth = MutableStateFlow(Health())
    val health = mutableHealth.asStateFlow()
    private val inferenceMutex = Mutex()
    @Volatile private var recognizer: TextRecognizer? = null
    @Volatile private var appContext: Context? = null
    private var notified = false
    private var successes = 0

    private fun client(): TextRecognizer = recognizer ?: synchronized(this) {
        recognizer ?: TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
            .also { recognizer = it }
    }

    fun healthLine(): String = health.value.message

    fun prepare(context: Context) {
        appContext = context.applicationContext
        try { client() } catch (e: Exception) { failure(e) }
    }

    /**
     * 真·预热：跑一次合成图的识别，把模型和 native 库都加载好。
     *
     * ## 为什么 [prepare] 不够
     * `TextRecognition.getClient(...)` 只构造一个 java 对象，
     * 真正的模型加载发生在**第一次 `process()`** 里（几百毫秒）。
     * 于是"装机后第一次长按"永远比后面慢一截，而这一次恰好是用户感知最明显的。
     *
     * 这里用一张 640×160 的合成图跑一遍完整推理，把这些一次性开销挪到
     * 服务启动的后台线程上。图是画出来的，**不碰任何屏幕内容**，
     * 不存在隐私问题，也不经过截图链路。
     *
     * 幂等：成功后置位，重复调用直接返回；失败只记日志，不影响后续真实识别
     * （失败可能只是热身后台线程被限流，真识别时会重新初始化）。
     */
    @Volatile private var warmed = false

    fun warmUp(context: Context) {
        if (warmed) return
        prepare(context)
        try {
            val started = SystemClock.elapsedRealtime()
            val w = 640
            val h = 160
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 40f
                typeface = Typeface.DEFAULT
            }
            canvas.drawText("HyperBoom 预热", 24f, 96f, paint)
            /*
             * 同步等待，但绝不进入 inferenceMutex ——
             * 预热和真实识别是同一个 recognizer，ML Kit 自己会串行化；
             * 抢锁只会在服务刚启动时把第一帧真实请求顶到后面。
             */
            val result = client().process(InputImage.fromBitmap(bitmap, 0))
            val elapsed = SystemClock.elapsedRealtime() - started
            val lines = result.result?.textBlocks?.size ?: 0
            bitmap.recycle()
            warmed = true
            BoomLog.i(TAG, "warmUp done in ${elapsed}ms blocks=$lines")
        } catch (e: Exception) {
            BoomLog.w(TAG, "warmUp failed (${e.javaClass.simpleName})", e)
        }
    }

    private fun failure(error: Throwable) {
        // Do not put SDK error messages/recognized content into public notifications.
        mutableHealth.value = Health("识别引擎异常（${error.javaClass.simpleName}），可点击重新检测")
        BoomLog.w(TAG, "recognition failed (${error.javaClass.simpleName})", error)
        val context = appContext ?: return
        if (notified) return
        runCatching {
            val manager = context.getSystemService(android.app.NotificationManager::class.java)
                ?: return@runCatching
            val channel = "hyperboom_ocr_health"
            manager.createNotificationChannel(android.app.NotificationChannel(channel,
                "OCR 状态", android.app.NotificationManager.IMPORTANCE_DEFAULT))
            val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            val builder = android.app.Notification.Builder(context, channel)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle("HyperBoom：离线文字识别暂不可用")
                .setContentText("打开应用，在状态页点击 OCR 引擎重新检测。")
                .setAutoCancel(true)
            if (intent != null) builder.setContentIntent(android.app.PendingIntent.getActivity(
                context, NOTIFICATION_ID, intent, android.app.PendingIntent.FLAG_IMMUTABLE or
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT))
            manager.notify(NOTIFICATION_ID, builder.build())
            notified = true
        }
    }

    suspend fun recognize(bitmap: Bitmap): List<OcrLine> = withContext(Dispatchers.Default) {
        inferenceMutex.withLock {
            currentCoroutineContext().ensureActive()
            if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return@withLock emptyList()
            val started = SystemClock.elapsedRealtime()
            try {
                // ML Kit Tasks cannot be cancelled. Await completion before the caller can
                // recycle its bitmap, even if its gesture coroutine is cancelled meanwhile.
                val text: Text = withContext(NonCancellable) {
                    suspendCoroutine { continuation ->
                        client().process(InputImage.fromBitmap(bitmap, 0))
                            .addOnSuccessListener { continuation.resume(it) }
                            .addOnFailureListener { continuation.resumeWithException(it) }
                            .addOnCanceledListener { continuation.resumeWithException(CancellationException("OCR task cancelled")) }
                    }
                }
                currentCoroutineContext().ensureActive()
                val lines = text.textBlocks.flatMap { it.lines }.mapNotNull { line ->
                    val content = line.text.trim()
                    if (content.isEmpty()) null else OcrLine(content, line.boundingBox?.let(::Rect))
                }
                successes++
                mutableHealth.value = Health("正常 · 已完成 $successes 次离线识别")
                if (notified) runCatching {
                    appContext?.getSystemService(android.app.NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
                }
                notified = false
                BoomLog.i(TAG, "engine=mlkit_v2_chinese lines=${lines.size} ms=${SystemClock.elapsedRealtime()-started} size=${bitmap.width}x${bitmap.height}")
                lines
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { failure(e); emptyList() }
        }
    }

    /** Explicit one-shot self-test, using generated text; never captures the screen. */
    suspend fun selfTest(context: Context) = withContext(Dispatchers.Default) {
        if (health.value.checking) return@withContext
        mutableHealth.value = Health("正在检测离线模型…", true)
        prepare(context)
        val bitmap = Bitmap.createBitmap(640, 160, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            canvas.drawText("HyperBoom 12345", 24f, 100f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK; textSize = 56f
            })
            val lines = recognize(bitmap)
            if (lines.none { it.text.replace(" ", "").contains("12345") }) {
                mutableHealth.value = Health("自检未识别出示例文字，可重试或查看诊断日志")
            } else mutableHealth.value = Health("自检通过 · 离线模型可用")
        } finally {
            bitmap.recycle()
            if (health.value.checking) mutableHealth.value = Health("检测已结束，可重新检测")
        }
    }
}
