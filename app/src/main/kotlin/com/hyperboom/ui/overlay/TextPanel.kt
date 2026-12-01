package com.hyperboom.ui.overlay

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.layout.widthIn
import com.hyperboom.R
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hyperboom.capture.CaptureResult
import com.hyperboom.capture.TextTokenizer
import kotlin.math.abs

/**
 * 算出"炸开原点"要高亮的词块下标。
 *
 * ## 规则：是单词就用单词，是文字就用文字
 * 1. 长按点命中某个词块内部 → 只高亮**那一个词块**。
 *    如果那个词块是一个词（ICU 切出来的词），高亮的就是这个单词。
 * 2. 长按点落在词块之间的空白/标点缝里 → 没有词块包含它，
 *    这时退一步取**距离最近的那个词块**，而不是什么都不画
 *    （用户点了半天，界面上一定要有"我从这儿点的"反馈）。
 * 3. 词块列表为空 → 返回空集，不画。
 *
 * ## 为什么不用 anchorRect 反查
 * `anchorRect` 是取词时算出的**整段包围盒**，粒度太粗：
 * 拿它去比对会命中一大片词块，高亮出来"一大团"，
 * 反而看不出用户到底点了哪个词。
 * 字符下标 `anchorOffset` 是精确到字符的，用它最准。
 */
internal fun originChipIndices(chips: List<Chip>, anchorOffset: Int): Set<Int> {
    if (chips.isEmpty()) return emptySet()
    /*
     * 负数表示"这一屏不是长按点出来的"（例如翻页换上的新一页）。
     *
     * 翻页后触点早已不在当前文本里，硬算一个偏移只会落到第一个词上，
     * 于是新一页永远有一个词被高亮着 —— 看着像"我没点它却在选中"。
     * 直接返回空集：翻页后的页面不画原点高亮。
     */
    if (anchorOffset < 0) return emptySet()
    // 1. 精确命中：anchorOffset 落在某个词块的 [start, end) 内。
    val exact = chips.indexOfFirst { anchorOffset >= it.start && anchorOffset < it.end }
    if (exact >= 0) return setOf(exact)
    // 2. 落在缝隙里：取字符距离最近的词块。
    var best = -1
    var bestDistance = Int.MAX_VALUE
    chips.forEachIndexed { index, chip ->
        val distance = when {
            anchorOffset < chip.start -> chip.start - anchorOffset
            anchorOffset >= chip.end -> anchorOffset - chip.end
            else -> 0
        }
        if (distance < bestDistance) {
            bestDistance = distance
            best = index
        }
    }
    return if (best >= 0) setOf(best) else emptySet()
}

/** 一个词块：文字 + 它在原文里的字符区间。 */
/**
 * 一个词块。
 *
 * [sourceLine] 是它在**原文**里所属的行号（0 起）。
 * 排版时按它分组：同一个 sourceLine 的词块组成一个"原文行"，
 * 行内再按可用宽度自然折行；不同 sourceLine 之间留一段空隙。
 * 这样炸开后的排布就和原文的行结构一致（用户参考图一的效果），
 * 而不是被打平成一片。
 */
data class Chip(
    val text: String,
    val start: Int,
    val end: Int,
    val sourceLine: Int = 0,
)

