package com.hyperboom.ui.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 大爆炸面板的纯逻辑层测试。
 *
 * 只测不依赖 Android 运行时的部分（切词 / 排版 / 选区合并 / 命中 / 拖动语义 / 拼接），
 * 这些正是「排版错位」「高亮块不连续」「选了却复制不出」「拖动不能取消」的根源。
 *
 * ## 切词语义
 * 面板走**语义分词**（ICU 词典），不是一刀切成单字：
 * 「你好」是一个词，「大爆炸」是一个词，「，」单独成块。
 */
class BoomSplitPanelLogicTest {

    private val d = 2.75f // 520dpi 下的 density

    /** 造一批等宽词块，隔离地测排版/选区，不受分词结果影响。 */
    private fun uniformLayout(
        count: Int,
        widthDp: Float = 400f,
        tileWidthDp: Float = 33f,
        breakBefore: BooleanArray = BooleanArray(count),
    ): BoomLayoutResult = layoutBoomTiles(
        widths = FloatArray(count) { tileWidthDp * d },
        maxWidth = widthDp * d,
        tileHeight = 36f * d,
        tileGap = 3f * d,
        rowGap = 3f * d,
        lineGap = 9f * d,
        breakBefore = breakBefore,
    )

    // ---------------------------------------------------------------- 切词

    @Test
    fun `语义分词_整词不被拆成单字`() {
        val tiles = splitIntoBoomTiles("大爆炸分词")
        assertEquals("拼接必须还原原文", "大爆炸分词", tiles.joinToString("") { it.text })
        assertTrue("不该一刀切成单字", tiles.size < 5)
    }

    @Test
    fun `标点单独成块且标记为标点`() {
        val tiles = splitIntoBoomTiles("你好，世界！")
        assertEquals("你好，世界！", tiles.joinToString("") { it.text })
        val punc = tiles.filter { it.isPunctuation }.map { it.text }
        assertTrue("逗号必须单独成块", punc.contains("，"))
        assertTrue("感叹号必须单独成块", punc.contains("！"))
        tiles.filter { t -> t.text.any { it.isLetterOrDigit() } }.forEach {
            assertTrue("${it.text} 被误判成标点", !it.isPunctuation)
        }
    }

    @Test
    fun `中英混排各自成词`() {
        val tiles = splitIntoBoomTiles("使用 ML Kit V2 识别")
        val texts = tiles.map { it.text }
        /*
         * 空格不成块（原版同样把它过滤掉），但**偏移量保留** ——
         * 所以按原文下标拼回时空格会自然还原（见 `全选拼回原文`）。
         * 这里断言的是"去掉空白后能还原"，以及英文/数字不被拆成单字母。
         */
        assertEquals("使用MLKitV2识别", texts.joinToString(""))
        assertTrue("ML 应保持整词: $texts", texts.any { it == "ML" })
        assertTrue("V2 应保持整词: $texts", texts.any { it == "V2" })
        assertTrue("空格不该成块: $texts", texts.none { it.isBlank() })
    }

    @Test
    fun `emoji 不会劈成两个乱码块`() {
        val text = "a😀b"
        val tiles = splitIntoBoomTiles(text)
        assertEquals(text, tiles.joinToString("") { it.text })
        tiles.forEach { assertEquals(it.text, text.substring(it.start, it.end)) }
        assertTrue("emoji 必须完整存在于某个词块内", tiles.any { it.text.contains("😀") })
    }

    @Test
    fun `空白不入块_换行折算为 breakBefore`() {
        val text = "第一行\n第二行"
        val tiles = splitIntoBoomTiles(text)
        assertEquals(text.replace("\n", ""), tiles.joinToString("") { it.text })
        assertTrue("空白不该成块", tiles.none { it.text.isBlank() })
        val secondLineIndex = tiles.indexOfFirst { it.start > text.indexOf('\n') }
        assertTrue("必须有换行后的词块", secondLineIndex >= 0)
        assertTrue("换行后的第一个词块必须带 breakBefore", tiles[secondLineIndex].breakBefore)
        assertTrue("原文第一个词块不该带 breakBefore", !tiles.first().breakBefore)
    }

