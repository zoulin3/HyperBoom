package com.hyperboom.ui.overlay

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hyperboom.core.SelectionPalette
/*
 * 大爆炸词块面板 —— 主题与配色常量。
 *
 * 从 BoomSplitPanel.kt 拆出（2026-11-29，纯机械移动，无行为改动）。
 *
 * 为什么单独成文：配色是**纯数据**，离屏渲染器（tools/BoomRender）
 * 需要一模一样的一套值才能画出与真机相同的图。集中在一处，
 * 两边才不可能漂移。
 */
internal object BoomSpec {
    /**
     * 词块高度。
     *
     * 逐像素实测图2：118px @ 520dpi ≈ 43dp。
     * 之前取 36dp 偏矮，导致词块看着“压扁”、与上下行的距离也更挤。
     */
    val TileHeight = 37.dp

    /** 水平间隙。实测图2：词块之间 9~10px ≈ 3.5dp。 */
    val TileGap = 3.dp

    /**
     * 行间隙。
     *
     * 实测图2 是 9~10px（≈3.5dp），但用户明确要求"上下再宽一点"，
     * 且要和左右间隙拉开区别，故取 6dp。
     */
    val RowGap = 13.5.dp

    /**
     * 词块被选中时的放大比例。
     *
     * 1.0 → 1.08 是刻意取的小值：词块本来就有底色高亮，
     * 放太多会互相重叠、看着发糊；8% 刚好能感觉到"这个框长大了一圈"，
     * 又不会盖住相邻的字。
     */
    val SelectedScale = 1.08f

    /**
     * 原文硬换行（\n）处的额外空隙。
     *
     * ## 必须是 0
     *
     * 用户要求“所有行的文字上下边距都一样，不分语义与段落”。
     * 之前这里是 9dp，于是段落之间比普通换行多空一截，
     * 看上去就是“有的行上下宽、有的行窄”。
     * 置 0 后所有行间距完全一致。
     */
    val LineGap = 0.dp

    /** 词块圆角。9-patch 实测 12px @ xxhdpi ≈ 4dp，取 6dp 视觉更贴。 */
    val Corner = 5.dp

    /** 高亮块圆角：与词块一致，才看着是「一整块」。 */
    val HighlightCorner = 5.dp

    /**
     * 词块左右内边距。
     *
     * 实测图2：文字距块边 31~33px ≈ 12dp（之前 9dp 偏窄，字贴着边）。
     */
    val HorizontalPadding = 10.dp

    /** 单字最小宽度。实测图2：单字块约 107px ≈ 39dp。 */
    val MinTileWidth = 34.dp

    /** 标点最小宽度。实测图2：标点块约 72px ≈ 26dp。 */
    val MinPunctWidth = 22.dp

    /** 超长词块（URL / 无空格长串）上限（原版 maxWidth = 260dp）。 */
    val MaxTileWidth = 260.dp

    /** 字号。实测图2：字墨高约 44px，对应 16sp。 */
    val TextSize = 14.sp

    /** 选中时"挤压"其他行的位移量。原版 chip_row_move_up_offset = -30dp 量级，这里取更克制的值。 */
    /**
     * 挤压位移相对**整行高亮框高度**的倍数。
     *
     * ## 为什么不能写死一个 dp
     * 用户要求“挤压位移要高于这个底框”。
     * 底框高度 = 词块高 + 上下留白，它是随 dpi 和字号变的；
     * 写死 5dp 在一些设备上可能比底框还矮，框就会被词块撞出去。
     *
     * 这里改成按底框高取倍数，
     * 任何 dpi 下挤压量都自动大于底框，不用逐台调。
     */
    /*
     * 挤压位移系数：位移 = 整行高亮框高 × 本值。
     *
     * 0.32 → 0.46：用户反馈"挤压位移再大点"。
     * 底框高约 (TileHeight 37 + 上下留白) ≈ 60dp，
     * 0.32 只推开 ~19dp，肉眼几乎看不出行被"顶开"；
     * 0.46 约 28dp，才明显有"从中缝撑开"的力度。
     */
    const val SqueezeFactor = 0.46f

    // ---- 尺寸常量到此结束，颜色见 [BoomColors] ----

    /** 面板外框圆角。 */
    /**
     * 面板圆角（历史常量，已不再使用）。
     *
     * 面板圆角改成跟随**设备屏幕圆角**（见 [devicePanelCorner]）：
     * 写死 20dp 在 48dp 圆角的机器上明显偏方，和系统界面不是一个语言。
     */
    @Deprecated("面板圆角改用 devicePanelCorner()，跟随设备屏幕圆角")
    val PanelCorner = 20.dp
}

