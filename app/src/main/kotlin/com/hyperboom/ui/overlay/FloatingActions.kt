package com.hyperboom.ui.overlay

import com.hyperboom.core.SelectionPalette
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hyperboom.toolbox.Extraction
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 选中后浮在选区上方的一排功能键。
 *
 * ============================ 为什么不再用原版 png ============================
 *
 * 原版 `bigbang_btn_*` 是「深灰→黑」的**垂直渐变**圆底（114×114，中心 #262626、
 * 上缘 #3E3E3E）。放在浅色面板上，肉眼几乎就是一整块纯黑，看不出渐变；
 * 但浮层在深色模式下底色是纯黑，那点渐变立刻显形，圆底边上多出一圈亮边 ——
 * 这就是用户说的「深色模式下带一点拟物，浅色下是纯黑」。
 *
 * 同一套素材在不同底色上呈现两种观感，靠调资源是修不掉的，
 * 所以这里**全部改成代码画**：纯黑圆底 + 白色矢量图标，不带渐变、
 * 不带投影、不随明暗切换。两种主题下是同一张“素材”。
 *
 * 图标本身也用 [BoomIcon] 重画，粗细、留白、视觉重心统一，
 * 不再是五张来源不同、比例各异的位图。
 */
/** 功能键圆底直径。 */
internal val TOOLBAR_KEY_SIZE = 36.dp

/** 圆底里的图标直径。 */
private val KEY_ICON_SIZE = 19.dp

/** 键间距。 */
private val KEY_GAP = 10.dp

/** 纯黑圆底 —— 明暗两套主题共用，不做任何区分。 */
private val KEY_CHIP = Color(0xFF000000)

/** 按下态：同一个黑，只是稍微提亮一点，仍然是纯色，没有渐变。 */
private val KEY_CHIP_PRESSED = Color(0xFF262626)

/**
 * 「分词」激活态：纯色填充。
 *
 * 颜色跟随 [SelectionPalette] 的强调色 —— 它与大爆炸选中色是同一件事的两个表现，
 * 写死成蓝色会出现「面板已经换成青瓷、工具条按钮还是蓝的」这种割裂。
 */

/**
 * 12% 白描边。
 *
 * 唯一的作用是让纯黑圆底在**纯黑面板**上仍然有边界 —— 两种模式下画的是
 * 同一圈描边，浅色下它落在黑底与白底之间几乎不可见，
 * 所以不会造成“深浅两套素材”的观感差异。
 */
private val KEY_EDGE = Color(0x1FFFFFFF)

/** 图标颜色。 */
private val KEY_ICON = Color(0xFFFFFFFF)

/** 工具条整体高度，供面板定位时算“半压背景”。 */
internal val TOOLBAR_HEIGHT_NOW = TOOLBAR_KEY_SIZE

/**
 * 工具条在「灰底上方 / 下方」之间切换的**滞回带**（dp）。
 *
 * ## 为什么需要滞回
 * 判据是 `aboveY - 安全边 >= 0`。滚动时选区上沿逐帧经过这条临界线，
 * 只要有一点浮点抖动或半像素取整，工具栏就会在
 * 「骑在上沿」和「骑在下沿」之间**来回跳** ——
 * 观感上就是整排按钮突然蹿到文字下方、再蹿回来，抖得很明显。
 *
 * 越过临界后必须再往里走这么多 dp 才允许翻转，抖动就被吃掉了。
 */
internal val BAR_SIDE_HYSTERESIS_DP = 10.dp

