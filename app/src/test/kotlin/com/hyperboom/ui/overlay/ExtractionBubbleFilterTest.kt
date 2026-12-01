package com.hyperboom.ui.overlay

import com.hyperboom.toolbox.Extraction
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 胶囊列的内容判定：**识别到哪一类，才出现哪一颗**。
 *
 * 用户明确要求：识别到对应内容之后才有小胶囊。
 * 之前的实现三颗全画、没内容的画成灰的，点了会打开一个空面板，
 * 用户反馈是"有响应动画但点不开"。
 *
 * 这里锁的是判定函数本身：Extraction.count > 0。
 * 渲染层（ExtractMenuInline）用的就是这个判据；
 * 「提取」键已删，胶囊列不再有"点了才出现"这一层。
 */
class ExtractionBubbleFilterTest {

    /** 界面里的过滤逻辑（与 ExtractMenuInline 一致）。 */
    private fun available(text: String): List<Int> =
        Extraction.ALL.reversed().filter { Extraction.count(it, text) > 0 }

    @Test
    fun onlyEmailShowsOnlyEmailBubble() {
        assertEquals(
            listOf(Extraction.EMAILS),
            available("有问题发 zhang.san@example.com 这个邮箱"),
        )
    }

    @Test
    fun onlyPhoneShowsOnlyPhoneBubble() {
        assertEquals(
            listOf(Extraction.PHONES),
            available("打我电话 13812345678 或者 010-88886666"),
        )
    }

    @Test
    fun onlyLinkShowsOnlyLinkBubble() {
        assertEquals(
            listOf(Extraction.URLS),
            available("文档在 https://example.com/docs/1 这里"),
        )
    }

    @Test
    fun allThreeShowsAllThreeInFixedOrder() {
        val text = "https://a.example.com 邮箱 a@b.com 电话 13900001111"
        /*
         * 顺序取 `Extraction.ALL.reversed()`，也就是**列表从上到下** =
         * 电话 → 邮箱 → 链接。
         *
         * 胶囊是竖排 Column，列表第一项在最上面；UI 的注释写的是
         * "reversed() 让「链接」落在最下面"，所以链接必须在**最后**。
         * 旧断言期望 [URLS, EMAILS, PHONES]，那是 `ALL` 还是
         * [PHONES, EMAILS, URLS] 时代的顺序，`ALL` 改过之后这条就过期了 ——
         * 实现是对的，是断言没跟上。
         */
        assertEquals(
            listOf(Extraction.PHONES, Extraction.EMAILS, Extraction.URLS),
            available(text),
        )
    }

    @Test
    fun plainTextShowsNothing() {
        assertEquals(
            "没有任何可提取内容时，一颗胶囊都不该出现",
            emptyList<Int>(),
            available("今天天气不错，出去走走吧。"),
        )
    }

    @Test
    fun wwwFormIsRecognized() {
        assertEquals(listOf(Extraction.URLS), available("看 www.example.com 这个"))
    }
}
