package com.hyperboom.core

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings

/**
 * 省电策略状态检查与跳转。
 *
 * # 为什么必须要这一步
 *
 * HyperBoom 由两块常驻组成：
 *
 * 1. **应用侧前台服务**（[com.hyperboom.service.BoomRunService]）——
 *    长按确认后要起 root 会话、画识别球、弹面板；
 * 2. **root 侧触摸 daemon**（`com.hyperboom.capture.root.TouchDaemon`）——
 *    直读 `/dev/input/eventN`，长按判定完全在它里面。
 *
 * MIUI 的默认省电策略会在应用进入后台一段时间后**冻结进程**。
 * 被冻结时：
 *
 * - 应用侧收不到 daemon 的消息、画不出球；
 * - daemon 虽然 ppid=1 独立存在，但应用侧连不上 socket。
 *
 * 用户感受就是「放一会儿再长按没反应，打开应用才恢复」——
 * 而且因为**打开应用就恢复了**，现场还抓不到，极易被当成偶发 bug。
 *
 * 所以「省电策略 = 无限制」是功能可用的**前提条件**，
 * 和悬浮窗权限同级，必须放进引导页当必备项。
 *
 * # 判定口径
 *
 * 用系统 API [PowerManager.isIgnoringBatteryOptimizations] ——
 * 它读的是系统的电池优化名单，**在 HyperOS / MIUI 上就对应
 * 「省电策略 → 无限制」**。自己解析 MIUI 私有配置（如
 * `/data/system/users/0/...`）既不可靠也要 root，没必要。
 */
object PowerSave {

    /** 小米安全中心里「应用省电策略详情」页。 */
    private const val MIUI_POWER_DETAIL =
        "com.miui.securitycenter/com.miui.powercenter.legacypowerrank.PowerDetailActivity"

    /** 系统标准跳转：电池优化列表。 */
    private const val AOSP_IGNORE_LIST =
        "android.settings.IGNORE_BATTERY_OPTIMIZATION_SETTINGS"

    /**
     * 当前是否已「无限制」。
     *
     * 任何异常都按 **未设置** 处理：宁可多提示一次，
     * 也不要因为读不到状态而漏提示 —— 漏了用户会遇到
     * 「过一会儿就不响应」，那比多点一次麻烦得多。
     */
    fun isUnrestricted(context: Context): Boolean = runCatching {
        val pm = context.getSystemService(PowerManager::class.java)
        pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false
    }.getOrDefault(false)

    /**
     * 跳到省电设置页。
     *
     * # 三级回退（顺序不能反）
     *
     * 1. **MIUI 专属页** [MIUI_POWER_DETAIL] —— 直达到「本应用」的
     *    省电策略选择页，用户一步就能切到「无限制」。
     *    这是 MIUI / HyperOS 上唯一的最短路径，必须放第一优先。
     * 2. **系统标准弹窗** `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`
     *    —— 自带「允许 / 拒绝」，在原生 Android、以及 MIUI 未拦它时可用。
     *    需要清单里声明 `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`。
     * 3. **AOSP 电池优化列表** —— 兜底，用户自己在列表里找到本应用。
     *
     * # 为什么不用 startActivityForResult 等回调
     *
     * 引导页是 Compose 里的独立页面，拿 result 要挂 Activity 的
     * `onActivityResult`，改动面大。这里改成**回来即重查**
     * （引导页每次切回都会重跑 `StartupCheck.run`），
     * 效果一样且不侵入现有结构。
     */
    fun openSettings(context: Context) {
        /* 1) MIUI 专属页：带 package_name 直达本应用。 */
        if (openMiuiDetail(context)) return
        /* 2) 系统标准弹窗。 */
        if (openSystemRequest(context)) return
        /* 3) AOSP 列表兜底。 */
        runCatching {
            context.startActivity(
                Intent(AOSP_IGNORE_LIST)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    /**
     * 打开 MIUI 省电策略详情页。
     *
     * 实测（本机 HyperOS / Android 17）：
     * ```
     * cmd package resolve-activity --brief \
     *   -n com.miui.securitycenter/com.miui.powercenter.legacypowerrank.PowerDetailActivity
     * → com.miui.securitycenter/com.miui.powercenter.legacypowerrank.PowerDetailActivity
     * ```
     *
     * 参数用 `package_name`：小米安全中心内部是按这个名字取
     * `PowerDetailActivity` 的目标应用的；用 `extra_package_name`
     * 或 `packagename` 会落到「未指定应用」的空白页。
     */
    private fun openMiuiDetail(context: Context): Boolean {
        val intent = Intent().apply {
            component = ComponentName(
                "com.miui.securitycenter",
                "com.miui.powercenter.legacypowerrank.PowerDetailActivity",
            )
            putExtra("package_name", context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    /** 系统标准「是否忽略电池优化」对话框。 */
    private fun openSystemRequest(context: Context): Boolean {
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
