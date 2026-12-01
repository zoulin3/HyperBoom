package com.hyperboom.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import com.hyperboom.core.SoftReboot
import top.yukonga.miuix.kmp.basic.Card
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import top.yukonga.miuix.kmp.icon.extended.Refresh
import top.yukonga.miuix.kmp.icon.extended.Reset
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hyperboom.R
import com.hyperboom.ui.glass.FloatingBottomBar
import com.hyperboom.ui.glass.FloatingBottomBarItem
import com.hyperboom.ui.glass.rememberMainPagerState
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.NavigationItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBarDefaults
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurDefaults
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.blur.textureBlur
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.GridView
import top.yukonga.miuix.kmp.icon.extended.Info
import top.yukonga.miuix.kmp.icon.extended.Play
import top.yukonga.miuix.kmp.icon.extended.Report
import top.yukonga.miuix.kmp.icon.extended.Settings
import top.yukonga.miuix.kmp.theme.MiuixTheme

/*
 * 底栏 3 个 tab。诊断与关于不再各占一页：
 * 诊断内容并进「设置」页，「关于」变成设置页里点进去的二级页。
 */
private const val PAGE_STATUS = 0
private const val PAGE_BOOM = 1
private const val PAGE_SETTINGS = 2
private const val PAGE_COUNT = 3

/**
 * 一级页：底栏 + 三页 Pager。
 *
 * 层级照搬 KernelSU / GlassDemo：
 * - `blurBackdrop` 包整屏（顶栏、通栏底栏磨砂）；
 * - `backdrop` 只圈住 HorizontalPager（悬浮胶囊折射采样）。
 * 两者必须分开，否则胶囊会把自己的绘制录进采样源，形成自引用。
 */
