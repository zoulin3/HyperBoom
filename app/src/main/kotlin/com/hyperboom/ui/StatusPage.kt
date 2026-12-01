package com.hyperboom.ui

import android.content.Intent
import android.os.Build
import android.os.StatFs
import android.provider.Settings
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hyperboom.R
import com.hyperboom.core.BoomLog
import com.hyperboom.core.RootShell
import com.hyperboom.diag.BugReportBuilder
import com.hyperboom.service.BoomRunService
import com.hyperboom.touch.BoomeState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.GridView
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import com.hyperboom.ui.glass.CheckCircleOutlineIcon
import top.yukonga.miuix.kmp.preference.SwitchPreference

/**
 * 状态页：一眼看出"能不能用"。
 *
 * 只展示**结论**，不展示实现细节；细节归诊断页。四项能力里任何一项缺失，
 * 长按链路就会断，所以按链路顺序排列（root → 无障碍 → 悬浮窗 → 通知）。
 */
@Composable
fun StatusPage(
    settings: AppSettings,
    shaderSupported: Boolean,
    title: String,
    listState: LazyListState,
    topSpace: androidx.compose.ui.unit.Dp,
    bottomSpace: androidx.compose.ui.unit.Dp,
    onOpen: (Route) -> Unit,
) {
    val context = LocalContext.current

    /*
     * 首次进入同步一次黑名单计数。
     *
     * `AppBlacklist.blockedCount` 是进程级可观察状态，初值 0；
     * 进程刚起来直接读会先显示 0 再跳变，闪一下。
     */
    androidx.compose.runtime.LaunchedEffect(Unit) {
        runCatching { com.hyperboom.core.AppBlacklist.syncCount(context) }
    }
    /* 手动重测 root 用的作用域：必须在这里创建，不能写在 onClick 里。 */
    val uiScope = androidx.compose.runtime.rememberCoroutineScope()
    var rootOk by remember { mutableStateOf<Boolean?>(null) }
    var overlayOk by remember { mutableStateOf(BugReportBuilder.canDrawOverlay(context)) }
    var notifOk by remember { mutableStateOf(BugReportBuilder.notificationsEnabled(context)) }

    /*
     * LSPosed 状态只查一次。
     *
     * 它要起 root 子进程读配置库，放进组合里就是每帧起进程 ——
     * 用户反馈的「上下滑超级巨卡」就是这么来的。
     */
    val lspState = remember {
        com.hyperboom.core.HookMark.state(context)
    }

    // 从系统设置返回后要刷新！这些状态只在进出页面时变了，
    // 用低频轮询（1.5s）就够，且本页不可见时不会执行。
    /*
     * 轮询必须放在 IO 线程 + 加可见性判断。
     *
     * ## 旧实现的三个问题
     * 1. `RootShell.isAvailable()` 会真的起一个 `su -c id -u` 子进程，
     *    在**主线程**上跑；授权框一弹，整个界面卡住。
     * 2. 1.5s 无限循环，即使页面被切走（Pager 的其它页在前台）也照跑，
     *    一直持有 root 子进程，明显更耗电。
     * 3. 每轮都重算 canDrawOverlay / notificationsEnabled（都是
     *    Binder 调用），但这两个值只会在"从系统设置返回"时变化。
     */
    /*
     * 轮询只在**进页面时查一次**，不再每 3 秒跑一遍。
     *
     * ## 为什么原先会卡
     *
     * 1. 3 秒一轮写 Compose 状态 → 触发整页重组；
     * 2. `canDrawOverlays` / `notificationsEnabled` 都是 **Binder 调用**，
     *    在主线程上每秒几次，滑动时与滚动手势抢主线程；
     * 3. 即使页面被切走（Pager 的其它页在前台）也照跑。
     *
     * 这三个值**只会在「从系统设置返回」时变化**，所以改成：
     * 进页面查一次 + 用户点对应行时主动重查。用户要刷新就点一下，
     * 不需要后台一直 poll。
     */
    LaunchedEffect(Unit) {
        overlayOk = BugReportBuilder.canDrawOverlay(context)
        notifOk = BugReportBuilder.notificationsEnabled(context)
        if (rootOk == null) {
            rootOk = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                RootShell.isAvailable()
            }
        }
    }

    /*
     * 首页顶部这两张卡对齐 HyperStatusBar 的 HomeMiuix：
     * 第一张是「能不能用」的结论卡（绿底 + 大对勾），第二张是设备事实。
     * 结论卡用 fillMaxWidth 的 Box + align(CenterEnd) 把对勾压在右边缘，
     * 勾号有一小段探出卡片、被 clip 裁掉，视觉上是「露出角落的大圆环」。
     */
    PageColumn(
        title = title,
        listState = listState,
        topSpace = topSpace,
        bottomSpace = bottomSpace,
    ) {
        item {
            HomeStatusCard(
                active = settings.masterEnabled,
                rootOk = rootOk,
                /*
                 * 卡顿根因：`HookMark.state()` 内部会起 **root 子进程**
                 * （`RootShell.exec("ls ...")` + `strings ... | grep`）去读
                 * LSPosed 配置库。直接写在组合里 = 每次重组都跑两次 su，
                 * 上下滑动时每帧都在起进程，必然巨卡。
                 *
                 * 改成 remember 一次：这个值在一次页面生命周期内不会变
                 * （模块启用状态不会因为滑动而改变），没必要反复查。
                 */
                lsp = lspState,
                modifier = Modifier.padding(horizontal = 12.dp).padding(top = 4.dp, bottom = 8.dp),
            )
        }
        item {
            DeviceCard(
                modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp),
            )
        }

        item { SmallTitle(text = "文字识别") }
        item {
            val ocrHealth by com.hyperboom.capture.ocr.MlKitTextOcr.health.collectAsState()
            Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                BasicComponent(
                    title = "OCR 引擎 · 点击自检",
                    summary = ocrHealth.message + "\n仅识别内置示例，不截屏、不联网",
                    onClick = {
                        if (!ocrHealth.checking) uiScope.launch {
                            com.hyperboom.capture.ocr.MlKitTextOcr.selfTest(context)
                        }
                    },
                )
            }
        }

        item { SmallTitle(text = "应用范围") }
        item {
            Card(modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
                ArrowComponent(
                    icon = MiuixIcons.Demibold.GridView,
                    title = "应用黑名单",
                    /*
                     * 用 AppBlacklist.blockedCount（Compose 可观察状态），
                     * 不要直接调 count()。
                     *
                     * 直接调函数拿到的是一次性快照：黑名单页改了之后，
                     * 这里不会重组，首页会一直显示旧数字，
                     * 只有杀进程重开才更新 —— 用户反馈的正是这个。
                     */
                    summary = "默认全部应用生效 · 已排除 ${com.hyperboom.core.AppBlacklist.blockedCount} 个",
                    onClick = { onOpen(Route.Blacklist) },
                )
            }
        }

    }
}

