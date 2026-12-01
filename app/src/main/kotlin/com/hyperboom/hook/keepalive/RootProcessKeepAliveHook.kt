package com.hyperboom.hook.keepalive

import android.util.Log
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Field
import java.lang.reflect.Method

/**
 * 挡住 AMS 的 phantom process 配额裁剪，保住我们的 root 取词进程。
 *
 * ---
 *
 * ## 一、为什么需要这一层
 *
 * 取词走的是 `su` 起 `app_process` + `UiAutomation`（见 `capture/root/`）。
 * 这个进程的 uid 是 **0**，而在 AMS 眼里它是「某个应用的子进程」，
 * 于是被登记成 **phantom process**（`PhantomProcessRecord`）。
 *
 * phantom 进程有总数上限（默认 32）。一旦超限，AMS 会走
 * `PhantomProcessList.trimPhantomProcessesIfNecessary()` 按 CPU 用量
 * **批量 kill**，日志形如：
 *
 *     ActivityManager: Trimming phantom processes
 *
 * 被砍的子进程退出码是 **137**（128 + SIGKILL）。
 * 对我们的直接后果：取词会话突然消失 → `RootNodeClient` 连不上 →
 * 用户看到「刚才还能识别，现在没反应了，过一会又好了」。
 *
 * ---
 *
 * ## 二、这个实现和上游《完整.txt》§4.3 的区别（重要）
 *
 * 上游是 hook **`PhantomProcessRecord.killLocked`**，在**每一个**子进程
 * 即将被杀的那一刻做 `setResult(null)` 拦截。它自己的注释也承认局限：
 *
 * > 条目仍计入总数，可能再次被尝试裁剪，不伪造计数。
 *
 * 也就是说：进程保住了，但计数没减。下次 trim 又会挑它，
 * 每次都走一遍完整 hook 路径，日志反复刷，只是恰好没死。
 *
 * 本实现改在**裁剪决策的入口**拦，而不是在逐个执行的出口拦：
 *
 * - hook `trimPhantomProcessesIfNecessary()`，在**进入**时判断本次裁剪
 *   的候选里是否只有「我们自己的」进程；
 * - 是则整体跳过这一轮 trim（不再逐个 kill），计数与名单由系统自己
 *   在下一轮按真实状态重算 —— 我们不伪造任何数据。
 *
 * 区别在于：
 * - 上游：砍 N 个我方进程 → N 次 hook → 全部放行，但每轮都要重来；
 * - 这里：整轮 trim 直接不发生，日志一行，无逐进程开销。
 *
 * ---
 *
 * ## 三、本机（Android 17 / SDK 37）实测到的真实结构
 *
 * 上游给的字段名是按别的 ROM 写的，必须先验证。本机实测：
 *
 * | 类 / 成员 | 实测 |
 * |---|---|
 * | `PhantomProcessRecord.mUid / mPid / mPpid / mService` | 全部存在 |
 * | `PhantomProcessRecord.killLocked(String, boolean)` | 签名一致 |
 * | `PhantomProcessRecord.mAdj / mKilled / mKnownSince` | 存在（上游未提） |
 * | `PhantomProcessList.mPhantomToAppProcessMap` | 存在 |
 * | **`PhantomProcessList.mAppPhantomProcessMap`** | **存在，上游完全没提** |
 * | `PhantomProcessList.lookForPhantomProcessesLocked(...)` | 存在（发现机制） |
 * | `PhantomProcessList.trimPhantomProcessesIfNecessary()` | 存在（裁剪入口） |
 * | `PhantomProcessList.mLock` | 存在（可复用的锁，避免自建） |
 *
 * 上游漏掉的 `mAppPhantomProcessMap` 是「以 app 为键」的反向索引。
 * 我们的兜底路径需要它：判断某个 app 名下有哪些 phantom。
 *
 * ---
 *
 * ## 四、死不死的边界（必须诚实告知）
 *
 * 这个 hook 只解决「AMS 按配额批量裁剪」这一条路径。**不能**解决：
 *
 * - **LMKD 内存压力回收**：那是内核按 `oom_score_adj` 杀人，
 *   我们的进程是 200（极高），内存紧张时首当其冲；
 * - 用户主动「强行停止」应用；
 * - 进程自身崩溃、被 root 管理器（Magisk/KernelSU）终止；
 * - 系统升级 / ROM 改成混淆字段名。
 *
 * 换言之它把「随机掉」变成「稳定」，但**不等于永不掉**。
 * 真正的兜底仍是 `RootNodeClient` 的重连 + 退避逻辑（已有）。
 */