@Composable
fun MainScreen(settings: AppSettings, onOpen: (Route) -> Unit) {
    val shaderSupported = isRuntimeShaderSupported()
    val glass = settings.glassEnabled && shaderSupported

    val pagerState = rememberPagerState(pageCount = { PAGE_COUNT })
    val mainPagerState = rememberMainPagerState(pagerState)

    val surfaceColor = MiuixTheme.colorScheme.surface
    val blurBackdrop = if (glass) {
        rememberLayerBackdrop {
            drawRect(surfaceColor)
            drawContent()
        }
    } else {
        null
    }
    val backdrop = rememberLayerBackdrop {
        drawRect(surfaceColor)
        drawContent()
    }

    val bottomPadding = WindowInsets.navigationBars.asPaddingValues()
        .calculateBottomPadding()
        .let { inset -> if (inset != 0.dp) 8.dp + inset else 28.dp }

    val items = listOf(
        NavigationItem(stringResource(R.string.tab_home), MiuixIcons.Demibold.Play),
        NavigationItem(stringResource(R.string.tab_settings), MiuixIcons.Demibold.Settings),
        NavigationItem("设置", MiuixIcons.Demibold.Settings),
    )

    LaunchedEffect(pagerState.currentPage) { mainPagerState.syncPage() }
    val tab = mainPagerState.selectedPage.coerceIn(0, PAGE_COUNT - 1)

    /*
     * 顶栏是浮层，但内容仍然要给它的高度让位 —— 否则大标题会顶到状态栏底下
     * （实测这台机在 NavDisplay 里读 WindowInsets.statusBars 得到 0，
     *  只剩顶栏高度这一段可靠，所以必须保留）。
     */
    val statusBarHeight = rememberStatusBarHeight()
    val topSpace = statusBarHeight + TOPBAR_HEIGHT

    /*
     * 每页一条独立的列表状态：大标题的淡出进度靠它算，
     * 共用一条会让翻页时把上一页的滚动位置带过来。
     */
    val pageStates = remember { List(PAGE_COUNT) { LazyListState() } }
    val density = LocalDensity.current
    /*
     * titleAlpha **不在这一层算**。
     *
     * 它依赖列表滚动状态，如果放在 MainScreen 顶层，
     * 每次滚动进度变化都会让整个 MainScreen 重组 ——
     * 连带 HorizontalPager 和它所有子页面一起重组，滑动必然卡。
     *
     * 现在改为把 listState 传进 TopBar，在 TopBar 内部算 alpha，
     * 重组范围缩到顶栏这一小块。
     */

    val pagerContent = @Composable { bottomInnerPadding: Dp ->
        Box(
            modifier = if (blurBackdrop != null) {
                Modifier.layerBackdrop(blurBackdrop)
            } else {
                Modifier
            },
        ) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (settings.floatingBar && glass) Modifier.layerBackdrop(backdrop) else Modifier,
                    ),
            ) { page ->
                when (page) {
                    PAGE_STATUS -> StatusPage(
                        settings = settings,
                        shaderSupported = shaderSupported,
                        title = stringResource(R.string.tab_home),
                        listState = pageStates[PAGE_STATUS],
                        topSpace = topSpace,
                        bottomSpace = bottomInnerPadding,
                        onOpen = onOpen,
                    )
                    PAGE_BOOM -> BoomSettingsPage(
                        settings = settings,
                        title = stringResource(R.string.tab_settings),
                        listState = pageStates[PAGE_BOOM],
                        topSpace = topSpace,
                        bottomSpace = bottomInnerPadding,
                        onOpenOrbTune = { onOpen(com.hyperboom.ui.Route.OrbTune) },
                    )
                    else -> SettingsPage(
                        settings = settings,
                        title = "设置",
                        listState = pageStates[PAGE_SETTINGS],
                        topSpace = topSpace,
                        bottomSpace = bottomInnerPadding,
                        onOpen = onOpen,
                    )
                }
            }
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        bottomBar = {
            Box(modifier = Modifier.fillMaxWidth()) {
                BottomBar(
                    items = items,
                    selectedIndex = tab,
                    onSelected = { index -> mainPagerState.animateToPage(index) },
                    backdrop = backdrop,
                    blurBackdrop = blurBackdrop,
                    floating = settings.floatingBar,
                    glass = glass,
                    bottomPadding = bottomPadding,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        },
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize()) {
            pagerContent(innerPadding.calculateBottomPadding())
            /*
             * 顶栏是浮层，**不进 Scaffold 的 topBar 槽位**。
             *
             * 进了槽位，Scaffold 会把它占的高度从内容区扣掉，大标题就被推到
             * 屏幕中部；改成浮层后内容从状态栏下方开始，顶栏只负责在大标题
             * 滚走之后显示小标题（初始 alpha=0，看不见也不挡操作）。
             */
            /*
             * 顶栏浮层：**从屏幕最顶端开始**，高度 = 状态栏 + 顶栏。
             *
             * ## 为什么必须盖住状态栏那一条
             *
             * 只把顶栏下移、上方留空，列表往上滚时会从状态栏那一条里透出来
             * （实测截图：「已激活 / 版本 0.4.2」直接压在时间和灵动胶囊上）。
             * 顶栏的 alpha 又要从 0 开始（大标题在位时它不可见），
             * 于是「看不见的顶栏」挡不住任何东西。
             *
             * 现在整块都有不透明背景，内容滚到它下面就看不见了 ——
             * 大标题也就自然「滚进顶栏底下消失」，与 KSU 一致。
             */
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(statusBarHeight + TOPBAR_HEIGHT)
                    .background(MiuixTheme.colorScheme.surface),
            ) {
                /*
                 * 顶栏内容贴在**外层底部**（即状态栏之下那 56dp 里），
                 * 内部 Row 用 CenterVertically 居中 —— 不能让它去对齐外层中心，
                 * 否则标题会被状态栏那一条拉高、看起来偏上。
                 */
                TopBar(
                    title = items[tab].label,
                    backdrop = blurBackdrop,
                    glass = glass,
                    listState = pageStates[tab],
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }
    }
}

/**
 * 浮层菜单里的一行文字。
 *
 * 只有文字，无图标、无说明，保持极简。
 * 点击区域铺满整行，左右 16dp、上下 12dp，符合触控热区。
 */
@Composable
private fun MenuRow(text: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(
            text = text,
            fontSize = 14.sp,
            color = MiuixTheme.colorScheme.onSurface,
        )
    }
}

