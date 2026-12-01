package com.hyperboom.ui.overlay

/**
 * 应用内剪贴板备份。
 *
 * ## 为什么需要它
 *
 * Android 10+ 把剪贴板做成"**只有持有窗口焦点的应用**才允许读写"。
 * 大爆炸的浮层是 `TYPE_APPLICATION_OVERLAY`，只有在强制可聚焦的那段时间
 * 才算焦点应用 —— 复制时靠 [com.hyperboom.service.BoomOverlayController]
 * 里那套"抢焦点 + 写后回调校验 + 实在不行转 ClipboardActivity"的流程兜住。
 *
 * 但**读**是另一回事：`getPrimaryClip()` 在没有焦点时直接返回 null，
 * 不抛异常、也不提示。编辑页的「粘贴」键走的就是这条读路径 ——
 * 用户在应用内复制完，回头点粘贴，读回来是空串，
 * 于是 `EditOps.insert` 根本不会被调用，表现就是「粘贴键点不动」。
 *
 * ## 做法
 *
 * 应用自己经手的每次复制都留一份纯文本副本在这里。
 * 粘贴时先读系统剪贴板（用户可能刚从别的 App 复制），
 * 读不到再回落到这份副本。
 *
 * 只在内存里，进程结束即丢弃 —— 不做持久化，避免把用户复制的
 * 敏感内容落到磁盘上。
 */
internal object BoomClipboard {
    /**
     * 最近一次由本应用写入剪贴板的纯文本。
     *
     * `@Volatile`：写方在服务侧 / UI 线程，读方在 Compose 点击回调，
     * 两边不保证在同一线程；这个字段只是"最后一版"，无需加锁。
     */
    @Volatile
    var lastCopied: String = ""

    /** 记一份副本。空串忽略，避免把有内容的那份冲掉。 */
    fun remember(text: String) {
        if (text.isNotEmpty()) lastCopied = text
    }
}