/**
 * 词块面板，对齐参考截图 + 原版 BoomChipPage：
 *
 * 1. 未选中时所有词块平铺，白底卡片 + 浅灰描边（浅色）／暗底白字（深色）；
 * 2. 有选区后：
 *    - 选区**整块被一个高亮外框包住**（用户明确要的"高亮框住选中的"）；
 *    - 选区所在行**放大**并把上下行**挤压**开；
 *    - 选区之外的字**变淡**；
 *    - 高亮框**上方浮出一排圆形按钮**。
 * 3. 所有变化都带过渡动画。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TextPanel(
    result: CaptureResult,
    closing: Boolean,
    onDismiss: () -> Unit,
    onCopy: (String) -> Unit,
    onShare: (String) -> Unit,
    onSearch: (String, Int) -> Unit,
    /**
     * 编辑页是否正在退场。
     *
     * 退场时面板高度要从满屏平滑收回 76%（"上下往里缩"），
     * 与进入时"上下展开"是同一段动画的反向。
     */
    editExiting: Boolean = false,
    /** 是否还有更早的段落可上翻。 */
    hasPrevious: Boolean = false,
    /** 是否还有更晚的段落可下翻。 */
    hasNext: Boolean = false,
    /** 上翻（加载触点之前的段落）。 */
    onPagePrevious: () -> Unit = {},
    /** 下翻（加载触点之后的段落）。 */
    onPageNext: () -> Unit = {},
    /**
     * 外部受控的选中词块集合。
     *
     * 传 null 时面板自己管（旧行为）；传非 null 时由外部驱动，
     * 这样返回键才能"先取消选中再退出"（见 BoomOverlayController.onBackPressed）。
     */
    externalSelection: Set<Int>? = null,
    /** 选中变化时回报，供外部记录。 */
    onSelectionChange: (Set<Int>) -> Unit = {},
    /**
     * 返回键「还原拆词」信号（递增计数）。
     *
     * 词块表活在面板内部，控制器拿不到，
     * 所以用计数变化当事件：一变就把斩开的字合回原词。
     * 详见 [com.hyperboom.ui.overlay.OverlayHostState.requestRestoreSplit]。
     */
    restoreSplitSignal: Int = 0,
    /** 面板当前是否处于「已斩开」状态，回报给控制器做返回键分级。 */
    onSplitActiveChange: (Boolean) -> Unit = {},
    /**
     * 进入编辑模式。
     *
     * 参数是**当前全文**（不是选中部分）—— 编辑页要把整段文字变成可编辑的
     * 连续文本流，选没选中都从全文开始。
     */
    onEnterEdit: (String) -> Unit = {},
    /** 是否已经处于编辑态（此时本面板不渲染，由编辑页接管）。 */
    editing: Boolean = false,
    /**
     * 进入编辑前，把当前词块的屏幕快照交出去。
     *
     * ## 为什么需要这个回调
     *
     * 切到编辑页后词块树整棵被替换，没法再给它们做位移动画。
     * 所以必须在**切换之前**把每个词块的位置、尺寸、文字记下来，
     * 交给上层画成"残影"完成飞散动画 —— 这正是 NovaText 里
     * `captureModeTransitionState()` 干的事。
     *
     * 词块坐标已经由 [ChipBoard] 的 `chipBounds` 每帧维护好，这里只是
     * 搭一次桥，不额外测量。
     */
    onTransitionSnapshot: (List<ChipGhostSeed>) -> Unit = {},
) {
    /*
     * 编辑回写后重新切词。
     *
     * key 是 `result`（含 text），编辑提交会替换整个 payload，
     * 于是 result 变了 → chips 重建。显式写出来是因为这一步很容易
     * 被误改成 `remember(Unit)`，那样编辑完回到选词页会看到旧词块。
     */
    var chips by remember(result) {
        mutableStateOf(
            TextTokenizer.split(result.text).map { Chip(it.text, it.start, it.end, it.line) },
        )
    }
    /*
     * 换文本（翻页 / 重识别）后必须清空选中。
     *
     * ## 用户报的"翻页后框住一片空白"
     * 选中集合是按**词块下标**存的。翻页后 chips 整批换掉，
     * 但 externalSelection 还留着上一页的下标 ——
     * 那些下标在新 chips 里对应的是完全不相干的词，
     * 甚至越界。于是高亮框按错误的词块算包围盒，
     * 画到内容区外面，看起来就是"框住了一片空白"。
     *
     * 用 result 作为 key：只要文本变了就清空。
     */
    androidx.compose.runtime.LaunchedEffect(result.text) {
        onSelectionChange(emptySet())
    }
    /*
     * 选中状态可能是外部受控的（返回键要能清空它）。
     * 非受控时退回局部 state，保证单独调用 TextPanel 也能工作。
     */
    var localSelected by remember(result) { mutableStateOf<Set<Int>>(emptySet()) }
    val selected = externalSelection ?: localSelected

    /**
     * 统一的写入口：同时更新本地态与通知外部。
     *
     * ## 受控模式下 localSelected 也必须写
     * 旧实现只写 localSelected，而读取用的是 `externalSelection ?: localSelected`。
     * 受控时（浮层里就是这样）读取永远走 externalSelection，
     * 于是 `localSelected` 成为死值；一旦外部某次把
     * externalSelection 传回 null（例如切到非受控的分支），
     * 选中状态会瞬间"复活"成很久以前的旧值。
     * 两处同时写，行为才可预期。
     */
    fun setSelected(value: Set<Int>) {
        localSelected = value
        onSelectionChange(value)
    }
    /** 每次点复制 +1，用于触发原版"吞"动画。 */
    /*
     * 用 Unit 作 key（而非 result）：复制后若 panels 因任何原因重组，
     * 这个计数不能归零，否则"吞"动画刚播一帧就被重置回普通图标。
     */
    var swallowTrigger by remember { mutableStateOf(0) }

    /** 内容区原点（根坐标系），用于把根坐标换算成本层局部坐标。 */
    var contentOrigin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }

    /**
     * 内容区尺寸。
     *
     * 提取胶囊列要判断"右边放不放得下"，必须知道本层可用宽度；
     * 和 contentOrigin 一起在同一次 onGloballyPositioned 里记下来，
     * 保证两者永远来自同一次布局。
     */
    var contentSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }

    /*
     * ## 工具栏"松手才出现"
     *
     * 用户要求：拖选过程中**只有选词高亮**，
     * 底框、挤压动画、工具栏全部等到松手之后再出现。
     *
     * 道理很实在：拖动时手指正压在文字上，工具栏浮在选区上方会直接挡住
     * 用户正在拖的那几行；而挤压把行顶开又会让手指下的字移位，
     * 越拖越对不准。松手后才需要"下一步动作"，那时再给工具栏才有意义。
     *
     * 这里维护 TextPanel 自己的"已提交选区"：
     * 拖动中保持上一次的值，松手立刻同步成最新选区。
     */
    var dragging by remember { mutableStateOf(false) }
    var settledSelection by remember { mutableStateOf(selected) }
    if (!dragging && settledSelection != selected) {
        /* 非拖动状态下同步（点击、外部清空、拆词都要立刻反映）。 */
        settledSelection = selected
    }

    /**
     * 提取菜单是否展开。
     *
     * ## 为什么状态在这里而不在工具条里
     * 菜单要锚在**底框（选区高亮框）右沿**，而底框矩形只有这一层算得出。
     * 更要紧的是：工具条那一排被 offset{} 平移过，
     * 在它内部开 Popup 时偏移会叠加到平移上，实测直接贴到屏幕最底部。
     * 所以状态提到这里，Popup 也画在这一层。
     */
    /*
     * 这里原本有一个 `toolbarTopLocal` 状态：工具条算完 barY 后写进去，
     * 提取菜单再读出来。那是**滚动时工具栏抖动的直接来源**之一 ——
     * 它是在组合期写状态：
     *
     *   组合 → 写 toolbarTopLocal → 失效 → 再组合 → 再写 → …
     *
     * 每帧多跑一轮组合，工具栏位置就比文字**晚一帧**落地，
     * 滚动时看起来就是一直在抖。
     *
     * 现在改成：几何量在同一次组合里算一次，两个消费方共用局部变量，
     * 组合期一次状态写入都没有。
     */

    /*
     * 胶囊列是否已经被"用掉"。
     *
     * ## 为什么不再是开关
     * 「提取」键已经删掉，胶囊列现在**识别到内容就自动出现**，
     * 不需要用户点任何东西。
     *
     * 但用户点开某一颗胶囊（弹出结果面板）之后，那一列不该继续挂在文字上。
     * 所以保留一个"已用掉"标记：点过就收起。
     *
     * 用 `remember(selected)` 而不是普通状态：
     * 选区一变（重新选一段、增删词块）标记自动复位，
     * 新内容重新判定、该出现就出现。
     */
    var extractDismissed by remember(selected) { mutableStateOf(false) }


    /** 本次要飞走的词块快照（复制瞬间抓取）。 */
    var flying by remember { mutableStateOf<List<FlyingChip>>(emptyList()) }

    /**
     * 词块表提升到这一层。
     *
     * ## 为什么要提升
     * 右上角「复制全部」要拿到**每个词块的真实矩形**才能做出和选中复制
     * 一样的飞入动画。而这些数据原本都在内层 `BoomSplitPanel` 里，
     * `PanelHeader` 在外面拿不到。
     *
     * 现在把 `boomTiles` 提到本层，内外共用同一份；
     * 内层的「分词」操作通过 [setBoomTiles] 回写。
     */
    var boomTiles by remember(result.text) {
        mutableStateOf(splitIntoBoomTiles(result.text))
    }

    /** 工具栏复制键中心（根坐标 px），由按钮上报。 */
    var copyCenter by remember { mutableStateOf<androidx.compose.ui.geometry.Offset?>(null) }

    /**
     * 右上角「复制全部」键中心（根坐标 px）。
     *
     * 必须单独记：之前只有 copyCenter，点右上角时动画目标仍是工具栏那个键，
     * 于是词块飞错了地方。
     */
    var copyAllCenter by remember { mutableStateOf<androidx.compose.ui.geometry.Offset?>(null) }

    /** 右上角复制键的动画触发计数。 */
    var copyAllTrigger by remember { mutableStateOf(0) }

    /**
     * 本次复制动画的目标点。
     *
     * 点工具栏那个键 → 飞向工具栏；点右上角 → 飞向右上角。
     * 之前只有 `copyCenter`（工具栏那个），所以两条路径都飞向工具栏。
     */
    var flyingTarget by remember { mutableStateOf<androidx.compose.ui.geometry.Offset?>(null) }

    /**
     * 词块当前矩形（根坐标），供"飞走"动画取位置。
     *
     * ## 不能用 mutableStateMapOf
     * ChipBoard 内部已经刻意改成"普通 Map + 版本号"，就是为了
     * 避免每个词块 onGloballyPositioned 都触发一次快照写入。
     * 这一份如果还用 StateMap，等于把同样的重组风暴又引回来
     * （词块一多就明显掉帧）。这里只在**点复制那一刻**读它，
     * 不需要参与重组，普通 Map 足够。
     */
    /*
     * 词块矩形表 —— 用 TileBoundsGate 而不是裸 Map。
     *
     * 门控（滚动期间不许推版本号）是有单测的不变量，见 TileBoundsGateTest。
     * 放在这里内联手写一遍的话，测试测的就不是线上跑的那份逻辑了。
     */
    val tileGate = remember { TileBoundsGate() }
    /* 读矩形时统一转成 Compose 的 Rect，调用处保持原样。 */
    fun gateRect(index: Int): Rect? = tileGate.rectOf(index)?.let {
        Rect(it.left, it.top, it.right, it.bottom)
    }

    /**
     * 取当前词块快照，供编辑转场画残影。
     *
     * ## 数据来源
     * [tileGate] 每一帧都在记录每个词块在**根坐标系**里的矩形
     * （BoomSplitPanel 的 onTileBounds 上报，见上面的注释）。
     * 切编辑那一刻读一次 `snapshot()` 即可，不需要重新测量。
     *
     * ## 为什么带文字
     * 残影要画成"看起来就是原来那些词块"的样子。只画灰块的话，
     * 用户视觉上会觉得"选中态突然没了"，飞散动画反而更突兀。
     * 这里带上文字和选中态，残影就能保持选中色。
     *
     * ## 坐标
     * 根坐标系 → 减去内容区原点，换成 TextPanel 内容区的局部坐标，
     * 与残影层的绘制坐标系一致。
     */
    fun snapshotChips(): List<ChipGhostSeed> {
        val rects = tileGate.snapshot()
        if (rects.isEmpty()) return emptyList()
        val origin = contentOrigin
        return boomTiles.mapIndexedNotNull { idx, tile ->
            val r = rects[idx] ?: return@mapIndexedNotNull null
            ChipGhostSeed(
                index = idx,
                text = tile.text,
                left = r.left - origin.x,
                top = r.top - origin.y,
                width = (r.right - r.left),
                height = (r.bottom - r.top),
                selected = idx in selected,
                // 转场时按字符区间把单字对齐到原词块的位置（源码 animateModeTransition）。
                start = tile.start,
                end = tile.end,
            )
        }
    }
    /*
     * 词块矩形的版本号。
     *
     * chipRects 是普通 Map（不是 StateMap），写入不会触发重组 ——
     * 这是刻意的：词块上百个，若每个 onGloballyPositioned 都写快照状态，
     * 会造成持续的"写入→重组→重新布局→再写入"循环，一屏几十个词块就掉帧。
     * 需要读取时用这个版本号当 remember 的 key，就能在"确实变了"时刷新一次。
     */
    var chipRectsVersion by remember { mutableStateOf(0) }
    /*
     * 面板自己的滚动状态。
     *
     * 之前这份状态藏在 BoomSplitPanel 内部，外层完全不知道"现在是不是在滚"。
     * 结果滚动时选区矩形每帧都在动，工具条的上下落点判定也跟着每帧重算，
     * 选区一经过临界高度就在两个落点之间反复翻 —— 用户看到的就是工具栏抖。
     *
     * 现在由这里持有并传给面板，外层就能读 isScrollInProgress。
     */
    val boomScrollState = androidx.compose.foundation.rememberScrollState()
    /*
     * 只在"开始滚 / 停止滚"这一刻变化，滚动过程中不会每帧触发重组。
     * 直接读 isScrollInProgress 会让整个 TextPanel 每帧重组一次。
     */
    val boomScrolling by remember {
        androidx.compose.runtime.derivedStateOf { boomScrollState.isScrollInProgress }
    }
    /*
     * 滚动基线：boomSelectionRect 这份根坐标是在哪个 scrollValue 下量到的。
     *
     * ## 为什么需要它
     * 滚动中我们**冻结** boomSelectionRect（见下面的 onTileBounds），
     * 于是工具条 y 也跟着冻结。但视觉上工具条必须跟着文字一起走，
     * 否则就成了"文字滚走了、按钮留在原地"。
     *
     * 补偿量 = 当前 scrollValue - 基线值，纯减法、不重新测量，
     * 由 graphicsLayer 在绘制阶段读取，不会触发重组。
     */
    val scrollBaseline = remember { floatArrayOf(0f) }
    /*
     * "炸开原点"高亮：面板整个生命周期内一直标着用户是从哪段文字点开的。
     *
     * ## 为什么单独做一个，而不是复用选中高亮
     * 选中高亮（蓝色 9-patch + 整行框）是**用户操作的结果**，
     * 会随点选/取消而变。而原点高亮是**这次炸开的来源标记**，
     * 全程不变 —— 用户翻看词块、改选、复制之后，
     * 依然能一眼看出"我是从这句话点开的"。
     *
     * ## 粒度：是单词就用单词，是文字就用文字
     * 直接取 anchorOffset 落在的那个词块：
     * - 长按落在某个词上 → 这个词块就是那个词 → 只高亮它；
     * - 长按落在没有词边界的整段文字上（整段被切成一个词块）
     *   → 这个词块本身就是那段文字 → 高亮出来的就是那段文字。
     * 两种粒度用同一套规则自然成立，不需要额外判断。
     */
    val originIndices = remember(chips, result.anchorOffset) {
        originChipIndices(chips, result.anchorOffset)
    }
    /*
     * 锚点词块必须与原点高亮**完全一致**。
     *
     * 旧实现是两套独立计算：
     *   anchorIndex    = chips.indexOfFirst { anchorOffset 落在其区间内 }   // 可能 -1
     *   originIndices  = 同一套命中 + "最近词块"回退                        // 一定有值
     * 一旦长按落在词块缝隙里，anchorIndex 为 -1（字重不高亮），
     * 而 originIndices 有值（描边高亮）—— 用户看到描边在一个词上、
     * 加粗却在别处或根本没有，两个标记打架。
     *
     * 现在统一从 originIndices 取，语义天然一致。
     * 空集时回退到 -1，`emphasized = (index == -1)` 恒为 false。
     */
    val anchorIndex = remember(originIndices) { originIndices.firstOrNull() ?: -1 }
    /*
     * key 必须包含 result.text。
     * 翻页后 chips 是新列表、selected 也可能恰好没变，
     * 只按 (selected, chips) 记忆在极端情况下会拿到上一页拼出的文字。
     */
    val selectedText = remember(selected, chips, result.text) {
        sliceSelection(result.text, chips, selected)
    }

    PanelScaffold(
        result = result,
        closing = closing,
        onDismiss = onDismiss,
        // 编辑态时面板几何插值到满屏（见 bigbang-nova/docs/edit-mode-transition-animation.md）。
        isEditMode = editing,
        /* 编辑退场时高度从满屏收回到 76%，与进入对称。 */
        editExiting = editExiting,
        toolBar = {
            PanelHeader(
                charCount = result.text.length,
                selectionCount = selected.size,
                captureSource = result.source,
                onBack = onDismiss,
                /*
                 * 左上角改为手写笔：进入编辑模式（原来是返回箭头）。
                 * 先取快照再切模式，顺序不能反：onEnterEdit 会立刻把 editSession 置上，
                 * 下一次重组时词块面板已经不在了，那时再取就是空。
                 */
                onEdit = {
                    onTransitionSnapshot(snapshotChips())
                    onEnterEdit(result.text)
                },
                /*
                 * ==================== 右上角：复制全部 ====================
                 *
                 * 之前这里只调 `onCopy(result.text)`，所以：
                 * - 文字确实进了剪贴板；
                 * - 但 `flying` 没有被赋值 → 飞入动画不播，也没有任何反馈，
                 *   看起来就像"点了没反应"。
                 *
                 * 现在：所有词块都抓一份克隆交给动画层，同时复制全文。
                 * `boomTiles` / `gateRect` / `copyCenter` 都在这一层作用域内，
                 * 直接可用。
                 */
                onCopyAll = {
                    /*
                     * ==================== 右上角：复制全部 ====================
                     *
                     * 用和「选中复制」**完全同一套坐标**：
                     * `boomTiles` 现在提升到了本层，`gateRect(i)` 给的是
                     * 词块在根坐标系里的真实矩形。
                     *
                     * 之前这里只调 `onCopy(result.text)`，`flying` 没被赋值，
                     * 所以既没有动画也没有反馈，看起来像"点了没反应"。
                     */
                    flying = boomTiles.indices.mapNotNull { index ->
                        val rect = gateRect(index) ?: return@mapNotNull null
                        FlyingChip(
                            key = "all-$index-$swallowTrigger",
                            text = boomTiles[index].text,
                            left = rect.left,
                            top = rect.top,
                            width = rect.width,
                            height = rect.height,
                        )
                    }
                    flyingTarget = copyAllCenter
                    onCopy(result.text)
                    swallowTrigger += 1
                    copyAllTrigger += 1
                },
                onCopyAllCenterMeasured = { copyAllCenter = it },
                copyAllTrigger = copyAllTrigger,
                /*
                 * 全选：把所有词块一次性选中。
                 *
                 * 已经全选时再点一次就取消 —— 与工具栏里"再点一次取消"的
                 * 既有习惯一致，也避免用户误以为按钮坏了。
                 */
                onSelectAll = {
                    val all = boomTiles.indices.toSet()
                    setSelected(if (selected.size == all.size) emptySet() else all)
                },
                /*
                 * 分享全文：有选中就分享选中，没选中分享整段。
                 *
                 * 用 `selectedText` 而不是 `boomSelectedText` ——
                 * 后者在工具条那一层才定义（第 679 行附近），
                 * 顶栏这里还取不到。
                 */
                onShareAll = { onShare(selectedText.ifBlank { result.text }) },
            )
        },
    ) { contentModifier ->
        /*
         * 用 Box 叠放"内容"与"飞行动画层"。
         *
         * ## 这就是"复制后全部文字消失"的根因
         * 之前这两个是 **Column 的兄弟节点**：
         *   Column {
         *       CopySwallowOverlay(Modifier.fillMaxSize())   // 抢满高度
         *       Column(Modifier.fillMaxSize()) { 词块 }
         *   }
         * 同级的 fillMaxSize 会各自争抢父容器高度，
         * 后一个（词块区）被压到 0 高度 ——
         * 复制时 `flying` 从空变成非空，动画层开始参与测量，
         * 词块区立刻被挤没，视觉上就是"文字全部消失"。
         *
         * 改成 Box 叠放后，动画层只是覆盖在上面，
         * 完全不参与高度分配，词块区尺寸不受影响。
         */
        Box(
            modifier = Modifier.fillMaxSize().onGloballyPositioned {
                contentOrigin = it.positionInRoot()
                contentSize = it.size
            },
        ) {
            /*
             * 分词区换成「大爆炸单字词块面板」（见 BoomSplitPanel）。
             *
             * ## 为什么整块换掉，而不是在 ChipBoard 里改
             * 旧 ChipBoard 的框架是「ICU 词 + FlowRow + 回读 boundsInRoot」：
             * - 词块粒度是"词"，不是"字"；
             * - 高亮靠每个词块自己换 9-patch，一行连续选中就是 N 块小蓝底；
             * - 位置信息滞后一帧，高亮框第一帧必然错位。
             * 这三点互相耦合，改一处牵动另外两处，只能换成
             * 「先算版式、再画一整块高亮」的新实现。
             *
             * ## 保留的能力
             * - 选中态仍由外部受控（返回键先清选中再退出）；
             * - 复制「吞入」动画照旧：词块矩形由 onTileBounds 实时上报，
             *   选中文字按原文下标拼回（sliceBoomSelection）；
             * - 浮动操作条仍在选区上方/下方浮出。
             */
            /*
             * 词块表要能被整体替换：「分词」按钮会把选中的词拆成单字，
             * 所以它必须是 state，不能是 remember 出来的常量。
             */
            /*
             * `boomTiles` 已提升到外层（见文件上半部分），这里直接用。
             * 内层的「分词」操作通过 `setBoomTiles` 回写，
             * 保证外层「复制全部」拿到的词块与屏幕上的完全一致。
             */
            val setBoomTiles: ((List<BoomTile>) -> Unit) = { next -> boomTiles = next }
            /*
             * 是否处于「已斩开」状态。
             *
             * 判定完全看数据：只要还有词块带着 splitGroupId，就是斩开过。
             * 用派生状态而不是额外开关，避免两者不一致
             * （例如还原后忘记复位，按钮就永远亮着）。
             */
            val splitActive = remember(boomTiles) {
                boomTiles.any { it.splitGroupId != null }
            }
            /* 把斩开状态回报出去，返回键据此决定先还原还是先取消选中。 */
            androidx.compose.runtime.LaunchedEffect(splitActive) {
                onSplitActiveChange(splitActive)
            }
            /*
             * 返回键触发还原。
             *
             * 只在信号真的变化时执行一次；信号初值也走一遍 LaunchedEffect，
             * 但那时 splitActive 为 false，mergeSplitGroups 会原样返回，无副作用。
             */
            androidx.compose.runtime.LaunchedEffect(restoreSplitSignal) {
                if (restoreSplitSignal > 0 && splitActive) {
                    val (nextTiles, nextSelected) =
                        mergeSplitGroups(boomTiles, selected)
                    setBoomTiles(nextTiles)
                    setSelected(nextSelected)
                }
            }
            /*
             * 滚动停止：把基线推到当前位置，并刷新一次版本号。
             *
             * 刷新是为了让 boomSelectionRect 落到"滚动后的真实位置"，
             * 这样下一次滚动从正确的基线起算，不会累积偏差。
             */
            androidx.compose.runtime.LaunchedEffect(boomScrolling) {
                if (!boomScrolling) {
                    scrollBaseline[0] = boomScrollState.value.toFloat()
                    if (tileGate.settle()) chipRectsVersion++
                }
            }

            val boomSelectedText = remember(selected, boomTiles) {
                sliceBoomSelection(result.text, boomTiles, selected)
            }
            /* 选区包围盒（根坐标），只用于给浮动按钮定位。 */
            val boomSelectionRect = remember(selected, chipRectsVersion) {
                val rects = selected.mapNotNull { gateRect(it) }
                if (rects.isEmpty()) {
                    null
                } else {
                    Rect(
                        left = rects.minOf { it.left },
                        top = rects.minOf { it.top },
                        right = rects.maxOf { it.right },
                        bottom = rects.maxOf { it.bottom },
                    )
                }
            }

            BoomSplitPanel(
                text = result.text,
                tiles = boomTiles,
                skipEnterAnimation = true,
                selected = selected,
                hasPrevious = hasPrevious,
                hasNext = hasNext,
                onPagePrevious = onPagePrevious,
                onPageNext = onPageNext,
                /* 内容整体垂直居中（用户明确要求，不要改）。 */
                centerContent = true,
                /* 能不能继续翻，必须让用户看得见。 */
                pagingHint = true,
                /*
                 * ==================== 长按原点标记 ====================
                 *
                 * 传**两套**定位依据，面板按优先级自己选：
                 *
                 * 1. `anchorX` / `anchorY`：长按那一刻的真实触点坐标
                 *    （调用侧已换算成窗口内坐标）。这是**首选** ——
                 *    手指按在哪，圆点就落在哪，不经过任何推理。
                 * 2. `anchorOffset`：字符下标，面板用它反查词块再取中心。
                 *    作为**兜底**，用于翻页后 x/y 失效但下标仍有效的场景。
                 *
                 * ## 为什么两个都要
                 *
                 * 只用 anchorOffset 时，它的精度取决于取词路径：
                 * LSP 路径由宿主 Layout 直接给出很准，但 root 节点树路径
                 * 早期是"取整块文字的中点"—— 一个 50 字的气泡按第 3 个字，
                 * 圆点会跑到第 25 个字上。这就是"按这儿、圆点在那儿"。
                 *
                 * 现在 root 侧已改成按触点横向比例算真实下标，
                 * 但即便下标仍有一点误差，只要有真实坐标，圆点就永远准确。
                 */
                anchorOffset = result.anchorOffset,
                anchorX = result.x,
                anchorY = result.y,
                onDraggingChange = { dragging = it },
                scrollState = boomScrollState,
                closing = closing,
                onSplit = {
                    /*
                     * 「分词」：把**已选中**的词块拆成单字。
                     *
                     * 需要同时替换词块表与选中集合（词 3 → 字 3..5），
                     * 只换表会让选中整体错位。
                     */
                    val (nextTiles, nextSelected) =
                        splitSelectedTilesToChars(boomTiles, selected)
                    setBoomTiles(nextTiles)
                    setSelected(nextSelected)
                },
                onSelectionChange = { setSelected(it) },
                showHeader = false,
                modifier = contentModifier,
                onTileBounds = { index, rect ->
                    /*
                     * ## 滚动中只更新 map，**不推版本号**
                     *
                     * 这是"选中文本后上下滚动，工具栏一直抖"的根因。
                     *
                     * 滚动时每个词块的 positionInRoot 每帧都变，
                     * 于是这里每帧被调用 N 次。旧写法每次变化都 ++ 版本号：
                     *
                     *   滚动一帧 → N 个词块上报 → 版本号 +N → TextPanel 重组
                     *   → boomSelectionRect 重算 → 工具条 y 变 → 布局重排
                     *   → onGloballyPositioned 再跑 → 版本号又 +N → …
                     *
                     * 一个稳定的反馈环，每帧跑好几轮，肉眼就是持续抖动。
                     *
                     * 现在滚动期间只写 map（复制"吞入"动画要用最新位置），
                     * 版本号留到滚动停止后统一 +1 一次。
                     */
                    if (
                        tileGate.report(
                            index,
                            TileBoundsGate.Rect4(rect.left, rect.top, rect.right, rect.bottom),
                            scrolling = boomScrolling,
                        )
                    ) {
                        chipRectsVersion++
                    }
                },
            )

            /*
             * 浮动操作条：选中非空时浮出。
             *
             * 位置依旧优先放选区上方；上方放不下就放下方。
             * 单位必须统一到 px —— boomSelectionRect 来自 boundsInRoot（px），
             * 而 TOOLBAR_HEIGHT 是 Dp，直接拿 .value 当像素会在高 dpi 屏上少算 2.75 倍，
             * 按钮就压到字上。
             */
            /*
             * ## 工具栏的显示规则
             *
             * 用户要求：底框出现之后，增删改选中文本时**工具栏不要消失**，
             * 不必等新改动生效再重新出现。
             *
             * 所以这里不再看 `dragging`：
             * - 还没有任何底框（settledSelection 为空）→ 不显示；
             * - 已经有底框 → 一直显示，拖动期间也保持，
             *   位置跟着"已提交选区"的包围盒走（不会跟着手指乱跳）。
             *
             * 注意用 settledSelection 而不是 selected：
             * 拖动中 selected 每帧都在变，工具栏会跟着手指上下抖。
             */
            /*
             * ==================== 工具条几何：算一次，两边共用 ====================
             *
             * ## 为什么提到 if 外面
             * 之前 barY 只在工具栏那一块里算，算完写进一个 State（toolbarTopLocal），
             * 提取菜单再读回来。那次写发生在**组合期**：
             *
             *   组合 → 写状态 → 失效 → 重新组合 → 再写 …
             *
             * 滚动时选区矩形每帧都在变，这条回路就每帧多跑一轮，
             * 工具栏位置总比文字**晚一帧**落地 —— 用户看到的就是「抖动」。
             *
             * 现在这里只算局部值，组合期零状态写入，
             * 工具栏和提取菜单读的是同一份结果，不会互相打架。
             *
             * ## 位置规则（用户明确要求，不要改）
             * 灰底的上边缘从工具条**正中间**穿过：上半截露在灰底外、下半截压在灰底内。
             * 几何上 = 工具条竖直中心对准灰底上沿：
             *   barTop = 灰底上沿 - 工具条高 / 2
             * 灰底上沿 = 选区上沿再往外扩 ROW_BOX_PAD_PX。
             *
             * 上方放不下（选区紧贴标题栏）时退回「骑在灰底下沿」，
             * 保持同样的半压观感，而不是整排跳到文字下方挡住别的行。
             */
            val barDensity = androidx.compose.ui.platform.LocalDensity.current
            val barHeightPx = with(barDensity) { TOOLBAR_HEIGHT_NOW.toPx() }
            val barSafeInsetPx = with(barDensity) { 6.dp.toPx() }
            val barBgPadPx = com.hyperboom.ui.overlay.ROW_BOX_PAD_PX
            /*
             * 翻转滞回的方向记忆。
             *
             * 用普通 boolean 数组持有：它不参与组合、写入不触发重组，
             * 正好符合「只做判断、不驱动 UI」的用途。
             */
            val barSideHolder = remember { booleanArrayOf(true) }
            val barVisible = settledSelection.isNotEmpty() && boomSelectionRect != null
            val barY: Float = if (barVisible) {
                /* 到这里 boomSelectionRect 一定非空，用局部变量吃一次判空。 */
                val selRect = boomSelectionRect!!
                /* 灰底上/下沿，本层局部坐标。 */
                val barBgTop = selRect.top - contentOrigin.y - barBgPadPx
                val barBgBottom = selRect.bottom - contentOrigin.y + barBgPadPx
                val aboveY = barBgTop - barHeightPx / 2f
                val belowY = barBgBottom - barHeightPx / 2f
                val rawAboveOk = aboveY - barSafeInsetPx >= 0f
                val slack = with(barDensity) {
                    com.hyperboom.ui.overlay.BAR_SIDE_HYSTERESIS_DP.toPx()
                }
                /*
                 * 滞回：已经在上方时，允许越界 slack 才翻到下方；
                 * 已经在下方时，必须真的回到原位才翻回上方。
                 * 临界点附近的来回跳因此被吃掉。
                 */
                /*
                 * ## 滚动期间不翻转
                 *
                 * 选区随内容滚动时，`aboveY` 一直在变；选区一旦滚过临界高度，
                 * 判定就在"上方/下方"之间来回切，工具栏于是上下乱跳 ——
                 * 这是"选中文字后上下滚动，工具栏抖动"的主要来源。
                 *
                 * 滚动中直接沿用上一次的落点，只在滚动停止后才重新判定。
                 * 用户滚动时只是在看内容，工具条不该跟着改主意。
                 */
                val aboveOk = if (boomScrolling) {
                    barSideHolder[0]
                } else if (barSideHolder[0]) {
                    aboveY - barSafeInsetPx >= -slack
                } else {
                    rawAboveOk
                }
                if (!boomScrolling) barSideHolder[0] = aboveOk
                if (aboveOk) aboveY else belowY
            } else {
                0f
            }

            if (barVisible) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        /*
                         * 浮点平移，不用 IntOffset。
                         *
                         * 滚动时 barY 每帧都在变。`toInt()` 会把它量化到整像素，
                         * 平滑滚动下每帧都产生 ±1px 的误差，
                         * 肉眼看上去就是工具条在轻微颤。
                         *
                         * graphicsLayer 在绘制阶段平移，保留小数，
                         * 且不会引起上游重新测量。
                         */
                        /*
                         * 滚动补偿放在 graphicsLayer 里做。
                         *
                         * graphicsLayer 的 block 在**绘制阶段**执行，
                         * 在里面读 boomScrollState.value 只会引起重绘，
                         * 不会触发重组、也不会触发重新测量 ——
                         * 这正是"平滑跟随但不抖"需要的行为。
                         *
                         * 方向：内容上滑（value 变大）时词块在屏幕上往上走，
                         * 所以 translationY 要减去这段增量。
                         */
                        .graphicsLayer {
                            translationY = barY - (boomScrollState.value - scrollBaseline[0])
                        },
                    contentAlignment = androidx.compose.ui.Alignment.Center,
                ) {
                    FloatingActionRow(
                        onSearch = { onSearch(boomSelectedText, SEARCH_KIND_WEB) },
                        onDict = { onSearch(boomSelectedText, SEARCH_KIND_DICT) },
                        onTranslate = {
                            if (boomSelectedText.isNotBlank()) {
                                onSearch(boomSelectedText, com.hyperboom.service.SearchEngines.KIND_TRANSLATE)
                            }
                        },
                        splitActive = splitActive,
                        onSplit = {
                            /*
                             * 工具栏的分词按钮和面板里的分词是同一个动作：
                             * 把已选中的**词**拆成单字，方便精确挑字。
                             * 选中为空时它没有可拆的东西，直接忽略。
                             */
                            val (nextTiles, nextSelected) =
                                splitSelectedTilesToChars(boomTiles, selected)
                            setBoomTiles(nextTiles)
                            setSelected(nextSelected)
                        },
                        onShare = { onShare(boomSelectedText) },
                        onCopy = {
                            flying = selected.sorted().mapNotNull { index ->
                                val tile = boomTiles.getOrNull(index) ?: return@mapNotNull null
                                val rect = gateRect(index) ?: return@mapNotNull null
                                FlyingChip(
                                    key = "chip-$index-$swallowTrigger",
                                    text = tile.text,
                                    left = rect.left,
                                    top = rect.top,
                                    width = rect.width,
                                    height = rect.height,
                                )
                            }
                            /* 工具栏复制：飞向工具栏那个键。 */
                            flyingTarget = copyCenter
                            onCopy(boomSelectedText)
                            swallowTrigger += 1
                        },
                        onCopyCenterMeasured = { copyCenter = it },

                        /*
                         * 提取菜单不在这一排内部画：这一排被上面的 offset{} 平移过，
                         * 在它内部开 Popup 会把偏移叠加到那次平移上（实测贴到屏幕最底部）。
                         * 菜单由外层按底框右沿绝对定位绘制。
                         */
                    )
                }
            }

            /*
             * 提取菜单：贴在**底框（灰底）右沿外侧**，竖直方向与底框居中对齐。
             *
             * ## 锚点用底框，不用按钮
             * 用户明确要求"展开后贴到底框右边、沿着边"。
             * 底框真实矩形 = 选区包围盒上下各外扩 ROW_BOX_PAD_PX
             * （和上面算工具条位置用的是同一份几何，所以两者不会打架）。
             *
             * 传的是**根坐标**：ExtractMenu 内部用绝对定位 Provider 换算，
             * 不继承任何父节点平移，因此不会重演"贴到屏幕最底部"。
             */
            /*
             * ## 为什么不用 Popup（这是"永远显示在屏幕中间"的根因）
             *
             * Popup 是**独立窗口**，它的坐标系是屏幕窗口坐标；
             * 而 `boomSelectionRect` 来自 boundsInRoot()，是 **Compose 根**坐标。
             * 这个面板本身跑在悬浮窗里，根坐标与窗口坐标之间还夹着
             * 系统给的窗口位置偏移。两者不是同一个空间，
             * 于是 provider 里算得再准，落点也永远偏 ——
             * 用户看到的就是"不管选哪儿，胶囊都在屏幕中间左右飘"。
             *
             * 这个 Box 已经有 contentOrigin（根坐标原点），
             * 把底框矩形减掉它就是**本层局部坐标**，
             * 直接在本层用 offset 画即可，完全不跨坐标系。
             * 上排工具条一直就是这么定位的（也是唯一一直正确的那个）。
             */
            /*
             * 可提取项数：胶囊列只显示真正识别到内容的种类。
             *
             * 这个值同时决定三件事：
             * 1. 菜单画不画（0 项 → 不画）；
             * 2. 列高（1 颗 36dp，2 颗 80dp，3 颗 124dp）；
             * 3. （已无「提取」键：判定为 0 时整列不画。）
             */
            val extractSource = boomSelectedText.ifEmpty { result.text }
            val extractKinds = remember(extractSource) {
                com.hyperboom.toolbox.Extraction.ALL.count { kind ->
                    com.hyperboom.toolbox.Extraction.count(kind, extractSource) > 0
                }
            }

            /*
             * 识别到内容就直接画，不再需要 extractOpen。
             *
             * 三个条件：
             * 1. 有选区矩形（否则无法定位）；
             * 2. 至少识别到一类内容（extractKinds > 0）；
             * 3. 用户还没把这一列用掉。
             */
            if (!extractDismissed && boomSelectionRect != null && extractKinds > 0) {
                val pad = com.hyperboom.ui.overlay.ROW_BOX_PAD_PX
                /* 底框右沿 / 下沿换算成本层局部坐标。 */
                val bgRightLocal = boomSelectionRect.right - contentOrigin.x
                val bgBottomLocal = boomSelectionRect.bottom + pad - contentOrigin.y
                val bgLeftLocal = boomSelectionRect.left - contentOrigin.x
                val bgTopLocal = boomSelectionRect.top - pad - contentOrigin.y

                val density = androidx.compose.ui.platform.LocalDensity.current
                val bubbleW = with(density) { BUBBLE_WIDTH_DP.toPx() }
                /*
                 * 竖排整列高度按**实际会画出来的颗数**算：
                 *   n 颗 = n×36 + (n-1)×8
                 *
                 * 之前固定用 3 颗的设计总高。过滤掉空项之后，
                 * 只剩 1 颗时列高仍被算成 124dp，整列会被顶到工具条上方很远处，
                 * 看起来就是“飘着”。这里必须跟真实内容一致。
                 */
                val columnH = with(density) {
                    if (extractKinds <= 0) {
                        0f
                    } else {
                        (BUBBLE_HEIGHT_DP * extractKinds +
                            BUBBLE_GAP_DP * (extractKinds - 1)).toPx()
                    }
                }
                val margin = with(density) { 4.dp.toPx() }

                val availW = contentSize.width.toFloat()
                @Suppress("UNUSED_VARIABLE") val availH = contentSize.height.toFloat()

                /*
                 * 位置全部交给 ExtractBubbleGeometry。
                 *
                 * 这里不再手写一遍：这个算法已经改过三轮（贴右沿 → 贴下沿 →
                 * 底框上方左对齐），每改一次 JVM 渲染校验里的副本就落后一次，
                 * 于是"测试全绿、真机还是歪的"。现在主界面和校验共用一份。
                 *
                 * 目标（用户红框）：底框上方、竖排、左沿对齐、以工具条上沿为基准向上生长。
                 */
                val place = ExtractBubbleGeometry.compute(
                    selLeft = boomSelectionRect.left,
                    selTop = boomSelectionRect.top,
                    selRight = boomSelectionRect.right,
                    selBottom = boomSelectionRect.bottom,
                    originX = contentOrigin.x,
                    originY = contentOrigin.y,
                    availW = availW,
                    barY = barY,
                    padPx = pad,
                    bubbleWPx = bubbleW,
                    columnHPx = columnH,
                    alignShiftPx = with(density) { EXTRACT_ALIGN_SHIFT_DP.toPx() },
                    marginPx = margin,
                    gapAboveToolbarPx = with(density) { EXTRACT_GAP_ABOVE_TOOLBAR_DP.toPx() },
                )
                val x = place.x
                val y = place.y
                val totalH = place.columnH

                com.hyperboom.core.BoomLog.i(
                    "Extract",
                    "selRect=${boomSelectionRect} origin=$contentOrigin size=$contentSize " +
                        "bgRight=$bgRightLocal bgLeft=$bgLeftLocal bgBottom=$bgBottomLocal " +
                        "bubbleW=$bubbleW totalH=$totalH availW=$availW -> x=$x y=$y",
                )
                ExtractMenuInline(
                    text = boomSelectedText.ifEmpty { result.text },
                    offsetX = x,
                    offsetY = y,
                    onClose = { extractDismissed = true },
                )
            }

            // 飞行动画层：叠在内容之上，不参与高度分配。
            // origin 让根坐标换算成本层局部坐标（克隆坐标来自 boundsInRoot）。
            CopySwallowOverlay(
                trigger = swallowTrigger,
                flyingChips = flying,
                /* 优先用本次复制的来源键；没记录时回退工具栏键。 */
                targetCenter = flyingTarget ?: copyCenter,
                origin = contentOrigin,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChipBoard(
    chips: List<Chip>,
    selected: Set<Int>,
    anchorIndex: Int,
    /** 炸开原点对应的词块（全程高亮，不随选中变化）。 */
    originIndices: Set<Int>,
    modifier: Modifier,
    /** 同步词块矩形到外部，供复制飞走动画使用。 */
    externalRects: MutableMap<Int, Rect>? = null,

    onTap: (Int) -> Unit,
    onDragSelect: (Int, Int) -> Unit,
    selectionActions: (@Composable () -> Unit)?,
    /** 滚动到底/顶时请求下/上一段（对应原版边缘拖拽翻页）。 */
    hasPrevious: Boolean = false,
    hasNext: Boolean = false,
    onPagePrevious: () -> Unit = {},
    onPageNext: () -> Unit = {},
) {
    /*
     * ## 为什么不用 mutableStateMapOf（这是"很卡"的根因）
     *
     * 每个词块都有 onGloballyPositioned，原先每测完一个就写进
     * `mutableStateMapOf`。而 StateMap 的每次 put 都是一次快照写入，
     * 会立刻让**所有读取它的地方**重组（rows / selectionRect / 高亮框…），
     * 重组又触发重新布局，布局完成再次 put —— 形成持续的重组循环。
     * 词块越多越卡，一屏几十个词块就是几十次额外重组。
     *
     * 改成：普通 MutableMap 收集 + 一个版本号。
     * 布局过程中只写普通 map（不触发重组），
     * 一轮布局结束后**统一**把版本号 +1，只重组一次。
     */
    val chipBounds = remember { mutableMapOf<Int, Rect>() }
    var boundsVersion by remember { mutableStateOf(0) }
    /*
     * 词块数量变化（拆字、换文本）时清空旧的矩形表。
     * 不清会残留"已经不存在的词块"的坐标，
     * 选中包围盒（selectionRect）就会把幽灵矩形算进去 ——
     * 用户看到的高亮框比选区大出一大截、甚至罩住空白区，就是这个原因。
     */
    androidx.compose.runtime.LaunchedEffect(chips.size) {
        // 拆字/换文本后清掉已不存在词块的残留矩形，
        // 否则选区包围盒会把这些"幽灵矩形"算进去。
        chipBounds.keys.retainAll(chips.indices.toSet())
        externalRects?.keys?.retainAll(chips.indices.toSet())
        boundsVersion += 1
    }
    var dragAnchor by remember { mutableStateOf(-1) }

    /*
     * 回调的"最新引用"。
     *
     * pointerInput(key=Unit) 的 lambda 只在首次组合时捕获外部变量。
     * 用 rememberUpdatedState 包一层后，Compose 会在**每次重组**时
     * 更新这里指向的 lambda 实例，而手势内部通过 .value 读取，
     * 因此永远拿到当次组合的 onTap / onDragSelect（含最新 selected）。
     */
    val currentOnTap by androidx.compose.runtime.rememberUpdatedState(onTap)
    val currentOnDragSelect by androidx.compose.runtime.rememberUpdatedState(onDragSelect)

    /**
     * Column 自身在**根坐标系**里的位置。
     *
     * ## 这是"点的地方和选中的地方不一样"的根因
     * `detectTapGestures` / `detectDragGestures` 给的 offset 是**相对被修饰组件**的局部坐标，
     * 而 `boundsInRoot()` 是**相对 Compose 根**的坐标。两者差了 Column 的原点
     * （padding + 顶栏高度 + 滚动位移），直接比较就会整体偏移。
     * 所以这里把 Column 原点记下来，手势坐标先加上它再参与命中测试。
     */
    var columnOrigin by remember { mutableStateOf(Offset.Zero) }

    val scrollState = rememberScrollState()

    /*
     * 滚动到底/顶时自动请求相邻段落（对应原版"边缘拖拽翻页"）。
     *
     * 原版是用户在内容边缘继续拖，松手后 `loadAdjacent`；
     * 这里用滚动边界做等价触发：滚到最底再继续滑动就会触发下翻，
     * 视觉上完全一致（用户看到的是"已经到底了，还能往下翻"）。
     *
     * 用 derivedStateOf 只在"是否到底"这个布尔值翻转时才重组，
     * 不会随着每一个滚动像素反复触发。
     */
    val atBottom by remember {
        derivedStateOf {
            val max = scrollState.maxValue
            max > 0 && scrollState.value >= max - 4
        }
    }
    val atTop by remember { derivedStateOf { scrollState.value <= 4 } }

    /*
     * 滚动到底 / 到顶时才翻页，且必须**互斥 + 冷却**。
     *
     * ## 用户报的"往下滑直接翻了好几页"
     * 旧实现两个 LaunchedEffect 各自独立监听（atBottom, hasNext, chips.size）。
     * 翻页后 chips.size 变了，effect 重启；此时如果新内容还没填满可视区，
     * `atBottom` 立刻又为 true → 立刻再翻一页 → 又填不满 → 又翻……
     * 一次滑动能连着翻掉好几段，用户以为丢内容了。
     *
     * 修法：
     * 1. 用一个 effect 同时判断两端，天然互斥；
     * 2. 翻页后进入 PAGE_COOLDOWN_MS 冷却期；
     * 3. 只有"内容高度真的超过一屏"（maxValue > 0）才允许翻页，
     *    避免短内容无限自翻；
     * 4. 停在顶/底的判定加一点余量，防止手指微动反复触发。
     */
    var paging by remember { mutableStateOf(false) }
    LaunchedEffect(atBottom, atTop, hasNext, hasPrevious, chips.size, scrollState.maxValue) {
        if (paging) return@LaunchedEffect
        val canScroll = scrollState.maxValue > 0
        if (!canScroll) return@LaunchedEffect
        when {
            atBottom && hasNext -> {
                paging = true
                onPageNext()
                kotlinx.coroutines.delay(PAGE_COOLDOWN_MS)
                paging = false
            }
            atTop && hasPrevious -> {
                paging = true
                onPagePrevious()
                kotlinx.coroutines.delay(PAGE_COOLDOWN_MS)
                paging = false
            }
        }
    }

    /**
     * ChipBoard 这个 Box 自身在**根坐标系**里的原点。
     *
     * 高亮框和浮动按钮都是画在这个 Box 内部的，
     * 它们的 offset 用的是**父级（即本 Box）坐标**，
     * 而 chipBounds 记的是 boundsInRoot()。两者必须相减，
     * 否则框会跑到面板左下角、尺寸也错 —— 用户截图里那个
     * 空荡荡的大方框就是这么来的。
     */
    var boardOrigin by remember { mutableStateOf(Offset.Zero) }

    val rows = remember(boundsVersion, chips.size) { computeRows(chips.size, chipBounds) }
    val selectedRows = remember(rows, selected) { selected.mapNotNull { rows[it] }.toSet() }
    val hasSelection = selected.isNotEmpty()

    val lift by animateFloatAsState(
        targetValue = if (hasSelection) ROW_LIFT.value else 0f,
        animationSpec = spring(dampingRatio = 0.76f, stiffness = 360f),
        label = "row-lift",
    )
    /*
     * 选区的"放大"必须走 graphicsLayer 缩放，**不能改字号/内边距**。
     *
     * 踩过的坑（用户反馈"放大的时候会把前后的文字顶到下一行/上一行"）：
     * 改 fontSize + padding 是**真实布局变更**，FlowRow 会重新换行，
     * 于是选区前后的词被挤到别的行 —— 这就是"顶到上下行"的根因。
     * 改成缩放后布局宽度不变，永远不会重排；再用 spring 让它平滑长大。
     */
    val growth by animateFloatAsState(
        targetValue = if (hasSelection) SELECTED_SCALE else 1f,
        animationSpec = spring(dampingRatio = 0.62f, stiffness = 300f),
        label = "chip-growth",
    )
    val frameAlpha by animateFloatAsState(
        targetValue = if (hasSelection) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.9f, stiffness = 500f),
        label = "frame",
    )

    fun hitAt(position: Offset): Int? {
        var best: Int? = null
        var bestArea = Float.MAX_VALUE
        chipBounds.forEach { (index, rect) ->
            if (rect.contains(position)) {
                val area = rect.width * rect.height
                if (area < bestArea) {
                    bestArea = area
                    best = index
                }
            }
        }
        if (best != null) return best
        /*
         * 兜底"最近的词块"必须**限制距离**。
         *
         * 旧实现无条件返回全表最近的词块，于是手指落在行间空隙、
         * 或者面板底部的大片留白时，会选中隔壁很远的一个词 ——
         * 用户点空白处却看到某个词被选中，非常困惑。
         *
         * 这里要求距离不超过 1.5 个行高，否则认定为"没点中"。
         */
        var nearest: Int? = null
        var nearestDistance = Float.MAX_VALUE
        val maxDistance = runCatching {
            chipBounds.values.firstOrNull()?.height ?: 0f
        }.getOrDefault(0f) * 1.5f
        chips.indices.forEach { index ->
            val rect = chipBounds[index] ?: return@forEach
            val nx = position.x.coerceIn(rect.left, rect.right)
            val ny = position.y.coerceIn(rect.top, rect.bottom)
            val dx = position.x - nx
            val dy = position.y - ny
            val d = dx * dx + dy * dy
            if (d < nearestDistance) {
                nearestDistance = d
                nearest = index
            }
        }
        return if (maxDistance > 0f && nearestDistance <= maxDistance * maxDistance) nearest else null
    }

    /**
     * 选区的**整行**包围盒，用来画高亮背景。
     *
     * ## 为什么是整行而不是只框选中词
     * 原版 `BoomActionHandler.getSelectRectHeight()` 用的是
     * `mBoomPage.getRowsHeight(mSelectedTopRow, mSelectedBottomRow)`，
     * 背景 `boom_multi_selected_bg` 的宽度又是 `match_parent` ——
     * 也就是说**只要某一行里有任意一个词被选中，整行都被框住**。
     *
     * 我之前的实现是取选中词块本身的 min/max，于是只框住连续那几个词，
     * 和原版观感差别很大（用户："单选一个词也要整行框住"）。
     *
     * 现在改为：先算出被选中的**行号范围**，再把该范围内所有词块
     * （不只是被选中的那些）合并成一个包围盒，并且左右铺满内容区。
     */
    val selectionRect: Rect? = remember(boundsVersion, selected, rows) {
        val selectedRowsRange = selected
            .mapNotNull { rows[it] }
            .let { if (it.isEmpty()) null else it.min()..it.max() }
        if (selectedRowsRange == null) return@remember null

        // 该行范围内的全部词块（含未选中的），这样边框才跨整行。
        val rects = chipBounds.entries
            .filter { (index, _) -> rows[index]?.let { it in selectedRowsRange } == true }
            .map { it.value }
        if (rects.isEmpty()) return@remember null

        Rect(
            left = rects.minOf { it.left },
            top = rects.minOf { it.top },
            right = rects.maxOf { it.right },
            bottom = rects.maxOf { it.bottom },
        )
    }

    /*
     * 高亮框的**位置与高度**做成动画（对齐原版 makeHeightAnimation）。
     *
     * ## 原版行为
     * `BoomAnimator.makeHeightAnimation` 同时跑两个动画：
     *   heightAnimator = 当前高度 -> 目标高度, 200ms
     *   transAnimator  = 当前 Y   -> 目标 Y,   200ms
     * 插值器 DecelerateInterpolator(1.5f)。
     *
     * 效果就是用户截图里那样：选中两行 → 只剩一行时，
     * 框不是"跳"过去，而是**平滑收缩并上移**。
     *
     * ## 这里怎么等价实现
     * 用两个 animateFloatAsState 分别驱动 top 和 height（px），
     * 曲线用 FastOutSlowInEasing 近似 Decelerate 的观感。
     * 未选中时目标为 0 高度，配合 frameAlpha 淡出。
     */
    /*
     * 取消选中时，selectionRect 立刻变 null → targetTop/Height 归 0。
     * 但 animateFloatAsState 会从"上一次的位置/高度"平滑收拢到 0，
     * 而 frameAlpha 也会同步淡出 —— 两者叠加就是一次从旧位置
     * 缩成一条线的残影。用户"再点一下取消选择"时会看到这个闪影。
     *
     * 保持 **上一次的矩形** 作为动画起点，让收缩看起来是"从原处收走"
     * 而不是"从屏幕左上角收走"，观感才对。
     */
    var lastRect by remember { androidx.compose.runtime.mutableStateOf<Rect?>(null) }
    if (selectionRect != null) lastRect = selectionRect
    val targetTop = (selectionRect ?: lastRect)?.top ?: 0f
    val targetHeight = (selectionRect ?: lastRect)?.height ?: 0f

    val animatedTop by animateFloatAsState(
        targetValue = targetTop,
        animationSpec = tween(
            durationMillis = ROW_ANIM_MS,
            easing = androidx.compose.animation.core.FastOutSlowInEasing,
        ),
        label = "row-top",
    )
    val animatedHeight by animateFloatAsState(
        targetValue = targetHeight,
        animationSpec = tween(
            durationMillis = ROW_ANIM_MS,
            easing = androidx.compose.animation.core.FastOutSlowInEasing,
        ),
        label = "row-height",
    )

    /* 本 Box 的实际高度（px）：浮动按钮判"下方放不放得下"需要它。 */
    var boxHeightPx by remember { mutableStateOf(0f) }

    Box(
        modifier = modifier.onGloballyPositioned {
            boardOrigin = it.positionInRoot()
            val h = it.size.height.toFloat()
            if (h > 0f && h != boxHeightPx) boxHeightPx = h
        },
    ) {
        /*
         * 整行高亮背景必须画在**词块之前**（更底层）。
         *
         * 之前它排在词块之后，等于盖在文字上 ——
         * 用户看到"选中文字会看不见消失"。9-patch 选中态本身是蓝色，
         * 再叠一层不透明背景，白字就被彻底遮住。
         * 原版是 LinearLayout 背景（在内容之下），这里保持一致。
         */
        /*
         * 条件里不能要求 selectionRect != null。
         *
         * 取消选中时 selectionRect 立刻变 null，若条件同时要求它非空，
         * 整个高亮框会在**同一帧**直接消失 —— 上面做的收拢动画白费。
         * 改成只看动画值：alpha 还没淡完、高度还没收到 1px 以下，
         * 就继续画那一帧。
         */
        val frameSource = selectionRect ?: lastRect
        if (frameSource != null && frameAlpha > 0.01f && animatedHeight > 1f) {
            val density = androidx.compose.ui.platform.LocalDensity.current
            // 关键：root → 本 Box 局部坐标，否则会整体偏移（截图里框跑到左下角）。
            @Suppress("UNUSED_VARIABLE")
            val localLeft = frameSource.left - boardOrigin.x
            val localTop = frameSource.top - boardOrigin.y
            // 用**动画值**而不是 selectionRect 的瞬时值，
            // 这样"两行 -> 一行"时框会平滑收缩上移，而不是瞬间跳。
            val rowTopPx = (animatedTop - boardOrigin.y) - FRAME_PAD_PX
            val rowHeightDp = with(density) {
                (animatedHeight + FRAME_PAD_PX * 2).toDp()
            }
            /*
             * 整行高亮背景（对应原版 match_parent 的 boom_multi_selected_bg）。
             *
             * 用 `layout` 而不是 `offset`：
             * - offset 只是绘制位移，元素的**布局尺寸/位置**不变，
             *   因此 fillMaxWidth 之后仍会被 offset 带着整体右移；
             * - layout 直接改放置坐标，宽度仍是父容器满宽，
             *   水平方向就不会跟着 selectionRect.left 跑。
             *
             * 这样"选中任意一个词"都会铺满整行，和原版观感一致。
             */
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(rowHeightDp)
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints)
                        layout(placeable.width, placeable.height) {
                            // 只控制纵向位置，横向从 0 开始铺满
                            placeable.place(0, rowTopPx.toInt())
                        }
                    }
                    .graphicsLayer { alpha = frameAlpha }
                    .clip(RoundedCornerShape(ROW_CORNER_DP))
                    .background(PanelColors.rowHighlight),
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                /*
                 * ## 手势必须分三态：点击 / 横向拖选 / 纵向滚动
                 *
                 * 这一处历史上踩过两个**独立**的坑，都导致"已选中的词
                 * 再点一下无法单独取消"，必须一起讲清：
                 *
                 * ### 坑一：两个手势检测器互相覆盖
                 * 原本挂了两个 pointerInput：
                 *   1. detectTapGestures  → 松手时切换选中
                 *   2. detectDragGestures → 手指一动就 onDragStart，
                 *      立刻 onDragSelect(anchor, anchor) 把选区重置成单块
                 * 手指哪怕只抖 1px，拖动检测器也会先跑 onDragStart，
                 * "取消选中"当场变成"只剩这一个被选中"。
                 *
                 * ### 坑二：无条件消费事件（更隐蔽）
                 * 合并成一个检测器后，代码里仍有一句**每个 MOVE 都执行**
                 * 的 `change.consume()`。事件被就地吃掉，内层
                 * `.verticalScroll(scrollState)` 永远收不到滚动；
                 * 而且手势一旦被判成"拖动"，那次干净的点击就永远不来了。
                 *
                 *
                 * 这里之前有一个很致命的错误：**每个 MOVE 都无条件
                 * `change.consume()`**。事件被就地吃掉，内层的
                 * `.verticalScroll(scrollState)` 永远收不到滚动，
                 * 于是词块区滚不动；更糟的是手势一旦被判定成"拖动"，
                 * 用户想要的那次"干净点击"永远不会发生 ——
                 * 这正是"已选中的词再点一下无法单独取消"的实际原因。
                 *
                 * 现在的判定顺序（先犹豫区、后方向判断），
                 * 阈值直接取 Compose 的 `viewConfiguration.touchSlop`
                 * （与系统触摸 slop 一致，不再自造 6dp 魔数）：
                 *   1. 位移 < touchSlop          → 什么都不做，继续等（犹豫区）
                 *   2. 位移超阈值且**纵向为主**  → 判定为滚动：
                 *      立刻退出，**一个事件都不消费**，交还给 verticalScroll
                 *   3. 位移超阈值且**横向为主**  → 判定为拖选：
                 *      从按下点锚定，此后消费事件（防止滚动抢走）
                 *   4. 松手时仍未进入 2/3        → 判定为点击：切换该词选中态
                 *
                 * 关键点：只有第 3 种情况才 consume。滚动路径必须完全放行，
                 * 否则父层收不到事件。
                 */
                /*
                 * ## key 不能是 chips.size，回调必须走 rememberUpdatedState
                 *
                 * 这是"点已选中的词却变成只选这一个"的真正根因。
                 *
                 * `pointerInput` 的 lambda 只在该 key 变化时**重建**。
                 * 旧实现用 `chips.size` 当 key，而 `onTap` / `onDragSelect`
                 * 是 ChipBoard 每次重组时**新建的闭包**，它们捕获了当时的
                 * `selected` 快照。
                 *
                 * 于是时序是：
                 *   1. 面板刚打开，selected = {}（空集）；
                 *   2. 手势检测器以 chips.size 为 key 建立，闭包捕获 selected={}；
                 *   3. 用户点第一个词 → 通过 onTap 走的是**旧闭包**里的 selected={}
                 *      → 计算出 {} + {0} = {0} ✅ 恰好正确，掩盖了问题；
                 *   4. 用户再点第二个词 → 仍然用 selected={} 的旧闭包
                 *      → 算出 {} + {1} = {1} ❌ **只剩第二个**；
                 *   5. 用户点已选中的词想取消 → 旧闭包里根本没有它
                 *      → 算出 {} + {n} = {n} ❌ **变成单选这个**。
                 *
                 * 点击不会改变 chips.size，检测器永远不重建，
                 * 于是一直持有最初那份空集 —— 与用户看到的现象完全吻合。
                 *
                 * ## 修法
                 * 用 `rememberUpdatedState` 把回调包一层，让手势内部
                 * **每次调用都读到最新的 lambda**；key 换成 Unit，
                 * 检测器只建一次，不再依赖任何会变的状态。
                 */
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val slop = viewConfiguration.touchSlop
                        val anchorIndex = hitAt(down.position + columnOrigin)
                        var mode = DragMode.UNDECIDED
                        var currentIndex = anchorIndex
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break

                            if (mode == DragMode.UNDECIDED) {
                                val delta = change.position - down.position
                                val dist = delta.getDistance()
                                if (dist > slop) {
                                    mode = if (abs(delta.y) > abs(delta.x)) {
                                        DragMode.VERTICAL_SCROLL
                                    } else {
                                        DragMode.HORIZONTAL_SELECT
                                    }
                                    if (mode == DragMode.HORIZONTAL_SELECT) {
                                        dragAnchor = anchorIndex ?: -1
                                        if (dragAnchor >= 0) {
                                            currentOnDragSelect(dragAnchor, dragAnchor)
                                        }
                                    } else {
                                        // 判定为滚动：立即退出，不消费任何事件。
                                        dragAnchor = -1
                                        break
                                    }
                                }
                            }

                            if (mode == DragMode.HORIZONTAL_SELECT) {
                                val hit = hitAt(change.position + columnOrigin)
                                if (hit != null && hit != currentIndex) {
                                    currentIndex = hit
                                    if (dragAnchor >= 0) currentOnDragSelect(dragAnchor, hit)
                                }
                                // 只有拖选才消费，避免滚动被父层抢走。
                                change.consume()
                            }
                        }
                        if (mode == DragMode.UNDECIDED) {
                            // 一路没有超过阈值 → 纯点击，切换选中态。
                            // 读 currentOnTap，保证拿到最新的 selected 快照。
                            anchorIndex?.let(currentOnTap)
                        }
                        dragAnchor = -1
                    }
                }
                .verticalScroll(scrollState)
                .padding(horizontal = 14.dp, vertical = 8.dp)
                .onGloballyPositioned { columnOrigin = it.positionInRoot() },
            /*
             * 内容不足一屏时必须**顶部对齐**。
             *
             * ## 用户看到的"面板大面积空白、文字挤在底部"
             * Column 上的 `fillMaxSize()` 与外层 `verticalScroll` 组合后，
             * 滚动容器的测量约束是 minHeight = 视口高度。
             * Column 于是被撑到整屏高，而它内部只有几行词块 ——
             * 多出来的空间全部落在**上方**，表现为标题栏下面一大片空白、
             * 文字被推到底部。
             *
             * 把 fillMaxSize 换成 fillMaxWidth：高度交给内容自己决定，
             * 内容少就短、内容多就撑满并可滚动。
             */
            verticalArrangement = Arrangement.Top,
        ) {
            /*
             * 按**原文行**分组排版。
             *
             * ## 用户反馈的问题
             * 之前所有词块塞进一个 FlowRow，纯按可用宽度折行，
             * 原文的换行结构被彻底打平 —— 同一行的词被拆到两行，
             * 不同段落的词又被拼到同一行，看起来"散得很乱"。
             * 参考图（图一）里每一行原文自成一组、组间留明显空隙。
             *
             * 现在：chips 按 sourceLine 分组，每组一个 FlowRow
             * （行内仍可自然折行，避免超长行溢出），
             * 组与组之间用 SOURCE_LINE_GAP 的空隙隔开。
             */
            val lineGroups = remember(chips) {
                chips.indices.groupBy { chips[it].sourceLine }
                    .toSortedMap()
                    .map { (_, indices) -> indices }
            }

            /*
             * 没有词块时给一句提示，而不是一片空白。
             *
             * 取词成功但分词结果为空（纯空白、纯控制字符、全角空格）
             * 完全可能发生。旧实现直接不画任何东西，
             * 用户看到"炸开了但里面什么都没有"，不知道是失败还是空。
             */
            if (chips.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = androidx.compose.ui.Alignment.Center,
                ) {
                    BasicText(
                        text = "这段文字里没有可切分的词",
                        style = TextStyle(
                            color = PanelColors.secondaryText,
                            fontSize = 13.sp,
                        ),
                    )
                }
            }

            lineGroups.forEachIndexed { groupIndex, indices ->
                if (groupIndex > 0) {
                    // 原文行之间的空隙：这是"排列开了"的关键视觉差异。
                    Spacer(Modifier.height(SOURCE_LINE_GAP))
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(ChipGap),
                    verticalArrangement = Arrangement.spacedBy(ChipGap),
                ) {
                    indices.forEach { index ->
                        val chip = chips[index]
                        val row = rows[index]
                        val inSelectedRow = row != null && row in selectedRows
                        val minRow = selectedRows.minOrNull()
                        val maxRow = selectedRows.maxOrNull()
                        val shift = when {
                            !hasSelection || row == null -> 0f
                            inSelectedRow -> -lift * 0.3f
                            minRow != null && row < minRow -> -lift
                            maxRow != null && row > maxRow -> lift
                            else -> 0f
                        }
                        val isSelected = index in selected
                        WordChip(
                            text = chip.text,
                            emphasized = index == anchorIndex,
                            isOrigin = index in originIndices,
                            selected = isSelected,
                            growth = if (inSelectedRow || isSelected) growth else 1f,
                            // 行号由布局位置决定，不能被选中时的位移带偏：
                            // 先按 shift 反向补偿，再记录，这样 rows 始终稳定。
                            modifier = Modifier.graphicsLayer { translationY = shift },
                            layoutShift = shift,
                            onBounds = { rect ->
                                val prev = chipBounds[index]
                                // 位置没变就不写，避免无意义的重组。
                                if (prev == null || prev != rect) {
                                    chipBounds[index] = rect
                                    externalRects?.put(index, rect)
                                    /*
                                     * 只要**任一**词块位置变了就要通知。
                                     *
                                     * 之前只在"数量变化"时通知，导致：
                                     * 选区变化 → 词块被 translationY 推开 → 位置全变了
                                     * 但数量没变 → boundsVersion 不动 →
                                     * rows / selectionRect 还是旧值 →
                                     * 高亮框错位甚至整块消失（用户看到的"文字消失"）。
                                     */
                                    boundsVersion += 1
                                }
                            },
                        )
                    }
                }
            }
        }

        /*
         * 浮动按钮：默认排在**高亮框上方**；上方空间不够时自动改到**下方**。
         *
         * ## 修的两个问题
         * 1. **按钮和文字重叠**：旧代码用 `coerceAtLeast(0f)` 把 barY 钳到顶部，
         *    选中靠上的文字时 barY 被压成 0，按钮直接压在词块上。
         * 2. **只选边缘文字时不显示按钮**：选中第一行时上方根本没有空间，
         *    钳位后按钮和工具栏重叠、被裁掉，看起来像"没出现"。
         *
         * 现在的策略：上方空间够 → 放上方；不够 → 放下方；都判断一下再决定，
         * 并保证结果始终落在可视区域内。
         */
        if (selectionActions != null && selectionRect != null) {
            val localTop = selectionRect.top - boardOrigin.y
            val localBottom = selectionRect.bottom - boardOrigin.y
            val localLeft = selectionRect.left - boardOrigin.x

            /*
             * ## 单位必须统一到 px（这是"按钮压字"的真正根因）
             * `selectionRect` 来自 boundsInRoot()，是**像素**；
             * 而 TOOLBAR_HEIGHT 是 `Dp`，`.value` 拿到的只是 dp 数值。
             * 直接把 46 当像素减，在 520dpi 屏上少了 2.75 倍
             * （真实按钮高约 132px，却只减了 46px），
             * 于是按钮整体下移 ~86px，正好压在词块上。
             *
             * 这里统一用 density 换算成 px，再参与偏移计算。
             */
            val density = androidx.compose.ui.platform.LocalDensity.current
            val barHeightPx = with(density) { TOOLBAR_HEIGHT.toPx() }
            val gapPx = with(density) { BAR_GAP.toPx() }
            val framePadPx = FRAME_PAD_PX

            /*
             * 留出额外安全边距：内容区顶部紧贴工具栏下方，
             * 按钮画到 above=0 时正好压在分割线上。
             * 再多留 6dp，视觉上才"悬"在选区上方而不是贴着边界。
             */
            val topSafeInsetPx = with(density) { 6.dp.toPx() }
            val above = localTop - barHeightPx - gapPx - framePadPx - topSafeInsetPx
            val below = localBottom + framePadPx + gapPx

            /*
             * 上方放得下就放上方；放不下改到下方；
             * 下方也放不下（选中最后一行时很常见）→ 钳进可视区内。
             *
             * 旧实现 `if (above >= 0f) above else below` 只判断上方，
             * 选中最后一行时 below 会超出内容区高度，按钮被 Box 裁掉一半，
             * 用户看到"按钮只剩半个月牙"，点不准。
             */
            /*
             * 内容区高度：boxHeight 来自本 Box 的 onGloballyPositioned。
             * 直接写 size.height 在这里是拿不到的（当前作用域是 Box 的
             * 内容 lambda，size 不在作用域内）。
             */
            val barY = when {
                above >= 0f -> above
                below + barHeightPx <= boxHeightPx -> below
                /*
                 * 上下都放不下：贴着选区**内部**的上沿画。
                 * 宁可和文字有轻微重叠，也不能被裁掉 ——
                 * 按钮不可点比略挡字严重得多。
                 */
                else -> (localTop - barHeightPx * 0.5f).coerceAtLeast(0f)
            }
            /*
             * 按钮横向**居中于整行**，不再跟着 selectionRect.left 贴左。
             *
             * 截图里按钮压在文字上，是因为它锚定在选区左边、宽度又超出，
             * 于是横向盖住了同一行的词。居中后与整行高亮背景对齐，
             * 纵向再避开选区，就不会再压字。
             */
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .offset { IntOffset(0, barY.toInt()) },
                contentAlignment = androidx.compose.ui.Alignment.Center,
            ) {
                selectionActions()
            }
        }
    }
}