@Composable
internal fun FloatingActionRow(
    onSearch: () -> Unit,
    onDict: () -> Unit,
    onTranslate: () -> Unit,
    onSplit: () -> Unit,
    /**
     * 「分词」按钮是否处于**已激活**状态（当前选区已经被斩成单字）。
     */
    splitActive: Boolean = false,
    onShare: () -> Unit,
    onCopy: () -> Unit,
    /** 复制按钮中心（根坐标系 px），用于让词块克隆准确地飞向它。 */
    onCopyCenterMeasured: (androidx.compose.ui.geometry.Offset) -> Unit = {},
) {
    /*
     * 上排：搜索 / 词典 / 翻译（联网）/ 分词 —— 右侧是分享 / 复制。
     *
     * ## 「更多」和「提取」键都已经删掉
     * 「更多」原本是一层面板（地图、拨号、日程、打开应用、保存…），
     * 现在由面板本身按内容直接给出入口，不用再翻一层。
     *
     * 「提取」键（最左边那个）也删了：它要用户先点一下才弹出胶囊列，
     * 多一次点击、而且识别不到内容时点了没反应（"有响应动画但点不开"）。
     * 现在改成**识别到内容就直接把胶囊列画出来**，见 TextPanel 里的
     * extractKinds 判定 —— 不需要任何按键。
     */
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 窄屏只滚动左侧工具，不压缩按钮或挤掉右侧分享 / 复制。
        Row(
            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(KEY_GAP),
        ) {
            FlatKey(BoomIconKind.SEARCH, "搜索", onSearch)
            FlatKey(BoomIconKind.DICT, "词典", onDict)
            FlatKey(
                kind = BoomIconKind.DICT,
                label = "翻译（联网翻译，发送所选文本）",
                onClick = onTranslate,
                textLabel = "译",
                textSizeSp = 17,
            )
            /*
             * 分词：菜刀图标。
             *
             * 语义上是"把词斩成单字"，用户给的是菜刀的参考图，
             * 所以用 [BoomIconKind.CLEAVER] 而不是剪刀。
             */
            FlatKey(BoomIconKind.CLEAVER, "分词", onSplit, active = splitActive)
        }
        Spacer(Modifier.width(KEY_GAP))
        Row(horizontalArrangement = Arrangement.spacedBy(KEY_GAP)) {
            FlatKey(BoomIconKind.SHARE, "分享", onShare)
            /*
             * 复制键**只有这一个，位置不变**。
             *
             * 语义由调用方决定：有选中就复制选中的，没选中就复制全文。
             */
            CopyKey(onClick = onCopy, onCenterMeasured = onCopyCenterMeasured)
        }
    }
}

/** 单颗提取胶囊的宽度（dp），层内绘制与预览页共用。 */
/*
 * 胶囊宽度。
 *
 * ## 为什么收窄到 88dp
 * 现在三颗是**横排**（见 ExtractMenuInline），并排要塞进一行：
 *   3 × 88dp + 2 × 8dp = 280dp
 * 用户设备内容区约 370dp，横排后仍有余量。
 * 之前 132dp 竖排时，一颗就占 35% 屏宽，右侧根本放不下，
 * 被夹到中间 —— 那是"永远显示在屏幕中间"的直接原因。
 */
internal val BUBBLE_WIDTH_DP = 104.dp

/** 单颗提取胶囊的高度（dp）。 */
internal val BUBBLE_HEIGHT_DP = 36.dp

/** 胶囊之间的竖直间距（dp）。 */
internal val BUBBLE_GAP_DP = 8.dp

/** 三颗胶囊的设计总高（dp）：3 × 36 + 2 × 8。 */
internal val BUBBLE_TOTAL_HEIGHT_DP = BUBBLE_HEIGHT_DP * 3f + BUBBLE_GAP_DP * 2f

/** 胶囊列整体相对底框左沿的额外左移量（补偿圆角内缩，让视觉左沿对齐）。 */
internal val EXTRACT_ALIGN_SHIFT_DP = 2.dp

/** 胶囊列底边与工具条上沿之间留的空隙。 */
internal val EXTRACT_GAP_ABOVE_TOOLBAR_DP = 10.dp

