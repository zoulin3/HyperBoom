package com.hyperboom.ui.overlay

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
/*
 * 大爆炸词块面板 —— 几何、命中测试与选区计算。
 *
 * 从 BoomSplitPanel.kt 拆出（2026-11-29，纯机械移动，无行为改动）。
 *
 * 这一块基本是**纯计算**（除 dp 换算外不接触 Android 状态），
 * 被以下测试直接覆盖：
 * - BoomHitTestShiftTest
 * - BoomSelectionBoxTest / BoomSplitHighlightTest
 * - BoomReferenceMetricsTest
 *
 * 行偏移、词块矩形、最近块查找、快速命中（含二分）、
 * 选区切片都在这里。DragSelection 的性能路径是 boomHitTestFast，
 * 改动它请先跑 BoomHitTestShiftTest。
 */
internal fun boomRowShift(row: Int, minRow: Int, maxRow: Int): Float {
    if (minRow < 0 || maxRow < 0) return 0f
    return when {
        row < minRow -> -1f
        row > maxRow -> 1f
        else -> 0f
    }
}

internal fun boomRowShift(row: Int, minRow: Float, maxRow: Float): Float {
    if (minRow < 0f || maxRow < 0f) return 0f

    /*
     * ## 边界改为浮点，位移随之**连续变化**
     *
     * 旧实现用整数比较：`row < minRow -> -1f`。
     * 边界是整数，一动就是一整行，行位移在这一刻从 0 直接跳成 -1 ——
     * 所以增删选区时，外面那些行是"瞬间归位/瞬间让开"，没有过渡。
     *
     * 现在边界是插值出来的浮点数（animMinRow / animMaxRow），
     * 这里用**线性过渡**把"这一行离边界有多远"换算成位移比例：
     * - 行完全在边界外 1 行以上 → 满位移 ±1；
     * - 行正好处在边界上（差值 0）→ 位移 0；
     * - 中间过程 → 按距离平滑过渡。
     *
     * 于是边界动画推进时，每一行都是**渐进地**被推开 / 收拢，
     * 视觉上就是用户要的"丝滑"。
     */
    val f = row.toFloat()
    return when {
        /* 在选区上方：越往上，位移越接近满值 -1。 */
        f < minRow -> -((minRow - f).coerceIn(0f, 1f))
        /* 在选区下方：越往下，位移越接近满值 +1。 */
        f > maxRow -> (f - maxRow).coerceIn(0f, 1f)
        else -> 0f
    }
}

/**
 * 整行底框 / 高亮块的几何，**真机绘制与离屏渲染共用同一份**。
 *
 * ## 为什么要独立成函数
 *
 * 「选中一个字就框住整行」是本版核心需求，底框位置由三个量决定：
 * 行 top、上下留白、挤压位移。若真机和渲染器各算一遍，很容易出现
 * “渲染器看着对、真机偏了”的假绿。抽出来后两边共用，
 * 渲染图才能真正代表真机效果。
 */
internal data class BoomBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

/**
 * 选区**整块背景**的几何：从最小选中行一直连到最大选中行。
 *
 * ## 为什么不是每行一块
 *
 * 这是 Novatext 的关键表现：选中第一行和第三行的字时，
 * 背景是一块**贯通到第三行**的连续灰底，中间第二行即使一个字都没选，
 * 也要被覆盖进去；而不是每行各画一条互不相连的灰条。
 *
 * @param rowTops 版式里每行的 top（下标即行号）
 * @param minRow 参与选区的最小行号
 * @param maxRow 参与选区的最大行号
 * @param rowBoxHeight 单行底框高（词块高 + 上下留白）
 * @param shifts 每行的挤压位移
 *
 * 纵向范围 = 首行底框上沿 → 末行底框下沿，
 * 因此中间行天然被包进同一块矩形里。
 */
