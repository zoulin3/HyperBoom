package com.hyperboom.toolbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 链接识别：**裸域名也算**。
 *
 * 这一轮用户报的问题是「正常的识别到地址没有弹出」——
 * 他选中的是 `baidu.com` 这种没写协议的地址，而旧正则只认
 * `http(s)://` 和 `www.`，于是一颗胶囊都不出现。
 *
 * 同时要保证不误报：`README.md`、`v1.2.3`、`photo.jpg`、邮箱里的域名
 * 都不该被当成网址。
 */
class TextToolsUrlTest {

    @Test
    fun bareDomainIsRecognized() {
        assertEquals(listOf("baidu.com"), TextTools.urls("上 baidu.com 看看"))
        assertEquals(listOf("github.com"), TextTools.urls("github.com"))
    }

    @Test
    fun bareDomainWithPathAndQuery() {
        assertEquals(
            listOf("example.com/a/b?x=1&y=2"),
            TextTools.urls("地址 example.com/a/b?x=1&y=2 结束"),
        )
    }

    @Test
    fun subdomainIsRecognized() {
        assertEquals(listOf("mail.google.com"), TextTools.urls("mail.google.com"))
    }

    @Test
    fun ipWithPortIsRecognized() {
        assertEquals(listOf("192.168.1.1:8080"), TextTools.urls("内网 192.168.1.1:8080 上"))
    }

    @Test
    fun schemeAndWwwStillWork() {
        assertEquals(listOf("https://a.com/x"), TextTools.urls("看 https://a.com/x 吧"))
        assertEquals(listOf("www.example.com"), TextTools.urls("www.example.com"))
    }

    @Test
    fun trailingPunctuationIsStripped() {
        assertEquals(listOf("example.com"), TextTools.urls("访问 example.com。"))
        assertEquals(listOf("example.com"), TextTools.urls("(example.com)"))
        assertEquals(listOf("example.com"), TextTools.urls("example.com, 然后"))
    }

    @Test
    fun emailDomainIsNotAlsoReportedAsUrl() {
        val text = "发到 zhang.san@example.com"
        assertEquals("邮箱里的域名不该额外算一条链接", emptyList<String>(), TextTools.urls(text))
        assertEquals(listOf("zhang.san@example.com"), TextTools.emails(text))
    }

    @Test
    fun filenamesAreNotUrls() {
        assertFalse("README.md 不是网址", TextTools.urls("打开 README.md 看看").isNotEmpty())
        assertFalse("photo.jpg 不是网址", TextTools.urls("photo.jpg").isNotEmpty())
        assertFalse("v1.2.3 不是网址", TextTools.urls("版本 v1.2.3").isNotEmpty())
    }

    @Test
    fun chinesePunctuationStopsMatch() {
        assertEquals(listOf("a.com"), TextTools.urls("看 a.com，然后"))
        assertEquals(listOf("a.com"), TextTools.urls("看 a.com）结束"))
    }

    @Test
    fun phoneAndEmailUnaffected() {
        assertEquals(listOf("13812345678"), TextTools.phones("电话 13812345678"))
        assertEquals(listOf("a.b@c.com"), TextTools.emails("邮箱 a.b@c.com"))
    }
}