@Composable
private fun StatusRow(
    title: String,
    ok: Boolean?,
    okText: String,
    badText: String,
    onClick: (() -> Unit)? = null,
) {
    val text = when (ok) {
        null -> "检测中…"
        true -> okText
        false -> badText
    }
    BasicComponent(
        title = title,
        summary = text,
        onClick = onClick,
    )
}

/**
 * 读取无障碍锁定状态。
 *
 * 直接在组合里调 root 会卡主线程，所以用 remember + 同步读一次；
 * 这个值只在进入页面时刷新，点"锁定状态"可手动重锁。
 */
/**
 * 读取无障碍锁定状态。
 *
 * ## 旧实现的问题
 * 用 `return text.value` 直接把状态"当字符串值"返回。
 * 读到的是**上一次**组合时的值 —— 首次进页面永远是"检测中…"，
 * 而状态更新后 Composable 并不知道要重组（返回的不是 State），
 * 于是这个格子会一直停在"检测中…"不动，用户以为卡死了。
 *
 * 现在把 State 本身交给调用方读取，让 Compose 能正确订阅。
 */


private fun lastTriggerSummary(): String {
    val at = BoomeState.lastTriggerAt
    if (at == 0L) return "从未触发"
    val ago = (System.currentTimeMillis() - at) / 1000
    return "${ago}s 前 · 文本 ${BoomeState.lastTriggerText.length} 字"
}

