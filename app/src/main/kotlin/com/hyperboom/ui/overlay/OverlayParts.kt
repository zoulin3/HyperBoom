package com.hyperboom.ui.overlay

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import com.hyperboom.core.SelectionPalette
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 浮层配色。
 *
 * ## 跟随系统明暗（用户要求"自动切换主题"）
 * 每个属性都是 `@Composable get()`，内部读 [isSystemInDarkTheme]。
 * 这样系统切深浅色时，浮层**下一次重组就跟着变**，
 * 不需要服务重启、也不需要我们在显示前手工刷一遍全局变量
 * （旧实现用一个 `@Volatile isDark` 手工赋值，忘了刷就永远是深色）。
 *
 * 浅色取值对齐参考截图：近白面板、白词块 + 浅灰描边、选中蓝底白字。
 */
object PanelColors {

    /*
     * 浮层配色**跟随系统明暗**。
     *
     * 之前这里被改成了固定深色，结果浅色系统下面板也是黑的；
     * 而标题栏等地方又用着 Miuix 的浅色主题色，
     * 两套颜色拼在一起就是“只有大标题是浅色、其余全是深色”。
     * 现在恢复成两套完整配色，由 isSystemInDarkTheme() 决定用哪套。
     */

    /**
     * 面板外壳底色。
     *
     * 深色从纯黑换成 **#14161A**：纯黑上词块和玻璃球像浮在空中没有依托，
     * 深灰给一层底色，词块的字对比也够（11.9:1）。
     * 浅色从 #F7F7F8 换成 **#F2F4F7** 冷灰：纯白面板和白色词块会糊成一片。
     */
    val surface: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0xFF14161A) else Color(0xFFF2F4F7)

    /** 次一层表面（卡片、浮层按钮底）。 */
    val surfaceAlt: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0xFF1B1F25) else Color(0xFFFFFFFF)

    /** 描边。 */
    val border: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0x1FFFFFFF) else Color(0x14000000)

    /** 分隔线。 */
    val divider: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0x18FFFFFF) else Color(0x12000000)

    /** 主文字。 */
    val primaryText: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0xFFEDF1F5) else Color(0xFF1B1B1F)

    /** 选区外的词块：变淡以突出选区。 */
    val dimText: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0x59FFFFFF) else Color(0x42000000)

    /** 次要文字。 */
    val secondaryText: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0x99FFFFFF) else Color(0x99000000)

    /** 强调色：跟随用户选的选中色方案（见 [SelectionPalette]）。 */
    val accent: Color get() = SelectionPalette.accent

    /** 词块底与描边。 */
    val chipBg: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0xFF21303C) else Color(0xFFFFFFFF)

    val chipBorder: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0x1FFFFFFF) else Color(0xFFE3E3E6)

    /*
     * ==================== 选中态：跟随设置里的方案 ====================
     *
     * 底色不再写死。词块背景的 9-patch 只提供形状和阴影，
     * 填充色由 [SelectionPalette.color] 通过 SRC_IN 着色上去
     * （见 TextPanel 的 ninePatch()），所以换方案不需要新图。
     *
     * 选中字固定纯白：深蓝 5.73:1、青瓷 4.91:1，都过了正文 4.5 的门槛。
     * 旧实现是深蓝底 + 深色字（#10243F），换成高饱和底之后那样读不清。
     */
    val selectedBg: Color get() = SelectionPalette.color
    val selectedText: Color get() = SelectionPalette.onColor
    val selectedBorder: Color get() = SelectionPalette.color

    /** 选中行的整行高亮底色：同一手势内与选中底同色系，只降不透明度。 */
    val rowHighlight: Color
        @Composable get() = if (isSystemInDarkTheme()) {
            SelectionPalette.color.copy(alpha = 0.20f)
        } else {
            SelectionPalette.accent.copy(alpha = 0.12f)
        }

    /**
     * 包住整个选区的**高亮框**。
     *
     * 深色用 40% 白（在深灰底上看得出边界又不抢选中色），
     * 浅色用 35% 的强调色（白框在白面板上等于没有）。
     */
    val selectionFrame: Color
        @Composable get() = if (isSystemInDarkTheme()) {
            Color(0x66FFFFFF)
        } else {
            SelectionPalette.accent.copy(alpha = 0.35f)
        }

    /** 浮动圆形按钮的底色。 */
    val actionCircle: Color get() = Color(0xFF333333)
}

