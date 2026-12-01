package com.hyperboom.ui.overlay

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import com.hyperboom.core.BoomLog
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import com.hyperboom.core.SelectionPalette
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * ============================ 大爆炸词块选择面板 ============================
 *
 * 对齐 Smartisan 官方「大爆炸」面板：
 * 识别后的整段文字按**语义切成词**（不是一刀切成单字），横向流动排布、自动换行；
 * 同一行里**连续选中的词块共用一块蓝色高亮**（不是每块各自一个蓝底），
 * 高亮矩形画在词块**背后**，并带挤压／拉伸／跨行联动的过渡动画。
 *
 * ## 与原版 Java 实现的对应关系
 *
 * | 原版 | 这里 |
 * |---|---|
 * | `CppJiebaTokenizer` / ICU 分词 | [splitIntoBoomTiles] |
 * | `BoomWordsLayout.generateLayout()` 累加换行 | [layoutBoomTiles] |
 * | `measureChip()` 的 `max(min, base + textWidth)` | [tileWidthPx] |
 * | `BoomActionHandler` 的画一整块选区 | [computeBoomRuns] |
 * | `BoomAnimator` 的 200ms 减速 | [BoomHighlightSpring] / [BoomSqueezeSpring] |
 * | `SwipeSelectView` 按下锚点 + 拖动延伸 | [awaitBoomGestures] |
 *
 * ## 为什么不用 FlowRow + onGloballyPositioned
 * 那种做法要先排一次版、再逐个回读 `boundsInRoot()`，位置信息滞后一帧，
 * 高亮框在第一帧永远是错的（先闪一下再跳正）。这里改成
 * **先用 TextMeasurer 量宽 → 解析算出版式 → 再按坐标摆位**，
 * 版式与高亮框在同一帧内就是一致的。
 */

// ---------------------------------------------------------------------------
// 设计常量：取自原版 dimens.xml / color-night 与参考截图实测
// ---------------------------------------------------------------------------

/**
 * 翻页冷却（毫秒）。
 *
 * 翻页后新内容要重新排版、滚动位置复位；
 * 这段时间内必须禁止再次触发，否则一次长滑会连翻好几页。
 */
private const val PANEL_PAGE_COOLDOWN_MS = 450L

/** 一个词块在版式里的位置（相对内容区左上角，单位 px）。 */
internal data class BoomTileBox(
    val index: Int,
    val row: Int,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    fun contains(x: Float, y: Float): Boolean = x >= left && x < right && y >= top && y < bottom
}

/** 一次排版的结果。 */
internal data class BoomLayoutResult(
    val boxes: List<BoomTileBox>,
    val rowCount: Int,
    val height: Float,
) {
    companion object {
        val Empty = BoomLayoutResult(emptyList(), 0, 0f)
    }
}

/**
 * 横向流动排版：从左上角开始往右摆，摆不下就换行。
 *
 * 这是原版 `BoomWordsLayout.generateLayout()` 的等价实现。
 * 区别只在这里直接产出**坐标**（原版随后由 LinearLayout 再摆一次），
 * 省掉「算一次、摆一次」的不一致风险。
 */
internal fun layoutBoomTiles(
    widths: FloatArray,
    maxWidth: Float,
    tileHeight: Float,
    tileGap: Float,
    rowGap: Float,
    lineGap: Float,
    breakBefore: BooleanArray,
): BoomLayoutResult {
    if (widths.isEmpty() || maxWidth <= 0f) return BoomLayoutResult.Empty
    val boxes = ArrayList<BoomTileBox>(widths.size)
    var row = 0
    var x = 0f
    var y = 0f
    var rowHasTile = false

    for (i in widths.indices) {
        // 原文硬换行：强制另起一行（保持段落结构）。
        if (breakBefore[i] && rowHasTile) {
            row++
            x = 0f
            y += tileHeight + rowGap + lineGap
            rowHasTile = false
        }
        val w = min(widths[i], maxWidth)
        // 本行放不下：换行。仅当本行已有词块时才换。
        if (rowHasTile && x + w > maxWidth) {
            row++
            x = 0f
            y += tileHeight + rowGap
        }
        boxes += BoomTileBox(
            index = i,
            row = row,
            left = x,
            top = y,
            right = x + w,
            bottom = y + tileHeight,
        )
        x += w + tileGap
        rowHasTile = true
    }
    val height = if (boxes.isEmpty()) 0f else boxes.last().bottom
    return BoomLayoutResult(boxes, row + 1, height)
}

/**
 * 高亮块的稳定标识。
 *
 * - [row]：所在行。行号只由版式决定、不随选中变化，因此可以安全地当动画 key。
 * - [ordinal]：同一行里第几段连续选区。
 */
internal data class BoomRunKey(val row: Int, val ordinal: Int)

/**
 * 算出所有需要画的蓝色高亮块：**一个词块一个高亮块**，绝不跨块合并。
 *
 * ## 为什么要改掉"同行合并"
 *
 * 旧规则是：同一行里几何相邻的选中块合成一整片大矩形。
 * 结果只要选了同一行的几个词，高亮就连成一长条 ——
 * 用户看到的是"全都黏在一起"，既分不清选了哪几个词，
 * 也看不出词与词的边界。
 *
 * ## 现在的语义
 *
 * 高亮块与 [BoomTile] 一一对应：
 * - 一个词块（词组）= 一个高亮块，内部自然连成一片（这就是"词组黏在一起"）；
 * - 单字块 = 单独的高亮块；
 * - 相邻的两个词块**永不合并**，无论贴得多近。
 *
 * 因为 [splitIntoBoomTiles] 本身就是按 ICU 词边界切分的，
 * "一个块 = 一个语义单位"，所以这条规则天然就是"遵循语义"：
 * 词组自己是一块，非词组（单字）各自一块。
 *
 * @return 每个被选中的词块对应一个矩形，key 里带上词块在行内的原始序号，
 *         这样选中集合变化时动画 key 保持稳定，不会整排乱跳。
 */
internal fun computeBoomRuns(
    layout: BoomLayoutResult,
    selected: Set<Int>,
    tileHeight: Float,
): Map<BoomRunKey, Rect> {
    if (selected.isEmpty() || layout.boxes.isEmpty()) return emptyMap()

    /*
     * 行内序号按**全部**词块计算，而不是只按选中的算。
     *
     * 旧实现用"第几段连续选区"当 ordinal，选一个词时它是 0，
     * 再选上左边那个词，原来的块就变成 1 —— key 变了，
     * 高亮块会被当成新块重新做入场动画，看起来是"闪一下重新长出来"。
     * 改成按词块自身的行内位置编号后，key 与选中状态无关，动画连续。
     */
    val ordinalInRow = HashMap<Int, Int>()
    layout.boxes.groupBy { it.row }.forEach { (_, boxes) ->
        boxes.sortedBy { it.left }.forEachIndexed { i, box -> ordinalInRow[box.index] = i }
    }

    val out = LinkedHashMap<BoomRunKey, Rect>()
    layout.boxes.forEach { box ->
        if (box.index !in selected) return@forEach
        out[BoomRunKey(box.row, ordinalInRow[box.index] ?: 0)] = Rect(
            box.left,
            box.top,
            box.right,
            box.top + tileHeight,
        )
    }
    return out
}

/**
 * 单个词块的宽度：`max(minWidth, 左右内边距 + 文字宽)`。
 *
 * 等价原版 `measureChip()`。标点走更小的最小宽度，
 * 这样「，」不会和汉字一样宽，整行节奏才对。
 */
internal fun tileWidthPx(
    textWidth: Float,
    isPunctuation: Boolean,
    density: Float,
    maxWidthPx: Float,
): Float {
    val pad = BoomSpec.HorizontalPadding.value * density * 2f
    val minWidth = (if (isPunctuation) BoomSpec.MinPunctWidth else BoomSpec.MinTileWidth).value * density
    val cap = BoomSpec.MaxTileWidth.value * density
    return max(minWidth, textWidth + pad).coerceAtMost(min(cap, maxWidthPx))
}

// ---------------------------------------------------------------------------
// 动画层
// ---------------------------------------------------------------------------

/**
 * 一段高亮块的动画状态。
 *
 * 四条边各自一个弹簧：同一行多选时右边先被拉出去、左边跟一点，
 * 比整体等速放大更像原版那种「蓝色橡皮筋」。
 *
 * 所有动画都是 **finite**：spring 带 visibilityThreshold 会自行收敛，
 * tween 有固定时长，不存在无限循环。
 */
/**
 * 选区整块背景的上下沿动画。
 *
 * 只存 top/bottom 两个 Animatable：
 * 背景横向始终铺满面板，纵向范围由首行上沿和末行下沿决定，
 * 因此“选中行减少”会表现为一条边向下（或向上）平滑滑动，
 * 而不是整块闪一下换位置。
 */

// ---------------------------------------------------------------------------
// 组合层
// ---------------------------------------------------------------------------

/**
 * 大爆炸词块面板。
 *
 * @param text 识别后的整段文字（用于按原文下标拼回选中内容）
 * @param tiles 词块表。由调用方持有，这样「分词」才能替换整张表
 * @param selected 受控选中集合（词块下标）
 * @param onSelectionChange 选中变化回调
 * @param onSplit 点「分词」时回调（把选中的词拆成单字）
 * @param showHeader 是否自带顶部标题栏（嵌进别处时可关掉）
 * @param onCopySelection 点复制时回调
 * @param onDismiss 关闭回调
 * @param onTileBounds 每个词块在根坐标系的矩形上报（给复制"吞入"动画用）
 */