/**
 * 「提取」胶囊列 —— **层内绘制版**，不用 Popup。
 *
 * ## 为什么弃用 Popup（这是"永远显示在屏幕中间"的根因）
 * Popup 是独立窗口，坐标空间是**屏幕窗口**；而面板跑在悬浮窗里，
 * `boundsInRoot()` 给的是 **Compose 根**坐标。两者之间还夹着
 * 系统给悬浮窗的位置偏移，不是同一个空间。
 * 于是 provider 里算得再准，落点也永远偏 ——
 * 用户看到的就是"不管选哪段文字，胶囊都出现在屏幕中间偏左或偏右"。
 *
 * 改成直接叠在父 Box 里用 offset 画：偏移量由调用方用
 * `底框矩形 - contentOrigin` 算好，是**同一坐标系内的减法**。
 * 上排工具条一直用这套定位，所以它从来没偏过。
 *
 * @param offsetX 胶囊列左边界（本层局部坐标 px）
 * @param offsetY 胶囊列上边界（本层局部坐标 px）
 */
@Composable
internal fun ExtractMenuInline(
    text: String,
    offsetX: Float,
    offsetY: Float,
    onClose: () -> Unit,
) {
    var sheetKind by remember { mutableStateOf<Int?>(null) }

    /*
     * ## 只显示"真的识别到了东西"的胶囊
     *
     * 之前三颗全画，没内容的画成灰色。用户的要求是：
     * **识别到哪个功能，才显示哪颗胶囊**，没识别到的干脆不出现。
     *
     * 理由不只是美观：
     * 灰胶囊仍然可点，点了会打开一个空的结果面板，
     * 用户的实际反馈是"有响应动画但点不开"——看起来像坏了。
     *
     * 过滤后如果一颗都不剩，整列不渲染（高度为 0，不占位、不吃点击）。
     * 入口那一侧也已经把「提取」键 disable 了，正常情况下到不了这里。
     */
    val available = remember(text) {
        Extraction.ALL.reversed().filter { Extraction.count(it, text) > 0 }
    }
    if (available.isEmpty()) return

    /*
     * 竖排：胶囊自下而上依次排列。
     *
     * 用户明确要求竖排（红框标注的区域正好是一列的高度）。
     */
    Column(
        modifier = Modifier
            .offset { IntOffset(offsetX.toInt(), offsetY.toInt()) }
            .width(BUBBLE_WIDTH_DP),
        verticalArrangement = Arrangement.spacedBy(BUBBLE_GAP_DP),
    ) {
        /*
         * 从下往上排：`reversed()` 让「链接」落在最下面，
         * 最靠近底框下沿，符合"从底框边上长出来"的观感。
         * 过滤之后仍然保持这个相对顺序。
         */
        available.forEachIndexed { drawIndex, kind ->
            val n = remember(text, kind) { Extraction.count(kind, text) }
            val enabled = n > 0

            val p = remember { androidx.compose.animation.core.Animatable(0f) }
            androidx.compose.runtime.LaunchedEffect(Unit) {
                kotlinx.coroutines.delay(drawIndex * 45L)
                p.animateTo(
                    targetValue = 1f,
                    animationSpec = androidx.compose.animation.core.spring(
                        dampingRatio = 0.5f,
                        stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow,
                    ),
                )
            }

            val v = p.value
            ExtractBubble(
                kind = kind,
                text = text,
                count = n,
                enabled = enabled,
                modifier = Modifier
                    .offset(y = ((1f - v) * 26f).dp)
                    .alpha(v.coerceIn(0f, 1f))
                    .scale(0.6f + 0.4f * v),
                onClick = {
                    onClose()
                    sheetKind = kind
                },
            )
        }
    }

    /*
     * 结果面板用 Dialog：自带独立窗口且占满屏幕，
     * 不依赖父布局尺寸，也不会被裁。这里只放结果，不放定位。
     */
    sheetKind?.let { kind ->
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { sheetKind = null },
            properties = androidx.compose.ui.window.DialogProperties(
                usePlatformDefaultWidth = false,
            ),
        ) {
            ExtractResultSheet(kind = kind, text = text, onDismiss = { sheetKind = null })
        }
    }
}

