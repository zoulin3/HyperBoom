package com.hyperboom.ui.overlay

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hyperboom.capture.CaptureResult
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 应用信息卡。
 *
 * 用在**无字模式桌面**：图标下面没有文字，长按也没有可读文本。
 * 这里把"这是哪个应用"直接摆出来 —— 图标、应用名、包名、版本、安装时间，
 * 以及三个常用动作（打开 / 应用信息 / 复制包名）。
 */
@Composable
internal fun AppPanel(
    result: CaptureResult,
    closing: Boolean,
    onDismiss: () -> Unit,
    onCopy: (String) -> Unit,
    onOpenApp: (String) -> Unit,
    onAppInfo: (String) -> Unit,
) {
    val app = result.app ?: return
    /*
     * 图标缓存 + 异步加载。
     *
     * ## 旧实现的两个问题
     * 1. `remember(app.packageName)` 只在**同一个面板实例内**有效。
     *    每炸一次都是一次新的 TextPanel/AppPanel 组合，
     *    remember 全部重来 —— 也就是同一个应用每长按一次就重新
     *    `getApplicationIcon` + 新建 144×144 Bitmap + 画一遍 Canvas。
     *    在桌面连续长按不同图标时，这一步全在主线程上跑，肉眼可见掉帧。
     * 2. 返回的 Bitmap 没人回收，长按十几次就有十几张 144×144 常驻。
     *
     * 这里用进程级缓存（ConcurrentHashMap）兜住重复请求，
     * 并把解码放到 IO 线程，Compose 只负责读结果状态。
     */
    var icon by remember(app.packageName) {
        mutableStateOf(AppIconCache.cached(app.packageName))
    }
    androidx.compose.runtime.LaunchedEffect(app.packageName) {
        if (icon != null) return@LaunchedEffect
        icon = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            AppIconCache.load(app.packageName)
        }
    }
    val installed = remember(app.firstInstallTime) { formatDate(app.firstInstallTime) }

    PanelScaffold(
        result = result,
        closing = closing,
        onDismiss = onDismiss,
        toolBar = {
            PanelHeader(
                charCount = app.label.length,
                selectionCount = 0,
                captureSource = result.source,
                onBack = onDismiss,
                onCopyAll = { onCopy("${app.label}\n${app.packageName}") },
            )
        },
    ) { contentModifier ->
        Column(
            modifier = contentModifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(58.dp)
                        .clip(RoundedCornerShape(15.dp))
                        .background(PanelColors.surfaceAlt),
                    contentAlignment = Alignment.Center,
                ) {
                    val shownIcon = icon
                    if (shownIcon != null) {
                        Image(
                            bitmap = shownIcon.asImageBitmap(),
                            contentDescription = app.label,
                            modifier = Modifier.size(44.dp),
                        )
                    }
                }
                Spacer(Modifier.size(14.dp))
                Column {
                    BasicText(
                        text = app.label,
                        style = TextStyle(
                            color = PanelColors.primaryText,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    )
                    Spacer(Modifier.height(4.dp))
                    BasicText(
                        text = if (app.isSystem) "系统应用" else "第三方应用",
                        /*
                         * 这里是**需要读**的说明文字，用 secondaryText（alpha 0x99）。
                         * dimText 是 alpha 0x42 的极淡色，原本只给"未选中的词块"
                         * 做视觉压制用；深色模式下 0x42 的白字落在纯黑面板上
                         * 几乎不可见（用户反馈"说明文字看不清"）。
                         */
                        style = TextStyle(color = PanelColors.secondaryText, fontSize = 12.sp),
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            InfoRow("包名", app.packageName.ifBlank { "未知" })
            InfoRow("版本", app.versionName ?: "未知")
            InfoRow("安装", installed)
        }
    }
}

/** 图片信息卡：没有文字时至少告诉用户"这张图多大、从哪来"。 */
@Composable
internal fun ImagePanel(
    result: CaptureResult,
    closing: Boolean,
    onDismiss: () -> Unit,
    onCopy: (String) -> Unit,
    onRetryOcr: () -> Unit,
) {
    val image = result.image
    val detail = result.text

    PanelScaffold(
        result = result,
        closing = closing,
        onDismiss = onDismiss,
        toolBar = {
            PanelHeader(
                charCount = detail.length,
                selectionCount = 0,
                captureSource = result.source,
                onBack = onDismiss,
                onCopyAll = { onCopy(detail) },
            )
        },
    ) { contentModifier ->
        Column(
            modifier = contentModifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 12.dp),
        ) {
            BasicText(
                text = "这里没有可读文字，但识别到了图片内容",
                style = TextStyle(
                    color = PanelColors.primaryText,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                ),
            )
            Spacer(Modifier.height(12.dp))
            InfoRow("尺寸", image?.let { "${it.widthPx} × ${it.heightPx} px" } ?: detail)
            InfoRow("来源", result.packageName ?: "未知")
            image?.className?.let { InfoRow("控件", it.substringAfterLast('.')) }
            image?.description?.takeIf { it.isNotBlank() }?.let { InfoRow("描述", it) }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionPill("识别文字", onRetryOcr)
                ActionPill("复制信息") { onCopy(detail) }
            }
            Spacer(Modifier.height(10.dp))
            BasicText(
                text = "纯图片（照片、截图、海报）本来就没有文字层，所以这里给的是图片本身的信息。",
                style = TextStyle(
                    /* 同上：解释性文字必须可读，不能用 dimText。 */
                    color = PanelColors.secondaryText,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                ),
            )
        }
    }
}

