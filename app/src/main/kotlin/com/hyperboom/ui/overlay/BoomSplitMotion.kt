package com.hyperboom.ui.overlay

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
/*
 * 大爆炸词块面板 —— 动效规格与动画状态机。
 *
 * 从 BoomSplitPanel.kt 拆出（2026-11-29，纯机械移动，无行为改动）。
 *
 * 只容纳**与绘制无关的动效定义**：弹簧/缓动参数、底框动画、
 * 词块行动画。UI 结构与手势仍在 BoomSplitPanel.kt。
 *
 * 调参入口集中在本文件顶部的 Spring/Tween 常量，改完注意
 * BoomRender 离屏渲染出的参考帧是否跟着变（它对动画参数敏感）。
 */
internal class BoomBgAnim {
    val top = Animatable(0f)
    val bottom = Animatable(0f)
    private var inited = false

    suspend fun animateTo(target: BoomBox, spec: SpringSpec<Float>) {
        if (!inited) {
            top.snapTo(target.top)
            bottom.snapTo(target.bottom)
            inited = true
            return
        }
        kotlinx.coroutines.coroutineScope {
            launch { top.animateTo(target.top, spec) }
            launch { bottom.animateTo(target.bottom, spec) }
        }
    }

    /**
     * 收缩：把上下沿收到同一位置（高度归零），下次出现时从该点展开。
     *
     * 用"收到中间"而不是直接 snapTo 0，避免底框突然消失闪一下；
     * 归零后 `inited` 仍为 true，所以下一次 animateTo 会**平滑展开**，
     * 不会出现"底框从屏幕左上角飞过来"的错位。
     */
    /**
     * 瞬时贴到目标矩形（拖动中跟手用）。
     *
     * 不走弹簧：手指划到哪，底框就在哪，
     * 若还让弹簧追，底框会一直落后于手指，观感是"框跟不上"。
     */
    suspend fun snapTo(target: BoomBox) {
        inited = true
        top.snapTo(target.top)
        bottom.snapTo(target.bottom)
    }

    /**
     * 收缩：上下沿各自向外、向内收，"收回"到零高度。
     *
     * ## 为什么要收到中点，而不是留在原位
     *
     * 底框消失后如果停在最后一次的位置，下一次选中会从旧位置滑过来，
     * 视觉上是"灰底从别处飞过来"。所以必须收掉。
     *
     * ## 收去哪里（2026-11-29 修正）
     *
     * 原实现把上下沿都收到 `(top+bottom)/2` —— 也就是同一位置，
     * 高度归零。这样下一次展开时是从**一条线**向上下两头长。
     *
     * 但用户要的是「从上下沿分别向上下展开」：
     * 上沿向上走、下沿向下走，框从中间"撑开"。
     * 所以收起时必须把上沿收到**下沿**、下沿收到**上沿** —— 两者交换后
     * 高度为 0，但各自保留了"该往哪个方向展开"的方向信息：
     * - `top` 收到底（等于原 bottom）：下次向上展开
     * - `bottom` 收到底（等于原 top）：下次向下展开
     *
     * 实现上就是把 top 拉到原 bottom、bottom 拉到原 top。
     * 由于两者在动画过程中会交叉，展开时自然呈"上下对开"。
     */
    suspend fun collapse(spec: SpringSpec<Float>) {
        if (!inited) return
        val topTarget = bottom.value
        val bottomTarget = top.value
        kotlinx.coroutines.coroutineScope {
            launch { top.animateTo(topTarget, spec) }
            launch { bottom.animateTo(bottomTarget, spec) }
        }
    }
}

internal class BoomRunAnim(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    alpha: Float,
) {
    val left = Animatable(left)
    val top = Animatable(top)
    val right = Animatable(right)
    val bottom = Animatable(bottom)
    val alpha = Animatable(alpha)

    /** 朝目标矩形收敛；[target] 为 null 表示这段选区消失，淡出而不瞬移。 */
    suspend fun animateTo(target: Rect?, spec: SpringSpec<Float>) = coroutineScope {
        if (target != null) {
            launch { alpha.animateTo(1f, tween(durationMillis = FADE_IN_MS)) }
            launch { left.animateTo(target.left, spec) }
            launch { top.animateTo(target.top, spec) }
            launch { right.animateTo(target.right, spec) }
            launch { bottom.animateTo(target.bottom, spec) }
        } else {
            launch { alpha.animateTo(0f, tween(durationMillis = FADE_OUT_MS)) }
        }
    }

    /**
     * 直接贴到目标矩形，不跑弹簧。
     *
     * ## 为什么拖动时不能用弹簧
     * 弹簧的意义是“从旧位置滑到新位置”，
     * 而拖动时目标位置每一帧都在变。
     * 每帧都重新发一次弹簧，就是“一直追不上手指”的根因：
     * 它永远在追一个已经过时的目标，手指停下后还要再滑一段才停。
     *
     * 拖动期间直接赋值，蓝块就跟手指一模一样；
     * 松手后再恢复弹簧，保留选择/取消时那个“有肉感”的收尾。
     */
    suspend fun snapTo(target: Rect) {
        alpha.snapTo(1f)
        left.snapTo(target.left)
        top.snapTo(target.top)
        right.snapTo(target.right)
        bottom.snapTo(target.bottom)
    }

    val isGone: Boolean get() = alpha.value <= 0.01f
}

