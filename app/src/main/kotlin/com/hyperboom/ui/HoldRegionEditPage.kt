package com.hyperboom.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hyperboom.core.HoldRegionGuard
import com.hyperboom.service.BoomRunService
import kotlin.math.roundToInt

/*
 * 三个可勾选的区域：底部一条、左右各一条。
 *
 * 只有这三种形状，因为实际要放过的控件就这几类：
 * 聊天软件底部的「按住说话」、视频软件边缘的长按控件。
 * 不做任意拖框 —— 那需要一个真正的拖拽编辑器，收益远不如此。
 */
private const val MIN_BOTTOM_WIDTH = 0.10f
private const val MIN_BOTTOM_HEIGHT = 0.02f
private const val MIN_SIDE_WIDTH = 0.01f
private const val MAX_SIDE_WIDTH = 0.40f

/** 整体位移的上限（相对屏幕宽/高）。±30% 够把一条底栏挪到屏幕中部。 */
private const val SHIFT_LIMIT = 0.30f

/* 白屏是刻意的：这块区域要跟真实屏幕一一对应，深色主题下反而看不清边界。 */
private val Ink = Color(0xFF111111)
private val InkSoft = Color(0xFF8A8A8E)
private val Track = Color(0xFFE9E9EC)
private val ScreenMock = Color(0xFFF3F4F6)
private val ScreenMockEdge = Color(0xFFE3E4E8)
private val Unchecked = Color(0xFFC9C9CF)
private val Danger = Color(0xFFE03B3B)

/**
 * 区域规避的编辑页。
 *
 * 一片白底，中间是屏幕比例的预览；勾上哪个边，预览里就画出那块红色。
 */