internal fun boomSelectionBgBox(
    rowTops: List<Float>,
    minRow: Int,
    maxRow: Int,
    rowBoxHeight: Float,
    shiftOf: (Int) -> Float,
): BoomBox? {
    if (minRow < 0 || maxRow < 0) return null
    if (minRow > maxRow) return null
    val firstTop = rowTops.getOrNull(minRow) ?: return null
    val lastTop = rowTops.getOrNull(maxRow) ?: return null
    val top = firstTop - SqueezePadPx + shiftOf(minRow)
    val bottom = lastTop + rowBoxHeight - SqueezePadPx + shiftOf(maxRow)
    return BoomBox(left = 0f, top = top, right = 0f, bottom = bottom)
}

/** 算一行的**整行底框**矩形：横向铺满面板，纵向以词块行中心对齐并上下各留白。 */
/**
 * 按字符偏移找到"长按落点所在的词块"下标。
 *
 * ## 规则
 * 1. 偏移落在某词块的 [start, end) 内 → 就是它（精确命中）；
 * 2. 落在词块之间的空隙 → 取**字符距离最近**的那个；
 * 3. 偏移为负（翻页后的新一页，没有原点）→ 返回 null。
 *
 * 这里刻意**不做**任何与选中集合相关的判断：
 * 原点标记表达的是"我从这里点开的"，与用户后来选了什么毫无关系。
 */
internal fun markerTileIndex(tiles: List<BoomTile>, anchorOffset: Int): Int? {
    if (anchorOffset < 0 || tiles.isEmpty()) return null
    tiles.forEachIndexed { index, tile ->
        if (anchorOffset >= tile.start && anchorOffset < tile.end) return index
    }
    var best = -1
    var bestDistance = Int.MAX_VALUE
    tiles.forEachIndexed { index, tile ->
        val distance = when {
            anchorOffset < tile.start -> tile.start - anchorOffset
            else -> anchorOffset - tile.end
        }
        if (distance < bestDistance) {
            bestDistance = distance
            best = index
        }
    }
    return if (best >= 0) best else null
}

internal fun boomRowBox(
    rowTop: Float,
    width: Float,
    rowBoxHeight: Float,
    shift: Float,
): BoomBox {
    val top = rowTop - SqueezePadPx + shift
    return BoomBox(left = 0f, top = top, right = width, bottom = top + rowBoxHeight)
}

/**
 * 蓝色高亮块的矩形：在 [computeBoomRuns] 给出的合并矩形上叠加挤压位移与炸开缩放。
 */
internal fun boomRunBox(rect: Rect, shift: Float, burstP: Float): BoomBox {
    val grow = 0.92f + 0.08f * burstP
    val w = rect.width * grow
    val h = rect.height * grow
    val cx = rect.left + rect.width / 2f
    val cy = rect.top + shift + rect.height / 2f
    return BoomBox(
        left = cx - w / 2f,
        top = cy - h / 2f,
        right = cx + w / 2f,
        bottom = cy + h / 2f,
    )
}

/**
 * 整行底框相对词块行的上下留白（px）。
 *
 * 对外暴露成 public 常量，渲染器要用它算底框高度，
 * 值必须与内部绘制用的 [SqueezePadPx] 是同一个数（单测会校验）。
 */
internal const val ROW_BOX_PAD_PX: Float = SqueezePadPx


/**
 * 选中框下沿「取消选中」叉号的半径。
 *
 * 14dp（直径 28dp）：压在框底不遮字，也够手指点。
 * 命中判定在手势层做（半径另取 [CLEAR_CROSS_HIT_SLOP_PX]），见 awaitBoomGestures。
 */
internal val ClearSelectionCrossRadius = 14.dp

/**
 * 叉号的**命中半径**额外放宽值（px）。
 *
 * 视觉半径 14dp 在 520dpi 上约 70px；手指落点误差常有几十像素，
 * 所以命中判定再加一圈 slop（约 10dp），既好点又不会误吞邻近词块的点击。
 */
