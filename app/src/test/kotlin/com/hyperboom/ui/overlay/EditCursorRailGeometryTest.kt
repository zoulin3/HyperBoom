package com.hyperboom.ui.overlay

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 浮动光标条的几何：数值全部来自视频实测，与 `BigCursorView` 的
 * `getCursorHandleSlot` / `getCursorControlsLeft` 同一套规则。
 *
 * 视频 1280px 宽，1dp = 2.75px：
 * - 动作键直径 94px ≈ 34.18dp → 取 34dp；
 * - 相邻键中心视频 144px ≈ 52.4dp，但用户要求"工具栏贴近一点"，
 *   实际取 34dp 圆 + 6dp 缝隙 = 40dp 步进。
 */
class EditCursorRailGeometryTest {

    private val keyDiameter = 34f
    private val actionStep = 36f
    private val marginLeft = 17f
    private val marginRight = 16f
    private val viewport = 393f

    /** 屏幕正中间：整套控件放得下，光标取中间槽位 2。 */
    @Test
    fun cursorSitsInMiddleSlotWhenTheStripFits() {
        val slot = cursorHandleSlot(
            cursorX = viewport / 2f,
            viewportWidth = viewport,
            controlsWidth = 4 * actionStep + keyDiameter,
            actionStep = actionStep,
            handleWidth = keyDiameter,
            contentLeftInset = marginLeft,
            contentRightInset = marginRight,
        )
        assertEquals(2, slot)
    }

    /** 靠左时退到槽位 0，靠右时推到槽位 4 —— 但绝不夹紧光标本身。 */
    @Test
    fun cursorSwapsSlotsNearBothContentEdges() {
        val controlsWidth = 4 * actionStep + keyDiameter
        val leftSlot = cursorHandleSlot(
            cursorX = marginLeft + keyDiameter / 2f,
            viewportWidth = viewport,
            controlsWidth = controlsWidth,
            actionStep = actionStep,
            handleWidth = keyDiameter,
            contentLeftInset = marginLeft,
            contentRightInset = marginRight,
        )
        val rightSlot = cursorHandleSlot(
            cursorX = viewport - marginRight - keyDiameter / 2f,
            viewportWidth = viewport,
            controlsWidth = controlsWidth,
            actionStep = actionStep,
            handleWidth = keyDiameter,
            contentLeftInset = marginLeft,
            contentRightInset = marginRight,
        )
        assertEquals(0, leftSlot)
        assertEquals(4, rightSlot)
    }

    /** 无论哪个槽位，手柄中心都必须压回插入点 X。 */
    @Test
    fun handleCenterAlwaysReturnsToTheInsertionPoint() {
        for (cursorX in listOf(20f, 120f, 200f, 300f, 380f)) {
            for (slot in 0..4) {
                val controlsLeft = cursorControlsLeft(
                    cursorX = cursorX,
                    handleWidth = keyDiameter,
                    actionStep = actionStep,
                    handleSlot = slot,
                )
                val handleCenter = controlsLeft + slot * actionStep + keyDiameter / 2f
                assertEquals("cursorX=$cursorX slot=$slot", cursorX, handleCenter, 1f)
            }
        }
    }

    /** 条目宽度大于可用宽度时按屏幕左右半区兜底，不会把光标挤到另一侧。 */
    @Test
    fun narrowViewportFallsBackToNearestEdgeSlot() {
        val slot = cursorHandleSlot(
            cursorX = 20f,
            viewportWidth = 40f,
            controlsWidth = 4 * actionStep + keyDiameter,
            actionStep = actionStep,
            handleWidth = keyDiameter,
            contentLeftInset = marginLeft,
            contentRightInset = marginRight,
        )
        assertEquals(0, slot)
        val rightFallback = cursorHandleSlot(
            cursorX = 60f,
            viewportWidth = 40f,
            controlsWidth = 4 * actionStep + keyDiameter,
            actionStep = actionStep,
            handleWidth = keyDiameter,
            contentLeftInset = marginLeft,
            contentRightInset = marginRight,
        )
        assertEquals(4, rightFallback)
    }

    /** 视频实测尺寸必须落在实现常量上。 */
    @Test
    fun metricsMatchMeasuredVideo() {
        // 1280px 宽 / 2.75 = 465dp；按键 94px / 2.75 = 34.18dp
        /*
         * 用户要求再收紧：34dp 圆 + 2dp 缝 = 36dp 步进。
         *
         * 40dp 时整条工具栏（5 键）= 364dp ≈ 1183px，比可用宽 1173px 还宽，
         * cursorHandleSlot 的 minimumSlot > maximumSlot 恒成立，
         * 光标永远落进兜底分支、拖不到右半屏。收到 36dp 后整条 1131px，
         * 槽位计算恢复，光标能拖到最右。
         */
        
        /*
         * 用户两轮反馈后定稿：28dp 圆 + 2dp 缝 = 30dp 步进。
         * 34dp 时整条 5 键 1131px（占屏 88%），既大又挤掉了光标槽位的计算余量。
         */
        assertEquals(28f, EditMetrics.KeyDiameter.value, 0.5f)
        assertEquals(30f, EditMetrics.KeyStep.value, 0.6f)
        // 词高 91px / 2.75 = 33.1dp
        assertEquals(33f, EditMetrics.ChipHeight.value, 0.5f)
        // 首行顶部 390-272=118px / 2.75 = 42.9dp
        assertEquals(44f, EditMetrics.BoardTopPadding.value, 1.5f)
        // 底栏 2772-2597=175px / 2.75 = 63dp（含系统手势区，栏体 47dp）
        assertEquals(47f, EditMetrics.BottomBarHeight.value, 0.5f)
    }

    /** 源码时长：按压 70/120ms，光标位移 150ms。 */
    @Test
    fun motionTimingsMatchSource() {
        assertEquals(0.92f, EditMotion.PRESS_DOWN_SCALE, 1e-6f)
        assertEquals(70, EditMotion.PRESS_DOWN_MS)
        assertEquals(120, EditMotion.PRESS_UP_MS)
        assertEquals(150, EditMotion.CURSOR_MOVE_MS)
    }

    /** 转场锚点：单字必须落到覆盖它的原词块上（源码按字符区间匹配）。 */
    @Test
    fun glyphAnchorFollowsTheOriginalWordRange() {
        val ghosts = listOf(
            ChipGhostSeed(0, "Big", 0f, 0f, 200f, 90f, false, start = 0, end = 3),
            ChipGhostSeed(1, "Bang", 210f, 0f, 240f, 90f, false, start = 3, end = 7),
        )
        val inside = ghostAnchorFor(ghosts, Glyph("n", 5, 6, false))
        assertEquals("Bang", inside?.text)
        assertEquals(210f, inside?.left ?: -1f, 1e-6f)
        val spaceAfter = ghostAnchorFor(ghosts, Glyph(" ", 7, 8, true))
        assertEquals(null, spaceAfter)
    }

    /** 没有字符区间的老快照（start<0）不应匹配任何字符，避免误锚到第一块。 */
    @Test
    fun legacySeedWithoutRangesDoesNotAnchor() {
        val ghosts = listOf(ChipGhostSeed(0, "old", 0f, 0f, 100f, 90f, false))
        assertEquals(null, ghostAnchorFor(ghosts, Glyph("x", 4, 5, false)))
    }
}
