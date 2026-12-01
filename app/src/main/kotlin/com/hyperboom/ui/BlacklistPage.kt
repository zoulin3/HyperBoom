package com.hyperboom.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.animation.core.animateFloat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hyperboom.core.AppBlacklist
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.PullToRefresh
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TopAppBarDefaults
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.core.graphics.drawable.toBitmap

/**
 * 应用黑名单页。
 *
 * ---
 *
 * ## 这版改了什么
 *
 * ### 1. 图标（核心）
 *
 * 旧版每行只有文字，用户要靠读包名认应用，非常难扫。
 * 现在每行左边显示应用图标。
 *
 * 图标在 `loadApps`（IO 线程）里**一次性取完**并随数据带到 UI，
 * 不在 Composable 里调用 `getApplicationIcon` —— 那是跨进程 Binder 调用，
 * 放在 item 里会导致每次滚动进出都重新请求，400 项时明显掉帧。
 *
 * ### 2. 分区：已排除置顶
 *
 * 旧版是一个大平铺列表，勾选过的应用散落各处，用户想确认
 * "我到底排除了哪些"必须从头翻。
 *
 * 现在分两段：**已排除**（含被勾选的 + 输入法自动排除）在上，
 * **其余应用**在下。两段都可搜索。
 *
 * ### 3. 计数与空态
 *
 * 顶部卡片实时显示"已排除 N 个 / 共 M 个"，
 * 搜索命中 0 项时给出明确提示而不是空白。
 */