@Composable
internal fun BoomSplitPanel(
    text: String,
    tiles: List<BoomTile>,
    selected: Set<Int>,
    onSelectionChange: (Set<Int>) -> Unit,
    modifier: Modifier = Modifier,
    /**
     * 跳过全部入场动画（词块炸开、挤压展开）。
     *
     * 搜索页下层由同一套面板重画时置 true：
     * 那扇窗本来就已经开着，不该再炸一次、也不该因词块缩放而"变大一点"。
     */
    skipEnterAnimation: Boolean = false,
    onSplit: () -> Unit = {},
    showHeader: Boolean = true,
    onCopySelection: (String) -> Unit = {},
    onDismiss: (() -> Unit)? = null,
    onTileBounds: ((index: Int, rectInRoot: Rect) -> Unit)? = null,
    /** 是否还有更早 / 更晚的一页（由浮层按会话判断）。 */
    hasPrevious: Boolean = false,
    hasNext: Boolean = false,
    /** 上滑到底 → 看下一屏；下滑到顶 → 看上一屏。 */
    onPagePrevious: () -> Unit = {},
    onPageNext: () -> Unit = {},
    /** 内容不足一屏时整体垂直居中，而不是贴着顶部留一大片空白。 */
    centerContent: Boolean = false,
    /** 是否在内容上下缘显示“上滑/下滑看更多”提示。 */
    pagingHint: Boolean = false,
    /**
     * 拖选状态上报。
     *
     * 工具栏（在外层 TextPanel 里）和底框都必须"松手才出现"，
     * 但它们不在这一层 —— 所以把 isDragging 报上去，
     * 让外层也能区分"正在拖"和"已经松手"。
     */
    onDraggingChange: (Boolean) -> Unit = {},
    /**
     * 长按触点在**当前文本里的字符偏移**（-1 = 没有原点可标）。
     *
     * ## 为什么传偏移而不是传词块下标
     * 上一版由 TextPanel 用另一套分词（TextTokenizer）算出下标再传进来，
     * 而这里绘制用的是 splitIntoBoomTiles 切出来的词块 ——
     * 两套分词结果不一定一一对应，加上「分词」按钮还会把词拆成单字，
     * 外部算出的下标经常越界或指向别的块，于是标记时有时无，
     * 甚至只在选中时才碰上正确的那个。
     *
     * 现在直接传 anchorOffset，在本组件内部（用同一份 tiles）反查，
     * 位置永远和实际绘制一致。
     */
    anchorOffset: Int = -1,
    /**
     * 长按的**真实触点坐标**（窗口内坐标）。
     *
     * 优先用它决定原点落点；为负数时退回按 anchorOffset 反查词块。
     * 用户报"按左边、圆点跑到右边"，根因就是反查词块时匹配到了隔壁词。
     */
    anchorX: Float = -1f,
    anchorY: Float = -1f,
    /** 关闭中：原点标记随之淡出。 */
    closing: Boolean = false,
    /**
     * 滚动状态。默认自建，外层可以注入自己的一份。
     *
     * ## 为什么要能注入
     * 外层 TextPanel 的工具条跟着选区矩形走。滚动时选区上下移动，
     * 工具条会在"上方/下方"两个落点之间反复翻转 —— 这就是
     * "选中文字后上下滚动，工具栏一直在抖"的另一半原因。
     *
     * 外层拿到同一个 scrollState 就能读 isScrollInProgress：
     * 滚动期间锁住当前那一侧不翻转，滚动停下再重新判定。
     */
    scrollState: androidx.compose.foundation.ScrollState =
        androidx.compose.foundation.rememberScrollState(),
) {
    val selectedText = remember(selected, tiles) {
        sliceBoomSelection(text, tiles, selected)
    }

    BoxWithConstraints(modifier = modifier) {
        /*
         * 高度有没有被约束，决定内容区要不要 weight。
         *
         * - 放进固定高度的浮层面板里（有界）→ 内容区抢剩余高度并可滚动；
         * - 单独当预览用（无界）→ 按内容高度撑开，不能给 weight。
         */
        val boundedHeight = constraints.hasBoundedHeight
        /*
         * 整个面板可用高度（px，含标题栏）。
         * 原点圆圈要钉在内容可视区正中，需要这个基准。
         */
        val localDensity = androidx.compose.ui.platform.LocalDensity.current
        val panelViewportPx = with(localDensity) {
            (constraints.maxHeight.toFloat() - 75.dp.toPx()).coerceAtLeast(0f)
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(devicePanelCorner()))
                .background(
                    /*
                     * 面板**永远深色**，不跟随系统明暗。
                     *
                     * 这是原版的设计：炸开面板统一深底浅字，与宿主 App 的明暗无关。
                     * 之前让它跟系统走，浅色模式下会出现"白色标题栏 + 深色词块区"的
                     * 断层，看起来像主题切换坏了 —— 其实是同一块面板里两套配色。
                     */
                    Brush.verticalGradient(
                        listOf(
                            BoomColors.panelTop.copy(alpha = BoomColors.panelAlpha),
                            BoomColors.panelBottom.copy(alpha = BoomColors.panelAlpha),
                        ),
                    ),
                ),
        ) {
            if (showHeader) {
                BoomPanelHeader(
                    charCount = text.length,
                    selectionCount = selected.size,
                    onBack = onDismiss,
                    onCopy = { if (selectedText.isNotEmpty()) onCopySelection(selectedText) },
                )
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(BoomColors.divider),
                )
            }
            /*
             * scrollState 现在由参数注入（默认仍是自建），这里不再声明。
             * 外层要用同一个实例判断"是否正在滚动"。
             */
            /*
             * 翻页手势与提示要用的最新引用。
             * （这些之前跟着自动滚动那段一起被误删，这里补回。）
             */
            val maxScrollNow by rememberUpdatedState(scrollState.maxValue)
            val prevEnabled by rememberUpdatedState(hasPrevious)
            val nextEnabled by rememberUpdatedState(hasNext)
            val onPrevNow by rememberUpdatedState(onPagePrevious)
            val onNextNow by rememberUpdatedState(onPageNext)

            /*
             * 翻页提示：独立占一行，不用浮层压在文字上。
             *
             * 用户要求"一直滑到没有更多为止"，必须让他看得见还能不能翻：
             * 还能就直说"下滑看更多"，到头了就写"到底了"，
             * 而不是滑了没反应、让人以为卡住了。
             *
             * 占位而不是叠加，是因为叠加会压住首行/末行文字；
             * 高度固定 14dp，对内容居中几乎没有影响。
             */
            /*
             * 只有真的存在相邻页才提示。
             *
             * OCR / 纯文本没有 CaptureSession，hasPrevious 与 hasNext 恒为 false；
             * 这时若照常提示，会显示"已经是开头 / 到底了"——
             * 而它根本不能翻页，等于给了一个假开关。
             */
            val pageable = pagingHint && (hasPrevious || hasNext)
            if (pageable) {
                BoomPagingHint(if (hasPrevious) "下滑看更早" else "已经是开头")
            }
            /*
             * 内容区可视高度：外层约束高度 - 标题栏(47dp) - 翻页提示(14dp)。
             * 用来把原点圆圈钉在**可视区的正中**（而不是整段文本的中点）。
             */
            val contentViewportH = panelViewportPx
            Box(
                modifier = (if (boundedHeight) {
                    Modifier.fillMaxWidth().weight(1f)
                } else {
                    Modifier.fillMaxWidth()
                })
                /*
                 * 翻页手势：只在**内容不可滚动**（不满一屏）时接管。
                 *
                 * ## 这次是彻底改法
                 * 前面两版都在内层/外层各挂一个手势，理论上"一个让位、一个兜底"，
                 * 实际是**两者互相干扰**：内层判定成纵向滚动后直接 return
                 * 不再消费事件，外层又因为 maxValue > 0 之外的情况读到旧值收手，
                 * 结果谁都不处理 —— 用户看到的就是"彻底划不动、卡死"。
                 *
                 * 现在只保留这一处：`verticalScroll` 能滚就让它滚（本手势
                 * 立刻 return、一个事件都不消费）；不能滚才由这里翻页。
                 * 判断只看滚动能力，不再有任何交叉条件。
                 */
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var fired = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            /* 能滚动 ⇒ 完全交给 verticalScroll。 */
                            if (maxScrollNow > 0) return@awaitEachGesture
                            if (fired) continue
                            val dy = change.position.y - down.position.y
                            val threshold = size.height * 0.10f
                            if (abs(dy) > threshold) {
                                val toNext = dy < 0f
                                if ((toNext && nextEnabled) || (!toNext && prevEnabled)) {
                                    fired = true
                                    if (toNext) onNextNow() else onPrevNow()
                                    change.consume()
                                }
                            }
                        }
                    }
                },
                /*
                 * ## 居中只在"内容放得下"时使用
                 *
                 * 用户要求内容居中，这一点不变；但同时要求"内容多了能上下滑动查看"。
                 *
                 * 两者在 `verticalScroll` 里是冲突的：
                 * 外层一旦用 Center 对齐，内容超过一屏时会**上下都被撑开**，
                 * 滚动起点既不在一屏顶部、也滚不到真正的第一行 ——
                 * 表现就是用户看到的"顶部文字显示不全、怎么滑都差一截"。
                 *
                 * 所以按情况分开：
                 * - 内容放得下（maxValue == 0）→ 居中，符合视觉要求；
                 * - 内容放不下 → 顶部对齐，滚动范围覆盖全文，
                 *   从第一行开始一直到最后一行的都能看到。
                 */
                /*
                 * ## 这里**不能**读 scrollState.maxValue（工具栏抖动的根因）
                 *
                 * maxValue 是子节点测量完、反向写回之后才更新的。
                 * 在组合里读它，一旦值变化整个 Box 就重新组合：
                 *
                 *   测量子节点 → maxValue 0 → 真实值 → 重组
                 *   → 子节点重新测量（词块 onGloballyPositioned 全部重跑）
                 *   → 上报的选区矩形变 → 上层工具栏重算 y → …
                 *
                 * 用户看到的就是「选中文本后上下滚动，工具栏一直在抖」。
                 * 滚动过程中 maxValue 还会在 0 与非 0 之间横跳
                 * （居中 / 顶对齐来回切），抖动幅度更大。
                 *
                 * 现在固定 TopStart：组合期不再依赖任何滚动状态。
                 * 内容不满一屏时的"居中"改由 BoomTileBoard 内部处理。
                 */
                contentAlignment = Alignment.TopStart,
            ) {
                BoomTileBoard(
                    tiles = tiles,
                    selection = selected,
                    onSelectionChange = onSelectionChange,
                    onTileBounds = onTileBounds,
                    skipEnterAnimation = skipEnterAnimation,
                    /* 外层约束里的可视高度，用于让原点圆圈钉在屏幕正中。 */
                    viewportHeightPx = contentViewportH,
                    scrollState = scrollState,
                    hasPrevious = hasPrevious,
                    hasNext = hasNext,
                    onPagePrevious = onPagePrevious,
                    onPageNext = onPageNext,
                    anchorOffset = anchorOffset,
                    anchorX = anchorX,
                    anchorY = anchorY,
                    closing = closing,
                    onDraggingChange = onDraggingChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(scrollState),
                )
            }
            if (pageable) {
                BoomPagingHint(if (hasNext) "上滑看更多" else "到底了")
            }
        }
    }
}

/**
 * 翻页提示条：一行极小的居中文字。
 *
 * 用 secondaryText（可读）而不是 dimText（几乎透明）：
 * 它承载的是"还能不能翻"这个信息，看不清就等于没做。
 */
@Composable
private fun BoomPagingHint(text: String) {
    Row(
        modifier = Modifier.fillMaxWidth().height(14.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            text = text,
            style = TextStyle(color = BoomColors.textSecondary, fontSize = 9.sp),
        )
    }
}

/** 顶部标题栏：返回 / 标题 / 计数 / 复制。深色面板配套的浅色文字。 */
@Composable
private fun BoomPanelHeader(
    charCount: Int,
    selectionCount: Int,
    onBack: (() -> Unit)?,
    onCopy: () -> Unit,
) {
    /*
     * 标题栏用 **Box 叠加** 而不是 Row 布局。
     *
     * 之前是 `Row { 返回; weight; 标题; weight; 复制 }`，
     * 看着应该有左右两个等宽占位把标题推到中间，但实际不居中 ——
     * 因为左边除了返回箭头还有它自己的 end padding，
     * 两边"占位"并不真的等宽，标题整体被推向右侧一点。
     *
     * 改成三层叠加：正中放标题组、两端放按钮。
     * 标题组是相对**整个标题栏**居中的，与两端的按钮宽度无关，
     * 所以任何情况下都严格居中。
     */
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(46.dp)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        /* 绝对居中：只放标题一个元素，与左右两侧放了什么、多宽完全无关。 */
        BasicText(
            text = "大爆炸",
            style = TextStyle(
                color = BoomColors.textNormal,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
            ),
        )
        /* 左端：返回 + 计数。 */
        Row(
            modifier = Modifier.align(Alignment.CenterStart),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                BasicText(
                    text = "\u2039",
                    style = TextStyle(
                        color = BoomColors.textNormal,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Light,
                    ),
                    modifier = Modifier.tapToClick(onBack),
                )
                Box(Modifier.padding(end = 7.dp))
            }
            /*
             * 计数挪到左端，跟着返回箭头。
             * 它原先和标题挤在同一个居中 Row 里，
             * 把标题顶偏到中线左边 —— 用户看到的就是“大标题不居中”。
             */
            BasicText(
                text = if (selectionCount > 0) "已选 $selectionCount" else "共 $charCount 字",
                style = TextStyle(color = BoomColors.textSecondary, fontSize = 9.sp),
                maxLines = 1,
            )
        }
        /* 右端：复制。 */
        BasicText(
            text = "复制",
            style = TextStyle(
                color = if (selectionCount > 0) BoomColors.highlight else BoomColors.textDisabled,
                fontSize = 12.sp,
            ),
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .tapToClick(onCopy),
        )
    }
}

/** 松手才算点击：避免按下就触发，也避免和外层滚动手势打架。 */
private fun Modifier.tapToClick(onClick: () -> Unit): Modifier = this.pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        var moved = false
        while (true) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) break
            if (abs(change.position.x - down.position.x) > viewConfiguration.touchSlop ||
                abs(change.position.y - down.position.y) > viewConfiguration.touchSlop
            ) {
                moved = true
                break
            }
        }
        if (!moved) onClick()
    }
}

/**
 * 词块区：排版 + 高亮绘制 + 手势 + 动画。
 *
 * 三层职责分离：
 * 1. 版式：`remember` 里一次算完（量宽 → 折行 → 坐标），同一帧内可用；
 * 2. 高亮：`drawBehind` 画在外层 Box 上，**天然位于所有词块之下**；
 * 3. 手势：容器统一处理，先做命中测试再决定点击／拖选／让位滚动。
 */