/**
 * 按 y 坐标把词块聚成行。
 *
 * 判据：某词块 top 与本行首块 top 差超过「行高的一半」就换行。
 */
private fun computeRows(count: Int, bounds: Map<Int, Rect>): Map<Int, Int> {
    if (count == 0 || bounds.isEmpty()) return emptyMap()
    val ordered = (0 until count)
        .mapNotNull { index -> bounds[index]?.let { index to it } }
        .sortedBy { it.second.top }
    if (ordered.isEmpty()) return emptyMap()
    val out = mutableMapOf<Int, Int>()
    var row = 0
    var rowTop = ordered.first().second.top
    var rowHeight = ordered.first().second.height
    ordered.forEach { (index, rect) ->
        /*
         * 换行判据要同时考虑**组间空隙**。
         *
         * 现在排版按原文行分组、组间留 SOURCE_LINE_GAP，
         * 这个空隙可能大于半行高，于是同一原文行不会被误判成两行；
         * 但如果字号很小（行高 32px、空隙 36px），
         * 单看 "> 半行高" 仍然成立，会多切一行。
         * 这里用「≥ 一个完整行高」更稳：真正的换行必然跨过整个行高。
         */
        if (rect.top - rowTop >= rowHeight * 0.95f) {
            row++
            rowTop = rect.top
            rowHeight = rect.height
        }
        out[index] = row
    }
    return out
}