internal const val CLEAR_CROSS_HIT_SLOP_DP = 10f
/**
 * 命中测试：先精确命中，再退一步找**最近的**词块（带距离上限）。
 *
 * 缝隙和行间留白必然存在，手指落在缝里不该「没反应」，
 * 但兜底必须有上限 —— 否则点面板大片空白也会选中很远的一个词。
 */
/**
 * 返回**离触点最近**的词块，无距离上限。
 *
 * 只给拖动过程用：手指滑到空白处时，选区应该继续跟到最近的词块，
 * 而不是停在上一个位置（那就成了“拖不动 / 乱拖”）。
 *
 * 注意与 [boomHitTest] 的分工：
 * - 点按用 [boomHitTest]（有上限，点空白不该选中远处的词）；
 * - 拖动用本函数（无上限，保证连续）。
 */
internal fun boomNearestTile(
    boxes: List<BoomTileBox>,
    x: Float,
    y: Float,
    /** 该行的挤压绘制位移，必须与 [boomHitTestFast] 用同一份。 */
    shiftOf: (Int) -> Float = { 0f },
): Int? {
    if (boxes.isEmpty()) return null
    boxes.forEach { box ->
        val sh = shiftOf(box.row)
        if (x >= box.left && x <= box.right &&
            y >= box.top + sh && y <= box.bottom + sh
        ) {
            return box.index
        }
    }
    var best: Int? = null
    var bestDistance = Float.MAX_VALUE
    boxes.forEach { box ->
        val sh = shiftOf(box.row)
        val nx = x.coerceIn(box.left, box.right)
        val ny = y.coerceIn(box.top + sh, box.bottom + sh)
        val dx = x - nx
        val dy = y - ny
        val d = dx * dx + dy * dy
        if (d < bestDistance) {
            bestDistance = d
            best = box.index
        }
    }
    return best
}

internal fun boomHitTest(
    boxes: List<BoomTileBox>,
    x: Float,
    y: Float,
    tileHeight: Float,
): Int? {
    if (boxes.isEmpty()) return null
    boxes.firstOrNull { it.contains(x, y) }?.let { return it.index }
    var best: Int? = null
    var bestDistance = Float.MAX_VALUE
    boxes.forEach { box ->
        val nx = x.coerceIn(box.left, box.right)
        val ny = y.coerceIn(box.top, box.bottom)
        val dx = x - nx
        val dy = y - ny
        val d = dx * dx + dy * dy
        if (d < bestDistance) {
            bestDistance = d
            best = box.index
        }
    }
    /*
     * ==================== 距离上限（首末行点不中的根因）====================
     *
     * ## 用户报的现象
     * 面板展开后，**最顶和最底那行文字点上去完全没反应**，中间行正常。
     *
     * ## 根因
     * 旧上限是 `tileHeight * 0.75`（约 28px）。
     * 命中测试算的是"到矩形的最短距离"，本意是容忍词块缝隙；
     * 但**首末行外侧**是完全不同的量级：
     * - 挤压时首行上移 squeezeLiftPx（约 1.2 倍行高），
     *   手指点在原来那一行的位置，视觉上已经是首行，
     *   到矩形边缘的距离却远超 28px；
     * - 末行被向下顶开，同理；
     * - 布局上方还有 40dp 面板 padding，第一行文字离内容顶边本就有距离。
     *
     * 距离一旦超限就直接返回 null —— 点击被整个丢弃，
     * 表现为"完全没反应"，而不是"选中了别的词"。
     *
     * ## 修法：上限放大到 2.2 倍词块高
     * - 同一行内命中：距离 ≈ 0；
     * - 行间缝隙：≤ 半个行距，仍能命中；
     * - 首末行被挤压顶开的位置、面板 padding 造成的外侧空白：都能覆盖；
     * - 不会跨到隔一行（那需要 ≥2 倍行距 + 行高）。
     *
     * 用相对倍数而不是引入外部密度常量，
     * 保证这个纯函数在任何 dpi 下行为一致，也便于单测固定。
     */
    val limit = tileHeight * 2.2f
    return if (bestDistance <= limit * limit) best else null
}