/**
 * 首页结论卡：与 HyperStatusBar / KernelSU 的「工作中」卡片同构。
 *
 * 结构（自上而下）：粗体状态标题 / 版本行 / 能力行，右侧一个大的绿色对勾。
 * 深色主题下用同色系暗绿，避免浅绿在暗背景上刺眼。
 *
 * 勾号素材是 Material Rounded 的 check_circle_outline，路径已经手写在
 * [CheckCircleOutlineIcon] 里，不额外引图标库。
 *
 * ## 对勾的定位为什么是 offset(24.dp, 32.dp) + size(108.dp)
 *
 * viewBox 24 里圆环占 x=2..22、对勾占 x=6..18。图标尺寸 S、右移 dx 时，
 * 卡片能显示到 viewBox 的 24 − 24·dx/S 处；要让对勾右端留在卡内需要
 * dx ≤ S/4，所以取 dx = 24dp（S=108dp）时圆环恒定被裁掉直径的 20%，
 * 这是「贴边露出」和「对勾完整」两个约束的几何上限。
 */
@Composable
private fun HomeStatusCard(
    active: Boolean,
    rootOk: Boolean?,
    lsp: com.hyperboom.core.HookMark.State,
    modifier: Modifier = Modifier,
) {
    val isDark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    /*
     * 「部分激活」只看 **root 有没有给**。
     *
     * ## 为什么不再看 LSPosed 是否重启过
     *
     * 实测确认：长按触发、取词、弹面板全在应用进程与 root 子进程里，
     * LSPosed 的 app 进程钩子只要模块启用、作用域对，**下次启动该应用
     * 就生效**，不需要重启手机。system_server 里装的只是 phantom 保活
     * （防止 root 取词进程被 AMS 回收），没有它功能照样能用。
     *
     * 所以「已启用未重启」不是故障状态，不该判成部分激活 —— 那会让用户
     * 白等一次重启。
     */
    val partial = active && rootOk == false
    /*
     * 三套配色：激活 = 绿，**部分激活 = 橙**，未激活 = 红。
     *
     * 停用原来用 surfaceContainer 的灰底 + 灰色勾，看上去像「普通卡片」，
     * 不打开根本注意不到功能是关着的。改成红色系后一眼能看出状态异常：
     * 深色主题用暗红底 + 浅红字，浅色主题用浅红底 + 深红字，
     * 与绿色的对比度和层级保持一致。
     */
    val container = when {
        !active -> if (isDark) Color(0xFF3A1A1A) else Color(0xFFFFE0E0)
        partial -> if (isDark) Color(0xFF3A2A10) else Color(0xFFFFF0D8)
        isDark -> Color(0xFF1A3825)
        else -> Color(0xFFDFFAE4)
    }
    val onContainer = when {
        !active -> if (isDark) Color(0xFFF8EAEA) else Color(0xFF1F0A0A)
        partial -> if (isDark) Color(0xFFF8F0E4) else Color(0xFF1F1606)
        isDark -> Color(0xFFEAF8ED)
        else -> Color(0xFF0A1F10)
    }
    val checkTint = when {
        !active -> if (isDark) Color(0xFFE57373) else Color(0xFFD32F2F)
        partial -> if (isDark) Color(0xFFFFB74D) else Color(0xFFE08600)
        isDark -> Color(0xFF5FD98A)
        else -> Color(0xFF36D167)
    }

    /*
     * 主标题只表达「模块激活没有」。
     *
     * 注意：**「已启用但未重启」仍然显示「已激活」** ——
     * 因为用户在 LSPosed 里确实已经启用了模块，写「未激活」会让他以为
     * 自己没勾上，反而更困惑。真正要提醒的是「需要重启」，
     * 所以把这句话放在下面的能力行里。
     */
    /*
     * 「部分激活」= 开关开着，但必备条件没齐（root 没给，或 LSPosed 没生效）。
     * 这时既不该说「已激活」（会让人以为能用），也不该说「未激活」
     * （模块确实装着），所以单独一个橙色状态。
     */
    val status = when {
        !active -> "未激活"
        partial -> "部分激活"
        else -> "已激活"
    }
    /*
     * 能力行优先级：root 没授权 > 模块未重启 > 正常。
     * 每一行都直接给结论和下一步动作，不写实现细节。
     */
    val capability = when {
        rootOk == false -> "root 未授权 · 长按不会触发"
        lsp == com.hyperboom.core.HookMark.State.NOT_ENABLED ->
            "LSPosed 里还没启用本模块"
        else -> "LSPosed API 102"
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.defaultColors(color = container, contentColor = onContainer),
    ) {
        /*
         * 这个 Box 必须 fillMaxWidth：宽度由文字撑开时 align(CenterEnd)
         * 会对齐到窄盒子的右边，对勾就落在卡片中间。
         * clip 也必须加，否则对勾超出卡片的部分会画到外面。
         */
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(CardDefaults.CornerRadius)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, top = 14.dp, bottom = 14.dp, end = 96.dp),
            ) {
                Text(text = status, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(1.dp))
                Text(
                    text = "版本 " + com.hyperboom.core.DeviceInfo.versionName(),
                    fontSize = 15.sp,
                )
                Spacer(Modifier.height(16.dp))
                Text(text = capability, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            }
            Icon(
                imageVector = CheckCircleOutlineIcon,
                contentDescription = null,
                tint = checkTint,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .offset(x = 24.dp, y = 32.dp)
                    .size(108.dp),
            )
        }
    }
}

