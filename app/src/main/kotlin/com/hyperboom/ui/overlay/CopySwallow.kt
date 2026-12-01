package com.hyperboom.ui.overlay

import com.hyperboom.core.SelectionPalette
import com.hyperboom.core.BoomLog
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.background
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 复制「吞入」动画：选中的词块飞进复制图标并缩小消失。
 *
 * ## 对齐原版 `BoomAnimator.makeCopyChipAnimator`
 *
 * ```java
 * scaleAnimator        = 1f -> 0.01f, 300ms
 * translationX/Y       = 0  -> (目标中心 - 词块中心), 300ms
 * 三者 playTogether，插值器 DecelerateInterpolator(1.5f)
 * ```
 *
 * 也就是说：**不是图标自己播帧动画，而是文字实物飞过去被「吞」掉**。
 * 之前误解成图标播 24 帧位图，观感完全不同 —— 那只是图标抖动，
 * 没有「文字被吸走」这个核心动作。
 *
 * ## 实现要点
 *
 * - 每个选中词块生成一个**克隆**，按原始位置摆放；
 * - 300ms 内同时做位移 + 缩放 + 淡出；
 * - 目标点由复制按钮上报，因此在任意位置选中都能正确飞向按钮；
 * - 克隆层画在词块之上、按钮之下，不会挡住按钮点击。
 */
@Composable
internal fun CopySwallowOverlay(
    /** 每次复制 +1 触发。 */
    trigger: Int,
    /** 要飞走的词块文字与它们当前在根坐标系里的位置。 */
    flyingChips: List<FlyingChip>,
    /** 复制按钮中心（根坐标系，px）。 */
    targetCenter: Offset?,
    /** 本绘制层原点在根坐标系中的位置（用于把根坐标换算成局部坐标）。 */
    origin: Offset = Offset.Zero,
    modifier: Modifier = Modifier,
) {
    /*
     * ## 之前动画为什么不显示
     *
     * 1. `runId` 靠 `LaunchedEffect(trigger)` 递增，而 LaunchedEffect
     *    要等一次组合提交后才跑 —— 那一帧 flyingChips 已经渲染过一遍，
     *    等 runId 变化再重建，动画起点已经被跳过了。
     *    直接拿 `trigger` 当 key 即可：trigger 变了，key 就变了，
     *    克隆在同一帧内以新身份重建，动画从第 0 帧开始播。
     *
     * 2. 克隆的坐标是**根坐标系**（boundsInRoot），而这一层画在
     *    ChipBoard 内部（PanelScaffold 的内容区）。必须减掉内容区原点，
     *    否则克隆会飞到面板外，视觉上就是「什么都没发生」。
     *    因此调用方要传 `origin`。
     */
    /*
     * 动画层自身的守卫仍未变，但调用方已改为**无条件触发**，
     * 并给落点做了回退。这里补一条日志，避免再次出现
     * 「点了复制、剪贴板有内容、却没有动画」这种静默失败。
     */
    if (trigger <= 0 || flyingChips.isEmpty() || targetCenter == null) {
        if (trigger > 0) {
            BoomLog.d(
                "CopySwallow",
                "skip trigger=$trigger chips=${flyingChips.size} target=$targetCenter",
            )
        }
        return
    }

    /*
     * ## 必须关掉裁剪（clipToBounds）
     *
     * 用户报「复制的吞入动画不见了」。
     *
     * 这一层是 `Modifier.fillMaxSize()`，尺寸正好等于**内容区**。
     * 而词块飞向复制按钮的路径会越过内容区边界
     * （按钮在工具栏里，位于内容区下方）。
     * Compose 默认会把超出父边界的子内容**裁掉**，
     * 于是整个飞行过程都看不见 —— 表现为「动画没了」。
     *
     * 关掉裁剪后，克隆图可以画到父容器之外，飞行路径完整可见。
     */
    Box(modifier = modifier.graphicsLayer { clip = false }) {
        flyingChips.forEach { chip ->
            key(trigger, chip.key) {
                FlyingChipClone(
                    chip = chip,
                    targetCenter = targetCenter,
                    origin = origin,
                )
            }
        }
    }
}

/** 一个待飞的词块。 */
internal data class FlyingChip(
    val key: String,
    val text: String,
    /** 词块矩形（根坐标系 px）。 */
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
)

