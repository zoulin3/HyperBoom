package com.hyperboom.ui.overlay

/*
 * 大爆炸词块面板 —— 分词与拆合逻辑。
 *
 * 从 BoomSplitPanel.kt 拆出（2026-11-29，纯机械移动，无行为改动）。
 *
 * 这一块是**纯函数**，不碰 Compose、不碰 Android API（ICU 例外），
 * 因此被单元测试完整覆盖：
 * - BoomSplitPanelTilesTest
 * - SmartCaptureGranularityTest
 * - OcrTextSelectorTest 等相关用例
 *
 * 进词规则、标点判定、分词/还原的分组语义都在这里；
 * 改这些规则前先看对应测试，它们才是行为的真源。
 */
internal data class BoomTile(
    val text: String,
    val start: Int,
    val end: Int,
    /** 标点用更窄的最小宽度（原版 punc_min_width）。 */
    val isPunctuation: Boolean,
    val breakBefore: Boolean = false,
    /**
     * 本块是「分词」斩出来的单字时，记录它来自哪个原始词块。
     *
     * ## 为什么必须有这个字段
     *
     * 用户点「分词」把词拆成单字后，再点一次应当**还原成原词**。
     * 但拆分后的单字在数据上就是普通单字块，
     * 系统无从判断哪些字原本属于同一个词、该合并回哪一步。
     *
     * 用 [splitGroupId] 把同一次斩出来的字串成一组：
     * 再次点击时按 groupId 分组还原，词界就完全恢复。
     * 为 null 表示这块从未被拆过（原生词块）。
     */
    val splitGroupId: Int? = null,
)

/**
 * 把整段文字切成**语义词块**。
 *
 * ## 为什么不是逐字
 * 原版大爆炸走的是 jieba / ICU 的**词典分词**，产出的是「设置」「启动」「大爆炸」
 * 这样的词，中间夹着「和」这样的单字。一刀切成单字会让一行里出现几十个小方块，
 * 既不像原版，也没法"选一个词"。
 *
 * 规则：
 * 1. 用 ICU 词边界切分（[android.icu.text.BreakIterator]），中英混排都适用；
 * 2. 纯空白不入块，但其中的 `\n` 折算成下一个词块的 [BoomTile.breakBefore]；
 * 3. 标点天然是独立的边界，因此「，」「。」会各自成块并打上 [BoomTile.isPunctuation]；
 * 4. 切分结果为空时（ICU 把整段判成空白）退化为按码点切，绝不让面板空着。
 */
internal fun splitIntoBoomTiles(text: String): List<BoomTile> {
    if (text.isBlank()) return emptyList()
    val iterator = newWordIterator(text) ?: return splitByCodePoint(text)
    val out = ArrayList<BoomTile>(text.length / 2 + 4)
    var pendingBreak = false
    var start = iterator.first()
    while (true) {
        val end = iterator.next()
        if (end < 0) break // BreakIterator.DONE == -1
        val piece = text.substring(start, end)
        if (piece.isBlank()) {
            // 纯空白不成块，但换行要计入下一块的 breakBefore。
            if (piece.indexOf('\n') >= 0) pendingBreak = true
        } else {
            // 去掉缩进用的前导空白，避免词块左侧拖一条空隙。
            var s = start
            while (s < end && characterIsBlank(text, s)) s++
            val trimmed = text.substring(s, end).trimEnd()
            if (trimmed.isNotEmpty()) {
                out += BoomTile(
                    text = trimmed,
                    start = s,
                    end = s + trimmed.length,
                    isPunctuation = isPunctuationToken(trimmed),
                    breakBefore = pendingBreak && out.isNotEmpty(),
                )
                pendingBreak = false
            }
        }
        start = end
    }
    return if (out.isEmpty()) splitByCodePoint(text) else out
}

/**
 * 取一个按词切分的 [java.text.BreakIterator]。
 *
 * ## 为什么要 so 一层
 * 首选 Android 的 `android.icu.text.BreakIterator`：它是 ICU 的词典实现，
 * 中日韩的切分质量最好（「启动」「大爆炸」能整词切出来）。
 *
 * 但它依赖 Android 运行时 —— 在 JVM 单元测试里是空壳，
 * 静态方法会返回 null 或直接抛异常。所以这里降级到
 * `java.text.BreakIterator`：当前 JVM 上的实现同样走 ICU4J，
 * 对中文的切分结果与真机基本一致，足以让排版/选区的逻辑测试跑起来。
 */
private fun newWordIterator(text: String): WordBoundary? {
    runCatching {
        val it = android.icu.text.BreakIterator.getWordInstance(java.util.Locale.getDefault())
        it.setText(text)
        return IcuWordBoundary(it)
    }
    runCatching {
        val it = java.text.BreakIterator.getWordInstance(java.util.Locale.getDefault())
        it.setText(text)
        return JvmWordBoundary(it)
    }
    return null
}

