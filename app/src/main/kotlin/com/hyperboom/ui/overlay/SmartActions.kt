package com.hyperboom.ui.overlay

import android.content.Context
import com.hyperboom.toolbox.ActionResult
import com.hyperboom.toolbox.TextTools
import com.hyperboom.toolbox.ToolboxActions

/** 针对**当前选中文本**的一个动作。 */
data class SmartAction(
    val label: String,
    /** 副标题：把真正要用的参数写出来，避免"点了不知道会发生什么"。 */
    val detail: String,
    val run: (Context) -> ActionResult,
)

/**
 * 选区**下沿**那一排的动作键。
 *
 * 与 [SmartAction] 的区别只在用途：SmartAction 是"更多"面板里的一行文字，
 * 这里是工具条上的一个圆形图标键，所以要多带一个图标。
 */
data class BottomKey(
    val label: String,
    val icon: Int,
    val run: (Context) -> ActionResult,
)

/**
 * 内容识别 → 这段文字真正能做哪些事。
 *
 * ## 三个提取动作**不在这里**
 * 「提取链接 / 提取邮箱 / 提取电话」是默认能力，但它们不放进「更多」面板，
 * 而是直接钉在面板**底框下沿**的两侧（见 `BottomExtractBar`）——
 * 用户明确要求：不要翻一层才点得到。它们由 `Extraction` 提供，
 * 界面与自检调的是同一个函数。
 *
 * 这里只负责**按内容命中才出现**的动作：
 * - 网址 → 打开网址；
 * - 邮箱 → 发邮件；
 * - 电话 → 拨打电话；
 * - 地点 → 在地图中打开 / 新建日程；
 * - 包名 → 打开应用；
 * - 日期 → 新建日程。
 *
 * **保存为文本**任何文字都给，放在最后。
 *
 * 分享 / 网页搜索 / 翻译 / 发短信 / 文字转图片 / 发到通知栏 / 复制
 * 这些已经从工具箱删掉，这里也一并删除，不再出现。
 */
object SmartActions {

    // ---------------------------------------------------------------- 识别规则

    /**
     * 网址：与 [TextTools] 保持同一套规则 ——
     * 两边如果各写一份正则，面板识别到、工具箱却提取不到（或反过来）的情况迟早出现，
     * 所以这里直接复用 TextTools 的匹配结果。
     */
    private val MAIL_RE = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val PHONE_RE =
        Regex("(?<![0-9])(?:1[3-9][0-9]{9}|0[0-9]{2,3}-?[0-9]{7,8}|400-?[0-9]{3}-?[0-9]{4})(?![0-9])")

    /** 中文地点：必须带行政区/设施后缀，避免把普通句子判成地址。 */
    private val PLACE_RE = Regex(
        "[\\u4e00-\\u9fff]{1,12}(?:省|市|区|县|镇|村|路|街|道|巷|号|站|机场|火车站|大学|学院|医院|公园|广场|大厦|酒店|中心|商场)",
    )

    /** 包名：至少两段、全小写字母数字下划线，例如 com.tencent.mm。 */
    private val PACKAGE_RE = Regex("^[a-z][a-z0-9_]*(?:\\.[a-z0-9_]+){1,}$")

    /** 常见日期写法。 */
    private val DATE_RE = Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}(?:[ T][0-9]{2}:[0-9]{2}(?::[0-9]{2})?)?$")

    // ---------------------------------------------------------------- 主入口

    fun detect(text: String): List<SmartAction> {
        val t = text.trim()
        if (t.isEmpty()) return emptyList()
        val out = ArrayList<SmartAction>()

        val urls = TextTools.urls(t)
        val mails = TextTools.emails(t)
        val phones = TextTools.phones(t)

        /* ================= 具体内容类型：命中才给 ================= */

        // ---- 网址：直接打开（最多三个，太多会把面板撑满）----
        urls.take(3).forEach { raw ->
            val full = if (raw.startsWith("http")) raw else "https://$raw"
            out += SmartAction("打开网址", raw.take(40)) { ctx -> ToolboxActions.openUrl(ctx, full) }
        }

        // ---- 邮箱：直接写邮件 ----
        mails.take(2).forEach { m ->
            out += SmartAction("发邮件", m) { ctx -> ToolboxActions.mail(ctx, m) }
        }

        // ---- 电话：直接拨号 ----
        phones.take(2).forEach { p ->
            out += SmartAction("拨打电话", p) { ctx -> ToolboxActions.dial(ctx, p) }
        }

        // ---- 地点 ----
        PLACE_RE.find(t)?.value?.let { place ->
            out += SmartAction("在地图中打开", place) { ctx -> ToolboxActions.openMap(ctx, place) }
            out += SmartAction("新建日程", place) { ctx -> ToolboxActions.addToCalendar(ctx, place) }
        }

        // ---- 包名 → 打开应用 ----
        if (PACKAGE_RE.matches(t)) {
            out += SmartAction("打开应用", t) { ctx -> ToolboxActions.launchApp(ctx, t) }
        }

        // ---- 日期 → 新建日程 ----
        if (DATE_RE.matches(t)) {
            out += SmartAction("新建日程", t) { ctx -> ToolboxActions.addToCalendar(ctx, t) }
        }

        /* ================= 通用动作（任何文本都成立，排最后） ================= */

        out += SmartAction("保存为文本", "${t.length} 字 → toolbox/") { ctx ->
            ToolboxActions.saveText(ctx, t)
        }

        return out
    }

    /**
     * 选区**下沿右侧**要摆哪些动作键。
     *
     * ## 为什么单独一个函数
     * 「更多」面板是一列文字，可以长；而工具条一行最多挤得下三四个键。
     * 所以这里只挑**最相关的三个**，按"越具体越先"排序：
     * 地点 → 地图/日程，号码 → 拨号，包名 → 打开应用，其余 → 保存。
     *
     * 没命中任何内容就返回空列表 —— 下沿只剩三个提取键 + 叉，
     * 不会摆一排点了没意义的按钮。
     */
    fun bottomKeys(text: String): List<BottomKey> {
        val t = text.trim()
        if (t.isEmpty()) return emptyList()
        val out = ArrayList<BottomKey>()

        // 地点 → 地图 + 日程（这条最常用，优先占位）
        PLACE_RE.find(t)?.value?.let { place ->
            out += BottomKey("地图", BoomIconKind.MAP) { ctx -> ToolboxActions.openMap(ctx, place) }
            out += BottomKey("日程", BoomIconKind.CALENDAR) { ctx ->
                ToolboxActions.addToCalendar(ctx, place)
            }
        }

        // 电话 → 拨号
        if (out.size < 3) {
            TextTools.phones(t).firstOrNull()?.let { p ->
                out += BottomKey("拨号", BoomIconKind.PHONE) { ctx -> ToolboxActions.dial(ctx, p) }
            }
        }

        // 包名 → 打开应用
        if (out.size < 3 && PACKAGE_RE.matches(t)) {
            out += BottomKey("应用", BoomIconKind.APPS) { ctx -> ToolboxActions.launchApp(ctx, t) }
        }

        // 兜底：保存为文本（任何文字都成立）
        if (out.size < 3) {
            out += BottomKey("保存", BoomIconKind.SAVE) { ctx -> ToolboxActions.saveText(ctx, t) }
        }
        return out.take(3)
    }

    /** 选中内容的一行摘要，给面板标题用。 */
    fun summary(text: String): String {
        val one = text.replace(Regex("\\s+"), " ").trim()
        return if (one.length <= 24) one else one.take(24) + "…"
    }
}
