package com.hyperboom.ui.overlay

import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import kotlinx.coroutines.launch
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hyperboom.core.SelectionPalette
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * 文本编辑页。视觉基准：`/sdcard/DCIM/ScreenRecorder/Screenrecorder-2026-11-25-13-25-43-111.mp4`
 * 逐帧测量，几何与时长同时对齐 NovaText 源码：
 *
 * - 浮动光标条 `BigCursorView`：按键 47×51dp、间距 7dp、边距 8dp，
 *   光标槽位 [cursorHandleSlot] / 条带左端 [cursorControlsLeft]，手柄 47×109dp；
 * - 视频实测（1280px 宽，2.75dp 比例）：按键直径 94px ≈ 34dp，间隔 50px ≈ 18dp，
 *   所以这里取 51dp 动作框 + 7dp 间距（代码）但**去掉 47dp 的额外宽度**，
 *   改用视频量到的 34dp 圆 + 18dp 步进，见 [KeyDiameter]/[KeyStep]；
 * - 词块：33dp 高、18.5dp 宽、5dp 间距、4dp 圆角，首行距顶部栏 43dp；
 * - 光标插入条：纯蓝色 7×47dp（`boom_cursor` 21×47px @xxhdpi）；
 * - 按键按压 0.92 / 70ms 按下、120ms 回弹；光标位移 `DecelerateInterpolator(1.5f)` 150ms。
 *
 * 目前只有前端表现：拖动光标会改本地光标偏移，按键只做按压反馈，不接剪贴板/输入法/文本编辑后端。
 */