/**
 * 单个词块。**背景用原版 9-patch**，不是自绘圆角。
 *
 * ## 和原版对齐的关键值（来自 boom_chip_layout.xml / dimens.xml）
 * - 背景：`boom_chips_bg`（选中换 pressed 9-patch）——
 *   原版**没有**蓝底，靠 9-patch 自身的高亮态表现"选中"；
 * - 文字色：未选中 `#FF4D4F53`、选中 `#FFFFFFFF`（原版 color selector 原值）；
 * - 字号 15sp、单行、最大宽 260dp；
 * - 行上下各 5dp padding（chip_row_padding_top）。
 *
 * 之前用纯色圆角 + 蓝底，和原版差得很远（用户："太贴合，太紧，很违和"）。
 */
@Composable
private fun WordChip(
    text: String,
    emphasized: Boolean,
    /** 是否是"炸开原点"词块：全程描一圈，表示文字从这里来。 */
    isOrigin: Boolean,
    selected: Boolean,
    growth: Float,
    /** 当前行的挤压位移（px），用于还原逻辑位置。 */
    layoutShift: Float = 0f,
    modifier: Modifier,
    onBounds: (Rect) -> Unit,
) {
    // 选中态直接取 pressed 版 9-patch（原版 selector 的行为），
    // 不走 selector 资源，因为 Compose 侧只拿得到具体 drawable。
    val background = if (isPunctuation(text)) {
        if (selected) R.drawable.boom_chips_punctuate_pressed else R.drawable.boom_chips_punctuate_normal
    } else {
        if (selected) R.drawable.boom_chips_bg_pressed else R.drawable.boom_chips_bg_normal
    }
    /*
     * 选中/未选中只切换 9-patch 与文字色，**不再给周围文字降透明度**。
     *
     * 用户明确要求删掉"选中后周围文字变淡"这个效果：
     * 一是变淡后未选中的字几乎看不清，想追加选择时很难瞄；
     * 二是整块 graphicsLayer.alpha 变化会让文字在高 DPI 屏上发虚。
     */
    /*
     * 文字色必须由**底图**决定，不能跟随面板明暗。
     *
     * ## 这里踩过一次真实的坑（深色模式白字压白底）
     * 词块背景用的是原版 9-patch：
     *   boom_chips_bg_normal.9.png   中心像素 RGBA(255,255,255,216) —— 白底
     *   boom_chips_bg_pressed.9.png  中心像素 RGBA(60,147,253,255)   —— 蓝底
     * 这两张图**不跟随系统主题**，永远是白/蓝。
     *
     * 之前把未选中文字取成 PanelColors.primaryText，
     * 深色模式下它是 #F5F5F5 —— 白字落在白底上，
     * 对比度约 1.05:1，词块几乎读不出来。
     *
     * 结论：白底 → 深灰字；蓝底 → 白字。两种主题下都这样，
     * 因为底图本身就不变。
     */
    val textColor = if (selected) PanelColors.selectedText else CHIP_TEXT_NORMAL
    // 先解析好 9-patch（@Composable 上下文），drawBehind 里只做绘制。
    // 选中态按当前方案着色；未选中保持原始白底卡片。
    val chipBg = ninePatch(
        resId = background,
        tint = if (selected) PanelColors.selectedBg else null,
    )

    Box(
        modifier = modifier
            .graphicsLayer {
                // 放大只走缩放，不改字号/内边距 —— 布局不变才不会重排换行。
                scaleX = growth
                scaleY = growth
            }
            /*
             * 9-patch 背景用 drawBehind + 原生 NinePatchDrawable 绘制。
             *
             * ## 崩溃根因（用户上报）
             * `IllegalArgumentException: Only VectorDrawables and rasterized asset types
             *  are supported ex. PNG, JPG, WEBP`
             * Compose 的 `painterResource` **不支持 .9.png**（九宫格），
             * 直接抛异常 → 面板一展开就闪退。
             *
             * 修法：用 ContextCompat.getDrawable 拿到真正的 NinePatchDrawable，
             * 在 drawBehind 里按控件尺寸 setBounds 后 draw(canvas)，
             * 这样九宫格拉伸语义完全由系统 Drawable 负责，和原版一致。
             */
            .drawBehind {
                // ninePatch 的解析放在 @Composable 里（见下方 chipBg），
                // 这里只负责按当前尺寸绘制。DrawScope 不是 Canvas，
                // 需要取 drawContext.canvas.nativeCanvas 交给 Drawable。
                chipBg?.let {
                    it.setBounds(0, 0, size.width.toInt(), size.height.toInt())
                    // DrawScope.canvas 是 Compose 的 Canvas 包装，
                    // 取它的 nativeCanvas（android.graphics.Canvas）交给 Drawable。
                    it.draw(drawContext.canvas.nativeCanvas)
                }
                /*
                 * 炸开原点高亮：描一圈，画在底图之上、文字之下。
                 *
                 * ## 为什么用描边而不是填充
                 * 词块底图是固定的白/蓝 9-patch。如果填充半透明色覆盖上去，
                 * 会污染文字本身的可读性（刚修完的深色模式对比度会再次被拉低）。
                 * 描边只占边缘几个 px，既醒目又不影响字的清晰度。
                 *
                 * ## 为什么画在 drawBehind 里
                 * drawBehind 的绘制内容位于该节点**背景之后、内容之前**，
                 * 正好是"盖住底图、又不盖住 BasicText"的层级。
                 * 放进 Box 子节点里反而会插在文字上方挡住字。
                 */
                if (isOrigin) {
                    val stroke = ORIGIN_STROKE_PX
                    // 内缩半个线宽，让描边完整落在控件内，不被裁掉外侧一半。
                    drawRoundRect(
                        color = ORIGIN_STROKE_COLOR,
                        topLeft = androidx.compose.ui.geometry.Offset(stroke / 2f, stroke / 2f),
                        size = Size(
                            (size.width - stroke).coerceAtLeast(1f),
                            (size.height - stroke).coerceAtLeast(1f),
                        ),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(
                            ORIGIN_CORNER_PX,
                            ORIGIN_CORNER_PX,
                        ),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke),
                    )
                }
            }
            .padding(horizontal = 8.dp, vertical = 5.dp)
            .onGloballyPositioned { coords ->
                val b = coords.boundsInRoot()
                /*
                 * 上报**不含挤压位移**的逻辑矩形。
                 *
                 * boundsInRoot 会把 translationY 算进去，而选中某行时
                 * 上下的行会被推开、选中行会上抬 —— 若直接用这个值，
                 * 每次选择都会让"行号聚类"漂移，进而
                 * 选区包围盒（高亮框）跟着跳。减去 shift 即可稳定。
                 */
                onBounds(
                    Rect(b.left, b.top - layoutShift, b.right, b.bottom - layoutShift),
                )
            },
    ) {
        BasicText(
            text = text,
            style = TextStyle(
                color = textColor,
                fontSize = 15.sp,
                fontWeight = if (emphasized) FontWeight.Medium else FontWeight.Normal,

            ),
            /*
             * 超长词块（URL、无空格长串）必须给省略号。
             *
             * 旧实现只有 maxLines=1 + widthIn(max=260dp)，没有 overflow。
             * 超出的部分被直接裁掉且无任何提示，
             * 用户以为这个词本来就只有这么几个字。
             */
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 260.dp),
        )
    }
}

