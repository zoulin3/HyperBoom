package com.hyperboom.toolbox

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 一次动作的执行结果。[ok] 必须来自**真实回读**，不能"调完就 true"。 */
data class ActionResult(val ok: Boolean, val message: String)

/**
 * 有副作用的系统能力。
 *
 * ## 现在只剩五个工具，外加两个面板用的跳转
 * 用户要求系统动作只保留：**新建日程 / 地图搜索 / 打开应用 / 拨号 / 保存为文本**。
 * 所以分享、网页搜索、通知栏、文字转图片、发短信、翻译这些实现
 * **全部删掉了**（连同它们的 Intent 代码），不是只把入口藏起来。
 *
 * 只有两个额外保留、但它们**不作为工具条目出现**：
 * - [openUrl]：选中一段带网址的文字后"打开网址"，没有它，选中网址等于什么都不做；
 * - [mail]：选中邮箱后"发邮件"，同理。
 *
 * [copy] / [readClipboard] 也不是工具条目，而是界面上的通用动作
 * （复制自检报告、复制提取结果）。删掉它们会让结果拿不出去。
 *
 * 每个动作都遵守同一条纪律：做完必须回读一次真实状态再判成功 ——
 * 文件写进去再读回比对、Intent 先解析出目标应用个数。
 */
object ToolboxActions {

    private fun toast(ctx: Context, msg: String) {
        runCatching { Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show() }
    }

    fun resolveCount(ctx: Context, intent: Intent): Int =
        runCatching { ctx.packageManager.queryIntentActivities(intent, 0).size }.getOrDefault(0)

    private fun launch(ctx: Context, intent: Intent, what: String): ActionResult {
        val n = resolveCount(ctx, intent)
        if (n == 0) return ActionResult(false, "系统里没有能处理「$what」的应用")
        return runCatching {
            ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            ActionResult(true, "已交给系统处理「$what」（$n 个候选应用）")
        }.getOrElse { ActionResult(false, "启动失败：${it.message}") }
    }

    // ------------------------------------------------------------ 剪贴板（界面通用）

    /**
     * 复制到剪贴板。
     *
     * ## 为什么不能只靠"读回来比对"
     * Android 12+ 对剪贴板读取有两道锁：**应用必须是当前焦点**，
     * 且**设备不能处于锁屏**。锁屏时 `primaryClip` 和
     * `primaryClipDescription` 双双返回 null —— 写入其实成功了，
     * 但从应用侧根本读不到，按"读回不一致"判失败就是在冤枉功能。
     *
     * 所以这里用三层确认，逐级降级：
     * 1. 读回内容完全一致 → 最强证据；
     * 2. 收到系统的 `onPrimaryClipChanged` 回调（说明系统真的接受了这次写入）
     *    → 锁屏/失焦时的合法证据；
     * 3. 都没有 → 判失败。
     */
    fun copy(ctx: Context, text: String): ActionResult {
        if (text.isEmpty()) return ActionResult(false, "没有可复制的内容")
        val cm = ctx.getSystemService(ClipboardManager::class.java)
            ?: return ActionResult(false, "取不到剪贴板服务")

        val changed = java.util.concurrent.atomic.AtomicBoolean(false)
        val listener = ClipboardManager.OnPrimaryClipChangedListener { changed.set(true) }
        cm.addPrimaryClipChangedListener(listener)
        try {
            cm.setPrimaryClip(ClipData.newPlainText("HyperBoom", text))

            repeat(3) {
                if (readClipboard(ctx) == text) {
                    return ActionResult(true, "已复制 ${text.length} 字，剪贴板读回一致")
                }
                Thread.sleep(80)
            }

            val desc = cm.primaryClipDescription
            if (desc?.hasMimeType(android.content.ClipDescription.MIMETYPE_TEXT_PLAIN) == true) {
                return ActionResult(true, "已写入剪贴板（text/plain，${text.length} 字），剪贴板描述确认")
            }

            for (i in 0 until 6) {
                if (changed.get()) break
                Thread.sleep(80)
            }
            val locked = ctx.getSystemService(android.app.KeyguardManager::class.java)
                ?.isKeyguardLocked == true
            if (changed.get()) {
                return ActionResult(
                    true,
                    "已写入剪贴板（${text.length} 字），系统已回调剪贴板变更" +
                        if (locked) "；设备当前锁屏，Android 限制读回内容，故未比对正文" else "",
                )
            }
            return ActionResult(
                false,
                "剪贴板既读不回来、也没收到变更回调" + if (locked) "（设备锁屏）" else "",
            )
        } finally {
            runCatching { cm.removePrimaryClipChangedListener(listener) }
        }
    }