/**
 * 顶栏：**紧凑版**，不再用 SmallTopAppBar。
 *
 * ## 为什么不用 SmallTopAppBar
 *
 * 它的高度是固定的 50dp（`TopAppBarDefaults.SmallTopAppBarCenterHeight`），
 * 加上 `SubtitleBottomPadding` 一共占 58dp，在这台 1280×2772 的机器上
 * 顶部一条黑底显得很厚，压掉了一大块内容高度；而且标题字号写死在组件里，
 * 只有 16sp 左右，比下面卡片的小标题还小，层级是反的。
 *
 * 现在自己搭一条 Row：
 * - 高度 [TOPBAR_HEIGHT] = 44dp（比原来少 14dp，黑色区域明显收窄）；
 * - 标题 18sp Medium（比卡片标题 17sp 略大，层级正确）；
 * - 右上角的重启入口保持原样（图标 + 文字 + Popup 菜单）。
 *
 * 内容侧预留的高度必须与这里一致，见 `topSpace` 的计算。
 */
@Composable
private fun TopBar(
    title: String,
    backdrop: LayerBackdrop?,
    glass: Boolean,
    listState: androidx.compose.foundation.lazy.LazyListState? = null,
    modifier: Modifier = Modifier,
) {
    val active = glass && backdrop != null
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    /*
     * alpha 在**这里**算：只有顶栏这一小块会随滚动重组，
     * 不再把整页列表拖进来。
     */
    val titleAlpha = if (listState != null) {
        rememberTopTitleAlpha(listState, LocalDensity.current)
    } else {
        1f
    }

    /*
     * 背景由外层容器负责（它要连状态栏那条一起盖住）；
     * 这里只画一行内容，alpha 只作用在**文字和图标**上，
     * 绝不能作用在背景上 —— 否则 alpha=0 时顶栏等于不存在。
     */
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(TOPBAR_HEIGHT),
        contentAlignment = Alignment.CenterStart,
    ) {
        /*
         * 标题**居中**：用 Box 做居中，重启入口单独贴在右侧。
         *
         * 之前是 Row + Spacer(weight) 把标题推到左边，用户要求标题居中，
         * 所以标题不再参与 Row 的排布，而是自己 align(Center)；
         * 右侧的重启图标用 align(CenterEnd) 单独定位 —— 这样标题的居中
         * 不会被右侧按钮的宽度带偏（Row 里居中会受另一侧内容影响）。
         */
        Text(
            text = title,
            modifier = Modifier.align(Alignment.Center),
            fontSize = 20.sp,
            lineHeight = 24.sp,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onBackground.copy(alpha = titleAlpha),
        )
        Box(modifier = Modifier.align(Alignment.CenterEnd)) {
            /*
             * 重启入口**常驻**：不跟标题一起淡入淡出。
             * 之前把 titleAlpha 传进去，滑动时它会跟着变透明甚至消失，
             * 用户要求任何页面、任何滚动位置都能点。
             */
            RestartMenu(context = context, scope = scope)
        }
    }
}

/**
 * 右上角「重启」入口：图标 + 文字，点开弹一个两项菜单。
 *
 * 它是**低频但高影响**的动作：正常使用不需要点，但调试装在 system_server
 * 里的钩子时每次都要用。放右上角不会误触，也不用翻二级页。
 */
