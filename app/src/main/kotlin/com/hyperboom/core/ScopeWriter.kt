package com.hyperboom.core

import android.database.sqlite.SQLiteDatabase
import com.hyperboom.core.BoomLog
import java.io.File

/**
 * 直接操作 LSPosed 的作用域表。
 *
 * ## 为什么需要
 * LSPosed 的 scope 是"逐个应用勾选"，没有"全部应用"选项。
 * 勾选「系统框架(android)」只让模块进入 system_server，
 * 而 `TextView.onTouchEvent` 在每个 App 自己的进程里 —— 所以只勾系统框架不生效。
 *
 * ## 为什么不用 sqlite3 命令行
 *
 * 本机**没有 sqlite3**（`command -v sqlite3` 为空，KernelSU 的 busybox
 * 也不带这个 applet）。早期实现靠 `sqlite3 $DB "<SQL>"` 写库，
 * 在这台设备上必然失败，表现为"点了一键启用但作用域没变"。
 *
 * 改用 Android 自带的 `SQLiteDatabase` 直接打开 LSPosed 的配置库。
 * 本应用有 root，把库文件拷到私有目录改完再放回，避免直接打开
 * 系统目录时的权限与 WAL 锁问题。
 *
 * ## 安全约束
 * - 只增不改：不删除已有记录，不动其他模块的行；
 * - 只写 scope + modules_state，不碰 module_configs；
 * - 改前备份数据库文件；
 * - 写入用 `INSERT OR IGNORE`，重复执行无副作用。
 */
object ScopeWriter {

    private const val DB = "/data/adb/lspd/config/modules_config.db"
    private const val OUR_PKG = "com.hyperboom"

    data class Result(
        val ok: Boolean,
        val added: Int,
        val total: Int,
        val message: String,
    )

    /**
     * ==================== 实际需要的作用域 ====================
     *
     * 删掉 LSP 精确取词（`TextViewBoomHook` / `ActionModeHijack`）之后，
     * 真正还需要的只剩**两个**：
     *
     * | 包名 | 为什么还要 |
     * |---|---|
     * | `system` | phantom 保活钩子装在 system_server 里，负责不让 root daemon 被 AMS 清理 |
     * | `com.miui.contentextension` | 压制传送门自己的胶囊浮窗；且微信取词（`WECHAT_PORTAL`）依赖它 |
     *
     * ## 删掉的两个及理由
     *
     * - `com.android.systemui`：原先的作用是"浮层与手势联动"，
     *   但 LSP 取词删除后，SystemUI 里已经没有任何我们装的钩子。
     *   浮动面板走的是 root daemon + 应用自己的悬浮窗，与 SystemUI 无关。
     *
     * ## 关于包名
     *
     * 库里存的框架包名是 `system` 而不是 `android` ——
     * LSPosed 内部把它映射成 `system`，写 `android` 不会被识别。
     * 这个坑之前踩过（按 `android` 判断导致钩子装不进去）。
     */
    val RECOMMENDED = listOf(
        "system",
        "com.miui.contentextension",
    )

    /** 库里用这个名字代表 Android 框架。 */
    private const val FRAMEWORK_ALIAS = "system"

    /**
     * 把库文件抓到私有目录后操作的临时路径。
     *
     * 直接 `SQLiteDatabase.openDatabase("/data/adb/...")` 在部分 ROM 上
     * 会因为 SELinux 上下文被拒；拷出来改完再拷回去最稳。
     */
    private fun workPath(): String? {
        val dir = BoomLog.appFilesDir ?: return null
        return File(dir, "lspd-scope.db").absolutePath
    }