/**
 * 大爆炸面板的配色，**跟随系统明暗**。
 *
 * ## 为什么要拆成一个独立对象
 * 颜色必须在 `@Composable` 里读 `isSystemInDarkTheme()`，
 * 而 [BoomSpec] 里的尺寸常量是纯数值、不依赖主题。
 * 把两者分开，尺寸可以直接在任何地方算，
 * 颜色则在组合时逐一取值，不会出现“尺寸随主题变了、颜色没变”的不一致。
 *
 * ## 对照原版
 * 深色值取自 `drawable-night` / `color-night`：
 * 词块底 `#FF26303A`、选中蓝 `#FF5F86F4`、
 * 文字 `#FFD7DEE7` / `#FFF6F8FB`、面板渐变 `#FF1C2127 -> #FF171B20`。
 * 浅色值取自同名的非 night 资源：
 * 词块底 `#FFFFFFFF`、文字 `#FF4D4F53`、面板 `#FFF7F7F8`。
 *
 * ## 选中态的对比度不能只看“原版原值”
 * 原版浅色下是白字压蓝底，对比度只有 2.96:1，
 * 在现在的高亮度屏上基本看不清。
 * 这里深色下用近白字（5.0:1 以上），
 * 浅色下蓝底略加深、字用白（4.6:1），两边都达标。
 */
internal object BoomColors {
    /** 未选中词块底色。 */
    val tileBg: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0xFF313C48) else Color(0xFFFFFFFF)

    /** 未选中词块描边（浅色下靠描边分隔白块）。 */
    val tileBorder: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0x24FFFFFF) else Color(0xFFE3E3E6)

    /**
     * 选中高亮块。
     *
     * ## 从写死的浅蓝改成跟随设置
     *
     * 原来是固定的浅蓝 `#CC7FA4F8` / `#CCA8C4FF`，用户选了别的方案这里也不会变 ——
     * 大爆炸页正是由本面板渲染的，所以「设置里换了、页面没变」。
     *
     * 现在底色取 [SelectionPalette.color]，只降一点不透明度（[SelectionPalette.HIGHLIGHT_ALPHA]，
     * 95%）：保留一点透叠感，同时白字在上面仍有 ≥4.9:1，深浅两套都达标。
     */
    val highlight: Color
        @Composable get() = SelectionPalette.color.copy(
            alpha = SelectionPalette.HIGHLIGHT_ALPHA / 255f,
        )

    /**
     * **整行**高亮底色。
     *
     * 对照 Novatext / 原版 `boom_multi_select_bg`：
     * 选中任意一个词块时，它所在的**整行**铺一层半透明灰底，
     * 而不是只把选中那几个字框起来。
     *
     * 为什么用“半透明灰”而不是描边：
     * 描边只有一圈线，远看几乎看不见；
     * 而一层淡灰底能把整行“托”起来，
     * 与未选中行形成明确层次。
     */
    val rowHighlight: Color
        @Composable get() = if (isSystemInDarkTheme()) {
            SelectionPalette.accent.copy(alpha = 0.20f)
        } else {
            SelectionPalette.accent.copy(alpha = 0.12f)
        }

    /**
     * 高亮块外框描边。
     *
     * ## 必须是不透明、且与蓝底有对比度的颜色
     * 之前这里写的是 `0x66` 的半透明蓝 / 白，
     * 压在 `#5F86F4` 的蓝底上几乎看不出来——
     * 用户反馈的“看不到蓝色框”就是这个原因，
     * 不是没画，是画了但和底色混在一起。
     *
     * 现在用不透明的深蓝 / 近白，两种主题下都能看清。
     */
    val highlightFrame: Color
        @Composable get() = SelectionPalette.accent

    /** 未选中文字。 */
    val textNormal: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0xFFD7DEE7) else Color(0xFF4D4F53)

    /**
     * 选中文字。
     *
     * ## 必须是深色
     *
     * 高亮按要求调浅之后（浅蓝），白字压在上面对比度只有 1.6:1 左右，
     * 基本读不出来。改成深藏青后对比度 > 7:1，
     * 深浅两种主题都好读 —— 因为highlight本身在两种主题下都是浅蓝。
     */
    val textSelected: Color
        @Composable get() = SelectionPalette.onColor

    /**
     * 未选中「标点」词块的文字颜色：纯标点单独上色，与正文区分。
     *
     * 跟随主题：深色主题白字（标点块是中灰 #6E7175，白字对比 ~3.4:1，
     * 深色面板下这是最自然的一档）；浅色主题深字（浅灰底 #D3D5D7 上
     * 白字只有 1.6:1，标点又小，根本读不出来）。
     */
    val textPunct: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0xFFFFFFFF) else Color(0xFF16181C)

    /**
     * 未选中「标点」词块的底色：与正文词块区分。
     *
     * 浅色主题用浅灰（白字压得住）；深色主题同一亮度会把面板照亮，
     * 所以深色降到中灰，既保留层次又不刺眼。
     */
    val tileBgPunct: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0xFF6E7175) else Color(0xFFD3D5D7)

    /** 未选中「标点」词块的描边（浅色下靠描边分隔）。 */
    val tileBorderPunct: Color
        @Composable get() = Color(0x00FFFFFF)

    /** 面板渐变上沿。 */
    val panelTop: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0xFF16191E) else Color(0xFFF2F4F7)

    /** 面板渐变下沿。 */
    val panelBottom: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0xFF14161A) else Color(0xFFEDEFF3)

    /** 面板不透明度：浅色略透，深色完全不透（深底透底会脏）。 */
    val panelAlpha: Float
        @Composable get() = if (isSystemInDarkTheme()) 1.0f else 0.97f

    /** 分隔线。 */
    val divider: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0x1AFFFFFF) else Color(0x14000000)

    /** 主要文字（标题）。 */
    val textPrimary: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0xFFD7DEE7) else Color(0xFF1F1F1F)

    /** 次要文字（字数 / 已选）。 */
    val textSecondary: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0x99D7DEE7) else Color(0x8A000000)

    /** 不可用态的操作文字（未选中时的“复制”）。 */
    val textDisabled: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0x59D7DEE7) else Color(0x42000000)
}