/** 高亮块弹簧：中等弹性 + 较高刚度 —— 有肉感，但在 200ms 内收敛完。 */
/**
 * 整行高亮框相对词块的**上下留白**（px）。
 *
 * 它必须**大于挤压位移** —— 否则选中时被顶开的词块会跑出框外，
 * 看起来就是“框没包住”。
 * Novatext 的框也比挤压量高，这边对齐同样的比例。
 */
/*
 * 选区背景相对词块行的上下留白（px）。
 *
 * 用户反馈“背景贴住文字边框、不够大”：7px 在 520dpi 上约 2.5dp，
 * 这个值同时决定挤压位移（位移 = 底框高 × SqueezeFactor），
 * 所以放大留白后挤压量会同步变大，仍保持“位移高于底框”。
 *
 * 用户先后要求“竖直方向再宽一点”“上下竖直的边距再大点”，
 * 于是从 46 → 56 → 68 逐档加大。词块高 37dp≈102px，
 * 68px 的上下留白约等于 0.67 个词块高，背景才真正“托住”文字。
 */
internal const val SqueezePadPx = 104f

/**
 * 选中高亮块相对词块向外扩展的量（px）。
 *
 * 让高亮看起来是“托住文字的一块”，而不是紧贴字形的边框。
 */
internal const val RunPadPx = 6f

/**
 * 整块背景比内容区**左右各外扩**的量（px）。
 *
 * 用户要求“灰色背景水平方向再长一点、竖直方向再宽一点”。
 * 纵向已由 SqueezePadPx 加大；横向这里额外外扩，
 * 让灰底比文字行更“撑开”，看起来包住整块文字。
 */
internal const val BG_EXTEND_X_PX = 46f

/*
 * ========================= 统一的动画规范 =========================
 *
 * ## 为什么要有这一组常量
 *
 * 之前浮层里每个动画都是"随手调"的参数：
 * 高亮 620、挤压 420、词块 300、边界 260、收回 150……
 * 阻尼也从 0.42 到 0.92 各不相同。
 *
 * 结果就是**同一屏里几套节奏在打架**：
 * 选词的块弹得又快又硬、行挤压慢半拍、取消时又拖得发闷，
 * 用户感觉"不统一、不顺"。
 *
 * ## 现在的规则
 *
 * 全部动画由**同一套物理参数**派生，只按"用途"分三档：
 *
 * | 档位 | 用途 | 阻尼 | 刚度 |
 * |---|---|---|---|
 * | Follow | 拖动中跟手 | 0.90 | 900 |
 * | Settle | 大部分"落定"动作（高亮/挤压/边界/底框） | 0.80 | 420 |
 * | Soft   | 收尾/收回/取消（要慢、要稳） | 0.90 | 240 |
 *
 * 三档的阻尼都落在 0.8~0.9 这个"有质感但不弹跳"的区间，
 * 刚度按快慢递减，于是所有动画**从快到慢是同一条曲线**，
 * 不会出现某个动作看着比别的"抢戏"或"拖后腿"。
 *
 * visibilityThreshold 统一压到很小（0.01），
 * 保证差值动画在肉眼可见范围内都算完，不会提前"啪"地停住。
 */

/** 拖动中跟随手指：最快，但仍插值。 */
internal val BoomFollowSpring = spring<Float>(
    dampingRatio = 0.90f,
    stiffness = 900f,
    visibilityThreshold = 0.01f,
)

/** 常规落定：高亮块、底框、行挤压、选区边界统一用这一档。 */
internal val BoomSettleSpring = spring<Float>(
    dampingRatio = 0.80f,
    stiffness = 420f,
    visibilityThreshold = 0.01f,
)

/** 柔和收尾：取消、收回、还原。比落定慢，但不拖沓。 */
internal val BoomSoftSpring = spring<Float>(
    dampingRatio = 0.90f,
    stiffness = 240f,
    visibilityThreshold = 0.01f,
)