@Composable
private fun BoomTileBoard(
    tiles: List<BoomTile>,
    selection: Set<Int>,
    onSelectionChange: (Set<Int>) -> Unit,
    onTileBounds: ((index: Int, rectInRoot: Rect) -> Unit)? = null,
    modifier: Modifier = Modifier,
    /** 滚动位置。由外层持有，翻页后可以复位到新页开头。 */
    scrollState: androidx.compose.foundation.ScrollState = rememberScrollState(),
    hasPrevious: Boolean = false,
    hasNext: Boolean = false,
    onPagePrevious: () -> Unit = {},
    onPageNext: () -> Unit = {},
    /** 长按触点的字符偏移；-1 不画标记。 */
    anchorOffset: Int = -1,
    anchorX: Float = -1f,
    anchorY: Float = -1f,
    closing: Boolean = false,
    /** 拖选状态上报：外层据此决定工具栏何时出现。 */
    onDraggingChange: (Boolean) -> Unit = {},
    /** 内容区可视高度（px）；0 表示无界（预览场景）。 */
    viewportHeightPx: Float = 0f,
    /**
     * 跳过**全部**入场动画，直接以最终态呈现。
     *
     * ## 为什么需要
     * 搜索结果页的下层，是由 SearchActivity 用同一套面板**重画**的。
     * 只关掉 PanelScaffold 的弹窗动画还不够 —— 面板内部还有两条独立的入场：
     *
     * 1. `burst`：词块逐个"炸开"，从 0.75 缩放 + 淡入，并按行列错峰；
     * 2. `squeeze` / `animMinRow`：挤压位移从 0 展开。
     *
     * 这两条不跳，用户就会看到"底下的选词窗又炸了一次"，
     * 而且词块由小变大会让整块面板看起来**上下拉扯、变大一点**。
     *
     * 置 true 时：burst 直接 1、挤压直接就位，一次动画都不播。
     */
    skipEnterAnimation: Boolean = false,
) {
    /*
     * ==================== 拖选边缘自动滚动 ====================
     *
     * 用户拖到内容最下方（或最上方）时，如果手指**按住不放**，
     * 内容应当自己继续滚动，让选区能一直延伸下去。
     *
     * ## 之前为什么做不到
     * 拖动循环里每帧都 `change.consume()`（必须消费，否则滚动容器会把手势抢走），
     * 于是 verticalScroll 完全收不到事件；而手指停住后不再产生新事件，
     * 也就永远没有滚动 —— 表现就是"拖到底就卡死"。
     *
     * ## 做法
     * 拖动中用 onDragPosition 把**手指位置**报上来；
     * 一旦进入上下边缘热区，就起一个循环协程持续 scrollBy，
     * 越靠近边缘滚得越快，松手（位置变 null）立刻停。
     */
    var dragY by remember { mutableStateOf<Float?>(null) }
    val edgeDensity = androidx.compose.ui.platform.LocalDensity.current
    /*
     * ================= 拖选边缘自动滚动 =================
     *
     * 用户反馈两个问题：
     * 1. 往下滚**太快、没有阻尼**，一下就冲到底；
     * 2. 往上拖能选中，但**界面不往上滚**。
     *
     * ## 问题 2 的根因（最关键）
     * dragY 是**相对手势节点**的坐标，而这个节点位于 verticalScroll 内部，
     * 高度等于整段内容。内容滚动后，它的坐标系也跟着"沉下去"了 ——
     * 于是"手指在可视区顶部"这件事，在节点坐标里表现为
     * "y 接近当前滚动值"，而不是"y 接近 0"。
     *
     * 之前直接用 `y < hotZone` 判断顶部热区，滚动过之后永远不成立，
     * 所以只能往下滚、不能往上滚。
     *
     * 修正：先减去当前滚动量，换算成**视口内坐标**，
     * 再用它判断上下热区。
     *
     * ## 问题 1 的修正
     * 速度和热区深度改成**二次缓入**：刚进热区时几乎不动，
     * 越贴近边缘越快，并且整体上限压低（最大约 12dp/帧），
     * 滚起来有"越推越快"的阻尼感，而不是一碰就冲。
     */
    val dragYState by rememberUpdatedState(dragY)
    val scrollStateRef by rememberUpdatedState(scrollState)
    val viewportRef by rememberUpdatedState(viewportHeightPx)
    val hotZonePx = with(edgeDensity) { 56.dp.toPx() }
    val minSpeedPx = with(edgeDensity) { 0.6.dp.toPx() }
    val maxSpeedPx = with(edgeDensity) { 12.dp.toPx() }
    /*
     * ## 只在拖动期间才轮询
     *
     * 旧实现是 `LaunchedEffect(Unit) { while (true) { delay(16) ... } }`：
     * 只要面板开着，就每 16ms 醒一次，**即使根本没在拖**。
     * 一屏面板挂几十秒就是上百次无意义唤醒，是可见的耗电来源。
     *
     * 现在 key 换成 dragY：只有拖动中（非 null）才进入循环，
     * 松手立刻退出。拖动之外完全不占 CPU。
     */
    LaunchedEffect(dragY) {
        if (dragY == null) return@LaunchedEffect
        var last = System.currentTimeMillis()
        while (true) {
            kotlinx.coroutines.delay(16)
            /* 松手了就退出循环，别空转。 */
            val rawY = dragYState ?: break
            val h = viewportRef
            if (h <= 0f) continue
            /* 换算成视口内坐标：手势节点坐标 - 当前滚动量。 */
            val yInViewport = rawY - scrollStateRef.value
            /* 深度：0=刚进热区，1=贴到边缘。正=下方，负=上方。 */
            val depth = when {
                yInViewport < hotZonePx -> -(1f - yInViewport / hotZonePx)
                yInViewport > h - hotZonePx -> 1f - (h - yInViewport) / hotZonePx
                else -> continue
            }
            if (depth <= -1.01f || depth >= 1.01f) continue
            val now = System.currentTimeMillis()
            val dt = (now - last).coerceIn(1L, 48L)
            last = now
            /*
             * 二次缓入：深度小时速度趋近于 0，深度大时才加速。
             * 这就是"阻尼感"的来源 —— 手指刚进边缘区不会猛跳。
             */
            val t = kotlin.math.abs(depth).coerceIn(0f, 1f)
            val eased = t * t
            val speed = minSpeedPx + (maxSpeedPx - minSpeedPx) * eased
            val dir = if (depth > 0f) 1f else -1f
            scrollStateRef.scrollBy(speed * (dt / 16f) * dir)
        }
    }

    val density = LocalDensity.current
    val densityScale = density.density

    /* 左右 28dp ≈ 77px，与图2 实测内容边距一致；
 * 上下 10dp 保持，因为背景框自己还有 22px 的上下留白。 */
    /*
     * ## 背景可以画到节点外面，不会被子节点边界裁掉
     *
     * 背景横向要左右各外扩 BG_EXTEND_X_PX（22px），
     * 也就是会用到负坐标。drawBehind 的绘制不被本节点裁剪，
     * 而这里左右各有 28dp（≈77px）的 padding，
     * 22px 的外扩完全落在 padding 区域里，不会被面板圆角裁掉。
     */
    /*
     * 滑到边界再继续滑 → 翻页。
     *
     * ## 判定条件为什么要这么严
     * 之前这套逻辑（ChipBoard 里）用的是两个独立 LaunchedEffect，
     * 翻页后内容变短、atBottom 立刻又为 true，一次滑动能连翻好几页。
     * 这里复用的是同一套修正思路，再加一条：**只有内容真的超过一屏**
     * （maxValue > 0）才允许翻页，否则短内容会无限自翻。
     *
     * 互斥 + 冷却 + 内容高度门槛，三者缺一都会“一滑翻好几页”。
     */
    var paging by remember { mutableStateOf(false) }
    val atBottom by remember(scrollState) {
        androidx.compose.runtime.derivedStateOf {
            val max = scrollState.maxValue
            max > 0 && scrollState.value >= max - 4
        }
    }
    val atTop by remember(scrollState) {
        androidx.compose.runtime.derivedStateOf { scrollState.value <= 4 }
    }
    /*
     * 必须**用户手指正在滑**才允许翻页。
     *
     * 这是"换页后立刻反向自翻"的唯一可靠堵点：
     * 换页会把滚动位置复位到 0，此时 atTop 瞬间为 true，
     * 而 hasPrevious 已经变成 true —— 若不看 isScrollInProgress，
     * 换页动作本身就会立刻再触发一次"上翻"，来回死循环。
     * 只认用户的真实滑动，复位引起的状态变化就不会误判。
     */
    LaunchedEffect(
        atBottom,
        atTop,
        hasNext,
        hasPrevious,
        scrollState.maxValue,
        scrollState.isScrollInProgress,
    ) {
        if (paging) return@LaunchedEffect
        if (!scrollState.isScrollInProgress) return@LaunchedEffect
        if (scrollState.maxValue <= 0) return@LaunchedEffect
        when {
            atBottom && hasNext -> {
                paging = true
                onPageNext()
                kotlinx.coroutines.delay(PANEL_PAGE_COOLDOWN_MS)
                paging = false
            }
            atTop && hasPrevious -> {
                paging = true
                onPagePrevious()
                kotlinx.coroutines.delay(PANEL_PAGE_COOLDOWN_MS)
                paging = false
            }
        }
    }

    /*
     * ## 上下内边距必须容得下挤压位移
     *
     * 用户报"挤压后最顶部和最底部的文字只显示一点点被截断"。
     *
     * 原因：外层是 `.verticalScroll()`，它**会裁剪**超出内容高度的部分。
     * 而这里原来只有 10dp 的上下内边距，挤压位移却有近 30dp ——
     * 首行往上顶、末行往下推，一超出 10dp 就被裁掉半截。
     *
     * 现在上下各留 32dp（略大于最大挤压位移 28dp），
     * 被顶开的行仍然完整落在内容区内，不会被裁。
     * 视觉上这点留白也正好给"撑开"留了呼吸感。
     */
    /*
     * 上下内边距 10dp → 40dp。
     *
     * 挤压时首末行被顶开，灰底随之外扩。实测挤压位移：
     * `(词块高 37dp + 上下留白 68px×2) × SqueezeFactor 0.46 ≈ 36.3dp`。
     * 原来只留 10dp，灰底必然顶到面板边框 ——
     * 用户说的"挤压后四角离浮窗四角太近"就是这个。
     *
     * 取 40dp：比位移 36.3dp 再富余约 4dp，
     * 保证**任何挤压状态下**灰底与面板圆角之间都还有一条可见的间隙。
     */
    BoxWithConstraints(modifier = modifier.padding(horizontal = 22.dp, vertical = 52.dp)) {
        val maxWidthPx = constraints.maxWidth.toFloat()
        val tileHeightPx = BoomSpec.TileHeight.value * densityScale
        val tileGapPx = BoomSpec.TileGap.value * densityScale
        val rowGapPx = BoomSpec.RowGap.value * densityScale
        val lineGapPx = BoomSpec.LineGap.value * densityScale
        val highlightCornerPx = BoomSpec.HighlightCorner.value * densityScale
        /*
         * 挤压位移 = 整行高亮框高 × SqueezeFactor。
         *
         * 底框高度已经包含上下留白，乘上 1.25 保证挤压量**明显高于框**，
         * 选中时上下两行被真正“顶开”，而不是只挪一点点。
         */
        val rowBoxHeightPx = tileHeightPx + SqueezePadPx * 2f
        val squeezeLiftPx = rowBoxHeightPx * BoomSpec.SqueezeFactor
        /*
         * 选区外框线宽。
         *
         * 1.5dp 在 520dpi 屏上只有 ~4px，蓝底上几乎看不见；
         * 取 2dp（约 5.5px）才有“框住了”的存在感，又不会盖掉字。
         */
        val highlightStrokePx = 2f * densityScale
        /*
         * 底框圆角**与浮窗保持一致**。
         *
         * 之前是 HighlightCorner(5dp) × 2 = 10dp，而面板圆角是 52dp，
         * 一块 10dp 小圆角的灰底压在 52dp 大圆角的卡片里，层次完全对不上 ——
         * 用户看到的就是"底框圆角比浮窗小很多"。
         *
         * 现在直接取面板圆角（devicePanelCorner），
         * 灰底的弧度跟着浮窗走，两块圆角内外呼应。
         * 取不到密度时退回原值，不会崩。
         */
        /*
         * 底框圆角固定 40dp。
         *
         * 之前跟浮窗圆角（52dp）走，但灰底比面板窄、又只在局部出现，
         * 52dp 在它身上显得过分圆、像个小胶囊。40dp 与面板形成
         * "外大内小"的层次，看起来更像是卡片里的一个内层区域。
         */
        val highlightFrameCornerPx = with(density) { BoomSelectionStyle.FrameCorner.toPx() }

        /*
         * 主题颜色在**组合期**读一次就好。
         *
         * BoomColors 的属性都是 @Composable get()，
         * 只能在 @Composable 作用域里取值；
         * drawBehind / pointerInput 的 lambda 不是组合作用域，
         * 直接写会编译失败。
         * 先在这里落成普通变量，后面引用就不会有问题。
         */
        val highlightColor = BoomColors.highlight
        val highlightFrameColor = BoomColors.highlightFrame
        val tileBgColor = BoomColors.tileBg
        val textNormalColor = BoomColors.textNormal
        val textSelectedColor = BoomColors.textSelected
        val textPunctColor = BoomColors.textPunct
        val tileBgPunctColor = BoomColors.tileBgPunct
        val tileBorderPunctColor = BoomColors.tileBorderPunct
        val rowHighlightColor = BoomColors.rowHighlight

        val measurer = rememberTextMeasurer()
        val textStyle = remember(textNormalColor) {
            TextStyle(
                color = textNormalColor,
                fontSize = BoomSpec.TextSize,
                fontWeight = FontWeight.Normal,
            )
        }

        /*
         * 量宽：用与渲染**完全相同**的 style 去量，量出来的宽才等于画出来的宽。
         * key 里必须带 maxWidthPx：面板宽度变了（旋转、分屏）要重排。
         */
        val layout = remember(tiles, maxWidthPx, textStyle, densityScale) {
            if (tiles.isEmpty() || maxWidthPx <= 0f) {
                BoomLayoutResult.Empty
            } else {
                val widths = FloatArray(tiles.size)
                val breaks = BooleanArray(tiles.size)
                tiles.forEachIndexed { i, tile ->
                    val measured = measurer.measure(
                        text = AnnotatedString(tile.text),
                        style = textStyle,
                        maxLines = 1,
                        softWrap = false,
                    )
                    widths[i] = tileWidthPx(
                        textWidth = measured.size.width.toFloat(),
                        isPunctuation = tile.isPunctuation,
                        density = densityScale,
                        maxWidthPx = maxWidthPx,
                    )
                    breaks[i] = tile.breakBefore
                }
                layoutBoomTiles(
                    widths = widths,
                    maxWidth = maxWidthPx,
                    tileHeight = tileHeightPx,
                    tileGap = tileGapPx,
                    rowGap = rowGapPx,
                    lineGap = lineGapPx,
                    breakBefore = breaks,
                )
            }
        }

        /* 目标高亮块（瞬时值，来自当前选中集合）。 */
        val runs = remember(layout, selection, tileHeightPx) {
            computeBoomRuns(
                layout = layout,
                selected = selection,
                tileHeight = tileHeightPx,
            )
        }

        /*
         * 选中行范围 → 行挤压位移。
         *
         * 选区上方的行整体上移、下方的行整体下移，中间留出"被顶开"的空间 ——
         * 这就是需求里的"分词撑开布局 / 文本炸开挤压"效果。
         * 位移只走 graphicsLayer/绘制偏移，**不改版式**，所以永远不会引发重新折行。
         */
        /*
         * 是否正在拖动选词。
         *
         * 拖动期间高亮块跟手（不走弹簧），底框与挤压则完全不出现。
         */
        var isDragging by remember { mutableStateOf(false) }

        /*
         * 「已提交」的选中集合：底框、挤压、背景矩形只认它。
         *
         * ## 为什么必须用 derivedStateOf，不能用 LaunchedEffect 同步
         * 上一版是 `LaunchedEffect(selection, isDragging) { if (!isDragging) committed = selection }`，
         * 结果正是用户报的"底框慢一拍、有时干脆不显示"：
         * 1. LaunchedEffect 要等这一帧**组合提交之后**才跑 → 底框永远比高亮晚一帧；
         * 2. 它靠 isDragging 翻转触发。快速点选 / 极短拖动时，
         *    selection 与 isDragging 可能在同一次重组里一起变，
         *    effect 没捕捉到那个瞬间，committed 就再也不会更新 → 底框彻底不出现。
         *
         * derivedStateOf 是**读时同步计算**的：同一帧就有正确值，不慢也不丢；
         * 且只在结果真变化时通知下游，不会重复重组。
         */
        /*
         * 拖动中 committed 一律为空 —— 底框、挤压、背景矩形全部不画。
         *
         * 为什么不是"回退到上一次的选区"：
         * 上一版是 `if (isDragging) lastSettled else selection`，
         * 但 isDragging 与第一次 onDragMove 的先后没有保证，
         * 第一帧仍可能带着旧选区 → 用户会在拖动刚开始时看到一块
         * 位置不对的灰底（截图里就是这样）。直接用空集，
         * "拖动中绝不出现底框"就是**结构性保证**，不依赖时序。
         */
        /*
         * ## 这里绝不能用 derivedStateOf
         *
         * 上一版是 `remember { derivedStateOf { if (isDragging) empty else selection } }`，
         * 结果正是用户报的"松手后没有炸开"：底框、整行灰底、挤压全都不出现。
         *
         * 原因：`remember { }` 的 lambda 只在**首次组合**时执行一次，
         * 里面读到的 `isDragging` / `selection` 是**那一刻捕获的常量**，
         * 之后的翻转（松手 → isDragging 变 false，selection 变非空）
         * 根本不会被重新求值 —— derivedStateOf 内部没有可观察的 State 依赖，
         * 它只会一直返回首次算出的空集。
         *
         * 直接在这里读 `isDragging` 与 `selection`（它们本身就是 State 对象），
         * 组合期读到哪个值就是哪个值，翻转时 Compose 自然会让这一层重组。
         */
        /*
         * ## 底框**跟手**变化
         *
         * 之前按用户的要求做成"冻结"：拖动期间底框停在松手前的位置，
         * 松手后才更新。用过一轮后确认这个手感不好 ——
         * 拖动时底框不动，只有蓝块跟着走，看不出"框到哪儿了"。
         *
         * 现在改回**实时跟随**：拖动中底框就随选区放大 / 缩小，
         * 松手只是把手势结束掉，底框早就到位了，不存在"松手才变"的跳变。
         *
         * 直接等于 selection 就行：选中集合本身就是拖动中实时更新的，
         * 底框、挤压、背景矩形都读它，天然跟手。
         */
        /*
         * ==================== 底框为什么要"延迟提交" ====================
         *
         * 用户报："底框由小变大时抽搐。"
         *
         * ## 根因：目标矩形每帧都在变，弹簧被反复重新瞄准
         *
         * 之前 `committed = selection`，而 selection 在**拖动过程中每帧更新**。
         * 于是 `bgRange` 每帧变化 → `LaunchedEffect(bgRange)` 每帧重启 →
         * `Animatable.animateTo` 每帧被新目标打断并重新开始。
         *
         * 弹簧被打断时速度**不会归零**，下一段又从当前速度朝新目标冲，
         * 一帧一帧累积下来就是明显的抖动（抽搐）。
         *
         * 手指拖得越快、选区变化越频繁，抖得越厉害 —— 与用户描述一致。
         *
         * ## 修法：拖动中底框**不重设目标**
         *
         * 拖动时冻结底框目标（只在松手/isDragging 变 false 时才更新），
         * 底框一次性平滑地滑到最终位置。
         * 视觉上：拖的时候文字跟随手指变选，松手后整块底框"落定" ——
         * 这本来就是原版的行为。
         */
        /*
         * 冻结用的快照：拖动中保持上一次的值，仅在非拖动时同步。
         */
        var frozenCommitted by remember { mutableStateOf<Set<Int>>(emptySet()) }
        if (!isDragging && frozenCommitted != selection) {
            frozenCommitted = selection
        }
        val committed: Set<Int> = if (isDragging) frozenCommitted else selection

        /*
         * 底框 / 挤压的范围：只由**已提交选区**直接算出。
         *
         * 拖动中 committed 是空集，所以上下行完全不动；
         * 松手后 committed 变成真实选区，整块灰底和行挤压才一起出现。
         *
         * 这里不套 `remember(committed) { }` 这类中间层：
         * 直接按 layout.boxes 一次算完，读到的就是本次组合的真实值。
         */
        val selectedRows: List<Int> = if (committed.isEmpty()) {
            emptyList()
        } else {
            committed.asSequence()
                .mapNotNull { idx -> layout.boxes.getOrNull(idx)?.row }
                .distinct()
                .sorted()
                .toList()
        }
        val minRow = selectedRows.firstOrNull() ?: -1
        val maxRow = selectedRows.lastOrNull() ?: -1

        /*
         * ## 「松手才出现底框和挤压」的显示态
         *
         * 用户要求：拖动选择的过程中**先不要**有底框和挤压动画，
         * 松手之后底框与挤压才出现。
         *
         * 原因很实在：拖动时如果整行灰底 + 上下行被顶开，
         * 手指下面的文字会随着选区扩大而不断移动 ——
         * 用户根本没法判断自己拖到了哪个字，越拖越乱。
         *
         * 做法：把"选中集合"拆成两个语义
         * 1. selection（真实选区）：拖动中就在变，**高亮块跟手**；
         * 2. committed（已提交）：只在**松手 / 点击**时更新，
         *    整行灰底、挤压位移、背景矩形都只认它。
         * 纯逻辑、不额外画东西，两者始终由同一个手势驱动，不会不同步。
         */
        /*
         * 挤压进度：0=没挤压，1=完全顶开。用弹簧驱动，跨行时逐行联动。
         *
         * key 用 committed（而不是 selection）：拖动过程中不触发挤压，
         * 松手那一刻 committed 才变，弹簧从这里开始跑。
         */
        /*
         * 用普通数组持有（不参与组合）：它只是 effect 之间的状态标记，
         * 不需要驱动 UI，写成 State 反而会多一次重组。
         */
        val hadSelectionRef = remember { booleanArrayOf(false) }
        val squeeze = remember {
            Animatable(
                if (skipEnterAnimation && selection.isNotEmpty()) 1f else 0f,
            )
        }
        /*
         * 挤压的展开与回收**用不同的弹簧**。
         *
         * 旧实现开和关都是 BoomSqueezeSpring（刚度 420、阻尼 0.78）：
         * 展开够有力，但取消选中时同样"弹"地一下就复位，
         * 上下行瞬间跳回、没有任何缓冲 —— 用户说的"底框消失时太生硬"。
         *
         * 现在分开：
         * - 展开 → BoomSqueezeSpring（快、带一点回弹，有力度）；
         * - 回收 → BoomUnsqueezeSpring（慢、高阻尼，缓缓滑回原位）。
         */
        LaunchedEffect(committed.isEmpty(), isDragging) {
            if (committed.isEmpty()) {
                /* 全部取消：用较长的淡出曲线，所有行同步归位。 */
                squeeze.animateTo(0f, BoomClearTween)
            } else if (isDragging && squeeze.value < 0.01f) {
                /*
                 * 拖动中首次出现选区：用跟手弹簧快速展开，**不做 snap**。
                 *
                 * 之前这里是 snapTo(1f)，于是拖选起始那一下行挤压是硬跳的。
                 * 换成刚度 900 的弹簧后，几十毫秒内就能到位（手感依旧跟手），
                 * 但过程是连续的，能看到上下行"让开"的那一下。
                 */
                squeeze.animateTo(1f, BoomDragFollowSpring)
            } else {
                squeeze.animateTo(1f, BoomSqueezeSpring)
            }
        }

        /*
         * ## 选区**边界**也要插值，否则增删行时动画直接跳变
         *
         * squeeze 只是 0/1 总开关，回答"有没有选区"。
         * 真正决定"哪些行被顶开"的是 minRow / maxRow 两个边界行号。
         *
         * 底框从"选 2 行"变成"选 5 行"时，committed 始终非空，
         * isEmpty() 不变 → squeeze 不重跑；而 minRow/maxRow 是整数、
         * 瞬间跳到新值 → 中间几行直接就位，毫无过渡。
         * 这就是用户说的"底框增大减小时外面文字直接恢复、没有丝滑动画"。
         *
         * 现在把边界也做成浮点动画，行位移在插值中连续变化，
         * 行被逐格推开 / 收拢。
         */
        val animMinRow = remember { Animatable(minRow.toFloat()) }
        val animMaxRow = remember { Animatable(maxRow.toFloat()) }
        /*
         * 上一帧是否已经有选区。
         *
         * 用来区分两种完全不同的场景：
         * - **从无到有**（第一次松手炸开）→ 底框与选中文本**不做动画**，
         *   直接出现在最终位置。用户要求"第一次炸开不需要有动画"，
         *   因为那时注意力在"选中了哪些字"，再叠一层生长动画反而拖沓；
         * - **有选区再增减**（往外拖新增 / 往内拖减少）→ 走弹簧过渡，
         *   外面那些行被逐格推开 / 收拢，这才是需要丝滑的地方。
         */
        LaunchedEffect(minRow, maxRow, isDragging) {
            if (minRow < 0 || maxRow < 0) {
                /*
                 * ## 全部取消时，边界**保持不动**
                 *
                 * 旧实现在这里把 animMinRow / animMaxRow 都 animateTo(-1)。
                 * 但 boomRowShift 里有个前置判断："任一为负就直接返回 0" ——
                 * 于是两个边界刚一开始动，所有行的位移**当场归零**，
                 * 边界动画白跑，行是瞬间弹回原位的。
                 *
                 * 同时 squeeze 也在独立地往 0 走，两条动画速度不同，
                 * 叠在一起就是一跳一跳的（用户说的"一顿一顿"）。
                 *
                 * 现在：清空时**边界保持最后一次的有效值**，
                 * 只让 squeeze 一条曲线从 1 平滑降到 0 ——
                 * 位移量 = boomRowShift(...) × squeezeP × lift，
                 * squeezeP 连续变化，所有行就跟着连续归位，
                 * 只有一条动画在跑，自然丝滑。
                 */
                hadSelectionRef[0] = false
                return@LaunchedEffect
            }
            if (!hadSelectionRef[0]) {
                /* 第一次出现：瞬间到位，不播动画。 */
                hadSelectionRef[0] = true
                animMinRow.snapTo(minRow.toFloat())
                animMaxRow.snapTo(maxRow.toFloat())
                return@LaunchedEffect
            }
            /*
             * ## 拖动中**也要有动画**，只是更快
             *
             * 上一版拖动时直接 snapTo，结果就是你看到的现象：
             * 拖选增删时框和挤压都是硬跳，一点过渡都没有；
             * 松手后同样没有 —— 因为拖动中已经贴到终点了，没有东西可插值。
             *
             * 正确做法是"跟手"和"有动画"同时满足：
             * 拖动中使用一个**刚度很高**的弹簧（BoomDragFollowSpring），
             * 它收敛极快（几乎贴着手指走），但仍然是连续插值 ——
             * 于是既有跟手感，又有完整的过渡。
             *
             * 松手后换回常规弹簧，把最后那点余量柔和收圆。
             */
            val spec = if (isDragging) BoomDragFollowSpring else BoomBoundarySpring
            coroutineScope {
                launch { animMinRow.animateTo(minRow.toFloat(), spec) }
                launch { animMaxRow.animateTo(maxRow.toFloat(), spec) }
            }
        }
        val shiftMinRow = animMinRow.value
        val shiftMaxRow = animMaxRow.value

        /*
         * 底框的纵向范围：**直接由选中词块的真实坐标算**。
         *
         * ## 为什么不再用 rowTops 数组
         * 旧实现预建一个长度 = rowCount 的数组，默认全填 0，
         * 再按 `boxes.forEach { arr[it.row] = it.top }` 覆盖。
         * 这有两个致命问题：
         * 1. 某行若没有词块（空行、或 rowCount 比实际行数大），
         *    该位置就是 **0** —— 底框下沿算到 0，整块灰底被拉到顶部，
         *    就是用户截图里"灰底跑到了上面去"；
         * 2. 数组按下标覆盖，同一行多个词块反复写同一个位置，
         *    最后留下的是**最后一个**词块的 top，不一定是行的真实上沿。
         *
         * 现在改成从"已提交选区的实际词块"里取最小 top / 最大 bottom，
         * 不依赖任何预建数组，范围永远贴合文字。
         */
        val bgRange = remember(committed, layout, rowBoxHeightPx) {
            if (committed.isEmpty()) {
                null
            } else {
                var top = Float.MAX_VALUE
                var bottom = -Float.MAX_VALUE
                committed.forEach { idx ->
                    val b = layout.boxes.getOrNull(idx) ?: return@forEach
                    if (b.top < top) top = b.top
                    if (b.bottom > bottom) bottom = b.bottom
                }
                if (top == Float.MAX_VALUE) null else top to bottom
            }
        }

        /*
         * 整块背景的上下沿动画。
         *
         * 只对 top/bottom 做弹簧插值：横向上背景永远是满宽，
         * 所以“三行→两行”的收缩表现为**下沿向上滑动**，
         * 这正是用户要的“丝滑缩小”。
         */
        val bgAnim = remember { BoomBgAnim() }

        /*
         * 叉号当前是否可见（供**手势 lambda** 实时读取）。
         *
         * ## 为什么必须用 State 而不是直接读 selection/bgRange
         *
         * 手势挂在 `Modifier.pointerInput(Unit) { ... }` 上，**Unit 作 key 意味着
         * 这个 block 只执行一次**，里面 lambda 捕获的是**首次组合时**的值。
         * 首次组合时 `selection` 是空集、`bgRange` 是 null ——
         * 于是叉号判定永远返回 false，点击继续落到词块命中上，
         * 表现就是"点叉号变成选中上面/下面那个词"。
         *
         * State 每次读的都是最新值，才能拿到"用户点下去那一刻"的真实状态。
         */
        val clearCrossEnabled = remember { mutableStateOf(false) }
        androidx.compose.runtime.SideEffect {
            clearCrossEnabled.value = bgRange != null && selection.isNotEmpty()
        }
        /*
         * 背景动画**只负责行范围变化**（首行/末行变了就滑过去）。
         *
         * ## 为什么不能把 squeeze 也快照进来
         *
         * 旧写法在 effect 里读 `squeeze.value` 算出目标矩形。
         * 但挤压是逐帧动画，effect 只在 key 变化时跑一次 ——
         * 于是背景拿到的是一帧的“半挤压”位置，
         * 之后文字继续被顶开、背景却停在原地，
         * 表现出来就是用户说的“背景乱飘、跟文字对不上”。
         *
         * 现在背景只动画**不含挤压**的基准矩形，
         * 挤压位移在 drawBehind 里用当前 squeeze 值实时叠加，
         * 两者永远同步。
         */
        /*
         * ## key 必须用 committed，不能用 runs
         *
         * runs 是**实时选区**算出来的高亮块，拖动时每帧都在变。
         * 用它当 key，等于每帧都让底框动画重新出发去追新目标 ——
         * 结果就是用户看到的：底框要么慢一拍、要么干脆停在半路不显示，
         * 灰底和蓝块对不上、盖不住选中的那几个字。
         *
         * 改成 committed（松手/点击才变）之后，底框只在真正"确定"时动一次，
         * 动画自然、位置准确。
         */
        LaunchedEffect(bgRange, isDragging) {
            val range = bgRange
            val target = if (range == null) {
                null
            } else {
                /* 上下各留 SqueezePadPx，让灰底把整行"托"起来。 */
                BoomBox(
                    left = 0f,
                    top = range.first - SqueezePadPx,
                    right = 0f,
                    bottom = range.second + SqueezePadPx,
                )
            }
            if (target != null) {
                /*
                 * 拖动中用跟手弹簧（快，但仍插值），松手后用常规弹簧。
                 * 与选区边界保持同一档，框和行才不会"一个跟手一个拖后"。
                 */
                bgAnim.animateTo(
                    target,
                    if (isDragging) BoomDragFollowSpring else BoomHighlightSpring,
                )
            } else {
                /*
                 * 没有选中 → 底框必须**收掉**。
                 *
                 * 旧实现这里直接跳过，于是 bgAnim 一直停在最后一次的位置：
                 * 用户取消选中后，屏幕上还留着一块淡淡的灰底，
                 * 看着像"选区没清干净"，而且下一次点选时它从旧位置滑过来，
                 * 视觉上是"底框从别处飞过来" —— 这就是"显示不及时"的另一半原因。
                 */
                /*
                 * 底框收起用与挤压回收**同一档**的软弹簧。
                 * 两者若不同步，会出现"灰底先消失、文字后归位"的割裂感。
                 */
                bgAnim.collapse(BoomUnsqueezeSpring)
            }
        }


        /*
         * 炸开入场：词块从中心向外"铺开"。
         *
         * ## 相比旧版做了什么
         * 1. **时长按词块数量自适应**：整页只有十几个词时 320ms 显得拖沓，
         *    上百个词时又来不及铺满。按数量在 240~420ms 之间取值；
         * 2. **换成弹簧而不是线性 tween**：tween 是匀速淡入，
         *    看久了像"整体一起亮"，没有"炸"的力度；
         *    弹簧带轻微过冲，落位那一下更利落；
         * 3. 错峰节奏由词块位置决定（见下方的 delayFactor），
         *    从触点附近向外扩散，而不是机械地按 array 下标排队。
         */
        /*
         * burst 的初始值：跳过入场时直接给 1（最终态），
         * 否则从 0 开始播"炸开"。用 tiles.size 作 key 是为了翻页后重播。
         */
        val burst = remember(tiles.size) {
            Animatable(if (skipEnterAnimation) 1f else 0f)
        }
        LaunchedEffect(tiles.size) {
            if (skipEnterAnimation) {
                /* 已经是最终态：不要再弹一次，也不要错峰。 */
                burst.snapTo(1f)
                return@LaunchedEffect
            }
            burst.snapTo(0f)
            /*
             * 炸开时长也收进统一节奏：280~360ms（原来 240~420，跨度太大，
             * 词多时明显比别的动作慢一拍）。缓动与全局 tween 共用同一个曲线。
             */
            val durationMs = (280 + tiles.size * 2).coerceIn(280, 360)
            burst.animateTo(
                1f,
                tween(durationMillis = durationMs, easing = FastOutSlowInEasing),
            )
        }

        /*
         * 点击回弹：记录"刚被点到的词块"，让它在 120ms 内弹一下。
         *
         * 用 Animatable 字典而不是给每个词块都建一个 ——
         * 一屏几十个词块，每个都建动画对象会白占内存。
         */
        val tapBounce = remember { mutableMapOf<Int, Animatable<Float, *>>() }
        var tapBounceVersion by remember { mutableStateOf(0) }

        /*
         * 动画对象表：key = (行, 段序)。普通 Map + 版本号，不用 mutableStateMapOf。
         */
        val runAnims = remember(layout) { mutableMapOf<BoomRunKey, BoomRunAnim>() }
        var animVersion by remember(layout) { mutableStateOf(0) }

        /*
         * 高亮块的收敛方式取决于是否正在拖动：
         * - 拖动中 → **瞬时贴合**（跟手）；
         * - 非拖动 → 弹簧收敛（点击选中/取消时的回弹感）。
         *
         * key 里必须带 dragging：松手那一刻要重新跑一次，
         * 否则停在“瞬时贴合”模式，尾巴上少了那下回弹。
         */
        LaunchedEffect(runs, isDragging) {
            val keys = LinkedHashSet<BoomRunKey>()
            keys += runAnims.keys
            keys += runs.keys
            val jobs = keys.map { key ->
                val target = runs[key]
                /*
                 * ## 新出现的蓝块要「从中心长出来」
                 *
                 * 旧实现用 `left = target.left …` 作为初始值 ——
                 * 也就是说新块第一帧就已经是最终尺寸，
                 * 之后的弹簧根本没东西可插值，看起来就是"啪"地出现。
                 * 用户要求的"选择文本后文本框变大加过渡动画"缺的就是这一步。
                 *
                 * 现在改成：初始矩形是目标矩形的**中心点**（宽高为 0），
                 * alpha 从 0 起，随后的弹簧把它从一点展开到完整大小，
                 * 视觉上就是选中块从字的位置"绽放"开。
                 */
                /*
                 * 首次炸开（还没有任何已存在的块）→ 直接给最终矩形，
                 * 遵守"第一次不需要动画"的要求；
                 * 已有选区、这次是新增块 → 从中心点展开，给生长过渡。
                 */
                /*
                 * 用 hadSelectionRef（与边界动画同一来源）判断"是不是首次"：
                 * 拖动中 runAnims 可能被清空重建，用 isEmpty() 会误判成首次，
                 * 导致拖选时新块又变成瞬间出现、没有生长过程。
                 */
                val firstBurst = !hadSelectionRef[0] && runAnims.isEmpty()
                val seed = target?.let { t ->
                    if (firstBurst) {
                        t
                    } else {
                        val cx = (t.left + t.right) / 2f
                        val cy = (t.top + t.bottom) / 2f
                        Rect(cx, cy, cx, cy)
                    }
                }
                val anim = runAnims[key] ?: BoomRunAnim(
                    left = seed?.left ?: 0f,
                    top = seed?.top ?: 0f,
                    right = seed?.right ?: 0f,
                    bottom = seed?.bottom ?: 0f,
                    alpha = if (firstBurst) 1f else 0f,
                ).also { runAnims[key] = it }
                Triple(key, target, anim)
            }
            animVersion++
            coroutineScope {
                jobs.forEach { (key, target, anim) ->
                    launch {
                        /*
                         * ## 拖动中也要有过渡，只是更快
                         *
                         * 旧实现拖动时直接 snapTo —— 蓝块硬跳，没有任何动画，
                         * 这正是"拖选增删时看不到动画"的直接原因。
                         *
                         * 现在拖动/松手都走 animateTo，区别只在弹簧档位：
                         * - 拖动中 BoomDragFollowSpring：收敛极快，几乎跟手，
                         *   但仍然是连续插值，肉眼能看到块在"长出来/收回去"；
                         * - 松手后 BoomHighlightSpring：常规速度，尾巴上收圆。
                         *
                         * 目标消失（取消选中）仍然只做 alpha 淡出、不做缩放，
                         * 否则会先缩一下才没，观感像拖不动。
                         */
                        if (target != null) {
                            anim.animateTo(
                                target,
                                if (isDragging) BoomDragFollowSpring else BoomHighlightSpring,
                            )
                        } else if (isDragging) {
                            /* 拖动中取消：直接淡掉，不留缩小的中间态。 */
                            anim.alpha.snapTo(0f)
                            runAnims.remove(key)
                            animVersion++
                        } else {
                            anim.animateTo(null, BoomHighlightSpring)
                        }
                    }
                }
            }
            runAnims.entries.removeAll { (key, anim) -> key !in runs && anim.isGone }
            animVersion++
        }

        /*
         * 按行分组的词块索引：拖动时每帧做命中测试要用。
         * 用 remember(layout) 缓存，避免每帧重建。
         */
        val currentBoxes by rememberUpdatedState(layout.boxes)
        val currentSelection by rememberUpdatedState(selection)
        val currentOnChange by rememberUpdatedState(onSelectionChange)
        val currentMinRow by rememberUpdatedState(minRow)
        val currentMaxRow by rememberUpdatedState(maxRow)
        /*
         * 命中测试必须与**画面**用同一套浮点边界。
         * 若用整数 minRow/maxRow，行位移在动画过程中会和实际绘制的位置对不上，
         * "拖动定位偏"就会在过渡动画期间重新出现。
         */
        val currentShiftMin by rememberUpdatedState(shiftMinRow)
        val currentShiftMax by rememberUpdatedState(shiftMaxRow)
        val tapScope = androidx.compose.runtime.rememberCoroutineScope()
        /*
         * 拖动起手瞬间的选区快照。
         *
         * 拖动过程中每一帧都从它重算，而不是基于上一帧叠加 ——
         * 这样手指往回拖时区间缩小，刚选上的词会自然撤回，
         * 实现用户要的"拖动后不松手往回拖取消选择"。
         */
        var dragBase by remember { mutableStateOf<Set<Int>>(emptySet()) }

        /*
         * 外层可触摸 padding（px），手势坐标需要减掉它才回到内容坐标系。
         * 与 .padding(vertical = squeezeLiftPx) 是同一个数。
         */
        val touchPadPx = squeezeLiftPx

        /*
         * ## 本节点在根坐标中的位置
         *
         * 原点标记要落在"用户实际长按的那个点"上，而 anchorX/anchorY 是
         * **窗口坐标**（浮层全屏窗口）。要把它换算成**本层坐标**，
         * 必须知道本节点自己的位置 —— 中间隔着：
         * - 面板居中偏移（面板 94%×76%，四周留白）；
         * - 标题栏与翻页提示；
         * - BoomSplitPanel 自身的 padding(22dp, 52dp)。
         *
         * ## 为什么不能用 TextPanel 的 contentOrigin
         * contentOrigin 是**内容框**的原点，而本节点在它内部还偏移了
         * 22dp 横向、52dp 纵向。用它换算会整体偏左上 ——
         * 正是用户看到的"圆点只出现在中间一块、不跟随长按位置"。
         *
         * 只有本节点自己的 positionInRoot 才是精确基准。
         */
        var selfOrigin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }


        /*
         * ## 外层再包一层：扩大**触摸区域**，让被挤压顶开的行能收到事件
         *
         * 这是用户反复报的"最顶/最底那行点了完全没反应"的**真正根因**。
         *
         * Compose 的命中测试以**节点边界**为限。而词块是通过
         * graphicsLayer.translationY 做挤压位移的：
         * - 选区上方的行**上移**最多 squeezeLiftPx（约 42dp）；
         * - 下方的行**下移**同样量。
         * 两者都会把首/末行推到 Box 的边界之外 ——
         * **画得出来，但触摸事件进不来**，于是点击被整个丢弃。
         *
         * 修法：在外层套一个带垂直 padding 的容器，
         * 让内层手势节点的父边界比文字高出一圈，
         * 被顶开的行仍然落在祖先节点内，事件因此可达。
         *
         * 注意顺序：padding 在外、内容在内，
         * 保证**内容区高度仍是 layout.height**（不影响版式与滚动），
         * 只是把它外面多包了一圈可触摸的空白。
         */
        /*
         * ## 手势挂在这一层（不是内层）
         *
         * 这是"最顶/最底那行点不动"的**最终解法**。
         *
         * 内层 Box 高度严格等于 layout.height，被挤压顶开的行落在它之外；
         * Compose 的命中测试以节点边界为限，挂在内层的 pointerInput
         * 因此**收不到那些行的事件** —— 表现为点了完全没反应。
         *
         * 外层多了一圈 padding(vertical = squeezeLiftPx)，
         * 边界正好把顶开的行包住，所以手势必须挂在这里。
         *
         * 代价：拿到的 y 相对外层顶部，比内容坐标多了上方那份 padding，
         * 因此 hitTest 里要减 touchPadPx（见下方）。
         */
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = with(density) { squeezeLiftPx.toDp() })
                .onGloballyPositioned { selfOrigin = it.positionInRoot() }

                .pointerInput(Unit) {
                    awaitBoomGestures(
                        /*
                         * ## 手势坐标要减掉外层的可触摸 padding
                         *
                         * 为了让被挤压顶开的首/末行能收到事件，
                         * 手势节点外面又包了一层 `.padding(vertical = squeezeLiftPx)`。
                         * pointerInput 拿到的是相对**手势节点顶部**的坐标，
                         * 而内容从 padding 之后开始 ——
                         * 不减这一份，命中会整体偏下一份 squeezeLiftPx。
                         */
                        hitTest = { x, y ->
                            /*
                             * ## 命中测试必须用**视觉坐标**，不是版式坐标
                             *
                             * 这是"拖动/点击的位置和实际选中不一致、总是偏下"的根因。
                             *
                             * 挤压时每个词块都通过 graphicsLayer.translationY
                             * 做了绘制位移：选区上方的行上移、下方的行下移
                             * （位移量最大约 42dp）。
                             * 而 layout.boxes 里存的是**未位移**的版式坐标。
                             *
                             * 两者一错位，用户按眼睛看到的位置去点，
                             * 命中的却是原坐标里更靠上的那一行 ——
                             * 表现就是"我点的在下面，选中的却在上面"。
                             *
                             * 所以这里把当前挤压位移叠加进去，用**用户真正看到的
                             * 位置**做命中测试，点哪儿就选哪儿。
                             */
                            val sq = squeeze.value * squeezeLiftPx
                            /*
                             * ## 不要在这里减 padding
                             *
                             * `pointerInput` 挂在 `.padding(...)` **之后**，
                             * 也就是内层节点上 —— 它拿到的 position
                             * 已经是**内容坐标系**（padding 已经被排除在外）。
                             *
                             * 上一版在这里又减了一次 squeezeLiftPx，
                             * 结果命中整体偏上约一个词块的高度：
                             * 点击下方针到了上一行，用户看到的是
                             * "点击位置往上漂移一个文本"。
                             */
                            /*
                             * ## 不要再减 touchPadPx
                             *
                             * pointerInput 挂在内层 Box 上（外层是
                             * `.padding(vertical = squeezeLiftPx)` 的容器），
                             * 所以它拿到的 position **已经是内层内容坐标**，
                             * padding 早已被 Compose 排除。
                             *
                             * 之前在这里又减一次，等于把命中整体上移一行 ——
                             * 用户报的"点第二行、却触发最后一行／要在下方点才有反应"
                             * 就是这个双重偏移造成的。
                             */
                            boomHitTestFast(
                                boxes = currentBoxes,
                                x = x,
                                y = y - touchPadPx,
                                tileHeight = tileHeightPx,
                                shiftOf = { row ->
                                    boomRowShift(row, currentShiftMin, currentShiftMax) * sq
                                },
                            )
                        },
                        nearestHit = { x, y ->
                            /* 与 hitTest 保持同一坐标系（见上方说明）。 */
                            val sq2 = squeeze.value * squeezeLiftPx
                            /* 与 hitTest 保持同一坐标系（见上）。 */
                            boomNearestTile(
                                boxes = currentBoxes,
                                x = x,
                                y = y - touchPadPx,
                                shiftOf = { row ->
                                    boomRowShift(row, currentShiftMin, currentShiftMax) * sq2
                                },
                            )
                        },
                        currentSelection = { currentSelection },
                        onTap = { index ->
                            val cur = currentSelection
                            /* 点击回弹：先放大再弹回，给"这一下点到了"的即时反馈。 */
                            val anim = Animatable(1f)
                            tapBounce[index] = anim
                            tapBounceVersion++
                            tapScope.launch {
                                anim.animateTo(1.14f, tween(FADE_IN_MS))
                                anim.animateTo(1f, BoomTapSpring)
                            }
                            currentOnChange(if (index in cur) cur - index else cur + index)
                        },
                        onDragStart = { anchor, deselect ->
                            isDragging = true
                            onDraggingChange(true)
                            /*
                             * 记下**按下瞬间**的选区，整个拖动都以它为底重算。
                             *
                             * 这是"回拖能取消"的关键：每帧都从快照重算，
                             * 区间缩短时那几个词自然回到原状。
                             * 若基于上一帧结果叠加，回拖只会越选越多。
                             */
                            dragBase = currentSelection
                            applyBoomLaneFromBase(
                                from = anchor,
                                to = anchor,
                                deselect = deselect,
                                base = dragBase,
                                onChange = currentOnChange,
                            )
                        },
                        onDragMove = { anchor, hit, deselect ->
                            applyBoomLaneFromBase(
                                from = anchor,
                                to = hit,
                                deselect = deselect,
                                base = dragBase,
                                onChange = currentOnChange,
                            )
                        },
                        onDragEnd = {
                            /* 松手：复位拖动状态。底框在拖动中已经跟手到位，这里无需补动作。 */
                            isDragging = false
                            onDraggingChange(false)
                        },
                        /* 把手指出来的位置喂给边缘自动滚动。 */
                        onDragPosition = { dragY = it?.y },
                        /*
                         * 下沿叉号命中：坐标换算与 hitTest 完全一致
                         * （手势层 y 比内容坐标多一份 touchPadPx，所以这里也减掉）。
                         * 半径 = 视觉半径 + slop，手指不用点得特别准。
                         */
                        clearHitTest = { x, y ->
                            /*
                             * 这里读的必须是**实时**状态：
                             * `clearCrossEnabled` 是 State，`bgAnim.bottom.value` 也是 State，
                             * `currentSelection` 是 rememberUpdatedState 的委托（读它 = 读最新选区）——
                             * 三者都不会被 pointerInput(Unit) 的一次性捕获冻住。
                             */
                            if (!clearCrossEnabled.value || currentSelection.isEmpty()) {
                                false
                            } else {
                                val radiusPx = with(density) { ClearSelectionCrossRadius.toPx() }
                                val slopPx = with(density) { CLEAR_CROSS_HIT_SLOP_DP.dp.toPx() }
                                val cx = maxWidthPx / 2f
                                val cy = bgAnim.bottom.value
                                val dx = x - cx
                                /* 手势层 y 比内容坐标多一份 touchPadPx（与 hitTest 同一换算）。 */
                                val dy = (y - touchPadPx) - cy
                                val hit = dx * dx + dy * dy <= (radiusPx + slopPx) * (radiusPx + slopPx)
                                /*
                                 * 近距离未命中时留一条证据：万一下次还点不到，
                                 * 日志里能直接看出是"坐标偏了"还是"根本没进判定"。
                                 */
                                if (!hit && dx * dx + dy * dy <= (radiusPx * 3f) * (radiusPx * 3f)) {
                                    BoomLog.d(
                                        "SplitPanel",
                                        "clear cross near-miss x=$x y=$y cx=$cx cy=$cy r=${radiusPx + slopPx}",
                                    )
                                }
                                hit
                            }
                        },
                        onClearSelection = {
                            BoomLog.i("SplitPanel", "clear selection via bottom cross")
                            onSelectionChange(emptySet())
                        },
                    )
                },
        ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                /*
                 * ## 高度严格等于文字高度
                 *
                 * 挤压位移只走绘制层（graphicsLayer），不参与布局 ——
                 * 一旦让布局高度跟着变，滚动范围、居中基准、触摸区域
                 * 会同时被改坏（历史上试过两次，都退回来了）。
                 *
                 * 由此带来的副作用：被顶到节点外的首/末行收不到触摸。
                 * 这个问题的解法**不在这里**，而在手势入口：
                 * 见 BoomSplitPanel 里包住 verticalScroll 的触摸扩展。
                 */
                /*
                 * 上下各加一份挤压余量（padding），让被顶开的行仍在节点内。
                 *
                 * 这是"首末行点不中"的正解：
                 * ## 顺序必须是先 padding 后 height
                 *
                 * Compose 的 modifier 从外到内包裹，两种顺序差别很大：
                 * - `.padding(P).height(H)` → 外框高 H + 2P，**内容区高 H**；
                 * - `.height(H).padding(P)` → 外框高 H，内容区高 H - 2P。
                 *
                 * 必须用前者：内容区要完整等于 H，否则词块按 layout.height
                 * 排版却只有 H - 2P 的空间，底部的行会被裁掉。
                 *
                 * 外框因此比内容高 2P，那圈空间正好包住被挤压顶开的首/末行，
                 * 让它们仍在节点内、触摸可达。
                 *
                 * 命中侧补偿：内容原点相对节点顶部 = P，
                 * 所以 (y - P) 才换算回内容坐标，见 hitPadPx。
                 */
                .padding(vertical = with(density) { squeezeLiftPx.toDp() })
                .height(with(density) { layout.height.toDp() })
                /*
                 * 高亮必须画在**词块之下**。
                 *
                 * drawBehind 的内容位于本节点背景之后、子节点之前，
                 * 正好是「盖住面板底、又不盖住文字」的层级。
                 *
                 * ## 画法：以选中集合为准，动画只做加强
                 * 之前是“遍历动画表才画”，于是只要动画表因任何原因
                 * 没跟上（布局 key 变了、LaunchedEffect 还没跑、alpha 还在 0），
                 * 就一片蓝都看不到。现在改成：
                 * 1. 目标矩形（runs）是唯一依据，**它存在就一定画**；
                 * 2. 动画表只负责提供“过渡中的插值矩形”；
                 * 3. 动画还未建好时，直接用目标矩形，不留空窗。
                 *
                 * 这样“点了却没蓝框”这类问题在物理上就不可能发生。
                 */
                .drawBehind {
                    val burstP = burst.value
                    val squeezeP = squeeze.value
                    /*
                     * 下沿叉号的可见性与尺寸。
                     *
                     * 只在**有选中**且背景框存在时画：取消选中后它自动消失，
                     * 不会长期挂在面板上。
                     */
                    val clearCrossVisible = bgRange != null && selection.isNotEmpty()
                    val clearCrossRadiusPx = with(density) { ClearSelectionCrossRadius.toPx() }

                    /*
                     * ① **整行高亮底**（最底层）。
                     *
                     * 只要该行有任意一个词块被选中，
                     * 就把这一行**从左到右铺满**一层半透明灰底。
                     *
                     * 这是 Novatext / 原版的做法：
                     * 高亮是“整行被框住”，
                     * 而不是“只把选中的几个字圈起来”。
                     * 用液态矩形而不是描边，远看也能一眼认出选区在哪一行。
                     */
                    val rowBoxH = rowBoxHeightPx
                    /*
                     * ## 千万不要用 copy(alpha = …) 覆盖半透明底色
                     *
                     * rowHighlightColor 的透明度就写在它自己的 alpha
                     * 通道里（浅色 `0x1F000000` = 12% 黑）。
                     * `copy(alpha = burstP)` 会把这个通道**直接替换**成 burstP，
                     * 而 burstP 入场结束后是 1.0 ——
                     * 于是 12% 的淡灰变成了**不透明纯黑条**，
                     * 就是截图里那一根黑框。
                     *
                     * 这里改成“乘”：保留原有透明度，
                     * 只用入场进度把它从 0 拉到满。
                     */
                    /*
                     * (1) 选区整块背景：从最小选中行贯通到最大选中行。
                     *
                     * 用户明确要求的三点：
                     * - 不是每行一条，而是**一整块**灰底；
                     * - 中间没选中的行也要被这块背景覆盖；
                     * - 取消首行时必须**平滑收缩**到剩下的行，不能闪。
                     *
                     * 收缩由 bgAnim 的矩形弹簧实现：目标矩形一变，
                     * 上下沿就弹性插值过去，肉眼能看到一条边在滑动。
                     */
                    /*
                     * 直接用 bgAnim 的插值结果画。
                     *
                     * 旧实现在这里**又算了一遍**目标矩形（boomSelectionBgBox），
                     * 只把结果当"有没有选区"的判断用（`?.let { _ ->`），
                     * 真正画的是 bgAnim.top/bottom。也就是说：
                     * 判断用的矩形和实际画的矩形来自两条不同的计算路径，
                     * 一旦两者对不上（数组空行填 0、行号越界），
                     * 就会出现"该画的时候不画 / 画出来的位置是错的"。
                     * 现在判断和绘制统一到同一个 bgRange，只有一条路径。
                     */
                    if (bgRange != null) {
                        /*
                         * 挤压位移实时叠加。
                         *
                         * 选区内的行（含被覆盖的中间行）统一用 -0.35 的位移，
                         * 所以背景上下沿的位移量**相同**，
                         * 直接对两条边叠加同一个值即可，不会把矩形拉变形。
                         */
                        val bgShift = boomRowShift(
                            minRow, shiftMinRow, shiftMaxRow
                        ) * squeezeP * squeezeLiftPx
                        val bgTop = bgAnim.top.value + bgShift
                        val bgBottom = bgAnim.bottom.value + bgShift
                        /* 横向左右各外扩一点，灰底比文字行更撑开。 */
                        val extendX = BG_EXTEND_X_PX
                        drawBoomSelectionFrame(
                            rect = Rect(-extendX, bgTop, size.width + extendX, bgBottom),
                            color = rowHighlightColor,
                            corner = highlightFrameCornerPx,
                            alpha = burstP,
                        )
                        /*
                         * ==================== 下沿正中的「取消」叉号 ====================
                         *
                         * 画在 Canvas 里而不是放一个 Composable：
                         * - 位置天然与背景框同一个坐标系，圆心精确压在下沿；
                         * - 不参与版式，不会推挤任何词块。
                         *
                         * 点击由手势层判定（见 awaitBoomGestures 的 clearHitTest）——
                         * 之前用独立 Composable 时点不到：外层手势自己算命中并选中词块，
                         * 不理会小按钮的消费，所以点了要么选上面要么选下面。
                         *
                         * 外观按用户要求：**纯黑圆底 + 白色叉**，不要绿圈。
                         */
                        if (clearCrossVisible) {
                            val cx = size.width / 2f
                            val cy = bgBottom
                            /* 纯黑圆底（与工具栏那些纯色圆键一致），不要描边。 */
                            drawCircle(color = Color(0xFF000000), radius = clearCrossRadiusPx, center = Offset(cx, cy))
                            val arm = clearCrossRadiusPx * 0.46f
                            val strokeW = clearCrossRadiusPx * 0.20f
                            drawLine(
                                color = Color.White,
                                start = Offset(cx - arm, cy - arm),
                                end = Offset(cx + arm, cy + arm),
                                strokeWidth = strokeW,
                                cap = androidx.compose.ui.graphics.StrokeCap.Round,
                            )
                            drawLine(
                                color = Color.White,
                                start = Offset(cx + arm, cy - arm),
                                end = Offset(cx - arm, cy + arm),
                                strokeWidth = strokeW,
                                cap = androidx.compose.ui.graphics.StrokeCap.Round,
                            )
                        }
                    }

                    /** 取该段当前应画的矩形：动画过渡值优先，否则用目标值。 */
                    /*
                     * 取该段当前应画的矩形：**一律用动画值**。
                     *
                     * 旧实现有两个"兜底回退到 target"的分支：
                     * - alpha 还没起来 → 直接画目标矩形；
                     * - 宽高接近 0 → 直接画目标矩形。
                     *
                     * 这两个兜底本来是为了"避免第一帧空白"，
                     * 但正是它们把新块的**生长动画**抹掉了：
                     * 新建的那一帧 alpha 必然是 0、宽高也必然是 0，
                     * 于是立刻退回最终尺寸 —— 用户看到的就是瞬间出现。
                     *
                     * 现在统一用动画值：alpha 从 0 渐入、矩形从中心点展开。
                     * 第一帧确实"看不见"，但那是刻意的一帧起点，
                     * 紧接着就展开，观感是从字上绽放出来，而不是空白闪一下。
                     */
                    fun rectFor(key: BoomRunKey, target: Rect): Rect {
                        val anim = runAnims[key] ?: return target
                        return Rect(
                            anim.left.value,
                            anim.top.value,
                            anim.right.value,
                            anim.bottom.value,
                        )
                    }

                    runs.forEach { (key, target) ->
                        val rect = rectFor(key, target)
                        val shift = boomRowShift(
                            key.row, shiftMinRow, shiftMaxRow
                        ) * squeezeP * squeezeLiftPx
                        val l = rect.left
                        val r = rect.right
                        val t = rect.top + shift
                        val b = rect.bottom + shift
                        val w = r - l
                        val h = b - t
                        if (w <= 0.5f || h <= 0.5f) return@forEach

                        /* 炸开阶段：整块从中心略微放大到位（几何见 boomRunBox）。 */
                        val runBox = boomRunBox(
                            rect = Rect(l, rect.top, r, rect.bottom),
                            shift = shift,
                            burstP = burstP,
                        )
                        val halfW = runBox.width / 2f
                        val halfH = runBox.height / 2f
                        val cx = runBox.left + halfW
                        val cy = runBox.top + halfH

                        /*
                         * 高亮块比词块**略大一圈**：上下各外扩 RunPadPx。
                         *
                         * 只看词块本身时，高亮会像“给字套了个紧身框”；
                         * 外扩一点才和参考图一致 —— 选中的词看起来是
                         * 浮在一块更宽的色块中间，而不是被色块卡住。
                         */
                        /*
                         * 高亮块外扩 RunPadPx。
                         *
                         * ## 为什么横向只扩一半
                         *
                         * 同一行里可能有**两段不相邻**的选区（例如第 2 个字和第 8 个字）。
                         * 若左右各扩满 RunPadPx，两段会各自向中间长 6px，
                         * 中间那点词块间隙被吃掉后就**黏在一起**，
                         * 看起来像一整段连续选中 —— 用户反馈的“有些地方黏在一起”就是这个。
                         *
                         * 纵向仍需扩满（上下留白要对称好看），
                         * 横向取 1/3，既不会贴字，也不会跨段粘连。
                         */
                        drawBoomTileHighlight(
                            rect = Rect(cx - halfW, cy - halfH, cx + halfW, cy + halfH),
                            color = highlightColor,
                            corner = highlightCornerPx,
                            alpha = burstP,
                        )
                        /*
                         * 不再画描边。
                         *
                         * 用户要求“选中只要有高亮就行，不要用蓝色边框框住”。
                         * 之前那圈 stroke 会在文字外围多出一条明显边线，
                         * 与 Novatext 的“纯色块高亮”不一致，已移除。
                         */
                    }
                }
