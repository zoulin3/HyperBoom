package com.hyperboom.toolbox

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract

/** 一个工具条目。[text] 与 [action] 二选一，决定了它是纯文本变换还是系统动作。 */
data class ToolDef(
    val id: String,
    val title: String,
    val summary: String,
    val sample: String = "",
    val argLabel: String? = null,
    val argSample: String = "",
    val text: ((String, String) -> String)? = null,
    val action: ((Context, String) -> ActionResult)? = null,
) {
    val isAction: Boolean get() = action != null
}

/**
 * 工具箱清单。
 *
 * ## 现在只有 8 项：3 个文本工具 + 5 个系统动作
 *
 * 用户连续两次收窄范围，最终要求：
 * - 文本工具**只保留**：提取链接 / 提取邮箱 / 提取电话；
 * - 系统动作**只保留**：新建日程 / 地图搜索 / 打开应用 / 拨号 / 保存为文本。
 *
 * 其余的（大小写、Base64、JSON、哈希、计算器、分享、翻译、通知栏、
 * 文字转图片、发短信…）不是隐藏，而是**从清单和实现里一起删掉**。
 * 留着"清单没有、代码还在"的死实现，只会让以后有人把它又接回界面，
 * 重新变成一堆点了没用的按钮。
 *
 * 每一段都在 [ToolboxSelfTest] 里有对应检查，跑绿才算能用。
 */
object ToolboxCatalog {

    val textTools: List<ToolDef> = listOf(
        ToolDef(
            "urls", "提取链接", "抓出文本里的 http / www 链接，一行一个",
            sample = "官网 https://a.com/x 和 www.b.cn/y ，还有 https://c.org/z",
            text = { s, _ -> TextTools.extractUrls(s) },
        ),
        ToolDef(
            "emails", "提取邮箱", "抓出邮箱地址，一行一个",
            sample = "联系 a.b@c.com 或 x@y.cn ，售后 support@shop.com",
            text = { s, _ -> TextTools.extractEmails(s) },
        ),
        ToolDef(
            "phones", "提取电话", "手机号 / 带区号座机 / 400 电话，一行一个",
            sample = "电话 13812345678 和 010-12345678 ，客服 400-123-4567",
            text = { s, _ -> TextTools.extractPhones(s) },
        ),
    )

    val actionTools: List<ToolDef> = listOf(
        ToolDef(
            "calendar", "新建日程", "标题取第一行，一小时后开始", sample = "周五下午三点评审会",
            action = { ctx, s -> ToolboxActions.addToCalendar(ctx, s) },
        ),
        ToolDef(
            "map", "地图搜索", "按地点名打开地图", sample = "北京南站",
            action = { ctx, s -> ToolboxActions.openMap(ctx, s) },
        ),
        ToolDef(
            "launchapp", "打开应用", "填包名或应用名都能打开", sample = "com.hyperboom",
            action = { ctx, s -> ToolboxActions.launchApp(ctx, s) },
        ),
        ToolDef(
            "dial", "拨号", "只跳到拨号盘，不直接拨出", sample = "13812345678",
            action = { ctx, s -> ToolboxActions.dial(ctx, s) },
        ),
        ToolDef(
            "save", "保存为文本", "写到应用外部目录 toolbox/，写完读回比对", sample = "这一行会被存成 txt",
            action = { ctx, s -> ToolboxActions.saveText(ctx, s) },
        ),
    )

    val all: List<ToolDef> = textTools + actionTools

    fun byId(id: String): ToolDef? = all.firstOrNull { it.id == id }
}

/**
 * 一条自检结果。[detail] 必须写清"凭什么算通过"。
 *
 * [skipped] 用于**系统本身不允许测**的情况（例如设备锁屏时 Android 禁止应用
 * 读写剪贴板）。跳过 != 通过，也 != 失败，界面上单独标出来，绝不糊成绿勾。
 */
data class CheckResult(
    val name: String,
    val ok: Boolean,
    val detail: String,
    val skipped: Boolean = false,
)

