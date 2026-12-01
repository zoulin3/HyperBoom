package com.hyperboom.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hyperboom.R
import com.hyperboom.core.StartupCheck
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.ChevronForward
import top.yukonga.miuix.kmp.icon.extended.GridView
import top.yukonga.miuix.kmp.icon.extended.Settings
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 引导流程：三页。
 *
 * | 页 | 内容 |
 * |---|---|
 * | 0 | 应用图标 + 名称 + 「下一步」 |
 * | 1 | 全部权限状态（绿=已开启 / 红=未开启 / 橙=可选未开） |
 * | 2 | 结果页：全部就绪或「部分激活」说明 |
 *
 * 页间切换用横向滑入滑出，第三页结束直接过渡回主界面。
 */
@Composable
fun PermissionGuidePage(
    context: android.content.Context,
    onFinish: () -> Unit,
    onSkip: () -> Unit,
) {
    var page by remember { mutableIntStateOf(0) }
    var items by remember { mutableStateOf(emptyList<StartupCheck.Item>()) }
    var tick by remember { mutableIntStateOf(0) }

    /* 每次回到本页都重查一次：用户可能刚从系统设置授权回来。 */
    LaunchedEffect(tick, page) {
        if (page == 1 || page == 2) items = StartupCheck.run(context)
    }

    val statusBarHeight = rememberStatusBarHeight()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MiuixTheme.colorScheme.surface)
            .padding(top = statusBarHeight),
    ) {
        AnimatedContent(
            targetState = page,
            /*
             * 方向必须跟着「前进 / 后退」变，否则点上一步时新页面还是
             * 从右边滑进来，看起来像又往前走了一页。
             *
             * AnimatedContent 的 transitionSpec 里能拿到 targetState（要去哪页）
             * 与 initialState（从哪页来），比大小就知道方向：
             * - 前进：新页从右侧进，旧页往左退；
             * - 后退：新页从左侧进，旧页往右退。
             */
            transitionSpec = {
                val forward = targetState > initialState
                val enter = slideInHorizontally(tween(260)) { full ->
                    if (forward) full / 3 else -full / 3
                } + fadeIn(tween(260))
                val exit = slideOutHorizontally(tween(260)) { full ->
                    if (forward) -full / 3 else full / 3
                } + fadeOut(tween(200))
                enter togetherWith exit
            },
            label = "guide-page",
        ) { current ->
            when (current) {
                0 -> WelcomePage(onNext = { page = 1 })
                1 -> PermissionStatusPage(
                    context = context,
                    items = items,
                    onRefresh = { tick++ },
                    onBack = { page = 0 },
                    onNext = { tick++; page = 2 },
                )
                else -> ResultPage(
                    context = context,
                    items = items,
                    onBack = { page = 1 },
                    onFinish = onFinish,
                )
            }
        }

        /*
         * 右上角「跳过」：纯文字、**无背景**（TextButton 在 Miuix 里本来就
         * 不画底色，这里也不用再包一层容器），只在第一、二页出现。
         */
        /*
         * 「跳过」只在权限页（第 1 页）出现。
         *
         * 首屏按用户的界面要求是纯展示（图标 + 名称居中），
         * 右上角再挂一个跳过会让画面重心偏移，也削弱了
         * 「下一步」这个唯一动作。
         */
        if (page == 1) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                Text(
                    text = "跳过",
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onSkip)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    fontSize = 15.sp,
                    color = MiuixTheme.colorScheme.primary,
                )
            }
        }
    }
}

/* ==================== 第 1 页：欢迎 ==================== */

@Composable
private fun WelcomePage(onNext: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        /*
         * 图标 + 名称整体**垂直居中在屏幕**。
         *
         * ## 为什么用 Box(weight) + Center 而不是 top padding
         *
         * 原来靠 `Spacer(96.dp)` 顶下来，位置是死的：
         * 屏幕越高，视觉重心越偏上。现在让中间这块占满
         * 「按钮以上的全部空间」并居中，任何分辨率下都在正中。
         *
         * 按钮固定在底部（不参与居中），这样「下一步」的位置
         * 和前两页的操作区保持一致，翻页时按钮不会跳。
         */
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                /*
                 * 图标加大到 148dp。
                 *
                 * 首屏没有任何说明文字，只靠图标 + 名称撑住画面，
                 * 原来 112dp 在居中布局里会显得偏小、四周发空。
                 */
                Image(
                    painter = painterResource(R.drawable.ic_guide_app),
                    contentDescription = null,
                    modifier = Modifier
                        .size(148.dp)
                        .clip(RoundedCornerShape(34.dp)),
                    contentScale = ContentScale.Crop,
                )

                Spacer(Modifier.height(28.dp))

                /* 只留应用名，简介已按要求去掉。 */
                Text(
                    text = "HyperBoom",
                    fontSize = 34.sp,
                    lineHeight = 42.sp,
                    fontWeight = FontWeight.Bold,
                    color = MiuixTheme.colorScheme.onBackground,
                )
            }
        }

        PrimaryButton(text = "下一步", onClick = onNext)

        Spacer(Modifier.height(28.dp))
    }
}

/* ==================== 第 2 页：权限状态 ==================== */

