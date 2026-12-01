package com.hyperboom.ui

import com.hyperboom.R

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.animation.togetherWith
import androidx.compose.animation.AnimatedContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.TopAppBarDefaults
import top.yukonga.miuix.kmp.nav.core.NavDisplay
import top.yukonga.miuix.kmp.nav.core.NavDisplayEffects
import top.yukonga.miuix.kmp.nav.core.rememberNavBackStack
import top.yukonga.miuix.kmp.nav.core.rememberNavSystemCornerRadius
import top.yukonga.miuix.kmp.nav.transition.NavSwipeDirection
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

/**
 * 应用根：主题 → 返回栈 → 一级页 / 二级页。
 *
 * 主题控制器只有这一层创建，子页面不再套 MiuixTheme（嵌套会让深色模式
 * 落不到同一份 controller 上）。
 */
@Composable
fun AppRoot() {
    val context = LocalContext.current
    val prefs = remember(context) { com.hyperboom.HyperBoomApp.prefs(context) }
    val settings = rememberAppSettings(prefs)

    val mode = when (settings.themeMode) {
        1 -> ColorSchemeMode.Light
        2 -> ColorSchemeMode.Dark
        else -> ColorSchemeMode.System
    }
    val controller = remember(mode) { ThemeController(colorSchemeMode = mode) }

    MiuixTheme(controller = controller) {
        /*
         * ==================== 启动自检 + 强制开启总开关 ====================
         *
         * 总开关已从界面移除。规则是：**激活模块 + 给 root 后强制开启**。
         *
         * 每次进入应用都跑一遍检查：
         * - 全部就绪 → 把 masterEnabled 置为 true 并启动服务（不等用户点）；
         * - 有缺项   → 显示引导页，用户可逐项去开启，也可右上角跳过。
         *
         * 跳过只影响**这一次**：下次冷启动仍会检查，因为缺权限时功能确实不能用。
         * 想要彻底不打扰，在引导页点「不再提示」（写 prefs 的 guide_dismissed）。
         */
        val context = LocalContext.current

        /*
         * ==================== 引导只弹一次 ====================
         *
         * guideVisible 的初值直接来自持久化的 guideDismissed，并且在**跳过 /
         * 完成**时立刻写回 prefs。之前只改内存状态，下次冷启动又读回 false，
         * 于是每次打开都弹引导 —— 用户反馈的正是这个。
         */
        var guideVisible by remember { mutableStateOf(!settings.guideDismissed) }
        var guideTick by remember { mutableIntStateOf(0) }

        /* 每次进入检查一次：必备项齐全就强制开启总开关。 */
        androidx.compose.runtime.LaunchedEffect(guideTick) {
            val items = com.hyperboom.core.StartupCheck.run(context)
            val allOk = com.hyperboom.core.StartupCheck.requiredReady(items)
            if (allOk && !settings.masterEnabled) {
                settings.persistMaster(true)
                com.hyperboom.service.BoomRunService.start(context)
            }
            /*
             * 两个开关已从界面删除，改为**强制开启**：
             * - 灭屏暂停监听：保留它（灭屏停监听能省电，亮屏自动恢复）；
             * - root 触摸监听：长按判定必须走它，关掉整个功能就废了。
             */
            if (!settings.pauseOnScreenOff) settings.persistPauseOnScreenOff(true)
            if (!settings.rootFallbackEnabled) settings.persistRootFallback(true)
        }

        /*
         * ==================== 启动图标遮罩 ====================
         *
         * 包一层 Box：底下是正常的引导/主界面，上面压一层遮罩。
         * 冷启动时先看到应用图标，再淡出露出真实界面 ——
         * 掩盖首帧还没有内容的那一小段白屏/闪烁。
         *
         * 遮罩自己管自己的显隐与透明度，不需要外面传状态。
         */
        Box(modifier = Modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = guideVisible,
            transitionSpec = {
                (androidx.compose.animation.fadeIn(
                    androidx.compose.animation.core.tween(320),
                ) + androidx.compose.animation.scaleIn(
                    androidx.compose.animation.core.tween(320),
                    initialScale = 0.96f,
                )).togetherWith(
                    androidx.compose.animation.fadeOut(
                        androidx.compose.animation.core.tween(220),
                    ),
                )
            },
            label = "guide-to-main",
        ) { showGuide ->
            if (showGuide) {
                PermissionGuidePage(
                    context = context,
                    onFinish = {
                        /* 无论完成还是跳过，都写持久化 —— 只弹一次。 */
                        settings.persistGuideDismissed(true)
                        guideVisible = false
                    },
                    onSkip = {
                        settings.persistGuideDismissed(true)
                        guideVisible = false
                    },
                )
            } else {
                AppNavHost(settings)
            }
        }

        SplashOverlay()
        }
    }
}