    @Test
    fun `词块区间能覆盖原文对应字符`() {
        val text = "炸开，看看 ML Kit"
        splitIntoBoomTiles(text).forEach { tile ->
            assertEquals(tile.text, text.substring(tile.start, tile.end))
        }
    }

    @Test
    fun `空文本没有词块`() {
        assertTrue(splitIntoBoomTiles("").isEmpty())
        assertTrue(splitIntoBoomTiles("   \n\t ").isEmpty())
    }

    // ---------------------------------------------------------------- 分词按钮

    @Test
    fun `分词按钮把选中词拆成单字且选中跟随`() {
        val text = "大爆炸"
        val tiles = splitIntoBoomTiles(text)
        val all = tiles.indices.toSet()
        val (nextTiles, nextSelected) = splitSelectedTilesToChars(tiles, all)
        assertEquals("拆完应当是逐字", text.length, nextTiles.size)
        assertEquals("每个字都要保持选中", text.length, nextSelected.size)
        assertEquals(text, nextTiles.joinToString("") { it.text })
        nextTiles.forEach { assertEquals(it.text, text.substring(it.start, it.end)) }
    }

    @Test
    fun `分词只影响选中部分`() {
        val text = "大爆炸分词"
        val tiles = splitIntoBoomTiles(text)
        val (nextTiles, nextSelected) = splitSelectedTilesToChars(tiles, setOf(0))
        assertEquals("拼回原文不能变", text, nextTiles.joinToString("") { it.text })
        assertTrue("拆出来的字必须仍被选中", nextSelected.isNotEmpty())
        assertTrue("未选中部分保持原词块", nextTiles.size >= tiles.size)
    }

    @Test
    fun `没选中时分词原样返回`() {
        val tiles = splitIntoBoomTiles("大爆炸")
        val (nextTiles, nextSel) = splitSelectedTilesToChars(tiles, emptySet())
        assertEquals(tiles, nextTiles)
        assertTrue(nextSel.isEmpty())
    }

    // ---------------------------------------------------------------- 排版

    @Test
    fun `自动折行_每行都不超过可用宽度`() {
        val maxWidth = 200f * d
        val layout = uniformLayout(count = 20, widthDp = 200f)
        assertTrue("应当折行", layout.rowCount > 1)
        layout.boxes.forEach { box ->
            assertTrue("右边界越界: ${box.right}", box.right <= maxWidth + 0.5f)
            assertTrue("左边界为负", box.left >= -0.5f)
        }
    }

    @Test
    fun `同一行的词块 top 相同且从左到右递增`() {
        val layout = uniformLayout(count = 6)
        val row0 = layout.boxes.filter { it.row == 0 }.sortedBy { it.left }
        assertTrue(row0.size > 1)
        val top = row0.first().top
        row0.forEach { assertEquals(top, it.top, 0.01f) }
        row0.zipWithNext().forEach { (a, b) -> assertTrue(b.left > a.right) }
    }

    @Test
    fun `行与行不重叠`() {
        val layout = uniformLayout(count = 20, widthDp = 200f)
        val rows = layout.boxes.groupBy { it.row }.toSortedMap()
        assertTrue(rows.size > 1)
        rows.entries.zipWithNext().forEach { (a, b) ->
            assertTrue(
                "行 ${a.key} 与 ${b.key} 重叠",
                b.value.minOf { it.top } >= a.value.maxOf { it.bottom } - 0.01f,
            )
        }
    }

    @Test
    fun `硬换行强制另起一行`() {
        val layout = layoutBoomTiles(
            widths = FloatArray(2) { 40f * d },
            maxWidth = 1000f * d, // 足够宽，只能靠换行符分行
            tileHeight = 36f * d,
            tileGap = 3f * d,
            rowGap = 3f * d,
            lineGap = 9f * d,
            breakBefore = booleanArrayOf(false, true),
        )
        assertEquals(2, layout.rowCount)
        assertTrue(layout.boxes[1].row > layout.boxes[0].row)
        assertTrue(layout.boxes[1].top > layout.boxes[0].top)
    }

