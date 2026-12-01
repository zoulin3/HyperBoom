package com.hyperboom.capture

import android.icu.text.BreakIterator
import java.util.Locale

/**
 * 分词。
 *
 * 用 Android 自带的 ICU BreakIterator（ICU 的词典切分，中英混排都能切），
 * 不引 jieba native 库：那套要带 3 MB 词典 + cpp 编译，对一个"长按炸词"的
 * 工具来说太重，而且 ICU 的切分质量在短句上足够用。
 *
 * 输出保留原始顺序，并记录**字符区间**，这样：
 * - 浮层能按原文下标拼回选区（见 TextPanel.sliceSelection）；
 * - 拆字时能精确对齐到码点，不会切坏 emoji / 组合字符。
 */
object TextTokenizer {

    data class Token(
        val text: String,
        val start: Int,
        val end: Int,
        val index: Int,
        /**
         * 该词在**原文**里属于第几行（从 0 开始）。
         *
         * ## 为什么需要它
         * 浮层排版必须还原原文的换行结构：用户给的参考图里，
         * 原文的每一行自成一排、行间留空隙；而之前的实现是纯按宽度折行，
         * 把原文的行结构打平了 —— 于是同样的文字排出来"散得很乱"。
         *
         * 换行符在 [split] 里不会单独成块（那会排出一片空胶囊），
         * 所以行号必须在切分时顺带记下来，事后无法从文本反推。
         */
        val line: Int = 0,
    )

    fun split(text: String): List<Token> {
        if (text.isBlank()) return emptyList()
        val iterator = BreakIterator.getWordInstance(Locale.getDefault())
        iterator.setText(text)
        val out = mutableListOf<Token>()
        var start = iterator.first()
        var index = 0
        // 当前行号：遇到换行就 +1，供浮层按原文分行排版。
        var line = 0
        while (true) {
            val end = iterator.next()
            if (end == BreakIterator.DONE) break
            val piece = text.substring(start, end)
            if (piece.isNotBlank()) {
                /*
                 * 缩进用的前导空白不要粘进词块。
                 * ICU 会把「（换行 + 4 个空格）连续文本」切在一起，
                 * 直接成块会排出前面带一段空白的胶囊，看起来像错位。
                 * 这里把 start 后移到第一个非空白字符。
                 */
                var s2 = start
                while (s2 < end && piece[s2 - start].isWhitespace()) s2++
                val trimmed = text.substring(s2, end).trimEnd()
                if (trimmed.isNotEmpty()) {
                    out += Token(trimmed, s2, s2 + trimmed.length, index++, line)
                }
            } else {
                /*
                 * 纯空白不单独成块（避免一排空胶囊），但**换行必须计入行号**。
                 * 旧实现直接丢弃，导致原文的行结构完全丢失。
                 */
                line += piece.count { it == '\n' }
            }
            start = end
        }
        if (out.isEmpty()) {
            /*
             * ICU 全判成空白时的兜底：按**码点**切，不按 char 切。
             * 旧实现用 `text.forEachIndexed`，会把 emoji 的代理对拆成两半，
             * 渲染出两个乱码方块。
             */
            var offset = 0
            var line = 0
            while (offset < text.length) {
                val cp = text.codePointAt(offset)
                val len = Character.charCount(cp)
                val piece = text.substring(offset, offset + len)
                if (piece.isNotBlank()) {
                    out += Token(piece, offset, offset + len, out.size, line)
                } else {
                    line += piece.count { it == '\n' }
                }
                offset += len
            }
        }
        return out
    }

    /** 找出 anchor 落在哪个词块上。 */
    fun tokenAtOffset(tokens: List<Token>, offset: Int): Token? =
        tokens.firstOrNull { offset >= it.start && offset < it.end }
            ?: tokens.minByOrNull { tok ->
                when {
                    offset < tok.start -> tok.start - offset
                    offset >= tok.end -> offset - tok.end
                    else -> 0
                }
            }
}