/**
 * 把 .9.png 资源解析成真正的 NinePatchDrawable。
 *
 * Compose 的 ImageVector/Painter 体系不认识九宫格，
 * 只有 Android 原生 Drawable 才能正确处理拉伸区域，
 * 所以这里从 context 拿 Drawable 后交给 Canvas 绘制。
 *
 * `hasMarkers` 用 mutable 副本，避免 setBounds 污染全局缓存（否则多个词块共享
 * 同一实例会互相改尺寸）。
 */
@Composable
private fun ninePatch(
    resId: Int,
    /** 非空时给 9-patch 着色：保留形状与阴影，只换主体颜色。 */
    tint: androidx.compose.ui.graphics.Color? = null,
): android.graphics.drawable.Drawable? {
    val context = androidx.compose.ui.platform.LocalContext.current
    return remember(resId, tint) {
        runCatching {
            val drawable = androidx.core.content.ContextCompat.getDrawable(context, resId)?.mutate()
                ?: return@runCatching null
            if (tint == null) return@runCatching drawable
            tintedNinePatch(context.resources, drawable, resId, tint) ?: drawable
        }.getOrNull()
    }
}

/** 判断是否为标点（原版对标点用单独的窄 9-patch）。 */
private fun isPunctuation(text: String): Boolean {
    if (text.isEmpty()) return false
    return text.all { !it.isLetterOrDigit() && !it.isWhitespace() }
}

