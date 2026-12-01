package com.hyperboom.core

import android.content.Context
import android.content.SharedPreferences

/**
 * 全部持久化配置的唯一入口。
 *
 * 约定（沿用 Nova Text 的 AGENTS 规则）：不要在别处散落 SharedPreferences 读取，
 * 新增开关一律加到这里，UI 通过 [StateFlow] 观察，服务通过 [snapshot] 取当前值。
 */
class Prefs(context: Context) {

    private val sp: SharedPreferences =
        context.applicationContext.getSharedPreferences("hyperboom", Context.MODE_PRIVATE)

    /** 实验性：区域规避总开关。 */
    var holdRegionEnabled: Boolean
        get() = sp.getBoolean(K_HOLD_REGION_ENABLED, false)
        set(value) = sp.edit().putBoolean(K_HOLD_REGION_ENABLED, value).apply()

    /** 实验性：区域规避规则列表。存储格式见 [K_HOLD_REGION_RULES]。 */
    var holdRegionRules: List<com.hyperboom.core.HoldRegionGuard.Rule>
        get() = parseHoldRegionRules(sp.getString(K_HOLD_REGION_RULES, "").orEmpty())
        set(value) = sp.edit().putString(K_HOLD_REGION_RULES, formatHoldRegionRules(value)).apply()

    var masterEnabled: Boolean
        get() = sp.getBoolean(K_MASTER, false)
        set(value) = sp.edit().putBoolean(K_MASTER, value).apply()

    var longPressMs: Int
        get() = sp.getInt(K_LONG_PRESS, 2500)
        set(value) = sp.edit().putInt(K_LONG_PRESS, value.coerceIn(200, 4000)).apply()

    /**
     * 位移容差（px）。
     *
     * 默认从 24 放宽到 60：手指按住 2 秒几乎不可能不动，
     * 24px 在 520dpi 屏上只有 1.2mm，稍微抖一下就超过 →
     * 判定被取消，用户看到的就是"大部分应用长按没反应"。
     */
    var slopPx: Int
        get() = sp.getInt(K_SLOP, 60)
        set(value) = sp.edit().putInt(K_SLOP, value.coerceIn(6, 200)).apply()

    /**
     * 拇指判定：**额外停留时长**（ms）。
     *
     * ## 为什么是时长
     * 本机触摸屏不上报触点面积（驱动不填充 ABS_MT_TOUCH_MAJOR），
     * 面积判据在这一类设备上无法工作。
     *
     * 但拇指肚按压有一个稳定的物理特征：**人自然停留更久**。
     * 这个值叠加在常规长按时长之上：
     * 例如长按 1300ms + 额外 200ms = 实际要按满 1500ms 才炸。
     *
     * 0 表示不额外要求（只用 baseLongPressMs）。
     */
    var thumbHoldExtraMs: Int
        get() = sp.getInt(K_THUMB_HOLD, 200)
        set(value) = sp.edit().putInt(K_THUMB_HOLD, value.coerceIn(0, 2000)).apply()

    /**
     * 拇指判定：**抖动容差**（px）。
     *
     * 拇指肚接触面大、重心稳，按下后位移很小；
     * 指尖着力点小，按下瞬间容易偏移出几个像素甚至更多。
     *
     * 按下期间的最大位移超过该值 → 判为"指尖/滑动手势"，不炸。
     *
     * 0 表示不检查抖动。
     */
    var thumbJitterPx: Float
        get() = sp.getFloat(K_THUMB_JITTER, 12f)
        set(value) = sp.edit().putFloat(K_THUMB_JITTER, value.coerceIn(0f, 100f)).apply()


    var haptic: Boolean
        get() = sp.getBoolean(K_HAPTIC, true)
        set(value) = sp.edit().putBoolean(K_HAPTIC, value).apply()

    var expandOnDrag: Boolean
        get() = sp.getBoolean(K_EXPAND, true)
        set(value) = sp.edit().putBoolean(K_EXPAND, value).apply()

    /** 取词时向上下各扩展多少个字符，用于凑出便于炸开的完整句子。 */
    var contextChars: Int
        get() = sp.getInt(K_CONTEXT, 50)
        set(value) = sp.edit().putInt(K_CONTEXT, value.coerceIn(0, 200)).apply()