/**
 * ==================== 「绝不抖」弹簧 ====================
 *
 * 用户反复报"底框由小变大时抽搐"，而之前只调过一个弹簧，没解决。
 *
 * ## 找出真正的成因
 * 一个动画在**目标连续变化**时，弹簧会被反复打断；
 * 打断时速度不归零，下一段又从当前速度朝新目标冲 ——
 * 多帧累积就是抖动（`BoomBgAnimStabilityTest` 用数值积分证明了这点）。
 *
 * 涉及底框/挤压的动画有三条，之前都指向同一个欠阻尼弹簧（0.80）：
 * - 底框矩形 `bgAnim`
 * - 行挤压 `squeeze`
 * - 选区边界 `animMinRow` / `animMaxRow`
 *
 * 三条同时过冲、又互相叠加（底框位置依赖 squeeze、squeeze 依赖边界），
 * 于是任何一条的过冲都会被另外两条放大 —— 视觉上就是"抽"。
 *
 * ## 这一档的取舍
 * `dampingRatio = 1.0`（临界阻尼）：最快到位且**数学上不可能过冲**。
 * 刚度取 460，比原来的 420 略高，补偿掉临界阻尼带来的"略慢"观感，
 * 保证响应速度不下降。
 *
 * 三条动画全部改用它，从根上消除"互相放大过冲"的问题。
 */
internal val BoomNoOvershootSpring = spring<Float>(
    dampingRatio = 1.0f,
    stiffness = 460f,
    visibilityThreshold = 0.01f,
)

/*
 * 下面这些名字保留，全部**指向上面三档之一**。
 * 保留名字是为了不改动几百处调用点，但参数已经统一 ——
 * 以后要调速率，只改上面三个常量即可。
 */

/**
 * 高亮块落定。
 *
 * ## 底框必须用**临界阻尼**，不能用会过冲的弹簧
 *
 * 用户报"底框由小变大时抽搐一下"。
 *
 * 根因：`BoomSettleSpring` 的阻尼是 0.80 < 1.0，属于**欠阻尼**，
 * 到达目标后会**冲过头再弹回来**。对词块这种小尺寸还行（晃动肉眼不明显），
 * 但底框是贯穿整行的大矩形，上下沿同时过冲再回弹，
 * 看起来就是明显的"抽一下"。
 *
 * 而且底框的目标矩形经常连续变化（点一个词→再点下一个），
 * 每次变化都追加一次过冲，连起来就是"一直在抖"。
 *
 * 改成 `dampingRatio = 1.0`（临界阻尼）：
 * 最快速度到达目标且**绝不越过**，只保留一点速度感。
 */
internal val BoomHighlightSpring = BoomNoOvershootSpring

/** 行挤压展开。 */
internal val BoomSqueezeSpring = BoomNoOvershootSpring

/** 选区边界移动。 */
internal val BoomBoundarySpring = BoomNoOvershootSpring

/** 词块选中放大：比其他稍快一点，单字级反馈要跟手。 */
internal val BoomTileScaleSpring = spring<Float>(
    dampingRatio = 0.80f,
    stiffness = 560f,
    visibilityThreshold = 0.01f,
)

/** 拖动跟手。 */
internal val BoomDragFollowSpring = BoomFollowSpring



/** 全部取消：与柔和收尾同档，用 tween 保证"同步匀速"的整块感。 */
internal val BoomClearTween = tween<Float>(
    durationMillis = 260,
    easing = androidx.compose.animation.core.FastOutSlowInEasing,
)

/** 挤压收回：同样不发生过冲，避免底框收尾时抖一下。 */
internal val BoomUnsqueezeSpring = spring<Float>(
    dampingRatio = 1.0f,
    stiffness = 320f,
    visibilityThreshold = 0.01f,
)

/**
 * 点击回弹：比其他档稍弹一点（阻尼 0.6），
 * 因为"点到了"这个反馈需要一点俏皮感，完全不动反而不像点了。
 * 刚度与落定档保持一致，所以整体节奏仍是同一套。
 */
/**
 * 淡入 / 淡出时长（毫秒）。
 *
 * 高亮块出现与消失、以及各处小元素显隐都用这两个值，
 * 保证"出现"和"消失"在全浮层里是同一个节奏。
 * 淡入略快于淡出：出现要利落，消失要留一点余韵。
 */
internal const val FADE_IN_MS = 90
internal const val FADE_OUT_MS = 140

internal val BoomTapSpring = spring<Float>(
    dampingRatio = 0.60f,
    stiffness = 420f,
    visibilityThreshold = 0.005f,
)
