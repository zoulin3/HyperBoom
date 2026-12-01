package com.hyperboom.service

import java.net.URI
import java.net.URLDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * 翻译入口的 URL 契约。
 *
 * 目标站点是**有道移动版**：`m.youdao.com/translate?vendor=fanyi.web`。
 * 它靠 POST 表单（textarea name=inputtext）提交，query 里的 inputtext
 * 只是附带信息，真正的预填由 SearchPanel 注入脚本完成 —— 所以这里锁的是
 * 「地址正确 + 文本被严格编码」，不假设站点会读 query。
 */
class SearchEnginesTest {
    private fun translate(text: String) = SearchEngines.buildUrl(
        text, SearchEngines.KIND_TRANSLATE, webIndex = 3, dictIndex = 2, wikiIndex = 1,
    )

    @Test
    fun translationUsesYoudaoMobilePage() {
        assertEquals(
            "https://m.youdao.com/translate?vendor=fanyi.web&inputtext=hello+world",
            translate("hello world"),
        )
    }

    @Test
    fun specialCharactersCannotInjectParametersOrFragments() {
        val text = "中文 😀 &tl=en&text=evil + % # ? = / \"quoted\"\n\t"
        val uri = URI(translate(text))
        assertEquals("https", uri.scheme)
        assertEquals("m.youdao.com", uri.host)
        assertEquals(null, uri.rawFragment)
        val parameters = uri.rawQuery.split('&').associate {
            val pair = it.split('=', limit = 2)
            pair[0] to URLDecoder.decode(pair[1], "UTF-8")
        }
        /* 只有 vendor 与 inputtext 两个参数：注入的 &tl=/&text= 不能变成独立参数。 */
        assertEquals(2, parameters.size)
        assertEquals("fanyi.web", parameters["vendor"])
        assertEquals(text, parameters["inputtext"])
        assertFalse(uri.rawQuery.contains("中文"))
    }

    @Test
    fun encodingDistinguishesLiteralPlusPercentAndWhitespace() {
        assertEquals(
            "https://m.youdao.com/translate?vendor=fanyi.web&inputtext=%2B+%25%0A%26%23",
            translate("+ %\n&#"),
        )
        assertEquals(translate(""), SearchEngines.buildTranslateUrl(""))
    }

    @Test
    fun existingSearchKindsKeepTheirEnginesAndEncodeText() {
        assertEquals("https://www.baidu.com/s?wd=a%26b", SearchEngines.buildUrl("a&b", 0, 0, 0, 0))
        assertEquals("https://m.youdao.com/dict?q=a%2Bb", SearchEngines.buildUrl("a+b", 1, 0, 1, 0))
        assertEquals(
            "https://zh.wikipedia.org/wiki/Special:Search?search=a%23b",
            SearchEngines.buildUrl("a#b", 2, 0, 0, 1),
        )
    }
}
