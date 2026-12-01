package com.hyperboom.capture

import com.hyperboom.core.BoomLog

/**
 * 取词总调度。
 *
 * ## 现在只有一条路：root 节点树
 *
 * `su app_process` + 反射构造 `UiAutomation`，读全系统窗口的节点树，
 * 按触点命中最近的文字块。它覆盖原生控件、WebView、以及多数
 * Compose 自绘界面（只要应用把文本上报给了无障碍层）。
 *
 * ## 为什么传送门那条路被删掉了
 *
 * 它曾经是首选来源（精度等于系统原生），但有两个绕不开的问题：
 *
 * 1. **开关无效。** 传送门进程与主应用 UID 不同，`createPackageContext`
 *    拿不到主应用私有目录，`portal_enabled` 永远是默认 true；
 * 2. **只能识别一次。** 我们压制了它自己的浮窗之后，它收不到 257 抬手
 *    事件，`sIsTaskFinished` 停在 false，下一次长按在第一行就被丢弃。
 *
 * 加上它的覆盖面本来就窄（Compose / Canvas / 游戏不出词），
 * 保留它等于用两套状态机换一点点精度。所以整条链路已移除，
 * 传送门进程里只留"压制它自己的浮窗"一个钩子。
 *
 * ## 与 LSP 精确路径的分工
 *
 * LSP 路径（`hook/TextViewBoomHook`）在宿主进程里直接拿 `Layout` 算字符下标，
 * 精度更高、也更快；它覆盖 `TextView` 体系。本文件这条 root 路径是
 * **全局长按**的兜底：任何应用、任何控件，只要触点附近有文字就能取到。
 */
object CaptureCoordinator {

    /**
     * 取一次词（root 节点树）。
     *
     * @return 命中返回结果；失败返回 [CaptureOutcome.Failure]，带可执行提示
     */
    suspend fun capture(
        context: android.content.Context,
        x: Float,
        y: Float,
        packageName: String?,
        contextChars: Int,
    ): CaptureOutcome {
        val blocked = com.hyperboom.core.AppBlacklist(context).blocked()
        val outcome = com.hyperboom.capture.root.RootNodeClient.captureEx(
            context, x, y, packageName, blocked,
        )
        val result = outcome.result
        if (result != null) return CaptureOutcome.Success(result)
        BoomLog.i(
            "Capture",
            "root path miss at ${x.toInt()},${y.toInt()} pkg=${packageName ?: "?"} " +
                "reason=${outcome.reason}",
        )
        return CaptureOutcome.Failure(
            CaptureFailure(
                reason = CaptureMessages.title(outcome.reason),
                detail = CaptureMessages.hint(outcome.reason),
            ),
        )

    }
}