/** 光晕外框尺寸。 */
internal val HALO_SIZE = 96.dp

/** 光晕最短展示时长（毫秒）。 */
internal const val HALO_DURATION_MS = 460L

/** 关闭时缩回触点的时长。 */
internal const val CLOSE_DURATION_MS = 210L

internal const val SEARCH_KIND_WEB = 0
internal const val SEARCH_KIND_DICT = 1

/**
 * 顶部工具栏：`← 大爆炸 共N字 ↗`
 *
 * ## 标题为什么用 Box 叠加而不是 Row
 * 之前是 `Row { 返回; 间距; 标题; 间距; 计数; weight; 复制 }`：
 * 标题左边只有返回箭头，右边却还跟着计数 + 一大段 weight 空格，
 * 两边的“占位”根本不等宽，标题自然被顶到偏左的位置 ——
 * 用户两次反馈“大标题还是不居中”就是这个。
 *
 * 现在把标题**单独**放进一个居中的 Box：它的位置只跟整个标题栏有关，
 * 与左右两侧放了什么、多宽，彻底无关。返回+计数留在左端，复制留在右端。
 */
@Composable
internal fun PanelHeader(
    charCount: Int,
    selectionCount: Int,
    onBack: () -> Unit,
    onCopyAll: () -> Unit,
    /**
     * 非空时，左上角显示「手写笔」图标并触发它（进入编辑模式），
     * 代替原来的返回箭头；为空时保持返回箭头（应用卡、图片卡仍用返回）。
     */
    onEdit: (() -> Unit)? = null,
    /**
     * 全选：把当前所有词块一次性选中。
     *
     * 参考图顶栏是 `铅笔 / A框 / 大爆炸 / 分享 / …`，
     * 这里只补「全选」和「分享」两个，与截图一致。
     */
    onSelectAll: (() -> Unit)? = null,
    /** 分享全文。复用工具条里那个分享图标的同一份绘制。 */
    onShareAll: (() -> Unit)? = null,
    /**
     * 上报右上角复制键的**中心点**（根坐标系 px）。
     *
     * 飞入动画的目标就是这里。之前没有这个上报，动画层拿到的
     * targetCenter 一直是工具栏那个复制键的位置 ——
     * 所以点右上角，词块却飞进了下面的工具栏。
     */
    onCopyAllCenterMeasured: (androidx.compose.ui.geometry.Offset) -> Unit = {},
    /** 每次点右上角复制 +1，用于触发和工具栏一样的「吞入」动画。 */
    copyAllTrigger: Int = 0,
    /** 随当前结果更新，不能用设置开关或上一次识别方式代替。 */
    captureSource: com.hyperboom.capture.CaptureResult.Source? = null,
) {
    val sourceLabel = captureSource?.recognitionLabel
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        // Reserve equal space around the centered title/source group. On narrow screens
        // only the count ellipsizes; it must never overlap the recognition label.
        val sideCountWidth = ((maxWidth - 112.dp) / 2 - 52.dp).coerceIn(0.dp, 96.dp)
        /* 左端：返回/铅笔 + 全选 + 计数。计数限宽，避免挤到中间的标题上。 */
        Row(
            modifier = Modifier.align(Alignment.CenterStart),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onEdit != null) {
                /*
                 * 铅笔用素材图（用户提供），不自绘。
                 *
                 * `ic_pencil.png` 是从原图抠出来的带 alpha 的线稿，
                 * 这里用 tint 染成主题色，和旁边「全选」「分享」同色。
                 */
                IconResourceAction(
                    iconRes = com.hyperboom.R.drawable.ic_pencil,
                    tint = PanelColors.primaryText,
                    onClick = onEdit,
                )
            } else {
                IconAction(BoomIconKind.BACK, PanelColors.primaryText, onBack)
            }
            /*
             * 全选：紧跟在铅笔右边，与参考图一致。
             * `onSelectAll` 为空时不画 —— 应用卡/图片卡没有词块可选。
             *
             * 图标用素材图（用户提供）：两个直角框套一个 A。
             */
            if (onSelectAll != null) {
                IconResourceAction(
                    iconRes = com.hyperboom.R.drawable.ic_select_all,
                    tint = PanelColors.primaryText,
                    onClick = onSelectAll,
                )
            }
            Spacer(Modifier.width(8.dp))
            BasicText(
                text = if (selectionCount > 0) "已选 $selectionCount" else "共 $charCount 字",
                /*
                 * 计数用 secondaryText 而不是 dimText：
                 * dimText 是 alpha 0x42 的极淡色（给“周围变淡”用的），
                 * 用在**必须看清**的计数上，深色模式几乎读不出来。
                 */
                style = TextStyle(color = PanelColors.secondaryText, fontSize = 12.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = sideCountWidth),
            )
        }
        /* 正中：标题 + 本次识别来源；保持绝对居中；默认 52dp，大字体时允许自然增高。 */
        Column(
            modifier = Modifier.widthIn(max = 112.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            BasicText(
                text = "大爆炸",
                style = TextStyle(
                    color = PanelColors.primaryText,
                    fontSize = 18.sp,
                    lineHeight = 22.sp,
                    fontWeight = FontWeight.Medium,
                ),
                maxLines = 1,
            )
            if (sourceLabel != null) {
                BasicText(
                    text = sourceLabel,
                    style = TextStyle(
                        color = PanelColors.secondaryText,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        /* 右端：分享 + 复制全部（带动画与中心点上报）。 */
        Box(modifier = Modifier.align(Alignment.CenterEnd)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                /*
                 * 分享：与工具条那条分享键用**同一个** `BoomIconKind.SHARE`，
                 * 不另画一份 —— 用户明确要求"样式复用工具栏原本就有的样式"。
                 */
                if (onShareAll != null) {
                    IconAction(BoomIconKind.SHARE, PanelColors.primaryText, onShareAll)
                }
                /*
                 * 与工具栏复制键**同一套「吞入」动画**：
                 * 图标淡出 → 白色门缝张开 → 停顿 → 合上。
                 *
                 * 同时把中心点上报给飞入动画层 ——
                 * 之前漏了这一步，所以词块飞到工具栏那个键去了。
                 */
                HeaderCopyAction(
                    onClick = onCopyAll,
                    trigger = copyAllTrigger,
                    onCenterMeasured = onCopyAllCenterMeasured,
                )
            }
        }
    }
}

@Composable
internal fun IconAction(
    icon: Int,
    tint: Color,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(10.dp))
            .then(
                if (enabled) {
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        BoomIcon(
            kind = icon,
            tint = if (enabled) tint else tint.copy(alpha = 0.3f),
            modifier = Modifier.size(20.dp),
        )
    }
}

/**
 * 与 [IconAction] 同样的按钮，但图标来自资源图而不是自绘。
 *
 * 用户提供的素材（铅笔、菜刀）走这里：图是位图线稿，
 * 用 [ColorFilter.tint] 统一染成主题色，视觉上和自绘图标一致。
 */
@Composable
internal fun IconResourceAction(
    @androidx.annotation.DrawableRes iconRes: Int,
    tint: Color,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(10.dp))
            .then(
                if (enabled) {
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.foundation.Image(
            painter = androidx.compose.ui.res.painterResource(id = iconRes),
            contentDescription = null,
            colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(
                if (enabled) tint else tint.copy(alpha = 0.3f),
            ),
            modifier = Modifier.size(20.dp),
            contentScale = androidx.compose.ui.layout.ContentScale.Fit,
        )
    }
}

/** 一条信息行，用于应用卡 / 图片卡。 */
@Composable
internal fun InfoRow(label: String, value: String, onClick: (() -> Unit)? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            )
            .padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            text = label,
            /* 字段名要能读清：dimText(alpha 0x42) 在深色面板上几乎看不见。 */
            style = TextStyle(color = PanelColors.secondaryText, fontSize = 12.5.sp),
            modifier = Modifier.width(72.dp),
        )
        BasicText(
            text = value,
            style = TextStyle(color = PanelColors.primaryText, fontSize = 13.5.sp),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

/** 失败卡：小、居中、可点掉。 */
@Composable
internal fun FailureCard(message: String, onDismiss: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .width(280.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(PanelColors.surfaceAlt)
                .border(1.dp, PanelColors.border, RoundedCornerShape(18.dp))
                .padding(horizontal = 18.dp, vertical = 14.dp),
        ) {
            BasicText(
                text = "这里炸不开",
                style = TextStyle(
                    color = PanelColors.primaryText,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
            )
            Spacer(Modifier.height(6.dp))
            BasicText(
                text = message,
                style = TextStyle(
                    color = PanelColors.secondaryText,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                ),
            )
        }
    }
}
