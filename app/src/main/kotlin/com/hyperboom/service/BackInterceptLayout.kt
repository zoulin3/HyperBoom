package com.hyperboom.service

import android.content.Context
import android.util.AttributeSet
import android.view.KeyEvent
import android.widget.FrameLayout

/**
 * 能可靠拦到返回键的根容器。
 *
 * ## 为什么不能在 `setOnKeyListener` 里收返回手势
 * 浮层是 `TYPE_APPLICATION_OVERLAY` 窗口。`setOnKeyListener` 只在
 * **本视图自己持有焦点**时才会被调用，而 ComposeView 的子节点
 * （尤其 WebView、输入框）一拿到焦点，容器就收不到了。
 * 结果就是：点 X 有动画（那是点击事件），但返回手势直接落到下层应用，
 * 浮层既不关闭也没有退场动画 —— 用户看到的"只有点 X 才有动画"。
 *
 * `dispatchKeyEvent` 在**窗口**这一层拦截，只要窗口可见且可聚焦，
 * 按键一定会先经过这里，与内部谁持有焦点无关。
 */
class BackInterceptLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    /** 返回键回调；返回 true 表示已消费。 */
    var onBackPressed: (() -> Boolean)? = null

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            // 只处理抬起，避免按下+抬起各触发一次导致连退两级。
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                if (onBackPressed?.invoke() == true) return true
            }
            // 按下也吞掉，否则下层应用会先收到 ACTION_DOWN。
            if (event.action == KeyEvent.ACTION_DOWN) return true
        }
        return super.dispatchKeyEvent(event)
    }
}
