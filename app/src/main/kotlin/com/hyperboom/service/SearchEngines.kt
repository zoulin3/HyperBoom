package com.hyperboom.service

import java.net.URLEncoder

/**
 * 搜索引擎模板。
 *
 * 和原版一致分成三档：
 * - **网页搜索**（all_search）：百度 / 必应 / Google / DuckDuckGo
 * - **词典**（all_dict）：必应词典 / 有道 / 金山 / 海词
 * - **百科**：百度百科 / 维基百科
 *
 * 为什么不内嵌 WebView：浮层跑在**前台服务窗口**里，塞 WebView 会带来
 * 重量级依赖、JS 桥、进程泄漏和返回栈问题；而用户设备上本来就有默认浏览器，
 * 直接 `ACTION_VIEW` 交出去更稳、更省电，也符合"点搜索就跳搜索引擎"的预期。
 */
object SearchEngines {

    const val KIND_WEB = 0
    const val KIND_DICT = 1
    const val KIND_WIKI = 2
    const val KIND_TRANSLATE = 3

    /**
     * 在线网页翻译：有道移动版，仅由用户点击提交，无 API 密钥。
     *
     * ## 为什么带 inputtext 参数
     *
     * 有道这个页面靠一个 POST 表单（textarea name=inputtext）提交，
     * 服务端**不会**从 query 预填内容。这里仍带上 inputtext：
     * 一来部分版本会读，二来便于调试时一眼看出这次要译什么；
     * 真正可靠的前填由 SearchPanel 在页面加载完后用 JS 完成
     * （填 #inputText 并触发 input 事件，必要时提交表单）。
     */
    fun buildTranslateUrl(text: String): String =
        "https://m.youdao.com/translate?vendor=fanyi.web&inputtext=${encodeQuery(text)}"

    // UTF-8 在 JVM 上必定可用；编码失败不可回退到未编码原文。
    private fun encodeQuery(text: String): String = URLEncoder.encode(text, "UTF-8")

    val webNames = listOf("百度", "必应", "Google", "DuckDuckGo")
    val dictNames = listOf("必应词典", "有道词典", "金山词霸", "海词词典")
    val wikiNames = listOf("百度百科", "维基百科")

    fun buildUrl(text: String, kind: Int, webIndex: Int, dictIndex: Int, wikiIndex: Int): String {
        if (kind == KIND_TRANSLATE) return buildTranslateUrl(text)
        val q = encodeQuery(text)
        return when (kind) {
            KIND_DICT -> when (dictIndex) {
                1 -> "https://m.youdao.com/dict?q=$q"
                2 -> "https://www.iciba.com/$q"
                3 -> "https://m.dict.cn/$q"
                else -> "https://cn.bing.com/dict/?q=$q"
            }
            KIND_WIKI -> when (wikiIndex) {
                1 -> "https://zh.wikipedia.org/wiki/Special:Search?search=$q"
                else -> "https://wapbaike.baidu.com/search/word?word=$q"
            }
            else -> when (webIndex) {
                1 -> "https://www.bing.com/search?q=$q"
                2 -> "https://www.google.com/search?q=$q"
                3 -> "https://duckduckgo.com/?q=$q"
                else -> "https://www.baidu.com/s?wd=$q"
            }
        }
    }
}