/**
 * 把 from..to 这一段的**行内区间**按 [deselect] 语义写回选中集合。
 *
 * ## 为什么要按"行"而不是按"下标"
 * 词块是按行流动的，跨行拖选时下标区间会包含**上一行末尾到下一行开头**的
 * 所有词块，行为是对的；但同一行里用户左右拖动时，按行内 x 区间处理
 * 更符合直觉（不会因为换行把中间的字漏掉）。
 *
 * 这里用"下标区间 + 行过滤"：把 from..to 的下标闭区间整个应用，
 * 这样跨行拖选天然覆盖中间所有行，也不会漏词。
 */
internal fun applyBoomLane(
    from: Int,
    to: Int,
    deselect: Boolean,
    selection: Set<Int>,
    onChange: (Set<Int>) -> Unit,
) {
    if (from < 0 || to < 0) return
    val lo = minOf(from, to)
    val hi = maxOf(from, to)
    val next = LinkedHashSet<Int>(selection)
    if (deselect) {
        for (i in lo..hi) next.remove(i)
    } else {
        for (i in lo..hi) next.add(i)
    }
    onChange(next)
}

/**
 * 拖动中的选区计算：以**起手时的选区**为底，逐帧重算整段区间。
 *
 * ## 为什么不能一路用 applyBoomLane 叠加
 * `applyBoomLane` 是在**当前选区**上做增删。拖动时每帧都基于上一帧结果，
 * 于是有两个绕不开的毛病：
 * 1. 往回拖（手指退回起点方向）时，中间那些词已经被加进去了，
 *    "并集"只会越加越多 —— **回拖根本取消不掉**；
 * 2. 取消语义（锚点原本已选中）下回拖，会把撤掉的词又加回来。
 *
 * 正确做法（也是原版 SwipeSelectView 的做法）：
 * 记住**按下那一刻的选区快照**，之后每一帧都从快照重新计算
 * [from..to] 这一段的增删。手指退回去，区间缩小，那几个词自然回到原状 ——
 * 回拖即取消，不需要任何额外开关。
 *
 * @param base 按下瞬间的选区快照
 * @param deselect 本次拖动的语义：true=整段取消，false=整段加选
 */
internal fun applyBoomLaneFromBase(
    from: Int,
    to: Int,
    deselect: Boolean,
    base: Set<Int>,
    onChange: (Set<Int>) -> Unit,
) {
    if (from < 0 || to < 0) return
    val lo = minOf(from, to)
    val hi = maxOf(from, to)
    val next = LinkedHashSet<Int>(base)
    if (deselect) {
        for (i in lo..hi) next.remove(i)
    } else {
        for (i in lo..hi) next.add(i)
    }
    /*
     * 与上一帧结果相同就直接返回。
     *
     * 拖动时这个函数每帧都被调用，而手指在同一行里小幅移动时
     * 命中区间其实没变。旧实现每次都发一个新 Set 出去，
     * 于是 onChange → 外部 StateFlow 更新 → 整块面板重组，
     * 一秒钟能重组上百次 —— 用户感觉到的"拖动发飘、掉帧"就是这个。
     *
     * `next == base` 用 Set 的语义比较（与顺序无关），
     * 完全相同的选区不必再通知一次。
     */
    if (next == base) return
    onChange(next)
}