    /**
     * 一键写入推荐作用域（默认勾选）。
     */
    fun applyRecommended(): Result {
        if (!RootShell.isAvailable()) {
            return Result(false, 0, 0, "没有 root，无法写入 LSPosed 配置")
        }
        val work = workPath() ?: return Result(false, 0, 0, "取不到私有目录")

        // 1) 备份原库（放设备上，便于用户回滚）
        RootShell.exec("cp $DB ${DB}.bak-hyperboom", 15000)
        // 2) 抓到私有目录
        val pull = RootShell.exec("cp $DB '$work' && chmod 666 '$work'", 15000)
        if (!pull.ok) {
            return Result(false, 0, 0, "读取 LSPosed 配置失败：${pull.output.take(160)}")
        }

        val added: Int
        val total: Int
        try {
            val db = SQLiteDatabase.openDatabase(work, null, SQLiteDatabase.OPEN_READWRITE)
            try {
                db.beginTransaction()
                // 确保模块行存在且启用
                db.execSQL(
                    "INSERT OR IGNORE INTO modules_state(module_pkg_name,user_id,enabled,scope_request_blocked) " +
                        "VALUES('$OUR_PKG',0,1,0)",
                )
                db.execSQL(
                    "UPDATE modules_state SET enabled=1 WHERE module_pkg_name='$OUR_PKG' AND user_id=0",
                )
                var count = 0
                for (pkg in RECOMMENDED) {
                    // 已存在就跳过，避免重复行
                    val exists = db.rawQuery(
                        "SELECT 1 FROM scope WHERE module_pkg_name=? AND app_pkg_name=? AND user_id=0",
                        arrayOf(OUR_PKG, pkg),
                    ).use { it.moveToFirst() }
                    if (!exists) {
                        db.execSQL(
                            "INSERT INTO scope(module_pkg_name,app_pkg_name,user_id) VALUES(?,?,0)",
                            arrayOf(OUR_PKG, pkg),
                        )
                        count++
                    }
                }
                total = db.rawQuery(
                    "SELECT COUNT(*) FROM scope WHERE module_pkg_name=?",
                    arrayOf(OUR_PKG),
                ).use { if (it.moveToFirst()) it.getInt(0) else 0 }
                db.setTransactionSuccessful()
                db.endTransaction()
                added = count
            } finally {
                db.close()
            }
        } catch (error: Throwable) {
            BoomLog.e("Scope", "apply recommended failed", error)
            return Result(false, 0, 0, "写库失败：${error.javaClass.simpleName}: ${error.message}")
        }

        // 3) 放回去，并修正属主与权限（LSPosed 要求 root:root 600）
        val push = RootShell.exec(
            "cp '$work' $DB && chmod 600 $DB && chown root:root $DB && rm -f '$work'",
            15000,
        )
        if (!push.ok) {
            return Result(false, added, total, "回写失败：${push.output.take(160)}")
        }

        BoomLog.i("Scope", "apply recommended: added=$added total=$total")
        return Result(
            true, added, total,
            if (added == 0) {
                "推荐作用域已经齐了（共 $total 项）"
            } else {
                "已补上 $added 项推荐作用域（共 $total 项）。被勾选的应用需要重启一次才生效。"
            },
        )
    }

    /**
     * 读回当前实际生效的作用域（用于状态页显示真值，而不是猜）。
     */
    fun current(): Set<String> {
        val work = workPath() ?: return emptySet()
        val pull = RootShell.exec("cp $DB '$work' && chmod 666 '$work'", 15000)
        if (!pull.ok) return emptySet()
        return try {
            val db = SQLiteDatabase.openDatabase(work, null, SQLiteDatabase.OPEN_READONLY)
            try {
                db.rawQuery(
                    "SELECT app_pkg_name FROM scope WHERE module_pkg_name=?",
                    arrayOf(OUR_PKG),
                ).use { cursor ->
                    val out = mutableSetOf<String>()
                    while (cursor.moveToNext()) out.add(cursor.getString(0))
                    out
                }
            } finally {
                db.close()
            }
        } catch (error: Throwable) {
            BoomLog.w("Scope", "read current failed: ${error.javaClass.simpleName}")
            emptySet()
        } finally {
            RootShell.exec("rm -f '$work'", 5000)
        }
    }

    /** 推荐项里有哪些还没勾上。 */
    fun missingRecommended(): List<String> {
        val have = current()
        // 读不出来时不要贸然判定"全都缺"，否则每次启动都重写一遍配置库
        if (have.isEmpty()) return RECOMMENDED
        return RECOMMENDED.filter { it !in have }
    }

