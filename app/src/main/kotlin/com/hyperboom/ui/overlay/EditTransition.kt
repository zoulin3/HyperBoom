package com.hyperboom.ui.overlay

/**
 * 大爆炸 ⇄ 编辑页的转场动画参数。
 *
 * ## 全部取自 NovaText 源码
 *
 * | 常量 | 源码位置 | 值 |
 * |---|---|---|
 * | [CHIP_MOVE_MS] | `animateModeTransition` 的 `chip.animate().setDuration` | 300ms |
 * | [CONTENT_FADE_MS] | 同上 `contentOpacity.setDuration` | 300ms |
 * | [GHOST_FADE_MS] | 同上 `oldLayout.animate().setDuration` | 220ms |
 * | [CURSOR_MOVE_MS] | `BigCursorView.showCursorAnimated` 的 duration 参数 | 150ms |
 * | [DECELERATE_FACTOR] | `new DecelerateInterpolator(1.5f)` 处处沿用 | 1.5 |
 * | [CURSOR_DODGE_DP] | `dimens.xml` `edit_cursor_dodge_offset` | 12dp |
 * | [EDIT_CHIP_MIN_DP] / [EDIT_CHIP_BASE_DP] | `edit_word_min_width` / `edit_word_base_width` | 24dp / 9dp |
 *
 * ## 源码里三条值得照抄的细节
 *
 * 1. **透明度归整层、位移归单块**
 *    `animateModeTransition` 的注释写得很明确：
 *    「Each chip owns only movement. Opacity belongs to the complete content
 *    layer above so background and glyph can never enter the frame at
 *    different strengths.」
 *    也就是说词块自己只做位移，整个内容层统一做透明度。
 *    分开做会出现"底板先亮起来、字还没到"的闪帧。
 *
 * 2. **屏幕外的行不参与动画**
 *    `if (!targetVisible) { chip.setTranslationX(0f); ... continue; }` ——
 *    长文本会有几百个词块，给屏幕外的块都建渲染线程动画器纯属浪费。
 *
 * 3. **进入编辑时光标在段尾**
 *    `final int initialCursorOffset = text.length();`
 *    「Entering edit mode starts at the paragraph tail, matching the original
 *    BigBang editor.」
 */
internal object EditTransition {
    /** 词块归位时长。 */
    const val CHIP_MOVE_MS = 300

    /** 内容层淡入时长。 */
    const val CONTENT_FADE_MS = 300

    /** 旧布局残影淡出时长。 */
    const val GHOST_FADE_MS = 220

    /** 光标跟随移动时长（`showCursorAnimated` 传入的 duration）。 */
    const val CURSOR_MOVE_MS = 150

    /** DecelerateInterpolator 的减速因子。 */
    const val DECELERATE_FACTOR = 1.5f

    /** 光标避让偏移（dp）。 */
    const val CURSOR_DODGE_DP = 12f

    /**
     * 光标两侧字符各自的避让量（dp）。
     *
     * 取 [CURSOR_DODGE_DP] 的 0.62 倍（≈7.4dp）：光标因此拿到约 15dp 的落脚空间。
     * 曾经用过一半（6dp），在 520dpi 上只有 ~19px，加上下面的衰减后
     * 只剩几像素 —— 用户直接反馈「没有挤压动画」。所以这里给足，衰减再收。
     */
    const val DODGE_NEAR_DP = 7.44f

    /** 避让衰减在第几个字符处见底（再远的不再衰减）。 */
    const val DODGE_FALLOFF_SPAN = 10

    /** 衰减下限：行尾字符仍保留 62% 的避让量，整行像被顶开而不是刚性平移。 */
    const val DODGE_FAR_FLOOR = 0.62f

    /** 编辑态词块最小宽（dp）。 */
    const val EDIT_CHIP_MIN_DP = 24f

    /** 编辑态词块基础宽（dp）。 */
    const val EDIT_CHIP_BASE_DP = 9f