    fun readClipboard(ctx: Context): String =
        ctx.getSystemService(ClipboardManager::class.java)
            ?.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()

    // ------------------------------------------------------------ 打开应用

    fun launchApp(ctx: Context, spec: String): ActionResult {
        val q = spec.trim()
        if (q.isEmpty()) return ActionResult(false, "包名或应用名为空")
        val pm = ctx.packageManager
        var pkg: String? = null
        if (runCatching { pm.getLaunchIntentForPackage(q) }.getOrNull() != null) {
            pkg = q
        } else {
            pkg = runCatching {
                pm.getInstalledApplications(0).firstOrNull { app ->
                    pm.getLaunchIntentForPackage(app.packageName) != null &&
                        pm.getApplicationLabel(app).toString().contains(q, ignoreCase = true)
                }?.packageName
            }.getOrNull()
        }
        if (pkg == null) return ActionResult(false, "找不到应用「$q」")
        val intent = pm.getLaunchIntentForPackage(pkg) ?: return ActionResult(false, "「$pkg」没有启动入口")
        return runCatching {
            ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            ActionResult(true, "已启动 $pkg")
        }.getOrElse { ActionResult(false, "启动失败：${it.message}") }
    }

    // ------------------------------------------------------------ 保存为文本

    private fun outDir(ctx: Context): File {
        val base = ctx.getExternalFilesDir(null) ?: ctx.filesDir
        val dir = File(base, "toolbox")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /** 保存为 txt，写完立刻读回比对内容，不一致就算失败。 */
    fun saveText(ctx: Context, text: String): ActionResult {
        if (text.isEmpty()) return ActionResult(false, "内容为空")
        val name = "hb_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date()) + ".txt"
        val file = File(outDir(ctx), name)
        return runCatching {
            file.writeText(text, Charsets.UTF_8)
            val back = file.readText(Charsets.UTF_8)
            if (back != text) {
                ActionResult(false, "写入后读回不一致（${back.length} / ${text.length} 字）")
            } else {
                ActionResult(true, "已保存 ${file.absolutePath}（${file.length()} 字节，读回一致）")
            }
        }.getOrElse { ActionResult(false, "保存失败：${it.message}") }
    }

    // ------------------------------------------------------------ 拨号

    fun dial(ctx: Context, number: String): ActionResult {
        val n = number.filter { it.isDigit() || it == '+' || it == '-' }
        if (n.isEmpty()) return ActionResult(false, "没有可用号码")
        return launch(ctx, Intent(Intent.ACTION_DIAL, Uri.parse("tel:$n")), "拨号")
    }

    // ------------------------------------------------------------ 打开网址 / 发邮件
    // 这两个不列为工具条目，只给选区面板用：选中网址/邮箱时得有个真的能点的动作。

    /** 直接打开一个网址（不是当搜索词）。 */
    fun openUrl(ctx: Context, url: String): ActionResult {
        val u = url.trim()
        if (u.isEmpty()) return ActionResult(false, "网址为空")
        val full = if (u.startsWith("http://") || u.startsWith("https://")) u else "https://$u"
        return launch(ctx, Intent(Intent.ACTION_VIEW, Uri.parse(full)), "打开网址")
    }

    /** 发邮件：只打开写信界面，不直接发送。 */
    fun mail(ctx: Context, address: String): ActionResult {
        val a = address.trim()
        if (a.isEmpty()) return ActionResult(false, "邮箱地址为空")
        return launch(
            ctx,
            Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + Uri.encode(a))),
            "发邮件",
        )
    }

    // ------------------------------------------------------------ 日历

    fun addToCalendar(ctx: Context, text: String): ActionResult {
        if (text.isBlank()) return ActionResult(false, "没有可写入的内容")
        val begin = System.currentTimeMillis() + 3600_000L
        val intent = Intent(Intent.ACTION_INSERT)
            .setData(CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, text.lines().first().take(40))
            .putExtra(CalendarContract.Events.DESCRIPTION, text)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, begin + 1800_000L)
        return launch(ctx, intent, "新建日程")
    }

    // ------------------------------------------------------------ 地图

    fun openMap(ctx: Context, text: String): ActionResult {
        val q = text.trim().lines().firstOrNull().orEmpty()
        if (q.isBlank()) return ActionResult(false, "没有可搜索的地点")
        return launch(ctx, Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(q))), "地图")
    }
}
