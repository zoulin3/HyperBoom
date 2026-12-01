package com.hyperboom.toolbox

/**
 * 文本工具 —— 三个提取功能：链接 / 邮箱 / 电话。
 *
 * 都是纯函数：输入一段文字，输出命中的条目。
 * 找不到时返回一句明确的"（未发现…）"，而不是空字符串 ——
 * 空字符串在界面上看起来像"点了没反应"。
 */
object TextTools {

    /**
     * 常见顶级域。裸域名只认这份清单里的后缀。
     *
     * ## 为什么要白名单
     * 完全宽松的 `a.b.c` 规则会把 `README.md`、`v1.2.3`、`photo.jpg`、
     * `1.5.text` 这些全部当成网址，误报比漏报烦人得多。
     * 用户真正会去点的无非就是这些常见后缀。
     */
    private const val TLD = "com|cn|net|org|io|dev|app|co|info|xyz|top|cc|tv|edu|gov|me|ai|" +
        "shop|site|online|tech|store|club|vip|pro|link|live|fun|icu|wiki|blog|page|cloud|" +
        "hk|tw|jp|kr|us|uk|de|fr|ru|in|au|ca|br|nl|se|no|es|it|ch|be|dk|fi|pl|pt|gr|cz|ie|" +
        "sg|my|th|vn|id|ph|tr|il|ae|sa|eg|ng|ke|mx|ar|cl|nz|za"

    /**
     * 网址。三种形态：
     *
     * 1. 带协议：`http://…` / `https://…` —— 协议后面的全都算；
     * 2. `www.` 开头 —— 同上；
     * 3. **裸域名 / IP**：`baidu.com`、`a.b.com/path?x=1`、`192.168.1.1:8080`。
     *
     * ## 第 3 条是这轮补的
     * 之前只认前两种，用户选中「baidu.com」这类地址时一颗胶囊都不出现，
     * 看起来就是"识别到地址没反应"。
     *
     * 裸域名前面加 `(?<![@A-Za-z0-9._-])`：避免从邮箱里截出域名
     * （`a@b.com` 不该额外报一个 `b.com`），也避免从版本号中间截。
     *
     * 结尾排除空白、全角空格、中文与中文标点：
     * 「看 https://a.com/x 吧」里的「吧」不能被吃进链接。
     */
    private val URL_RE = Regex(
        "(?:https?://|www\\.)[^\\s\\u3000\\u4e00-\\u9fff，。；、！？）】》」』”]+" +
            "|(?<![@A-Za-z0-9._-])(?:" +
            "(?:[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?\\.)+(?:$TLD)(?![A-Za-z0-9])" +
            "|(?:[0-9]{1,3}\\.){3}[0-9]{1,3}" +
            ")(?::[0-9]{1,5})?(?:/[^\\s\\u3000\\u4e00-\\u9fff，。；、！？）】》」』”]*)?",
    )

    /** 邮箱：本地部分 + @ + 域名 + 至少两位的顶级域。 */
    private val MAIL_RE = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")

    /**
     * 电话：手机号 / 带区号的座机 / 400 号码。
     *
     * 前后各加一个"不能紧邻数字"的断言，否则
     * 「订单 202138123456789」这种长数字串会从中间截出一段假手机号。
     */
    private val PHONE_RE = Regex(
        "(?<![0-9])(?:1[3-9][0-9]{9}|0[0-9]{2,3}-?[0-9]{7,8}|400-?[0-9]{3}-?[0-9]{4})(?![0-9])",
    )

    /**
     * 去掉匹配尾部粘上的标点。
     *
     * `aa.com.` / `aa.com,` / `(aa.com)` 这类在正文里极常见，
     * 正则很难只靠字符类切干净（`.` 在域名内部是合法字符），
     * 匹配完再剥一次最省事。
     */
    private fun trimTail(raw: String): String =
        raw.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '}', '>', '。', '，', '；', '：', '！', '？', '）', '】', '》', '」', '』', '”')

    /** 统一收集：去重（保序）、一行一个。 */
    private fun collect(s: String, re: Regex, empty: String): String {
        val hits = re.findAll(s).map { trimTail(it.value) }.filter { it.isNotEmpty() }.distinct().toList()
        return if (hits.isEmpty()) empty else hits.joinToString("\n")
    }

    /** 链接列表（供界面显示条数用）。 */
    fun urls(s: String): List<String> =
        URL_RE.findAll(s).map { trimTail(it.value) }.filter { it.isNotEmpty() }.distinct().toList()

    /** 邮箱列表。 */
    fun emails(s: String): List<String> = MAIL_RE.findAll(s).map { it.value }.distinct().toList()

    /** 电话列表。 */
    fun phones(s: String): List<String> = PHONE_RE.findAll(s).map { it.value }.distinct().toList()

    fun extractUrls(s: String): String = collect(s, URL_RE, "（未发现链接）")

    fun extractEmails(s: String): String = collect(s, MAIL_RE, "（未发现邮箱）")

    fun extractPhones(s: String): String = collect(s, PHONE_RE, "（未发现电话）")
}