    /**
     * 进入编辑时的初始光标位置。
     *
     * ## 2026-12-01：改成文本中点
     *
     * 原来照搬 BigBang 源码，固定放在**段尾**（`text.length`）。
     * 实际用起来不对：进编辑页第一眼看到的是整段文字，
     * 大多数人要改的地方在中间，光标贴在最末尾反而每次都要先拖一段。
     *
     * 现在取中点。`EditSessionState.start` 的默认参数也是 `text.length / 2`，
     * 两边一致，不会出现"调用方没传就落到别处"的错位。
     */
    fun initialCursor(textLength: Int): Int = textLength / 2
}

/**
 * 单个字符卡的光标避让量（dp，正数向右让、负数向左让）。
 *
 * ## 什么时候有避让
 *
 * **只看一条**：这个字符是不是在光标所在那一行（`sameRow`）。
 *
 * 不在光标行 → 0，其他行不动 —— 全页一起挤会让文字乱抖。
 *
 * ## 与选区无关（2026-11-29 定稿）
 *
 * 曾经这里还有一个"有选区就不挤"的前置条件（`selectionActive`），
 * 是据「挤压动画要无选中才有」这句需求加的。
 * 用户实际验收时明确：**选字之后拖动光标，文字同样要挤压让开**。
 * 所以该条件已删除 —— 选区存在与否不影响避让，只影响配色与选区底框。
 *
 * 判定抽成纯函数（而不是写在 Composable 里），是为了能被单元测试直接钉住 ——
 * 之前两次「挤压时有时无」都是状态问题，而 Compose 的动画状态在截图里看不出来。
 *
 * ## 为什么按距离衰减
 *
 * 紧邻光标的字符让满 [EditTransition.DODGE_NEAR_DP]，越远越少，
 * 最低到 [EditTransition.DODGE_FAR_FLOOR]。这样像布料被顶开，
 * 而不是整行做一次刚性平移。
 */
internal fun editDodgeDp(
    glyphStart: Int,
    glyphEnd: Int,
    cursor: Int,
    sameRow: Boolean,
): Float {
    if (!sameRow) return 0f
    val distance = if (glyphStart >= cursor) glyphStart - cursor else cursor - glyphEnd
    val span = EditTransition.DODGE_FALLOFF_SPAN
    val falloff = 1f -
        (1f - EditTransition.DODGE_FAR_FLOOR) * (distance.coerceAtMost(span).toFloat() / span)
    val amount = EditTransition.DODGE_NEAR_DP * falloff
    return if (glyphStart >= cursor) amount else -amount
}

/**
 * 时间反转后的缓动。
 *
 * 进入用 `e(f)` 把值从 0 推到 1；退出若用同一条缓动把值从 1 推到 0，
 * 得到的是上下翻转的曲线（起步快、收尾慢），并不是进入动画倒着放。
 * 要让退出逐帧等于"进入的录像倒放"，插值系数必须是 `1 - e(1 - f)`。
 */
internal fun reversedEasing(base: androidx.compose.animation.core.Easing):
    androidx.compose.animation.core.Easing =
    androidx.compose.animation.core.Easing { f -> 1f - base.transform(1f - f) }

/**
 * DecelerateInterpolator(1.5f) 的纯公式实现。
 *
 * Android 的 `DecelerateInterpolator(factor)` 定义是：
 * ```
 * result = 1 - (1 - input)^(2 * factor)
 * ```
 * 这里原样实现，保证两边动画曲线一致 ——
 * 用别的缓动（比如 cubic-bezier 近似）在 300ms 这种短时长上
 * 肉眼就能看出"前段太快"或者"尾段不收"。
 */
internal fun decelerate(factor: Float = EditTransition.DECELERATE_FACTOR): (Float) -> Float =
    { input ->
        val x = input.coerceIn(0f, 1f)
        1f - Math.pow((1f - x).toDouble(), (2f * factor).toDouble()).toFloat()
    }
