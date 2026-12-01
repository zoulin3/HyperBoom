package com.hyperboom.ui.overlay

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.scaleOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.hyperboom.R
import com.hyperboom.capture.CaptureResult
import kotlin.math.pow
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.firstOrNull
import android.os.SystemClock
import com.hyperboom.core.BoomLog
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.mutableLongStateOf

/**
 * 浮层根内容。
 *
 * 三段：
 * 1. [HaloAt] —— 触点处的**玻璃球**（球外压暗、球内透明、球面白晕 + 一圈淡彩光）；
 * 2. 结果面板 —— 词块 / 应用卡 / 图片卡 / 内嵌搜索；
 * 3. 关闭时整块缩回**当初长按的那个点**，而不是硬消失。
 *
 * ## 坐标补偿
 * 传进来的 `windowOrigin` 是窗口内容区在屏幕上的原点。
 * HyperOS 下 APPLICATION_OVERLAY 会被状态栏裁掉一段（实测 frame 从 y=152 开始），
 * 而取词拿到的是屏幕坐标，不减这个原点就会整体偏上 —— 这就是
 * "点中间、实际选中跑到上面"的根因。
 */
@Composable
fun BoomOverlayContent(
    payload: OverlayPayload?,
    pending: Pair<Float, Float>?,
    windowOrigin: Pair<Int, Int>,
    expanded: Boolean,
    closing: Boolean,
    search: SearchState?,
    /** 搜索页正在退场：播过渡动画、结束时切回词块页。 */
    searchClosing: Boolean,
    onDismiss: () -> Unit,
    onCloseSearch: () -> Unit,
    onCopy: (String) -> Unit,
    onShare: (String) -> Unit,
    onSearch: (String, Int) -> Unit,
    onOpenApp: (String) -> Unit,
    onAppInfo: (String) -> Unit,
    onRetryOcr: () -> Unit,
    /** 上翻 / 下翻（只在有相邻段落时可用）。 */
    onPagePrevious: () -> Unit = {},
    onPageNext: () -> Unit = {},
    /**
     * 受控的词块选中集合。
     *
     * 由 OverlayHostState 持有，返回键才能判断"该取消选中还是该退出浮层"。
     */
    chipSelection: Set<Int> = emptySet(),
    onChipSelectionChange: (Set<Int>) -> Unit = {},
    /** 返回键「还原拆词」信号（递增计数），见 OverlayHostState.requestRestoreSplit。 */
    restoreSplitSignal: Int = 0,
    /** 面板斩开状态回报，供返回键分级判断。 */
    onSplitActiveChange: (Boolean) -> Unit = {},
    /** 当前编辑会话；非 null 表示正处在编辑页。 */
    editSession: EditSessionState? = null,
    /** 编辑页是否正在播退场动画（true 时几何量倒放回小卡片，会话尚未销毁）。 */
    editExiting: Boolean = false,
    onEditSessionChange: (EditSessionState) -> Unit = {},
    /** 进入编辑（参数是当前全文）。 */
    onEnterEdit: (String) -> Unit = {},
    /** 退出编辑；参数 true 表示保留修改。 */
    onExitEdit: (Boolean) -> Unit = {},
    /** 编辑结果回写：改过的全文，用于重新分词重排词块。 */
    onEditCommitted: (String) -> Unit = {},
    /** 转场残影数据。 */
    ghosts: List<ChipGhostSeed> = emptyList(),
    /** 残影动画播放完毕。 */
    onGhostsDone: () -> Unit = {},
    /** 切编辑前收集词块快照。 */
    onCaptureGhosts: (List<ChipGhostSeed>) -> Unit = {},
    /**
     * 请求唤起输入法。
     *
     * 我们的面板跑在 `TYPE_APPLICATION_OVERLAY` 上，默认不可聚焦，
     * 输入法不会出现；一旦改成可聚焦又会吃掉宿主应用的所有触摸。
     * 所以由控制器去拉起一个可聚焦的专用界面接收键盘输入。
     */
    onRequestKeyboard: () -> Unit = {},
    /** 收起编辑模式的键盘。键盘键是开关，已显示时点击走这里。 */
    onDismissKeyboard: () -> Unit = {},
    /** WebView 需要输入焦点时回调（浮层平时 NOT_FOCUSABLE）。 */
    onNeedWindowFocus: () -> Unit = {},
    /**
     * 球下方那块真实画面，液态玻璃的折射源。
     *
     * 由 root 截图提供（见 BoomOverlayController）。null 表示还没到或拿不到，
     * 这时回退到 Canvas 玻璃观感 —— 必须能回退，否则球就是一块白疙瘩。
     */
    orbBackdrop: android.graphics.Bitmap? = null,
    /** 松手计数器，每次松手 +1。见 OverlayHostState.signalRelease。 */
    releaseTick: Int = 0,
    /** 控制器提供真实按住状态，不能把等待取词的 pending 当成仍在按住。 */
    orbHolding: Boolean? = null,
    /** Physical press identity; not inferred from a late first composition. */
    orbHoldTick: Int? = null,
    /** Waiting for a real backdrop must not spend the intro/wave animation offscreen. */
    orbPresentationReady: Boolean = true,
    orbAnimationState: OrbAnimationState? = null,
    onOrbReleaseFinished: (Int) -> Unit = {},
    /**
     * 按住状态卡死时的强制复位回调。
     *
     * 见下方 isHolding 的看门狗注释：pending 异常挂住会让帧循环永不退出，
     * 进而把主线程占满。这里让上层有机会把它清干净。
     */
    onForcedRelease: (() -> Unit)? = null,
) {
    /*
     * ## 搜索页是**叠加层**，不是替换层
     *
     * 旧实现写成 `if (search != null) { SearchPanel(...); return@Box }` ——
     * 那会把整个选词面板从组合里**移除**再换成搜索页。
     * 关掉搜索时又反向重建一次，于是用户看到：
     * 1. 选词框闪一下（被移除又装回来）；
     * 2. 词块入场动画重播，整块面板"上下拉扯、变大一点"。
     *
     * 现在改成两层同时存在：选词面板始终在，搜索小窗画在它上面。
     * 这样才是"真正悬浮在选词框上"，下层完全不需要重绘，也就不可能闪。
     *
     * 搜索层同样**不播任何转场动画**（用户要求打开、关闭都没有动画），
     * 直接呈现/移除。
     */
    /*
     * ==================== 球的位置与可见性 ====================
     *
     * 球现在是独立一层（画在最上面），不在这里画 —— 原因见文件末尾的说明。
     * 这里只负责算出"画在哪、现在该不该显示"。
     *
     * ## visible 的边沿就是松手信号
     *
     * 长按中（有 pending）或取到词但还没展开（有 result 且未 expanded）→ true。
     * 松手 → expanded 变 true → 这里变 false → OrbOverlayLayer 借这个边沿
     * 开始"外扩 + 渐隐"。
     *
     * ## 为什么要记住最后一次坐标
     *
     * 退场那 0.46 秒里 pending/result 可能已经变了（面板接管了它们），
     * 但球还要按**松手时那个点**继续画，否则会跳回左上角。
     */
    /*
     * ==================== 球的两个信号：按住 / 松手 ====================
     *
     * ## 为什么不用一个 visible 布尔值
     *
     * 上层松手时的顺序是：
     *
     *     state.present(result)   // pending=null, expanded=false, payload=Result
     *     ...
     *     state.expand()          // expanded=true
     *
     * 用 "payload==null && pending!=null || payload is Result && !expanded"
     * 算出来的值是：true（pending 期间）→ true（present 之后）→ false（expand 之后）。
     * 中间那段 true→true 说明**状态机在松手瞬间没变化**，
     * 球看不到"松手"这个事件，外扩渐隐根本不会启动 ——
     * 这就是"松手后球不立刻外扩"的原因。
     *
     * 改成两个递增计数器：值一变就是一次事件，和状态机的中间态无关。
     */
    var inferredHoldSignal by remember { mutableIntStateOf(0) }
    val holdSignal = orbAnimationState?.holdTick ?: orbHoldTick ?: inferredHoldSignal
    /*
     * 松手信号来自上层计数器（OverlayHostState.releaseTickFlow），
     * 不在这里推导 —— 理由见 OverlayHostState.signalRelease 的注释。
     */
    // The physical UP/cancel event ends a hold, not elapsed wall-clock time.
    val orbHold = orbAnimationState?.holding ?: orbHolding ?: (payload == null && pending != null)
    // A current gesture's early UP survives a late mount. Historical UP is filtered
    // by its hold owner, not assumed consumed just because composition was delayed.
    val releaseSignal = orbAnimationState?.pendingReleaseTick ?: if (orbHold) 0 else releaseTick
    /*
     * 按住：升沿 +1。用 SideEffect 而不是 LaunchedEffect，
     * 保证"组合完成即记录"，不会因为动画帧延迟而漏掉一次很短的按压。
     */
    val prevHold = remember { booleanArrayOf(false) }
    SideEffect {
        if (orbHold && !prevHold[0]) {
            prevHold[0] = true
            if (orbHoldTick == null) inferredHoldSignal++
        } else if (!orbHold) {
            prevHold[0] = false
        }
    }

    var lastOrbX by remember { mutableFloatStateOf(0f) }
    var lastOrbY by remember { mutableFloatStateOf(0f) }
    val orbXScreen = when {
        pending != null -> pending.first
        payload is OverlayPayload.Result -> payload.result.x
        else -> lastOrbX
    }
    val orbYScreen = when {
        pending != null -> pending.second
        payload is OverlayPayload.Result -> payload.result.y
        else -> lastOrbY
    }
    if (pending != null || payload is OverlayPayload.Result) {
        lastOrbX = orbXScreen
        lastOrbY = orbYScreen
    }

    /*
     * ==================== 状态栏：由各页面自己负责 ====================
     *
     * 这里**不再计算状态栏高度、也不再铺任何顶带**。
     *
     * 历史（已废弃）：曾有一条高度 = 状态栏高度的实色顶带铺在窗口最上方，
     * 并把全部内容 `padding(top = 顶带高度)` 下移。问题是它作用在**浮层根部**，
     * 于是从大爆炸选词页开始、直到编辑页，所有页面都被这块常量占着并永久下移 ——
     * 与当前显示哪个页面无关。改这块的颜色只能掩盖症状。
     *
     * 现在的分工：
     * - **大爆炸选词页**：状态栏区域透明，露出宿主应用画面（不做任何覆盖）；
     * - **编辑页**：自己铺满全屏并在内部让出系统栏高度，状态栏那一段
     *   由编辑页自身底色覆盖（见 `BoomEditPanel`）。
     *
     * 需要状态栏高度的页面请自行向系统查询，
     * 不要把这个职责放回浮层根部。
     */
    val activityContext = androidx.compose.ui.platform.LocalContext.current

    /*
     * ==================== 状态栏：不再由外层铺顶带 ====================
     *
     * ## 2026-11-29 结构性修正（用户指出真正根因）
     *
     * 原先这里有两条：
     *
     * ```kotlin
     * // 1) 一条固定高度的实色顶带
     * Box(Modifier.fillMaxWidth().height(topBandHeight).background(白或面板色))
     * // 2) 内容整体下移同样高度
     * Box(Modifier.fillMaxSize().padding(top = topBandHeight)) { ... }
     * ```
     *
     * 这两条合起来等于：**只要浮层在，状态栏那一条就被一块常量色永久占住，
     * 且所有页面都被推下同样高度** —— 从大爆炸页开始一路挂着，
     * 与当前显示的是哪个页面无关。改颜色只能让这块常量"看起来接近"，
     * 并没有解决问题本身。
     *
     * ## 现在怎么做
     *
     * 外层**不铺任何状态栏色、也不下移内容**，各页面自己决定：
     * - **大爆炸选词页**：状态栏区域保持透明，露出宿主应用的画面；
     * - **编辑页**：自己铺满全屏，状态栏那一段由编辑页自身底色覆盖
     *   （见 `BoomEditPanel` 里的系统栏处理）。
     *
     * 这样每个页面的状态栏表现都是它自己的责任，不存在"全局常量背景"。
     */
    Box(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.fillMaxSize()) {
        when (payload) {
            null -> if (pending != null) {
                HaloAt(
                    x = pending.first - windowOrigin.first,
                    y = pending.second - windowOrigin.second,
                    onDismiss = onDismiss,
                    backdrop = orbBackdrop,
                    windowOrigin = windowOrigin,
                )
            }
            is OverlayPayload.Failure -> FailureCard(payload.message, onDismiss)
            is OverlayPayload.Result -> {
                val result = payload.result
                if (!expanded) {
                    HaloAt(
                        x = result.x - windowOrigin.first,
                        y = result.y - windowOrigin.second,
                        onDismiss = onDismiss,
                        backdrop = orbBackdrop,
                        windowOrigin = windowOrigin,
                    )
                } else {
                    // 统一换成窗口内坐标后再交给面板，避免各面板各自换算。
                    val local = result.copy(
                        x = result.x - windowOrigin.first,
                        y = result.y - windowOrigin.second,
                    )
                    /*
                     * 所有结果面板共用同一个退场过渡。
                     *
                     * ## 为什么之前只有点 X 才有动画
                     * 点 X 走 `onDismiss` → `dismiss()` → 播动画；
                     * 而返回键当时根本收不到（窗口焦点被 WebView/输入框拿走），
                     * 于是"只有 X 有动画"。
                     * 现在返回手势也走同一条 dismiss 路径，
                     * 这里再统一包一层 AnimatedVisibility，
                     * 保证任何入口触发的关闭都是同一套连贯动画。
                     */
                    /*
                     * ==================== 面板出场：必须用 TransitionState ====================
                     *
                     * ## 为什么不能写 `visible = !closing`
                     *
                     * `AnimatedVisibility(visible = true)` 在**首次组合**时
                     * 不会播 enter 过渡 —— 它就是"已经在最终态了"，内容直接出现。
                     *
                     * 面板恰好是"展开那一刻才第一次组合"（`expanded` 由 false 变 true），
                     * 所以传入的 visible 一开始就是 true → 整段 enter 被跳过 →
                     * 用户看到的就是"松手后大爆炸界面直接闪出来，没有过渡"。
                     *
                     * ## 正确做法
                     *
                     * 用 [MutableTransitionState] 从 false 起，再在 effect 里置 true，
                     * 这样 enter 一定会播一次；`closing` 再把目标置回 false 收尾。
                     * 这是 Compose 官方给的"首次组合也要有进入动画"的写法。
                     */
                    val panelState = remember(result) {
                        androidx.compose.animation.core.MutableTransitionState(false)
                    }

                    /*
                     * 从 false 起，再置 true —— 这样 enter 一定会播一次。
                     *
                     * `AnimatedVisibility(visible = true)` 在**首次组合**时
                     * 不会播 enter：它就是"已经在最终态了"。面板恰好是
                     * "展开那一刻才第一次组合"，所以必须用 MutableTransitionState。
                     */
                    LaunchedEffect(result) { panelState.targetState = true }
                    LaunchedEffect(closing) { if (closing) panelState.targetState = false }

                    /*
                     * ==================== 面板背景压暗（独立一层） ====================
                     *
                     * ## 为什么不靠 FLAG_DIM_BEHIND
                     *
                     * 系统的 dimAmount 是**瞬间**生效的，没有过渡 ——
                     * 这正是"面板直接闪出来"的一部分观感来源：
                     * 背景在那一帧啪地变黑，面板再慢慢淡入也没用。
                     *
                     * 这里在浮层内部再叠一层可动画的压暗：
                     * 它跟着 panelState 的进度淡入，和面板同一个节奏，
                     * 于是"背景变暗"和"面板出现"是同一个动作。
                     *
                     * 这一层不接触摸（Box 没有 pointerInput，浮层自己吃事件），
                     * 也不影响尺寸计算（fillMaxSize 在最外层）。
                     *
                     * ## 2026-11-29 修正：编辑页不叠压暗
                     *
                     * 这一层是 `fillMaxSize()` 的**黑色半透明遮罩**，
                     * 铺满整个浮层窗口 —— 包括状态栏那一条。
                     * 编辑页本身是不透明全屏界面，遮罩叠上去后
                     * 状态栏区域会比编辑页顶栏暗出一档，
                     * 用户看到的「状态栏还是有个底框」就是它
                     * （那块底框并不是颜色写错，而是被这层黑纱压暗了）。
                     *
                     * 进入编辑页时直接跳过这一层：编辑页不需要压暗背景。
                     */
                    /*
                     * 压暗层随编辑进出渐变（进入 1→0，退出 0→1，同一条 300ms 曲线）。
                     * 之前是 `if (editSession == null)` 硬开关：退出结束那一帧
                     * 压暗层凭空出现，和「爆炸窗口一帧过」一起构成突兀感。
                     */
                    val dimEditFactor by androidx.compose.animation.core.animateFloatAsState(
                        targetValue = if (editSession != null && !editExiting) 0f else 1f,
                        animationSpec = tween(
                            300,
                            easing = if (editSession != null && !editExiting) {
                                FastOutSlowInEasing
                            } else {
                                reversedEasing(FastOutSlowInEasing)
                            },
                        ),
                        label = "editDim",
                    )
                    if (dimEditFactor > 0.001f) {
                        androidx.compose.animation.AnimatedVisibility(
                            visibleState = panelState,
                            enter = fadeIn(tween(300, easing = FastOutSlowInEasing)),
                            exit = androidx.compose.animation.fadeOut(
                                tween(CLOSE_DURATION_MS.toInt()),
                            ),
                        ) {
                            val context = androidx.compose.ui.platform.LocalContext.current
                            val panelDimValue = remember {
                                com.hyperboom.core.OrbPrefs(context).panelDim
                            }
                            androidx.compose.foundation.layout.Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    /*
                                     * 点面板外的空白处 = 关闭大爆炸（2026-12-01）。
                                     *
                                     * 这一层本来就是铺满全屏的压暗遮罩，正好是"面板外部"，
                                     * 又因为面板是在同一个 Box 里**后声明**的、盖在它上面，
                                     * 所以点在面板上的事件不会被它抢走 —— 天然就是
                                     * "只有点在面板外面才触发"。
                                     *
                                     * 退场过程中不再接收：`closing` 一变就把手势块整个撤掉，
                                     * 避免连点两下时第二次又把已经在收的面板再关一次。
                                     */
                                    .pointerInput(closing) {
                                        if (!closing) {
                                            detectTapGestures(onTap = { onDismiss() })
                                        }
                                    }
                                    .background(
                                        Color(0xFF000000).copy(
                                    alpha = panelDimValue.coerceIn(0f, 0.8f) * dimEditFactor,
                                ),
                                    ),
                            )
                        }
                    }

                    /*
                     * ==================== 面板入场：唯一的一条 alpha 通道 ====================
                     *
                     * ## 排掉的三层叠加
                     *
                     * 之前这里同时有三处同时在动：
                     *
                     *   1. 外层 `AnimatedVisibility(fadeIn 400ms)`  → 乘一次 alpha
                     *   2. 本层 `hardReveal`（alpha=q, scale, translationY）→ 又乘一次
                     *   3. `PanelScaffold.progress`（alpha=p*p, scale）→ 再乘一次
                     *
                     * 三个都从 0 起步、相乘 ≈ α³。实测：
                     *
                     *   t=100ms  0.070 × 0.070 × 0.351 ≈ 0.17%
                     *   t=150ms  0.193 × 0.193 × 0.690 ≈ 2.6%
                     *   t=340ms  0.803 × 0.803 × 1.000 ≈ 51%
                     *
                     * 前 150ms 屏幕上**几乎完全是空的**，然后突然跳到半可见 ——
                     * 这就是"水波纹散掉之后面板直接闪出来"的真正机制。
                     * 跟缓动曲线、时长、AnimatedVisibility 的首次组合规则全都无关。
                     *
                     * ## 现在只剩这一条
                     *
                     * - 外层 `AnimatedVisibility` 已经拿掉 fadeIn（只留 enter 占位机制）；
                     * - `PanelScaffold` 只负责退场；
                     * - 入场 = 本层一条 `panelReveal`，650ms，alpha/scale/平移都从这里出。
                     *
                     * 一条通道就不可能被乘第二次，曲线什么样，屏幕就是什么样。
                     *
                     * ## 曲线
                     *
                     *   alpha        = q                  （0 → 1）
                     *   scale        = 0.68 + 0.32 * q    （68% → 100%）
                     *   translationY = (1 - q) * 56px     （从下方 56px 收上来）
                     *
                     * 观感：从触点位置炸开、边撑开边沉到位。
                     */
                    // Crossfade the real panel over the last part of the sphere's accelerated exit.
                    val panelReveal = remember(result) { Animatable(0f) }
                    LaunchedEffect(result) {
                        panelReveal.animateTo(1f, tween(200,
                            easing = androidx.compose.animation.core.LinearOutSlowInEasing))
                    }
                    /*
                     * ==================== 退出：高度上下向内收 ====================
                     *
                     * 用户澄清（2026-11-29）：
                     * 「打开是平滑的上下缓慢展开，我要的是平滑的上下往里缩小」
                     *
                     * ## 这里已经有一条正确通道，不要再加第二条
                     *
                     * `PanelScaffold` 内部早就有一套完整的高度插值（见本函数上方
                     * `editProgress` / `editP`）：
                     *
                     *     panelHeight = normalHeight + (fullHeight - normalHeight) * editP
                     *
                     * 76% ↔ 100% 之间的高度变化**就是它负责的**，
                     * 而且天然是"上下两条边同时向内/向外"（Column 居中）。
                     *
                     * 我之前错误地在外面又套了一层 scale（`editExitReveal`），
                     * 那是"整窗弹一下"，与你要求的方向相反 —— 已移除。
                     *
                     * ## 真正的缺口
                     *
                     * `editP` 只跟随 `isEditMode`：编辑退场时 `isEditMode` 仍为 true，
                     * 所以它停在 1、高度保持满屏；负责收回的是编辑页自己那套
                     * `editGrow`。两套几何各管一段，接缝就在这里。
                     *
                     * 正确做法：让 `editP` 在**退场**时也归 0。
                     * 于是高度从满屏平滑收回 76%，与进入完全同一段动画的反向。
                     */
                    val exitHeightFactor = 1f
                    androidx.compose.foundation.layout.Box(
                        modifier = Modifier.fillMaxSize().graphicsLayer {
                            /*
                             * 编辑态时这一层也必须让路。
                             *
                             * 这层是**首次弹窗入场**（200ms，scale 0.90→1、alpha 0→1）。
                             * 它按 `result` 记忆，编辑态切换不会重播，但它的 scale
                             * 会把 PanelScaffold 内部的几何插值整体缩放 ——
                             * 用户看到的"没有伸缩过程、一帧过去"就来自这里：
                             * 真正的几何动画被包在一个恒定的父缩放里。
                             */
                            if (editSession != null) {
                                alpha = 1f
                                scaleX = 1f
                                scaleY = 1f
                                translationY = 0f
                            } else {
                                val q = panelReveal.value
                                alpha = q
                                scaleX = 0.90f + 0.10f * q
                                scaleY = 0.90f + 0.10f * q
                                translationY = (1f - q) * 24f
                            }
                        },
                    ) {
                        // 从第一帧起始终只有真实结果面板；尺寸由 PanelScaffold 一次确定。
                        PanelContentByKind(
                            result = result,
                            local = local,
                            closing = closing,
                            onDismiss = onDismiss,
                            onCopy = onCopy,
                            onShare = onShare,
                            onSearch = onSearch,
                            onOpenApp = onOpenApp,
                            onAppInfo = onAppInfo,
                            onRetryOcr = onRetryOcr,
                            onPagePrevious = onPagePrevious,
                            onPageNext = onPageNext,
                            chipSelection = chipSelection,
                            onChipSelectionChange = onChipSelectionChange,
                            restoreSplitSignal = restoreSplitSignal,
                            onSplitActiveChange = onSplitActiveChange,
                            editSession = editSession,
                            editExiting = editExiting,
                            onEnterEdit = onEnterEdit,
                            onEditSessionChange = onEditSessionChange,
                            onExitEdit = onExitEdit,
                            onRequestKeyboard = onRequestKeyboard,
                            onDismissKeyboard = onDismissKeyboard,
                            ghosts = ghosts,
                            onGhostsDone = onGhostsDone,
                            onCaptureGhosts = onCaptureGhosts,
                        )
                    }
                }
            }
        }

        }

        /*
         * 搜索小窗：画在**选词面板之上**（同层 Box 的后声明者在上）。
         *
         * ## 动画只包在搜索窗自己身上
         *
         * 用户要"丝滑的打开 / 关闭动画"，同时又不能像以前那样
         * 让下层选词框闪一下、抽搐变大 ——
         * 那两个毛病来自"把选词面板整块替换掉"，不是动画本身的问题。
         *
         * 所以这里用 AnimatedVisibility **只包住搜索窗**：
         * - 下层选词面板始终挂载、完全不参与这层动画，不可能闪；
         * - 搜索窗自己从 0.92 缩放 + 淡入，关闭反向，
         *   与词块面板的进退场节奏保持一致（同一套缓动与时长的量级）。
         *
         * 关闭时由外层把 searchClosing 置 true 播退场，
         * 动画结束后才真正把 search 置 null（见 requestCloseSearch）。
         */
        AnimatedVisibility(
            visible = search != null && !searchClosing,
            enter = fadeIn(tween(160)) + scaleIn(
                initialScale = 0.92f,
                animationSpec = tween(220, easing = FastOutSlowInEasing),
            ),
            exit = fadeOut(tween(CLOSE_DURATION_MS.toInt())) + scaleOut(
                targetScale = 0.92f,
                animationSpec = tween(CLOSE_DURATION_MS.toInt(), easing = FastOutSlowInEasing),
            ),
        ) {
            /*
             * AnimatedVisibility 的内容在 search 变 null 后仍会被画完退场，
             * 所以这里要留住最后一次的有效 state，不能直接用可空的 search。
             */
            val lastState = remember { mutableStateOf(search) }
            if (search != null) lastState.value = search
            lastState.value?.let { st ->
                SearchPanel(
                    state = st,
                    onClose = onCloseSearch,
                    onNeedWindowFocus = onNeedWindowFocus,
                )
            }
        }

        /*
         * ==================== 球层（最后一个子项 = 画在最上面） ====================
         *
         * 传的是**屏幕坐标**再减去窗口原点？不 ——
         * OrbOverlayLayer 内部统一用窗口坐标，液态玻璃那步它自己加回 windowOrigin。
         * 所以这里传窗口内坐标。
         */
        /*
         * ==================== 球层：参数装配隔离在独立 composable ====================
         *
         * 以前这里直接内联调用。问题：`OrbOverlayLayer` 里每帧都在写自己的
         * Compose state（scale/alpha/waveState），而**参数是在这个函数体里算的**，
         * 一旦它因为别的原因重组，整块 `Box { when(payload) { ... } }` 都会参与，
         * 里面挂着的选词面板、词块动画也跟着重算 —— 波纹扩散期间每秒 60 次的
         * 抖动就是这么来的。
         *
         * 抽成 [OrbLayerSlot] 之后，坐标换算只发生在它内部，
         * 球层内部的帧回调再怎么跳，也不会把父级和面板拖进重组。
         */
        val mountOrb = orbAnimationState?.shouldMount(orbPresentationReady)
            ?: (orbPresentationReady && !expanded && payload !is OverlayPayload.Failure)
        if (mountOrb) OrbLayerSlot(
            isHolding = orbHold,
            holdSignal = holdSignal,
            releaseSignal = releaseSignal,
            orbXScreen = orbXScreen,
            orbYScreen = orbYScreen,
            onReleaseFinished = onOrbReleaseFinished,
            backdrop = orbBackdrop,
            windowOrigin = windowOrigin,
        )
    }
}