/**
 * 一颗提取胶囊：图标 + 名称 + 条数。
 *
 * ## 为什么是"胶囊"而不是方卡片
 * 它浮在文字旁边，形状必须轻。方角卡片看起来像面板的一部分，
 * 胶囊则明确是"临时挂上去的东西"，和圆形的工具条按键也是同一套语言。
 */
@Composable
private fun ExtractBubble(
    kind: Int,
    text: String,
    count: Int,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()

    Row(
        modifier = modifier
            .width(BUBBLE_WIDTH_DP)
            .height(BUBBLE_HEIGHT_DP)
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(18.dp))
            .background(if (pressed) Color(0xFF2E2E2E) else Color(0xF21A1A1A))
            .border(1.dp, Color(0x1FFFFFFF), androidx.compose.foundation.shape.RoundedCornerShape(18.dp))
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(start = 11.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BoomIcon(
            kind = when (kind) {
                Extraction.URLS -> BoomIconKind.LINK
                Extraction.EMAILS -> BoomIconKind.MAIL
                else -> BoomIconKind.PHONE
            },
            tint = Color.White.copy(alpha = if (enabled) 1f else 0.4f),
            modifier = Modifier.size(15.dp),
        )
        Spacer(Modifier.width(8.dp))
        BasicText(
            text = when (kind) {
                Extraction.URLS -> "链接"
                Extraction.EMAILS -> "邮箱"
                else -> "电话"
            },
            style = androidx.compose.ui.text.TextStyle(
                color = Color.White.copy(alpha = if (enabled) 1f else 0.45f),
                fontSize = 13.sp,
            ),
            maxLines = 1,
        )
        /* 名称之后把条数圆牌推到最右侧（宽度已固定，weight 才有意义）。 */
        Spacer(Modifier.weight(1f))
        /*
         * 条数做成小圆牌：0 条时显示"—"。
         * 不做成灰字，是因为浮在文字上时灰字容易和背景糊在一起。
         */
        Box(
            modifier = Modifier
                .size(18.dp)
                .clip(CircleShape)
                .background(
                    if (enabled) Color(0x33, 0x7F, 0xB2, 0xFF) else Color(0x1AFFFFFF),
                ),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                text = if (count > 0) count.toString() else "—",
                style = androidx.compose.ui.text.TextStyle(
                    color = if (enabled) Color(0xFF9FC4FF) else Color(0x66FFFFFF),
                    fontSize = 10.sp,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                ),
                maxLines = 1,
            )
        }
    }
}

@Composable
internal fun FloatingExtractRow(
    /**
     * 要提取的文本：优先用当前选中的部分；
     * 没有选中时用整段文字（想"从整段里找链接"时不必先全选）。
     */
    text: String,
    /** 是否有选中 —— 决定中间的取消叉出不出现。 */
    hasSelection: Boolean,
    /** 右侧的按键（按内容命中，见 SmartActions.bottomKeys）。 */
    keys: List<BottomKey>,
    /** 点了哪个提取键。参数是 `Extraction.URLS / EMAILS / PHONES`。 */
    onExtract: (Int) -> Unit,
    /** 点了哪个动作键。参数是 BottomKey.kind 对应的 [SmartActions] 动作。 */
    onAction: (BottomKey) -> Unit,
    onCancelSelection: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        /* 左：链接 + 邮箱 */
        Row(horizontalArrangement = Arrangement.spacedBy(KEY_GAP)) {
            FlatKey(
                kind = BoomIconKind.LINK,
                label = Extraction.label(Extraction.URLS),
                enabled = Extraction.count(Extraction.URLS, text) > 0,
                onClick = { onExtract(Extraction.URLS) },
            )
            FlatKey(
                kind = BoomIconKind.MAIL,
                label = Extraction.label(Extraction.EMAILS),
                enabled = Extraction.count(Extraction.EMAILS, text) > 0,
                onClick = { onExtract(Extraction.EMAILS) },
            )
        }

        /*
         * 中：取消选择。
         * 用 weight 吃掉剩余空间并居中 —— 与两侧键的数量无关，
         * 永远停在整栏正中间（不随右边多了几个键而漂）。
         */
        Box(
            modifier = Modifier.weight(1f).fillMaxHeight(),
            contentAlignment = Alignment.Center,
        ) {
            if (hasSelection) {
                CancelSelectionButton(onClick = onCancelSelection)
            }
        }

        /* 右：电话（固定）+ 按内容命中的动作键 */
        Row(horizontalArrangement = Arrangement.spacedBy(KEY_GAP)) {
            FlatKey(
                kind = BoomIconKind.PHONE,
                label = Extraction.label(Extraction.PHONES),
                enabled = Extraction.count(Extraction.PHONES, text) > 0,
                onClick = { onExtract(Extraction.PHONES) },
            )
            keys.forEach { key ->
                FlatKey(
                    kind = key.icon,
                    label = key.label,
                    onClick = { onAction(key) },
                )
            }
        }
    }
}