/**
 * 拖动用的快速命中测试：**只在候选行里搜索**。
 *
 * ## 为什么需要单独一个
 * [boomHitTest] 每次点击调一次，线性扫描没问题。
 * 但拖动时它被**每帧**调用（60~120fps），一屏上百词块时
 * 每帧遍历全表并逐个算平方距离 —— 这是拖动不跟手的直接原因之一。
 *
 * 这里利用"词块高度固定"这个前提做行定位：
 * 先由 y 反推行号，只取该行及相邻两行的词块（`rows` 已按行分组），
 * 成本从 O(词块数) 降到 O(该行块数)。
 *
 * @param rows 按行分组的词块（调用方用 remember 缓存，避免每帧重建）
 */
internal fun boomHitTestFast(
    boxes: List<BoomTileBox>,
    x: Float,
    y: Float,
    tileHeight: Float,
    /**
     * 该行的**挤压绘制位移**。
     *
     * 词块画在 box.top + shift 处（graphicsLayer.translationY），
     * 命中测试必须叠加同一个位移，否则"看到的位置"和"命中的位置"错开。
     */
    shiftOf: (Int) -> Float = { 0f },
): Int? {
    if (boxes.isEmpty()) return null

    /*
     * ## 为什么不再用"行号估算"做预筛
     *
     * 上一版先用 `approxRow = (y / (tileHeight + rowGap)).toInt()` 估算行号，
     * 再只在 ±2 行里找。这个估算是**错的**，原因有三个：
     * 1. 词块区顶部有 padding（44dp），但估算假定第一行从 y=0 开始
     *    → 估算行号整体偏大（y 越大偏得越多）；
     * 2. 原文硬换行处有额外的 lineGap，行距并不等于 tileHeight + rowGap；
     * 3. 挤压时行还有纵向位移，估算基准进一步失准。
     *
     * 结果：真正该命中的行根本不在候选范围里，函数退回全表兜底取"最近块"，
     * 而"最近块"在有位移的情况下会偏下 —— 这就是用户报的
     * **"拖动的和实际选择的不一样，实际偏下"**。
     *
     * 现在改成**一次精确遍历**：直接算触点到每个词块矩形的距离，
     * 取最小值。不做任何估算，也就没有估算误差。
     * 一屏百来个词块，每帧一次线性扫描在这个量级完全可以接受
     * （这才是原版 SwipeSelectView 的做法）。
     */
    var best: BoomTileBox? = null
    var bestDistance = Float.MAX_VALUE
    boxes.forEach { box ->
        /*
         * 加上该行的挤压位移，换成用户**实际看到**的位置再算距离。
         * 词块是画在 box.top + shift 处的，不叠加就会"看到在下、命中在上"。
         */
        val dyShift = shiftOf(box.row)
        val nx = x.coerceIn(box.left, box.right)
        val ny = y.coerceIn(box.top + dyShift, box.bottom + dyShift)
        val dx = x - nx
        val dy = y - ny
        val d = dx * dx + dy * dy
        if (d < bestDistance) {
            bestDistance = d
            best = box
        }
    }
    val hit = best ?: return null
    /* 上限说明见 [boomNearestTile]，两者必须一致，否则"点得中/拖不中"。 */
    val limit = tileHeight * 2.2f
    return if (bestDistance <= limit * limit) hit.index else null
}

/**
 * 统一手势检测器。
 *
 * ## 关键修正（对应用户反馈）
 * 1. **不再等长按**：手指一越过 touchSlop 且横向为主就立刻进入拖选，
 *    消除"长按拖动有延迟"；
 * 2. **拖动语义由锚点决定**：锚点已选中 → 这次拖动是取消；未选中 → 这次是加选。
 *    于是"已选很多时拖过去取消"能成立；
 * 3. 未判定之前**一个事件都不消费**，纵向滑动才能落到外层 `verticalScroll`。
 *
 * @param currentSelection 读当前选中的回调（用 rememberUpdatedState 包过，永远是最新值）
 */