/**
 * 冷启动图标遮罩。
 *
 * ## 形态
 *
 * 铺满全屏的纯色底 + 居中应用图标，**和引导首屏同一张图、同一尺寸**
 * （`ic_guide_app` / 148dp / 34dp 圆角）—— 遮罩淡出后引导页
 * 接着出现，视觉上图标"原地留下"，不会有二次入场感。
 *
 * ## 为什么用 rememberSaveable
 *
 * 转屏、切主题会重组 AppRoot，但那是**同一次启动**，
 * 不该再放一遍遮罩。rememberSaveable 把"已经放过"这件事存进
 * saved state，配置变更后依然是 false。
 *
 * 冷启动时 saved state 是空的，所以每个新进程仍会正常播放一次。
 *
 * ## 时长
 *
 * 停留 [SPLASH_HOLD_MS] 之后淡出 [SPLASH_FADE_MS]。
 * 总时长控制在 0.7 秒内 —— 再久就成了拖慢启动，
 * 而不是"遮住首帧"。
 */
@Composable
private fun SplashOverlay() {
    /* 是否还显示遮罩；配置变更后保持"已放完"。 */
    var visible by rememberSaveable { mutableStateOf(true) }
    if (!visible) return

    val alpha = remember { Animatable(1f) }

    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(SPLASH_HOLD_MS)
        alpha.animateTo(0f, tween(SPLASH_FADE_MS))
        visible = false
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .alpha(alpha.value)
            .background(MiuixTheme.colorScheme.surface),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            painter = painterResource(R.drawable.ic_guide_app),
            contentDescription = null,
            modifier = Modifier
                .size(148.dp)
                .clip(RoundedCornerShape(34.dp)),
            contentScale = ContentScale.Crop,
        )
    }
}

/**
 * 遮罩停留时长。够看清图标，又不拖慢进主界面。
 *
 * 注意用 **Long**：`kotlinx.coroutines.delay` 只接受 `Long` 或 `Duration`，
 * 传 `Int` 会直接编译失败。
 */
private const val SPLASH_HOLD_MS = 380L

/**
 * 遮罩淡出时长。
 *
 * 这个是给 `tween(...)` 用的，而 Compose 的 `tween` 参数是 **Int**。
 * 两个库要求不同，所以两个常量必须分开类型，不能合用一个。
 */
private const val SPLASH_FADE_MS = 300

@Composable
private fun AppNavHost(settings: AppSettings) {
    val backStack = rememberNavBackStack<Route>(Route.Main)
    val predictiveBack = settings.predictiveBack
    val swipeDismiss = if (predictiveBack) {
        NavSwipeDirection.LeftToRight
    } else {
        NavSwipeDirection.None
    }
    val push: (Route) -> Unit = { route -> if (route !in backStack) backStack.add(route) }
    val pop: () -> Unit = { if (backStack.size > 1) backStack.removeLastOrNull() }
    val canPop = backStack.size > 1

    Scaffold(modifier = Modifier.fillMaxSize()) { _ ->
        NavDisplay(
            backStack = backStack,
            modifier = Modifier.fillMaxSize(),
            effects = NavDisplayEffects(cornerClipRadius = rememberNavSystemCornerRadius()),
            onBack = pop,
        ) {
            entry<Route.Main>(swipeDismiss = NavSwipeDirection.None) {
                MainScreen(settings = settings, onOpen = push)
            }
            entry<Route.BugReport>(swipeDismiss = swipeDismiss) {
                BugReportPage(settings = settings, onBack = pop)
            }
            entry<Route.CrashList>(swipeDismiss = swipeDismiss) {
                CrashListPage(onBack = pop)
            }
            entry<Route.LogView>(swipeDismiss = swipeDismiss) {
                LogViewPage(onBack = pop)
            }
            entry<Route.DebugLog>(swipeDismiss = swipeDismiss) {
                DebugLogPage(settings = settings, onBack = pop)
            }
            entry<Route.Blacklist>(swipeDismiss = swipeDismiss) {
                BlacklistPage(onBack = pop)
            }
            entry<Route.CaptureHistory>(swipeDismiss = swipeDismiss) {
                CaptureHistoryPage(onBack = pop)
            }
            entry<Route.About>(swipeDismiss = swipeDismiss) {
                AboutPage(onBack = pop, onOpen = push)
            }
            entry<Route.License>(swipeDismiss = swipeDismiss) { route ->
                OpenSourceLicensePage(libraryId = route.libraryId, onBack = pop)
            }
            entry<Route.Appearance>(swipeDismiss = swipeDismiss) {
                AppearancePage(settings = settings, onBack = pop)
            }
            entry<Route.OrbTune>(swipeDismiss = swipeDismiss) {
                OrbTunePage(onBack = pop)
            }
            entry<Route.Experimental>(swipeDismiss = swipeDismiss) {
                ExperimentalPage(settings = settings, onBack = pop, onOpen = push)
            }
            entry<Route.HoldRegionEdit>(swipeDismiss = swipeDismiss) { route ->
                HoldRegionEditPage(
                    settings = settings,
                    packageName = route.packageName,
                    onBack = pop,
                )
            }

        }

        // 关闭预测性返回时必须另挂处理器，见 skill references/detail-nav.md 第 5 节。
        if (!predictiveBack) {
            val navEventState = rememberNavigationEventState(NavigationEventInfo.None)
            NavigationBackHandler(
                state = navEventState,
                isBackEnabled = canPop,
                onBackCompleted = pop,
            )
        }
    }
}
