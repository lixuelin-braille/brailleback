/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 列表缩进：把「有序 / 无序列表项」在导出版面里统一缩两方，并做成悬垂缩进
 * （首行缩两方、回行也对齐到两方），与段首缩进同档。
 *
 * 为什么不在翻译后的盲文流上认列表：有序项翻译后只剩「数字号 + 数字」，
 * 无序项的圆点在各表里点位不统一，认不准。原文（sourceText）+ 逐格源区间
 * （cellSources）是唯一可靠线索，所以这里先按原文认出列表行，再把行首字符的
 * 下标映射回盲文格序号，交给导出与体检使用。
 *
 * 纯 Kotlin，无 Android 依赖，可在 JVM 单测里跑。
 */

package com.linxi.brailleback

object ListIndent {

    /** 列表项统一缩进的方数：与段首缩进同档（两方）。 */
    const val CELLS = 2

    /** 无序项符号：只有这些符号出现在行首且后面还有内容才算列表。 */
    private val BULLETS = listOf("-", "–", "—", "•", "·", "●", "○", "■", "□", "▪", "▫", "*", "+")

    /** 有序项：`1.` `2、` `3)`，或字母编号 `a.` `b)`。 */
    private val ORDERED = Regex("^\\s*(?:\\d{1,3}|[a-zA-Z])\\s*[.、)）]\\s*\\S")

    /** 圈码序号：①～⑳。 */
    private val CIRCLED = Regex("^\\s*[①-⑳]\\s*(\\S)?")

    /** 括号序号：`（一）` `(1)` `（十二）`。 */
    private val PAREN = Regex("^\\s*[（(][一二三四五六七八九十百\\d]{1,3}[)）]\\s*(\\S)?")

    /**
     * 这一行原文是不是列表项（行首是列表符号 / 序号，且后面还有内容）。
     *
     * 只认行首：「正文里 1. 这样的引用」不算列表；符号后面什么都没写的空项也不算。
     */
    fun isListItem(line: String): Boolean {
        val trimmed = line.trimStart()
        if (trimmed.isEmpty()) return false
        if (isBulletItem(trimmed)) return true
        return ORDERED.containsMatchIn(line) || CIRCLED.containsMatchIn(line) ||
            PAREN.containsMatchIn(line)
    }

    private fun isBulletItem(trimmed: String): Boolean {
        for (bullet in BULLETS) {
            if (!trimmed.startsWith(bullet)) continue
            val rest = trimmed.substring(bullet.length).trimStart()
            // 纯符号行（如分隔线「——」）不是列表项。
            if (rest.isEmpty()) return false
            return !rest.startsWith(bullet)
        }
        return false
    }

    /**
     * 把列表行的行首映射成阅读流里的格序号。
     *
     * @param sourceText 原文；盲文文件（无原文）时为 null
     * @param cellSources 逐格源区间；与阅读流同长
     * @param cellCount 阅读流格数（不含段落换行）
     * @return 每个列表项行首所在的格序号；拿不到原文或映射时为空集
     */
    fun startCells(
        sourceText: String?,
        cellSources: List<CellSource>?,
        cellCount: Int,
        explicitOffsets: Set<Int>? = null,
    ): Set<Int> {
        if (sourceText.isNullOrEmpty() || cellSources == null || cellCount <= 0) return emptySet()
        // 结构化文档直接给出列表行首；非空集合或显式空集都以它为准，
        // 不再用行首符号猜测（避免把正文里的「1.」误当列表）。
        val offsets = explicitOffsets ?: listStartOffsets(sourceText)
        if (offsets.isEmpty()) return emptySet()
        val limit = minOf(cellCount, cellSources.size)
        val result = HashSet<Int>()
        val covered = HashSet<Int>()
        for (cell in 0 until limit) {
            val span = cellSources[cell].span ?: continue
            if (span.start in offsets && covered.add(span.start)) result += cell
        }
        return result
    }

    /** 原文里每个列表项行首字符的绝对下标。 */
    fun listStartOffsets(sourceText: String): Set<Int> {
        val offsets = HashSet<Int>()
        var offset = 0
        for (line in sourceText.split('\n')) {
            val first = line.indexOfFirst { !it.isWhitespace() }
            if (first >= 0 && isListItem(line)) offsets += offset + first
            offset += line.length + 1
        }
        return offsets
    }
}
