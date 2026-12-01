package com.hyperboom.capture.root

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 遍历预算用尽后的补救必须是**续扫**，不能是重扫。
 *
 * ## 这条测试在防什么
 *
 * 旧实现撞到预算后把结果全清空、从根重来一遍。真机证据（QQ 公众号文章页）：
 *
 *     traversal incomplete at visited=230; retrying with larger budget
 *     retry done visited=244 incomplete=false blocks=50
 *
 * 只差 14 个节点扫完，却要重走一整个遍历 —— 一次长按 root=2324ms，
 * 四次里四次直接撞 3000ms 总超时。
 *
 * 改回"清空重扫"会让这个故障原样复现，所以用源码契约锁住。
 */
class TraversalContinuationTest {

    private val source: String by lazy {
        val root = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
            .first { File(it, "app/build.gradle.kts").isFile }
        File(root, "app/src/main/kotlin/com/hyperboom/capture/root/RootNodeMain.kt").readText()
    }

    /** 撞到预算之后那一段补救逻辑。 */
    private val continuation: String by lazy {
        source.substringAfter("if (scan.incomplete && !controlsOnly)").substringBefore("} finally {")
    }

    @Test
    fun `预算用尽后绝不能清空已扫结果`() {
        assertFalse(
            "补救时清空 blocks 就等于从根重扫，白烧一整个遍历",
            continuation.contains("blocks.clear()"),
        )
        assertFalse("补救时清空 nodes 同理", continuation.contains("scan.nodes.clear()"))
        assertFalse("补救时清空 foreignBounds 同理", continuation.contains("scan.foreignBounds.clear()"))
    }

    @Test
    fun `已访问节点数必须累计_不能清零`() {
        assertFalse(
            "visited 清零会让节点额度重算，等于放弃第一遍的成果",
            continuation.contains("scan.visited = 0"),
        )
    }

    @Test
    fun `续扫只放宽额度与时间`() {
        assertTrue("必须放宽节点额度", continuation.contains("scan.nodeLimit = MAX_NODES_RETRY"))
        assertTrue("必须放宽时间预算", continuation.contains("scan.budgetMs = TRAVERSE_BUDGET_RETRY_MS"))
        assertTrue("继续扫描前必须先把 incomplete 复位", continuation.contains("scan.incomplete = false"))
        assertTrue("续扫仍然要遍历同一棵树", continuation.contains("traverse("))
    }

    @Test
    fun `续扫预算要留出OCR兜底的余地`() {
        val retryBudget = Regex("TRAVERSE_BUDGET_RETRY_MS = (\\d+)L").find(source)?.groupValues?.get(1)?.toLong()
            ?: error("找不到 TRAVERSE_BUDGET_RETRY_MS")
        assertTrue(
            "续扫预算 ${retryBudget}ms 太大，会吃掉 3000ms 总窗口里 OCR 兜底的时间",
            retryBudget <= 1800L,
        )
        assertTrue("续扫预算太小就白放宽了", retryBudget >= 1200L)
    }

    @Test
    fun `列表元信息查询必须被类名预筛`() {
        // collectionItemInfo / collectionInfo 都是跨进程查询，不能每个节点都问。
        assertTrue("必须存在类名预筛", source.contains("isListCandidate(className)"))
        assertTrue(
            "collectionItemInfo 必须在预筛内部才查",
            source.contains("isListCandidate(className) &&\n            runCatching { node.collectionItemInfo != null }"),
        )
    }
}
