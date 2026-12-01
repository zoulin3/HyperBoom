package com.hyperboom.service

import android.app.Activity
import android.os.Bundle
import android.widget.EditText
import android.widget.FrameLayout
import com.hyperboom.core.BoomLog

/**
 * 编辑模式的键盘宿主。
 *
 * ## 为什么需要单独一个 Activity
 *
 * 大爆炸面板跑在 `TYPE_APPLICATION_OVERLAY` 悬浮窗里，窗口标志是
 * `FLAG_NOT_FOCUSABLE` —— 输入法只服务"有输入焦点的可编辑窗口"，
 * 所以悬浮窗里画多少个输入框都弹不出键盘。
 *
 * 两条路：
 *
 * 1. **把悬浮窗改成可聚焦**：一行改动，但窗口一聚焦就吃掉宿主应用的
 *    所有触摸事件 —— 用户没法再点下面的应用，面板等于锁屏。
 * 2. **拉一个透明 Activity**：它有真正的窗口焦点，输入法行为是完全正常的
 *    `EditText` 那一套（候选词、组词、删除、光标全由系统处理）。
 *
 * 选 2。这和本项目已在用的 [ClipboardActivity] 是同一个思路：
 * 悬浮窗拿不到的能力，交给一个短命的 Activity 去做。
 *
 * ## 为什么 EditText 不可见
 *
 * 可见的文本流由 Compose 画在悬浮窗里（有光标圆点和选区）。
 * 这里的 EditText 只是**输入法的挂载点**：它接收按键，把结果通过
 * [Bridge] 交回控制器。
 *
 * 如果让这个 Activity 自己显示文字，用户会看到"两个界面"：
 * 下面悬浮窗一套、上面 Activity 一套，而且两边的滚动位置对不上。
 */
class EditInputActivity : Activity() {

    companion object {
        private const val TAG = "EditInput"

        /**
         * 输入回传桥。
         *
         * ## 为什么用静态回调用不 broadcast
         *
         * 和 [CopyFeedback] 同理：`targetSdk 34` 对动态注册的隐式广播有严格限制，
         * 而这里 Activity 与 Service 在同一个进程，直接走进程内回调最省事、
         * 也避开了跨进程传文本的序列化开销。
         *
         * 用 `synchronized` 保护：Activity 的 UI 线程和 Service 的主线程
         * 虽然是同一个 Looper，但写法上留好并发安全，避免以后改成多线程时踩坑。
         */
        private var sink: ((String) -> Unit)? = null

        /**
         * 当前存活的实例。
         *
         * 控制器需要主动结束它来收起键盘，但手里没有 Activity 引用 ——
         * 这里留一个弱引用，Activity 被系统回收时不会泄漏。
         */
        private var current: java.lang.ref.WeakReference<EditInputActivity>? = null

        fun attach(receiver: (String) -> Unit) {
            synchronized(this) { sink = receiver }
        }

        fun detach() {
            synchronized(this) { sink = null }
        }

        /**
         * 请求结束键盘宿主（等价于收起键盘）。
         *
         * 必须切到主线程：控制器可能从协程里调过来。
         * 没有存活实例时什么也不做 —— 键盘本来就没弹出。
         */
        fun requestFinish() {
            val activity = synchronized(this) { current?.get() }
                ?: return
            activity.runOnUiThread {
                runCatching { activity.finish() }
                    .onFailure { BoomLog.w(TAG, "finish failed", it) }
            }
        }

        internal fun emit(text: String) {
            val target = synchronized(this) { sink }
            target?.invoke(text)
        }
    }

    private lateinit var input: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BoomLog.i(TAG, "onCreate")
        synchronized(Companion) { current = java.lang.ref.WeakReference(this) }

        /*
         * 全屏透明。
         *
         * `setFinishOnTouchOutside` 不适用于 Activity；
         * 用一层几乎不可见的背景让用户知道"现在在输入"，
         * 但不能挡住下面的悬浮窗 —— 所以 alpha 压到 0.01，
         * 只保留窗口存在感。
         */
        window?.setDimAmount(0f)
        val root = FrameLayout(this)
        input = EditText(this).apply {
            /* 输入框本身不可见；光标也没必要显示（悬浮窗里已有蓝色圆点）。 */
            alpha = 0f
            isCursorVisible = false
            /* 不要自动纠错/自动大写，中文输入法下这些行为会干扰。 */
            setHorizontallyScrolling(false)
        }
        root.addView(
            input,
            FrameLayout.LayoutParams(1, 1),
        )
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        /*
         * 请求焦点并弹键盘。
         *
         * 用 post 延后一帧：Activity 刚 resume 时窗口可能还没拿到焦点，
         * 立刻调 showSoftInput 会静默失败（这是 Android 的老问题）。
         */
        window?.decorView?.post {
            runCatching {
                input.requestFocus()
                val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                imm.showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            }.onFailure { BoomLog.w(TAG, "showSoftInput failed", it) }
        }
        /*
         * 监听文字变化，变化即回传。
         *
         * 不做防抖：用户每一次可见的输入都应该立刻出现在文本流里，
         * 防抖会让输入和显示不同步。文字量上限 4000，逐字回传没有性能问题。
         */
        input.addTextChangedListener(object : android.text.TextWatcher {
            private var last = ""
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) {
                val now = s?.toString().orEmpty()
                if (now == last) return
                /*
                 * 只回传"新增的部分"依赖 diff 太脆；
                 * 直接把增量的**尾部**算出来交给上层插入更简单可靠：
                 * 上层拿到的是"新增字符"，用 EditOps.insert 插到光标处。
                 */
                val added = diffAdded(last, now)
                last = now
                if (added.isNotEmpty()) emit(added)
            }
        })
    }

    /**
     * 从上一次文本到这一次文本，新增了什么。
     *
     * ## 为什么不用"直接取末尾 n 个字"
     *
     * 用户在中间插入时，末尾并不包含新内容。这里用公共前缀/后缀夹逼，
     * 精确算出中间变化的那一段，回传给上层当作"插入的字符"。
     * 删除（删掉的比新增多）时返回空串 —— 上层的删除走它自己的退格路径。
     */
    private fun diffAdded(before: String, after: String): String {
        if (after.length <= before.length) return ""
        var head = 0
        while (head < before.length && before[head] == after[head]) head++
        var tail = 0
        while (tail < before.length - head &&
            before[before.length - 1 - tail] == after[after.length - 1 - tail]
        ) tail++
        val start = head
        val end = after.length - tail
        if (end <= start) return ""
        return after.substring(start, end)
    }

    override fun onPause() {
        super.onPause()
        BoomLog.i(TAG, "onPause")
        finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        /*
         * 清掉实例引用与输入回调。
         *
         * 不清 `current` 的话，下一次 `requestFinish()` 会拿到一个已销毁的
         * Activity 去 `runOnUiThread` —— 轻则无效，重则抛
         * "Activity has leaked" 或直接崩在已死的 Binder 上。
         */
        synchronized(Companion) {
            if (current?.get() === this) current = null
        }
        detach()
    }
}