@Composable
internal fun BoomEditPanel(
    session: EditSessionState,
    onSessionChange: (EditSessionState) -> Unit,
    onExit: (keep: Boolean) -> Unit,
    onRequestKeyboard: () -> Unit,
    /** 收起键盘。键盘键是开关，已显示时点击走这里。 */
    onDismissKeyboard: () -> Unit = {},
    ghosts: List<ChipGhostSeed> = emptyList(),
    /**
     * 是否正在退场。
     *
     * 退场期间编辑页仍在组合（由控制器延迟销毁会话保证），
     * 逐字卡的排版动画据此**反向播放**，让文字飞回原词块位置。
     */
    editExiting: Boolean = false,
    /** 复制到剪贴板。交给控制器做「写盘 + 焦点兜底」，编辑页不自己抢焦点。 */
    onCopyText: (String) -> Unit = {},
    /** 分享当前文本或选区。 */
    onShareText: (String) -> Unit = {},
) {
    /*
     * ==================== 系统栏必须自己填实 ====================
     *
     * 编辑页跑在 `TYPE_APPLICATION_OVERLAY` 浮层窗口里，且窗口
     * `fitInsetsTypes = 0` —— 拿不到也吃不到 `WindowInsets.systemBars`。
     * 于是状态栏与导航栏那两条带子**直接透出下层应用的画面**：
     * 用户看到的就是"顶部/底部是透明的，能看见后面的 App"。
     *
     * 这里从系统自己问高度（与 BoomOverlayContent 里的取法一致），
     * 用 [EditColors.SystemBarBg] 铺两条实色带，并把内容整体内缩，
     * 保证没有任何内容被状态栏/导航栏压住。
     */
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    val systemBarPx = androidx.compose.runtime.remember(ctx) {
        val insetsFromWindow = runCatching {
            val wm = ctx.getSystemService(android.view.WindowManager::class.java)
            val insets = wm.currentWindowMetrics.windowInsets
            val bars = insets.getInsetsIgnoringVisibility(
                android.view.WindowInsets.Type.systemBars() or
                    android.view.WindowInsets.Type.displayCutout(),
            )
            bars.top to bars.bottom
        }.getOrDefault(0 to 0)
        val res = ctx.resources
        val statusId = res.getIdentifier("status_bar_height", "dimen", "android")
        val navId = res.getIdentifier("navigation_bar_height", "dimen", "android")
        val statusFallback = if (statusId != 0) res.getDimensionPixelSize(statusId) else 0
        val navFallback = if (navId != 0) res.getDimensionPixelSize(navId) else 0
        (if (insetsFromWindow.first > 0) insetsFromWindow.first else statusFallback) to
            (if (insetsFromWindow.second > 0) insetsFromWindow.second else navFallback)
    }
    val topBand = with(density) { systemBarPx.first.toDp() }
    val bottomBand = with(density) { systemBarPx.second.toDp() }

    /*
     * ==================== 键盘是否在显示 ====================
     *
     * 键盘键是**开关**，需要知道键盘当前在不在。
     *
     * ## 为什么不能挂 rootView 的 OnApplyWindowInsetsListener
     *
     * 上一版就是那么写的，结果把 Compose 自己挂的监听器**覆盖掉**了 ——
     * Compose 内部靠它分发 insets，被覆盖后整棵视图树的 inset 分发失效。
     *
     * ## 现在：insets 为主，本地意图兜底
     *
     * 1. 每帧读 `WindowInsets.ime` 的底部高度（Compose 会自动触发重组）；
     * 2. 叠加一个**用户意图**：点击瞬间先按意图翻转，等 insets 给出
     *    确定答案再以 insets 为准。
     *
     * 第 2 条是必需的。编辑页跑在 `TYPE_APPLICATION_OVERLAY` 窗口里，
     * 输入法挂在**另一个**窗口（[EditInputActivity]）上，系统常常
     * 根本不把 ime inset 发给浮层窗口 —— 光看 insets 会一直读到 0，
     * 于是每次点击都被判成"该弹出"，永远收不起来。
     */
    var keyboardShown by remember { mutableStateOf(false) }
    /** 未决意图；null 表示听 insets 的。 */
    var keyboardIntent by remember { mutableStateOf<Boolean?>(null) }
    val imeBottomPx = androidx.compose.foundation.layout.WindowInsets.ime
        .getBottom(density)
    androidx.compose.runtime.LaunchedEffect(imeBottomPx) {
        /*
         * insets 变了 → 系统给出了答案。
         *
         * 但要注意：在**没有** ime 信息的窗口上，这个值恒为 0，
         * LaunchedEffect 只会在首帧跑一次，不会把用户刚设的意图冲掉。
         */
        if (imeBottomPx > 0) {
            keyboardShown = true
            keyboardIntent = null
        } else if (keyboardIntent == null) {
            keyboardShown = false
        }
    }

    /*
     * ==================== 动作分发 ====================
     *
     * 顶栏、底栏、光标条上的每一个键都收敛到**这一个函数**。
     * 之前每个键的 onClick 是空 lambda（`{}`），点下去只有按压反馈、
     * 什么都没发生 —— 用户看到的就是"编辑页的键全是摆设"。
     *
     * 收敛到一处的另一个好处：同一个"删除"不会在两个入口有不同语义。
     */
    /*
     * 标记区间。编辑页只做**当次会话**的视觉标记，不落库 ——
     * 文本一变（下标失效）就整批清掉，避免标记飘到别人身上。
     */
    var marks by remember(session.text) { mutableStateOf<List<IntArray>>(emptyList()) }
    val toast: (String) -> Unit = { msg ->
        runCatching {
            android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    val readClipboard: () -> String = {
        runCatching {
            val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
            cm?.primaryClip?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
        }.getOrDefault("")
    }

    /*
     * ==================== 复制「吞入」动画的接线 ====================
     *
     * 复用大爆炸页同一个 [CopySwallowOverlay]：选中字卡的克隆在 300ms 内
     * 飞向复制键并缩小消失。这里只负责三件事：
     * 1. `swallowTrigger` 自增（作为动画身份，变了即从头播）；
     * 2. 把**当前选中字卡**的视觉矩形换算成根坐标交给动画层；
     * 3. 记住复制键中心（由工具栏回报）。
     */
    var swallowTrigger by remember { mutableStateOf(0) }
    var flyingChips by remember { mutableStateOf<List<FlyingChip>>(emptyList()) }
    var flyingTarget by remember { mutableStateOf<Offset?>(null) }
    var copyKeyCenter by remember { mutableStateOf<Offset?>(null) }
    /*
     * 点击复制那一帧要拿到**当场**的几何，不能等 LaunchedEffect 提交。
     *
     * 旧写法把上报放在正文区的 LaunchedEffect 里，点击时读到的可能是
     * 上一轮的列表：拖选刚松手就点复制，克隆会从旧位置起飞，
     * 或者干脆为空导致整个动画被跳过。
     * 现在正文区把「实时取值函数」直接交上来，点击时同步算。
     */
    var liveSelectionChips by remember { mutableStateOf<() -> List<FlyingChip>>({ emptyList() }) }
    /** 退格用：返回**即将被删除**的字符的飞行克隆（有选区则整段）。 */
    var liveDeleteChips by remember { mutableStateOf<() -> List<FlyingChip>>({ emptyList() }) }
    /** 退格键中心（根坐标），作为删除动画的落点。 */
    var deleteKeyCenter by remember { mutableStateOf<Offset?>(null) }
    /** 选中工具栏最左边那个垃圾桶键的中心（根坐标）。 */
    var trashKeyCenter by remember { mutableStateOf<Offset?>(null) }
    /** 本次吞入的目标键：复制与删除的收口键不同。 */
    var flyingKind by remember { mutableStateOf(SwallowTarget.Copy) }

    val performAction: (EditSymbol) -> Unit = { symbol ->
        val current = session
        val picked = EditOps.selectedText(current)
        fun needSelection(): Boolean {
            if (picked.isEmpty()) toast("先选中文字")
            return picked.isNotEmpty()
        }
        val next: EditSessionState? = when (symbol) {
            /* ---- 插入类 ---- */
            EditSymbol.Space -> EditOps.insert(current, " ")
            EditSymbol.Enter -> EditOps.insert(current, "\n")
            /* ---- 删除类 ---- */
            EditSymbol.Delete -> {
                /*
                 * 退格也播「吞入」：先把**即将被删的那个字**做成飞行克隆，
                 * 再执行删除。顺序不能反 —— 删完几何就没了。
                 *
                 * 有选区时删的是整段，所以按选中集合取；
                 * 无选区时只删光标前一个码点。
                 */
                flyingChips = liveDeleteChips()
                flyingTarget = deleteKeyCenter
                flyingKind = SwallowTarget.Delete
                if (flyingChips.isNotEmpty()) swallowTrigger += 1
                EditOps.deleteBefore(current) ?: run { toast("没有可删除的字符"); null }
            }
            EditSymbol.Trash -> if (needSelection()) {
                /*
                 * 垃圾桶删的是**选中文字**，动画就得飞向**垃圾桶自己**。
                 *
                 * ## 这里原来是错的（2026-12-01 用户报）
                 *
                 * 旧写法照抄了上面 `EditSymbol.Delete`（退格）的两行：
                 * `flyingTarget = deleteKeyCenter` / `SwallowTarget.Delete`。
                 * 于是点工具栏左上角的垃圾桶，选中的文字却飞向光标条上的
                 * 退格键 —— 完全不同的位置，飞过去还缩小消失，看着像动画跑错。
                 *
                 * 垃圾桶和退格是两个键：退格在正文右侧的光标条里，
                 * 垃圾桶在选中工具栏的最左端。落点必须分开跟踪。
                 */
                flyingChips = liveSelectionChips()
                flyingTarget = trashKeyCenter
                flyingKind = SwallowTarget.Trash
                if (flyingChips.isNotEmpty()) swallowTrigger += 1
                EditOps.deleteBefore(current) ?: run { toast("没有可删除的内容"); null }
            } else {
                null
            }
            /* ---- 剪贴板 ---- */
            EditSymbol.Copy -> {
                if (needSelection()) {
                    /*
                     * 无条件自增 trigger。
                     *
                     * 旧写法是 `if (flyingTarget != null) swallowTrigger += 1`，
                     * 而 `copyKeyCenter` 来自工具栏的 onGloballyPositioned，
                     * 首次组合/位置刚变时可能仍是 null —— 于是剪贴板写入了、
                     * 动画却被静默跳过。大爆炸页是无条件自增的。
                     * 落点为空由 [resolveSwallowTarget] 兜底。
                     */
                    flyingChips = liveSelectionChips()
                    flyingTarget = copyKeyCenter
                    flyingKind = SwallowTarget.Copy
                    swallowTrigger += 1
                    /* 应用内留一份副本：系统剪贴板读不到时粘贴用它兜底。 */
                    BoomClipboard.remember(picked)
                    onCopyText(picked)
                    toast("已复制 ${picked.length} 字")
                }
                null
            }
            EditSymbol.Cut -> if (needSelection()) {
                /* 先复制再删除：`picked` 是分支外取好的快照，不受删除影响。 */
                flyingChips = liveSelectionChips()
                flyingTarget = copyKeyCenter
                flyingKind = SwallowTarget.Copy
                swallowTrigger += 1
                /* 剪切也写了一份剪贴板，同样留内副本供粘贴回落。 */
                BoomClipboard.remember(picked)
                onCopyText(picked)
                EditOps.deleteBefore(current)
            } else {
                null
            }
            EditSymbol.Paste -> {
                /*
                 * 粘贴：先读**系统剪贴板**，读不到再回落到**应用内副本**。
                 *
                 * ## 为什么要有回落（2026-12-01）
                 *
                 * Android 10+ 只有持有窗口焦点的应用能读剪贴板，
                 * 没有焦点时 `getPrimaryClip()` 直接返回 null —— 不抛异常、不提示。
                 * 读回空串时旧代码走 `toast("剪贴板是空的")` 就返回 null，
                 * 而那个 toast 是系统 Toast，在服务上下文 + HyperOS 上常常根本不显示。
                 * 于是用户看到的就是：点了粘贴，什么都没发生。
                 *
                 * 现在系统读不到就用 [BoomClipboard] 里应用自己复制过的那份。
                 * 真机上已验证可用，诊断日志已移除。
                 */
                val systemText = readClipboard()
                val text = systemText.ifEmpty { BoomClipboard.lastCopied }
                if (text.isEmpty()) {
                    toast("剪贴板是空的")
                    null
                } else {
                    EditOps.insert(current, text)
                }
            }
            /* ---- 选区 ---- */
            EditSymbol.ClearSelection -> EditOps.updateSelection(current, null)
            EditSymbol.SelectAll -> EditOps.selectAll(current).takeIf { it !== current }
                ?: run { toast("没有文字"); null }
            /* ---- 历史 ---- */
            EditSymbol.Undo -> EditOps.undoEdit(current)
                ?: run { toast("没有可撤销的操作"); null }
            EditSymbol.Redo -> EditOps.redoEdit(current)
                ?: run { toast("没有可重做的操作"); null }
            /* ---- 光标 ---- */
            EditSymbol.MoveStart -> EditOps.updateCursorOffset(current, 0)
                ?: run { toast("光标已在开头"); null }
            EditSymbol.MoveEnd -> EditOps.updateCursorOffset(current, current.text.length)
                ?: run { toast("光标已在末尾"); null }
            /* ---- 顶栏 ---- */
            EditSymbol.Share -> {
                onShareText(picked.ifEmpty { current.text })
                null
            }
            EditSymbol.Mark -> {
                /*
                 * 标记：把**当前整段选区**记成持久高亮，再按一次取消。
                 *
                 * ## 这里原来是错的（审计 L1）
                 *
                 * 旧实现取 `EditOps.activeRange(current)`，那个函数只认
                 * `selectedRanges.firstOrNull { it[0] != it[1] }` —— **第一段**。
                 * 而复制、删除走的都是 `normalizedSelection`（全部段）。
                 * 于是逐字点选出不连续的几段后按标记，只有第一段被标上，
                 * 其余段静默丢掉。
                 *
                 * 现在统一走 `normalizeRanges(selectedRanges)`，与复制/删除同源。
                 */
                if (needSelection()) {
                    val pick = EditOps.normalizeRanges(
                        current.selectedRanges?.filter { it.size >= 2 } ?: emptyList(),
                    )
                    /* 已全部标过 → 整批取消；否则补齐没标过的那些段。 */
                    val allMarked = pick.isNotEmpty() && pick.all { r ->
                        marks.any { it[0] == r[0] && it[1] == r[1] }
                    }
                    marks = if (allMarked) {
                        marks.filterNot { m -> pick.any { it[0] == m[0] && it[1] == m[1] } }
                    } else {
                        EditOps.normalizeRanges(
                            marks + pick.map { it },
                        ).toList()
                    }
                    toast(if (allMarked) "已取消标记" else "已标记 ${pick.size} 段")
                }
                null
            }
            else -> null
        }
        next?.let(onSessionChange)
    }

    var panelOrigin by remember { mutableStateOf(Offset.Zero) }
    androidx.compose.foundation.layout.Box(
        Modifier.fillMaxSize()
            .background(EditColors.SystemBarBg)
            .onGloballyPositioned { panelOrigin = it.positionInRoot() },
    ) {
        Column(
            Modifier
                .fillMaxSize()
                // 上下各让出系统栏高度，内容全部落在安全区内。
                .padding(top = topBand, bottom = bottomBand),
        ) {
            EditTopBar(onExit, performAction)
            Box(
                Modifier.weight(1f).fillMaxWidth()
                    // 内容区比栏暗/亮一档，形成层次（见 EditColors.ContentBg）。
                    .background(EditColors.ContentBg),
            ) {
                EditCharacterBoard(
                    session, onSessionChange, ghosts, editExiting, performAction,
                    onLiveSelectionChips = { liveSelectionChips = it },
                    onLiveDeleteChips = { liveDeleteChips = it },
                    onCopyCenter = { copyKeyCenter = it },
                    onDeleteCenter = { deleteKeyCenter = it },
                    onTrashCenter = { trashKeyCenter = it },
                    swallowTrigger = swallowTrigger,
                    marks = marks,
                )
            }
            EditBottomBar(
                session, keyboardShown,
                onKeyboardIntent = { want ->
                    keyboardIntent = want
                    keyboardShown = want
                },
                onRequestKeyboard, onDismissKeyboard, performAction,
            )
        }
        /*
         * 复制「吞入」动画层：**画在最上面**，不参与布局。
         *
         * 与大爆炸页用同一个 [CopySwallowOverlay]，所以时长、缓动、
         * 缩小曲线、飞行目标点的算法完全一致。
         * `origin` 传面板原点 —— 克隆坐标是根坐标，必须换算回本层局部坐标，
         * 否则会画到面板外，看上去"动画没出现"。
         */
        CopySwallowOverlay(
            trigger = swallowTrigger,
            flyingChips = flyingChips,
            /* 落点回退：见 [swallowFallback] —— 目标键中心未上报时退回另一个键。 */
            targetCenter = resolveSwallowTarget(
                flyingTarget,
                swallowFallback(flyingKind, copyKeyCenter, deleteKeyCenter, trashKeyCenter),
            ),
            origin = panelOrigin,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/**
 * 顶部栏：返回、标题「编辑模式」、标记、分享。高度取自视频 28.5→64.5dp。
 *
 * ## 左上角只留一个箭头
 *
 * 原来左边是「返回」＋「关闭」两个键。用户要「左上角叉和大于号，留下＞」——
 * 意思是**只保留箭头、去掉 ×**，箭头本身仍是向左的 `＜`。
 * （我一度把箭头方向也翻成向右，被用户纠正「返回是＜符号反了」。）
 *
 * 两个键的语义本来就重叠：都走 `onExit`，区别只在是否提交改动。
 * 现在统一成一个「＜」，点它就退出并保留改动。
 */
@Composable
private fun EditTopBar(onExit: (keep: Boolean) -> Unit, performAction: (EditSymbol) -> Unit) {
    Box(
        Modifier.fillMaxWidth().height(EditMetrics.TopBarHeight)
            // 用户要求：顶部必须不透明，不能透出下面的内容（颜色跟随深浅色）。
            .background(EditColors.TopBarBg),
    ) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 视频实测：返回中心 x=99px≈36dp，图标约 40px≈14.5dp。
            EditVisualKey("返回", EditSymbol.Back) { onExit(true) }
            /*
             * 标题居中。
             *
             * ## 2026-12-01 修「编辑模式四个字没居中」
             *
             * 旧写法是 `Spacer(weight 1f) + 文字 + Spacer(weight 1f)`，
             * 两个 Spacer 平分的是**扣除左右内容之后**的剩余空间。
             * 左边只有一个返回键（28dp + 间距），右边有标记 + 分享两个键，
             * 右侧比左侧宽出近一个键 —— 于是标题被推向左边，看着偏。
             *
             * 现在用 `Box` 把标题绝对居中到整条顶栏，左右两组图标各自贴边，
             * 不再参与标题的定位。顶栏高度固定，所以不会影响别的。
             */
            Spacer(Modifier.weight(1f))
            // 视频：标记中心 1033px（图中 A 框），分享中心 1179px，间距 146px≈53dp。
            EditVisualKey("标记", EditSymbol.Mark) { performAction(EditSymbol.Mark) }
            Spacer(Modifier.width(EditMetrics.TopBarRightIconGap))
            EditVisualKey("分享", EditSymbol.Share) { performAction(EditSymbol.Share) }
        }
        BasicText(
            "编辑模式",
            style = TextStyle(
                color = BoomColors.textSecondary,
                fontSize = 20.sp,
            ),
            modifier = Modifier.align(Alignment.Center),
        )
    }
}

/** 底栏：撤销、重做居中，键盘靠右。高度取自视频 129px ≈ 47dp。 */
@Composable
private fun EditBottomBar(
    session: EditSessionState,
    /** 键盘当前是否显示：决定键盘键是"弹出"还是"收起"。 */
    keyboardShown: Boolean,
    /** 用户点击键盘键时的意图：先于系统反馈生效。 */
    onKeyboardIntent: (Boolean) -> Unit,
    onRequestKeyboard: () -> Unit,
    onDismissKeyboard: () -> Unit,
    performAction: (EditSymbol) -> Unit,
) {
    Box(
        Modifier.fillMaxWidth().height(EditMetrics.BottomBarHeight)
            .background(EditColors.BottomBarBg),
    ) {
        Column(Modifier.fillMaxWidth().height(1.dp).background(BoomColors.divider)) {}
        Row(
            Modifier.align(Alignment.Center).padding(top = 0.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 视频实测：撤销中心 562px≈204dp，重做中心 718px≈261dp，图标 40px≈14.5dp，略偏左于屏幕中线。
            val canUndo = session.getUndoSnapshots().isNotEmpty()
            val canRedo = session.getRedoSnapshots().isNotEmpty()
            EditVisualKey("撤销", EditSymbol.Undo, enabled = canUndo) {
                performAction(EditSymbol.Undo)
            }
            Spacer(Modifier.width(EditMetrics.BottomIconGap))
            EditVisualKey("重做", EditSymbol.Redo, enabled = canRedo) {
                performAction(EditSymbol.Redo)
            }
        }
        /*
         * 键盘键是**开关**。
         *
         * 点击时先立一个**意图**（[keyboardIntent]），再执行动作。
         *
         * ## 为什么必须加这个本地意图
         *
         * 编辑页在 `TYPE_APPLICATION_OVERLAY` 窗口里，而输入法挂在
         * [EditInputActivity] 那个窗口上 —— 系统**不会**把 ime inset
         * 发给浮层。所以只靠 insets 判断，"键盘是否显示"永远读到 false，
         * 每次点都被判成"该弹出"，看起来就像按钮完全没反应。
         *
         * 立意图后：点一次弹、再点一次收，行为立刻可预期。
         * 等 insets 真的变成非零时（或 Activity 全有全无时）再以系统为准。
         */
        EditVisualKey(
            if (keyboardShown) "收起键盘" else "键盘",
            EditSymbol.Keyboard,
            Modifier.align(Alignment.CenterEnd).padding(end = 16.dp),
        ) {
            val wantShown = !keyboardShown
            /* 诊断用：确认点击真的到达这里（而不是被上层拦掉）。 */
            runCatching { com.hyperboom.core.BoomLog.i("EditKey", "keyboard tap want=$wantShown") }
            onKeyboardIntent(wantShown)
            if (wantShown) onRequestKeyboard() else onDismissKeyboard()
        }
    }
}

/**
 * 编辑页几何常量。
 *
 * 单位契约：**全部是 dp**，消费方按 `LocalDensity` 换算成 px。
 * 数值来源：录屏逐帧实测（1280×2772 / density 3.25）与 NovaText 源码常量。
 */
internal object EditMetrics {
    /** 顶栏高度（视频 28.5→64.5dp）。 */
    val TopBarHeight: Dp = 44.dp

    /** 底栏高度（视频 129px @2.75）。 */
    val BottomBarHeight: Dp = 47.dp

    /** 栏内图标键尺寸（非圆键态）。2026-11-29：30 → 40，点击区同步放大。 */
    val BarIconSize: Dp = 40.dp

    /** 栏内图标绘制尺寸。2026-11-29：16 → 24。 */
    val BarGlyphSize: Dp = 24.dp

    /** 栏内图标线宽（按 20 单位归一化，随图标放大自动变粗，这里略加重保持清晰）。 */
    val BarStroke: Float = 1.7f

    /** 圆键内图标线宽。 */
    val KeyStroke: Float = 1.4f

    /** 顶栏右端标记↔分享间距。 */
    val TopBarRightIconGap: Dp = 13.dp

    /** 底栏撤销↔重做间距。（图标键放大 10dp，间距各减 10dp，圆心位置不变） */
    val BottomIconGap: Dp = 17.dp

    /** 正文左边距。 */
    val MarginLeft: Dp = 22.dp

    /** 正文右边距。 */
    val MarginRight: Dp = 22.dp

    /** 正文顶部留白。 */
    val BoardTopPadding: Dp = 44.dp

    /** 单字符卡高度。 */
    val ChipHeight: Dp = 33.dp

    /** 单字符卡最小宽度。 */
    val ChipMinWidth: Dp = 18.5f.dp

    /** 空格卡宽度。 */
    val SpaceChipWidth: Dp = 16.dp

    /** 单字符卡圆角。 */
    val ChipCorner: Dp = 4.dp

    /** 单字符卡内水平留白。 */
    val ChipPadding: Dp = 2.dp

    /** 正文字号。 */
    val GlyphSize = 18.sp

    /** 整行高亮左边内缩。 */
    val RowHighlightInset: Dp = 25.dp

    /** 整行高亮左右内缩。 */
    val RowHighlightInsetSide: Dp = 11.dp

    /** 整行高亮圆角。 */
    val RowHighlightCorner: Dp = 6.dp

    /** 整行高亮底部留白。 */
    val RowHighlightPadBottom: Dp = 7.dp

    /** 整行高亮高度。 */
    val RowHighlightHeight: Dp = 64.dp

    /** 整行高亮底部偏移。 */
    val RowHighlightBottomOffset: Dp = 40.dp

    /** 选中态动作行右内缩。 */
    val ActionRowInsetRight: Dp = 24.dp

    /** 选中态动作行上移量。 */
    val ActionRowOffset: Dp = 42.dp

    /** 选中态动作行左内缩。 */
    val ActionRowInsetLeft: Dp = 26.dp

    /** 动作键间距。 */
    val ActionGap: Dp = 18.dp

    /*
     * ==================== 光标浮动工具栏 ====================
     *
     * 用户两轮反馈："还是这么大"、"每个工具左右间隔大到海边去"。
     *
     * 历史：34dp 圆 + 36dp 步进 → 整条 5 键 = 1131px，占屏 88%，
     * 而且比可用宽（1173px）只差 42px，`cursorHandleSlot` 的
     * 区间几乎退化，光标槽位计算不稳。
     *
     * 现在：28dp 圆 + 30dp 步进（2dp 缝），整条 936px = 占屏 73%，
     * 既明显收小又有充足余量。
     */

    /** 光标工具栏圆键直径。 */
    val KeyDiameter: Dp = 28.dp

    /**
     * 键间距 = **圆心距** = 键径 + 缝隙。
     *
     * 消费方（[cursorHandleSlot]、[cursorControlsLeft]、EditCursorRail）
     * 都按圆心距推进，不要当成纯缝隙值用。
     */
    val KeyStep: Dp = 30.dp

    /** 圆键内图标尺寸。 */
    val KeyGlyphSize: Dp = 18.dp

    /** 圆键外侧白圈宽度。 */
    val KeyRing: Dp = 1.5.dp

    /** 光标杆宽度。 */
    val StemWidth: Dp = 9.dp

    /** 光标杆上下各伸出词块的高度。 */
    val StemOverhang: Dp = 8.dp

    /** 光标手柄宽度。 */
    val HandleWidth: Dp = 47.dp

    /** 光标手柄高度。 */
    val HandleHeight: Dp = 109.dp

    /** 光标手柄圆角。 */
    val HandleCorner: Dp = 14.dp

    /**
     * 手柄与光标工具条之间的竖直间隙。
     *
     * 用户反馈「把手和第二个工具重叠了一部分」：两者都是圆钮，
     * 圆心距离小于半径之和就会相交。这里留出明确间隙，
     * 让"工具条在上、把手在下"形成清晰的两层。
     */
    val HandleGap: Dp = 10.dp

    /** 手柄上探出杆底的距离。 */
    val HandleProtrusion: Dp = 5.dp

    /** 手柄底部留白。 */
    val HandleBottomMargin: Dp = 6.dp

    /** 手柄内横杠宽度。 */
    val HandleBarWidth: Dp = 3.dp

    /** 手柄内横杠高度。 */
    val HandleBarHeight: Dp = 10.dp

    /** 手柄内横杠间距。 */
    val HandleBarGap: Dp = 2.dp

    /** 插入条宽度（现已不再绘制，常量保留供旧引用与测试）。 */
    val BlinkWidth: Dp = 7.dp

    /** 插入条高度。 */
    val BlinkHeight: Dp = 20.dp

    /** 插入条顶部内缩。 */
    val BlinkTopInset: Dp = 14.dp

    /** 光标条与面板边缘的最小距离。 */
    val EdgeInset: Dp = 8.dp

    fun ChipHeightPx(density: androidx.compose.ui.unit.Density): Float =
        with(density) { ChipHeight.toPx() }
}

/**
 * 编辑页按键实色。
 *
 * 只保留两个「大爆炸里没有对应语义」的色：深色圆键与红色删除键。
 * 其余一律复用 [BoomColors]：词块底/描边/文字、行高亮、面板渐变、
 * 分隔线、次要文字都取大爆炸选词页，避免两页两个色系。
 */
internal object EditColors {
    /** 深色圆键：录屏取色 #2B2D31。 */
    val KeyDark = Color(0xFF2B2D31)

    /** 删除 / 取消选择键：选中蓝的暖替身，保持同一明度层级。 */
    val KeyDelete = Color(0xFFE84960)

    /** 光标手柄键：比其它键浅一档（#6E7480）。 */
    val KeyMuted = Color(0xFF6E7480)

    /**
     * ==================== 编辑页底色（跟随深浅色） ====================
     *
     * 2026-11-29 修正：原实现在 [BoomEditPanel] / [EditTopBar] /
     * [EditBottomBar] 里**硬编码 `Color.White`** 共 5 处，于是深色主题下
     * 编辑页依然是整片纯白，与系统深色和大爆炸页的深色面板完全脱节。
     *
     * 这里统一成三个语义色，全部跟随 [isSystemInDarkTheme]：
     * - [TopBarBg] / [BottomBarBg]：顶部栏与底部栏
     * - [ContentBg]：两个栏之间的内容区（比栏稍暗/稍浅一档，形成层次）
     *
     * 浅色取值与 [BoomColors.panelBottom] 同族，保证两页同一色系。
     */
    val TopBarBg: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0xFF1C2127) else Color(0xFFFFFFFF)

    val BottomBarBg: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0xFF1C2127) else Color(0xFFFFFFFF)

    /**
     * 内容区底色。
     *
     * 视频实测浅色下内容区 243、栏 253 —— 内容区比栏**暗一档**。
     * 深色下反过来：内容区比栏**亮一档**（#22272E），
     * 否则纯黑一片看不出层次。
     */
    val ContentBg: Color
        @Composable get() = BoomColors.panelBottom

    /**
     * 状态栏 / 导航栏衬底色。
     *
     * 浮层是 `TYPE_APPLICATION_OVERLAY` 且不接受 inset 约束，
     * 系统栏区域默认透出下层应用的画面。编辑页是**全屏沉浸**界面，
     * 必须自己把这两条带子填实，否则顶部和底部会漏出一条透明的缝。
     *
     * 与顶栏同色，视觉上连成一片，不出现分段。
     */
    val SystemBarBg: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0xFF1C2127) else Color(0xFFFFFFFF)

    /**
     * 标记高亮色。
     *
     * 与选中高亮（[BoomColors.highlight]，偏蓝）必须**一眼可分**：
     * 标记是"留下来"的语义，选中是"正在操作"的语义，两者经常同时存在
     * （标记一段、再去选另一段）。这里用偏琥珀的暖色，
     * 与选中蓝在色相上拉开，叠在一起也不会糊成一块。
     *
     * 描边不透明、填充半透明，画在文字**下方**，不盖住字本身。
     */
    val MarkFill: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0x33FFB020) else Color(0x2EFFA000)
    val MarkStroke: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0xCCFFB020) else Color(0xCCE08800)

    /**
     * ==================== 光标杆配色（2026-12-01 按截图重做） ====================
     *
     * 用户给了一张浅色模式的截图：光标是一根**半透明的淡灰长条**，
     * 比纯白暗一点，能透出下面被压住的字；两侧有一圈很轻的投影。
     *
     * 旧实现是固定的 `0x9EF2F4F8`（几乎不透明白），两种主题共用 ——
     * 浅色下贴着一片白底色，杆子像一块实心白板，边界生硬、没有层次。
     *
     * 现在分开：浅色用"比白暗一档的灰 + 低不透明度"，深色保留原来的偏白，
     * 因为深色底上必须靠亮色才看得见。
     */
    val CaretBar: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0x9EF2F4F8) else Color(0xCCC9CED6)

    /** 杆的描边：浅色下用一点点白提亮边缘，深色下用一点点白提亮。 */
    val CaretBarBorder: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0x33FFFFFF) else Color(0x80FFFFFF)

    /** 杆外侧的投影色（配合 `Modifier.shadow`，只做"轻微"一圈）。 */
    val CaretBarShadow: Color
        @Composable get() = if (isSystemInDarkTheme()) Color(0x66000000) else Color(0x1A000000)

    /**
     * 杆内那道细蓝色插入条。
     *
     * 用户两张图里，淡灰长条**中间还有一道细的蓝色竖线** ——
     * 那才是"光标在此"的表达，长条只是它的背景板。
     *
     * 之前一版被整个删掉，注释理由是「配色切到青瓷时那条变绿，像污渍」。
     * 根因是它当时取的是 [SelectionPalette.accent]（用户可换的调色板），
     * 不是一个固定的光标色。这里改成**固定蓝色**，与调色板无关，
     * 无论选哪套配色都还是蓝的。
     */
    val CaretLine: Color = Color(0xFF5C8FE0)
}