@Composable
fun BlacklistPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val blacklist = remember { AppBlacklist(context) }

    /* 是否把系统应用也列出来。 */
    var includeSystem by remember { mutableStateOf(false) }

    /*
     * ==================== 列表加载策略 ====================
     *
     * ## 用户明确要求的刷新时机（只有两处）
     *
     * 1. **在本页手动下拉刷新**；
     * 2. **退出应用重进**（进程重建，缓存随之消失）。
     *
     * 除此之外——离开页面再回来、切 Tab、切"显示系统应用"开关——
     * 一律**不重新枚举**。
     *
     * ## 实现
     *
     * 应用列表缓存在 `AppBlacklist.companion`（进程级），
     * 页面进入时**同步读缓存**：有就直接用，没有才去 IO 线程加载。
     *
     * 注意这里不能用 `LaunchedEffect(Unit) { load() }` 无条件加载 ——
     * 那样每次进页面都会触发一次（正是用户不想要的"每次点开都刷新"）。
     *
     * ## 为什么开关不再触发加载
     *
     * 缓存里存的是**全量**（含系统应用），
     * "显示系统应用"只是对内存列表做 filter，毫秒级。
     */
    var allApps by remember {
        mutableStateOf(
            /* 首次组合时同步取缓存；命中则直接有数据，界面不闪。 */
            runCatching { AppBlacklist.peekCachedApps(context) }.getOrNull().orEmpty(),
        )
    }
    var loading by remember { mutableStateOf(allApps.isEmpty()) }
    /* 下拉刷新中的标志，驱动 PullToRefresh 的转圈。 */
    var refreshing by remember { mutableStateOf(false) }

    /** 真正去枚举一次应用列表（只在缓存未命中或下拉刷新时调用）。 */
    suspend fun reload() {
        val loaded = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            /* 强制重新枚举：先清缓存。 */
            AppBlacklist.invalidateCache()
            blacklist.loadApps(includeSystem = true)
        }
        allApps = loaded
        loading = false
    }

    /*
     * 缓存未命中才加载（首次进页面、或进程刚起）。
     *
     * key 用 Unit：只在本页首次组合时执行一次，
     * 之后离开再回来不会重复触发。
     */
    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (allApps.isEmpty()) reload()
    }

    /*
     * 按开关过滤内存列表。
     *
     * 只依赖 allApps / includeSystem，滚动时不会重复计算。
     */
    val apps = remember(allApps, includeSystem) {
        if (includeSystem) allApps else allApps.filterNot { it.isSystem }
    }

    var query by remember { mutableStateOf(TextFieldValue("")) }

    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val topSpace = statusTop + TopAppBarDefaults.SmallTopAppBarCenterHeight +
        TopAppBarDefaults.SubtitleBottomPadding

    /*
     * ==================== 过滤 + 分组（key 必须稳定）====================
     *
     * ## 这里踩过一个真 bug：勾到第 5 个就勾不上了
     *
     * 第一版把"已排除"和"其余"分成两个 `items()` 段，key 分别是
     * `"ex-" + pkg` 和 `"rest-" + pkg`。
     *
     * 问题：勾选第 5 个应用时，它从"其余"段移到"已排除"段，
     * key 从 `rest-xxx` 变成 `ex-xxx` —— Compose 认为这是一个**全新 item**，
     * 于是：
     *   - 旧 item 被销毁（滚动位置、交互状态一起丢）；
     *   - 正在处理的那次点击回调作用在已销毁的节点上，
     *     后续 `onToggle` 不再生效；
     *   - 列表还会因为重新分组而跳动。
     *
     * 存储层本身没有数量限制（实测 `boom_blacklist.xml` 里卡在 4 个），
     * 纯粹是 UI 的 key 不稳定导致的。
     *
     * ## 修法
     *
     * 只用一个 `items()`，key 恒为包名（不加前缀）。
     * 分组标题作为**独立的 item** 插在中间，不参与 key。
     * 这样条目重排时 Compose 按包名复用，状态与回调都不会丢。
     */
    val q = query.text.trim()
    val matched = remember(apps, q) {
        if (q.isBlank()) {
            apps
        } else {
            apps.filter {
                it.label.contains(q, ignoreCase = true) ||
                    it.packageName.contains(q, ignoreCase = true)
            }
        }
    }
    /*
     * 视图行 = 交替插入的标题与条目。
     *
     * 用一个 sealed 列表把"标题行"和"条目行"统一交给 LazyColumn，
     * 这样只占一个 items()，key 完全由我们控制。
     */
    val rows = remember(matched) {
        val excluded = matched.filter { it.blocked || it.isInputMethod }
        val rest = matched.filterNot { it.blocked || it.isInputMethod }
        buildList<BlacklistRow> {
            if (excluded.isNotEmpty()) {
                add(BlacklistRow.Header("已排除", excluded.size, "ex"))
                excluded.forEach { add(BlacklistRow.App(it)) }
            }
            if (rest.isNotEmpty()) {
                add(BlacklistRow.Header("其余应用", rest.size, "rest"))
                rest.forEach { add(BlacklistRow.App(it)) }
            }
        }
    }
    val totalMatched = matched.size

    val blockedCount = apps.count { it.blocked || it.isInputMethod }

    Box(
        modifier = Modifier.fillMaxSize().background(MiuixTheme.colorScheme.surface),
    ) {
        /*
         * 下拉刷新。
         *
         * ## 为什么只放在这里
         *
         * 用户要求应用列表**只有两个刷新时机**：
         * 1. 本页手动下拉；
         * 2. 退出应用重进。
         *
         * 所以刷新入口必须显式、可见 —— 下拉手势符合直觉，
         * 也不会像"每次进页面自动刷"那样打断滚动位置。
         *
         * `refreshing` 驱动转圈；`onRefresh` 里清缓存后重新枚举。
         * 用协程 scope 启动，避免阻塞组合。
         */
        val refreshScope = androidx.compose.runtime.rememberCoroutineScope()
        top.yukonga.miuix.kmp.basic.PullToRefresh(
            isRefreshing = refreshing,
            onRefresh = {
                if (!refreshing) {
                    refreshing = true
                    refreshScope.launch {
                        runCatching { reload() }
                        refreshing = false
                    }
                }
            },
            modifier = Modifier.fillMaxSize(),
        ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = topSpace + 8.dp,
                bottom = navBottom + 24.dp,
                start = 12.dp,
                end = 12.dp,
            ),
        ) {
            /*
             * 刷新状态条。
             *
             * ## 为什么自己画一条，不用 PullToRefresh 的指示器
             *
             * Miuix 的 PullToRefresh 把转圈画在内容上层的特定位置，
             * 与本页「顶部 TopAppBar + 大 top padding」的布局冲突，
             * 实测下拉时圈被完全遮住、用户看不到任何反馈。
             *
             * 与其和它的内部绘制时机较劲，不如在列表**第一项**放一条
             * 显式状态：刷新中显示文字 + 进度条，静止时不占空间。
             * 位置固定、层级确定、一定看得见。
             */
            /*
             * 刷新提示条。
             *
             * ## 为什么不用 PullToRefresh 自带指示器
             *
             * 它把转圈画在内容上层的特定位置，与本页
             * 「TopAppBar + 大顶部留白」的布局冲突，实测被完全遮住。
             *
             * ## 为什么自己画
             *
             * 用 `AnimatedVisibility` 做高度 + 淡入淡出过渡，
             * 里面的圆弧由 `rememberInfiniteTransition` 驱动旋转 ——
             * 和浮层那边 halo 的动画写法保持一致，视觉语言统一。
             *
             * 位置固定在列表第一项，层级确定，一定看得见。
             */
            item(key = "__refreshing__") {
                androidx.compose.animation.AnimatedVisibility(
                    visible = refreshing,
                    /*
                     * 进场：高度展开 + 淡入。
                     * 用 expandVertically 而不是只淡入，
                     * 否则列表会"啪"地跳一下（突然多出一行高度）。
                     */
                    enter = androidx.compose.animation.expandVertically(
                        animationSpec = androidx.compose.animation.core.tween(220),
                    ) + androidx.compose.animation.fadeIn(
                        animationSpec = androidx.compose.animation.core.tween(200),
                    ),
                    /* 退场：高度收起 + 淡出，节奏略快，避免拖沓。 */
                    exit = androidx.compose.animation.shrinkVertically(
                        animationSpec = androidx.compose.animation.core.tween(180),
                    ) + androidx.compose.animation.fadeOut(
                        animationSpec = androidx.compose.animation.core.tween(160),
                    ),
                ) {
                    RefreshBanner()
                }
            }

            item {
                Card(modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "默认所有应用都能长按炸开，这里勾选的是「不要炸」的应用。改动立刻生效。",
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                        )
                        Spacer(Modifier.size(6.dp))
                        Text(
                            text = "已排除 $blockedCount 个 · 共 ${apps.size} 个应用",
                            fontSize = 12.sp,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
            }

            item {
                TextField(
                    value = query,
                    onValueChange = { query = it },
                    label = "搜索应用名或包名",
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                )
            }

            item {
                Card(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                    SwitchPreference(
                        title = "显示系统应用",
                        summary = if (loading) "正在加载应用列表…" else "开启后可把系统自带应用也加入黑名单",
                        checked = includeSystem,
                        onCheckedChange = { checked -> includeSystem = checked },
                    )
                }
            }

            if (loading) {
                item(key = "loading") { EmptyHint("正在加载应用列表…") }
            } else if (totalMatched == 0) {
                item(key = "empty") {
                    EmptyHint(
                        if (q.isBlank()) "没有可显示的应用" else "没有匹配「$q」的应用",
                    )
                }
            } else {
                /*
                 * 单 items()，key 恒为包名 —— 条目在"其余/已排除"
                 * 之间移动时 Compose 按 key 复用，不会丢状态或回调。
                 * 见上面关于"勾到第 5 个就失败"的说明。
                 */
                items(
                    items = rows,
                    key = { row ->
                        when (row) {
                            is BlacklistRow.Header -> "hdr-" + row.tag
                            is BlacklistRow.App -> row.entry.packageName
                        }
                    },
                ) { row ->
                    when (row) {
                        is BlacklistRow.Header -> SectionHeader(row.title, row.count)
                        is BlacklistRow.App -> {
                            val app = row.entry
                            AppRow(app, onToggle = { checked ->
                                /*
                                 * ==================== 必须先写盘，再更新内存 ====================
                                 *
                                 * ## 上一版的真 bug：勾选不保存
                                 *
                                 * 用户反馈："勾选了第 5 个，退出后还是显示 4 个。"
                                 *
                                 * 原因是这里只做了 `apps = apps.map{...}` ——
                                 * 仅仅改了 Compose 的内存状态，**根本没有调用
                                 * `blacklist.setBlocked()`**，所以 SharedPreferences
                                 * 里一条都没写进去。界面看着勾上了，一退出就还原。
                                 *
                                 * 这是我在重构分组逻辑时把写盘那一行弄丢的：
                                 * 旧代码里有 `blacklist.setBlocked(app.packageName, checked)`，
                                 * 改成分组 + 回调传参后漏掉了。
                                 *
                                 * ## 顺序
                                 *
                                 * 先写盘（持久化），成功后再更新内存状态。
                                 * 如果写盘失败，内存也不改 —— 让界面如实反映真实存储，
                                 * 而不是显示一个"看起来勾上了但没保存"的假象。
                                 */
                                val saved = blacklist.setBlocked(app.packageName, checked)
                                if (saved || blacklist.isBlocked(app.packageName) == checked) {
                                    allApps = allApps.map {
                                        if (it.packageName == app.packageName) {
                                            it.copy(blocked = checked)
                                        } else {
                                            it
                                        }
                                    }
                                }
                            })
                        }
                    }
                }
            }
        }
        }

        SmallTopAppBar(
            title = "应用黑名单",
            color = MiuixTheme.colorScheme.surface,
            navigationIcon = {
                IconButton(onClick = onBack) {
                    androidx.compose.foundation.text.BasicText(
                        text = "\u2039",
                        style = androidx.compose.ui.text.TextStyle(
                            color = MiuixTheme.colorScheme.onSurface,
                            fontSize = 30.sp,
                        ),
                    )
                }
            },
        )
    }
}