/**
 * 一个功能键：纯黑圆底 + 白色图标。
 *
 * 只有三种视觉状态，全部是**纯色填充**：
 * 正常（黑）、按下（略亮的黑）、激活（主题蓝）。
 * [enabled] 为 false 时整体降透明度（键还在，只是明确"这段文字里没有"）。
 */
@Composable
private fun FlatKey(
    kind: Int,
    label: String,
    onClick: () -> Unit,
    active: Boolean = false,
    enabled: Boolean = true,
    textLabel: String? = null,
    /**
     * textLabel 的字号。
     *
     * 多字标签（旧版「翻译\n联网」）用 10sp 排两行；单字标签（现在的「译」）
     * 必须放大到接近图标尺寸，否则在一圈纯黑里小得几乎看不见。
     */
    textSizeSp: Int = 10,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    /* 组合期读一次方案强调色（SelectionPalette 是 Compose state，改设置会立刻重组）。 */
    val activeChipColor = SelectionPalette.accent
    Box(
        modifier = Modifier
            .size(TOOLBAR_KEY_SIZE)
            .clip(CircleShape)
            .background(
                when {
                    active -> activeChipColor
                    pressed -> KEY_CHIP_PRESSED
                    else -> KEY_CHIP
                },
            )
            .border(
                width = 1.dp,
                color = if (active) Color.Transparent else KEY_EDGE,
                shape = CircleShape,
            )
            .alpha(if (enabled) 1f else 0.38f)
            .semantics { contentDescription = label }
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (textLabel != null) {
            BasicText(
                text = textLabel,
                style = androidx.compose.ui.text.TextStyle(
                    color = KEY_ICON,
                    fontSize = textSizeSp.sp,
                    lineHeight = (textSizeSp + 2).sp,
                    textAlign = TextAlign.Center,
                ),
                modifier = Modifier.scale(if (pressed) 0.92f else 1f),
                maxLines = 2,
            )
        } else if (kind == BoomIconKind.CLEAVER) {
            /*
             * 菜刀用素材图，不手画。
             *
             * 用户给的参考图是「深色菜刀 + 一圈外环」，要求只用菜刀、并且放大一点。
             * 所以抠图时用连通域把外环单独去掉（外环面积 193944，菜刀 124757），
             * 只留菜刀本体，四周留 4% 边距居中，存成 `ic_cleaver.png`。
             *
             * 尺寸比其它图标大 3dp：菜刀是实心块面，同样 19dp 会显得比
             * 旁边描边图标小一圈，视觉上"缩进圆键里"。22dp 才对得上。
             *
             * `ColorFilter.tint` 把它染成 KEY_ICON（白色），
             * 与旁边描边图标同色 —— 素材本身是黑色，不染的话
             * 在黑底圆键上根本看不见。
             */
            androidx.compose.foundation.Image(
                painter = androidx.compose.ui.res.painterResource(
                    id = com.hyperboom.R.drawable.ic_cleaver,
                ),
                contentDescription = null,
                colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(KEY_ICON),
                modifier = Modifier
                    .size(KEY_ICON_SIZE + 3.dp)
                    .scale(if (pressed) 0.92f else 1f),
                contentScale = androidx.compose.ui.layout.ContentScale.Fit,
            )
        } else {
            BoomIcon(
                kind = kind,
                tint = KEY_ICON,
                modifier = Modifier
                    .size(KEY_ICON_SIZE)
                    .scale(if (pressed) 0.92f else 1f),
            )
        }
    }
}

