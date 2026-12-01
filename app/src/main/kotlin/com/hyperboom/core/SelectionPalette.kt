package com.hyperboom.core

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color

/**
 * 大爆炸「选中词块」的配色方案。
 *
 * ## 为什么需要这个
 *
 * 选中态的底色原来是**写死**在 9-patch（`boom_chips_bg_pressed.9.png`，
 * 中心像素 RGBA(96,147,253)）里的，用户没法改。而那颗蓝恰好有对比度问题：
 * 白字压上去只有 3.18:1，低于正文 4.5 的门槛。
 *
 * 现在把「选中底」提升成一个可选方案：
 * - 选中底 = 这里的 [color]，9-patch 只提供形状与阴影（用 SRC_IN 着色）；
 * - 选中字固定纯白（两个方案的对比度都 ≥ 4.9）；
 * - 行高亮、选区框也从 [color] 派生，保证同一手势内是同一个色系。
 *
 * ## 为什么用 Compose state 而不是每次读 prefs
 *
 * [PanelColors] 是 @Composable getter，设置页改完要**立刻**反映到大爆炸面板上。
 * 用 `mutableStateOf` 让 Compose 自己重组，不需要重启服务、不需要重建浮层。
 * 持久化仍然走 [Prefs.selectionPalette]，启动时由 [HyperBoomApp] 灌进来。
 */
object SelectionPalette {

    const val DEEP_BLUE = 0
    const val CELADON = 1

    /**
     * @param id 持久化用的编号，**不要改已发布的编号**
     * @param label 设置页显示名
     * @param color 选中词块底色
     * @param accent 派生的强调色（行高亮 / 选区框 / 选中描边）
     */
    data class Entry(
        val id: Int,
        val label: String,
        val color: Color,
        val accent: Color,
        /** 选中底上的文字色。两种方案都用纯白，对比度见类注释。 */
        val onColor: Color = Color.White,
    )

    val entries: List<Entry> = listOf(
        Entry(
            id = DEEP_BLUE,
            label = "深蓝",
            color = Color(0xFF2E5FD0),
            accent = Color(0xFF3D7EFF),
        ),
        Entry(
            id = CELADON,
            label = "青瓷",
            color = Color(0xFF2F7D6E),
            accent = Color(0xFF46A08D),
        ),
    )

    @Volatile
    private var currentIndex: Int = DEEP_BLUE

    /** Compose 可观察的口子：改它会让所有读到 [color] 的地方重组。 */
    var index: Int by mutableStateOf(DEEP_BLUE)
        private set

    fun select(id: Int) {
        val safe = entries.firstOrNull { it.id == id }?.id ?: DEEP_BLUE
        currentIndex = safe
        index = safe
    }

    fun entry(): Entry = entries.firstOrNull { it.id == index } ?: entries.first()

    val color: Color get() = entry().color
    val accent: Color get() = entry().accent
    val onColor: Color get() = entry().onColor
    val label: String get() = entry().label
    val current: Int get() = currentIndex
    /**
     * 纯值形态（ARGB Long）。
     *
     * 给**非 Compose** 的消费方用：离屏渲染器的配色快照 [BoomPalette]
     * 需要和真机完全一致的值，但它不在组合作用域里，读不了 Color。
     */
    fun colorArgb(id: Int = currentIndex): Long {
        val e = entries.firstOrNull { it.id == id } ?: entries.first()
        return argbOf(e.color)
    }

    fun accentArgb(id: Int = currentIndex): Long {
        val e = entries.firstOrNull { it.id == id } ?: entries.first()
        return argbOf(e.accent)
    }

    /** 选中底在真机上的不透明度：95% 保留一点透叠感，同时白字仍有 ≥4.9:1。 */
    const val HIGHLIGHT_ALPHA: Int = 0xF2

    private fun argbOf(c: Color): Long {
        val a = (c.alpha * 255).toInt().coerceIn(0, 255)
        val r = (c.red * 255).toInt().coerceIn(0, 255)
        val g = (c.green * 255).toInt().coerceIn(0, 255)
        val b = (c.blue * 255).toInt().coerceIn(0, 255)
        return (a.toLong() shl 24) or (r.toLong() shl 16) or (g.toLong() shl 8) or b.toLong()
    }
}