/** 按 Unicode 码点遍历，回调 (起始偏移, 该码点的字符串)。 */
private inline fun forEachCodePoint(text: String, action: (Int, String) -> Unit) {
    var offset = 0
    while (offset < text.length) {
        val cp = text.codePointAt(offset)
        val len = Character.charCount(cp)
        action(offset, text.substring(offset, offset + len))
        offset += len
    }
}

/**
 * 把选中范围按原文下标拼回文字。
 *
 * ## 必须按"连续段"拼接，不能取首尾区间
 * 若用户分别点了第 1 个和第 6 个词（中间 4 个没选），
 * 取首尾区间会把没选中的字也复制出去，和"已选 N 个"完全不符。
 * 这里按连续段分组，段间用空格连接，和原版 getSelectedText() 一致。
 */
internal fun sliceSelection(text: String, chips: List<Chip>, selected: Set<Int>): String {
    if (selected.isEmpty()) return ""
    val ordered = selected.filter { it in chips.indices }.sorted()
    if (ordered.isEmpty()) return ""

    val pieces = mutableListOf<String>()
    var runStart = ordered.first()
    var prev = ordered.first()
    ordered.drop(1).forEach { index ->
        if (index == prev + 1) {
            prev = index
        } else {
            pieces += spanOf(text, chips, runStart, prev)
            runStart = index
            prev = index
        }
    }
    pieces += spanOf(text, chips, runStart, prev)
    return pieces.filter { it.isNotBlank() }.joinToString(" ")
}

