package com.hyperboom.service

import com.hyperboom.core.Prefs

/**
 * 服务对外的能力查询，供 UI 展示"为什么没生效"。
 */
object BoomRuntime {

    data class Status(
        val serviceAlive: Boolean,
        val monitorRunning: Boolean,
        val touchDevice: String?,
        val overlayGranted: Boolean,
        val rootGranted: Boolean,
        val masterEnabled: Boolean,
        val lastTriggerAt: Long,
        val powerNote: String,
    )

    fun snapshot(
        masterEnabled: Boolean,
        rootGranted: Boolean,
        overlayGranted: Boolean,
    ): Status = Status(
        serviceAlive = com.hyperboom.touch.BoomeState.monitorRunning ||
            com.hyperboom.touch.BoomeState.touchDevice != null,
        monitorRunning = com.hyperboom.touch.BoomeState.monitorRunning,
        touchDevice = com.hyperboom.touch.BoomeState.touchDevice,
        overlayGranted = overlayGranted,
        rootGranted = rootGranted,
        masterEnabled = masterEnabled,
        lastTriggerAt = com.hyperboom.touch.BoomeState.lastTriggerAt,
        powerNote = "灭屏自动停止监听，空闲时无任何轮询",
    )

    fun defaultPrefs(): Prefs? = null
}
