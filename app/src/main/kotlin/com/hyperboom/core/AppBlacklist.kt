package com.hyperboom.core

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager

/**
 * 应用黑名单。
 *
 * ## 设计：默认全部启用，用黑名单排除
 * 用户明确要求"默认全部都启用，在 App 里选黑名单"。
 * 所以这里只维护一个**排除集合**：
 * - 集合为空 = 所有应用都能长按炸开；
 * - 加进集合的应用 = 不处理（比如某些长按有特殊含义的 App）。
 *
 * ## 为什么不需要 LSP 逐个勾选
 * root + 无障碍是"进程外"方案：一个 fd 监听全局触摸，一份无障碍服务读所有窗口，
 * 天然覆盖全部应用。黑名单只是运行时判断，不需要任何系统配置写入。
 *
 * 这比"给 125 个应用各注入一份 LSP 模块"省电得多 ——
 * 注入方案的固定开销要乘以应用数量，而这个方案只有一份。
 */
class AppBlacklist(private val context: Context) {

    private val sp = context.getSharedPreferences("boom_blacklist", Context.MODE_PRIVATE)

    /** 被排除的包名集合。 */
    fun blocked(): Set<String> = sp.getStringSet(KEY, emptySet())?.toSet() ?: emptySet()

    /**
     * ==================== 全量应用列表的**进程级**缓存 ====================
     *
     * ## 为什么要缓存在 companion 上
     *
     * `BlacklistPage` 里原本用 `remember {}` 缓存 —— 那是 **Composable 级**，
     * 页面一旦离开组合（返回上一页、切 Tab），缓存就丢了，
     * 下次进来又重新 `queryIntentActivities` + 逐个取 label/图标。
     *
     * 用户明确要求"整个应用列表只加载一次"，指的是**进程生命周期内只加载一次**。
     * 所以缓存必须挂在 object 上，跨 Composable、跨页面实例复用。
     *
     * ## 为什么不设过期
     *
     * 应用列表在一次使用中是稳定的（用户不会边用边装应用）。
     * 装/卸载后需要刷新时，由 [invalidateCache] 显式清掉 ——
     * 比定时过期更准，也不会在用户滚动中途突然重算 400 项。
     */

    fun isBlocked(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        return blocked().contains(packageName)
    }

    fun setBlocked(packageName: String, blocked: Boolean): Boolean {
        val current = blocked().toMutableSet()
        val changed = if (blocked) current.add(packageName) else current.remove(packageName)
        sp.edit().putStringSet(KEY, current).apply()
        syncCount(context)
        BoomLog.i("Blacklist", "${if (blocked) "block" else "allow"} $packageName, total=${current.size}")
        return changed
    }

    fun setAll(packages: Collection<String>, blocked: Boolean) {
        val current = if (blocked) blocked().toMutableSet() else mutableSetOf()
        if (blocked) current.addAll(packages)
        sp.edit().putStringSet(KEY, current).apply()
        syncCount(context)
        BoomLog.i("Blacklist", "setAll blocked=$blocked count=${packages.size} total=${current.size}")
    }

    fun clear() {
        sp.edit().remove(KEY).apply()
        syncCount(context)
        BoomLog.i("Blacklist", "cleared")
    }

    fun count(): Int = blocked().size

