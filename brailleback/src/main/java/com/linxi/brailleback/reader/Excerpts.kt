/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 摘录取文：按原文段落给每个书签位置切出「本段 + 前后各若干段」。
 * 纯 JVM，零 Android 依赖，便于单测直接喂字符串。
 */

package com.linxi.brailleback.reader

/**
 * 一处摘录。
 *
 * @param charPosition 命中的原文字符下标（同段多个书签时取其中最小的一个）
 * @param paragraphs 命中段及前后相邻段落的原文，按原文顺序；不补空串
 */
data class Excerpt(
    val charPosition: Int,
    val paragraphs: List<String>,
)

/**
 * 按空行分段，取书签命中处的原文段落。
 *
 * 分段与边界规则（都是有意为之，改之前先看单测）：
 * 1. **以空行分段**：一行内容为空（全空白）即段界；连续多个空行只算一个段界。
 *    段落内部单行换行（一个 `\n`）保留在段内，因为原文里那可能是有意的分行。
 * 2. **换行兼容**：`\n`、`\r\n`、单独的 `\r` 都当换行；段内文本不含 `\r`。
 * 3. **取段范围**：命中段 + 前 [before] 段 + 后 [after] 段；到书首/书末就截断，
 *    **不补空串**，也不拿空段落凑数。
 * 4. **去重**：`charPositions` 先升序排序再去重；多个位置落在同一段只出一份，
 *    [Excerpt.charPosition] 取这段里最小的那个位置。输出顺序按命中的原文位置升序。
 * 5. **空输入**：原文为空或 `charPositions` 为空，一律返回空表。
 * 6. **位置归属**：落在段界空行上的位置归到**下一段**；落在首段之前归首段；
 *    书末空白里的位置归末段。越界位置（负数或超出原文长度）直接忽略。
 */
object Excerpts {

    /**
     * @param sourceText 原文（不是阅读流，也不是盲文点位）
     * @param charPositions 书签在原文里的字符下标
     * @param before 命中段之前带几段
     * @param after 命中段之后带几段
     */
    fun build(
        sourceText: String,
        charPositions: List<Int>,
        before: Int = 2,
        after: Int = 2,
    ): List<Excerpt> {
        if (sourceText.isEmpty() || charPositions.isEmpty()) return emptyList()
        val paragraphs = paragraphs(sourceText)
        if (paragraphs.isEmpty()) return emptyList()
        val lead = before.coerceAtLeast(0)
        val tail = after.coerceAtLeast(0)

        val sections = sectionIndexes(paragraphs, sourceText.length, charPositions)
        val firstPos = LinkedHashMap<Int, Int>()
        charPositions.indices.sortedBy { charPositions[it] }.forEach { i ->
            val section = sections[i]
            if (section < 0) return@forEach
            firstPos.putIfAbsent(section, charPositions[i])
        }

        return firstPos.map { (section, position) ->
            val from = (section - lead).coerceAtLeast(0)
            val to = (section + tail).coerceAtMost(paragraphs.size - 1)
            Excerpt(position, (from..to).map { paragraphs[it].text })
        }
    }

    /**
     * 与 [build] 同一套分段口径：每个位置落在第几段（0 基），越界或原文为空返回 -1。
     *
     * 导出时用它判断「两个书签是不是同一段」，好按段去重、按段排序；
     * 单独提出来是为了让调用方不必再实现一遍分段规则。
     */
    fun sectionIndexes(sourceText: String, charPositions: List<Int>): List<Int> =
        sectionIndexes(paragraphs(sourceText), sourceText.length, charPositions)

    private fun sectionIndexes(
        paragraphs: List<Paragraph>,
        textLength: Int,
        charPositions: List<Int>,
    ): List<Int> = List(charPositions.size) { i ->
        val position = charPositions[i]
        if (position !in 0 until textLength) -1 else sectionOf(paragraphs, position)
    }

    /** 一个段落：原文里的 [start, end) 区间，以及去掉首尾空白后的正文。 */
    private class Paragraph(val start: Int, val end: Int, val text: String)

    private fun paragraphs(text: String): List<Paragraph> {
        val out = ArrayList<Paragraph>()
        val n = text.length
        var start = -1
        var end = -1
        var pos = 0
        while (pos < n) {
            var lineEnd = pos
            while (lineEnd < n && text[lineEnd] != '\n' && text[lineEnd] != '\r') lineEnd++
            var firstNonBlank = pos
            while (firstNonBlank < lineEnd && text[firstNonBlank].isWhitespace()) firstNonBlank++
            if (firstNonBlank < lineEnd) {
                if (start < 0) start = firstNonBlank
                end = lineEnd
            } else if (start >= 0) {
                out.add(Paragraph(start, end, text.substring(start, end)))
                start = -1
                end = -1
            }
            if (lineEnd < n && text[lineEnd] == '\r') lineEnd++
            if (lineEnd < n && text[lineEnd] == '\n') lineEnd++
            pos = lineEnd
        }
        if (start >= 0) out.add(Paragraph(start, end, text.substring(start, end)))
        return out
    }

    private fun sectionOf(paragraphs: List<Paragraph>, position: Int): Int {
        if (paragraphs.isEmpty()) return -1
        if (position < 0) return -1
        var low = 0
        var high = paragraphs.size - 1
        var candidate = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (paragraphs[mid].start <= position) {
                candidate = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        if (candidate < 0) return 0
        if (position < paragraphs[candidate].end) return candidate
        return if (candidate + 1 < paragraphs.size) candidate + 1 else candidate
    }
}
