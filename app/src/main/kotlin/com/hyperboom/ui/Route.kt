package com.hyperboom.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.hyperboom.core.Prefs
import kotlinx.serialization.Serializable
import top.yukonga.miuix.kmp.nav.core.NavKey

/** 返回栈路由。必须 @Serializable：rememberNavBackStack 会把栈存进 Bundle。 */
@Serializable
sealed interface Route : NavKey {
    @Serializable
    data object Main : Route

    @Serializable
    data object BugReport : Route

    @Serializable
    data object CrashList : Route

    @Serializable
    data object LogView : Route

    /** 调试模式日志：实时查看无障碍事件/屏幕/选词/弹窗/触摸的完整现场。 */
    @Serializable
    data object DebugLog : Route

    @Serializable
    data object Blacklist : Route

    @Serializable
    data object CaptureHistory : Route

    /** 关于：版本与开源许可。 */
    @Serializable
    data object About : Route

    /** 外观：主题、液态玻璃、悬浮底栏、预测性返回。 */
    @Serializable
    data object Appearance : Route

    /** 识别球调参（二级页，含实时预览）。 */
    @Serializable
    data object OrbTune : Route

    /** 实验性功能：区域规避等尚未稳定的能力。 */
    @Serializable
    data object Experimental : Route

    /** 区域规避的编辑页：给某个应用调这块区域的大小。 */
    @Serializable
    data class HoldRegionEdit(val packageName: String) : Route

    /** An attribution detail page, using the same predictive-back stack. */
    @Serializable
    data class License(val libraryId: String) : Route

}

/**
 * 设置的可观察包装。
 *
 * 为什么不直接用 StateFlow：这些值都是"改一下立刻要重组"的简单标量，
 * Compose 的 MutableState 最省事，也避免在 Compose 里收集 Flow 的样板。
 * 写入时同步落 SharedPreferences，读取方（服务）拿到的是同一份值。
 */
class AppSettings(private val prefs: Prefs) {

    var masterEnabled by mutableStateOf(prefs.masterEnabled)
    var longPressMs by mutableIntStateOf(prefs.longPressMs)
    var slopPx by mutableIntStateOf(prefs.slopPx)
    var thumbHoldExtraMs by mutableIntStateOf(prefs.thumbHoldExtraMs)
    var thumbJitterPx by mutableFloatStateOf(prefs.thumbJitterPx)
    var haptic by mutableStateOf(prefs.haptic)
    var expandOnDrag by mutableStateOf(prefs.expandOnDrag)
    var contextChars by mutableIntStateOf(prefs.contextChars)
    var autoCopy by mutableStateOf(prefs.autoCopy)
    var pauseOnScreenOff by mutableStateOf(prefs.pauseOnScreenOff)
    var rootFallbackEnabled by mutableStateOf(prefs.rootFallbackEnabled)
    var ocrFallbackEnabled by mutableStateOf(prefs.ocrFallbackEnabled)
    var glassEnabled by mutableStateOf(prefs.glassEnabled)
    var floatingBar by mutableStateOf(prefs.floatingBar)
    var themeMode by mutableIntStateOf(prefs.themeMode)

    /** 大爆炸选中词块的配色方案（[com.hyperboom.core.SelectionPalette]）。 */
    var selectionPalette by mutableIntStateOf(prefs.selectionPalette)
    var showBall by mutableStateOf(prefs.showBall)
    var debugMode by mutableStateOf(prefs.debugMode)
    var logLevel by mutableIntStateOf(prefs.logLevel)
    var guideDismissed by mutableStateOf(prefs.guideDismissed)
    var webSearchEngine by mutableIntStateOf(prefs.webSearchEngine)
    var dictSearchEngine by mutableIntStateOf(prefs.dictSearchEngine)
    var predictiveBack by mutableStateOf(true)

    /** 实验性：区域规避开关。 */
    var holdRegionEnabled by mutableStateOf(prefs.holdRegionEnabled)

    /** 实验性：区域规避规则。 */
    var holdRegionRules by mutableStateOf(prefs.holdRegionRules)

    fun persistHoldRegionEnabled(value: Boolean) {
        holdRegionEnabled = value
        prefs.holdRegionEnabled = value
    }