/**
 * 触点识别球：一颗玻璃球，画在长按的那个点上。
 *
 * 视觉全部在 [GlassOrb] 里：
 * - 球外背景压暗、球内那块保持原亮度（透镜感）；
 * - 球面一圈纯白白晕；
 * - 白晕外侧贴着一圈很淡的彩色光；
 * - 左上角一块裁剪在球内的镜面高光。
 *
 * ## 为什么传进去的是"目标点"而不是"球心"
 *
 * 用户要的手感是"拖这颗球像拖果冻"：球不能钉在手指上。
 * 所以这里的 `x/y` 只是**手指（目标）位置**，
 * 球心由 [GlassOrb] 内部的弹性跟随逼近，拖动时有落后、有惯性、有形变。
 *
 * 这里只负责两件事：入场的弹簧放大，和常驻的轻微呼吸。
 */
@Composable
private fun HaloAt(
    x: Float,
    y: Float,
    onDismiss: () -> Unit,
    /** 现在没有用（球自己读设置），保留参数是为了不动调用点。 */
    backdrop: android.graphics.Bitmap? = null,
    /** 同上。 */
    windowOrigin: Pair<Int, Int> = 0 to 0,
) {
    /*
     * ==================== 这里不画任何东西 ====================
     *
     * 球已经搬到 [OrbOverlayLayer]，并且画在整棵树的**最上面**
     * （见本文件根 Box 的最后一个子项）。
     *
     * ## 为什么必须搬走
     *
     * 这个 composable 只在"还没展开面板"时挂载。松手那一刻
     * `expanded` 变 true → HaloAt 被整个移除 → 球当场消失，
     * 于是"松手向外扩开 + 渐隐"根本没有机会播，看到的永远是"啪一下没了"。
     *
     * 搬成独立一层之后：
     *
     * - 球的生死由自己的弹簧状态（[OrbSpring]）决定，不再跟面板挂载绑定；
     * - 松手只是把"该显示"从 true 翻成 false，球借这个边沿开始退场；
     * - 面板可以立刻出现，球在它上方把 0.46 秒的退场播完，互不阻塞
     *   （不用把面板延后 0.46s，那样会显得卡）。
     *
     * ## 为什么还留着这个空函数
     *
     * 上层有两个调用点（pending 分支、result 未展开分支），
     * 它们的**挂载／卸载时机**还兼着别的职责（决定面板出不出现）。
     * 直接删掉函数就得改那两处的结构，风险大于收益 ——
     * 先留成空壳，比"顺手重构"安全。
     */
}