    companion object {
        @Volatile
        private var cachedApps: List<AppEntry>? = null

        /** 清掉缓存（安装/卸载应用后调用）。 */
        fun invalidateCache() {
            cachedApps = null
        }

        /**
         * 只读缓存，绝不触发枚举。
         *
         * 页面首次组合时用它判断"能不能直接显示"：
         * 有缓存就用，没有才去 IO 线程加载。
         *
         * 这和 `loadApps` 的区别是：`loadApps` 缓存未命中会**真的去枚举**，
         * 而页面组合阶段不能做这种重活（即使放 IO 线程，也会多一次不必要的调用）。
         */
        fun peekCachedApps(context: Context): List<AppEntry>? {
            val cached = cachedApps ?: return null
            /*
             * 同样要套用最新的 blocked。
             *
             * `peekCachedApps` 是页面首帧用的快速路径，
             * 如果这里返回旧快照，用户会看到"勾选状态回退"，
             * 直到某次下拉刷新才恢复。
             */
            val fresh = context.getSharedPreferences("boom_blacklist", Context.MODE_PRIVATE)
                .getStringSet("blocked_packages", emptySet())?.toSet() ?: emptySet()
            return cached.map { entry ->
                if (entry.blocked == fresh.contains(entry.packageName)) {
                    entry
                } else {
                    entry.copy(blocked = fresh.contains(entry.packageName))
                }
            }
        }

        /**
         * ==================== 黑名单数量的**可观察**状态 ====================
         *
         * ## 为什么需要它
         *
         * 用户反馈："勾到第 5 个，退回首页，首页还显示 4 个，
         * 要杀后台才刷新。"
         *
         * 原因：首页原先写的是
         *     summary = "…已排除 ${AppBlacklist(context).count()} 个"
         * 这是**普通函数调用**，不是 Compose 的 State。
         * 数据变了但没有任何东西通知 Compose 重组，
         * 于是首页一直显示进入时的旧值 —— 只有重启进程（重新组合）才更新。
         *
         * ## 做法
         *
         * 把计数放进 `mutableStateOf`，任何读写它的 Composable
         * 都会在值变化时自动重组。写入点为 [bumpCount]，
         * 由 [setBlocked] / [setAll] / [clear] 调用。
         *
         * 放在 companion 上是为了跨页面、跨实例共享 ——
         * 黑名单页改了，首页立刻能看到。
         */
        private val blockedCountState = androidx.compose.runtime.mutableStateOf(0)

        /** 给 Compose 读的可观察计数。 */
        val blockedCount: Int
            get() = blockedCountState.value

        /** 更新计数（任何写操作后调用）。 */
        /**
         * 把 SharedPreferences 里的真实条数同步进可观察状态。
         *
         * 公开是为了让页面在**首次进入**时调用一次 ——
         * `blockedCountState` 初值是 0，如果进程刚起来就直接读，
         * 首页会先显示"已排除 0 个"再跳变，观感很差。
         */
        fun syncCount(context: Context) {
            blockedCountState.value =
                context.getSharedPreferences("boom_blacklist", Context.MODE_PRIVATE)
                    .getStringSet(KEY, emptySet())?.size ?: 0
        }

        private const val KEY = "blocked_packages"

        /**
         * 当前是否应处理这次长按。
         *
         * 同时考虑：
         * - 本应用自己（不该炸自己）；
         * - 桌面 / 系统 UI（长按图标有系统语义，默认不抢）；
         * - **输入法**（长按空格/候选词有输入法自己的语义，抢了会很难用）；
         * - 用户黑名单。
         */
        fun shouldHandle(context: Context, packageName: String?): Boolean {
            if (packageName.isNullOrBlank()) return true
            if (packageName == context.packageName) return false
            if (packageName in ALWAYS_SKIP) return false
            if (isInputMethod(context, packageName)) return false
            return !AppBlacklist(context).isBlocked(packageName)
        }

        /**
         * 桌面**不再**默认跳过。
         *
         * 旧实现把 `com.miui.home` 放进 SYSTEM_SKIP，
         * 于是"无字模式桌面长按出应用信息"这个功能永远用不了 ——
         * 因为长按还没进到取词就被 `shouldHandle` 拦掉了。
         * 用户明确要的就是桌面上也能炸出图标信息，所以这里放开。
         *
         * 只保留 SystemUI：那是通知栏/状态栏，抢它没有意义且会干扰展开通知。
         */
        /**
         * 源码内置的默认跳过列表。
         *
         * ## 为什么必须有（用户报"截图之后浮层还留在图里"）
         * 截图工具是通过一个透明 Activity 抓屏的。长按触发时，
         * 那个 Activity 正在前台 —— 我们的浮层一旦叠上去，
         * 就会被**一起截进图里**，于是"截图后还是会掉框"。
         * 同理，拍照、录屏、投屏、画中画这些"会抓屏"的场景也不该炸。
         *
         * 这类应用有一个共同点：用户在那里长按，目标本来就不是"取字"。
         * 与其让用户一个个去黑名单里勾，不如在源码里内置一份默认值。
         *
         * 注意：这只影响**长按触发**，用户仍然可以在设置里手动取消勾选。
         */
        private val ALWAYS_SKIP = setOf(
            /* 系统 UI：通知栏 / 状态栏，抢它没意义还会干扰下拉。 */
            "com.android.systemui",

            /* 系统截图 / 截屏编辑器（HyperOS & 通用）。 */
            "com.miui.screenshot",
            "com.miui.screenrecorder",
            "com.android.screenshot",
            "com.android.systemui.screenshot",
            "com.coloros.screenshot",
            "com.oplus.screenshot",
            "com.vivo.screenshot",
            "com.huawei.screenshot",

            /* 屏幕录制 / 投屏 / 直播抓屏。 */
            "com.miui.cast",
            "com.miui.mediaeditor",
            "com.android.capture",

            /* 相机：长按常是"锁定对焦/连拍"，抢走会直接影响拍照。 */
            "com.android.camera",
            "com.miui.camera",

            /* 系统权限 / 安装确认弹窗：长按有安全语义。 */
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.packageinstaller",

            /* 锁屏（AOD 与锁屏长按有系统功能）。 */
            "com.android.keyguard",
            "com.miui.aod",
        )

        /**
         * 是否是输入法（自动排除）。
         *
         * ## 为什么必须排除输入法
         * 键盘上长按空格、长按候选词、长按退格都有输入法自己的语义
         * （切输入法、选词、连续删除）。如果被我们抢走，用户会觉得
         * "键盘变难用了"，而且炸出来的内容也没意义（全是按键标签）。
         *
         * 判据用系统 API：`InputMethodManager.enabledInputMethodList`
         * 拿到当前启用的输入法包名，比硬编码包名列表可靠 ——
         * 用户装什么输入法都能覆盖到。
         */
        /**
         * 已启用输入法包名缓存。
         *
         * `enabledInputMethodList` 是跨进程查询（InputMethodManager →
         * InputMethodService 进程），在长按判定的热路径上每次调用会拖 10~40ms，
         * 而黑名单页给 200 个应用逐个算 `isInputMethod` 时更会卡成一片。
         * 输入法集合很少变，缓存 30 秒足够，用户在设置里换输入法也能及时生效。
         */
        @Volatile
        private var imeCache: Pair<Long, Set<String>>? = null

        private fun enabledImes(context: Context): Set<String> {
            val cached = imeCache
            val now = System.currentTimeMillis()
            if (cached != null && now - cached.first < 30_000L) return cached.second
            val imm = runCatching {
                context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            }.getOrNull()
            val set = runCatching {
                imm?.enabledInputMethodList?.mapNotNull { it.packageName }?.toSet()
            }.getOrNull().orEmpty() + KNOWN_IME
            imeCache = now to set
            return set
        }

        fun isInputMethod(context: Context, packageName: String): Boolean {
            if (packageName.isBlank()) return false
            return packageName in enabledImes(context)
        }

        /** 补充兜底：系统 API 偶尔拿不到时按已知包名判断。 */
        private val KNOWN_IME = setOf(
            "com.sohu.inputmethod.sogou",
            "com.sohu.inputmethod.sogou.xiaomi",
            "com.baidu.input",
            "com.baidu.input_mi",
            "com.iflytek.inputmethod",
            "com.iflytek.inputmethod.miui",
            "com.google.android.inputmethod.latin",
            "com.android.inputmethod.latin",
            "com.miui.inputmethod",
            "com.tencent.wetype",
            "com.tencent.qqpinyin",
        )

        private val SYSTEM_SKIP = setOf(
            "com.android.systemui",
            "com.miui.home",
        )
    }