/** 取 [from]..[to] 这一段连续词块在原文里的子串。 */
private fun spanOf(text: String, chips: List<Chip>, from: Int, to: Int): String {
    val start = chips.getOrNull(from)?.start ?: return ""
    val end = chips.getOrNull(to)?.end ?: return ""
    val s = start.coerceIn(0, text.length)
    val e = end.coerceIn(s, text.length)
    return text.substring(s, e).trim()
}


/** 选中词块整体拆成单字（原版"分词"按钮的效果）。 */
internal fun splitToUnits(chips: List<Chip>, selected: Set<Int>): Pair<List<Chip>, Set<Int>> {
    val out = mutableListOf<Chip>()
    val nextSelected = mutableSetOf<Int>()
    chips.forEachIndexed { index, chip ->
        if (index in selected && chip.text.length > 1) {
            // 按码点拆，避免把 emoji 的代理对劈成两个乱码块。
            forEachCodePoint(chip.text) { offset, piece ->
                out += Chip(piece, chip.start + offset, chip.start + offset + piece.length)
                nextSelected += out.lastIndex
            }
        } else {
            out += chip
            if (index in selected) nextSelected += out.lastIndex
        }
    }
    return out to nextSelected
}

/** 只拆某一个词块（"再点一下已选中的词"）。 */
internal fun splitOne(
    chips: List<Chip>,
    selected: Set<Int>,
    index: Int,
): Pair<List<Chip>, Set<Int>> {
    val chip = chips.getOrNull(index) ?: return chips to selected
    if (chip.text.length <= 1) return chips to selected
    val out = mutableListOf<Chip>()
    val nextSelected = mutableSetOf<Int>()
    chips.forEachIndexed { i, c ->
        if (i == index) {
            forEachCodePoint(c.text) { offset, piece ->
                out += Chip(piece, c.start + offset, c.start + offset + piece.length)
                nextSelected += out.lastIndex
            }
        } else {
            out += c
            if (i in selected) nextSelected += out.lastIndex
        }
    }
    return out to nextSelected
}