internal suspend fun PointerInputScope.awaitBoomGestures(
    hitTest: (Float, Float) -> Int?,
    /**
     * 命中空白时的兜底：返回“离手指最近的词块”。
     *
     * 与 [hitTest] 的区别是**没有距离上限**，
     * 用于拖动过程中保证选区连续延伸，而不是卡在旧位置。
     */
    nearestHit: (Float, Float) -> Int?,
    onTap: (Int) -> Unit,
    currentSelection: () -> Set<Int>,
    onDragStart: (anchor: Int, deselect: Boolean) -> Unit,
    onDragMove: (anchor: Int, hit: Int, deselect: Boolean) -> Unit,
    onDragEnd: () -> Unit = {},
    /**
     * 拖动过程中每一帧的回调：上报**手指当前位置**（y 用于边缘自动滚动判定）。
     * 参数为 null 表示拖动结束。
     */
    onDragPosition: (androidx.compose.ui.geometry.Offset?) -> Unit = {},
    /**
     * 「取消选中」叉号的命中判定：按下点落在叉号上就返回 true。
     *
     * ## 为什么必须在手势层判，而不是给叉号单独挂一个 Composable
     *
     * 第一版把叉号做成独立可点组件，结果**点不到**：本手势层是自己算命中
     * （[hitTest]）再改选区的，不看子节点是否消费了事件 —— 于是同一指
     * 既被叉号收到、也被这里判成"点中了上面/下面那个词块"，选区一改，
     * 叉号跟着背景框挪位，用户看到的就是"点叉号变成选中旁边的字"。
     *
     * 放进同一条手势路径，按下先问叉号，命中就吃掉整个手势，语义唯一。
     */
    clearHitTest: ((x: Float, y: Float) -> Boolean)? = null,
    /** 命中叉号时执行：取消全部选中。 */
    onClearSelection: () -> Unit = {},
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        /*
         * 叉号优先：命中就吃掉这一次按压，绝不落到词块命中逻辑。
         * 等手指抬起再返回，避免这次按压中途被当成拖动。
         */
        if (clearHitTest?.invoke(down.position.x, down.position.y) == true) {
            down.consume()
            while (true) {
                val event = awaitPointerEvent()
                if (event.changes.none { it.pressed }) break
                event.changes.forEach { it.consume() }
            }
            onClearSelection()
            return@awaitEachGesture
        }
        val anchor = hitTest(down.position.x, down.position.y)

        var decided = UNDECIDED
        var thresholdChange: androidx.compose.ui.input.pointer.PointerInputChange? = null
        /*
         * 待测阶段必须用 awaitPointerEvent() 一直收下去，
         * 直到**真的收到一个 pressed=false 的事件**。
         *
         * 旧实现在拿不到 change 时直接 break，
         * 于是“没有后续事件”和“已经松手”被混为一谈，
         * decided 停在 UNDECIDED，点击从头到尾都不会触发。
         */
        while (decided == UNDECIDED) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull { it.id == down.id }
            if (change == null || !change.pressed) {
                decided = RELEASED
                break
            }
            val dx = change.position.x - down.position.x
            val dy = change.position.y - down.position.y
            /*
             * 拖动的起手阈值取**系统 touchSlop 的一半**。
             *
             * 用完整 touchSlop（约 8dp）时，用户已经滑出去一段手才看到蓝块起动，
             * 观感就是“拖了半天没反应”。
             * 取一半既能吃掉手指微抖，又能让高亮几乎立刻跟上。
             */
            val startSlop = viewConfiguration.touchSlop * 0.5f
            if (dx * dx + dy * dy > startSlop * startSlop) {
                decided = if (abs(dy) > abs(dx)) SCROLL else DRAG
                thresholdChange = change
                break
            }
        }

        if (decided == RELEASED) {
            if (anchor != null) onTap(anchor)
            return@awaitEachGesture
        }
        if (decided == SCROLL || anchor == null) {
            /* 纵向滚动或没点中：一个事件都不消费，交还给外层。 */
            return@awaitEachGesture
        }

        /*
         * 拖动：语义在**起手瞬间**定死。
         * 用锚点当时的选中状态判断，之后整段拖动都按同一语义处理 ——
         * 中途切换语义会让用户完全无法预测结果。
         */
        val deselect = anchor in currentSelection()
        onDragStart(anchor, deselect)
        onDragPosition(down.position)
        var current = anchor
        /* 起点自己也应用一次，短距离拖动也有反馈。 */
        onDragMove(anchor, anchor, deselect)
        // 首次越过阈值的 MOVE 不能丢：短划一下就抬手也应覆盖经过的词。
        thresholdChange?.let { change ->
            onDragPosition(change.position)
            val hit = hitTest(change.position.x, change.position.y)
                ?: nearestHit(change.position.x, change.position.y)
            if (hit != null && hit != current) {
                current = hit
                onDragMove(anchor, hit, deselect)
            }
            change.consume()
        }

        try {
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) break
                val hit = hitTest(change.position.x, change.position.y)
                /*
                 * ## 拖到空白处不能“停住”
                 *
                 * 旧实现是 `if (hit != null && hit != current)`：
                 * 手指滑到行尾空白、两行之间的缝、或词块区外面时，
                 * hitTest 返回 null，于是**整个区间不再更新**。
                 * 之后手指再回到词块上，current 还停在很早以前的位置，
                 * 一次性把中间一大段全选上 —— 表现出来就是“不能拖”和“乱拖”。
                 *
                 * 现在改成用 **最近词块** 兜底：只要还在词块区的纵向范围内，
                 * 就让选区跟到离手指最近的那个词块，
                 * 手指在空白处继续滑动时选区依然平滑延伸。
                 */
                /* 先把手指位置报上去，外层据此驱动边缘自动滚动。 */
                onDragPosition(change.position)
                val effective = hit ?: nearestHit(change.position.x, change.position.y)
                if (effective != null && effective != current) {
                    current = effective
                    onDragMove(anchor, effective, deselect)
                }
                /* 拖选阶段必须消费，否则外层滚动会把手势抢走。 */
                change.consume()
            }
        } finally {
            /*
             * 必须用 finally：拖动可能因为手指抬起、上层抢走手势、
             * 甚至面板被关闭而中途退出。
             * 只要没把 isDragging 复位，下次点击选词就会“瞬间跳变、没有弹簧”。
             */
            onDragEnd()
            onDragPosition(null)
        }
    }
}