/**
 * 面板外壳：黑底圆角卡 + 顶部工具栏 + 内容 + 缩回触点的退场动画。
 *
 * 退场方向和进场相反：整块缩回**当初长按的那个点**并淡出。
 * 返回手势、点关闭、点空白处，三种方式都走这一条路径。
 */
@Composable
internal fun PanelScaffold(
    result: CaptureResult,
    closing: Boolean,
    onDismiss: () -> Unit,
    toolBar: @Composable () -> Unit,
    /**
     * 进场是否跳过动画，直接以最终尺寸/透明度呈现。
     *
     * ## 为什么需要
     * 搜索小窗弹出时，下层那扇选词窗是由 SearchActivity 用本组件**重画**的。
     * 若照常播入场弹簧，用户会看到"选词窗又弹出来了一次" ——
     * 明明它本来就该在那儿，只是被搜索窗盖住了下半截。
     *
     * 置 true 时 progress 直接从 1 开始，不播任何动画，做到无痕叠加。
     *
     * 注意：它必须排在 `content` **之前**是无法做到的 ——
     * `content` 是尾随 lambda（调用处写成 `) { modifier -> }`），
     * 必须保持在参数表最后。所以这里把它放在 `content` 之后。
     */
    skipEnterAnimation: Boolean = false,
    /**
     * 是否处于编辑态。
     *
     * 按 bigbang-nova/docs/edit-mode-transition-animation.md：
     * 编辑态转场不是 clip-reveal，而是**同一张居中浮板插值几何量** ——
     * 高度（窗口高 − 128dp → 满屏）、圆角（30dp → 0）、纵向偏移（10dp → 0）。
     * 宽度本来就接近满屏、居中，所以观感就是"卡片沿上下摊平成满屏"。
     */
    isEditMode: Boolean = false,
    /**
     * 编辑页是否正在退场。
     *
     * 退场时高度插值（`editP`）要从满屏收回到 76%，
     * 让「上下往里缩」与进入「上下展开」走同一段动画的反向。
     */
    editExiting: Boolean = false,
    /**
     * 底部区域（可选）。
     *
     * 用户要求把「取消选择」的叉放到**底栏下沿居中**，
     * 而不是挤在顶部工具条里。这里给面板提供一个固定的底部槽位，
     * 内容由调用方决定，没有就完全不占空间。
     */
    bottomBar: (@Composable () -> Unit)? = null,
    content: @Composable (Modifier) -> Unit,
) {
    val config = LocalConfiguration.current
    val density = LocalDensity.current
    /*
     * ==================== 这里只剩「退场」一条 ====================
     *
     * ## 为什么入场从本组件里彻底删掉
     *
     * 之前入场 alpha 被乘了**两次**：
     *
     *   外层 hardReveal/panelReveal: alpha = q       (650ms，0→1)
     *   PanelScaffold.progress:      alpha = p * p   (340ms，0→1)
     *
     * 两层都从 0 起步、相乘就是 α² 级别的衰减：
     *
     *   t=100ms  q=0.070 × p²=0.351 → 2.5%
     *   t=150ms  q=0.193 × p²=0.690 → 13.3%
     *   t=340ms  q=0.803 × p²=1.000 → 80.3%
     *
     * 前 150ms 屏幕上几乎什么都没有，然后"呼"一下跳到 80% ——
     * 这就是"看起来没有过渡、直接闪出来"的真正原因，
     * 和缓动曲线、时长、AnimatedVisibility 全都无关。
     *
     * ## 现在
     *
     * 入场全归外层 `panelReveal` 一条（650ms）；
     * 本组件只保留退场用的 `closeProgress`（210ms，缩回触点）。
     * 一条通道，就不可能再被乘第二次。
     */
    val closeProgress = remember { Animatable(1f) }

    LaunchedEffect(closing) {
        if (closing) {
            closeProgress.animateTo(
                0f,
                tween(CLOSE_DURATION_MS.toInt(), easing = FastOutSlowInEasing),
            )
        } else {
            closeProgress.snapTo(1f)
        }
    }

    /*
     * ==================== 缩放原点必须用**面板自身坐标系** ====================
     *
     * `TransformOrigin(originX, originY)` 的取值是相对**被缩放节点（面板）**
     * 的 0..1 比例，不是相对屏幕。所以正确算法只有一条：
     *
     *   触点（转 dp） → 减掉面板左上角在窗口里的位置 → 再除以面板宽高
     *
     * 旧实现是 `result.x / density / screenW`，两个错误叠在一起：
     *
     * 1. **分母用错**：`config.screenWidthDp/HeightDp` 是整屏 dp
     *    （393.8 × 852.9），而 `result.x/y` 是**窗口内坐标**
     *    —— 已减过 `windowOrigin`（HyperOS 上 windowOrigin=(0,152)，
     *    窗口实际只有 2620px = 806.2dp 高）。分子分母基准不同。
     * 2. **漏掉居中偏移**：面板只占 94%×76% 并居中，
     *    四周各有留白，这段偏移完全没有被算进去。
     *
     * 两个错误合起来，原点被推到面板右下方。面板从那个点放大入场，
     * 视觉上就是"炸开的位置比手指偏右下一点点"（实测偏差约 -21, +58）。
     *
     * 现在改用 BoxWithConstraints 拿**窗口真实尺寸**，
     * 在同一个坐标系里算完再转成 0..1，位置严格等于触点。
     */
    BoxWithConstraints(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = androidx.compose.ui.Alignment.Center,
    ) {
        /*
         * 宽高改成"按可用空间取上限"。
         *
         * 旧实现写死 94% 屏宽 / 76% 屏高。横屏时 76% 屏高只有 ~250dp，
         * 工具栏（52dp）+ 两条分割线就把内容区挤没了；
         * 分屏 / 小折叠屏同样会溢出错位。
         * 这里按下限与上限双重约束，保证内部至少有 240dp 内容空间。
         *
         * 基准从 config 换成 maxWidth/maxHeight（本窗口实际可用尺寸）：
         * 用整屏高度会让面板比可见区域还高，底部被裁掉一截。
         */
        /*
         * ==================== 编辑态几何动画 ====================
         *
         * ## 为什么不能用 animateFloatAsState
         *
         * `PanelScaffold` 在编辑态是**首次组合**（编辑页和大爆炸页在
         * `PanelContentByKind` 里是两个分支，切换时整棵子树换掉）。
         * `animateFloatAsState` 首次组合时 `targetValue = 1f` 会**直接取终态**，
         * Compose 不会补一段 0→1 —— 于是只画一帧，用户看到的就是"没有过渡，一帧过去"。
         *
         * 换成 `Animatable`：初始值显式给 0，再用 `LaunchedEffect` 推到 1，
         * 首帧一定是 0，动画由我们自己驱动，不依赖"之前是否在组合树里"。
         */
        val editProgress = androidx.compose.runtime.remember {
            androidx.compose.animation.core.Animatable(0f)
        }
        /*
         * ==================== 退场也要归 0（2026-11-29） ====================
         *
         * 用户要求「退出是平滑的上下往里缩小」，也就是进入那段高度动画的反向。
         *
         * `editP` 原本只跟 `isEditMode`。编辑退场时 `isEditMode` 仍是 true（会话还没销毁），
         * 所以它停在 1、`panelHeight` 保持满屏；真正在收的是编辑页内部那套
         * `editGrow`。两套几何各管一段，接缝处就不连贯。
         *
         * 现在把 `editExiting` 一并纳入：退场一开始 `editP` 就朝 0 跑，
         * `panelHeight` 从 fullHeight 平滑收回到 normalHeight（76%），
         * 上下两条边同时向内靠拢 —— 与进入完全同一段动画的反向。
         */
        androidx.compose.runtime.LaunchedEffect(isEditMode, editExiting) {
            editProgress.animateTo(
                targetValue = if (isEditMode && !editExiting) 1f else 0f,
                animationSpec = tween(
                    durationMillis = if (editExiting) {
                        com.hyperboom.ui.overlay.EditExit_TIMING_MS.toInt()
                    } else 300,
                    easing = FastOutSlowInEasing,
                ),
            )
        }
        // 读取值才会触发重组（Animatable.value 是 State 支持的）。
        val editP = editProgress.value
        val normalWidth = (maxWidth.value * 0.94f).coerceIn(240f, 640f)
        val normalHeight = (maxHeight.value * 0.76f).coerceIn(240f, 900f)
        // 文档：非全屏留白 72dp / 56dp，编辑态满屏。
        val fullHeight = (maxHeight.value - 0f).coerceIn(normalHeight, maxHeight.value)
        val panelWidth = normalWidth + (maxWidth.value - normalWidth) * editP
        val panelHeight = normalHeight + (fullHeight - normalHeight) * editP
        val panelOffsetYDp = 10f * (1f - editP)
        val panelCornerDp = 30f + (devicePanelCorner().value - 30f) * editP

        /*
         * 诊断：把几何插值的每帧值打出来。
         *
         * "只有一帧"有两种可能，日志能直接区分：
         * - 如果 editProgress 走了 0→1 的多帧但高度不变 → 目标值相等（满屏与普通态一样高）；
         * - 如果 editProgress 直接是 1 → animateFloatAsState 没有从 0 起步（首帧即终值）。
         */
        /* 面板在窗口里的左上角（居中）：把触点换算到面板坐标系要用它。 */
        val panelLeftDp = (maxWidth.value - panelWidth) / 2f
        val panelTopDp = (maxHeight.value - panelHeight) / 2f

        /* result.x/y 已是窗口内 px；转 dp 后减面板左上角，再归一化。 */
        val touchXdp = result.x / density.density
        val touchYdp = result.y / density.density
        val originX = ((touchXdp - panelLeftDp) / panelWidth).coerceIn(0f, 1f)
        val originY = ((touchYdp - panelTopDp) / panelHeight).coerceIn(0f, 1f)
        androidx.compose.foundation.layout.Column(
            modifier = Modifier
                .width(panelWidth.dp)
                .height(panelHeight.dp)
                .offset(y = panelOffsetYDp.dp)
                .graphicsLayer {
                    /*
                     * ==================== 编辑态转场不能被这一层吃掉 ====================
                     *
                     * 根因：下面这段是"首次入场 / 退场"的 scale+alpha，
                     * 入场时 closeProgress 恒为 1，所以它对**普通**入场无影响；
                     * 但编辑态面板是同一个 PanelScaffold 实例，几何动画
                     * （高度/圆角/偏移，300ms）在它下面画，而这一层是 1.0 恒定 ——
                     * 结果是几何量确实在变，却因为父层没有参与而看不出伸缩，
                     * 用户看到的正是"一帧直接过去"。
                     *
                     * 现在：编辑态时把这段整体让给几何插值 ——
                     * scale 恒 1、alpha 恒 1，不参与、不覆盖。
                     */
                    /*
                     * 入场动画全部移到外层 AnimatedVisibility（fadeIn + slideIn）。
                     *
                     * ## 为什么这里什么都不做
                     *
                     * 之前这里做 scale(0.05→1) + alpha(p²)，和外层的 fadeIn 叠加：
                     * 两个透明度相乘，前 60% 时间几乎全透明，最后一瞬才跳到可见
                     * —— 用户看到的"直接闪出来"就是这么来的。
                     * 实测日志（PanelAnim）证明动画本身在完整播放 346ms，
                     * 问题不在"有没有播"，而在"三层动画叠加后没有一段是清晰可见的"。
                     *
                     * 现在入场只走外层一条 400ms 的 fadeIn + slideIn，
                     * 时间轴干净、可见，也好调。
                     */
                    /*
                     * 只用退场进度。入场时 closeProgress 恒为 1，
                     * 所以这里对入场没有任何影响 —— alpha 的正主是外层。
                     *
                     * 退场仍然保留"缩回触点 + 淡出"：
                     * 用户明确说过关闭的过渡是好的，别动。
                     */
                    val p = closeProgress.value
                    if (isEditMode) {
                        // 编辑态：几何插值是唯一动效通道，这层保持满尺寸/不透明。
                        scaleX = 1f
                        scaleY = 1f
                        alpha = 1f
                    } else {
                        val s = 0.05f + 0.95f * p
                        scaleX = s
                        scaleY = s
                        alpha = p
                    }
                }
                                /* 面板四角跟随设备屏幕圆角，不再写死 18dp。 */
                .clip(RoundedCornerShape(panelCornerDp.dp))
                .background(PanelColors.surface),
        ) {
            toolBar()
            /*
             * 参考图里内容区上下各有一条细边框（工具栏下方 + 底部工具栏上方），
             * 把正文夹在中间，视觉上更有"卡片内部"的层次。
             * 用 divider 色，1dp，不抢内容。
             */
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(PanelColors.divider),
            )
            // 内容区自己占剩余空间，不要 fillMaxSize：
            // 否则内容会盖到工具栏下面，浮动按钮算"上方空间"时也不准。
            content(Modifier.fillMaxWidth().weight(1f))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(PanelColors.divider),
            )
            /*
             * 底部槽位：取消按钮放在这里，水平居中于面板下沿。
             * 用 wrapContentWidth + Center 而不是 fillMaxWidth 里的居中，
             * 是为了让按钮本身宽度只占自己那一块，点击区域不外溢。
             */
            if (bottomBar != null) {
                androidx.compose.foundation.layout.Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = androidx.compose.ui.Alignment.Center,
                ) {
                    bottomBar()
                }
            }
        }
    }
}