/**
 * 编辑页退场时长（ms）。
 *
 * ## 2026-11-29 修正：260 → 300，与进入对称
 *
 * 用户要求退出动画与进入 1:1 镜像。进入时逐字卡的飞入排版动画是
 * [EditMotion.CHIP_REFLOW_MS]（300ms），而退场窗口只有 260ms ——
 * 控制器在 260ms 时就 `endEdit()` 销毁会话，逐字卡**飞到一半被拆掉**，
 * 观感是文字闪一下就没了。
 *
 * 现在两边统一 300ms：飞入与飞回时长完全一致，进出真正镜像。
 */
internal const val EditExit_TIMING_MS = 300L

/**
 * 编辑页行避让量相对字卡高度的倍数。
 *
 * 0.55 ≈ 20dp @ 37dp 卡高。大爆炸页用 `(词块高+208px) × 0.46 ≈ 36dp`，
 * 在编辑页显得过度（用户要求「不需要被弹开这么多」）。
 */
internal const val EDIT_ROW_LIFT_FACTOR = 0.55f

/** 动效常量：全部照源码 `EditTransition` / 录屏实测。 */
internal object EditMotion {
    const val PRESS_DOWN_SCALE = 0.92f
    const val PRESS_DOWN_MS = 70
    const val PRESS_UP_MS = 120
    const val SELECTION_FADE_MS = 180
    const val CURSOR_MOVE_MS = EditTransition.CURSOR_MOVE_MS
    const val CHIP_REFLOW_MS = EditTransition.CHIP_MOVE_MS
}

/** 简单流式布局：按可用宽度逐行排词块。 */
@Composable
private fun FlowLayout(
    modifier: Modifier = Modifier,
    horizontalGap: Dp = 5.dp,
    verticalGap: Dp = 4.dp,
    content: @Composable () -> Unit,
) {
    androidx.compose.foundation.layout.FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(horizontalGap, Alignment.Start),
        verticalArrangement = Arrangement.spacedBy(verticalGap, Alignment.Top),
    ) {
        content()
    }
}

/**
 * 一个字符（按码点切分，不是按 UTF-16 单元）。
 *
 * @param text 该字符的字符串形式
 * @param start 在原文中的起始下标
 * @param end 在原文中的结束下标（不含）
 * @param punctuation 是否标点/空白（决定底底色与文字色）
 */
internal data class Glyph(
    val text: String,
    val start: Int,
    val end: Int,
    val punctuation: Boolean,
)