    @Test
    fun `空文本得到空版式`() {
        assertEquals(BoomLayoutResult.Empty, uniformLayout(count = 0))
        assertEquals(BoomLayoutResult.Empty, layoutBoomTiles(
            widths = FloatArray(0),
            maxWidth = 100f,
            tileHeight = 10f,
            tileGap = 1f,
            rowGap = 1f,
            lineGap = 1f,
            breakBefore = BooleanArray(0),
        ))
    }

    // ---------------------------------------------------------------- 高亮块

    /*
     * 规则变更：高亮块与词块**一一对应**，同行相邻也不再合并。
     *
     * 旧断言写的是"连续选中必须只有一块高亮"，
     * 那正是用户反复抱怨的"黏在一起"。
     * 下面按新语义重写：选 N 个词块 = N 个高亮块。
     */

    @Test
    fun `连续选中三个词块得到三块高亮`() {
        val layout = uniformLayout(count = 5)
        val runs = computeBoomRuns(layout, setOf(0, 1, 2), 36f * d)
        assertEquals("一个词块一个高亮块，不得合并", 3, runs.size)
    }

    @Test
    fun `每块高亮精确贴合自己的词块`() {
        val layout = uniformLayout(count = 5)
        val runs = computeBoomRuns(layout, setOf(0, 1, 2), 36f * d)
        listOf(0, 1, 2).forEach { i ->
            val box = layout.boxes[i]
            val rect = runs.values.first {
                kotlin.math.abs(it.left - box.left) < 0.01f
            }
            assertEquals(box.left, rect.left, 0.01f)
            assertEquals(box.right, rect.right, 0.01f)
        }
    }

    @Test
    fun `不连续选中同样是多块`() {
        val layout = uniformLayout(count = 5)
        val runs = computeBoomRuns(layout, setOf(0, 1, 4), 36f * d)
        assertEquals(3, runs.size)
    }

    @Test
    fun `跨行选中_每行内的每个词块各一块`() {
        val layout = uniformLayout(count = 20, widthDp = 200f)
        assertTrue(layout.rowCount > 1)
        val all = layout.boxes.map { it.index }.toSet()
        val runs = computeBoomRuns(layout, all, 36f * d)
        assertEquals("全选 = 词块总数块高亮", layout.boxes.size, runs.size)
        runs.forEach { (_, rect) ->
            assertEquals(36f * d, rect.height, 0.01f)
        }
    }

    @Test
    fun `没有选中时不产出高亮块`() {
        assertTrue(computeBoomRuns(uniformLayout(count = 3), emptySet(), 36f * d).isEmpty())
    }

    @Test
    fun `选中集合含越界下标不会崩`() {
        val layout = uniformLayout(count = 3)
        assertEquals(1, computeBoomRuns(layout, setOf(0, 99), 36f * d).size)
    }

    // ---------------------------------------------------------------- 命中测试

    @Test
    fun `点在词块内命中自己`() {
        val layout = uniformLayout(count = 5)
        val box = layout.boxes[2]
        assertEquals(2, boomHitTest(layout.boxes, box.left + 1f, box.top + 1f, 36f * d))
    }

    @Test
    fun `点在间隙里命中最近的词块`() {
        val layout = uniformLayout(count = 5)
        val gapX = (layout.boxes[0].right + layout.boxes[1].left) / 2f
        val hit = boomHitTest(layout.boxes, gapX, layout.boxes[0].top + 5f, 36f * d)
        assertTrue("间隙应该兜底命中相邻块", hit == 0 || hit == 1)
    }

    @Test
    fun `点在远处空白不命中`() {
        val layout = uniformLayout(count = 3)
        assertNull(boomHitTest(layout.boxes, 5000f, 5000f, 36f * d))
    }

    // ---------------------------------------------------------------- 拖动语义

    @Test
    fun `拖动取消_从已选中的锚点开始会减选`() {
        var result: Set<Int> = emptySet()
        applyBoomLane(
            from = 1, to = 3, deselect = true,
            selection = setOf(0, 1, 2, 3, 4),
            onChange = { result = it },
        )
        assertEquals("1..3 必须被取消，0 和 4 保留", setOf(0, 4), result)
    }