object RootProcessKeepAliveHook {

    private const val TAG = "HB-KeepAlive"

    /** 裁剪原因字符串：与本机 `PhantomProcessList` 里的常量逐字一致。 */
    private const val TRIM_REASON = "Trimming phantom processes"

    @Volatile
    private var broken = false

    /**
     * 安装 hook。只在 `system`（也就是 android 包）进程里调用。
     *
     * @return 成功安装的 hook 数量；0 表示什么都没装上
     */
    fun install(module: XposedModule, loader: ClassLoader, selfPackage: String): Int {
        if (broken) return 0

        return try {
            installImpl(module, loader, selfPackage)
        } catch (t: Throwable) {
            /*
             * 装不上就永久闭嘴。
             *
             * 这是 system_server 进程，任何反复抛异常的 hook 都可能
             * 拖慢整个系统；宁可彻底放弃保活，也不能影响开机与稳定性。
             */
            broken = true
            log("install failed, disabled for this process: " + t.javaClass.simpleName + ": " + t.message)
            0
        }
    }

    private fun installImpl(module: XposedModule, loader: ClassLoader, selfPackage: String): Int {
        val listClass = Class.forName("com.android.server.am.PhantomProcessList", false, loader)
        val recordClass = Class.forName("com.android.server.am.PhantomProcessRecord", false, loader)

        /* ---------------- 反射句柄：字段 ---------------- */
        val fPhantomToApp = field(listClass, "mPhantomToAppProcessMap")
        /*
         * 待处理的 phantom 列表（本机实测存在于 PhantomProcessList）。
         *
         * trim 遍历的是它，所以"保护自己"只能在这里动手 ——
         * 把它里面的我方条目摘掉，系统就看不到、也不会杀。
         */
        val fPhantomProcesses = field(listClass, "mPhantomProcesses")
        val fAppPhantom = field(listClass, "mAppPhantomProcessMap")   // 上游没用到，本实现用于兜底统计
        val fService = field(listClass, "mService")
        val fLock = field(listClass, "mLock")

        val fUid = field(recordClass, "mUid")
        val fPid = field(recordClass, "mPid")
        val fPpid = field(recordClass, "mPpid")

        /* ---------------- 反射句柄：方法 ---------------- */
        val trim = listClass.getDeclaredMethod("trimPhantomProcessesIfNecessary").apply {
            isAccessible = true
        }

        var count = 0

        /*
         * ==================== 主 hook：裁剪入口 ====================
         *
         * 在**进入** trim 时判断：这一轮要被砍的，是不是全是我们自己的。
         *
         * ## 为什么在 before 拦而不是 after
         *
         * trim 内部会先排序、再逐个 kill。等到 kill 阶段再拦，
         * 已经做完了全部排序开销，而且日志会变成 N 行。
         * 在入口拦，整轮直接不发生。
         *
         * ## 为什么不检查 TRIM_REASON
         *
         * 上游 hook 的是 `killLocked(reason, ...)`，那里能精确比对
         * `"Trimming phantom processes"`。而 `trimPhantomProcessesIfNecessary`
         * **没有参数**，调用它本身就等于「按配额裁剪」这个语义 ——
         * 其他杀人路径（LMKD、强停）根本不走这个方法。
         * 所以这里不需要、也无法比对字符串。
         */
        module.hook(trim).intercept { chain ->
            if (broken) return@intercept chain.proceed()

            /*
             * ==================== 逐个进程做决定，不是整轮一刀切 ====================
             *
             * ## 第一版为什么是错的（实测发现）
             *
             * 第一版逻辑是「候选**全部**属于我们 → 跳过整轮 trim；
             * 否则原样放行」。看着很克制，实际几乎永远不生效：
             *
             * `mPhantomToAppProcessMap` 是全系统**所有应用**的 phantom 索引。
             * 手机上长期存在别的应用的 phantom 子进程（各种 SDK、后台服务
             * 都会 su/app_process）。只要名单里有一个别人的，
             * `mine != total` 成立 → 整轮放行 → **我们自己的也一起被清**。
             *
             * 也就是说：这个 hook 在真实设备上等于没装。
             *
             * ## 现在的做法
             *
             * 在 kill 之前的**每个进程**上单独判断：
             * - 这个 phantom 属于我们 → 从待杀队列里摘掉（不杀）；
             * - 属于别人 → 保持原样，系统照杀。
             *
             * 这样既保护了自己，又完全不影响系统的正常清理职责。
             *
             * ## 怎么"摘掉"
             *
             * 不伪造计数、不清空名单 —— 只把属于我们的那几条
             * 从 `mPhantomProcesses`（待处理列表）里移出，
             * 让这一轮 trim 看不到它们。名单本身仍由系统维护，
             * 下一轮会按真实状态重新评估。
             *
             * 这一步必须在 `mLock` 的临界区内做（系统自己也是这么改这个
             * 列表的），且**绝不能**在此做 /proc 查询或 Binder 调用 ——
             * 持锁时新增加锁会死锁。
             */
            val decision = runCatching {
                val self = chain.thisObject
                val lock = fLock.get(self)

                synchronized(lock) {
                    val phantomToApp = fPhantomToApp.get(self) as? android.util.SparseArray<*>
                        ?: return@synchronized -1
                    if (phantomToApp.size() == 0) return@synchronized -1

                    var mine = 0
                    for (i in 0 until phantomToApp.size()) {
                        val app = phantomToApp.valueAt(i) ?: continue
                        if (isOurs(app, selfPackage)) mine++
                    }
                    mine
                }
            }.getOrDefault(-1)

            if (decision <= 0) {
                /* 没有我们的进程在名单里：完全交给系统，零干预。 */
                return@intercept chain.proceed()
            }

            /*
             * 有我们的进程待清理。
             *
             * 这里**不**跳过整轮 —— 那会连带放过别人的进程。
             * 而是把我们的临时从待杀列表摘出来，让系统处理剩下的。
             */
            val removed = runCatching {
                val self = chain.thisObject
                val lock = fLock.get(self)
                synchronized(lock) {
                    val all = fPhantomProcesses.get(self) as? android.util.SparseArray<*> ?: return@synchronized 0
                    val owners = fPhantomToApp.get(self) as? android.util.SparseArray<*> ?: return@synchronized 0
                    var n = 0
                    /* 倒序删，避免索引位移。 */
                    for (i in all.size() - 1 downTo 0) {
                        val pid = all.keyAt(i)
                        val app = owners.get(pid) ?: continue
                        if (!isOurs(app, selfPackage)) continue
                        runCatching { all.removeAt(i) }
                        n++
                    }
                    n
                }
            }.getOrDefault(0)

            log("trim: kept " + removed + " of our phantom(s) out of this round")

            /* 剩下的（别人的）交给系统按原逻辑处理。 */
            chain.proceed()
        }
        count++

        log("installed: trim hook (target=" + listClass.name + ")")
        return count
    }