/**
 * 按 [CaptureResult.kind] 分发到具体面板。
 *
 * ## 为什么单独抽成函数
 *
 * 直接挂载真实面板，不再先绘制空白占位卡片。
 * 首次组合、测量完成后，外层才启动统一入场动画。
 */
@Composable
private fun PanelContentByKind(
    result: CaptureResult,
    local: CaptureResult,
    closing: Boolean,
    onDismiss: () -> Unit,
    onCopy: (String) -> Unit,
    onShare: (String) -> Unit,
    onSearch: (String, Int) -> Unit,
    onOpenApp: (String) -> Unit,
    onAppInfo: (String) -> Unit,
    onRetryOcr: () -> Unit,
    onPagePrevious: () -> Unit,
    onPageNext: () -> Unit,
    chipSelection: Set<Int>,
    onChipSelectionChange: (Set<Int>) -> Unit,
    restoreSplitSignal: Int,
    onSplitActiveChange: (Boolean) -> Unit,
    editSession: EditSessionState?,
    /** 编辑页是否正在播退场动画（true 时几何量倒放回小卡片，会话尚未销毁）。 */
    editExiting: Boolean = false,
    onEnterEdit: (String) -> Unit,
    onEditSessionChange: (EditSessionState) -> Unit,
    onExitEdit: (Boolean) -> Unit,
    onRequestKeyboard: () -> Unit,
    /** 收起编辑模式的键盘（键盘键是开关）。 */
    onDismissKeyboard: () -> Unit = {},
    /** 转场残影数据（切编辑前快照的词块）。 */
    ghosts: List<ChipGhostSeed> = emptyList(),
    onGhostsDone: () -> Unit = {},
    /** 进入编辑前把词块快照交出去。 */
    onCaptureGhosts: (List<ChipGhostSeed>) -> Unit = {},
) {
    when (result.kind) {
        CaptureResult.Kind.APP ->
            AppPanel(local, closing, onDismiss, onCopy, onOpenApp, onAppInfo)
        CaptureResult.Kind.IMAGE ->
            ImagePanel(local, closing, onDismiss, onCopy, onRetryOcr)
        CaptureResult.Kind.REGION ->
            RegionPanel(local, closing, onDismiss, onCopy, onRetryOcr)
        CaptureResult.Kind.TEXT ->
            /*
             * 编辑态接管：编辑页替换整块选词面板。
             *
             * 用 if/else 而不是叠加 —— 编辑页是**模式切换**，不是浮层。
             * 叠加会让下面的词块继续吃手势，用户拖动时会同时触发选中。
             */
            /*
             * 转场：编辑页与词块残影叠在同一个 Box 里。
             *
             * ## 为什么必须叠在**同一层**
             * 残影的坐标是在 TextPanel 内容区里量出来的（见 snapshotChips）。
             * 放到面板外面去画，就要再做一次坐标系换算，
             * 稍有偏差整层残影就整体偏移 —— 而这种动画只有 300ms，
             * 偏一点就完全看不出"是从原来那些词块飞出去的"。
             */
            Box(Modifier.fillMaxSize()) {
                /*
                 * ==================== 保留最后一帧的编辑会话 ====================
                 *
                 * 用户报「播放完返回的残影后会闪一下才回到大爆炸，没有平滑的缩放」。
                 *
                 * 根因：`editSession` 由控制器在退场 300ms 后置 null，
                 * 而这一行是 `if (editSession != null)` ——
                 * 一旦变 null，**整棵编辑页子树当帧被拆掉**，
                 * 同一帧换上 `TextPanel`。飞回动画与实际拆除落在同一帧，
                 * 中间没有任何重叠，于是肉眼看到"闪一下"。
                 *
                 * 现在缓存最后一次非 null 的会话：退场期间继续用它可以正常渲染
                 * （`reflow` 反向飞到 0、残影淡出），等动画整个跑完再真正切走。
                 */
                val lastSessionRef = androidx.compose.runtime.remember {
                    androidx.compose.runtime.mutableStateOf<EditSessionState?>(null)
                }
                if (editSession != null) lastSessionRef.value = editSession
                val renderSession = editSession ?: if (editExiting) lastSessionRef.value else null
                /*
                 * ==================== 大爆炸面板：退场期间提前挂在编辑页**下面** ====================
                 *
                 * 用户报「返回残影飞回后，爆炸窗口一帧过」。
                 *
                 * 根因：退场动画期间下面是空的，只有残影；等 `endEdit()` 把会话置 null，
                 * TextPanel 才第一次组合，于是在最后一帧凭空出现。
                 *
                 * 进入的顺序是：大爆炸面板在下 → 编辑页在上，从 76% 长到满屏。
                 * 退出要完全倒放：退场一开始大爆炸面板就必须已经在编辑页下面，
                 * 编辑页缩回 76% 并淡出，露出它。
                 *
                 * 必须写在编辑页分支**之前**（Box 后写的盖在上面），
                 * 且退场期间与退场结束后是同一个调用点，会话销毁时 TextPanel 不重新组合，也就不闪。
                 */
                if (renderSession == null || editExiting) TextPanel(
                    result = local,
                    closing = closing,
                    onDismiss = onDismiss,
                    onCopy = onCopy,
                    onShare = onShare,
                    onSearch = onSearch,
                    hasPrevious = false,
                    hasNext = false,
                    onPagePrevious = onPagePrevious,
                    onPageNext = onPageNext,
                    externalSelection = chipSelection,
                    onSelectionChange = onChipSelectionChange,
                    restoreSplitSignal = restoreSplitSignal,
                    onSplitActiveChange = onSplitActiveChange,
                    onEnterEdit = onEnterEdit,
                    /* 恒为 false：它始终是 76% 的普通尺寸，由上层编辑页收缩去露出它。 */
                    editing = false,
                    onTransitionSnapshot = onCaptureGhosts,
                )
                if (renderSession != null) {
                    /*
                     * ==================== 编辑态几何转场（真正执行的那一条） ====================
                     *
                     * 之前这里只有 `Box(fillMaxSize) { BoomEditPanel }` ——
                     * 一个满屏矩形，**没有任何几何动画代码**。
                     *
                     * 我前面在 `PanelScaffold` 里加的 `isEditMode` / `editProgress` 插值，
                     * 在编辑态**一行都执行不到**：`PanelScaffold` 只被 `TextPanel` 调用，
                     * 而 `TextPanel` 只在 `editSession == null` 的分支里出现。
                     * （`TextPanel(editing = editSession != null)` 传进去恒为 false。）
                     * 这就是「改了没区别 / 一帧直接过去」的真正原因。
                     *
                     * 现在把文档里那套几何插值补在这里 —— 编辑态自己就是"那张浮板"：
                     *
                     *   高度   maxHeight × 0.76  →  maxHeight
                     *   圆角   30dp              →  devicePanelCorner()
                     *   偏移   +10dp             →  0
                     *
                     * 300ms / FastOutSlowIn。用 `Animatable` 显式从 0 起步，
                     * 因为这段代码在进入编辑时**首次组合**，`animateFloatAsState`
                     * 首帧就会取终态、不补动画。
                     *
                     * 内容按**终态尺寸**排版（不跟着变矮），由外层 clip 露出中间那段，
                     * 于是文字在动画期间不会重排 —— 文档 §4 第 2 条。
                     */
                    val editGrow = androidx.compose.runtime.remember {
                        androidx.compose.animation.core.Animatable(0f)
                    }
                    /*
                     * 进场 300ms → 1；退场 260ms → 0。
                     *
                     * key 用 `editExiting`：退出时 `editSession` 还非 null（由控制器
                     * 延迟 260ms 才销毁），所以这里能把几何量倒放回去，
                     * 而不是"啪一下"被拆掉。
                     */
                    androidx.compose.runtime.LaunchedEffect(editExiting) {
                        editGrow.animateTo(
                            targetValue = if (editExiting) 0f else 1f,
                            animationSpec = androidx.compose.animation.core.tween(
                                durationMillis = if (editExiting) {
                                    EditExit_TIMING_MS.toInt()
                                } else 300,
                                /* 退出用时间反转的同一条曲线 = 进入录像倒放。 */
                                easing = if (editExiting) {
                                    reversedEasing(FastOutSlowInEasing)
                                } else FastOutSlowInEasing,
                            ),
                        )
                    }
                    val grow = editGrow.value
                    /*
                     * ==================== 圆角：展开到位后归零 ====================
                     *
                     * 旧实现：`30f + (devicePanelCorner - 30f) * grow`，
                     * 展开完成（grow=1）时仍是 devicePanelCorner，
                     * 于是面板顶部保持圆角，和状态栏顶带之间露出一块
                     * 矩形与圆角的缝隙 —— 用户报的「衔接处存在圆角，
                     * 展开后应该消失」就是这条。
                     *
                     * 现在让圆角随 grow 反向收敛到 0：
                     * - grow=0（刚入场）：30dp，像一张卡片飘进来；
                     * - grow=1（展开完成）：**0**，与状态栏直接连成一片。
                     *
                     * 底部本来就不需要圆角（用户确认「只有顶部有圆角」），
                     * 所以只对顶部两个角生效。
                     */
                    val cornerNow = (devicePanelCorner().value * (1f - grow)).coerceAtLeast(0f)
                    val topOnlyCorner = RoundedCornerShape(
                        topStart = cornerNow.dp,
                        topEnd = cornerNow.dp,
                        bottomStart = 0.dp,
                        bottomEnd = 0.dp,
                    )
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                clip = true
                                shape = topOnlyCorner
                                /*
                                 * 透明度曲线分入场/退场两段。
                                 *
                                 * 入场：前 40% 就拉到不透明（避免"淡入看不见"）。
                                 * 退场：**不能**用同一条 —— 退场时 grow 从 1 降到 0，
                                 * 若仍用 grow/0.4，则在 grow 掉到 0.4 以下时
                                 * 透明度会从 1 突降到 0，看起来像"突然消失"而不是"收起"。
                                 * 退场改成随 grow 线性淡出，收拢与变淡同步完成。
                                 */
                                /*
                                 * 进出共用同一条公式：grow 在退出时是进入的时间倒放，
                                 * 所以 alpha 也自然是进入的倒放（最后 40% 行程里淡出，
                                 * 露出下面已经挂好的大爆炸面板）。
                                 */
                                alpha = (grow / 0.4f).coerceIn(0f, 1f)
                            },
                        contentAlignment = androidx.compose.ui.Alignment.Center,
                    ) {
                        val fullH = maxHeight
                        // 0.76 → 1.0；起点留 6% 窄边，第一帧就有内容。
                        val hFactor = 0.76f + 0.24f * grow
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(fullH * hFactor)
                                .offset(y = (10f * (1f - grow)).dp),
                        ) {
                            // 内容按终态高度排版，再被外层裁出中间一段。
                            Box(Modifier.fillMaxWidth().height(fullH)) {
                                BoomEditPanel(
                                    session = renderSession,
                                    onSessionChange = onEditSessionChange,
                                    onExit = onExitEdit,
                                    onRequestKeyboard = onRequestKeyboard,
                                    onDismissKeyboard = onDismissKeyboard,
                                    // 残影的原词块坐标：进入时逐字卡从旧词位置收缩到位，退出时反向飞回。
                                    ghosts = ghosts,
                                    editExiting = editExiting,
                                    onCopyText = onCopy,
                                    onShareText = onShare,
                                )                            }
                        }
                    }
                    /*
                     * 这里原本叠一层 `EditGhostOverlay`（旧的整词块残影）。
                     *
                     * ## 2026-11-30 整层移除（逐帧复核视频后的结论）
                     *
                     * 视频 24fps 里进入和退出各有一段**同一份文字被画两遍**：
                     *
                     *   进入 f16~f18 亮像素 82987 → 99484 → 90701（终态 81574）
                     *   退出 f50~f52 亮像素 75601 → 101218 → 84797
                     *
                     * 原因：残影层画的是"原词块"，而逐字卡的起点/终点
                     * `entryRect` **就是原词块**（`editVisualRect` 的 `reflow = 0`）。
                     * 进入时逐字卡从它身上摊开、退出时往它身上收回，
                     * 中间那 220ms 两层就完全叠在一起 —— 用户看到的"重影"。
                     *
                     * 位移全部由 `BoomEditPanel` 的 `reflowAnim` 负责（0↔1，300ms），
                     * 残影层只做透明度、不产生任何位移，删掉它动画一点没少。
                     *
                     * `ghosts` 本身仍然保留：它给 `BoomEditPanel` 提供
                     * `entryRect`（逐字卡飞入/飞回的起止坐标），只是不再单独画出来。
                     */
                }
            }
    }
}