@Composable
fun RestartMenu(
    context: android.content.Context,
    scope: kotlinx.coroutines.CoroutineScope,
) {
    var menuOpen by remember { mutableStateOf(false) }
    /*
     * 图标只画一次。
     *
     * OverlaySpinnerPreference 自带 spinner 控件（下拉小箭头），
     * 直接放会变成「刷新图标 + spinner 箭头」两个 —— 之前就是这个问题。
     *
     * 做法是让 spinner **隐形**：
     * - 外层 Box 尺寸压到与图标一致（24dp）；
     * - spinner 的标题/箭头用 alpha 0 隐藏（它仍可点击、仍负责弹出）；
     * - 我们自己的 Refresh 图标画在 spinner 上层，负责视觉。
     *
     * 点击落在 spinner 上触发弹出，点谁都是同一个区域。
     */
    Box(
        modifier = Modifier.size(44.dp),
        contentAlignment = Alignment.Center,
    ) {
        top.yukonga.miuix.kmp.preference.OverlaySpinnerPreference(
            entries = listOf(
                top.yukonga.miuix.kmp.basic.DropdownEntry(
                    items = listOf(
                        top.yukonga.miuix.kmp.basic.DropdownItem(
                            text = "重启",
                            onClick = {
                                scope.launch {
                                    val ok = com.hyperboom.core.SoftReboot.rebootSystem()
                                    if (!ok) {
                                        android.widget.Toast.makeText(
                                            context,
                                            "执行失败，请确认 root 权限",
                                            android.widget.Toast.LENGTH_SHORT,
                                        ).show()
                                    }
                                }
                            },
                        ),
                        top.yukonga.miuix.kmp.basic.DropdownItem(
                            text = "软重启",
                            onClick = {
                                scope.launch {
                                    val ok = com.hyperboom.core.SoftReboot.rebootFramework()
                                    if (!ok) {
                                        android.widget.Toast.makeText(
                                            context,
                                            "执行失败，请确认 root 权限",
                                            android.widget.Toast.LENGTH_SHORT,
                                        ).show()
                                    }
                                }
                            },
                        ),
                    ),
                ),
            ),
            title = "",
            showValue = false,
            modifier = Modifier
                .size(44.dp)
                .graphicsLayer { alpha = 0f },
        )
        Icon(
            imageVector = MiuixIcons.Demibold.Refresh,
            contentDescription = "重启",
            tint = MiuixTheme.colorScheme.onSurface,
            modifier = Modifier.size(22.dp),
        )
    }
}


/**
 * 顶栏高度（**不含状态栏**）。内容侧的 topSpace 必须引用它。
 */
val TOPBAR_HEIGHT = 64.dp

/**
 * 状态栏高度（dp）。这台机在 NavDisplay 里读 inset 会得到 0，
 * 所以直接查系统资源 `status_bar_height`。
 */
@Composable
fun rememberStatusBarHeight(): Dp {
    val context = LocalContext.current
    val density = LocalDensity.current
    val fallback = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    return remember(context, density, fallback) {
        val res = context.resources
        val id = res.getIdentifier("status_bar_height", "dimen", "android")
        val px = if (id > 0) runCatching { res.getDimensionPixelSize(id) }.getOrDefault(0) else 0
        if (px > 0) with(density) { px.toDp() } else fallback
    }
}

@Composable
private fun BottomBar(
    items: List<NavigationItem>,
    selectedIndex: Int,
    onSelected: (Int) -> Unit,
    backdrop: LayerBackdrop,
    blurBackdrop: LayerBackdrop?,
    floating: Boolean,
    glass: Boolean,
    bottomPadding: Dp,
    modifier: Modifier = Modifier,
) {
    if (!floating) {
        val active = glass && blurBackdrop != null
        Box(
            modifier = if (active) {
                Modifier.textureBlur(
                    backdrop = blurBackdrop,
                    shape = RectangleShape,
                    blurRadius = 25f,
                    colors = BlurDefaults.blurColors(
                        blendColors = listOf(
                            BlendColorEntry(color = MiuixTheme.colorScheme.surface.copy(0.87f)),
                        ),
                    ),
                )
            } else {
                Modifier
            },
        ) {
            NavigationBar(
                modifier = modifier,
                color = if (active) Color.Transparent else MiuixTheme.colorScheme.surface,
            ) {
                items.forEachIndexed { index, item ->
                    NavigationBarItem(
                        modifier = Modifier.weight(1f),
                        icon = item.icon,
                        label = item.label,
                        selected = selectedIndex == index,
                        onClick = { onSelected(index) },
                    )
                }
            }
        }
        return
    }

    FloatingBottomBar(
        modifier = modifier.padding(start = 28.dp, end = 28.dp, bottom = bottomPadding),
        selectedIndex = selectedIndex,
        onSelected = onSelected,
        backdrop = backdrop,
        tabsCount = items.size,
        isBlurEnabled = glass,
    ) { activateTab ->
        items.forEachIndexed { index, item ->
            FloatingBottomBarItem(
                selected = selectedIndex == index,
                onClick = { activateTab(index) },
                modifier = Modifier.defaultMinSize(minWidth = 76.dp),
            ) {
                Icon(imageVector = item.icon, contentDescription = item.label,
                    tint = MiuixTheme.colorScheme.onSurface, modifier = Modifier.size(SETTINGS_ICON_SIZE))
                Text(
                    text = item.label,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Visible,
                )
            }
        }
    }
}