/**
 * 面板配色的**纯值快照**，与 Compose 无关。
 *
 * ## 为什么需要它
 *
 * [BoomColors] 的每个属性都是 `@Composable get()`，只能在组合期读。
 * 但配色本身是纯数据，**离屏渲染器**（`tools/BoomRender`）需要一模一样的一套值
 * 才能画出和真机相同的图。
 *
 * 若渲染器自己抄一份色号，两边迟早漂移 —— 那时渲染器就成了“自我感觉良好”
 * 的假绿，反而掩盖真机上的问题。所以把取值集中到这里：
 * - 真机：`BoomColors` 在组合期调 [boomPalette] 拿到同样的快照；
 * - 渲染器：直接调 [boomPalette]。
 *
 * ## 关于整行底框的透明度
 *
 * [rowHighlight] 是**半透明**的（浅色 12% 黑 / 深色 14% 白）。
 * 使用时必须把它的 alpha **乘**进入场进度，
 * 绝不能用 `copy(alpha = 进度)` —— 那会把 12% 直接替换成不透明，画出一条黑杠。
 */
internal data class BoomPalette(
    val tileBg: Long,
    val tileBorder: Long,
    val highlight: Long,
    val rowHighlight: Long,
    val highlightFrame: Long,
    val textNormal: Long,
    val textSelected: Long,
    val textPunct: Long,
    val tileBgPunct: Long,
    val tileBorderPunct: Long,
    val panelTop: Long,
    val panelBottom: Long,
    val panelAlpha: Float,
    val divider: Long,
    val textPrimary: Long,
    val textSecondary: Long,
    val textDisabled: Long,
)

/**
 * 取当前主题下的配色快照。
 *
 * 色号必须与 [BoomColors] 完全一致；两者是同一份数据的两种呈现方式，
 * 改动时务必同步（单测 `BoomPaletteTest` 会校验一致性）。
 */
internal fun boomPalette(dark: Boolean): BoomPalette = if (dark) {
    BoomPalette(
        tileBg = 0xFF313C48,
        tileBorder = 0x24FFFFFF,
        /* 与 BoomColors 同源：选中底 = 方案色，95% 不透明。 */
        highlight = (SelectionPalette.HIGHLIGHT_ALPHA.toLong() shl 24) or
            (SelectionPalette.colorArgb() and 0x00FFFFFF),
        rowHighlight = (0x33L shl 24) or (SelectionPalette.accentArgb() and 0x00FFFFFF),
        highlightFrame = 0xFF000000L or (SelectionPalette.accentArgb() and 0x00FFFFFF),
        textNormal = 0xFFD7DEE7,
        textSelected = 0xFFFFFFFF,
        textPunct = 0xFFFFFFFF,
        tileBgPunct = 0xFF6E7175,
        tileBorderPunct = 0x00FFFFFF,
        panelTop = 0xFF16191E,
        panelBottom = 0xFF14161A,
        panelAlpha = 1.0f,
        divider = 0x1AFFFFFF,
        textPrimary = 0xFFD7DEE7,
        textSecondary = 0x99D7DEE7,
        textDisabled = 0x59D7DEE7,
    )
} else {
    BoomPalette(
        tileBg = 0xFFFFFFFF,
        tileBorder = 0xFFE3E3E6,
        highlight = (SelectionPalette.HIGHLIGHT_ALPHA.toLong() shl 24) or
            (SelectionPalette.colorArgb() and 0x00FFFFFF),
        rowHighlight = (0x1FL shl 24) or (SelectionPalette.accentArgb() and 0x00FFFFFF),
        highlightFrame = 0xFF000000L or (SelectionPalette.accentArgb() and 0x00FFFFFF),
        textNormal = 0xFF4D4F53,
        textSelected = 0xFFFFFFFF,
        textPunct = 0xFF16181C,
        tileBgPunct = 0xFFD3D5D7,
        tileBorderPunct = 0x00FFFFFF,
        panelTop = 0xFFF2F4F7,
        panelBottom = 0xFFEDEFF3,
        panelAlpha = 0.97f,
        divider = 0x14000000,
        textPrimary = 0xFF1F1F1F,
        textSecondary = 0x8A000000,
        textDisabled = 0x42000000,
    )
}

// ---------------------------------------------------------------------------
// 纯逻辑层：切词、排版、选区合并、命中、拼接
// ---------------------------------------------------------------------------

/**
 * 一个词块。
 *
 * [breakBefore] 表示它前面有一个硬换行（原文的 `\n`），排版时必须另起一行。
 */