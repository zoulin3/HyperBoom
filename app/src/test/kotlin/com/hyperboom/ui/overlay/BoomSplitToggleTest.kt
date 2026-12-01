package com.hyperboom.ui.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「分词」按钮必须是可逆的。
 *
 * 用户反馈：斩词后再点一次无法恢复原词。
 * 根因是旧实现只有拆分路径，没有记录字块的来源，
 * 于是“哪些字原本属于同一个词”这个信息在拆分瞬间就丢了。
 *
 * 这些用例锁住 toggle 语义：
 * 拆一次 → 单字；再拆一次 → 回到原词。
 */
class BoomSplitToggleTest {

    private fun tiles(vararg text: String): List<BoomTile> {
        var offset = 0
        return text.map { t ->
            val tile = BoomTile(
                text = t,
                start = offset,
                end = offset + t.length,
                isPunctuation = t.all { !Character.isLetterOrDigit(it) },
            )
            offset += t.length
            tile
        }
    }

    @Test
    fun `分词把整词拆成单字`() {
        val src = tiles("启动", "大爆炸")
        val (out, sel) = splitSelectedTilesToChars(src, setOf(0))
        assertEquals(listOf("启", "动", "大爆炸"), out.map { it.text })
        assertEquals(setOf(0, 1), sel)
    }

    @Test
    fun `再次点击分词把单字还原成原词`() {
        val src = tiles("启动", "大爆炸")
        val (split, splitSel) = splitSelectedTilesToChars(src, setOf(0))
        assertEquals(listOf("启", "动", "大爆炸"), split.map { it.text })

        val (restored, restoredSel) = splitSelectedTilesToChars(split, splitSel)
        assertEquals("必须恢复成原始词块", src.map { it.text }, restored.map { it.text })
        assertEquals(setOf(0), restoredSel)
        assertNull("还原后不再带拆分来源标记", restored[0].splitGroupId)
    }

    @Test
    fun `还原后可以再次拆分`() {
        val src = tiles("启动")
        val (split, s1) = splitSelectedTilesToChars(src, setOf(0))
        val (restored, _) = splitSelectedTilesToChars(split, s1)
        val (again, againSel) = splitSelectedTilesToChars(restored, setOf(0))
        assertEquals(listOf("启", "动"), again.map { it.text })
        assertEquals(setOf(0, 1), againSel)
    }

    @Test
    fun `多词同时拆分可整体还原`() {
        val src = tiles("启动", "大爆炸", "吧")
        val (split, s1) = splitSelectedTilesToChars(src, setOf(0, 1))
        assertEquals(listOf("启", "动", "大", "爆", "炸", "吧"), split.map { it.text })

        val (restored, _) = splitSelectedTilesToChars(split, s1)
        assertEquals(src.map { it.text }, restored.map { it.text })
    }

    @Test
    fun `只选部分单字时不强行合并`() {
        val src = tiles("启动")
        val (split, _) = splitSelectedTilesToChars(src, setOf(0))
        // 只选「启」，没有选「动」：整组不完整，不该被合并吞掉「动」
        val (out, sel) = splitSelectedTilesToChars(split, setOf(0))
        assertEquals("单个字块无法再拆，保持原样", split.map { it.text }, out.map { it.text })
        assertEquals(setOf(0), sel)
    }

    @Test
    fun `混选旧拆开字时新选中的词仍能展开`() {
        /*
         * 用户报的"有些词展不开"。
         *
         * 场景：先拆过「启动」（还没还原），此时再选「大爆炸」去点分词。
         * 旧实现看到选区里有一个 splitGroupId 就走还原分支，
         * 结果「大爆炸」完全没被拆开。
         */
        val src = tiles("启动", "大爆炸")
        val (split, _) = splitSelectedTilesToChars(src, setOf(0))
        assertEquals(listOf("启", "动", "大爆炸"), split.map { it.text })

        // 只选「大爆炸」（下标 2），它应当被正常拆开
        val (out, sel) = splitSelectedTilesToChars(split, setOf(2))
        assertEquals(
            "混着一个旧的拆开字，不该阻止新词拆分",
            listOf("启", "动", "大", "爆", "炸"),
            out.map { it.text },
        )
        assertTrue(sel.containsAll(setOf(2, 3, 4)))
    }

    @Test
    fun `整组完整选中时才判定为还原`() {
        val src = tiles("启动", "大爆炸")
        val (split, _) = splitSelectedTilesToChars(src, setOf(0))
        // 整组「启」「动」都在选中里 → 是还原
        assertTrue(hasCompleteSplitGroup(split, setOf(0, 1)))
        // 只有半个组 → 不是还原
        assertTrue(!hasCompleteSplitGroup(split, setOf(0)))
        // 选中别的词 → 不是还原
        assertTrue(!hasCompleteSplitGroup(split, setOf(2)))
    }

    @Test
    fun `多组同时完整选中可一起还原`() {
        val src = tiles("启动", "大爆炸")
        val (split, s1) = splitSelectedTilesToChars(src, setOf(0, 1))
        assertEquals(listOf("启", "动", "大", "爆", "炸"), split.map { it.text })
        assertTrue(hasCompleteSplitGroup(split, s1))
        val (restored, _) = splitSelectedTilesToChars(split, s1)
        assertEquals(src.map { it.text }, restored.map { it.text })
    }

    @Test
    fun `拆分不破坏原文下标`() {
        val src = tiles("启动", "吧")
        val (out, _) = splitSelectedTilesToChars(src, setOf(0))
        val total = out.joinToString("") { it.text }
        assertEquals("启动吧", total)
        out.forEach { tile ->
            assertEquals(tile.text, total.substring(tile.start, tile.end))
        }
    }

    @Test
    fun `选中集合容量与词块表一致`() {
        val src = tiles("启动", "吧")
        val (out, sel) = splitSelectedTilesToChars(src, setOf(0))
        assertTrue("选中下标不能越界", sel.all { it in out.indices })
    }
}