    @Test
    fun `拖动加选_从未选中的锚点开始会增选`() {
        var result: Set<Int> = emptySet()
        applyBoomLane(
            from = 1, to = 3, deselect = false,
            selection = setOf(0, 4),
            onChange = { result = it },
        )
        assertEquals(setOf(0, 1, 2, 3, 4), result)
    }

    @Test
    fun `反向拖动区间也能正确应用`() {
        var result: Set<Int> = emptySet()
        applyBoomLane(
            from = 4, to = 2, deselect = false,
            selection = emptySet(),
            onChange = { result = it },
        )
        assertEquals("反向拖动必须等价于 2..4", setOf(2, 3, 4), result)
    }

    // ---------------------------------------------------------------- 挤压

    @Test
    fun `行挤压_上方上移下方下移`() {
        assertEquals("上方行往上让", -1f, boomRowShift(0, 2, 3), 0.001f)
        assertEquals("下方行往下让", 1f, boomRowShift(5, 2, 3), 0.001f)
        /*
         * 选区行自身不再位移。
         *
         * 曾经取 -0.35（本行上移），叠加下方行的 +1 后缝隙达 1.35 倍位移，
         * 比底框高出近 40%，会拉出过大的空洞。
         * 现在本行静止，缝隙正好等于一倍位移，仍严格大于底框高。
         */
        assertEquals("选区行自身保持不动", 0f, boomRowShift(2, 2, 3), 0.001f)
        assertEquals("无选区时不动", 0f, boomRowShift(1, -1, -1), 0.001f)
    }

    // ---------------------------------------------------------------- 拼接

    @Test
    fun `连续选中拼回原文前缀`() {
        val text = "大爆炸分词"
        val tiles = splitIntoBoomTiles(text)
        val out = sliceBoomSelection(text, tiles, setOf(0, 1))
        assertTrue("必须是原文前缀: $out", text.startsWith(out))
        assertTrue(out.isNotEmpty())
    }

    @Test
    fun `不连续选中用空格分段且不吞掉未选词`() {
        val text = "一二三四五"
        val tiles = splitIntoBoomTiles(text)
        // ICU 可能把整串连续中文切成一个词，这里按"至少两块"再断言。
        val first = 0
        val last = tiles.lastIndex
        val out = sliceBoomSelection(text, tiles, setOf(first, last))
        if (tiles.size >= 3) {
            val middle = text.substring(tiles[1].start, tiles[tiles.size - 2].end)
            assertTrue("未选中的内容被拼进来了: $out", !out.contains(middle))
        }
        assertTrue("首尾都选中，结果不能为空", out.isNotEmpty())
    }

    @Test
    fun `空选中拼回空串`() {
        val text = "一二三"
        assertEquals("", sliceBoomSelection(text, splitIntoBoomTiles(text), emptySet()))
    }

    @Test
    fun `全选拼回原文`() {
        val text = "大爆炸，分词 ML Kit"
        val tiles = splitIntoBoomTiles(text)
        val out = sliceBoomSelection(text, tiles, tiles.indices.toSet())
        assertEquals("全选必须还原整段原文", text, out)
    }

    // ---------------------------------------------------------------- 宽度规则

    @Test
    fun `单字宽度不小于最小值`() {
        /* 下限取自 BoomSpec，别再硬编码数字：尺寸按参考图实测调整过一次。 */
        assertEquals(BoomSpec.MinTileWidth.value * d, tileWidthPx(2f, false, d, 99999f), 0.5f)
    }

    @Test
    fun `标点最小宽度比文字窄`() {
        val word = tileWidthPx(2f, false, d, 99999f)
        val punc = tileWidthPx(2f, true, d, 99999f)
        assertTrue("标点应更窄", punc < word)
        assertEquals(BoomSpec.MinPunctWidth.value * d, punc, 0.5f)
    }

    @Test
    fun `超长文字不会超过可用宽度`() {
        val maxWidth = 200f * d
        assertTrue(tileWidthPx(100000f, false, d, maxWidth) <= maxWidth + 0.01f)
    }
}