@Composable
private fun ActionPill(text: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(18.dp))
            .background(PanelColors.surfaceAlt)
            .border(1.dp, PanelColors.border, RoundedCornerShape(18.dp))
            .clickable(
                interactionSource = remember {
                    androidx.compose.foundation.interaction.MutableInteractionSource()
                },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 9.dp),
    ) {
        BasicText(
            text = text,
            style = TextStyle(color = PanelColors.primaryText, fontSize = 13.sp),
        )
    }
}


/**
 * 应用图标缓存。
 *
 * 桌面长按场景会反复请求同一批图标，进程内缓存一次即可。
 * 上限 32 张，超了就清空重来（图标很小，清空比维护 LRU 更简单可靠）。
 */
internal object AppIconCache {

    private const val MAX_ENTRIES = 32
    private const val SIZE_PX = 144

    private val cache = java.util.concurrent.ConcurrentHashMap<String, android.graphics.Bitmap>()

    fun cached(packageName: String): android.graphics.Bitmap? = cache[packageName]

    fun load(packageName: String): android.graphics.Bitmap? {
        cache[packageName]?.let { return it }
        val context = com.hyperboom.HyperBoomApp.appContext ?: return null
        val bmp = runCatching {
            val drawable = context.packageManager.getApplicationIcon(packageName)
            val b = android.graphics.Bitmap.createBitmap(
                SIZE_PX, SIZE_PX, android.graphics.Bitmap.Config.ARGB_8888,
            )
            val canvas = android.graphics.Canvas(b)
            drawable.setBounds(0, 0, SIZE_PX, SIZE_PX)
            drawable.draw(canvas)
            b
        }.getOrNull() ?: return null
        if (cache.size >= MAX_ENTRIES) {
            // 不 recycle：可能仍有 Image 在引用，交给 GC 更安全。
            cache.clear()
        }
        cache[packageName] = bmp
        return bmp
    }
}

private fun loadAppIcon(packageName: String): android.graphics.Bitmap? =
    AppIconCache.load(packageName)

private fun formatDate(millis: Long): String {
    if (millis <= 0L) return "未知"
    return runCatching {
        SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(millis))
    }.getOrDefault("未知")
}

/**
 * 区域卡：该处**没有任何文字**，但仍然"炸开"。
 *
 * 用户的核心诉求："不要一定有文字才行"。
 * 这里把触点下那块区域的身份摆出来：名称、尺寸、能否点击，
 * 并提供"重新识别"（万一 OCR 这次没读到，下次可能读到）。
 */
@Composable
internal fun RegionPanel(
    result: CaptureResult,
    closing: Boolean,
    onDismiss: () -> Unit,
    onCopy: (String) -> Unit,
    onRetryOcr: () -> Unit,
) {
    val info = result.image
    val detail = result.text

    PanelScaffold(
        result = result,
        closing = closing,
        onDismiss = onDismiss,
        toolBar = {
            PanelHeader(
                charCount = detail.length,
                selectionCount = 0,
                captureSource = result.source,
                onBack = onDismiss,
                onCopyAll = { onCopy(detail) },
            )
        },
    ) { contentModifier ->
        Column(
            modifier = contentModifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 12.dp),
        ) {
            BasicText(
                text = "这里没有文字，已按区域炸开",
                style = TextStyle(
                    color = PanelColors.primaryText,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                ),
            )
            Spacer(Modifier.height(12.dp))
            info?.description?.takeIf { it.isNotBlank() }?.let { InfoRow("区域", it) }
            info?.let { InfoRow("尺寸", "${it.widthPx} × ${it.heightPx} px") }
            result.packageName?.takeIf { it.isNotBlank() }?.let { InfoRow("应用", it) }
            info?.className?.takeIf { it.isNotBlank() }
                ?.let { InfoRow("控件", it.substringAfterLast('.')) }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionPill("再识别一次", onRetryOcr)
                ActionPill("复制信息") { onCopy(detail) }
            }
        }
    }
}