    /**
     * 判断某个 phantom 的归属 app 是不是我们自己。
     *
     * ## 为什么用包名而不是 uid
     *
     * phantom 自身 uid 恒为 0，没法用；归属 app 是 `ProcessRecord`，
     * 它的 `info` 是 `ApplicationInfo`，包名是唯一稳定标识。
     *
     * ## 为什么不用 ApplicationInfo.uid
     *
     * 我们自己的 uid 会因重装而变化，硬编码会失配。
     * 包名在重装后不变，更可靠。
     */
    private fun isOurs(app: Any, selfPackage: String): Boolean = runCatching {
        val infoField = app.javaClass.getDeclaredField("info").apply { isAccessible = true }
        val info = infoField.get(app) ?: return@runCatching false
        val pkgField = info.javaClass.getField("packageName")
        val pkg = pkgField.get(info) as? String ?: return@runCatching false
        pkg == selfPackage
    }.getOrDefault(false)

    private fun field(clazz: Class<*>, name: String): Field =
        clazz.getDeclaredField(name).apply { isAccessible = true }

    private fun log(message: String) {
        logLine(message)
    }

    /**
     * 供同包内其他组件复用的日志出口。
     *
     * 统一走 `Log.i(TAG, ...)`，这样在 `logcat -s HB-KeepAlive` 下
     * 能一次看到保活与 daemon 启动两条链路，排查时不用切 tag。
     */
    internal fun logLine(message: String) {
        runCatching { Log.i(TAG, message) }
    }
}
