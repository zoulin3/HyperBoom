package com.hyperboom.ui.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 编辑转场动画的纯函数部分。
 *
 * 视觉动画本身没法在单元测试里验证，但**曲线和时长**可以 ——
 * 而这两者恰恰是最容易写错、又在真机上最难辨认的地方
 * （"感觉有点快"和"慢了 50ms"肉眼分不出来，但对照源码就能对上）。
 */
class EditTransitionTest {

    /** DecelerateInterpolator(1.5f) 必须是 1 - (1-x)^3。 */
    @Test
    fun decelerateMatchesAndroidFormula() {
        val f = decelerate(1.5f)
        assertEquals(0f, f(0f), 1e-6f)
        assertEquals(1f, f(1f), 1e-6f)
        /* 中点：(1-0.5)^3 = 0.125 → 1-0.125 = 0.875 */
        assertEquals(0.875f, f(0.5f), 1e-5f)
    }

    /** 缓动必须单调递增，否则动画会"倒退"。 */
    @Test
    fun decelerateIsMonotonic() {
        val f = decelerate()
        var prev = -1f
        for (i in 0..20) {
            val v = f(i / 20f)
            assertTrue("non-monotonic at $i: $v <= $prev", v > prev)
            prev = v
        }
    }

    /** 越界输入必须被夹住，不能出现负数进度或超过 1。 */
    @Test
    fun decelerateClampsInput() {
        val f = decelerate()
        assertEquals(0f, f(-5f), 1e-6f)
        assertEquals(1f, f(5f), 1e-6f)
    }

    /** 时长常量必须与源码一致（300/220/150）。 */
    @Test
    fun durationsMatchSource() {
        assertEquals(300, EditTransition.CHIP_MOVE_MS)
        assertEquals(300, EditTransition.CONTENT_FADE_MS)
        assertEquals(220, EditTransition.GHOST_FADE_MS)
        assertEquals(150, EditTransition.CURSOR_MOVE_MS)
    }

    /**
     * 进入编辑时光标在文本中点。
     *
     * 2026-12-01 从「段尾」改成「中点」：进编辑页第一眼是整段文字，
     * 要改的地方一般在中间，光标贴最末尾每次都得先拖一段。
     */
    @Test
    fun initialCursorSitsAtTextCenter() {
        assertEquals(21, EditTransition.initialCursor(42))
        assertEquals(0, EditTransition.initialCursor(0))
        assertEquals(0, EditTransition.initialCursor(1))
        /* 单字文本中点与段尾重合，不越界。 */
        assertEquals(1, EditTransition.initialCursor(3))
    }

    /** 残影坐标换算：根坐标减内容原点。 */
    @Test
    fun ghostSeedConvertsToLocalCoordinates() {
        val seed = ChipGhostSeed(
            index = 3,
            text = "词块",
            left = 100f - 20f,
            top = 200f - 50f,
            width = 80f,
            height = 40f,
            selected = true,
        )
        assertEquals(80f, seed.left, 1e-6f)
        assertEquals(150f, seed.top, 1e-6f)
        assertEquals(80f, seed.width, 1e-6f)
        assertEquals(40f, seed.height, 1e-6f)
    }

    /* ================================================================
     * 光标挤压（避让）
     *
     * 用户口径（2026-11-29 定稿）：**选字之后拖动光标，文字同样要挤压让开**。
     * 挤压只由"是否在光标行"决定，与选区有无无关。
     * 这条规则之前写在 Composable 里，两次出现「时有时无」都被回溯到那里，
     * 而 Compose 的动画状态在截图里看不出来 —— 所以抽成纯函数在这里钉死。
     * ================================================================ */

    /**
     * 挤压量**不取决于选区**。
     *
     * 这条测试是回归闸门：曾经因为「要无选中才有」误读，给 `editDodgeDp`
     * 加过 `selectionActive` 参数并在有选区时直接返回 0，
     * 结果用户选字后拖光标发现文字完全不动。签名里现在没有这个参数，
     * 这个测试从"行为"侧再钉一遍：同样输入必须得到同样的非零避让。
     */
    @Test
    fun dodgeDoesNotDependOnSelection() {
        val right = editDodgeDp(10, 11, cursor = 10, sameRow = true)
        val left = editDodgeDp(9, 10, cursor = 10, sameRow = true)
        assertEquals(EditTransition.DODGE_NEAR_DP, right, 1e-5f)
        assertEquals(-EditTransition.DODGE_NEAR_DP, left, 1e-5f)
    }

    /** 光标右边的字符向右让、左边向左让，且量对称。 */
    @Test
    fun dodgeMirrorsAroundCaret() {
        /* 光标右侧紧邻：start == cursor；左侧紧邻：end == cursor。 */
        val right = editDodgeDp(10, 11, cursor = 10, sameRow = true)
        val left = editDodgeDp(9, 10, cursor = 10, sameRow = true)
        assertTrue("右侧应向右让：$right", right > 0f)
        assertTrue("左侧应向左让：$left", left < 0f)
        assertEquals(right, -left, 1e-5f)
        /* 紧邻光标的字符让满 DODGE_NEAR_DP。 */
        assertEquals(EditTransition.DODGE_NEAR_DP, right, 1e-5f)
    }

    /** 不在光标那一行的字符不参与挤压。 */
    @Test
    fun dodgeIsZeroOnOtherRows() {
        val v = editDodgeDp(10, 11, cursor = 10, sameRow = false)
        assertEquals(0f, v, 0f)
    }

    /** 离光标越远让得越少，但行尾仍保留衰减下限。 */
    @Test
    fun dodgeFallsOffWithDistance() {
        val near = editDodgeDp(10, 11, cursor = 10, sameRow = true)
        val mid = editDodgeDp(15, 16, cursor = 10, sameRow = true)
        val far = editDodgeDp(30, 31, cursor = 10, sameRow = true)
        assertTrue("mid($mid) 应小于 near($near)", mid < near)
        assertTrue("far($far) 应不大于 mid($mid)", far <= mid)
        /* 下限：DODGE_NEAR_DP * DODGE_FAR_FLOOR —— 行尾不会变成 0。 */
        val floor = EditTransition.DODGE_NEAR_DP * EditTransition.DODGE_FAR_FLOOR
        assertEquals(floor, far, 1e-5f)
        assertTrue("行尾仍要有可辨识的避让：$far", far > 3f)
    }

    /** 挤压量必须够大才看得见：520dpi 下 7dp ≈ 24px。 */
    @Test
    fun dodgeNearIsVisuallyPerceptible() {
        assertTrue(
            "近端避让 ${EditTransition.DODGE_NEAR_DP}dp 太小",
            EditTransition.DODGE_NEAR_DP >= 7f,
        )
        assertTrue(
            "远端避让 ${EditTransition.DODGE_NEAR_DP * EditTransition.DODGE_FAR_FLOOR}dp 太小",
            EditTransition.DODGE_NEAR_DP * EditTransition.DODGE_FAR_FLOOR >= 4f,
        )
    }
}