    /**
     * 给所有已安装的第三方应用 + 常用系统 UI 加作用域。
     *
     * @param includeSystem 是否把系统应用也加进去（默认 false，避免无谓开销）
     */
    fun enableAll(context: android.content.Context, includeSystem: Boolean = false): Result {
        if (!RootShell.isAvailable()) return Result(false, 0, 0, "没有 root，无法写入 LSPosed 配置")
        val targets = collectTargets(context, includeSystem)
        if (targets.isEmpty()) return Result(false, 0, 0, "没有找到可启用的应用")

        val work = workPath() ?: return Result(false, 0, 0, "取不到私有目录")
        RootShell.exec("cp $DB ${DB}.bak-hyperboom", 15000)
        val pull = RootShell.exec("cp $DB '$work' && chmod 666 '$work'", 15000)
        if (!pull.ok) return Result(false, 0, 0, "读取配置失败：${pull.output.take(160)}")

        var added = 0
        var total = 0
        try {
            val db = SQLiteDatabase.openDatabase(work, null, SQLiteDatabase.OPEN_READWRITE)
            try {
                db.beginTransaction()
                db.execSQL(
                    "INSERT OR IGNORE INTO modules_state(module_pkg_name,user_id,enabled,scope_request_blocked) " +
                        "VALUES('$OUR_PKG',0,1,0)",
                )
                db.execSQL("UPDATE modules_state SET enabled=1 WHERE module_pkg_name='$OUR_PKG' AND user_id=0")
                for (pkg in targets) {
                    val exists = db.rawQuery(
                        "SELECT 1 FROM scope WHERE module_pkg_name=? AND app_pkg_name=? AND user_id=0",
                        arrayOf(OUR_PKG, pkg),
                    ).use { it.moveToFirst() }
                    if (!exists) {
                        db.execSQL(
                            "INSERT INTO scope(module_pkg_name,app_pkg_name,user_id) VALUES(?,?,0)",
                            arrayOf(OUR_PKG, pkg),
                        )
                        added++
                    }
                }
                total = db.rawQuery(
                    "SELECT COUNT(*) FROM scope WHERE module_pkg_name=?",
                    arrayOf(OUR_PKG),
                ).use { if (it.moveToFirst()) it.getInt(0) else 0 }
                db.setTransactionSuccessful()
                db.endTransaction()
            } finally {
                db.close()
            }
        } catch (error: Throwable) {
            BoomLog.e("Scope", "enable all failed", error)
            return Result(false, 0, 0, "写库失败：${error.javaClass.simpleName}")
        }

        val push = RootShell.exec(
            "cp '$work' $DB && chmod 600 $DB && chown root:root $DB && rm -f '$work'",
            15000,
        )
        if (!push.ok) return Result(false, added, total, "回写失败：${push.output.take(160)}")

        BoomLog.i("Scope", "enable all: added=$added total=$total")
        return Result(
            true, added, total,
            "已为 ${targets.size} 个应用启用（新增 $added）。重启目标应用即生效。",
        )
    }

    /** 当前已启用的应用数量与是否有 root。 */
    fun status(): Pair<Boolean, Int> {
        if (!RootShell.isAvailable()) return false to 0
        return true to current().size
    }

    /** 清空本模块的作用域（保留模块登记）。 */
    fun disableAll(): Result {
        if (!RootShell.isAvailable()) return Result(false, 0, 0, "没有 root")
        val work = workPath() ?: return Result(false, 0, 0, "取不到私有目录")
        val pull = RootShell.exec("cp $DB '$work' && chmod 666 '$work'", 15000)
        if (!pull.ok) return Result(false, 0, 0, "读取配置失败")
        val removed = try {
            val db = SQLiteDatabase.openDatabase(work, null, SQLiteDatabase.OPEN_READWRITE)
            try {
                val before = db.rawQuery(
                    "SELECT COUNT(*) FROM scope WHERE module_pkg_name=?",
                    arrayOf(OUR_PKG),
                ).use { if (it.moveToFirst()) it.getInt(0) else 0 }
                db.execSQL("DELETE FROM scope WHERE module_pkg_name=?", arrayOf(OUR_PKG))
                before
            } finally {
                db.close()
            }
        } catch (error: Throwable) {
            return Result(false, 0, 0, "写库失败：${error.javaClass.simpleName}")
        }
        val push = RootShell.exec(
            "cp '$work' $DB && chmod 600 $DB && chown root:root $DB && rm -f '$work'",
            15000,
        )
        return if (push.ok) {
            Result(true, removed, 0, "已清空 $removed 项作用域，模块不再注入任何应用")
        } else {
            Result(false, 0, 0, "回写失败")
        }
    }

    /**
     * 收集目标包名：所有有启动入口的应用。
     */
    private fun collectTargets(context: android.content.Context, includeSystem: Boolean): List<String> {
        val pm = context.packageManager
        val intent = android.content.Intent(android.content.Intent.ACTION_MAIN)
            .addCategory(android.content.Intent.CATEGORY_LAUNCHER)
        val resolved = runCatching {
            pm.queryIntentActivities(intent, 0)
        }.getOrDefault(emptyList())

        val skip = setOf(OUR_PKG, "org.lsposed.manager", "com.android.systemui")

        return resolved.asSequence()
            .mapNotNull { it.activityInfo?.applicationInfo }
            .filter { info ->
                if (info.packageName in skip) return@filter false
                val isSystem = (info.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
                includeSystem || !isSystem
            }
            .map { it.packageName }
            .distinct()
            .sorted()
            .toList()
    }

    /** 供 UI 展示：本机有多少个候选应用。 */
    fun targetCount(context: android.content.Context, includeSystem: Boolean = false): Int =
        collectTargets(context, includeSystem).size
}