    /** 供黑名单页展示的应用条目。 */
    data class AppEntry(
        val packageName: String,
        val label: String,
        val isSystem: Boolean,
        val blocked: Boolean,
        /** 输入法：始终自动排除，UI 上只展示不可操作。 */
        val isInputMethod: Boolean = false,
        /**
         * 应用图标。
         *
         * ## 为什么在这里取，不在 UI 里取
         *
         * `loadIcon` 是跨进程 Binder 调用，单个约 0.5~3ms。
         * 在 Compose 的 item 里调用意味着**每次滚动进出都重新请求**，
         * 400 项时列表会明显卡顿、掉帧。
         *
         * 这里在 `loadApps` 里一次性取完（本来就在 IO 线程），
         * 之后 UI 只是画一个已经拿到的 Drawable，滚动零开销。
         *
         * 取不到时为 null，UI 用占位圆角块顶上。
         */
        val icon: android.graphics.drawable.Drawable? = null,
    )

    /** 是否有桌面入口（最常见、最省的"有界面"判据）。 */
    private fun hasLauncherEntry(packageName: String, pm: android.content.pm.PackageManager): Boolean =
        runCatching {
            pm.getLaunchIntentForPackage(packageName) != null
        }.getOrDefault(false)

    /** 兜底：有没有任何可启动 Activity（覆盖没有桌面图标的系统页面）。 */
    private fun hasAnyActivity(
        info: ApplicationInfo,
        pm: android.content.pm.PackageManager,
    ): Boolean = runCatching {
        pm.getPackageInfo(info.packageName, android.content.pm.PackageManager.GET_ACTIVITIES)
            .activities?.isNotEmpty() == true
    }.getOrDefault(false)

