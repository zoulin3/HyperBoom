package com.hyperboom.service

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 黑名单要在**画球之前**拦住长按，不是只拦住识别窗。
 *
 * ## 真机故障（0.6.36）
 *
 * 黑名单应用里不再弹识别窗了，但识别球仍然闪一下。日志：
 *
 *     15:14:02.495  Service: onLongPress @ 285,1757
 *     15:14:02.713  Overlay: showHalo @285,1757 visible=true   ← 球已经画了
 *
 * 原因是黑名单判定写在 `continueLongPress` 那个后台协程里，而光晕是
 * `onLongPress` 里同步画的 —— 顺序上永远晚一步。
 *
 * 用户的期望是"完全规避"：球都不该出现，长按原样交给宿主应用。
 */
class BlacklistBeforeHaloTest {

    private val source: String by lazy {
        val root = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
            .first { File(it, "app/build.gradle.kts").isFile }
        File(root, "app/src/main/kotlin/com/hyperboom/service/BoomRunService.kt").readText()
    }

    /** `onLongPress` 到画球之前那一段。 */
    private val preHalo: String by lazy {
        source.substringAfter("override fun onLongPress(x: Float, y: Float) {")
            .substringBefore("showPreCheckFeedback(x, y)")
    }

    @Test
    fun `黑名单判定必须排在画球之前`() {
        assertTrue(
            "onLongPress 里必须在 showPreCheckFeedback 之前检查黑名单，否则球会先亮",
            preHalo.contains("AppBlacklist.shouldHandle"),
        )
    }

    @Test
    fun `命中黑名单必须直接返回_不画球不震动`() {
        val guard = preHalo.substringAfter("AppBlacklist.shouldHandle")
        assertTrue("命中后必须 return，不能往下走到画球", guard.contains("return"))
    }

    @Test
    fun `画球前不得跑阻塞的 dumpsys`() {
        /*
         * 这里是长按回调的同步路径，任何 dumpsys 都会直接变成"长按变迟钝"。
         * 必须用 DOWN 阶段记下的包名，或读缓存，不能强制刷新。
         */
        assertTrue(
            "必须优先用 DOWN 记录下来的包名",
            preHalo.contains("downForegroundPkg"),
        )
        assertTrue(
            "兜底只能读缓存，不能 current(force = true)",
            !preHalo.contains("current(force = true)"),
        )
    }

    @Test
    fun `按下时必须记录并清空前台包名`() {
        val down = source.substringAfter("downGeneration = generation")
            .substringBefore("longPressActive = false")
        assertTrue("每次按下都要清空上一次的包名，避免用到别的应用的结论", down.contains("downForegroundPkg = null"))
        assertTrue("按下探针读到包名后要记下来", source.contains("downForegroundPkg = pkg"))
    }

    @Test
    fun `三条链路必须共用同一个判据`() {
        // 长按前、预取前、后台协程里都用 AppBlacklist.shouldHandle，不能各写一套。
        val occurrences = Regex("AppBlacklist\\.shouldHandle").findAll(source).count()
        assertTrue("至少三处（画球前 / 预取前 / 后台兜底）都该用同一个判据，实际 $occurrences", occurrences >= 3)
    }
}