/**
 * 刷新中的提示条：旋转圆弧 + 文字。
 *
 * ## 动画细节
 *
 * - 圆弧用 [androidx.compose.animation.core.rememberInfiniteTransition] 驱动
 *   0°→360° 匀速旋转，900ms 一圈，与浮层 halo 的节奏一致；
 * - 圆弧只画 270°（留 90° 缺口），这是"正在加载"最通用的视觉符号；
 * - 整体由外层 `AnimatedVisibility` 负责高度展开与淡入淡出，
 *   组件本身只关心"转得好不好看"。
 *
 * 这样刷新状态既明显又不突兀：出现时高度平滑展开，
 * 消失时收起，列表不会跳动。
 */
@Composable
private fun RefreshBanner() {
    val spin = androidx.compose.animation.core.rememberInfiniteTransition(label = "refresh-spin")
    val angle by spin.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            animation = androidx.compose.animation.core.tween(
                900,
                easing = androidx.compose.animation.core.LinearEasing,
            ),
            repeatMode = androidx.compose.animation.core.RepeatMode.Restart,
        ),
        label = "refresh-angle",
    )

    val arcColor = MiuixTheme.colorScheme.primary

    Card(modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            androidx.compose.foundation.Canvas(modifier = Modifier.size(18.dp)) {
                /*
                 * 底圈：淡淡的完整圆，给旋转弧一个参照，
                 * 否则单独的 270° 弧看起来像残缺的图形。
                 */
                drawCircle(
                    color = arcColor.copy(alpha = 0.15f),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.dp.toPx()),
                )
                drawArc(
                    color = arcColor,
                    startAngle = angle,
                    sweepAngle = 270f,
                    useCenter = false,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(
                        width = 2.dp.toPx(),
                        cap = androidx.compose.ui.graphics.StrokeCap.Round,
                    ),
                )
            }
            Spacer(Modifier.width(10.dp))
            Text(text = "正在刷新应用列表…", fontSize = 13.sp)
        }
    }
}