private val ChipGap = 5.dp

/** 原文行之间的空隙，让分行结构看得出来（对应参考图的行间距）。 */
private val SOURCE_LINE_GAP = 14.dp


/**
 * 词块文字色。取值必须与 **9-patch 底图**配对，不跟随面板主题
 * （底图不跟随主题，文字也就不该跟随）。
 *
 * ## 实测算出来的对比度
 * 底图是从 APK 里直接读出的原始像素：
 * - 未选中 `boom_chips_bg_normal.9.png` 中心 = RGBA(255,255,255,216)
 *   在深色面板（纯黑）上合成为 (216,216,216)；
 * - 选中 `boom_chips_bg_pressed.9.png` 中心 = RGBA(96,147,253,255)。
 *
 * | 组合 | 对比度 | WCAG AA(4.5) |
 * |---|---|---|
 * | 深灰 #4D4F53 on 白底 | 5.76 | 通过 |
 * | **白 #FFFFFF on 蓝底** | **2.96** | **不达标** |
 * | 深色 #10243F on 蓝底 | 4.72 | 通过 |
 *
 * 原版用白字压蓝底，那是给**浅色主题 + 高亮度屏**调的效果；
 * 深色模式下周围全暗，白字会"发光发散"、笔画边界糊在蓝里，
 * 这正是用户截图里选中词看不清的原因。所以选中态改用深色字。
 */
private val CHIP_TEXT_NORMAL = androidx.compose.ui.graphics.Color(0xFF4D4F53)

/**
 * 炸开原点高亮的描边宽度（px）与圆角。
 *
 * 2dp 在 520dpi 屏上约 5~6px，既能看清又不喧宾夺主。
 * 圆角与词块 9-patch 自身的圆角量级一致，描边才贴合。
 */
private const val ORIGIN_STROKE_PX = 5f
private const val ORIGIN_CORNER_PX = 14f

/**
 * 原点高亮色：品红偏亮，和"选中蓝"刻意区分开。
 *
 * 选中态底色本身就是蓝色，如果原点也用蓝色，两者会混在一起，
 * 用户分不清"这是我点的来源"还是"这是我现在选中的"。
 * 用洋红系 (255,64,129) 在白底和蓝底上都有足够对比度。
 */
private val ORIGIN_STROKE_COLOR = androidx.compose.ui.graphics.Color(0xFFFF4081)

/**
 * 旧实现：选中字用深色 (#10243F) 压在浅蓝 (#3C93FD) 上，对比 4.72:1。
 *
 * 现在选中底由用户在「设置 → 大爆炸选中色」里选（深蓝 #2E5FD0 / 青瓷 #2F7D6E），
 * 两个底都更深，深色字会掉到 2:1 以下，所以改为**纯白字**
 * （深蓝 5.73:1、青瓷 4.91:1）。这里保留常量只是给旧截图/注释做对照，不再使用。
 */
@Suppress("unused")
private val CHIP_TEXT_SELECTED_LEGACY = androidx.compose.ui.graphics.Color(0xFF10243F)
private val ROW_LIFT = 14.dp
/**
 * 浮动按钮真实高度。
 *
 * 44dp 图标 + 上下无额外 padding，取 48dp 略有余量，
 * 避免"算出来的位置刚好贴住框边"。
 */
private val TOOLBAR_HEIGHT = 48.dp

/** 浮动按钮与高亮框之间的间距。 */
private val BAR_GAP = 10.dp

/** 选中词块的放大倍数（走 graphicsLayer，不触发重排）。 */
private const val SELECTED_SCALE = 1.18f

/** 翻页后的冷却时间：防止一次滑动连环翻好几页。 */
private const val PAGE_COOLDOWN_MS = 450L

/**
 * "点" 与 "拖" 的分界位移（dp）。
 *
 * 小于它按点击处理（切换选中），大于它才开始拖选。
 * 6dp 略小于系统触摸 slop，既能吃掉手指微抖，又不会让短距离拖选失效。
 */
/**
 * 词块区手势的三种结局。
 *
 * 用显式状态而不是布尔量，是因为"还没决定"和"已决定要滚动"
 * 必须能区分：前者要等，后者要立刻放行给 verticalScroll。
 */
private enum class DragMode {
    /** 还没超过触摸阈值：既不是点击也不是拖选，继续等。 */
    UNDECIDED,

    /** 横向为主：拖选文字。 */
    HORIZONTAL_SELECT,

    /** 纵向为主：让位给 verticalScroll，不消费事件。 */
    VERTICAL_SCROLL,
}

/** 高亮外框相对选区的内缩/外扩量（px）。 */
/**
 * 高亮框相对选区的外扩量（px）。
 *
 * 用户反馈"框和文字太贴合、太紧、很违和"。
 * 旧值 7px 在 520dpi 屏上只有 0.34mm，等于贴着字边。
 * 24px ≈ 1.2mm，加上 14dp 圆角，才有原版那种"框住一片区域"的呼吸感。
 */
private const val FRAME_PAD_PX = 24f

/** 整行高亮的圆角（对应原版 boom_multi_select_bg 的圆角量级）。 */
private val ROW_CORNER_DP = 12.dp

/** 高亮框高度/位置动画时长，原版 MOVE_DURATION = 200ms。 */
private const val ROW_ANIM_MS = 200