    fun persistHoldRegionRules(value: List<com.hyperboom.core.HoldRegionGuard.Rule>) {
        holdRegionRules = value
        prefs.holdRegionRules = value
    }
    fun persistMaster(value: Boolean) {
        masterEnabled = value
        prefs.masterEnabled = value
    }

    fun persistLongPress(value: Int) {
        longPressMs = value
        prefs.longPressMs = value
    }

    fun persistSlop(value: Int) {
        slopPx = value
        prefs.slopPx = value
    }

    /** 拇指判定：额外停留时长（ms）。 */
    fun persistThumbHold(value: Int) {
        thumbHoldExtraMs = value
        prefs.thumbHoldExtraMs = value
    }

    /** 拇指判定：抖动容差（px）。 */
    fun persistThumbJitter(value: Float) {
        thumbJitterPx = value
        prefs.thumbJitterPx = value
    }

    fun persistHaptic(value: Boolean) {
        haptic = value
        prefs.haptic = value
    }

    fun persistExpandOnDrag(value: Boolean) {
        expandOnDrag = value
        prefs.expandOnDrag = value
    }




    fun persistContextChars(value: Int) {
        contextChars = value
        prefs.contextChars = value
    }

    fun persistAutoCopy(value: Boolean) {
        autoCopy = value
        prefs.autoCopy = value
    }

    fun persistPauseOnScreenOff(value: Boolean) {
        pauseOnScreenOff = value
        prefs.pauseOnScreenOff = value
    }

    fun persistRootFallback(value: Boolean) {
        rootFallbackEnabled = value
        prefs.rootFallbackEnabled = value
    }

    fun persistOcrFallback(value: Boolean) {
        ocrFallbackEnabled = value
        prefs.ocrFallbackEnabled = value
    }

    fun persistGlass(value: Boolean) {
        glassEnabled = value
        prefs.glassEnabled = value
    }

    fun persistFloatingBar(value: Boolean) {
        floatingBar = value
        prefs.floatingBar = value
    }

    fun persistTheme(value: Int) {
        themeMode = value
        prefs.themeMode = value
    }

    /**
     * 切换大爆炸选中色。
     *
     * 同时写三处，缺一处就会「设置页选了、面板没变」：
     * 1. 本状态（设置页自身要立刻显示新选中项）；
     * 2. SharedPreferences（重启/服务端读的是这份）；
     * 3. [com.hyperboom.core.SelectionPalette] 的 Compose state（浮层绘制读的是它）。
     */
    fun persistSelectionPalette(value: Int) {
        val safe = com.hyperboom.core.SelectionPalette.entries
            .firstOrNull { it.id == value }?.id
            ?: com.hyperboom.core.SelectionPalette.DEEP_BLUE
        selectionPalette = safe
        prefs.selectionPalette = safe
        com.hyperboom.core.SelectionPalette.select(safe)
    }

    fun persistShowBall(value: Boolean) {
        showBall = value
        prefs.showBall = value
    }

    /** 调试模式：写入持久化并立刻通知 DebugTrace 切换。 */
    fun persistGuideDismissed(value: Boolean) {
        guideDismissed = value
        prefs.guideDismissed = value
    }

    /** 设置日志级别并立刻让 BoomLog 生效。 */
    fun persistLogLevel(value: Int) {
        logLevel = value
        prefs.logLevel = value
        com.hyperboom.core.BoomLog.applyLevel(value)
        /*
         * 调试模式 = 完整日志，两者保持同步：
         * 选「调试模式」时同时打开 DebugTrace 的现场采集，
         * 选其他级别时关掉它（DebugTrace 本身有开销）。
         */
        val full = value == 1
        if (debugMode != full) {
            debugMode = full
            prefs.debugMode = full
            com.hyperboom.core.DebugTrace.setEnabled(full)
        }
    }

    fun persistDebugMode(value: Boolean) {
        debugMode = value
        prefs.debugMode = value
        com.hyperboom.core.DebugTrace.setEnabled(value)
    }


    fun persistWebSearchEngine(value: Int) {
        webSearchEngine = value
        prefs.webSearchEngine = value
    }

    fun persistDictSearchEngine(value: Int) {
        dictSearchEngine = value
        prefs.dictSearchEngine = value
    }

    fun persistPredictiveBack(value: Boolean) {
        predictiveBack = value
    }
}

@Composable
fun rememberAppSettings(prefs: Prefs): AppSettings = remember(prefs) { AppSettings(prefs) }