/**
 * 复制键。
 *
 * ## 动画为什么重画了
 * 原版那 49 帧位图（`copy0001..0024`）是**白色圆底**的：
 * 帧里圆心是 #FCFCFC，图标是灰色 —— 放在现在的黑色功能键里，
 * 按下瞬间会先白闪一下，和前后的黑键完全不搭。
 *
 * 所以保留“门张开 → 停顿 → 再关上”的**节奏**（170ms / 60ms / 170ms，
 * 与原版 49 帧 × 8ms 的总时长基本一致），但用矢量重画：
 * 图标淡出，白色“门缝”从中缝张开再合上，全程都是同一个纯黑圆底。
 */
@Composable
private fun CopyKey(
    onClick: () -> Unit,
    onCenterMeasured: (Offset) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val mouth = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()

    Box(
        modifier = Modifier
            .size(TOOLBAR_KEY_SIZE)
            .clip(CircleShape)
            .background(if (pressed) KEY_CHIP_PRESSED else KEY_CHIP)
            .border(1.dp, KEY_EDGE, CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = {
                    scope.launch {
                        mouth.snapTo(0f)
                        mouth.animateTo(1f, tween(170, easing = FastOutSlowInEasing))
                        delay(60L)
                        mouth.animateTo(0f, tween(170, easing = FastOutSlowInEasing))
                    }
                    onClick()
                },
            )
            .onGloballyPositioned { coords ->
                val b = coords.boundsInRoot()
                /* 上报中心点：文字飞行动画的目标就是这里。 */
                onCenterMeasured(Offset(b.center.x, b.center.y))
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(KEY_ICON_SIZE)) {
            val w = size.width
            val h = size.height
            val p = mouth.value
            /*
             * 图标随“门”张开而淡出：p=0 时是完整的复制图标，
             * p 超过 0.6 之后基本看不见了。
             */
            val iconAlpha = (1f - p / 0.6f).coerceIn(0f, 1f)
            if (iconAlpha > 0.01f) {
                val tint = KEY_ICON.copy(alpha = iconAlpha)
                val stroke = Stroke(width = 1.9.dp.toPx())
                /* 两个错位的方框 —— 就是“复制”的形状。 */
                drawRect(
                    color = tint,
                    topLeft = Offset(w * 0.18f, h * 0.18f),
                    size = Size(w * 0.44f, h * 0.44f),
                    style = stroke,
                )
                drawRect(
                    color = tint,
                    topLeft = Offset(w * 0.38f, h * 0.38f),
                    size = Size(w * 0.44f, h * 0.44f),
                    style = stroke,
                )
            }
            if (p > 0.01f) {
                /* “门缝”：白色圆角块从中缝向上下张开。 */
                val mouthH = h * (0.08f + 0.74f * p)
                drawRoundRect(
                    color = KEY_ICON.copy(alpha = 0.94f),
                    topLeft = Offset(w * 0.18f, (h - mouthH) / 2f),
                    size = Size(w * 0.64f, mouthH),
                    cornerRadius = CornerRadius(w * 0.10f, w * 0.10f),
                )
            }
        }
    }
}

/**
 * 取消选择（清空选中）按钮。
 *
 * 用户要求：放在面板**下沿正中**、而不是挤在顶部工具条最右边；
 * 外观和其它功能键完全一致 —— 纯黑圆底 + 白色叉。
 *
 * 之前用的是 `boom_cancel.png`：那是一张半透明、偏蓝的深色圆底，
 * 和其它键摆在一起明显不是一套东西，所以这里同样改成矢量重画。
 */