internal data class EditGlyphRect(val glyph: Glyph, val rect: Rect)

/**
 * 光标位移缓动：`DecelerateInterpolator(1.5f)`。
 *
 * 归一化后是 `1 - (1-x)^(2*1.5)`，与源码 `decelerate()` 同一条曲线。
 */
private fun cursorEasing(): Easing = Easing { fraction ->
    val x = fraction.coerceIn(0f, 1f)
    1f - Math.pow((1f - x).toDouble(), (2f * EditTransition.DECELERATE_FACTOR).toDouble()).toFloat()
}

/**
 * 光标挤压弹簧：轻阻尼、中等刚度，收尾带一点点回弹。
 *
 * 2026-11-29 收快了一档（0.78/320 → 0.82/380）：力度收敛之后再用慢弹簧，
 * 挤压会"糊"在光标移动过程里，看起来像没动。380 的刚度约 200ms 到位，
 * 既跟得上手指，也不会在撤销挤压时明显滞后。
 */
private val dodgeSpring = androidx.compose.animation.core.spring<Float>(
    dampingRatio = 0.82f,
    stiffness = 380f,
    visibilityThreshold = 0.01f,
)

/** 光标位移动画规格。 */
private fun cursorSpec() = tween<Float>(EditMotion.CURSOR_MOVE_MS, easing = cursorEasing())

/* ============================================================================
 * 光标条槽位计算
 *
 * 照 `BigCursorView.getCursorHandleSlot` / `getCursorControlsLeft`：
 * 先判断整条控件能否放下，再按内容边界选槽位，**绝不夹紧光标本身**。
 * ==========================================================================*/

/**
 * 选光标所在槽位（0..4）。
 *
 * 手柄中心永远压在插入点上，所以槽位决定整条工具栏往哪边伸。
 * 若可用区间退化（控件比屏还宽），退回到按左右半屏选端点。
 */
internal fun cursorHandleSlot(
    cursorX: Float,
    viewportWidth: Float,
    controlsWidth: Float,
    actionStep: Float,
    handleWidth: Float,
    contentLeftInset: Float,
    contentRightInset: Float,
): Int {
    val desiredLeftAtSlotZero = cursorX - handleWidth / 2f
    val minimumSlot = maxOf(
        0,
        ceil((desiredLeftAtSlotZero - (viewportWidth - contentRightInset - controlsWidth)) / actionStep).toInt(),
    )
    val maximumSlot = minOf(4, floor((desiredLeftAtSlotZero - contentLeftInset) / actionStep).toInt())
    if (minimumSlot > maximumSlot) {
        return if (cursorX <= viewportWidth / 2f) 0 else 4
    }
    return 2.coerceIn(minimumSlot, maximumSlot)
}

/** 整条工具栏的左端 x：手柄中心压在插入点上。 */
internal fun cursorControlsLeft(
    cursorX: Float,
    handleWidth: Float,
    actionStep: Float,
    handleSlot: Int,
): Float = (cursorX - handleWidth / 2f - handleSlot * actionStep).roundToInt().toFloat()

/**
 * 光标条上的动作键。
 *
 * 2026-11-30：移除「符号」键 —— 它没有真正的面板实现，
 * 点下去只能给一句提示，留着等于摆一个坏键。符号请用键盘输入。
 */
private val CursorActions = listOf(
    EditSymbol.Space,
    EditSymbol.Delete,
    EditSymbol.Enter,
    EditSymbol.Handle,
)

/** 有选区时的动作键：剪切 / 复制 / 粘贴 / 取消选择。 */
private val CursorActionsBelowSelection = listOf(
    EditSymbol.Cut,
    EditSymbol.Copy,
    EditSymbol.Paste,
    EditSymbol.ClearSelection,
    EditSymbol.Handle,
)

/**
 * 选中态独立工具栏（贴在选区框**上沿**）。
 *
 * ## 布局照用户演示图
 *
 * ```
 *  [ 垃圾桶 ]        [ × ]        [ 剪切 ][ 复制 ][ 粘贴 ]
 *  最左              居中              靠右
 * ```
 *
 * ## 为什么不复用光标条
 * 旧实现是"有选区就让光标条换一组键" —— 用户明确说这是错的：
 * 光标条是**定位光标**的工具，不该被选区改变功能。
 * 现在选区工具栏独立存在，光标条恢复原样。
 */
private val SelectionToolbar = listOf(
    EditSymbol.Trash,
    EditSymbol.ClearSelection,
    EditSymbol.Cut,
    EditSymbol.Copy,
    EditSymbol.Paste,
)

/**
 * 光标条上的动作键枚举。
 *
 * 与 Kotlin 里其它图标共用一套 20×20 的绘制坐标（[EditKeyGlyph]）。
 */
private enum class EditSymbol(val label: String) {
    Back("返回"),
    Mark("标记"),
    Share("分享"),
    ClearSelection("取消选择"),
    Trash("删除选区"),
    Cut("剪切"),
    Copy("复制"),
    Paste("粘贴"),
    Space("插入空格"),
    Delete("删除前一个字符"),
    Enter("插入换行"),
    Handle("拖动光标"),
    Undo("撤销"),
    Redo("重做"),
    Keyboard("键盘"),
    SelectAll("全选"),
    MoveStart("光标移到开头"),
    MoveEnd("光标移到末尾"),
}

/**
 * 编辑页图标键。
 *
 * ## 为什么要 [tapEnabled]
 *
 * 拖动光标用的把手键在调用方挂了 `detectDragGestures`，
 * 如果这里再无条件挂 `detectTapGestures`，两者在**同一个元素**上
 * 抢 pointer 事件：`onPress` 先进入 `tryAwaitRelease()` 等待，
 * 后续 move 全被它接收，拖动就失效了 —— 用户反馈的"按住把手拖不动"。
 *
 * 所以把手传 `tapEnabled = false`，只保留拖动。
 */
@Composable
private fun EditVisualKey(
    label: String,
    symbol: EditSymbol,
    modifier: Modifier = Modifier,
    round: Boolean = false,
    cursorRail: Boolean = false,
    enabled: Boolean = true,
    tapEnabled: Boolean = true,
    onClick: () -> Unit,
) {
    var pressed by remember { mutableStateOf(false) }
    val latestClick by rememberUpdatedState(onClick)
    val scale by animateFloatAsState(
        if (pressed) EditMotion.PRESS_DOWN_SCALE else 1f,
        tween(if (pressed) EditMotion.PRESS_DOWN_MS else EditMotion.PRESS_UP_MS),
        label = "editKeyPress",
    )
    val size: Dp = if (round) EditMetrics.KeyDiameter else EditMetrics.BarIconSize
    val bg = when {
        !round -> Color.Transparent
        symbol == EditSymbol.Delete || symbol == EditSymbol.ClearSelection -> EditColors.KeyDelete
        symbol == EditSymbol.Handle -> EditColors.KeyMuted
        else -> EditColors.KeyDark
    }
    Box(
        modifier = modifier
            .size(size)
            .semantics { contentDescription = label }
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .then(
                if (round) {
                    // 录屏实测：每个圆键外侧一圈白边 + 柔和投影。
                    Modifier.shadow(if (cursorRail) 4.dp else 1.dp, CircleShape)
                        .background(Color.White, CircleShape)
                        .padding(EditMetrics.KeyRing)
                        .background(bg, CircleShape)
                } else {
                    Modifier
                },
            )
            .then(
                if (tapEnabled) {
                    Modifier.pointerInput(enabled, symbol) {
                        detectTapGestures(
                            onPress = {
                                if (enabled) {
                                    pressed = true
                                    tryAwaitRelease()
                                    pressed = false
                                }
                            },
                            onTap = { if (enabled) latestClick() },
                        )
                    }
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        EditKeyGlyph(
            symbol = symbol,
            color = when {
                round -> Color.White
                symbol == EditSymbol.ClearSelection -> Color.White
                enabled -> BoomColors.textSecondary
                else -> BoomColors.textSecondary.copy(alpha = 0.35f)
            },
            modifier = Modifier.size(if (round) EditMetrics.KeyGlyphSize else EditMetrics.BarGlyphSize),
            lineWidth = if (round) EditMetrics.KeyStroke else EditMetrics.BarStroke,
        )
    }
}

/**
 * 图标绘制。全部落在 0..1 的归一化坐标里，实际尺寸由调用方给定。
 *
 * 用统一的 `line()` 助手保证线宽/圆头一致，避免每个图标各写一套 stroke。
 */
@Composable
private fun EditKeyGlyph(
    symbol: EditSymbol,
    color: Color,
    modifier: Modifier = Modifier,
    lineWidth: Float = 1.6f,
) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) {
            drawLine(
                color = color,
                start = Offset(w * x1, h * y1),
                end = Offset(w * x2, h * y2),
                strokeWidth = w * lineWidth / 20f,
                cap = StrokeCap.Round,
            )
        }

        when (symbol) {
            EditSymbol.Back -> {
                /*
                 * 向左的尖角「＜」。
                 *
                 * 我上一版按字面理解"留下＞"把它翻成了向右，用户纠正：
                 * 「返回是＜符号反了，帮我改回去」—— 他要的是**只保留**
                 * 这个键（去掉旁边的 ×），箭头方向保持原来的向左语义。
                 */
                line(.62f, .22f, .34f, .50f)
                line(.34f, .50f, .62f, .78f)
            }
            EditSymbol.Mark -> {
                drawPath(
                    Path().apply {
                        moveTo(w * .30f, h * .20f)
                        lineTo(w * .70f, h * .20f)
                        lineTo(w * .70f, h * .82f)
                        lineTo(w * .50f, h * .66f)
                        lineTo(w * .30f, h * .82f)
                        close()
                    },
                    color,
                    style = Stroke(width = w * lineWidth / 20f, cap = StrokeCap.Round),
                )
            }
            EditSymbol.Share -> {
                line(.50f, .58f, .50f, .22f)
                line(.36f, .36f, .50f, .22f)
                line(.50f, .22f, .64f, .36f)
                drawPath(
                    Path().apply {
                        moveTo(w * .26f, h * .50f)
                        lineTo(w * .26f, h * .80f)
                        lineTo(w * .74f, h * .80f)
                        lineTo(w * .74f, h * .50f)
                    },
                    color,
                    style = Stroke(width = w * lineWidth / 20f, cap = StrokeCap.Round),
                )
            }
            /*
             * 撤销 / 重做：一支弯箭头。
             *
             * ## 2026-12-01 第二次重画
             *
             * 先试过「三段折线」，用户说太别扭；又试过「半圆弧 + 直角箭头」，
             * 用户要「两个反向箭头就行了」。
             *
             * 所以收成最简的一支箭头：横杆 + 斜回钩，尾端把钩子带出来。
             * 具体形状（Undo 向左）：
             *
             *      ╭──╮        箭头在左端，钩子朝下
             *        └──→
             *
             * 用 `Path` 一笔画完，拐角用 `StrokeJoin.Round` 圆掉，
             * 没有拼接缝。Redo 就是水平镜像，不是简单翻面 ——
             * 箭头和钩子的相对位置都跟着翻，两个图标一眼能分清方向。
             */
            EditSymbol.Undo -> {
                drawPath(
                    Path().apply {
                        /* 从左端的箭头尖开始，向右划一横，再向右上拐出钩子。 */
                        moveTo(w * .18f, h * .58f)
                        lineTo(w * .34f, h * .34f)   // 箭头：左下 → 上
                        moveTo(w * .18f, h * .58f)
                        lineTo(w * .34f, h * .82f)   // 箭头：左下 → 下
                        moveTo(w * .18f, h * .58f)
                        lineTo(w * .62f, h * .58f)   // 横杆
                        lineTo(w * .82f, h * .40f)   // 尾部上挑
                    },
                    color,
                    style = Stroke(
                        width = w * lineWidth / 20f,
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    ),
                )
            }
            EditSymbol.Redo -> {
                drawPath(
                    Path().apply {
                        moveTo(w * .82f, h * .58f)
                        lineTo(w * .66f, h * .34f)
                        moveTo(w * .82f, h * .58f)
                        lineTo(w * .66f, h * .82f)
                        moveTo(w * .82f, h * .58f)
                        lineTo(w * .38f, h * .58f)
                        lineTo(w * .18f, h * .40f)
                    },
                    color,
                    style = Stroke(
                        width = w * lineWidth / 20f,
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    ),
                )
            }
            EditSymbol.Keyboard -> {
                drawRoundRect(
                    color,
                    topLeft = Offset(w * .14f, h * .30f),
                    size = Size(w * .72f, h * .40f),
                    cornerRadius = CornerRadius(w * .08f),
                    style = Stroke(width = w * lineWidth / 20f),
                )
                line(.30f, .42f, .32f, .42f)
                line(.45f, .42f, .47f, .42f)
                line(.60f, .42f, .62f, .42f)
                line(.34f, .58f, .66f, .58f)
            }
            EditSymbol.Space -> {
                // ⌴
                line(.22f, .66f, .22f, .42f)
                line(.22f, .42f, .78f, .42f)
                line(.78f, .42f, .78f, .66f)
                line(.14f, .66f, .86f, .66f)
            }
            EditSymbol.Enter -> {
                line(.74f, .30f, .74f, .60f)
                line(.74f, .60f, .28f, .60f)
                line(.28f, .60f, .40f, .46f)
                line(.28f, .60f, .40f, .74f)
            }
            EditSymbol.Delete -> {
                // 退格箭头 + 叉
                drawPath(
                    Path().apply {
                        moveTo(w * .34f, h * .28f)
                        lineTo(w * .14f, h * .50f)
                        lineTo(w * .34f, h * .72f)
                        lineTo(w * .84f, h * .72f)
                        lineTo(w * .84f, h * .28f)
                        close()
                    },
                    color,
                    style = Stroke(width = w * lineWidth / 20f, cap = StrokeCap.Round),
                )
                line(.46f, .42f, .62f, .58f)
                line(.62f, .42f, .46f, .58f)
            }
            EditSymbol.ClearSelection -> {
                line(.28f, .28f, .72f, .72f)
                line(.28f, .72f, .72f, .28f)
            }
            EditSymbol.Trash -> {
                line(.24f, .32f, .76f, .32f)
                line(.40f, .32f, .40f, .24f)
                line(.60f, .32f, .60f, .24f)
                line(.40f, .24f, .60f, .24f)
                drawPath(
                    Path().apply {
                        moveTo(w * .32f, h * .32f)
                        lineTo(w * .36f, h * .78f)
                        lineTo(w * .64f, h * .78f)
                        lineTo(w * .68f, h * .32f)
                    },
                    color,
                    style = Stroke(width = w * lineWidth / 20f, cap = StrokeCap.Round),
                )
            }
            EditSymbol.Cut -> {
                drawCircle(color, radius = w * .07f, center = Offset(w * .32f, h * .70f),
                    style = Stroke(width = w * lineWidth / 20f))
                drawCircle(color, radius = w * .07f, center = Offset(w * .68f, h * .70f),
                    style = Stroke(width = w * lineWidth / 20f))
                line(.38f, .62f, .66f, .20f)
                line(.62f, .62f, .34f, .20f)
            }
            EditSymbol.Copy -> {
                drawRoundRect(
                    color,
                    topLeft = Offset(w * .34f, h * .34f),
                    size = Size(w * .42f, h * .42f),
                    cornerRadius = CornerRadius(w * .06f),
                    style = Stroke(width = w * lineWidth / 20f),
                )
                drawPath(
                    Path().apply {
                        moveTo(w * .62f, h * .34f)
                        lineTo(w * .62f, h * .24f)
                        lineTo(w * .24f, h * .24f)
                        lineTo(w * .24f, h * .62f)
                        lineTo(w * .34f, h * .62f)
                    },
                    color,
                    style = Stroke(width = w * lineWidth / 20f, cap = StrokeCap.Round),
                )
            }
            EditSymbol.Paste -> {
                drawRoundRect(
                    color,
                    topLeft = Offset(w * .26f, h * .24f),
                    size = Size(w * .48f, h * .56f),
                    cornerRadius = CornerRadius(w * .06f),
                    style = Stroke(width = w * lineWidth / 20f),
                )
                line(.40f, .24f, .40f, .18f)
                line(.60f, .24f, .60f, .18f)
            }
            EditSymbol.SelectAll -> {
                // 方框 + 框内两条横线
                drawRoundRect(
                    color,
                    topLeft = Offset(w * .20f, h * .22f),
                    size = Size(w * .60f, h * .56f),
                    cornerRadius = CornerRadius(w * .06f),
                    style = Stroke(width = w * lineWidth / 20f),
                )
                line(.34f, .42f, .66f, .42f)
                line(.34f, .58f, .66f, .58f)
            }
            EditSymbol.MoveStart -> {
                line(.22f, .24f, .22f, .76f)
                line(.74f, .30f, .38f, .50f)
                line(.38f, .50f, .74f, .70f)
            }
            EditSymbol.MoveEnd -> {
                line(.78f, .24f, .78f, .76f)
                line(.26f, .30f, .62f, .50f)
                line(.62f, .50f, .26f, .70f)
            }
            EditSymbol.Handle -> {
                /*
                 * 把手：三条**竖向**粗杠（| | |）。
                 *
                 * 2026-12-01 用户按截图要求改回竖杠：
                 * 「灰色把手中间的图标是竖着的三条杠，而不是横着的」。
                 *
                 * 之前一版被要求改成横杠（≡），现在改回来 —— 截图里
                 * 确实是一组竖向短竖线，像"抓纹"。
                 */
                val barW = w * 0.10f
                repeat(3) { i ->
                    drawRect(
                        color.copy(alpha = 0.9f),
                        Offset(w * (0.32f + i * 0.18f), h * 0.26f),
                        Size(barW, h * 0.48f),
                    )
                }
            }
        }
    }
}

