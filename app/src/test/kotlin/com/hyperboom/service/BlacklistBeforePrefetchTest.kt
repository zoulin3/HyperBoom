package com.hyperboom.service

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 黑名单必须在**按下**这一步就生效，不能只拦住长按。
 *
 * ## 真机故障（0.6.35）
 *
 * 用户把 `com.larus.nova` 加进黑名单，日志里两条互相打架：
 *
 *     13:48:51.737  Service: long press skipped, pkg=com.larus.nova (blacklist/ime)
 *     13:48:52.941  CAPTURE: start @(889,2102) fg=com.larus.nova
 *
 * 长按路径确实拦住了（球不弹），但按下时的预取仍然在截屏、扫节点树、
 * 跑 OCR —— 用户看到的就是"黑名单失效"。
 *
 * 根因：`prefetchRootNodes` 自己带 shouldHandle，可它在按下的协程里
 * 排在 `OrbBackdropPrefetch` 和一堆 IO **之后**，而且
 * `OrbBackdropPrefetch` 根本不做黑名单判断。
 *
 * 修法是把判据提到这个协程的最前面。这条测试锁住"必须在截图之前"。
 */
class BlacklistBeforePrefetchTest {

    private val source: String by lazy {
        val root = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
            .first { File(it, "app/build.gradle.kts").isFile }
        File(root, "app/src/main/kotlin/com/hyperboom/service/BoomRunService.kt").readText()
    }

    /** 按下时那个协程的尾巴：从发起到结尾。 */
    private val downCoroutine: String by lazy {
        source.substringAfter("systemUiDownProbeJob = scope.launch {")
            .substringBefore("// 手指是否**真的**还按在屏幕上")
    }

    @Test
    fun `按下协程必须在截图之前检查黑名单`() {
        val guardAt = downCoroutine.indexOf("AppBlacklist.shouldHandle")
        val shotAt = downCoroutine.indexOf("OrbBackdropPrefetch.prefetch")
        val rootAt = downCoroutine.indexOf("prefetchRootNodes(")
        assertTrue("按下协程里必须有一次黑名单判定", guardAt >= 0)
        assertTrue("必须在截图之前", guardAt < shotAt)
        assertTrue("必须在 root 预取之前", guardAt < rootAt)
    }

    @Test
    fun `黑名单命中后必须直接返回_不能继续截图`() {
        val guard = downCoroutine.substringAfter("AppBlacklist.shouldHandle")
            .substringBefore("OrbBackdropPrefetch.prefetch")
        assertTrue("黑名单命中后必须 return@launch", guard.contains("return@launch"))
    }

    @Test
    fun `两条链路必须用同一个判据`() {
        // 长按路径与按下路径都用 AppBlacklist.shouldHandle，不能各写各的规则。
        val longPress = source.substringAfter("val fg = com.hyperboom.core.ForegroundApp.current()")
            .substringBefore("拇指按压判定")
        assertTrue("长按路径也要用同一个 shouldHandle", longPress.contains("AppBlacklist.shouldHandle"))
        assertTrue("按下路径要用同一个 shouldHandle", downCoroutine.contains("AppBlacklist.shouldHandle"))
    }

    @Test
    fun `预取内部仍保留兜底判定`() {
        // 即便外部提前拦了，prefetchRootNodes 自己也该继续防着。
        val prefetch = source.substringAfter("private fun prefetchRootNodes(")
            .substringBefore("// A cancelled blocking root read")
        assertTrue(
            "prefetchRootNodes 内部必须保留 shouldHandle 兜底",
            prefetch.contains("AppBlacklist.shouldHandle"),
        )
        assertFalse("兜底不能写成永远返回 true 的空判定", prefetch.contains("shouldHandle(this, null)"))
    }
}