/**
 * 球层装配壳。
 *
 * ## 为什么单独抽出来
 *
 * 坐标换算（屏幕 → 窗口）本身很便宜，但它读的是 [orbXScreen]/[orbYScreen]，
 * 而这两个值随每次长按变化。放在 `BoomOverlayContent` 的 `Box` 里，
 * 任何一次变化都会让整个 `when(payload)` 重新执行一遍 ——
 * 面板、搜索窗、词块全在被牵动的范围内。
 *
 * 收到这个壳里之后，重组范围只到壳和球层，父级与面板不受影响。
 * 这是"波纹期掉帧"的第二个来源：不只是 GPU 在算，CPU 也在每帧重组整棵浮层子树。
 */
@Composable
private fun OrbLayerSlot(
    isHolding: Boolean,
    holdSignal: Int,
    releaseSignal: Int,
    orbXScreen: Float,
    orbYScreen: Float,
    onReleaseFinished: (Int) -> Unit,
    backdrop: android.graphics.Bitmap?,
    windowOrigin: Pair<Int, Int>,
) {
    OrbOverlayLayer(
        isHolding = isHolding,
        holdSignal = holdSignal,
        releaseSignal = releaseSignal,
        targetX = orbXScreen - windowOrigin.first,
        targetY = orbYScreen - windowOrigin.second,
        onReleaseFinished = onReleaseFinished,
        backdrop = backdrop,
        windowOrigin = windowOrigin,
    )
}