@Composable
fun HoldRegionEditPage(
    settings: AppSettings,
    packageName: String,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current

    /* 同一个应用可以有多条规则（底部一条 + 左右各一条），先按形状拆开。 */
    val existing = remember(packageName) {
        settings.holdRegionRules.filter {
            it.packageName.equals(packageName, ignoreCase = true)
        }
    }
    val existingBottom = remember(existing) {
        existing.firstOrNull { it.top > 0.001f }
    }
    val existingSide = remember(existing) {
        existing.firstOrNull { it.top <= 0.001f && it.bottom >= 0.999f }
    }

    var bottomOn by remember(packageName) { mutableStateOf(existingBottom != null) }
    var sideOn by remember(packageName) { mutableStateOf(existingSide != null) }

    var bottomWidth by remember(packageName) {
        mutableFloatStateOf(
            existingBottom?.let { (it.right - it.left).coerceIn(MIN_BOTTOM_WIDTH, 1f) } ?: 1f,
        )
    }
    var bottomHeight by remember(packageName) {
        mutableFloatStateOf(
            existingBottom?.let { (it.bottom - it.top).coerceIn(MIN_BOTTOM_HEIGHT, 1f) }
                ?: if (packageName == "com.tencent.mm") 0.12f else 0.16f,
        )
    }
    var sideWidth by remember(packageName) {
        mutableFloatStateOf(
            existingSide?.let { (it.right - it.left).coerceIn(MIN_SIDE_WIDTH, MAX_SIDE_WIDTH) }
                ?: 0.06f,
        )
    }

    /*
     * 整体位移（相对屏幕宽/高的比例）。
     *
     * 勾选的两块区域作为一个**整体**平移：底部那条和两侧的条一起动。
     * 之所以做成整体，是因为它们描述的是同一个东西的边界 ——
     * 用户把「贴底部」挪上去一点，两侧的条也跟着上移才成立；
     * 各自单独位移会让三块区域错位，没有实际含义。
     *
     * 正数向右/向下。范围给 ±30%，够把一条底栏挪到屏幕中间，
     * 又不至于把区域整个推出屏幕外到看不见。
     */
    var shiftX by remember(packageName) { mutableFloatStateOf(0f) }
    var shiftY by remember(packageName) { mutableFloatStateOf(0f) }

    val screenAspect = remember(configuration) {
        val w = configuration.screenWidthDp.coerceAtLeast(1)
        val h = configuration.screenHeightDp.coerceAtLeast(1)
        h.toFloat() / w.toFloat()
    }

    val appName = remember(packageName) {
        runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
        }.getOrDefault(packageName)
    }

    fun buildRules(): List<HoldRegionGuard.Rule> {
        val out = mutableListOf<HoldRegionGuard.Rule>()
        /* 三块共用同一个位移量，作为一个整体平移。 */
        fun cl(value: Float) = value.coerceIn(0f, 1f)
        if (bottomOn) {
            out += HoldRegionGuard.Rule(
                packageName = packageName,
                left = cl(0.5f - bottomWidth / 2f + shiftX),
                top = cl(1f - bottomHeight + shiftY),
                right = cl(0.5f + bottomWidth / 2f + shiftX),
                bottom = cl(1f + shiftY),
            )
        }
        if (sideOn) {
            out += HoldRegionGuard.Rule(
                packageName, cl(0f + shiftX), cl(0f + shiftY),
                cl(sideWidth + shiftX), cl(1f + shiftY),
            )
            out += HoldRegionGuard.Rule(
                packageName, cl(1f - sideWidth + shiftX), cl(0f + shiftY),
                cl(1f + shiftX), cl(1f + shiftY),
            )
        }
        return out.filter { it.valid }
    }

    fun save() {
        val others = settings.holdRegionRules.filterNot {
            it.packageName.equals(packageName, ignoreCase = true)
        }
        settings.persistHoldRegionRules(others + buildRules())
        settings.persistHoldRegionEnabled(true)
        BoomRunService.refresh(context)
        onBack()
    }

    fun remove() {
        settings.persistHoldRegionRules(
            settings.holdRegionRules.filterNot {
                it.packageName.equals(packageName, ignoreCase = true)
            },
        )
        BoomRunService.refresh(context)
        onBack()
    }

    val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.White)
            .padding(top = topInset),
    ) {
        /* 顶栏：返回 / 应用名 / 保存 */
        Row(
            modifier = Modifier.fillMaxWidth().height(56.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.size(56.dp).clickable(onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(text = "\u2039", style = TextStyle(color = Ink, fontSize = 30.sp))
            }
            BasicText(
                text = appName,
                style = TextStyle(color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Medium),
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .padding(end = 16.dp)
                    .height(36.dp)
                    .background(Ink, RoundedCornerShape(18.dp))
                    .clickable(onClick = { save() })
                    .padding(horizontal = 18.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(text = "保存", style = TextStyle(color = Color.White, fontSize = 14.sp))
            }
        }

        /* 预览：浅灰屏 + 红色区域 */
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            var previewH = maxHeight
            var previewW = previewH / screenAspect
            if (previewW > maxWidth) {
                previewW = maxWidth
                previewH = previewW * screenAspect
            }
            Box(
                modifier = Modifier
                    .size(width = previewW, height = previewH)
                    .background(ScreenMock, RoundedCornerShape(16.dp))
                    .border(1.dp, ScreenMockEdge, RoundedCornerShape(16.dp)),
            ) {
                /*
                 * 三块区域都按同一个位移量平移，和 buildRules 里的算法一致。
                 * 预览必须跟着位移走，否则调到 20% 时预览还是贴边，
                 * 用户没法判断到底盖住了哪里。
                 */
                if (bottomOn) {
                    RedBlock(
                        x = previewW * (0.5f - bottomWidth / 2f + shiftX),
                        y = previewH * (1f - bottomHeight + shiftY),
                        w = previewW * bottomWidth,
                        h = previewH * bottomHeight,
                    )
                }
                if (sideOn) {
                    RedBlock(
                        previewW * shiftX, previewH * shiftY,
                        previewW * sideWidth, previewH,
                    )
                    RedBlock(
                        previewW * (1f - sideWidth + shiftX), previewH * shiftY,
                        previewW * sideWidth, previewH,
                    )
                }
            }
        }

        /* 勾选 + 对应的滑块 */
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
        ) {
            Row {
                EdgeCheck(label = "底部", checked = bottomOn) { bottomOn = !bottomOn }
                Spacer(Modifier.width(28.dp))
                EdgeCheck(label = "侧边", checked = sideOn) { sideOn = !sideOn }
            }
            Spacer(Modifier.height(4.dp))

            if (bottomOn) {
                TextLine(label = "底部宽度", value = "${(bottomWidth * 100).roundToInt()}%")
                PercentSlider(bottomWidth, MIN_BOTTOM_WIDTH..1f) { bottomWidth = it }
                Spacer(Modifier.height(10.dp))
                TextLine(label = "底部高度", value = "${(bottomHeight * 100).roundToInt()}%")
                PercentSlider(bottomHeight, MIN_BOTTOM_HEIGHT..1f) { bottomHeight = it }
            }
            if (sideOn) {
                if (bottomOn) Spacer(Modifier.height(10.dp))
                TextLine(label = "侧边厚度", value = "${(sideWidth * 100).roundToInt()}%")
                PercentSlider(sideWidth, MIN_SIDE_WIDTH..MAX_SIDE_WIDTH) { sideWidth = it }
            }

            /*
             * 整体位移：上下 + 左右。
             *
             * 放在两个勾选区之后，因为它是作用在「已经勾上的那些区域」上的
             * 第二次调整；没勾任何区域时没有任何可位移的对象，所以隐藏。
             */
            if (bottomOn || sideOn) {
                Spacer(Modifier.height(16.dp))
                TextLine(label = "左右位移", value = signedPercent(shiftX))
                PercentSlider(shiftX, -SHIFT_LIMIT..SHIFT_LIMIT) { shiftX = it }
                Spacer(Modifier.height(10.dp))
                TextLine(label = "上下位移", value = signedPercent(shiftY))
                PercentSlider(shiftY, -SHIFT_LIMIT..SHIFT_LIMIT) { shiftY = it }
                Spacer(Modifier.height(6.dp))
                Box(
                    modifier = Modifier
                        .height(34.dp)
                        .background(Track.copy(alpha = 0.7f), RoundedCornerShape(17.dp))
                        .clickable {
                            shiftX = 0f
                            shiftY = 0f
                        }
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(
                        text = "复位",
                        style = TextStyle(color = Ink, fontSize = 13.sp),
                    )
                }
            }

            if (!bottomOn && !sideOn) {
                BasicText(
                    text = "至少勾一个。",
                    style = TextStyle(color = InkSoft, fontSize = 13.sp),
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }

            Spacer(Modifier.height(10.dp))
            BasicText(
                text = "按住这些区域不识别，交给应用自己处理。",
                style = TextStyle(color = InkSoft, fontSize = 12.sp),
            )

            if (existing.isNotEmpty()) {
                Spacer(Modifier.height(18.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .background(Danger.copy(alpha = 0.08f), RoundedCornerShape(10.dp))
                        .clickable(onClick = { remove() }),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(text = "删除这条", style = TextStyle(color = Danger, fontSize = 14.sp))
                }
            }
            Spacer(Modifier.height(bottomInset + 24.dp))
        }
    }
}

/** 预览里的红色区域块。 */
@Composable
private fun RedBlock(x: androidx.compose.ui.unit.Dp, y: androidx.compose.ui.unit.Dp,
                     w: androidx.compose.ui.unit.Dp, h: androidx.compose.ui.unit.Dp) {
    Box(
        modifier = Modifier
            .offset(x = x, y = y)
            .size(width = w, height = h)
            .background(Danger.copy(alpha = 0.22f), RoundedCornerShape(4.dp))
            .border(2.dp, Danger, RoundedCornerShape(4.dp)),
    )
}

/** 勾选框。自己画，避免 Miuix 的主题色压在白底上看不见。 */
@Composable
private fun EdgeCheck(label: String, checked: Boolean, onToggle: () -> Unit) {
    Row(
        modifier = Modifier
            .clickable(onClick = onToggle)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(20.dp)
                .background(if (checked) Ink else Color.Transparent, RoundedCornerShape(6.dp))
                .border(1.5.dp, if (checked) Ink else Unchecked, RoundedCornerShape(6.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                BasicText(text = "\u2713", style = TextStyle(color = Color.White, fontSize = 12.sp))
            }
        }
        Spacer(Modifier.width(8.dp))
        BasicText(text = label, style = TextStyle(color = Ink, fontSize = 15.sp))
    }
}

/** 带符号的百分比，位移用：0% / +12% / -8%。 */
private fun signedPercent(value: Float): String {
    val p = (value * 100).roundToInt()
    return when {
        p > 0 -> "+$p%"
        p < 0 -> "$p%"
        else -> "0%"
    }
}

@Composable
private fun TextLine(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        BasicText(
            text = label,
            style = TextStyle(color = Ink, fontSize = 14.sp),
            modifier = Modifier.weight(1f),
        )
        BasicText(text = value, style = TextStyle(color = InkSoft, fontSize = 13.sp))
    }
}

