package com.hyperboom.core

import android.content.Context
import android.provider.Settings

/**
 * 启动自检：列出每一项能力的状态。
 *
 * ## 顺序是有讲究的
 *
 * 必备三项按「缺了最致命」排序：LSPosed → root → 悬浮窗；
 * 通知放最后，因为它是**可选项** —— 不给也能用，只是前台服务更容易被系统回收。
 *
 * 界面要**全部列出**（包括已经开启的），让用户一眼看到「还差什么」，
 * 而不是只显示缺的那几项。
 */
object StartupCheck {

    /** 状态等级，决定卡片配色。 */
    enum class Level {
        /** 已就绪 —— 绿色底。 */
        OK,

        /** 未就绪 —— 红色底。 */
        MISSING,

        /** 可选且未开启 —— 橙色底（不影响主流程，只提醒）。 */
        OPTIONAL,
    }

    data class Item(
        val id: String,
        val title: String,
        val level: Level,
        /** 是否可点击跳转授权页。 */
        val fix: ((Context) -> Unit)? = null,
        /** 是否属于必备项（可选的不算进「部分激活」判定）。 */
        val required: Boolean = true,
        /**
         * 未就绪时显示的一句操作提示。
         *
         * 有些项看标题不知道该选什么（比如省电策略要选「无限制」），
         * 光写「省电策略」用户点进去还是一脸茫然。这类项配一句提示，
         * **只在未就绪时显示**，已开启后自动收起，不占视觉空间。
         */
        val hint: String? = null,
    ) {
        val ok: Boolean get() = level == Level.OK
    }

    private fun canDrawOverlay(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun run(context: Context): List<Item> {
        val lsp = HookMark.state(context)
        val rootOk = RootShell.isAvailable()
        val overlayOk = canDrawOverlay(context)
        val notifOk = NotificationPermission.granted(context)
        /*
         * 省电策略用系统 API 判定（对应 MIUI 的「无限制」）。
         * 详见 [PowerSave] 顶部说明。
         */
        val batteryOk = PowerSave.isUnrestricted(context)

        return listOf(
            Item(
                id = "lsposed",
                title = "LSPosed 模块",
                /*
                 * 引导页只看「模块有没有被启用」这一件事。
                 *
                 * 「已启用但还没重启」**在这里也显示为已激活** ——
                 * 用户在 LSPosed 里确实已经勾上了，引导页再报红只会让他
                 * 反复去翻 LSPosed 设置、找不到问题。
                 *
                 * 那个「需要重启」的提示改在**进入模块之后**给：
                 * 首页状态卡的能力行会写「模块已启用，但还没重启生效」，
                 * 位置更合适，也不会拦住首次引导。
                 */
                level = if (lsp != HookMark.State.NOT_ENABLED) Level.OK else Level.MISSING,
                fix = null,
            ),
            Item(
                id = "root",
                title = "root 权限",
                level = if (rootOk) Level.OK else Level.MISSING,
                fix = null,
            ),
            Item(
                id = "overlay",
                title = "悬浮窗权限",
                level = if (overlayOk) Level.OK else Level.MISSING,
                fix = { ctx ->
                    runCatching {
                        ctx.startActivity(
                            android.content.Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                android.net.Uri.parse("package:${ctx.packageName}"),
                            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                },
            ),
            /*
             * ==================== 省电策略：无限制 ====================
             *
             * ## 为什么是必备项，不是可选项
             *
             * 缺了它功能会**间歇性消失**：
             * MIUI 默认省电会冻结后台进程，冻结后
             * - 应用侧画不出识别球、连不上 daemon；
             * - 长按完全没反应，直到用户手动打开一次应用。
             *
             * 而且因为「打开应用就好了」，现场抓不到，
             * 用户会以为是自己手没按准。这种**不可复现的失效**
             * 比直接报错糟糕得多，所以必须前置拦住。
             *
             * ## 位置
             *
             * 放在通知之前：通知只是「前台服务更容易存活」的加分项，
             * 省电策略是「根本活不活得下来」。
             */
            Item(
                id = "battery",
                title = "省电策略：无限制",
                level = if (batteryOk) Level.OK else Level.MISSING,
                fix = { ctx -> PowerSave.openSettings(ctx) },
                hint = "点进去选「无限制」，否则后台会被系统冻结",
            ),
            Item(
                id = "notification",
                title = "通知权限（可选）",
                level = if (notifOk) Level.OK else Level.OPTIONAL,
                required = false,
                fix = { ctx ->
                    runCatching {
                        ctx.startActivity(
                            android.content.Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                },
            ),
        )
    }

    /** 三项必备是否全部就绪。 */
    fun requiredReady(items: List<Item>): Boolean = items.filter { it.required }.all { it.ok }

    /** 是否有任何必备项缺。 */
    fun anyRequiredMissing(items: List<Item>): Boolean = items.any { it.required && !it.ok }
}

/** 通知权限的小包装（避免各处重复写 SDK 判断）。 */
object NotificationPermission {
    fun granted(context: Context): Boolean =
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
}
