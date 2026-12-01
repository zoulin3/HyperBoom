package com.hyperboom.capture

import android.graphics.Rect

/**
 * 取词结果。
 *
 * [text] 是要炸开的整段文字；[anchorOffset] 是长按点对应的字符下标。
 *
 * ## 三种结果形态
 * - [Kind.TEXT]：普通文字，炸成词块；
 * - [Kind.APP]：桌面上**无字模式**的应用图标，炸成「应用信息卡」
 *   （图标 + 应用名 + 包名 + 版本 + 打开/应用信息/复制包名）；
 * - [Kind.IMAGE]：图片区域，炸成「图片信息卡」
 *   （尺寸、来源应用、取色/再次识别图中文字）。
 *
 * 分类是必须的：无字模式桌面、纯图标按钮、图片，这三类地方本来就没有可读文字，
 * 硬走"取词"只会得到空结果，用户看到的就是"这里炸不出来"。
 */
data class CaptureResult(
    val text: String,
    val anchorOffset: Int,
    val source: Source,
    val packageName: String?,
    val x: Float,
    val y: Float,
    val elapsedMs: Long,
    val anchorRect: Rect? = null,
    val kind: Kind = Kind.TEXT,
    val app: AppBrief? = null,
    val image: ImageBrief? = null,
) {
    enum class Source {
        /**
         * root 节点树取词：su 起 app_process + UiAutomation 读全系统窗口。
         *
         * **这是唯一的取词来源。** 传送门（Taplus）那条路已整体删除：
         * 它的进程 UID 与主应用不同导致"开关无效"，且原生浮窗被压制后
         * 收不到抬手事件导致"只能识别一次"，两个问题都无解。
         *
         * 不启用无障碍服务，不需要用户勾选任何系统开关。
         */
        ROOT_NODES,

        /**
         * LSP 精确路径：注入宿主的 `TextView.onTouchEvent` 旁听，
         * 由 `Layout.getOffsetForHorizontal` 直接算出精确字符下标。
         *
         * 只在 `TextView` 体系里可用，但精度与速度都优于节点树，
         * 所以它是首选；节点树是全局长按的兜底。
         */
        LSP_TEXT,

        /**
         * 截图 + OCR 兜底。
         *
         * 只在 root 节点树返回 `no_text` 时启用。典型场景是**微信聊天**
         * ——消息气泡是自绘的，节点树里拿不到 text。上游《完整.txt》
         * 第 9.2 节把这条写成"WMS 截图 OCR"，是微信的必经路径。
         *
         * 识别引擎：仅 PP-OCRv6 small（离线），同时返回文字行框。
         */
        OCR,

        /**
         * 微信/QQ 原生传送门文字；保留 enum 名兼容历史标签。
         * 普通正文不因为节点为空或坐标变化改走 OCR；只有确认图片区域才用 PP-OCRv6。
         */
        WECHAT_PORTAL,

        /** 桌面应用图标识别：没有文字，靠 PackageManager 反查。 */
        APP_LOOKUP;

        /** 本次实际产出结果的识别方式；应用信息反查不冒充文字识别。 */
        val recognitionLabel: String?
            get() = when (this) {
                ROOT_NODES -> "root节点树"
                LSP_TEXT -> "lsp"
                WECHAT_PORTAL -> "传送门"
                OCR -> "ocr"
                APP_LOOKUP -> null
            }
    }

    enum class Kind {
        TEXT,
        APP,
        IMAGE,

        /**
         * 该处**确实没有文字**，但用户就是想"在这里炸开"。
         *
         * 用附近控件的名字（按钮/图标/区域的 contentDescription、类名）
         * 生成可操作的卡片，而不是回一句"没抓到文字"。
         * 这正是用户要的"不要一定有文字才行"。
         */
        REGION,
    }

    fun describe(): String =
        "${source.name}/${kind.name} pkg=${packageName ?: "?"} anchor=$anchorOffset " +
            "len=${text.length} ${elapsedMs}ms"
}

/** 应用信息：只放"用户想看/想复制"的最小集合。 */
data class AppBrief(
    val packageName: String,
    val label: String,
    val versionName: String? = null,
    val firstInstallTime: Long = 0L,
    val isSystem: Boolean = false,
)

/** 图片信息：只有几何与来源，没有像素，避免把用户图片留存或外传。 */
data class ImageBrief(
    val widthPx: Int,
    val heightPx: Int,
    val bounds: Rect?,
    val className: String?,
    val description: String?,
)

data class CaptureFailure(
    val reason: String,
    val detail: String? = null,
) {
    fun message(): String = if (detail.isNullOrBlank()) reason else "$reason：$detail"
}

sealed interface CaptureOutcome {
    data class Success(
        val result: CaptureResult,

    ) : CaptureOutcome

    data class Failure(val failure: CaptureFailure) : CaptureOutcome
}
