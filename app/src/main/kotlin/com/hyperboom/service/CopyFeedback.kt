package com.hyperboom.service

/**
 * 复制结果的同进程回调桥。
 *
 * ## 为什么不用广播
 *
 * 本项目的 targetSdk 34+ 对**自定义 action 的动态注册**要求显式声明
 * RECEIVER_EXPORTED / RECEIVER_NOT_EXPORTED，漏了就整条注册抛异常、
 * 回调全丢（灭屏监听曾经就是这么失效的）。
 *
 * [ClipboardActivity] 与服务在**同一个进程**，直接回调既没有这个坑，
 * 也没有广播的延迟与权限问题。
 *
 * ## 为什么结果由 Activity 回报
 *
 * 真正执行写入的是 Activity —— 只有它知道自己到底有没有写成功
 * （浮层所在的窗口常常没有焦点，写入会被系统静默丢弃）。
 * 服务只负责把结果画成提示条。
 */
object CopyFeedback {

    /** 由 BoomRunService 在启动时注册；进程内只允许一个消费方。 */
    @Volatile
    private var sink: ((ok: Boolean) -> Unit)? = null

    fun attach(listener: (ok: Boolean) -> Unit) { sink = listener }

    fun detach() { sink = null }

    fun deliver(ok: Boolean) {
        sink?.invoke(ok)
    }
}
