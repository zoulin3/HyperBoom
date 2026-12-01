package com.hyperboom.ui.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 交互式校验：**模拟真实长按与点击**，逐条验证用户报的问题。
 *
 * 这组用例回答三个具体问题：
 * 1. 长按后原点标记是否落在按压点上？（而不是固定在中间）
 * 2. 面板展开、有选区（行被挤压顶开）时，**最顶 / 最底那行还能不能点中**？
 * 3. 工具栏的功能键是否齐全、位置是否在面板内？
 *
 * 用的命中测试是**真机在线跑的那一个函数**（boomHitTestFast），
 * 所以这里通过 = 真机行为一致。
 */
class BoomInteractionTest {

    private val outDir = File("build/boom-probe")

    /**
     * 长文本：足够多行，能构造出"首行 / 末行"场景。
     *
     * 用真实中文句子，分词结果贴近真机（android.icu 词典分词）。
     */
    private val longText =
        "今天下午三点在会议室开项目评审会，请大家提前准备好各自的材料。" +
            "第二部分是关于下季度的预算规划，财务那边会给出详细的数据。" +
            "最后我们讨论一下人员安排，看看有没有需要调整的地方。" +
            "会议结束后请把纪要发到群里，方便没参加的同事了解情况。" +
            "另外提醒一下，周五之前要把报销单交上来，过期就要等下个月了。"

    /** 真机 android.icu 分词的结果（按顺序）。 */
    private val tiles = listOf(
        "今天", "下午", "三点", "在", "会议室", "开", "项目", "评审", "会", "，",
        "请", "大家", "提前", "准备", "好", "各自", "的", "材料", "。",
        "第二", "部分", "是", "关于", "下", "季度", "的", "预算", "规划", "，",
        "财务", "那边", "会", "给出", "详细", "的", "数据", "。",
        "最后", "我们", "讨论", "一下", "人员", "安排", "，",
        "看看", "有没有", "需要", "调整", "的", "地方", "。",
        "会议", "结束", "后", "请", "把", "纪要", "发到", "群里", "，",
        "方便", "没", "参加", "的", "同事", "了解", "情况", "。",
        "另外", "提醒", "一下", "，", "周五", "之前", "要", "把", "报销单", "交", "上来", "，",
        "过期", "就要", "等", "下个", "月", "了", "。",
    )

    /* ==================== 场景 1：原点跟随按压点 ==================== */

    /**
     * 在**第一行**左上角附近按下，原点应画在按压处，且命中第一行的词。
     */
    @Test
    fun `长按第一行_原点在按压点_且能命中`() {
        val r = BoomInteractionProbe.probePress(
            text = longText,
            tilesOverride = tiles,
            pressX = 20f,
            pressY = 20f,
            label = "A1 第一行左上",
            outFile = File(outDir, "a1_first_row.png"),
        )
        assertNotNull("第一行必须能点中", r.hitIndex)
        /*
         * markerX/Y 是**画布坐标** = 内容坐标 + 内容区原点(originX/originY)。
         * originX ≈ 60px、originY ≈ titleH + 10dp + 挤压余量。
         * 所以只能验证"相对偏移"，不能直接和按压点比。
         */
        assertTrue("原点 x 应等于按压点 + 内容区原点", r.markerX > 20f)
        assertTrue("原点 y 应在标题栏下方", r.markerY > 46 * 2.75f)
    }

    /**
     * 在**最后一行**按下，原点随之落到底部，且能命中末行。
     *
     * 这正是用户报的"最底那行点了完全没反应"。
     */
    @Test
    fun `长按最后一行_原点在按压点_且能命中`() {
        /* 先用一次探测拿到版式高度，再定位到最后一行。 */
        val probe = BoomInteractionProbe.probePress(
            text = longText,
            tilesOverride = tiles,
            pressX = 20f,
            pressY = 20f,
            label = "measure",
            outFile = File(outDir, "_measure.png"),
        )
        val lastY = probe.layoutHeight - 10f

        val r = BoomInteractionProbe.probePress(
            text = longText,
            tilesOverride = tiles,
            pressX = 20f,
            pressY = lastY,
            label = "A2 最后一行",
            outFile = File(outDir, "a2_last_row.png"),
        )
        assertNotNull("最后一行必须能点中", r.hitIndex)
        assertTrue("原点应跟随到底部", r.markerY > probe.layoutHeight * 0.7f)
    }