/**
 * 极简百分比滑块。
 *
 * 没用 Miuix 的 `SliderPreference`：它的颜色全部来自 `MiuixTheme`，
 * 而本页是**强制白底**。系统在深色主题下 `onSurface` 是白的 ——
 * 白字压白底，滑块直接看不见。这里所有颜色写死，与主题无关。
 */
@Composable
private fun PercentSlider(
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    var trackWidth by remember { mutableIntStateOf(1) }
    val span = (range.endInclusive - range.start).coerceAtLeast(0.0001f)
    val frac = ((value - range.start) / span).coerceIn(0f, 1f)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(40.dp)
            .onGloballyPositioned { trackWidth = it.size.width.coerceAtLeast(1) }
            .pointerInput(range) {
                fun apply(x: Float) {
                    val ratio = (x / trackWidth.toFloat()).coerceIn(0f, 1f)
                    onChange(range.start + ratio * span)
                }
                awaitEachGesture {
                    val down = awaitFirstDown()
                    apply(down.position.x)
                    down.consume()
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        apply(change.position.x)
                        change.consume()
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.fillMaxWidth().height(4.dp).background(Track, CircleShape))
        Box(
            Modifier.align(Alignment.CenterStart).fillMaxWidth(frac).height(4.dp)
                .background(Ink, CircleShape),
        )
        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .offset {
                    IntOffset(
                        (trackWidth * frac).roundToInt() - 10.dp.toPx().roundToInt(),
                        0,
                    )
                }
                .size(20.dp)
                .background(Color.White, CircleShape)
                .border(2.dp, Ink, CircleShape),
        )
    }
}