    var autoCopy: Boolean
        get() = sp.getBoolean(K_AUTO_COPY, true)
        set(value) = sp.edit().putBoolean(K_AUTO_COPY, value).apply()

    var glassEnabled: Boolean
        get() = sp.getBoolean(K_GLASS, true)
        set(value) = sp.edit().putBoolean(K_GLASS, value).apply()

    /**
     * 大爆炸「选中词块」配色方案（见 [SelectionPalette]）。
     *
     * 0 = 深蓝（默认，白字对比 5.73）/ 1 = 青瓷（白字对比 4.91）。
     * 改这里只影响大爆炸面板的选中态与选区框，不影响应用主题色。
     */
    var selectionPalette: Int
        get() = sp.getInt(K_SELECTION_PALETTE, SelectionPalette.DEEP_BLUE)
        set(value) = sp.edit().putInt(K_SELECTION_PALETTE, value).apply()

    var floatingBar: Boolean
        get() = sp.getBoolean(K_FLOATING, true)
        set(value) = sp.edit().putBoolean(K_FLOATING, value).apply()

    var themeMode: Int
        get() = sp.getInt(K_THEME, 0)
        set(value) = sp.edit().putInt(K_THEME, value.coerceIn(0, 2)).apply()

    var touchDevicePath: String?
        get() = sp.getString(K_TOUCH_DEVICE, null)
        set(value) = sp.edit().putString(K_TOUCH_DEVICE, value).apply()

    /**
     * 灭屏时暂停触摸监听（默认开）。
     *
     * 灭屏状态下没法长按屏幕，监听纯属空转；停掉 `cat` 子进程后
     * 本应用在灭屏期间不持有任何输入 fd，也不参与任何唤醒。
     */
    var pauseOnScreenOff: Boolean
        get() = sp.getBoolean(K_PAUSE_SCREEN_OFF, true)
        set(value) = sp.edit().putBoolean(K_PAUSE_SCREEN_OFF, value).apply()

    /**
     * 是否启用 root 触摸监听作为回退（默认开）。
     *
     * 装了 LSPosed 模块时建议关掉：LSP 链路不读 evdev、不需要常驻监听，
     * 是真正的零开销。关掉后本服务只剩浮层宿主作用。
     */
    var rootFallbackEnabled: Boolean
        get() = sp.getBoolean(K_ROOT_FALLBACK, true)
        set(value) = sp.edit().putBoolean(K_ROOT_FALLBACK, value).apply()

    /**
     * OCR 兜底取词（默认开）。
     *
     * ## 为什么默认开
     * 有些应用的文字**根本不在节点树里** —— 微信聊天气泡是自绘的，
     * 节点树返回 `no_text`。关掉这个开关等于"微信长按永远炸不开"。
     *
     * 开启后的行为：节点树取不到文字时，截触点附近一块图做离线识别。
     * 仅由 PP-OCRv6 small 在本机识别，不联网、不调用系统识别服务。
     */
    var ocrFallbackEnabled: Boolean
        get() = sp.getBoolean(K_OCR, true)
        set(value) = sp.edit().putBoolean(K_OCR, value).apply()

    /**
     * 是否启用"应用图标识别"（默认开）。
     *
     * 无字模式桌面、纯图标按钮上没有文字，靠这个开关才炸得出应用信息。
     * 关掉后桌面长按会直接落到 OCR，纯图片桌面就是"炸不开"。
     */
    var probeApps: Boolean
        get() = sp.getBoolean(K_PROBE_APPS, true)
        set(value) = sp.edit().putBoolean(K_PROBE_APPS, value).apply()

    /**
     * 搜索引擎（0=百度 1=必应 2=Google 3=DuckDuckGo）。
     * 对应原版 all_search 的网页搜索目标。
     */
    var webSearchEngine: Int
        get() = sp.getInt(K_WEB_ENGINE, 0)
        set(value) = sp.edit().putInt(K_WEB_ENGINE, value.coerceIn(0, 3)).apply()