,
        ) {
            // Animation state is read inside graphicsLayer so frames do not recompose the board.
            /*
             * 长按原点标记：画在锚点词块的位置上。
             *
             * 用 offset 跟随词块坐标 + 当前挤压位移，
             * 所以它和文字一起动（滚动、挤压都同步），
             * 不会像画在面板固定位置上那样"飘在文字之外"。
             * 层级在词块**之前**声明 → 绘制在词块之下，不挡字。
             */
            /*
             * ==================== 原点标记位置 ====================
             *
             * 这个圆点只回答一件事：**用户刚才按的是哪儿**。
             *
             * ## 两级定位，优先真实坐标
             *
             * 1. **anchorX / anchorY**（首选）
             *    长按那一刻的**真实触点坐标**，调用侧已换算成窗口内坐标。
             *    手指按在哪，圆点就落在哪 —— 不经过任何"反查词块"的推理，
             *    因此不受分词边界、文字重排、anchorOffset 精度的影响。
             *
             * 2. **anchorOffset 反查词块中心**（兜底）
             *    只在没有真实坐标时用（例如翻页后 x/y 被置为 -1，
             *    但 anchorOffset 仍然有效）。
             *
             * ## 为什么之前会"按这儿、圆点在那儿"
             *
             * 历史版本只用第 2 条。而 anchorOffset 的精度取决于取词路径：
             * - LSP 路径由宿主 `Layout.getOffsetForHorizontal` 直接给出，准；
             * - root 节点树路径早期是 `text.length / 2`（整块中间），
             *   一个 50 字的气泡按第 3 个字，anchor 却指向第 25 个字，
             *   圆点自然跑到段落中央。
             *
             * 现在两条都修了：root 侧按触点横向比例算真实字符下标，
             * 浮层侧优先用真实坐标。任一路径准，圆点就准。
             *
             * ## 坐标系
             * 这个 Canvas 位于词块容器的内容区，而 anchorY 是相对窗口顶部的
             * 绝对坐标 —— 容器内容区已被 `.padding(vertical = squeezeLiftPx)`
             * 下推了一段，所以 y 要减去该 padding 才是本层坐标。
             */
            /*
             * ==================== 原点标记只用 anchorOffset ====================
             *
             * ## 为什么不能用 anchorX / anchorY
             *
             * 那是**原屏幕坐标**（触点位置）。而面板里的文字是
             * **重新排版过的** —— 原文可能是一整段，面板里被拆成词块
             * 重新排列、居中、可能翻页。原屏幕坐标在这套坐标系里
             * 没有任何意义，画上去必然偏移。
             *
             * 实测表现：用户按的是 `Aaa本可宝宝9` 那一行，
             * 圆点却落在面板中间偏上 —— 因为屏幕 y 被直接当成了
             * 面板内的 y。
             *
             * ## 正确做法：anchorOffset 反查词块
             *
             * `anchorOffset` 是**字符下标**，与面板用同一份 tiles
             * （同一个分词结果），所以"第 N 个字"在面板里一定能找到
             * 对应的词块。取那个词块的中心，圆点就落在"用户按的那个词"
             * 在面板里被排到的位置。
             *
             * 这才是"我按的是哪个词，圆点就标在哪个词上"。
             */
            val anchorTileIdx = markerTileIndex(tiles, anchorOffset)
            val markerPos: Pair<Float, Float>? = anchorTileIdx?.let { idx ->
                layout.boxes.getOrNull(idx)?.let { box ->
                    /*
                     * ==================== 圆环要落在"按的那一下"，不是词块中心 ====================
                     *
                     * 旧实现取的是**词块中心** `(left + width/2, top + height/2)`。
                     *
                     * 这是用户反复报"圆环和我手指位置对不上、偏左/偏右"的根因：
                     * 一个词块可能有 4~6 个字宽，用户按在它的右半部分，
                     * 圆环却被画到正中间 —— 看起来就是**往左偏了半个词**。
                     * 按在左半部分则反过来往右偏。
                     *
                     * ## 为什么不能直接用 anchorX（真实触点）
                     *
                     * 面板里的文字是**重新排版**的：原文一整段被拆成词块、
                     * 重新折行、可能翻页。原屏幕坐标在这套坐标系里没有意义，
                     * 直接把 anchorX 当面板内 x 用，会飘到完全无关的位置
                     * （这是更早期版本踩过的坑）。
                     *
                     * ## 正确做法：在词块内部按字符比例插值
                     *
                     * `anchorOffset` 是**字符下标**，与 tiles 同源。
                     * 词块覆盖 [tile.start, tile.end) 这一段的字符，
                     * 那么"第 anchorOffset 个字"在这个词块里的相对位置就是：
                     *
                     *   t = (anchorOffset - tile.start) / (tile.end - tile.start)
                     *
                     * 用它把圆心从中心点拉到词块内对应的横向位置，
                     * 相当于"按在第几个字，就标在第几个字上方"。
                     *
                     * 词块内部字符宽度按均匀处理（中文近似等宽）；
                     * 英文单词较短，误差在几个像素级。
                     */
                    val tile = tiles.getOrNull(idx)
                    val span = if (tile != null) tile.end - tile.start else 0
                    val t = if (span > 0) {
                        ((anchorOffset - tile!!.start).toFloat() / span).coerceIn(0f, 1f)
                    } else {
                        0.5f
                    }
                    /*
                     * t 是"第几个字"的比例。文字在框内有左右内边距，
                     * 直接按 t 线性插值会把圆心稍微推到框外，
                     * 所以两端各留 12% 的余量 —— 视觉上更贴合字形位置。
                     */
                    val inset = 0.12f
                    val fx = inset + t * (1f - 2f * inset)
                    /*
                     * 圆心必须**夹回到这个词块自己的范围内**。
                     *
                     * OCR 路径下出现过"指纹圆环落在识别区域边缘、不跟随按下的词"
                     * 的现象：一旦 anchorOffset 与 tiles 的下标有任何错位
                     * （例如取词链路换了、分页后重新分词），插值出来的 x 就可能
                     * 跑到词块外、甚至整个内容区之外，再被绘制层裁一半。
                     *
                     * 夹回 box 内部后，坐标再怎么算错，圆环也只会落在
                     * "某个真实存在的词块上"，不会飞到面板边缘。
                     * 同时打一行带全部中间量的日志，方便下次直接从日志定位。
                     */
                    val rawX = box.left + box.width * fx
                    val rawY = box.top + box.height / 2f
                    val mx = rawX.coerceIn(box.left, box.left + box.width)
                    val my = rawY.coerceIn(box.top, box.top + box.height)
                    com.hyperboom.core.BoomLog.d(
                        "BoomPanel",
                        "marker anchor=$anchorOffset tile=$idx span=$span t=$t " +
                            "box=(${box.left},${box.top},${box.left + box.width},${box.top + box.height}) " +
                            "raw=($rawX,$rawY) final=($mx,$my) tiles=${tiles.size}",
                    )
                    mx to my
                }
            }

            tiles.forEachIndexed { index, tile ->
                val box = layout.boxes.getOrNull(index) ?: return@forEachIndexed
                val isSelected = index in selection

                /*
                 * 词块自身的入场：按行/列做轻微错峰，形成"炸开"的层叠感。
                 * 用 index 直接决定延迟太生硬，按 (row + 行内序号*0.35) 更自然。
                 */
                val delayFactor = (box.row * 0.6f + (box.left / (maxWidthPx + 1f)) * 1.6f)
                    .coerceIn(0f, 1f)
                val bounceAnimation = remember(index, tapBounceVersion) { tapBounce[index] }
                /*
                 * ## 词块（每个词/字的小框）选中时**平滑放大**
                 *
                 * 用户要的是这个动画：选中哪个词，那个词自己的小框
                 * 从小变大，而不是瞬间换尺寸。
                 *
                 * 之前完全没有这段：词块的 scale 只由 burst（炸开入场）
                 * 和 bounce（点击回弹）决定，与"是否选中"无关 ——
                 * 所以选中时只是底色变了，框的大小没有任何过渡。
                 *
                 * 现在每个词块各自持有一个 animateFloatAsState：
                 * 未选中 1.0、选中 1.08，走弹簧收敛。
                 * 用逐块动画而不是全局一个值，是为了让"逐个被选中"
                 * 时每个框各自生长，观感才自然。
                 */
                val selectedScale = androidx.compose.animation.core.animateFloatAsState(
                    targetValue = if (isSelected) BoomSpec.SelectedScale else 1f,
                    animationSpec = BoomTileScaleSpring,
                    label = "tile-selected-scale-$index",
                )
                val tileModifier = Modifier
                    .offset { IntOffset(box.left.roundToInt(), box.top.roundToInt()) }
                    .width(with(density) { box.width.toDp() })
                    .height(BoomSpec.TileHeight)
                    .graphicsLayer {
                        val local = ((burst.value - delayFactor * 0.45f) / 0.55f).coerceIn(0f, 1f)
                        val scale = (0.75f + 0.25f * local) *
                            (bounceAnimation?.value ?: 1f) * selectedScale.value
                        alpha = local
                        translationY = boomRowShift(
                            box.row, shiftMinRow, shiftMaxRow
                        ) * squeeze.value * squeezeLiftPx
                        scaleX = scale
                        scaleY = scale
                    }
                    .let { base ->
                        if (isSelected) {
                            base
                        } else {
                            val shape = RoundedCornerShape(BoomSpec.Corner)
                            if (tile.isPunctuation) {
                                base
                                    .clip(shape)
                                    .background(tileBgPunctColor)
                                    .border(1.dp, tileBorderPunctColor, shape)
                            } else {
                                base
                                    .clip(shape)
                                    .background(tileBgColor)
                            }
                        }
                    }
                    .let { base ->
                        if (onTileBounds == null) {
                            base
                        } else {
                            /*
                             * ## 上报的是**布局矩形**，不是视觉矩形
                             *
                             * 旧实现用 `boundsInRoot()`，它包含 graphicsLayer 的
                             * 缩放与位移：
                             * - 选中时词块 scale 到 1.08 → 矩形变大；
                             * - 挤压时 translationY → 矩形上下移动。
                             *
                             * 而消费方（复制"吞入"动画）需要的是**文字原本的位置**，
                             * 不是被放大/顶开后的位置。
                             *
                             * 更糟的是它会形成反馈：
                             * 选中态变化 → 上报的矩形变 → 消费方重组 →
                             * 又触发一次 onGloballyPositioned → …
                             * 词块多时这就是持续的抖动源。
                             *
                             * 改成 `positionInRoot()` + 布局尺寸：
                             * 完全不受 graphicsLayer 影响，值稳定、无反馈。
                             */
                            base.onGloballyPositioned { coords ->
                                val pos = coords.positionInRoot()
                                val w = coords.size.width.toFloat()
                                val h = coords.size.height.toFloat()
                                onTileBounds(
                                    index,
                                    Rect(pos.x, pos.y, pos.x + w, pos.y + h),
                                )
                            }
                        }
                    }
                Box(
                    modifier = tileModifier,
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(
                        text = tile.text,
                        style = TextStyle(
                            color = when {
                                isSelected -> textSelectedColor
                                tile.isPunctuation -> textPunctColor
                                else -> textNormalColor
                            },
                            fontSize = BoomSpec.TextSize,
                        ),
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
            /*
             * ## 圆圈必须画在所有词块**之后**
             *
             * 同一个 Box 里，子节点按声明顺序绘制 —— 后声明的在上面。
             * 之前 OriginMarker 声明在 tiles 循环之前，于是被词块整个盖住，
             * 用户看到的就是"圆圈在字体下层"、几乎看不见。
             *
             * 放到循环之后：它成为最后一个子节点，绘制在最上层，
             * 稳稳压在文字上方，不会被任何词块遮挡。
             */
            /*
             * 圆点画在所有词块**之后**，成为最后一个子节点 → 绘制在最上层。
             * 放在循环之前会被词块盖住（用户反馈"圆圈在字体下层"）。
             */
            /*
             * 圆点画在所有词块**之后** → 绘制在最上层，不会被块盖住。
             *
             * ## 位置不要 clamp
             *
             * 圆点直径 132dp（比一个文本框大），比内容区高度还大是常态。
             * 之前为了让整圈都落在节点内，把中心点向内 clamp ——
             * 那会让圆点**跑到别的位置**，偏离用户实际长按的那个词。
             *
             * 现在保持中心就在词块正中，超出边界的部分交给绘制层：
             * 节点本身不裁剪子内容的绘制（只有背景/高亮走 drawBehind，
             * 圆点是独立 Canvas，可以画到节点外）。
             */
            markerPos?.let { (mx, my) ->
                OriginMarker(
                    x = mx,
                    y = my,
                    closing = closing,
                    visible = selection.isEmpty(),
                )
            }
        }
        /* 闭合"扩大触摸区域"的外层 Box（见上方说明）。 */
        }
    }
}

/**
 * 一行相对选区的挤压方向与幅度。
 *
 * - 选区**上方**的行：-1（往上让）
 * - 选区**下方**的行：+1（往下让）
 * - 选区所在行：-0.35（自己也轻轻抬一点，形成"被选中"的层次）
 * - 没选区时：[minRow] 为 -1，全部返回 0
 *
 * 之所以让所有上方行**等量**上移，是为了保持行距不变 ——
 * 若按距离递增，行距会越挤越乱。
 */
/**
 * 整数边界的重载：给离屏渲染器与几何单测用。
 *
 * 运行时一律走浮点版本（边界是插值出来的），
 * 这里只是把整数边界原样转发，语义与旧实现一致：
 * 边界外满位移、边界内 0。渲染器用它渲染"静止状态"的几何，
 * 不受动画影响，正好适合做静态回归。
 */