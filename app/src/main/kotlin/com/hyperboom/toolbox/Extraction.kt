package com.hyperboom.toolbox

/**
 * 三个「提取」动作的身份 + 执行入口。
 *
 * ## 为什么要单独抽一个对象
 * 这三个动作现在的入口**不在「更多」面板里**，而是面板底框下沿两侧的三个按键
 * （左：链接/邮箱，中：取消选择，右：电话）。同时自检也要验它们。
 *
 * 如果按键直接写 `TextTools.extractUrls(...)`、自检又自己写一遍，
 * 两边就可能悄悄跑偏（按钮调的是 A，自检验的是 B）。
 * 所以统一走这里：**界面和自检调的是同一个函数**。
 */
object Extraction {

    /** 提取链接。 */
    const val URLS = 0

    /** 提取邮箱。 */
    const val EMAILS = 1

    /** 提取电话。 */
    const val PHONES = 2

    /** 三个动作的固定顺序，界面按这个顺序摆。 */
    val ALL = intArrayOf(URLS, EMAILS, PHONES)

    fun label(kind: Int): String = when (kind) {
        URLS -> "提取链接"
        EMAILS -> "提取邮箱"
        PHONES -> "提取电话"
        else -> "提取"
    }

    /** 右上角小标题用的单位。 */
    private fun unit(kind: Int): String = when (kind) {
        URLS -> "个链接"
        EMAILS -> "个邮箱"
        else -> "个号码"
    }

    /** 命中条数 —— 按键上要显示，用户不点也知道能提到几项。 */
    fun count(kind: Int, text: String): Int = when (kind) {
        URLS -> TextTools.urls(text).size
        EMAILS -> TextTools.emails(text).size
        else -> TextTools.phones(text).size
    }

    /** 「3 个链接」／「未发现」。 */
    fun badge(kind: Int, text: String): String {
        val n = count(kind, text)
        return if (n == 0) "未发现" else "$n " + unit(kind)
    }

    /**
     * 真正执行一次提取。
     *
     * 返回 [ActionResult] 而不是裸字符串，是为了让结果带上"提了几条"这个
     * 可核对的事实 —— 面板和自检都靠它判断成没成，而不是"函数没抛异常"。
     */
    fun run(kind: Int, text: String): ActionResult {
        if (text.isEmpty()) return ActionResult(false, "没有可提取的内容")
        val body = when (kind) {
            URLS -> TextTools.extractUrls(text)
            EMAILS -> TextTools.extractEmails(text)
            else -> TextTools.extractPhones(text)
        }
        val n = count(kind, text)
        return if (n == 0) {
            ActionResult(false, "未发现" + unit(kind))
        } else {
            ActionResult(true, body)
        }
    }
}