/**
 * 单个字符卡。
 *
 * 光标避让是 `graphicsLayer` 的绘制变换，**不能改变 FlowRow 的测量** ——
 * 否则光标一动整行重排，文字会跳。
 */
@Composable
private fun EditGlyphChip(
    glyph: Glyph,
    layoutRect: Rect,
    visualRect: Rect,
    isSelected: Boolean,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    Box(
        modifier
            .offset { IntOffset(layoutRect.left.roundToInt(), layoutRect.top.roundToInt()) }
            .width(with(density) { layoutRect.width.toDp() })
            .height(with(density) { layoutRect.height.toDp() })
            .graphicsLayer {
                translationX = visualRect.center.x - layoutRect.center.x
                translationY = visualRect.center.y - layoutRect.center.y
                scaleX = visualRect.width / layoutRect.width
                scaleY = visualRect.height / layoutRect.height
            }
            .let { base ->
                // 选中底色由共享 drawBoomTileHighlight 绘制，文字始终在其上方。
                if (isSelected || glyph.text.isBlank()) base
                else base.background(
                    if (glyph.punctuation) BoomColors.tileBgPunct else BoomColors.tileBg,
                    RoundedCornerShape(BoomSpec.Corner),
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            if (glyph.text.isBlank()) "⌴" else glyph.text,
            style = TextStyle(
                color = when {
                    isSelected -> BoomColors.textSelected
                    glyph.text.isBlank() -> BoomColors.tileBorder
                    glyph.punctuation -> BoomColors.textPunct
                    else -> BoomColors.textNormal
                },
                fontSize = EditMetrics.GlyphSize,
            ),
        )
    }
}

/**
 * 浮动光标条：白色光标杆 + 手柄 + 四枚动作键。
 *
 * ## 垂直几何（用户定稿图3）
 *
 * - 白杆**贯穿整行**：从行顶往上、行底往下各伸 [EditMetrics.StemOverhang]；
 * - 杆底**直接接**手柄，两者之间不留缝。
 *
 * 曾经写成 `handleCenterY = stemBottom + keySizePx / 2f`，把圆心又往下推了
 * 半个键径，结果杆底和手柄之间凭空多出一个键位的空白 ——
 * 用户反馈的"把手和光标分离"就是这么来的。现在圆心就在杆底。
 *
 * ## 水平几何
 *
 * 手柄中心永远压在插入点上（[cursorHandleSlot] / [cursorControlsLeft]），
 * 其余键按槽位顺次排开，绝不夹紧光标本身。
 */
@Composable
private fun EditCursorRail(
    session: EditSessionState,
    performAction: (EditSymbol) -> Unit,
    boardWidth: Float,
    boardHeight: Float,
    marginLeft: Float,
    marginRight: Float,
    shownX: Float,
    shownTop: Float,
    shownBottom: Float,
    /**
     * 真实光标行的底部 y（不含拖动时的手指坐标）。
     *
     * 拖动过程中 `shownBottom` 是手指位置，会上下跳；
     * 而光杆高度与把手位置必须锚定在"光标实际所在行"上，
     * 否则一拖就闪、松手就复位。这一份由调用方提供稳定值。
     */
    caretRowBottom: Float,
    /**
     * 面板根坐标（`positionInRoot`）。
     *
     * 把手拖动起点来自 `positionInRoot()`（整个窗口坐标系），
     * 而命中测试与字符矩形用的是**面板局部**坐标。
     * 两者纵向差一个状态栏 + 顶栏高度，不减掉会出现
     * "手指往上移、光标却往下走"的方向反转。
     */
    panelOrigin: Offset,
    hasCaret: Boolean,
    crossKeys: Boolean,
    onDragState: (Boolean) -> Unit,
    onDragPoint: (Offset) -> Unit,
    onDragMove: (Offset) -> Unit,
    /** 「删除」键中心（根坐标）上报：退格吞入动画的落点。 */
    onDeleteCenter: (Offset) -> Unit = {},
) {
    if (!hasCaret) return
    val density = LocalDensity.current
    val keySizePx = with(density) { EditMetrics.KeyDiameter.toPx() }
    val stepPx = with(density) { EditMetrics.KeyStep.toPx() }
    val edgePx = with(density) { EditMetrics.EdgeInset.toPx() }
    val handleWidthPx = with(density) { EditMetrics.HandleWidth.toPx() }

    val actions = CursorActions
    /*
     * ==================== 把手与工具键同排（2026-11-29） ====================
     *
     * 用户报「光标把手与工具栏重叠」：以前把手画在光标正下方、工具键画在另一条
     * 水平线上，两条线只差几 dp，圆键互相压住。
     *
     * 现在 5 个圆键（4 个工具 + 把手）排在**同一条水平线、同一个步进**上：
     * 把手圆心压在光标下方，`handleSlot` 个工具在它左边、其余在右边。
     * 光标靠最右 → 槽位 4，工具全在左边、把手单独在最右；靠最左反之。
     * 步进相同，所以任意两键之间的间距一致，永不重叠。
     */
    val railActions = actions.filter { it != EditSymbol.Handle }
    /* 5 键整条宽 = 4 个步进 + 一个键径。 */
    val controlsWidth = 4f * (keySizePx + stepPx) + keySizePx

    val stemOverhang = with(density) { EditMetrics.StemOverhang.toPx() }
    val stemTop = shownTop - stemOverhang
    val stemBottom = shownBottom + stemOverhang
    /* 圆心落在杆底：杆底即手柄顶，无缝隙。 */
    val handleCenterY = stemBottom
    val fitsBelow = handleCenterY + keySizePx / 2f + edgePx <= boardHeight
    val handleTop = (handleCenterY - keySizePx / 2f).coerceAtLeast(edgePx)

    val handleSlot = cursorHandleSlot(
        cursorX = shownX,
        viewportWidth = boardWidth,
        controlsWidth = controlsWidth,
        actionStep = keySizePx + stepPx,
        /* 把手实际画出来的宽就是键径；用 47dp 的原版手柄宽会让它偏离光标中心。 */
        handleWidth = keySizePx,
        contentLeftInset = marginLeft,
        contentRightInset = marginRight,
    )
    val controlsLeft = cursorControlsLeft(
        cursorX = shownX,
        handleWidth = keySizePx,
        actionStep = keySizePx + stepPx,
        handleSlot = handleSlot,
    )
    val stemWidthPx = with(density) { EditMetrics.StemWidth.toPx() }
    /*
     * ==================== 把手（三横杠）定位 ====================
     *
     * ## 2026-11-29 第二次修正：y 不能跟着手指走
     *
     * 第一版把把手接在 `stemBottom`（= `shownBottom + 悬垂`）上。
     * 而 `shownBottom` 在拖动时取的是**手指坐标** `dragPoint.y`：
     *
     *     shownBottom = if (dragging) dragPoint.y + ChipHeight else animatedBottom
     *
     * 于是一按下去，`dragPoint.y` 从 (0,0) 变成手指位置，
     * `shownBottom` 立刻跳到"手指 y + 词块高"，把手跟着**往下闪一下**；
     * 松手后 `dragging=false`，`shownBottom` 又切回真实的
     * `animatedBottom`，把手**复位** —— 正是用户报的
     * 「一有位移光标马上往下闪现，松手复位」。
     *
     * ## 现在的定位规则
     *
     * - **x**：跟随 `shownX`（拖动时就是手指 x，这是想要的跟手感）；
     * - **y**：**永远锚定真实光标行** `animatedBottom`，与拖动状态无关。
     *
     * 这样把手始终贴在"光标实际所在的那一行"下面，
     * 拖动过程中不会上下乱跳，松手也不会复位。
     *
     * ## 与工具条的间距
     *
     * 用户反馈「和第二个工具重叠了一部分」。工具条圆心在 `handleCenterY`
     * （= stemBottom），半径 `keySizePx/2`。把手现在挂在光标行底部之下，
     * 必须让它的顶边让开工具条占用的竖直范围，否则两圆相交。
     */
    val stemLeft = shownX - stemWidthPx / 2f
    val handleDiameterPx = keySizePx
    val handleLeft = shownX - handleDiameterPx / 2f

    /*
     * ==================== 把手位置（对照用户图2） ====================
     *
     * 图2 里三横杠：水平**居中于光标**，垂直**紧接光标下方**，
     * 与光杆末端之间只有一个小间隙。
     *
     * 之前的实现让它落在整条工具条（四个圆钮）的底缘之下再加
     * `HandleGap`，结果既偏远又不居中 —— 与图2 不符。
     *
     * 现在：圆心 = 光标行底部 + 半径，只留 2dp 视觉缝隙，
     * 让它"贴着光标下沿"，与图2 一致。
     * 工具条四个圆钮本身在光标的**上方**（见下方 actionTop 计算），
     * 所以不存在与把手重叠的问题。
     */
    /*
     * ==================== 把手位置 ====================
     *
     * 圆心 = 光标行底 + 悬垂 + 半径，即把手的**顶边正好压在杆底**上。
     *
     * 2026-12-01：去掉原来多算的 `+ 2f`。用户要求「杆和把手先接触」——
     * 那 2px 的缝正是两者"没接上"的来源。现在顶边 == 杆底，
     * 中间那圈白圆（见下方 joint）把这一处盖成一道领口。
     */
    val handleTopPx = (caretRowBottom + stemOverhang).coerceAtLeast(edgePx)
    val handleCenterYPx = handleTopPx + handleDiameterPx / 2f

    /*
     * 白杆：从行顶上方一直伸到**真实光标行**底部。
     *
     * 不能用 `shownBottom` —— 那在拖动时是手指坐标，
     * 会让光杆跟着手指忽长忽短。这里用调用方传进来的
     * `caretRowBottom`（真实行底，与拖动状态无关），
     * 保证杆的竖直范围在拖动中保持稳定。
     */
    val stemAnchorBottom = caretRowBottom + stemOverhang
    /*
     * 光标杆：半透明淡灰长条 + 一圈轻微投影。
     *
     * ## 配色跟随深浅色（2026-12-01 按用户截图重做）
     *
     * 旧实现把 `Color(0x9EF2F4F8)` 写死，两种主题共用一个近白色。
     * 浅色模式下杆子贴着白底，等于一块实心白板：边界死硬、透不出字，
     * 用户截图里的观感是"比白色暗一点的半透明条 + 一圈很轻的阴影"。
     *
     * 现在取 [EditColors.CaretBar] / [EditColors.CaretBarBorder]，
     * 浅色是 `0xCCC9CED6`（不透明度 80% 的冷灰），深色仍是偏白。
     * 第一版浅色给的是 35% 的 `0x59D9DDE3`，用户反馈"还是太透、往灰靠"，
     * 于是同时**加不透明度 + 降明度**，让它从"近乎透明的白"变成"实一点的灰"。
     *
     * 投影必须画在 background **之前**（同一个 Modifier 链里 `shadow` 在
     * `background` 之上），否则会被杆自己的底色盖掉。
     */
    val stemShape = RoundedCornerShape(EditMetrics.StemWidth / 2)
    val stemHeightPx = (stemAnchorBottom - stemTop).coerceAtLeast(1f)
    Box(
        Modifier
            .offset { IntOffset(stemLeft.roundToInt(), stemTop.roundToInt()) }
            .width(EditMetrics.StemWidth)
            .height(with(density) { stemHeightPx.toDp() })
            .shadow(
                elevation = 2.dp,
                shape = stemShape,
                ambientColor = EditColors.CaretBarShadow,
                spotColor = EditColors.CaretBarShadow,
            )
            .background(EditColors.CaretBar, stemShape)
            .border(0.5.dp, EditColors.CaretBarBorder, stemShape),
    )
    /*
     * 杆与把手的接缝。
     *
     * 2026-12-01 用户要求删掉这里的白圆：
     * 「把手和光标条衔接处多了一个纯白色小半球，把它删掉」。
     * 之前为"两者接上"加了一道 15dp 白圆当领口，但在深色主题下
     * 它就是一个悬在杆底的纯白球，很跳。
     *
     * 现在只靠几何对齐：`handleTopPx == stemAnchorBottom`，
     * 把手的白色外环本身就是自然的接口，不再额外画东西。
     */
    /*
     * 杆内的**蓝色插入条**（2026-12-01 用户要求补回）。
     *
     * 之前这里写的是「不再画插入条」，理由是"那条取 SelectionPalette.accent，
     * 配色切到青瓷时是绿色，压在白杆上像污渍"。
     *
     * 用户对着参考图指出：**杆中间必须有一道细蓝色竖线你没加**。
     * 真正的问题不是"插入条"这个元素错，而是它取错了颜色源 ——
     * 一个光标指示器不该跟着可换的选中调色板走。
     * 现在用固定的 [EditColors.CaretLine]，任何配色下都是蓝的。
     *
     * 竖向只在光标行内画、上下各留一点，不让它顶到杆端 ——
     * 参考图里那道蓝线与上下两端的卡片边缘都是有距离的。
     */
    val caretLineWidth = 2.dp
    val caretLineWidthPx = with(density) { caretLineWidth.toPx() }
    val caretRowHeight = (caretRowBottom - shownTop).coerceAtLeast(1f)
    /* 2026-12-01 用户要求"缩小一点"：短一截、细一点。 */
    val caretLineTop = shownTop + caretRowHeight * 0.22f
    val caretLineBottom = caretRowBottom - caretRowHeight * 0.22f
    Box(
        Modifier
            .offset {
                IntOffset(
                    (shownX - caretLineWidthPx / 2f).roundToInt(),
                    caretLineTop.roundToInt(),
                )
            }
            .width(caretLineWidth)
            .height(with(density) { (caretLineBottom - caretLineTop).toDp() })
            .background(EditColors.CaretLine, RoundedCornerShape(caretLineWidth / 2)),
    )

    /* 与把手同一条水平线（见上方「把手与工具键同排」）。 */
    val actionTop = handleTopPx
    var dragPointCache by remember { mutableStateOf(Offset.Zero) }
    railActions.forEachIndexed { index, symbol ->
        /* 把手占掉第 handleSlot 格：它左边的键原位，右边的键整体后移一格。 */
        val gridIndex = if (index < handleSlot) index else index + 1
        val left = controlsLeft + gridIndex * (keySizePx + stepPx)
        val dragModifier = Modifier
        EditVisualKey(
            label = symbol.label,
            symbol = symbol,
            modifier = Modifier
                .offset { IntOffset(left.roundToInt(), actionTop.roundToInt()) }
                .then(
                    /*
                     * 退格键中心上报。
                     *
                     * 删除的吞入动画要飞向这个键，而键的横坐标随光标槽位
                     * 变化（见上方的 handleSlot 排布），所以不能写死。
                     * 取 `boundsInRoot().center` 而不是 `positionInRoot()`：
                     * 后者是左上角，动画会飞到键的左上方。
                     */
                    if (symbol == EditSymbol.Delete) {
                        Modifier.onGloballyPositioned { onDeleteCenter(it.boundsInRoot().center) }
                    } else {
                        Modifier
                    },
                )
                .then(dragModifier),
            round = true,
            cursorRail = true,
            tapEnabled = true,
        ) { performAction(symbol) }
    }

    /*
     * ==================== 把手：光标正下方 ====================
     *
     * 圆心 y = 白杆底（stemBottom）+ 半径，所以圆钮**紧接**在光杆末端，
     * 两者之间没有缝；水平方向与光标中心对齐。
     *
     * 拖动仍然走 detectDragGestures，且**不能**挂 tap ——
     * 挂了会与拖动抢 pointer，表现就是"按住拖不动"（历史 bug）。
     */
    var handleRoot by remember { mutableStateOf(Offset.Zero) }
    val latestDragState by rememberUpdatedState(onDragState)
    val latestDragPoint by rememberUpdatedState(onDragPoint)
    val latestDragMove by rememberUpdatedState(onDragMove)
    val latestCaretCenter by rememberUpdatedState(Offset(shownX, (shownTop + caretRowBottom) / 2f))
    /*
     * ==================== 坐标系统一（2026-11-29） ====================
     *
     * 用户报「手动往下移光标移不动，往上移反而变成往下」。
     *
     * 根因：`handleRoot` 取自 `positionInRoot()`（**整个窗口根**坐标），
     * 而 `moveCursorToGap` / `measured` 用的是**面板局部**坐标。
     * 两者原点不同（纵向差一个状态栏 + 顶栏高度），
     * 于是手指往上移时，映射到面板坐标系里反而落到更下面 ——
     * 表现就是「方向反了、完全不跟手」。
     *
     * 现在在 onDragStart 把 handle 中心先换算到面板局部坐标
     * （`- panelOrigin`），后续累计 delta 也保持在这个坐标系里。
     */
    EditVisualKey(
        label = EditSymbol.Handle.label,
        symbol = EditSymbol.Handle,
        modifier = Modifier
            .offset { IntOffset(handleLeft.roundToInt(), handleTopPx.roundToInt()) }
            .onGloballyPositioned { handleRoot = it.positionInRoot() }
            .pointerInput(session.text, panelOrigin) {
                var start = Offset.Zero
                var accumulated = Offset.Zero
                detectDragGestures(
                    onDragStart = {
                        latestDragState(true)
                        /* root → 面板局部：减掉面板原点。 */
                        start = latestCaretCenter
                        accumulated = Offset.Zero
                        dragPointCache = start
                        latestDragPoint(start)
                    },
                    onDrag = { change, delta ->
                        change.consume()
                        accumulated += delta
                        dragPointCache = start + accumulated
                        latestDragPoint(dragPointCache)
                        latestDragMove(dragPointCache)
                    },
                    onDragEnd = { latestDragState(false) },
                    onDragCancel = { latestDragState(false) },
                )
            },
        round = true,
        cursorRail = true,
        tapEnabled = false,
    ) {}
}

/**
 * 旧词块锚点：入场时字符从**原词块**的位置长出来。
 *
 * 用区间包含判断（`start <= glyph.start && glyph.end <= end`），
 * 而不是只看两端相等 —— 斩词后一个字可能落在原词块中间。
 *
 * 老快照（`start < 0`，来自只有纯文本历史的会话）不参与锚定，
 * 否则 `start=-1 end=-1` 会误匹配首字符，导致整页往左上角飞。
 */
internal fun ghostAnchorFor(ghosts: List<ChipGhostSeed>, glyph: Glyph): ChipGhostSeed? =
    ghosts.firstOrNull { it.start >= 0 && it.start <= glyph.start && glyph.end <= it.end }


/* ============================================================================
 * 正文区
 * ==========================================================================*/

@Composable
private fun EditCharacterBoard(
    session: EditSessionState,
    onSessionChange: (EditSessionState) -> Unit,
    ghosts: List<ChipGhostSeed>,
    editExiting: Boolean,
    performAction: (EditSymbol) -> Unit,
    /** 交出「当场计算飞行素材」的函数，供复制点击时同步取值。 */
    onLiveSelectionChips: ((() -> List<FlyingChip>)) -> Unit = {},
    /** 退格用：交出「即将被删除的字」的飞行克隆取值函数。 */
    onLiveDeleteChips: ((() -> List<FlyingChip>)) -> Unit = {},
    /** 复制键中心（根坐标）上报，作为吞入动画的落点。 */
    onCopyCenter: (Offset) -> Unit = {},
    /** 光标条上「删除」键中心（根坐标）上报，作为退格吞入的落点。 */
    onDeleteCenter: (Offset) -> Unit = {},
    /** 选中工具栏上「垃圾桶」键中心（根坐标）上报，作为删选区吞入的落点。 */
    onTrashCenter: (Offset) -> Unit = {},
    /** 标记区间：持久高亮的文字范围（与选区独立）。 */
    marks: List<IntArray> = emptyList(),
    /** 当前吞入动画的触发序号：作为克隆 key 的一部分，保证连续复制能重播。 */
    swallowTrigger: Int = 0,
) {
    val density = LocalDensity.current
    val glyphs = remember(session.text) { splitToGlyphs(session.text) }
    val latestSession by rememberUpdatedState(session)
    val latestChange by rememberUpdatedState(onSessionChange)
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    var panelOrigin by remember { mutableStateOf(Offset.Zero) }
    var contentOrigin by remember { mutableStateOf(Offset.Zero) }
    var draggingCaret by remember { mutableStateOf(false) }
    var dragPoint by remember { mutableStateOf(Offset.Zero) }
    var selectDragging by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    /*
     * 逐字卡的展开/收缩进度：0 = 还挤在原词块里，1 = 摊开到最终版式。
     *
     * ## 两个方向都要播（2026-11-30 回滚）
     *
     * 上一版为了让「进出编辑」那一帧不重影，把进入改成从 1f 起步、干脆不播，
     * 结果把**飞入动画整个删掉了**；退出那边 `snapTo(0f)` 之后又
     * `animateTo(0f)`，等于原地不动，**飞回也一起没了**。
     *
     * 用户要的是动画，重影另想办法。所以恢复成双向动画：
     * - 进入：0f → 1f，逐字卡从原词块位置摊开（飞入）；
     * - 退出：1f → 0f，逐字卡收回原词块位置（飞回）。
     *
     * 起点必须在动画开始处 snap，终点才交给 `animateTo`；
     * 两者写同一个值就会变成静止。
     */
    val reflowAnim = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(editExiting) {
        if (editExiting) {
            reflowAnim.snapTo(1f)
            reflowAnim.animateTo(
                0f,
                tween(EditMotion.CHIP_REFLOW_MS, easing = reversedEasing(cursorEasing())),
            )
        } else {
            reflowAnim.snapTo(0f)
            reflowAnim.animateTo(
                1f,
                tween(EditMotion.CHIP_REFLOW_MS, easing = cursorEasing()),
            )
        }
    }
    val reflow = reflowAnim.value
    val textStyle = TextStyle(fontSize = EditMetrics.GlyphSize)
    val frameColor = BoomColors.rowHighlight
    val highlightColor = BoomColors.highlight

    BoxWithConstraints(
        Modifier.fillMaxSize().onGloballyPositioned { panelOrigin = it.positionInRoot() },
    ) {
        val boardW = with(density) { maxWidth.toPx() }
        val boardH = with(density) { maxHeight.toPx() }
        val marginLeft = with(density) { EditMetrics.MarginLeft.toPx() }
        val marginRight = with(density) { EditMetrics.MarginRight.toPx() }
        val contentW = (boardW - marginLeft - marginRight).coerceAtLeast(1f)
        val tileHeight = with(density) { BoomSpec.TileHeight.toPx() }
        val rowGap = with(density) { BoomSpec.RowGap.toPx() }
        val gap = with(density) { BoomSpec.TileGap.toPx() }
        /*
         * 行避让量：**比大爆炸页克制**。
         *
         * 大爆炸的 lift = (词块高 + 上下留白×2) × 0.46，在编辑页实测把上下
         * 文字弹得太远（用户反馈「不需要被弹开这么多」）。
         * 编辑页字卡更矮，这里按**一个字卡高**取量，约原来的一半，
         * 仍足以把邻行让出底框，但不会把整页推散。
         */
        val lift = tileHeight * EDIT_ROW_LIFT_FACTOR
        // 先计算版式再绘制，不从受 graphicsLayer 影响的字符节点回读坐标。
        val baseLayout = remember(glyphs, contentW, density, textStyle) {
            val widths = FloatArray(glyphs.size) { index ->
                val glyph = glyphs[index]
                if (glyph.text.isBlank()) with(density) { EditMetrics.SpaceChipWidth.toPx() }
                else maxOf(
                    with(density) { EditMetrics.ChipMinWidth.toPx() },
                    measurer.measure(
                        androidx.compose.ui.text.AnnotatedString(glyph.text), textStyle,
                        maxLines = 1, softWrap = false,
                    ).size.width.toFloat() + with(density) { EditMetrics.ChipPadding.toPx() * 2f },
                )
            }
            val breaks = BooleanArray(glyphs.size) { index ->
                index > 0 && glyphs[index - 1].text.contains('\n')
            }
            layoutBoomTiles(widths, contentW, tileHeight, gap, rowGap, 0f, breaks)
        }
        val baseCaret = editCaretGeometry(glyphs, baseLayout, session.cursorOffset)
        /*
         * 版式**不随光标移动**。
         *
         * 曾经试过为光标工具条让出空间（把光标行以下整体下推），
         * 但那会让光标换行时整页文字跳动 —— 比工具条压住下一行更难接受。
         * 工具条与文字的遮挡是既有观感问题，独立处理。
         */
        val layout = baseLayout
        val selected = glyphs.indices.filterTo(linkedSetOf()) { index ->
            val glyph = glyphs[index]
            EditOps.selectionContains(session.selectedRanges, glyph.start, glyph.end)
        }
        /*
         * 标记覆盖的字：与选区**各自独立**的一套集合。
         *
         * 文字一变，标记区间的下标就失效了；面板里 `marks` 用
         * `remember(session.text)` 重建为空，所以这里不会读到陈旧下标。
         */
        val marked = glyphs.indices.filterTo(linkedSetOf()) { index ->
            val glyph = glyphs[index]
            marks.any { it.size >= 2 && glyph.start >= it[0] && glyph.end <= it[1] }
        }
        val markFill = EditColors.MarkFill
        val markStroke = EditColors.MarkStroke
        val selectedRows = layout.boxes.filter { it.index in selected }.map { it.row }
        val minRow = selectedRows.minOrNull() ?: -1
        val maxRow = selectedRows.maxOrNull() ?: -1
        val framePad = editFramePad(rowGap, lift, gap)
        val frameTarget = editSelectionFrame(layout, selected, contentW, framePad)
        val frameAlpha by animateFloatAsState(
            if (selected.isEmpty()) 0f else 1f,
            tween(EditMotion.SELECTION_FADE_MS), label = "editFrameAlpha",
        )
        /*
         * 底框用**和大爆炸同一套** BoomBgAnim 弹簧驱动上下沿。
         *
         * 之前这里直接 `val frame = frameTarget`，几何一次性换成目标值，
         * 于是选中/取消时框是"啪"地跳过去 —— 用户反馈「现在的没动画」。
         * 现在上下沿各自做弹簧插值，目标一变就能看到一条边滑过去。
         */
        /*
         * frameAnim 必须用 `remember { }`（不带 session.text 作 key）。
         *
         * 带 key 的话，每次改文本都会丢弃旧的上下沿状态并新建一个，
         * 新实例首帧值是 0 → 底框会从 y=0 弹一次再落到正确位置。
         * 文本改了但选区还在时（例如全选后删除再撤销），这个闪跳很明显。
         */
        val frameAnim = remember { BoomBgAnim() }
        LaunchedEffect(frameTarget) {
            if (frameTarget != null) {
                frameAnim.animateTo(
                    BoomBox(frameTarget.left, frameTarget.top, frameTarget.right, frameTarget.bottom),
                    BoomNoOvershootSpring,
                )
            } else {
                frameAnim.collapse(BoomUnsqueezeSpring)
            }
        }
        val frame = frameTarget?.let {
            Rect(it.left, frameAnim.top.value.coerceAtMost(it.bottom), it.right,
                frameAnim.bottom.value.coerceAtLeast(it.top))
        }
        val rawShifts = (0 until layout.rowCount).map { row ->            key(session.text, row) {
                val shift by animateFloatAsState(
                    boomRowShift(row, minRow, maxRow) * lift,
                    BoomNoOvershootSpring, label = "editRow$row",
                )
                shift
            }
        }
        // 邻行文字不能侵入大底框的上下留白，命中也使用这份最终行位移。
        val shifts = editRowOffsets(layout, selected, rawShifts, frame, rowGap)
        val caret = editCaretGeometry(glyphs, layout, session.cursorOffset)
        val contentInPanel = contentOrigin - panelOrigin
        val caretTopTarget = (caret?.rect?.top ?: 0f) +
            shifts.getOrElse(caret?.row ?: -1) { 0f } + contentInPanel.y
        val caretBottomTarget = caretTopTarget + tileHeight
        val caretXTarget = (caret?.rect?.left ?: 0f) + contentInPanel.x
        val caretX by animateFloatAsState(caretXTarget, cursorSpec(), label = "editCaretX")
        val caretTop by animateFloatAsState(caretTopTarget, cursorSpec(), label = "editCaretTop")
        val caretBottom by animateFloatAsState(caretBottomTarget, cursorSpec(), label = "editCaretBottom")

        /*
         * 每个字的视觉矩形只算一次：小高亮、文字与触摸命中共同读取。
         *
         * ## selectedScales 不能靠遍历副作用配对（审计 L4）
         *
         * 旧实现声明一个 `mutableListOf<Float>()`，在 `layout.boxes.map { }`
         * 里 `add(scale)`，然后按 `selectedScales[index]` 取值。
         * 这依赖"map 严格按 boxes 顺序执行且每个元素恰好 add 一次"——
         * `key(...)` 重组、提前 continue、将来加过滤条件，都会让下标错位，
         * 表现是**高亮画到了别的字上**，而且很难复现。
         *
         * 现在直接按 `box.index` 存进 [FloatArray]，索引语义由数据结构保证。
         */
        val selectedScales = FloatArray(layout.boxes.size)
        val visualRects = layout.boxes.map { box ->
            key(session.text, box.index) {
                val glyph = glyphs[box.index]
                val dodge by animateFloatAsState(
                    with(density) {
                        editDodgeDp(glyph.start, glyph.end, session.cursorOffset, box.row == caret?.row).dp.toPx()
                    }, dodgeSpring, label = "editDodge${glyph.start}",
                )
                val scale by animateFloatAsState(
                    if (box.index in selected) BoomSpec.SelectedScale else 1f,
                    BoomTileScaleSpring, label = "editSelected${glyph.start}",
                )
                selectedScales[box.index] = scale
                val rect = Rect(box.left, box.top, box.right, box.bottom)
                val entry = ghostAnchorFor(ghosts, glyph)?.let {
                    Rect(it.left - contentOrigin.x, it.top - contentOrigin.y,
                        it.left + it.width - contentOrigin.x, it.top + it.height - contentOrigin.y)
                }
                editVisualRect(rect, entry, reflow, shifts.getOrElse(box.row) { 0f }, dodge, scale)
            }
        }
        val latestVisual by rememberUpdatedState(visualRects)
        val latestSelected by rememberUpdatedState(selected)
        val latestGlyphs by rememberUpdatedState(glyphs)
        var dragBase by remember(session.text) { mutableStateOf<Array<IntArray>?>(null) }

        /*
         * 交出「当场计算飞行素材」的函数，供复制吞入动画克隆。
         *
         * 点击复制时同步调用，拿到的一定是这一帧的几何，
         * 不依赖 LaunchedEffect 的提交时机。
         * key 里带 swallowTrigger 才能连续复制同一段时重播动画。
         */
        LaunchedEffect(selected, visualRects, contentOrigin) {
            onLiveSelectionChips({
                selected.mapNotNull { index ->
                    val rect = visualRects.getOrNull(index) ?: return@mapNotNull null
                    FlyingChip(
                        key = editFlyingChipKey(index, swallowTrigger),
                        text = glyphs[index].text,
                        left = rect.left + contentOrigin.x,
                        top = rect.top + contentOrigin.y,
                        width = rect.width,
                        height = rect.height,
                    )
                }
            })
        }

        /*
         * 退格的飞行素材：**即将被删掉的那部分**。
         *
         * 与复制不同，退格没有"选中集合"可依据 —— 素材要按删除语义反推：
         * - 有选区 → 删的是整段选区，取选中字卡；
         * - 无选区 → 删的是光标前一个**码点**（emoji 是两个 char，不能用 -1）。
         * 两者都必须在改 session **之前**算好，删完几何就没了。
         */
        LaunchedEffect(selected, visualRects, contentOrigin, session.cursorOffset) {
            onLiveDeleteChips({
                val targets = if (selected.isNotEmpty()) {
                    selected.toList()
                } else {
                    /*
                     * 与 [EditOps.deleteBefore] 的删除范围**必须同源**。
                     *
                     * 这里曾经自己写 `offsetByCodePoints(-1)`，
                     * 而 deleteBefore 走的是 `previousEditableOffset` ——
                     * 后者额外把 `\r\n` 当成一个整体（Windows 粘贴进来的文本），
                     * 于是删两格却只飞一个克隆（或反过来飞错了字）。
                     */
                    val offset = session.cursorOffset.coerceIn(0, session.text.length)
                    val start = EditSessionState.previousEditableOffset(session.text, offset)
                    if (start >= offset) {
                        emptyList()
                    } else {
                        glyphs.indices.filter { idx ->
                            val g = glyphs[idx]
                            g.start < offset && g.end > start
                        }
                    }
                }
                targets.mapNotNull { index ->
                    val rect = visualRects.getOrNull(index) ?: return@mapNotNull null
                    FlyingChip(
                        key = editFlyingChipKey(index, swallowTrigger),
                        text = glyphs[index].text,
                        left = rect.left + contentOrigin.x,
                        top = rect.top + contentOrigin.y,
                        width = rect.width,
                        height = rect.height,
                    )
                }
            })
        }

        fun moveCaret(pointInPanel: Offset) {
            val point = pointInPanel - contentInPanel
            val index = editHitGlyph(visualRects, point, tileHeight * 1.2f) ?: return
            val glyph = glyphs[index]
            val rect = visualRects[index]
            val offset = if (point.x < rect.center.x) glyph.start else glyph.end
            EditOps.updateCursorOffset(latestSession, offset)?.let(latestChange)
        }

        // 手势节点覆盖整块滚动内容及避让余量；避免移动到原版式之外后点不到。
        Column(
            Modifier.fillMaxSize().verticalScroll(scroll, enabled = !selectDragging),
        ) {
            Box(
                Modifier.fillMaxWidth()
                    .height(with(density) {
                        (layout.height + 2f * lift).toDp() + EditMetrics.BoardTopPadding + 120.dp
                    })
                    .pointerInput(session.text, density, marginLeft, lift, tileHeight) {
                        val contentOffset = Offset(marginLeft, with(density) { EditMetrics.BoardTopPadding.toPx() } + lift)
                        awaitBoomGestures(
                            hitTest = { x, y ->
                                editHitGlyph(latestVisual, Offset(x, y) - contentOffset, tileHeight * 0.65f)
                            },
                            nearestHit = { x, y -> editHitGlyph(latestVisual, Offset(x, y) - contentOffset) },
                            currentSelection = { latestSelected },
                            onTap = { index ->
                                latestGlyphs.getOrNull(index)?.let { glyph ->
                                    val next = EditOps.toggleGlyphInSelection(
                                        latestSession.selectedRanges, glyph.start, glyph.end,
                                    )
                                    latestChange(EditOps.updateSelection(latestSession, next.takeIf { it.isNotEmpty() }))
                                }
                            },
                            onDragStart = { _, _ ->
                                dragBase = EditSessionState.copyRanges(latestSession.selectedRanges)
                                selectDragging = true
                            },
                            onDragMove = { anchor, hit, deselect ->
                                val first = latestGlyphs.getOrNull(anchor)
                                val last = latestGlyphs.getOrNull(hit)
                                if (first != null && last != null) {
                                    val range = EditOps.dragSelectionRange(first.start, first.end, last.start, last.end)
                                    val next = EditOps.dragSelectionFromBase(dragBase, range.first, range.second, deselect)
                                    latestChange(EditOps.updateSelection(latestSession, next.takeIf { it.isNotEmpty() }))
                                }
                            },
                            onDragEnd = { selectDragging = false },
                        )
                    },
            ) {
                Box(
                    Modifier.offset {
                        IntOffset(marginLeft.roundToInt(),
                            (with(density) { EditMetrics.BoardTopPadding.toPx() } + lift).roundToInt())
                    }
                        .width(with(density) { contentW.toDp() })
                        .height(with(density) { layout.height.toDp() })
                        .onGloballyPositioned { contentOrigin = it.positionInRoot() }
                        .drawBehind {
                            /*
                             * 标记高亮**先画**，且在选中高亮**之下**。
                             *
                             * 两者可以同时存在（标一段、再去选另一段），
                             * 顺序决定叠在一起时谁看得见。标记是旁观信息、
                             * 选中是当前操作，后者必须压在上面。
                             * 画在文字之前，所以都不会盖住字。
                             */
                            marked.forEach { index ->
                                visualRects.getOrNull(index)?.let {
                                    drawBoomMarkHighlight(
                                        it, markFill, markStroke,
                                        with(density) { BoomSpec.HighlightCorner.toPx() },
                                        with(density) { 2.dp.toPx() },
                                    )
                                }
                            }
                            // 与大爆炸同一绘制器、尺寸、颜色和顺序。
                            frame?.let {
                                drawBoomSelectionFrame(it, frameColor,
                                    with(density) { BoomSelectionStyle.FrameCorner.toPx() }, frameAlpha)
                            }
                            selected.forEach { index ->
                                visualRects.getOrNull(index)?.let {
                                    drawBoomTileHighlight(
                                        editHighlightRect(it, selectedScales[index]), highlightColor,
                                        with(density) { BoomSpec.HighlightCorner.toPx() },
                                    )
                                }
                            }
                        },
                ) {
                    layout.boxes.forEach { box ->
                        key(session.text, box.index) {
                            EditGlyphChip(
                                glyph = glyphs[box.index],
                                layoutRect = Rect(box.left, box.top, box.right, box.bottom),
                                visualRect = visualRects[box.index],
                                isSelected = box.index in selected,
                            )
                        }
                    }
                }
            }
        }
        EditCursorRail(
            session, performAction, boardW, boardH, marginLeft, marginRight,
            if (draggingCaret) dragPoint.x else caretX, caretTop, caretBottom, caretBottom,
            panelOrigin, hasCaret = true, crossKeys = true,
            onDragState = { draggingCaret = it },
            onDragPoint = { dragPoint = it },
            onDragMove = { moveCaret(it) },
            onDeleteCenter = onDeleteCenter,
        )
        /*
         * 选中工具栏：贴在选区框**上沿**，不与光标条共用一条轨道。
         *
         * 位置取 `frame.top`（已含上下留白），再减去键径与一点缝隙，
         * 于是它悬在框顶上，和用户演示图一致。
         */
        if (selected.isNotEmpty() && frame != null) {
            EditSelectionToolbar(
                topInContent = frame.top,
                contentInPanel = contentInPanel - Offset(marginLeft, 0f),
                boardWidth = boardW,
                marginLeft = marginLeft,
                marginRight = marginRight,
                performAction = performAction,
                onCopyCenter = onCopyCenter,
                onTrashCenter = onTrashCenter,
            )
        }
    }
}

@Composable
private fun EditSelectionToolbar(
    topInContent: Float,
    contentInPanel: Offset,
    boardWidth: Float,
    marginLeft: Float,
    marginRight: Float,
    performAction: (EditSymbol) -> Unit,
    /** 复制键中心（根坐标 px）上报，作为吞入动画的飞行落点。 */
    onCopyCenter: (Offset) -> Unit = {},
    /** 垃圾桶键中心（根坐标 px）上报，作为删选区的飞行落点。 */
    onTrashCenter: (Offset) -> Unit = {},
) {
    val density = LocalDensity.current
    val keyD = with(density) { EditMetrics.KeyDiameter.toPx() }
    val step = with(density) { EditMetrics.KeyStep.toPx() }
    val edge = with(density) { EditMetrics.EdgeInset.toPx() }
    /*
     * 键**骑在**上沿上，而不是整排悬在上方。
     *
     * 用户口径：「文本工具栏要像大爆炸页面一样，落在上沿中，而不是在上沿上面」。
     *
     * 旧实现是 `top = frame.top - keyD - step`，整排键完全位于底框之上，
     * 与框之间还留一个 step 的空隙。现在让键的**竖直中心**压在上沿线上，
     * 即 `top = frame.top - keyD / 2`，一半在框内、一半在框外 ——
     * 这正是大爆炸页那条工具栏与大底框的相对关系。
     */
    val top = (topInContent + contentInPanel.y - keyD / 2f).coerceAtLeast(edge)
    val contentLeft = marginLeft + contentInPanel.x
    val contentRight = boardWidth - marginRight + contentInPanel.x
    /* 三组：垃圾桶在最左、× 居中、剪贴板三键靠右（照演示图）。 */
    val pitch = keyD + step
    val trashLeft = contentLeft
    val clearLeft = (boardWidth - keyD) / 2f + contentInPanel.x
    val pasteRight = contentRight

    @Composable
    fun key(symbol: EditSymbol, left: Float, reportCenter: ((Offset) -> Unit)? = null) {
        EditVisualKey(
            label = symbol.label,
            symbol = symbol,
            modifier = Modifier
                .offset { IntOffset(left.roundToInt(), top.roundToInt()) }
                .let { m ->
                    /*
                     * 需要当落点的键把自己在根坐标里的中心上报，飞行克隆据此收口。
                     *
                     * 目前有两个：复制键（复制/剪切飞向它）和垃圾桶键（删选区飞向它）。
                     * 这两个键在同一排的两端，位置完全不同 —— 不能共用一个落点。
                     */
                    if (reportCenter == null) {
                        m
                    } else {
                        m.onGloballyPositioned {
                            val pos = it.positionInRoot()
                            reportCenter(
                                Offset(pos.x + it.size.width / 2f, pos.y + it.size.height / 2f),
                            )
                        }
                    }
                },
            round = true,
            cursorRail = true,
            tapEnabled = true,
        ) { performAction(symbol) }
    }

    key(EditSymbol.Trash, trashLeft, onTrashCenter)
    key(EditSymbol.ClearSelection, clearLeft)
    /* 靠右倒序排：粘贴贴住右缘，复制、剪切向左。 */
    key(EditSymbol.Paste, pasteRight - keyD)
    key(EditSymbol.Copy, pasteRight - keyD - pitch, onCopyCenter)
    key(EditSymbol.Cut, pasteRight - keyD - pitch * 2f)
}

/**
 * 吞入动画的收口键。
 *
 * 三个来源，三个不同的按钮，不能合并：
 *
 * - [Copy]  —— 选中工具栏右侧的「复制」键（复制、剪切都飞向它）；
 * - [Delete] —— 正文右侧光标条上的「退格」键（退格删一个字飞向它）；
 * - [Trash] —— 选中工具栏**最左端**的垃圾桶（删整段选区飞向它）。
 *
 * [Delete] 和 [Trash] 曾经共用一个落点，结果点垃圾桶时文字飞向退格键。
 */
internal enum class SwallowTarget { Copy, Delete, Trash }

/**
 * 落点键中心的回退顺序。
 *
 * 复制飞向「复制」键、退格飞向「删除」键、删选区飞向「垃圾桶」键，
 * 但三者的中心都由各自按钮的 `onGloballyPositioned` 上报 ——
 * 首次组合、或工具栏刚重建的那一帧可能还没上报（null）。
 * 此时若直接返回 null，整段动画会被 [CopySwallowOverlay] 的守卫静默跳过：
 * 用户看到的是"点了没反应"。
 *
 * 退一步飞向同一个工具栏上的兄弟键，动画至少在正确的方向上落地；
 * 全都为空才真的跳过。
 */
internal fun swallowFallback(
    kind: SwallowTarget,
    copyCenter: Offset?,
    deleteCenter: Offset?,
    trashCenter: Offset? = null,
): Offset? = when (kind) {
    SwallowTarget.Copy -> copyCenter ?: deleteCenter
    SwallowTarget.Delete -> deleteCenter ?: copyCenter
    /*
     * 垃圾桶没上报时，优先退到复制键 —— 两者同在选中工具栏那一排，
     * 退到光标条的退格键会横跨半个屏幕，那正是这次要修的观感错误。
     */
    SwallowTarget.Trash -> trashCenter ?: copyCenter ?: deleteCenter
}

internal fun splitToGlyphs(text: String): List<Glyph> {
    val out = ArrayList<Glyph>(text.length)
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        val end = i + Character.charCount(cp)
        val value = String(Character.toChars(cp))
        out.add(Glyph(value, i, end, value.isBlank() || value.all { !it.isLetterOrDigit() }))
        i = end
    }
    return out
}

internal class GlyphBounds {
    private val rects = HashMap<Int, Rect>()
    fun put(index: Int, rect: Rect) {
        rects[index] = rect
    }

    fun clear() = rects.clear()

    fun hit(pos: Offset): Int = rects.entries.minByOrNull { (_, r) ->
        val dx = maxOf(0f, r.left - pos.x, pos.x - r.right)
        val dy = maxOf(0f, r.top - pos.y, pos.y - r.bottom)
        dx * dx + dy * dy
    }?.key ?: -1
}
