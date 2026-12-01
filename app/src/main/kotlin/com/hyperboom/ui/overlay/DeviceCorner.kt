package com.hyperboom.ui.overlay

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 面板圆角（统一入口）。
 *
 * 曾经尝试过反射读设备圆角（`Display.getRoundedCorner`），
 * 实测 48dp 仍显得偏方，而且各设备读数不一、观感飘。
 * 现在按用户要求**锁死固定 52dp**，所有面板（词块 / 搜索 / 失败卡）共用。
 */
internal object DeviceCorner {

    /**
     * 面板圆角：**锁死固定值**，比设备屏幕圆角再圆 4dp。
     *
     * ## 为什么不再动态读屏幕圆角
     * 实测这台机器屏幕圆角 156px / 3.25 = 48dp，
     * 但面板实际看着仍偏方 —— 原因是面板比屏幕小一圈，
     * 同样的半径落在更小的矩形上，视觉圆度会明显下降。
     * 用户要求"锁死一个值、比现在更圆 4 个数值"，所以直接定 52dp。
     *
     * 固定值还有个额外好处：多台设备 / 分屏 / 折叠屏上观感一致，
     * 不会因为读到不同半径而忽圆忽方。
     */
    private val FixedCorner = 30.dp

    fun radius(@Suppress("UNUSED_PARAMETER") context: Context): Dp = FixedCorner
}

/** 组合内快捷取值：面板统一用这个圆角。 */
@Composable
internal fun devicePanelCorner(): Dp = DeviceCorner.radius(LocalContext.current)