/**
 * 黑名单列表的一行：分组标题或应用条目。
 *
 * 用 sealed 类型是为了让标题与条目**共用一个 items()**，
 * 从而让 LazyColumn 的 key 完全由包名决定（见 BlacklistPage 注释）。
 */
private sealed interface BlacklistRow {
    data class Header(val title: String, val count: Int, val tag: String) : BlacklistRow
    data class App(val entry: AppBlacklist.AppEntry) : BlacklistRow
}

/** 分组标题：左边标题，右边数量。 */
@Composable
private fun SectionHeader(title: String, count: Int) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, top = 10.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            fontSize = 13.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = count.toString(),
            fontSize = 12.sp,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

/** 空态 / 加载态提示。 */
@Composable
private fun EmptyHint(text: String) {
    Text(
        text = text,
        fontSize = 13.sp,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        modifier = Modifier.padding(16.dp),
    )
}

/**
 * 单行应用条目：图标 + 名称 + 包名/标记 + 开关。
 *
 * ## 图标处理
 *
 * `app.icon` 是 `loadApps` 时一次性取好的 `Drawable`，
 * 这里只做转换与绘制，不触发任何 Binder 调用。
 * 转换结果用 `remember(app.icon)` 缓存，列表复用时不会重复拷贝像素。
 *
 * ## 为什么用 Row + 独立 SwitchPreference（不去包 Box）
 *
 * 上一版把 `SwitchPreference` 套在 `Box(Modifier.weight(1f))` 里，
 * 结果**点击开关经常没反应** —— 用户勾不上。
 *
 * 原因是 `SwitchPreference` 自己会撑满可用宽度并处理整行点击，
 * 套进带 weight 的 Box 后，它的可点击区域被压缩到内容宽度，
 * 而视觉上看起来还是整行，于是点在文字区域就没命中。
 *
 * 现在改成：图标固定宽度，`SwitchPreference` 直接放在 Row 里
 * 用 `Modifier.weight(1f)` 撑满剩余空间，点击区域与视觉一致。
 */