/** 词边界的两个动作：取第一个边界、往后走一个边界。 */
private interface WordBoundary {
    fun first(): Int
    fun next(): Int
}

private class IcuWordBoundary(private val it: android.icu.text.BreakIterator) : WordBoundary {
    override fun first(): Int = it.first()
    override fun next(): Int = it.next().let { v -> if (v < 0) -1 else v }
}

private class JvmWordBoundary(private val it: java.text.BreakIterator) : WordBoundary {
    override fun first(): Int = it.first()
    override fun next(): Int = it.next()
}

/**
 * 兜底切分：按 **Unicode 码点**切成单字。
 *
 * 只在分词器不可用（例如纯空白文本、或 ICU 返回空结果）时使用。
 * 必须按码点而不是 char —— emoji 的代理对会被劈成两个乱码块。
 */
private fun splitByCodePoint(text: String): List<BoomTile> {
    val out = ArrayList<BoomTile>(text.length)
    var offset = 0
    var pendingBreak = false
    while (offset < text.length) {
        val cp = text.codePointAt(offset)
        val len = Character.charCount(cp)
        when {
            cp == '\n'.code || cp == '\r'.code -> pendingBreak = true
            Character.isWhitespace(cp) || Character.isSpaceChar(cp) -> Unit
            else -> {
                out += BoomTile(
                    text = text.substring(offset, offset + len),
                    start = offset,
                    end = offset + len,
                    isPunctuation = !Character.isLetterOrDigit(cp),
                    breakBefore = pendingBreak && out.isNotEmpty(),
                )
                pendingBreak = false
            }
        }
        offset += len
    }
    return out
}

/** 判断某个 UTF-16 下标处的码点是不是空白（代理对安全）。 */
private fun characterIsBlank(text: String, index: Int): Boolean {
    val cp = text.codePointAt(index)
    return Character.isWhitespace(cp) || Character.isSpaceChar(cp)
}

/**
 * 判断一个词块是不是"纯标点"。
 *
 * 只要包含任何字母或数字，就算普通词块（例如「V2」「ML」），
 * 这样它们拿到正常宽度，不会因为标点规则被压窄。
 */
internal fun isPunctuationToken(text: String): Boolean {
    if (text.isEmpty()) return false
    var offset = 0
    while (offset < text.length) {
        val cp = text.codePointAt(offset)
        if (Character.isLetterOrDigit(cp)) return false
        offset += Character.charCount(cp)
    }
    return true
}

/**
 * 选中集合里是否存在一个**完整**的已拆分组。
 *
 * 完整的定义：该组的所有字块都在选中里，且在词块表中连续。
 * 只有这种"整组被选中"的情况才把点击解释成「还原」。
 *
 * 这个判定是修正"有些词展不开"的关键：
 * 只看单个字块是否带 splitGroupId 会把"混选"误判成还原请求。
 */
internal fun hasCompleteSplitGroup(
    tiles: List<BoomTile>,
    selected: Set<Int>,
): Boolean {
    if (selected.isEmpty()) return false
    val groups = LinkedHashMap<Int, MutableList<Int>>()
    tiles.forEachIndexed { index, tile ->
        val gid = tile.splitGroupId ?: return@forEachIndexed
        groups.getOrPut(gid) { ArrayList() }.add(index)
    }
    return groups.values.any { idxs ->
        idxs.size > 1 &&
            idxs.all { it in selected } &&
            idxs.last() - idxs.first() == idxs.size - 1
    }
}

/**
 * 「分词」/「还原」：把选中的词块拆成单字，或把斩出来的单字合并回原词。
 *
 * ## 为什么要可逆
 *
 * 原实现只有「拆」没有「合」：点一次分词，词就永久变成单字，
 * 再点一次什么都不会发生 —— 用户反馈“斩词后再次点击不能恢复原词”。
 *
 * 现在拆的时候给每个新单字打上同一个 [BoomTile.splitGroupId]，
 * 再次触发时先检查选中集合里是否存在**完整**的已拆分组：
 * - 存在 → 走 [mergeSplitGroups]，把这组字合回一个词块；
 * - 不存在 → 走拆分，并分配新的 groupId。
 *
 * 这样「分词」按钮就是一个 toggle：按一下拆，再按一下还原。
 */