    /** 词典搜索引擎（0=必应词典 1=有道 2=金山 3=海词）。 */
    var dictSearchEngine: Int
        get() = sp.getInt(K_DICT_ENGINE, 0)
        set(value) = sp.edit().putInt(K_DICT_ENGINE, value.coerceIn(0, 3)).apply()

    /**
     * 是否显示悬浮球（默认**关**）。
     *
     * 悬浮球把"炸哪里"变成显式拖拽，完全绕开长按判定的时序问题
     * （evdev 帧序、浮层自遮挡、前台包名污染）；关掉后只能用长按触发。
     *
     * ## 为什么默认值从 true 改成 false
     *
     * 设置页里那个开关的 UI 已经删掉了，但这项偏好还在、默认值原来是 true ——
     * 结果就是「重装 / 恢复出厂 / 清除数据」之后，用户会在屏幕上凭空多出一个
     * 拖不走的悬浮球，而且**找不到任何入口把它关掉**。
     * 默认值必须跟「有没有可见开关」保持一致：没有开关，就不能默认打开。
     *
     * 想显式开启（或以后把开关加回来）时直接写这项即可；
     * 已经存过 true 的用户不受影响，行为不变。
     */
    var showBall: Boolean
        get() = sp.getBoolean(K_SHOW_BALL, false)
        set(value) = sp.edit().putBoolean(K_SHOW_BALL, value).apply()

    /**
     * 调试模式（默认关）。
     *
     * 开启后 [DebugTrace] 才会工作：无障碍事件、屏幕状态、选词、弹窗、
     * Selection handles 证据、触摸原始值、取词链路全部按行落盘。
     * 默认关闭是因为量级很大（每秒可达几十条），长期开着会明显增加 IO。
     */
    var debugMode: Boolean
        get() = sp.getBoolean(K_DEBUG_MODE, false)
        set(value) = sp.edit().putBoolean(K_DEBUG_MODE, value).apply()

    /**
     * 日志输出级别（0=关 / 1=调试模式 / 2=仅报错）。
     *
     * 与 [debugMode] 的关系：debugMode 仍保留（它控制 DebugTrace 的
     * 现场采集），日志级别只决定「往日志文件里写什么」。
     * 旧版本没有这个键，读不到时按 debugMode 推导一次，保证老用户
     * 打开调试模式后行为不变。
     */
    /** 权限引导是否永久不再提示。 */
    var guideDismissed: Boolean
        get() = sp.getBoolean(K_GUIDE_DISMISSED, false)
        set(value) = sp.edit().putBoolean(K_GUIDE_DISMISSED, value).apply()

    var logLevel: Int
        get() = sp.getInt(K_LOG_LEVEL, if (sp.getBoolean(K_DEBUG_MODE, false)) 1 else 0)
        set(value) = sp.edit().putInt(K_LOG_LEVEL, value).apply()

    /** 一次性快照，供服务侧一次读出，避免多条设置读到不一致的组合。 */
    fun snapshot(): Settings = Settings(
        masterEnabled = masterEnabled,
        longPressMs = longPressMs,
        slopPx = slopPx,
        thumbHoldExtraMs = thumbHoldExtraMs,
        thumbJitterPx = thumbJitterPx,
        haptic = haptic,
        expandOnDrag = expandOnDrag,
        contextChars = contextChars,
        autoCopy = autoCopy,
        touchDevicePath = touchDevicePath,
        pauseOnScreenOff = pauseOnScreenOff,
        probeApps = probeApps,
        showBall = showBall,
        debugMode = debugMode,
        webSearchEngine = webSearchEngine,
        dictSearchEngine = dictSearchEngine,
    )

    data class Settings(
        val masterEnabled: Boolean,
        val longPressMs: Int,
        val slopPx: Int,
        /** 拇指判定：额外停留时长（ms），0 = 不额外要求。 */
        val thumbHoldExtraMs: Int,
        /** 拇指判定：抖动容差（px），0 = 不检查。 */
        val thumbJitterPx: Float,
        val haptic: Boolean,
        val expandOnDrag: Boolean,
        val contextChars: Int,
        val autoCopy: Boolean,
        val touchDevicePath: String?,
        val pauseOnScreenOff: Boolean,
        val probeApps: Boolean,
        val showBall: Boolean,
        /** 调试模式：开启后 DebugTrace 记录完整现场。 */
        val debugMode: Boolean,
        val webSearchEngine: Int,
        val dictSearchEngine: Int,
    )