private const val UNDECIDED = 0
private const val RELEASED = 1
private const val SCROLL = 2
private const val DRAG = 3

/**
 * 把选中词块按原文下标拼回文字。
 *
 * 必须按**连续段**拼接：用户可能选了第 1 个词和第 6 个词（中间没选），
 * 取首尾区间会把没选的字也复制出去。
 */
internal fun sliceBoomSelection(
    text: String,
    tiles: List<BoomTile>,
    selected: Set<Int>,
): String {
    if (selected.isEmpty() || tiles.isEmpty()) return ""
    val ordered = selected.filter { it in tiles.indices }.sorted()
    if (ordered.isEmpty()) return ""
    val pieces = mutableListOf<String>()
    var runStart = ordered.first()
    var prev = ordered.first()
    ordered.drop(1).forEach { index ->
        if (index == prev + 1) {
            prev = index
        } else {
            pieces += boomSpan(text, tiles, runStart, prev)
            runStart = index
            prev = index
        }
    }
    pieces += boomSpan(text, tiles, runStart, prev)
    return pieces.filter { it.isNotEmpty() }.joinToString(" ")
}

private fun boomSpan(
    text: String,
    tiles: List<BoomTile>,
    from: Int,
    to: Int,
): String {
    val start = tiles.getOrNull(from)?.start ?: return ""
    val end = tiles.getOrNull(to)?.end ?: return ""
    val s = start.coerceIn(0, text.length)
    val e = end.coerceIn(s, text.length)
    return text.substring(s, e)
}