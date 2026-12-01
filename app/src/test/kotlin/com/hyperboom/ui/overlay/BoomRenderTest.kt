package com.hyperboom.ui.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 离屏渲染 + 几何回归。
 *
 * ## 为什么要有它
 *
 * 「整行底框」「蓝色高亮」「挤压位移」这些是纯视觉问题，
 * 以前只能装包后由人看截图判断，一轮几分钟。
 * 这里直接把同真机的几何算法跑在 JVM 上出 PNG，
 * 一眼就能看出框错没错位、底框有没有铺满整行。
 *
 * ## 图片在哪
 *
 * `app/build/boom-render/` 下的 PNG。
 * 跑 `./gradlew :app:testDebugUnitTest` 自动生成。
 */
class BoomRenderTest {

    private val outDir = File("build/boom-render")

    private val sample = "今天下午开会记得带那份报告，明天上午十点前发给我。"

    /** 真机 android.icu 词典分词的结果（JVM 的 java.text 不会这样切）。 */
    private val icuTiles = listOf(
        "今天", "下午", "开会", "记得", "带", "那份", "报告", "，",
        "明天", "上午", "十点", "前", "发给", "我", "。",
    )

    @Test
    fun `渲染_浅色_选中一个词应框住整行`() {
        val f = BoomOffscreenRenderer.render(
            text = sample,
            selectedTexts = setOf("今天"),
            dark = false,
            outFile = File(outDir, "light_row.png"),
            title = "LIGHT / 选中「今天」→ 应框住整行",
            tilesOverride = icuTiles,
        )
        assertTrue("应生成图片", f.isFile && f.length() > 0)
    }

    @Test
    fun `渲染_深色_选中一个词应框住整行`() {
        val f = BoomOffscreenRenderer.render(
            text = sample,
            selectedTexts = setOf("今天"),
            dark = true,
            outFile = File(outDir, "dark_row.png"),
            title = "DARK / 选中「今天」→ 应框住整行",
            tilesOverride = icuTiles,
        )
        assertTrue(f.isFile && f.length() > 0)
    }

    @Test
    fun `渲染_未选中_无底框`() {
        val f = BoomOffscreenRenderer.render(
            text = sample,
            selectedTexts = emptySet(),
            dark = false,
            outFile = File(outDir, "light_none.png"),
            title = "LIGHT / 未选中",
            tilesOverride = icuTiles,
        )
        assertTrue(f.isFile && f.length() > 0)
    }

    @Test
    fun `渲染_浅色_连续多词共用一整块蓝底`() {
        val f = BoomOffscreenRenderer.render(
            text = sample,
            selectedTexts = setOf("今天", "下午"),
            dark = false,
            outFile = File(outDir, "light_multi.png"),
            title = "LIGHT / 连续两词 → 一块蓝底",
            tilesOverride = icuTiles,
        )
        assertTrue(f.isFile && f.length() > 0)
    }

    @Test
    fun `渲染_跨行选中_背景必须连成一整块并覆盖中间行`() {
        // 用户场景：三行，第一行和第三行各选一个字，中间第二行一个字都不选。
        // "\n" 是强制换行标记，保证确实是三行结构。
        val tiles = listOf(
            "展开", "工作", "过程", "我要", "背景",
            "\n",
            "假设", "一共", "有", "三行", "第一行",
            "\n",
            "个选", "一个", "文字", "背景", "长度",
        )
        val f = BoomOffscreenRenderer.render(
            text = tiles.filter { it != "\n" }.joinToString(""),
            selectedTexts = setOf("展开", "个选"),
            dark = false,
            outFile = File(outDir, "light_span.png"),
            title = "LIGHT / 首行+末行选中 → 背景连成一块并盖住中间行",
            tilesOverride = tiles,
        )
        assertTrue(f.isFile && f.length() > 0)
    }

    @Test
    fun `跨行背景_纵向范围必须贯通首末行`() {
        val rowTops = listOf(0f, 200f, 400f)
        val rowBoxHeight = 36f * 2.75f + ROW_BOX_PAD_PX * 2f
        val box = boomSelectionBgBox(
            rowTops = rowTops,
            minRow = 0,
            maxRow = 2,
            rowBoxHeight = rowBoxHeight,
            shiftOf = { 0f },
        )
        assertTrue("必须有背景", box != null)
        box!!
        assertTrue("上沿要在首行词块之上", box.top < rowTops[0])
        assertTrue(
            "下沿必须超过末行词块底部，中间行天然被覆盖",
            box.bottom > rowTops[2] + 36f * 2.75f,
        )
        assertTrue("高度应跨三行", box.height > 500f)
    }

    @Test
    fun `跨行背景_只剩两行时下沿应上移`() {
        val rowTops = listOf(0f, 200f, 400f)
        val h = 36f * 2.75f + ROW_BOX_PAD_PX * 2f
        val three = boomSelectionBgBox(rowTops, 0, 2, h) { 0f }!!
        val two = boomSelectionBgBox(rowTops, 0, 1, h) { 0f }!!
        assertTrue("取消末行后下沿必须上移（这就是丝滑收缩）", two.bottom < three.bottom)
        assertEquals("上沿不动", three.top, two.top, 0.01f)
    }

    @Test
    fun `渲染_同行不相邻两段高亮_不得粘连`() {
        // 选「今天」和「报告」，中间隔了 开会/记得/带/那份 四块
        val f = BoomOffscreenRenderer.render(
            text = sample,
            selectedTexts = setOf("今天", "报告"),
            dark = false,
            outFile = File(outDir, "light_apart.png"),
            title = "LIGHT / 同行两段不相邻 → 必须分开、不能黏成一块",
            tilesOverride = icuTiles,
        )
        assertTrue(f.isFile && f.length() > 0)
    }