/**
 * 页面骨架：顶部避开状态栏，底部避开底栏，可选一条**大标题**。
 *
 * ## 大标题为什么放在列表里，而不是放顶栏
 *
 * 顶栏（SmallTopAppBar）只有固定高度，把 34sp 的标题塞进去要么被裁、要么
 * 把顶栏撑高；而顶栏一旦撑高，[topSpace] 就得跟着重算，算少了内容就被压在
 * 顶栏底下 —— 用户反馈的「大标题遮住功能文案」正是这么来的。
 *
 * 这里改成：大标题是 LazyColumn 的第一项，占自己的位置，永远压不到别人；
 * 滚动时按 [listState] 的偏移淡出，顶栏那边用同一个 alpha 把小标题淡入，
 * 视觉上就是「大标题滚上去、小标题接上来」。
 */
@Composable
fun PageColumn(
    topSpace: Dp,
    bottomSpace: Dp,
    title: String? = null,
    listState: LazyListState = rememberLazyListState(),
    horizontalPadding: Dp = 0.dp,
    verticalSpacing: Dp = 0.dp,
    content: LazyListScope.() -> Unit,
) {
    val density = LocalDensity.current
    val scroll = rememberLargeTitleScroll(listState, density)

    /*
     * 下拉放大：手指在列表顶部继续下拉时，大标题跟着变大。
     *
     * LazyColumn 的 overscroll（Android 12+ 的拉伸效果）不会改变布局偏移，
     * 所以拿不到「下拉了多少 dp」；只能挂一个 NestedScrollConnection，
     * 从 onPostScroll 的 available.y（没被消费掉的部分）累计。
     * 上滑时立刻清零，避免残留放大。
     */
    val maxPullPx = remember(density) { with(density) { 220.dp.toPx() } }
    var pullPx by remember { mutableFloatStateOf(0f) }
    /*
     * 下拉放大**直接用原值**，不走 animateFloatAsState。
     *
     * 弹簧动画的问题：手指按住拖动时它一直在「追目标」，
     * 每一帧都产生新值 → 每一帧都重组。跟手本来就够流畅，
     * 松手回弹那一瞬间才有动画需求，而那个回弹由
     * 「pullPx 归零」本身完成（ListState 的 fling 自然带一点过渡）。
     */
    val pull = pullPx
    val nestedConnection = remember(maxPullPx) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y < 0f && pullPx > 0f) pullPx = 0f
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                when {
                    available.y > 0f -> pullPx = (pullPx + available.y).coerceAtMost(maxPullPx)
                    available.y < 0f -> pullPx = 0f
                }
                return Offset.Zero
            }
        }
    }
    /* 松手后（fling 也结束）回弹归零，否则会停在被放大的状态。 */
    LaunchedEffect(listState.isScrollInProgress) {
        if (!listState.isScrollInProgress) pullPx = 0f
    }

    /*
     * 大标题的变换只有两条：上滚时缩小、下拉时放大。
     *
     * **不做 alpha 淡出** —— 大标题是实色的，消失靠列表自己把它裁掉。
     * 之前用 alpha 淡出，既出现「半透明的灰色标题」，又因为
     * firstVisibleItemIndex 跳变导致「没有过渡」，两个毛病一起没了。
     */
    val scrollScale = 1f - 0.14f * scroll.progress
    val pullScale = 1f + (pull / maxPullPx) * 0.16f
    val titleScale = scrollScale * pullScale

    val pageContent: LazyListScope.() -> Unit = {
        if (title != null) {
            item(key = LARGE_TITLE_KEY) {
                Text(
                    text = title,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = 20.dp + horizontalPadding,
                            top = 4.dp,
                            end = 20.dp + horizontalPadding,
                            bottom = 16.dp,
                        )
                        .graphicsLayer {
                            scaleX = titleScale
                            scaleY = titleScale
                            /* 缩放锚点放左边：放大时标题往右长，不会顶出屏幕左侧。 */
                            transformOrigin = TransformOrigin(0f, 0.5f)
                        },
                    textAlign = androidx.compose.ui.text.style.TextAlign.Start,
                    fontSize = 34.sp,
                    lineHeight = 40.sp,
                    fontWeight = FontWeight.Bold,
                    color = MiuixTheme.colorScheme.onBackground,
                )
            }
        }
        content()
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(nestedConnection),
        state = listState,
        contentPadding = PaddingValues(
            top = topSpace + 4.dp,
            bottom = bottomSpace + 12.dp,
            start = horizontalPadding,
            end = horizontalPadding,
        ),
        verticalArrangement = if (verticalSpacing > 0.dp) {
            Arrangement.spacedBy(verticalSpacing)
        } else {
            Arrangement.Top
        },
        content = pageContent,
    )
}