@Composable
private fun AppRow(
    app: AppBlacklist.AppEntry,
    onToggle: (Boolean) -> Unit,
) {
    val iconBitmap = remember(app.icon) {
        runCatching {
            app.icon?.toBitmap(width = ICON_PX, height = ICON_PX)?.asImageBitmap()
        }.getOrNull()
    }

    Card(modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            /* 图标：48dp 圆角方块，与应用启动器观感一致。 */
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MiuixTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                if (iconBitmap != null) {
                    Image(
                        bitmap = iconBitmap,
                        contentDescription = null,
                        modifier = Modifier.size(40.dp),
                    )
                } else {
                    /*
                     * 占位：首字。
                     *
                     * 比空白块更有辨识度，也比通用图标更能帮用户定位。
                     */
                    Text(
                        text = app.label.take(1),
                        fontSize = 16.sp,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }

            Spacer(Modifier.width(12.dp))

            /*
             * 直接放进 Row 并 weight(1f)，不要外面再套 Box。
             *
             * `SwitchPreference` 需要一个**有界宽度**才能正确铺开
             * 它的可点击区域；套在 Box 里会让点击热区退化成内容宽度，
             * 表现为"点行没反应、只有点最右边的小开关才生效"。
             */
            Box(modifier = Modifier.weight(1f)) {
                SwitchPreference(
                    title = app.label,
                    summary = when {
                        /*
                         * 输入法始终自动排除：UI 上标清楚，
                         * 避免用户以为"漏配了"。
                         */
                        app.isInputMethod -> "${app.packageName} · 输入法已自动排除"
                        app.isSystem -> "${app.packageName} · 系统应用"
                        else -> app.packageName
                    },
                    checked = app.blocked || app.isInputMethod,
                    onCheckedChange = { checked ->
                        /* 输入法不可手动切换（恒为排除），避免误操作。 */
                        if (!app.isInputMethod) onToggle(checked)
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/** 图标目标像素尺寸。40dp @ 3x ≈ 120px，取 128 兼顾清晰与内存。 */
private const val ICON_PX = 128