/**
 * 自检器。
 *
 * 规则只有一条：**结果必须来自真实取值**。
 * - 文本类：拿固定输入跑一遍，和写死的期望值比对（含"找不到"分支）；
 * - 动作类：真的去问系统（Intent 能解析出几个应用、文件写完读回逐字比对、
 *   包名能不能取到启动入口），不是"函数没抛异常就算过"；
 * - 选区面板：验证三个提取动作**真的挂在面板上**，并且点了能出结果 ——
 *   这是用户报的"功能页能用、真正提取时没用"，必须单独测。
 */
object ToolboxSelfTest {

    private class TextCase(
        val id: String,
        val input: String,
        val expect: String,
    )

    /** 三个提取工具的固定用例：命中 + 未命中，两个分支都要对。 */
    private val textCases = listOf(
        TextCase(
            "urls",
            "看 https://a.com/x 和 www.b.cn/y ，别漏",
            "https://a.com/x\nwww.b.cn/y",
        ),
        TextCase("urls", "这段里没有任何网址", "（未发现链接）"),
        TextCase("emails", "联系 a.b@c.com 或 x@y.cn", "a.b@c.com\nx@y.cn"),
        TextCase("emails", "没有邮箱", "（未发现邮箱）"),
        TextCase("phones", "电话 13812345678 和 010-12345678", "13812345678\n010-12345678"),
        TextCase("phones", "订单号 202138123456789 不算电话", "（未发现电话）"),
    )