@Composable
internal fun CancelSelectionButton(onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        modifier = Modifier
            .size(TOOLBAR_KEY_SIZE)
            .clip(CircleShape)
            .background(if (pressed) KEY_CHIP_PRESSED else KEY_CHIP)
            .border(1.dp, KEY_EDGE, CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        BoomIcon(
            kind = BoomIconKind.CLOSE,
            tint = KEY_ICON,
            modifier = Modifier
                .size(KEY_ICON_SIZE)
                .scale(if (pressed) 0.9f else 1f),
        )
    }
}


/**
 * 标题栏右侧「复制全部」键。
 *
 * ## 为什么放在这个文件
 * 它要复用与工具栏复制键**完全相同**的吞入动画，
 * 而动画所需的那套 import（Animatable / collectIsPressedAsState /
 * onGloballyPositioned 等）在这个文件里已经齐全。
 *
 * ## 与工具栏那个键的差别
 * - 不画底色（标题栏里其它图标也没有背景）；
 * - 尺寸更小（跟着标题栏走）；
 * - 但**动画节奏完全一致**，并且同样上报中心点，
 *   这样飞入动画才知道该飞向哪个键。
 */
@Composable
internal fun HeaderCopyAction(
    onClick: () -> Unit,
    trigger: Int,
    onCenterMeasured: (Offset) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val mouth = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()

    suspend fun play() {
        mouth.snapTo(0f)
        mouth.animateTo(1f, tween(170, easing = androidx.compose.animation.core.FastOutSlowInEasing))
        delay(60L)
        mouth.animateTo(0f, tween(170, easing = androidx.compose.animation.core.FastOutSlowInEasing))
    }

    /* 外部触发（每次复制 +1）也播一次，保证两条路径都有反馈。 */
    androidx.compose.runtime.LaunchedEffect(trigger) {
        if (trigger > 0) play()
    }

    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = {
                    scope.launch { play() }
                    onClick()
                },
            )
            .onGloballyPositioned { coords ->
                val b = coords.boundsInRoot()
                onCenterMeasured(Offset(b.center.x, b.center.y))
            },
        contentAlignment = Alignment.Center,
    ) {
        /* PanelColors 是 @Composable 属性，不能在 draw lambda 里读，先取出来。 */
        val iconColor = PanelColors.primaryText
        androidx.compose.foundation.Canvas(modifier = Modifier.size(20.dp)) {
            val w = size.width
            val h = size.height
            val p = mouth.value
            val iconAlpha = (1f - p / 0.6f).coerceIn(0f, 1f)
            if (iconAlpha > 0.01f) {
                val tint = iconColor.copy(alpha = iconAlpha)
                val stroke = androidx.compose.ui.graphics.drawscope.Stroke(
                    width = 1.7.dp.toPx(),
                )
                /* 两个错位方框 = 复制图标。 */
                drawRect(
                    color = tint,
                    topLeft = Offset(w * 0.18f, h * 0.18f),
                    size = androidx.compose.ui.geometry.Size(w * 0.44f, h * 0.44f),
                    style = stroke,
                )
                drawRect(
                    color = tint,
                    topLeft = Offset(w * 0.38f, h * 0.38f),
                    size = androidx.compose.ui.geometry.Size(w * 0.44f, h * 0.44f),
                    style = stroke,
                )
            }
            if (p > 0.01f) {
                val mouthH = h * (0.08f + 0.74f * p)
                drawRoundRect(
                    color = iconColor.copy(alpha = 0.94f),
                    topLeft = Offset(w * 0.18f, (h - mouthH) / 2f),
                    size = androidx.compose.ui.geometry.Size(w * 0.64f, mouthH),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.10f, w * 0.10f),
                )
            }
        }
    }
}