@Composable
private fun PermissionStatusPage(
    context: android.content.Context,
    items: List<StartupCheck.Item>,
    onRefresh: () -> Unit,
    onBack: () -> Unit,
    onNext: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            /*
             * 这一页的头部（图标 + 标题）与第一屏保持**一致的占位**：
             * 同样的顶部留白、同样的居中排列，翻页时视觉重心不会跳。
             */
            Spacer(Modifier.height(96.dp))

            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    imageVector = MiuixIcons.Demibold.Settings,
                    contentDescription = null,
                    tint = MiuixTheme.colorScheme.onBackground,
                    modifier = Modifier.size(56.dp),
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "准备工作",
                    fontSize = 24.sp,
                    lineHeight = 30.sp,
                    fontWeight = FontWeight.Bold,
                    color = MiuixTheme.colorScheme.onBackground,
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "下面几项都开启后才能正常使用",
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }

            Spacer(Modifier.height(24.dp))

            /* 全部列出（含已开启项），用底色区分状态。 */
            items.forEach { item ->
                StatusCard(
                    item = item,
                    /*
                     * 能点跳转的项由 Item.fix 决定：悬浮窗、省电策略、
                     * 通知都有直达页；LSPosed 与 root 没有系统页面可跳，
                     * fix 为 null，卡片也就不显示右侧箭头。
                     */
                    onClick = item.fix?.let {
                        {
                            it.invoke(context)
                            onRefresh()
                        }
                    },
                )
                Spacer(Modifier.height(8.dp))
            }
        }

        Column(modifier = Modifier.padding(horizontal = 16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                /* 上一步用无背景的文字按钮，与主按钮拉开层级。 */
                TextButton(
                    text = "上一步",
                    onClick = onBack,
                    modifier = Modifier.weight(1f),
                )
                Box(modifier = Modifier.weight(1f)) {
                    PrimaryButton(text = "下一步", onClick = onNext)
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

/**
 * 一项权限状态卡。
 *
 * 配色规则：绿=已开启、红=未开启、橙=可选未开启。
 * 右侧箭头只在**可点击**时出现，表示「点进去能改」。
 */
@Composable
private fun StatusCard(item: StartupCheck.Item, onClick: (() -> Unit)?) {
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val (bg, fg) = when (item.level) {
        StartupCheck.Level.OK ->
            if (isDark) Color(0xFF1A3825) to Color(0xFFEAF8ED)
            else Color(0xFFDFFAE4) to Color(0xFF0A1F10)
        StartupCheck.Level.MISSING ->
            if (isDark) Color(0xFF3A1A1A) to Color(0xFFF8EAEA)
            else Color(0xFFFFE0E0) to Color(0xFF1F0A0A)
        StartupCheck.Level.OPTIONAL ->
            if (isDark) Color(0xFF3A2A10) to Color(0xFFF8F0E4)
            else Color(0xFFFFF0D8) to Color(0xFF1F1606)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                color = fg,
            )
            /*
             * 提示只在**未就绪**时显示。
             *
             * 已经开好的项再挂一句「点进去选无限制」纯属噪音，
             * 而且会让"全绿"的结果页看起来还没搞定。
             */
            if (item.hint != null && item.level != StartupCheck.Level.OK) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = item.hint,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = fg.copy(alpha = 0.7f),
                )
            }
        }
        if (onClick != null) {
            Icon(
                imageVector = MiuixIcons.Demibold.ChevronForward,
                contentDescription = null,
                tint = fg.copy(alpha = 0.55f),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/* ==================== 第 3 页：结果 ==================== */

@Composable
private fun ResultPage(
    context: android.content.Context,
    items: List<StartupCheck.Item>,
    onBack: () -> Unit,
    onFinish: () -> Unit,
) {
    val ready = StartupCheck.requiredReady(items)
    val lsp = com.hyperboom.core.HookMark.state(context)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        /*
         * 头部与第一屏保持一致：**同样的图标尺寸、同样的居中方式**。
         *
         * 之前这里是 88dp + 固定 72dp 顶部留白，和首屏（148dp、居中）
         * 完全对不上，从第 2 页翻过来时图标会突然缩小、位置也往上跳，
         * 看起来像"换了个应用"。
         *
         * 现在同样用 Box(weight) + Center：中间这块占满按钮以上的
         * 全部空间并垂直居中，任何分辨率下重心都稳定。
         */
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Image(
                    painter = painterResource(R.drawable.ic_guide_app),
                    contentDescription = null,
                    modifier = Modifier
                        .size(148.dp)
                        .clip(RoundedCornerShape(34.dp)),
                    contentScale = ContentScale.Crop,
                )

                Spacer(Modifier.height(28.dp))

                Text(
                    text = if (ready) "全部就绪" else "部分激活",
                    fontSize = 34.sp,
                    lineHeight = 42.sp,
                    fontWeight = FontWeight.Bold,
                    color = MiuixTheme.colorScheme.onBackground,
                )

                Spacer(Modifier.height(10.dp))

                Text(
                    text = when {
                        ready -> "长按屏幕上的文字试试看"
                        else -> "还有必备项没开启，补齐后长按才能用"
                    },
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    textAlign = TextAlign.Center,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }

        if (ready) {
            PrimaryButton(text = "开始使用", onClick = onFinish)
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TextButton(text = "上一步", onClick = onBack, modifier = Modifier.weight(1f))
                Box(modifier = Modifier.weight(1f)) {
                    PrimaryButton(text = "仍要进入", onClick = onFinish)
                }
            }
        }

        Spacer(Modifier.height(28.dp))
    }
}

/* ==================== 通用按钮 ==================== */

/** MIUI 风格的蓝色主按钮：所有引导页共用，保证视觉一致。 */
@Composable
private fun PrimaryButton(text: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = ButtonDefaults.buttonColorsPrimary(),
    ) {
        Text(text = text, fontSize = 16.sp, fontWeight = FontWeight.Medium)
    }
}