    @Test
    fun `同行不相邻选区必须是两个独立矩形`() {
        val tiles = listOf(
            "今天", "下午", "开会", "记得", "带", "那份", "报告",
        )
        val widths = FloatArray(tiles.size) { 100f }
        val layout = layoutBoomTiles(
            widths = widths,
            maxWidth = 2000f,
            tileHeight = 100f,
            tileGap = 10f,
            rowGap = 10f,
            lineGap = 0f,
            breakBefore = BooleanArray(tiles.size),
        )
        // 选第 0 个和第 6 个：各成一个高亮块，中间空着
        val runs = computeBoomRuns(layout, setOf(0, 6), 100f)
        assertEquals(2, runs.size)
        val rects = runs.values.sortedBy { it.left }
        val gapBetween = rects[1].left - rects[0].right
        assertTrue("两块之间必须有实际空隙，当前 $gapBetween", gapBetween > 100f)
    }

    @Test
    fun `渲染_斩词后每个字独立高亮_不连成一片`() {
        val f = BoomOffscreenRenderer.render(
            text = sample,
            selectedTexts = setOf("启", "动"),
            dark = false,
            outFile = File(outDir, "split_chars.png"),
            title = "LIGHT / 斩词后 → 每字一块，不得连成一片",
            tilesOverride = listOf("启", "动", "大", "爆", "炸", "，", "\n", "今天", "下午"),
            splitChars = setOf("启", "动"),
        )
        assertTrue(f.isFile && f.length() > 0)
    }

    /*
     * 这两张图必须**显式给定词块**。
     *
     * JVM 单测没有 Android 的 ICU，BreakIterator 退化成"整句一块"，
     * 于是 selectedTexts 匹配不上任何词块，图上根本没有高亮 ——
     * 曾经渲染出来的"验收图"其实什么都没证明。
     * 显式传词块后，才能看出相邻词块是否各自独立。
     */
    @Test
    fun `渲染_相邻多个词块各成一块_不再黏成一条`() {
        val f = BoomOffscreenRenderer.render(
            text = sample,
            selectedTexts = setOf("今天", "下午", "开会"),
            dark = false,
            outFile = File(outDir, "adjacent_words.png"),
            title = "LIGHT / 相邻三个词块 → 各自独立，不黏成一长条",
            tilesOverride = icuTiles,
        )
        assertTrue(f.isFile && f.length() > 0)
    }

    @Test
    fun `渲染_相邻四块深色主题_四块独立高亮`() {
        val f = BoomOffscreenRenderer.render(
            text = sample,
            selectedTexts = setOf("今天", "下午", "开会", "记得"),
            dark = true,
            outFile = File(outDir, "adjacent_words_dark.png"),
            title = "DARK / 相邻四个词块 → 四块独立高亮",
            tilesOverride = icuTiles,
        )
        assertTrue(f.isFile && f.length() > 0)
    }

    // ---------------------------------------------------------------- 几何断言

    @Test
    fun `整行底框_横向铺满且覆盖词块上下`() {
        val d = 2.75f
        val tileH = 36f * d
        val pad = ROW_BOX_PAD_PX
        val rowTop = 100f
        val box = boomRowBox(
            rowTop = rowTop,
            width = 1000f,
            rowBoxHeight = tileH + pad * 2f,
            shift = 0f,
        )
        assertEquals("必须从最左开始铺满", 0f, box.left, 0.01f)
        assertEquals("必须铺到最右", 1000f, box.right, 0.01f)
        assertTrue("底框上沿要高于词块", box.top < rowTop)
        assertTrue("底框下沿要低于词块", box.bottom > rowTop + tileH)
        assertEquals("上下留白对称", rowTop - box.top, box.bottom - (rowTop + tileH), 0.01f)
    }

    @Test
    fun `挤压位移要收敛_不能拉出大片空洞`() {
        val d = 2.75f
        val tileH = BoomSpec.TileHeight.value * d
        val rowBoxHeight = tileH + ROW_BOX_PAD_PX * 2f
        val lift = rowBoxHeight * BoomSpec.SqueezeFactor

        /*
         * 需求变化过：早期要求“位移高于底框”，实测后发现那样会拉出
         * 一大片空白。现在改为**位移明显小于底框高**，
         * 只把行轻轻推开一点，视觉上才紧凑。
         */
        assertTrue("位移($lift)必须为正", lift > 0f)
        assertTrue(
            "位移($lift)应明显小于底框高($rowBoxHeight)，否则空洞太大",
            lift < rowBoxHeight * 0.8f,
        )
        assertTrue("但也不能小到看不出挤开", lift > rowBoxHeight * 0.3f)
    }

    @Test
    fun `底框与挤压在有位移时同步移动`() {
        val tileH = 36f * 2.75f
        val h = tileH + ROW_BOX_PAD_PX * 2f
        val a = boomRowBox(200f, 1000f, h, 0f)
        val b = boomRowBox(200f, 1000f, h, 50f)
        assertEquals("位移量必须原样体现到底框", 50f, b.top - a.top, 0.01f)
    }

    @Test
    fun `高亮块包住词块且随炸开进度放大`() {
        val rect = androidx.compose.ui.geometry.Rect(10f, 20f, 210f, 119f)
        val mid = boomRunBox(rect, shift = 0f, burstP = 0.5f)
        val full = boomRunBox(rect, shift = 0f, burstP = 1f)
        assertEquals("满进度必须等于目标矩形", 200f, full.width, 0.5f)
        assertTrue("中间进度应略小", mid.width < full.width)
        assertTrue("必须包含原矩形左侧", mid.left <= rect.left + 15f)
    }
}