/** 设备信息卡：型号 / Android / CPU / root 管理器 / 存储占用。 */
@Composable
private fun DeviceCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val rootVersion = remember(context) { readRootManagerVersion(context) }
    val storage = remember(context) {
        runCatching {
            val stat = StatFs(context.filesDir.absolutePath)
            (stat.totalBytes - stat.availableBytes) to stat.totalBytes
        }.getOrNull()
    }
    Card(modifier = modifier) {
        BasicComponent(
            title = "设备型号",
            summary = "${Build.MANUFACTURER} ${Build.MODEL}",
        )
        BasicComponent(
            title = "Android 版本",
            summary = "Android ${Build.VERSION.RELEASE} · API ${Build.VERSION.SDK_INT}",
        )
        BasicComponent(
            title = "CPU 架构",
            summary = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown",
        )
        BasicComponent(
            title = "Root 管理器",
            summary = rootVersion ?: "未识别",
        )
        BasicComponent(
            title = "应用存储",
            summary = storage?.let { "${formatBytes(it.first)} / ${formatBytes(it.second)}" }
                ?: "未识别",
        )
        /*
         * 运行状态并进这张卡（用户要求「运行」栏目收到设备型号下面）。
         * 这些是设备/进程状态，和设备信息同属"事实类"，放一起更顺。
         *
         * 「触摸设备」那一行已按要求删掉：
         * 它显示的是 `/dev/input/eventN` 与设备名（如 `goodix_ts`），
         * 是排障用的内部细节，普通用户看不懂也不需要知道；
         * 真需要时看日志即可（`Touch: chosen ...` / `daemon` 状态）。
         */
        BasicComponent(
            title = "监听状态",
            summary = if (BoomeState.monitorRunning) "运行中" else "未运行",
        )
    }
}

/**
 * 读 root 管理器版本。
 *
 * 直接按包名查已装应用：root 管理器都是普通 App，PackageManager 就能拿到
 * 版本号，不需要 su、不会触发授权框。
 */
private fun readRootManagerVersion(context: android.content.Context): String? {
    val managers = listOf(
        "me.weishu.kernelsu" to "KernelSU",
        "me.rifsxd.ksunext" to "KernelSU Next",
        "com.rifsxd.ksunext" to "KernelSU Next",
        "com.topjohnwu.magisk" to "Magisk",
        "me.bmax.apatch" to "APatch",
    )
    val pm = context.packageManager
    for ((pkg, name) in managers) {
        val version = runCatching { pm.getPackageInfo(pkg, 0).versionName }.getOrNull() ?: continue
        return if (version.isNullOrBlank()) name else "$name $version"
    }
    return null
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var index = -1
    while (value >= 1024.0 && index < units.lastIndex) {
        value /= 1024.0
        index++
    }
    return "%.1f %s".format(java.util.Locale.US, value, units[index])
}