/**
 * 大标题的滚动状态。
 *
 * [progress]：0 = 完全在位，1 = 已经完全滚出视口上方。
 * 用**标题项自身在视口里的偏移**算，而不是 `firstVisibleItemScrollOffset` ——
 * 后者在标题滚出列表头之后会突然变成「第 2 项的偏移」甚至被判成无穷大，
 * 于是标题从「半透明」一步跳到「全透明」，也就是「没有过渡」。
 */
data class LargeTitleScroll(val progress: Float, val gone: Boolean)

@Composable
fun rememberLargeTitleScroll(listState: LazyListState, density: Density): LargeTitleScroll {
    /*
     * 把连续进度**量化到 1/16 档**再发布。
     *
     * derivedStateOf 的语义是「值变了就重组读它的组件」。滚动时
     * progress 每帧都在变（0.01、0.02、...），如果直接发出去，
     * 每一帧都会让 PageColumn + 大标题 + 顶栏全部重组 ——
     * 这就是滑动卡顿的主要来源之一。
     *
     * 视觉上 1/16 档（约 6%）根本看不出台阶，但重组频率降到
     * 滚动全程最多 16 次，性能完全不是一个量级。
     */
    val state by remember(listState, density) {
        derivedStateOf {
            val info = listState.layoutInfo.visibleItemsInfo
            val titleInfo = info.firstOrNull { it.key == LARGE_TITLE_KEY }
            if (titleInfo == null) {
                val gone = (info.firstOrNull()?.index ?: 0) > 0
                LargeTitleScroll(
                    progress = if (gone) 1f else 0f,
                    gone = gone,
                )
            } else {
                val scrolledDp = with(density) { (-titleInfo.offset).toDp().value }
                val raw = (scrolledDp / TITLE_SCROLL_DISTANCE_DP).coerceIn(0f, 1f)
                /* 量化：16 档。 */
                val quantized = (raw * 16f).toInt() / 16f
                LargeTitleScroll(progress = quantized, gone = false)
            }
        }
    }
    return state
}

/** 顶栏小标题的显示进度：大标题**完全滚出后**才淡入，两者绝不同时出现。 */
@Composable
fun rememberTopTitleAlpha(listState: LazyListState, density: Density): Float {
    val scroll = rememberLargeTitleScroll(listState, density)
    val target = if (scroll.progress >= 1f) 1f else 0f
    val alpha by animateFloatAsState(
        targetValue = target,
        animationSpec = tween(durationMillis = 180),
        label = "top-title-alpha",
    )
    return alpha
}

/* 大标题在列表里的 key，滚动进度计算要靠它找项。 */
const val LARGE_TITLE_KEY = "__large_title__"

/* 上滚多少 dp 大标题算「滚出去」。约等于 34sp 标题 + 上下留白。 */
private const val TITLE_SCROLL_DISTANCE_DP = 76f
private const val TITLE_FADE_DISTANCE_DP = 90f