@Composable
private fun FlyingChipClone(
    chip: FlyingChip,
    targetCenter: Offset,
    origin: Offset,
) {
    val density = LocalDensity.current
    val progress = remember { Animatable(0f) }

    // 根坐标 → 本层局部坐标。
    val localLeft = chip.left - origin.x
    val localTop = chip.top - origin.y

    // 目标位移 = 复制按钮中心 - 词块中心（与原版 targetTranslationX/Y 完全同式）。
    val dx = targetCenter.x - (chip.left + chip.width / 2f)
    val dy = targetCenter.y - (chip.top + chip.height / 2f)

    LaunchedEffect(chip.key) {
        progress.animateTo(
            targetValue = 1f,
            /*
             * DecelerateInterpolator(1.5f) 的等价曲线：
             * 起步快、末段明显减速，正是「被吸进去」的手感。
             */
            animationSpec = tween(
                durationMillis = COPY_FLY_DURATION_MS,
                easing = FastOutLinearInEasing,
            ),
        )
    }

    val p = progress.value
    Box(
        modifier = Modifier
            .offset {
                IntOffset(
                    (localLeft + dx * p).toInt(),
                    (localTop + dy * p).toInt(),
                )
            }
            .size(
                width = with(density) { chip.width.toDp() },
                height = with(density) { chip.height.toDp() },
            )
            .graphicsLayer {
                // 1f -> 0.01f：缩到几乎消失，视觉上就是「被吞掉」。
                val s = 1f - 0.99f * p
                scaleX = s
                scaleY = s
                alpha = 1f - p * 0.9f
            },
        contentAlignment = androidx.compose.ui.Alignment.Center,
    ) {
        /*
         * 飞行的这一块要**连高亮底色一起**飞。
         *
         * ## 为什么
         *
         * 原版（BoomChipPage）是把词块的 container 整个 draw 到 bitmap 再当幽灵飞走，
         * 所以飞过去的是「底色 + 文字」一整套。
         * 之前这里只画了白字，看起来就是「几个字凭空飘走」，和原版差一截。
         *
         * 现在补上底色和圆角：
         * - 底色取选中的高亮色，与面板里被选中的词块同色；
         * - 圆角取 BoomSpec.Corner，与词块本身一致；
         * - 尺寸就是 chip 上报的矩形（已排除缩放）。
         */
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(BoomSpec.Corner))
                .background(
                    /*
                     * 必须与面板里「已选中词块」同一个颜色。
                     *
                     * 这里原来写死旧蓝 #5F86F4，用户把选中色换成青瓷后，
                     * 复制飞入的那一下还是蓝色，和刚看到的词块不连贯。
                     * 现在直接取 [SelectionPalette]，透明度也用面板同款
                     * （[SelectionPalette.HIGHLIGHT_ALPHA]，95%），
                     * 压在原文本上的观感与面板选中块一模一样。
                     */
                    SelectionPalette.color.copy(
                        alpha = SelectionPalette.HIGHLIGHT_ALPHA / 255f,
                    ),
                ),
            contentAlignment = androidx.compose.ui.Alignment.Center,
        ) {
            BasicText(
                text = chip.text,
                style = TextStyle(
                    color = SelectionPalette.onColor,
                    fontSize = 15.sp,
                ),
                maxLines = 1,
            )
        }
    }
}

/** 原版 300ms。 */
private const val COPY_FLY_DURATION_MS = 300

/**
 * 飞行落点：优先本次点击记下的目标，退回复制键最新上报的中心。
 *
 * 与大爆炸页 `flyingTarget ?: copyCenter` 同式。
 * 单独抽出来是为了能单测 —— 落点为空会让整段动画被静默跳过。
 */
internal fun resolveSwallowTarget(flying: Offset?, keyCenter: Offset?): Offset? = flying ?: keyCenter

/**
 * 克隆的稳定 key。
 *
 * **必须带 trigger**：连续两次复制同一段文字时，
 * 若 key 不变，`key(trigger, chip.key)` 外层虽然重建，
 * 但克隆内部 `LaunchedEffect(chip.key)` 不会重启，动画停在终点不再播。
 */
internal fun editFlyingChipKey(index: Int, trigger: Int): String = "edit-$index-$trigger"

/*
 * 飞行块的底色与文字色**不再写死**。
 *
 * 旧实现是 `CHIP_FLY_BG = #5F86F4` / `CHIP_FLY_TEXT = #FFFFFF`，
 * 与面板选中色脱钩：用户把大爆炸选中色换成青瓷后，复制飞入的那一下仍是蓝色。
 * 现在两者都直接取 [SelectionPalette]，与面板里被选中的词块同源。
 */