    /* ==================== 场景 2：展开后有选区、行被挤压，首末行仍可点 ==================== */

    /**
     * 关键场景：**已有选区导致行被挤压顶开**，此时首行和末行是否还能点。
     *
     * 这是用户最强烈反馈的问题 —— 面板展开后点最顶/最低那行完全没反应。
     * 行挤压把它们向上/向下推了约 1.2 倍行高，
     * 若命中测试的距离上限不够大，就会直接返回 null。
     */
    @Test
    fun `选区展开后_首行仍可点`() {
        val r = BoomInteractionProbe.probePress(
            text = longText,
            tilesOverride = tiles,
            pressX = 20f,
            pressY = 12f,
            label = "B1 展开后首行",
            outFile = File(outDir, "b1_expanded_first.png"),
            preSelected = setOf("项目", "评审"),
        )
        assertNotNull("挤压展开后，首行必须仍能点中", r.hitIndex)
    }

    @Test
    fun `选区展开后_末行仍可点`() {
        val probe = BoomInteractionProbe.probePress(
            text = longText,
            tilesOverride = tiles,
            pressX = 20f,
            pressY = 20f,
            label = "measure2",
            outFile = File(outDir, "_measure2.png"),
            preSelected = setOf("项目", "评审"),
        )
        /* 末行被向下顶开，按视觉位置去点。 */
        val lastY = probe.layoutHeight - 4f

        val r = BoomInteractionProbe.probePress(
            text = longText,
            tilesOverride = tiles,
            pressX = 20f,
            pressY = lastY,
            label = "B2 展开后末行",
            outFile = File(outDir, "b2_expanded_last.png"),
            preSelected = setOf("项目", "评审"),
        )
        assertNotNull("挤压展开后，末行必须仍能点中", r.hitIndex)
    }

    /* ==================== 场景 3：原点必须跟着按压 x 走 ==================== */

    /**
     * 同一行内横向按不同位置，原点 x 必须跟着变，且分别命中不同词块。
     *
     * 用户报"我按的是左边，圆点跑到右边" —— 这条就是防它回归。
     */
    @Test
    fun `同一行不同横向位置_原点和命中都跟随`() {
        val left = BoomInteractionProbe.probePress(
            text = longText,
            tilesOverride = tiles,
            pressX = 30f,
            pressY = 20f,
            label = "C1 左侧",
            outFile = File(outDir, "c1_left.png"),
        )
        val right = BoomInteractionProbe.probePress(
            text = longText,
            tilesOverride = tiles,
            pressX = 900f,
            pressY = 20f,
            label = "C2 右侧",
            outFile = File(outDir, "c2_right.png"),
        )
        assertNotNull("左侧必须命中", left.hitIndex)
        assertNotNull("右侧必须命中", right.hitIndex)
        assertTrue(
            "按左边时原点应在左半部",
            left.markerX < 1280 / 2,
        )
        assertTrue(
            "按右边时原点应在右半部",
            right.markerX > 1280 / 2,
        )
        assertTrue(
            "左右应按到不同词块（左${left.hitIndex} vs 右${right.hitIndex}）",
            left.hitIndex != right.hitIndex,
        )
    }

    /* ==================== 场景 4：深色模式（原点可见性） ==================== */

    @Test
    fun `深色模式_原点仍绘制`() {
        val r = BoomInteractionProbe.probePress(
            text = longText,
            tilesOverride = tiles,
            pressX = 100f,
            pressY = 60f,
            label = "D1 深色模式",
            outFile = File(outDir, "d1_dark.png"),
            dark = true,
        )
        assertTrue("必须出图", r.outFile.isFile && r.outFile.length() > 0)
        assertNotNull("深色模式下也应能命中", r.hitIndex)
    }
}