internal fun splitSelectedTilesToChars(
    tiles: List<BoomTile>,
    selected: Set<Int>,
): Pair<List<BoomTile>, Set<Int>> {
    if (tiles.isEmpty() || selected.isEmpty()) return tiles to selected
    /*
     * ## 只有「整组都在选中里」才算还原
     *
     * 旧判断是 `selected.any { splitGroupId != null }` —— 只要选中有**一个字**
     * 是拆开的，整次点击就走还原分支。
     *
     * 后果就是用户报的"有些词展不开"：
     * 之前拆过一次（还没还原），现在再选别的词去点分词，
     * 因为选区里混着一个旧的拆开字，按钮不拆分、反而去合并，
     * 于是新选的词**完全展不开**。
     *
     * 现在的语义更贴直觉：
     * - 选区里存在**完整**的已拆分组 → 这次是还原（合并）；
     * - 否则 → 正常拆分（同时把选中的其它词也拆开）。
     */
    if (hasCompleteSplitGroup(tiles, selected)) {
        return mergeSplitGroups(tiles, selected)
    }
    /*
     * ## groupId 必须**每个原始词各一个**
     *
     * 这里踩过一次坑：一开始给所有被拆的词共用同一个 groupId，
     * 结果「启动」和「大爆炸」被打成同一组，
     * 还原时被当成一个词合并成「启动大爆炸」—— 词界彻底毁了。
     *
     * 分组语义是“同一次斩出来的**同一个词**”，所以每处理一个词就自增。
     */
    var groupId = (tiles.mapNotNull { it.splitGroupId }.maxOrNull() ?: 0)
    val out = ArrayList<BoomTile>(tiles.size + selected.size)
    val nextSelected = LinkedHashSet<Int>()
    tiles.forEachIndexed { index, tile ->
        val isSelected = index in selected
        if (isSelected && codePointCount(tile.text) > 1) {
            groupId += 1
            // 按码点拆，emoji / 组合字符不会被劈成乱码。
            var offset = 0
            while (offset < tile.text.length) {
                val cp = tile.text.codePointAt(offset)
                val len = Character.charCount(cp)
                out += BoomTile(
                    text = tile.text.substring(offset, offset + len),
                    start = tile.start + offset,
                    end = tile.start + offset + len,
                    isPunctuation = !Character.isLetterOrDigit(cp),
                    breakBefore = tile.breakBefore && offset == 0,
                    splitGroupId = groupId,
                )
                nextSelected += out.lastIndex
                offset += len
            }
        } else {
            out += tile
            if (isSelected) nextSelected += out.lastIndex
        }
    }
    return out to nextSelected
}

/**
 * 把选中集合里**成组完整**的已拆分字块合并回一个词块。
 *
 * 只合并“整组都在选中里”的组：
 * 若用户只选了「启」没选「动」，强行合并会莫名其妙地把「动」也吞进来并选中，
 * 所以这种不完整的组保持原样（仍可作为单字继续选）。
 *
 * 合并后的词块不带 splitGroupId —— 它已回到原生词块状态，可再次被拆分。
 */
internal fun mergeSplitGroups(
    tiles: List<BoomTile>,
    selected: Set<Int>,
): Pair<List<BoomTile>, Set<Int>> {
    val groups = LinkedHashMap<Int, MutableList<Int>>()
    tiles.forEachIndexed { index, tile ->
        val gid = tile.splitGroupId ?: return@forEachIndexed
        groups.getOrPut(gid) { ArrayList() }.add(index)
    }

    // 选出「完整且连续」且全部落在选中里的组，按首下标排序。
    val mergeable = groups.entries
        .filter { (_, idxs) ->
            idxs.size > 1 &&
                idxs.all { it in selected } &&
                idxs.last() - idxs.first() == idxs.size - 1
        }
        .sortedBy { it.value.first() }
        .map { it.key to it.value }

    if (mergeable.isEmpty()) return tiles to selected

    val mergedFirstIndex = mergeable.map { it.second.first() }.toSet()
    val consumed = mergeable.flatMap { it.second }.toSet()
    val out = ArrayList<BoomTile>(tiles.size)
    val nextSelected = LinkedHashSet<Int>()

    tiles.forEachIndexed { index, tile ->
        if (index in mergedFirstIndex) {
            val idxs = mergeable.first { it.second.first() == index }.second
            val group = idxs.map { tiles[it] }
            out += BoomTile(
                text = group.joinToString("") { it.text },
                start = group.first().start,
                end = group.last().end,
                isPunctuation = group.all { it.isPunctuation },
                breakBefore = group.first().breakBefore,
                // 已还原为原生词块，可以被再次拆分。
                splitGroupId = null,
            )
            nextSelected += out.lastIndex
        } else if (index in consumed) {
            // 被合并掉的后续单字直接丢弃。
        } else {
            out += tile
            if (index in selected) nextSelected += out.lastIndex
        }
    }
    return out to nextSelected
}

private fun codePointCount(text: String): Int {
    var count = 0
    var offset = 0
    while (offset < text.length) {
        offset += Character.charCount(text.codePointAt(offset))
        count++
    }
    return count
}
