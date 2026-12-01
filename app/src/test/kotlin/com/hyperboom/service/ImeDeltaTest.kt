package com.hyperboom.service

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 输入法增量的计算。
 *
 * 用户报「键盘的 delete 用不了」：早期实现只识别"文本变长"，
 * 而退格只让文本变短，于是完全没反应。这组用例把增删两个方向都钉死。
 */
class ImeDeltaTest {

    @Test
    fun typingOneCharReportsOneInsertion() {
        val d = computeImeDelta("ab", "abc")
        assertEquals(0, d.removed)
        assertEquals("c", d.added)
    }

    @Test
    fun backspaceReportsOneRemoval() {
        val d = computeImeDelta("abc", "ab")
        assertEquals("退格必须被识别为删除", 1, d.removed)
        assertEquals("", d.added)
    }

    @Test
    fun holdingBackspaceReportsEveryRemovedChar() {
        val d = computeImeDelta("abcdef", "abc")
        assertEquals(3, d.removed)
        assertEquals("", d.added)
    }

    @Test
    fun backspaceOnEmptyTextReportsNothing() {
        val d = computeImeDelta("", "")
        assertEquals(0, d.removed)
        assertEquals("", d.added)
    }

    /** 一次退格删掉一个 emoji，必须算作**一个**码点而不是两个 char。 */
    @Test
    fun backspaceOverAnEmojiCountsOneCodePoint() {
        val emoji = "\uD83D\uDE00" // 😀 占两个 char
        val d = computeImeDelta("a$emoji", "a")
        assertEquals("按一次退格只该删一个码点", 1, d.removed)
        assertEquals("", d.added)
    }

    @Test
    fun addingAnEmojiReportsOneCompleteGrapheme() {
        val emoji = "\uD83D\uDE00"
        val d = computeImeDelta("a", "a$emoji")
        assertEquals(0, d.removed)
        assertEquals("不能把代理对截断", emoji, d.added)
    }

    /** 输入法把「一组拼音的候选词」一次性替换上来：先删后插。 */
    @Test
    fun replacingTextReportsBothRemovalAndInsertion() {
        val d = computeImeDelta("ni", "你")
        assertEquals(2, d.removed)
        assertEquals("你", d.added)
    }

    /** 在中间插入（理论上不出现，但算法不能因此算错）。 */
    @Test
    fun insertingInTheMiddleIsolatedAsInsertion() {
        val d = computeImeDelta("ac", "abc")
        assertEquals(0, d.removed)
        assertEquals("b", d.added)
    }

    @Test
    fun identicalTextIsNoOp() {
        val d = computeImeDelta("abc", "abc")
        assertEquals(0, d.removed)
        assertEquals("", d.added)
    }

    /* ------------------------------------------------------------------
     * 挂载点同步：为什么"只能删自己刚打的、删不掉原有的"
     *
     * 用户的原始描述。根因是 EditText 从未与编辑页同步 ——
     * 它一直是空文本，打进去的字才是它的全部内容。
     * 一旦它空了，退格的差值为 0，编辑页原有的字永远删不到。
     *
     * 下面这组用例模拟"同步后"的行为：EditText 里是整段原文，
     * 退格时 diff 才能算出该删几个。
     * ------------------------------------------------------------------ */

    /** 同步后的挂载点装着整段文本；退格一次，diff 必须报 1 个删除。 */
    @Test
    fun backspaceOnSyncedAnchorReportsOneRemoval() {
        val original = "本来就在那儿的字"
        val afterBackspace = original.dropLast(1)
        val d = computeImeDelta(original, afterBackspace)
        assertEquals("必须能删掉原有的字", 1, d.removed)
        assertEquals("", d.added)
    }

    /** 空挂载点正是旧实现的病态状态：差值恒为 0，什么都删不掉。 */
    @Test
    fun emptyAnchorCannotDeleteAnything() {
        val d = computeImeDelta("", "")
        assertEquals("空挂载点下退格无效 —— 这就是旧实现的 bug", 0, d.removed)
    }

    /** 同步后连续退格三次，一次回调里可能是删三个码点。 */
    @Test
    fun repeatedBackspaceOnSyncedAnchorCountsAll() {
        val original = "abcdef"
        val d = computeImeDelta(original, original.dropLast(3))
        assertEquals(3, d.removed)
    }

    /** 光标在中间时退格：EditText 少的是光标前那个字，diff 仍报 1。 */
    @Test
    fun backspaceInTheMiddleReportsOneRemoval() {
        val before = "abcd"
        val after = "acd"        // 删掉了 b
        val d = computeImeDelta(before, after)
        assertEquals(1, d.removed)
        assertEquals("", d.added)
    }
}