    /**
     * 供黑名单页展示的应用条目。
     *
     * @param includeSystem 是否包含系统应用。
     *   默认只列有桌面图标的第三方应用；打开后连系统应用一起列出来，
     *   这样用户也能排除掉某些系统自带的界面（比如相册、设置里长按有特殊语义的场景）。
     */
    fun loadApps(includeSystem: Boolean = false): List<AppEntry> {
        /*
         * ==================== 缓存命中：必须重算 blocked ====================
         *
         * ## 踩过的真 bug：勾选后退出再进来又变回未勾选
         *
         * 上一版把 `blocked` 一起缓存了 —— 那是**加载那一刻的快照**。
         *
         * 用户勾选 → `setBlocked()` 写进 SharedPreferences，
         * 但缓存里的 `AppEntry.blocked` 还是旧的 false。
         * 退出页面再进来 → 命中缓存 → 直接拿到旧快照 →
         * 界面显示没勾选。只有杀进程（缓存清空、重新枚举）才正常。
         *
         * ## 正确做法
         *
         * 缓存只存**静态信息**（包名、名称、图标、是否系统应用），
         * `blocked` 每次现读 SharedPreferences 覆盖上去。
         *
         * 这样：
         * - 枚举成本（queryIntentActivities + 取图标）只付一次；
         * - 勾选状态永远是最新的，读一次 SharedPreferences 是内存操作。
         */
        cachedApps?.let { cached ->
            val fresh = blocked()
            val withFreshState = cached.map { entry ->
                if (entry.blocked == fresh.contains(entry.packageName)) {
                    entry
                } else {
                    entry.copy(blocked = fresh.contains(entry.packageName))
                }
            }
            return if (includeSystem) {
                withFreshState
            } else {
                withFreshState.filterNot { it.isSystem }
            }
        }

        val pm = context.packageManager
        val blockedSet = blocked()

        /*
         * 两路来源合并：
         * 1. 有桌面图标的（第三方应用主体）；
         * 2. includeSystem 时，额外用 GET_INSTALLED_PACKAGES 枚举所有已安装应用 ——
         *    因为很多系统应用没有 launcher 入口，只靠 queryIntentActivities 会漏掉，
         *    用户就会觉得"列表里根本找不到那个应用"。
         */
        val launcherInfos = runCatching {
            pm.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
                0,
            )
        }.getOrDefault(emptyList()).mapNotNull { it.activityInfo?.applicationInfo }

        val allInfos = if (includeSystem) {
            runCatching { pm.getInstalledApplications(0) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }

        return (launcherInfos + allInfos)
            .asSequence()
            .filter { info ->
                val isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                if (includeSystem) {
                    /*
                     * 包含系统应用时也不能把**完全没有界面**的框架包列出来。
                     *
                     * 旧实现写死 `true`，于是 `com.android.xxx.provider`、
                     * `*.overlay` 这类没有 Activity 的包塞满列表（实测 400+ 行），
                     * 用户根本翻不到想找的那个应用。
                     *
                     * 判据：有桌面入口，或者有可启动 Activity，才算"有界面"。
                     */
                    hasLauncherEntry(info.packageName, pm) || isSystem && hasAnyActivity(info, pm)
                } else {
                    !isSystem
                }
            }
            .distinctBy { it.packageName }
            .map { info ->
                AppEntry(
                    packageName = info.packageName,
                    label = runCatching { pm.getApplicationLabel(info).toString() }
                        .getOrDefault(info.packageName),
                    isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                    blocked = blockedSet.contains(info.packageName),
                    isInputMethod = isInputMethod(context, info.packageName),
                    /*
                     * 图标在这里取（IO 线程、只取一次）。
                     *
                     * 失败不抛：有些包（已卸载残留、受限包）
                     * 会抛 NameNotFoundException / SecurityException，
                     * 一个失败不能拖垮整个列表。
                     */
                    icon = runCatching { pm.getApplicationIcon(info) }.getOrNull(),
                )
            }
            .sortedWith(compareBy({ it.isSystem }, { it.label.lowercase() }))
            .toList()
            .also { result ->
                /*
                 * ==================== 必须写回缓存 ====================
                 *
                 * 上一版只加了「读缓存」却没写缓存 —— `cachedApps`
                 * 永远是 null，于是 `peekCachedApps()` 恒为空，
                 * 页面每次进入都判定"缓存未命中" → 重新枚举。
                 *
                 * 用户反馈的"还是会重新刷新"就是这个：
                 * 看起来加了缓存但根本没生效。
                 *
                 * 缓存的是**全量**（includeSystem=true 那份），
                 * 因为上层需要靠它做 includeSystem 的 filter。
                 * 如果这次是按 includeSystem=false 枚举出来的，
                 * 不写入缓存 —— 否则会把系统应用漏掉，
                 * 之后打开开关就少一批应用。
                 */
                if (includeSystem) {
                    cachedApps = result
                }
            }
    }
}