    fun run(ctx: Context): List<CheckResult> {
        val out = ArrayList<CheckResult>()

        // ---------------- 文本类 ----------------

        textCases.forEach { case ->
            val tool = ToolboxCatalog.byId(case.id)
            val name = tool?.title ?: case.id
            if (tool?.text == null) {
                out.add(CheckResult(name, false, "工具缺失"))
                return@forEach
            }
            val got = runCatching { tool.text.invoke(case.input, "") }
                .getOrElse { "抛异常：${it.javaClass.simpleName} ${it.message}" }
            val ok = got == case.expect
            val detail = if (ok) {
                "「${case.input.take(20)}」→ ${got.replace("\n", " ⏎ ")}"
            } else {
                "期望「${case.expect.replace("\n", " ⏎ ")}」，实际「${got.replace("\n", " ⏎ ")}」"
            }
            out.add(CheckResult(name, ok, detail))
        }

        // ---------------- 动作类：全部走真实系统状态 ----------------

        // 保存为文本：落盘 + 读回逐字比对（saveText 内部已比对，这里再独立验一次路径可访问）。
        run {
            val payload = "自检写入 ${System.currentTimeMillis()}"
            val r = ToolboxActions.saveText(ctx, payload)
            val path = Regex("(\\S+\\.txt)").find(r.message)?.value
            val back = path?.let { p ->
                runCatching { java.io.File(p).readText(Charsets.UTF_8) }.getOrNull()
            }
            out.add(
                CheckResult(
                    "保存为文本",
                    r.ok && back == payload,
                    if (back == payload) r.message else "写入成功但读回不一致：${r.message}",
                ),
            )
        }

        // 拨号：系统里必须真有应用能处理 tel:（只跳拨号盘，不拨出）。
        out.add(
            intentCheck(
                ctx, "拨号",
                Intent(Intent.ACTION_DIAL, Uri.parse("tel:13812345678")),
            ),
        )

        // 地图：geo: 必须能解析。
        out.add(intentCheck(ctx, "地图搜索", Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=beijing"))))

        // 新建日程：INSERT + 日历事件 URI 必须能解析。
        out.add(
            intentCheck(
                ctx, "新建日程",
                Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI),
            ),
        )

        // 打开应用：不是看 Intent，而是真去 PackageManager 里把启动入口取出来。
        run {
            val pkg = "com.hyperboom"
            val i = runCatching { ctx.packageManager.getLaunchIntentForPackage(pkg) }.getOrNull()
            out.add(
                CheckResult(
                    "打开应用",
                    i != null && i.component != null,
                    if (i != null) {
                        "取到 $pkg 的启动入口：${i.component?.className}"
                    } else {
                        "PackageManager 里取不到 $pkg 的启动入口"
                    },
                ),
            )
        }

        // ---------------- 选区面板：底栏三个提取键 + 「更多」按内容命中 ----------------
        //
        // 用户报的是"功能页面上能用，真正炸开提取时却没有入口"。
        // 所以这一段既不查函数、也不查清单，而是查**界面实际调的那条链路**：
        // 1. 底栏三个键走的是 Extraction.run(kind, text)，这里逐个跑，
        //    要求返回的正文里真的含有对应的条目、且条数与 badge 一致；
        // 2. 「更多」面板是内容命中的，用一段带网址的文本要求它给出「打开网址」，
        //    普通一句话则**不应**出现「在地图中打开」。
        run {
            val sample = "联系 a.b@c.com 或 x@y.cn，电话 13812345678，" +
                "官网 https://a.com/x 和 www.b.cn/y"

            val expect = mapOf(
                Extraction.URLS to "https://a.com/x",
                Extraction.EMAILS to "a.b@c.com",
                Extraction.PHONES to "13812345678",
            )
            Extraction.ALL.forEach { kind ->
                val name = Extraction.label(kind)
                val r = runCatching { Extraction.run(kind, sample) }
                    .getOrElse { ActionResult(false, "抛异常：${it.javaClass.simpleName}") }
                val want = expect[kind].orEmpty()
                val ok = r.ok && r.message.contains(want) && Extraction.count(kind, sample) == r.message.lines().size
                out.add(
                    CheckResult(
                        "底栏·$name",
                        ok,
                        if (ok) {
                            "${Extraction.badge(kind, sample)}：${r.message.replace("\n", " ⏎ ")}"
                        } else {
                            "期望含「$want」，实际「${r.message.take(80).replace("\n", " ⏎ ")}」"
                        },
                    ),
                )
            }

            // 「更多」：内容决定给什么。
            val urlLabels = com.hyperboom.ui.overlay.SmartActions.detect(sample).map { it.label }
            out.add(
                CheckResult(
                    "更多·按内容命中",
                    urlLabels.contains("打开网址"),
                    "带网址的文本 → ${urlLabels.joinToString("、").ifEmpty { "（空）" }}",
                ),
            )
            val plainLabels = com.hyperboom.ui.overlay.SmartActions.detect("今天天气不错").map { it.label }
            out.add(
                CheckResult(
                    "更多·不误报",
                    !plainLabels.contains("在地图中打开") && !plainLabels.contains("打开网址"),
                    "普通一句话 → ${plainLabels.joinToString("、").ifEmpty { "（空）" }}",
                ),
            )
        }

        // 打日志：自检结果要能在 logcat 里逐条查到，出问题时不用翻界面。
        val pass = out.count { it.ok }
        val skipped = out.count { it.skipped && !it.ok }
        com.hyperboom.core.BoomLog.i("HB-Toolbox", "自检完成 $pass/${out.size}，跳过 $skipped，失败 ${out.size - pass - skipped}")
        out.forEach { r ->
            when {
                r.ok -> com.hyperboom.core.BoomLog.i("HB-Toolbox", "PASS ${r.name} | ${r.detail}")
                r.skipped -> com.hyperboom.core.BoomLog.w("HB-Toolbox", "SKIP ${r.name} | ${r.detail}")
                else -> com.hyperboom.core.BoomLog.e("HB-Toolbox", "FAIL ${r.name} | ${r.detail}")
            }
        }
        return out
    }

    private fun intentCheck(ctx: Context, name: String, intent: Intent): CheckResult {
        val n = ToolboxActions.resolveCount(ctx, intent)
        return CheckResult(name, n > 0, "系统里有 $n 个应用能处理 ${intent.action}")
    }
}