    companion object {
        const val K_MASTER = "master_enabled"
        const val K_LONG_PRESS = "long_press_ms"
        const val K_SLOP = "slop_px"
        const val K_THUMB_HOLD = "thumb_hold_extra_ms"
        const val K_THUMB_JITTER = "thumb_jitter_px"
        const val K_HAPTIC = "haptic"
        const val K_EXPAND = "expand_on_drag"
        const val K_PREFER_A11Y = "prefer_accessibility"
        const val K_OCR = "ocr_fallback"

        /** 智能取词：合并「优先无障碍」与「OCR 回退」后的单一开关。 */
        const val K_SMART_CAPTURE = "smart_capture"
        const val K_CONTEXT = "context_chars"
        const val K_AUTO_COPY = "auto_copy"
        const val K_GLASS = "glass_enabled"
        const val K_FLOATING = "floating_bar"
        const val K_THEME = "theme_mode"
        const val K_SELECTION_PALETTE = "selection_palette"
        const val K_TOUCH_DEVICE = "touch_device_path"
        const val K_PAUSE_SCREEN_OFF = "pause_on_screen_off"
        const val K_ROOT_FALLBACK = "root_fallback_enabled"
        const val K_A11Y_LOCK = "a11y_lock_enabled"
        const val K_PROBE_APPS = "probe_apps_enabled"
        const val K_SHOW_BALL = "show_ball_enabled"
        const val K_DEBUG_MODE = "debug_mode_enabled"

        /** 日志输出级别：0 关 / 1 调试模式 / 2 仅报错。 */
        const val K_LOG_LEVEL = "log_level"

        /** 权限引导是否已被用户「不再提示」。 */
        const val K_GUIDE_DISMISSED = "guide_dismissed"
        const val K_WEB_ENGINE = "web_search_engine"
        const val K_DICT_ENGINE = "dict_search_engine"

        /**
         * 解析区域规则字符串。格式："pkg|l|t|r|b;pkg|l|t|r|b"。
         *
         * 任何一条坏数据只跳过自己，不影响其他规则 —— 配置文件被手改过
         * 或版本回退时，不能整份失效让规避静默失灵。
         */
        internal fun parseHoldRegionRules(raw: String): List<com.hyperboom.core.HoldRegionGuard.Rule> {
            if (raw.isBlank()) return emptyList()
            val out = mutableListOf<com.hyperboom.core.HoldRegionGuard.Rule>()
            for (part in raw.split(';')) {
                if (part.isBlank()) continue
                val f = part.split('|')
                if (f.size != 5) continue
                val pkg = f[0].trim()
                if (pkg.isEmpty()) continue
                val l = f[1].toFloatOrNull() ?: continue
                val t = f[2].toFloatOrNull() ?: continue
                val r = f[3].toFloatOrNull() ?: continue
                val b = f[4].toFloatOrNull() ?: continue
                val rule = com.hyperboom.core.HoldRegionGuard.Rule(pkg, l, t, r, b)
                if (rule.valid) out.add(rule)
            }
            return out
        }

        internal fun formatHoldRegionRules(rules: List<com.hyperboom.core.HoldRegionGuard.Rule>): String =
            rules.filter { it.valid }
                .joinToString(";") { "${it.packageName}|${it.left}|${it.top}|${it.right}|${it.bottom}" }

        /** 实验性：区域规避是否启用。 */
        const val K_HOLD_REGION_ENABLED = "hold_region_enabled"

        /**
         * 实验性：区域规避规则，序列化为 "pkg|l|t|r|b;pkg|l|t|r|b"。
         *
         * 用纯字符串而不是 JSON：读取方是常驻服务，越简单越不会出错；
         * 数字用 Float 相对值，换分辨率不会失效。
         */
        const val K_HOLD_REGION_RULES = "hold_region_rules"
    }
}
