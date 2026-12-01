package com.hyperboom.capture

import com.hyperboom.capture.root.RootNodeClient

/**
 * 失败原因 → 用户能看懂的下一步。
 *
 * ## 为什么不能统一回一句「没取到文字」
 *
 * 失败有好几种完全不同的成因，用户的下一步动作也完全不同：
 * 换个位置重按、等页面稳一下、去设置里把应用移出黑名单、或者干脆
 * 是 root 会话被别人占着需要重启一次。全部说成"没取到文字"，
 * 用户只能反复乱按，还会以为功能坏了。
 *
 * 这里只做**文案**映射，不放任何逻辑分支 —— 该不该走 OCR 的判断
 * 仍在调用方按具体 reason 做。
 */
object CaptureMessages {

    /** 主标题：一句话说清发生了什么。 */
    fun title(reason: String?): String = when (reason) {
        RootNodeClient.REASON_NO_TEXT -> "当前区域没有可识别的文字"
        CaptureCompletionGate.REASON_TIMEOUT -> "识别超时"
        CaptureCompletionGate.REASON_ABORTED -> "识别没有完成"
        RootNodeClient.REASON_PASSWORD -> "密码区域不取词"
        RootNodeClient.REASON_UNSAFE_OCR -> "这里暂时不能安全识别"
        RootNodeClient.REASON_TRAVERSAL_INCOMPLETE -> "页面信息还没有读取完整"
        RootNodeClient.REASON_INPUT_METHOD -> "这里是键盘，不取词"
        RootNodeClient.REASON_EXCLUDED_APP -> "这个应用在长按黑名单里"
        RootNodeClient.REASON_HOLD_CONTROL -> "这是「按住说话」按钮"
        RootNodeClient.REASON_WINDOW_CHANGED -> "页面刚刚切换了"
        RootNodeClient.REASON_NO_WINDOW -> "没找到当前应用的窗口"
        RootNodeClient.REASON_OUTSIDE_WINDOW -> "按在了应用窗口之外"
        RootNodeClient.REASON_SESSION_UNAVAILABLE -> "root 取词会话没连上"
        RootNodeClient.REASON_REQUEST_FAILED -> "root 取词请求失败"
        RootNodeClient.REASON_NO_REPLY -> "root 取词没有回包"
        null -> "没有取到内容"
        else -> "没有取到内容（$reason）"
    }

    /** 副标题：告诉用户接下来能做什么。 */
    fun hint(reason: String?): String = when (reason) {
        CaptureCompletionGate.REASON_TIMEOUT -> "本次识别已停止，球不会继续停留。请等画面稳定后重新长按。"
        CaptureCompletionGate.REASON_ABORTED -> "本次识别已中断，请对准当前区域重新长按。"
        RootNodeClient.REASON_PASSWORD -> "密码输入区域不读取、不截图，也不进行识别重试。"
        RootNodeClient.REASON_NO_TEXT ->
            "当前区域没有识别到文字。可放大图片、对准文字区域再长按。"
        RootNodeClient.REASON_UNSAFE_OCR ->
            "裁剪区域被遮挡、涉及密码或窗口信息变化。关闭遮挡后再试。"
        RootNodeClient.REASON_TRAVERSAL_INCOMPLETE ->
            "页面节点过多或仍在加载。等画面稳定后对准文字再试。"
        RootNodeClient.REASON_INPUT_METHOD ->
            "键盘上的按键不是可读文字。把手指移到输入框或正文上再长按。"
        RootNodeClient.REASON_EXCLUDED_APP ->
            "到「应用黑名单」里把当前应用放开，再长按。"
        RootNodeClient.REASON_HOLD_CONTROL ->
            "这里的长按是录音手势，取词已让开。"
        RootNodeClient.REASON_WINDOW_CHANGED ->
            "滑动或切换页面时结果会作废，等页面停住再长按一次。"
        RootNodeClient.REASON_NO_WINDOW ->
            "界面可能还没起来，或者应用刚退到后台。稍等一下再长按。"
        RootNodeClient.REASON_OUTSIDE_WINDOW ->
            "按在状态栏、导航条或悬浮窗上了，移到应用内容区域再长按。"
        RootNodeClient.REASON_SESSION_UNAVAILABLE ->
            "UiAutomation 会话被别的工具占着。关掉同类取词工具后再长按。"
        RootNodeClient.REASON_REQUEST_FAILED ->
            "root 侧执行出错，重按一次即可；连续出现请查看诊断页日志。"
        RootNodeClient.REASON_NO_REPLY ->
            "root 进程可能卡住了，重按一次会重建会话。"
        else -> "换个位置再长按一次试试。"
    }

    /** 合并成一行，供 Toast / 面板标题使用。 */
    fun line(reason: String?): String = title(reason) + " · " + hint(reason)
}
