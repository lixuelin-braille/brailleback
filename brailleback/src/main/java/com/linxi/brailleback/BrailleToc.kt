/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 盲文目录页：把章节标题排成「标题 + 引导点 + 页码」的盲文行，落成独立 BRF 文件。
 *
 * 为什么单独一个文件而不插进正文：插入正文要重算全书页码（两遍排版），
 * 现在只导目录、引用正文原有页码，正文一个字节都不动。
 *
 * 引导点用 3-6 点连排（U+283C，与数字号同形）。页码用盲文数字号 + a~j 点位。
 * 纯 Kotlin，无 Android 依赖，可在 JVM 单测里跑。
 */

package com.linxi.brailleback

import com.linxi.brailleback.reader.ReaderChapters

object BrailleToc {

    /** 标题与页码之间至少留几个引导点：少于两个读者摸不出「这是一条目录」。 */
    const val MIN_LEADER = 2

    private const val BLANK = '\u2800'
    private const val LEADER = '\u283C'
    private const val NUMBER_SIGN = '\u283C'

    /** 盲文数字 0~9 的点位（与 NABCC 的 a~j 一致）。 */
    private val DIGIT_DOTS = intArrayOf(26, 1, 3, 9, 25, 17, 11, 27, 19, 10)

    /** 章一级的缩进：卷顶格，章比卷多缩两方。 */
    private const val CHAPTER_INDENT = 2

    /** 目录页没有页眉，每条目录项一行。 */
    data class Entry(val title: String, val page: Int, val level: Int)

    /**
     * 算出每个章节从第几页开始（页码与 BRF 导出同口径：页码开关打开时
     * 每页页眉占一行，正文容量少一行）。
     *
     * @param stream 阅读流（导出前已归一化的 Unicode 盲文或可读文本）
     * @param chapters 章节表，起点是原文下标
     * @param cellSources 逐格源区间；可读文本流时为 null，退回按标题在流里找
     */
    fun pageEntries(
        stream: String,
        chapters: List<ReaderChapters.Chapter>,
        cellSources: List<CellSource>?,
        geometry: PageGeometry,
        wrapMode: BrailleWrapMode,
        pageNumbers: Boolean,
        listCells: Set<Int>,
    ): List<Entry> {
        if (chapters.isEmpty()) return emptyList()
        val offsets = chapterOffsets(stream, chapters, cellSources)
        val contentLines = if (pageNumbers) (geometry.linesPerPage - 1).coerceAtLeast(1)
        else geometry.linesPerPage
        val pages = arrayOfNulls<Int>(chapters.size)
        var cell = 0
        var phys = 0
        var next = 0
        for (raw in stream.split('\n')) {
            val text = raw.replace("\r", "")
            val indent = indentFor(text, cell, listCells, geometry.columns)
            val body = if (indent.isEmpty()) text else text.trimStart(BLANK)
            val bodyStart = cell + (text.length - body.length)
            val wrapped = BrailleLineWrap.wrap(
                body, geometry.columns, wrapMode, BLANK, null, bodyStart, indent)
            var lineStart = cell
            for (line in wrapped) {
                val lineEnd = lineStart + line.length - indent.length
                while (next < offsets.size && offsets[next] <= lineEnd) {
                    pages[next] = phys / contentLines + 1
                    next++
                }
                lineStart = lineEnd
                phys++
            }
            cell += text.length
        }
        while (next < offsets.size) {
            pages[next] = (phys + contentLines - 1) / contentLines
            next++
        }
        return chapters.mapIndexed { index, chapter ->
            Entry(chapter.title, pages[index] ?: 1, chapter.level)
        }
    }

    /**
     * 排成盲文行（Unicode 盲文，空方 U+2800）：卷顶格、章缩两方。
     *
     * 一条目录项可以占多行：标题在方数内回行，续行与首行同缩进，**引导点和页码
     * 只放在最后一行**（与盲文书目录的排法一致）。这样 32 方、26/27 行的书页上
     * 长章名也放得下，不会被截成半截。
     *
     * @param translate 标题正向译成盲文；返回 null 时该条跳过（宁可少一条，不猜点位）
     */
    fun lines(entries: List<Entry>, columns: Int, translate: (String) -> String?): List<String> =
        entries.flatMap { entry -> entryLines(entry, columns, translate) }

    /** 单条目录项的行；放不下（版面过窄或标题译不出）时返回空。 */
    private fun entryLines(
        entry: Entry,
        columns: Int,
        translate: (String) -> String?,
    ): List<String> {
        val indent = if (entry.level == ReaderChapters.LEVEL_VOLUME) 0 else CHAPTER_INDENT
        val titleCells = translate(entry.title) ?: return emptyList()
        val pageCells = pageCells(entry.page)
        val width = columns - indent
        // 末行标题最多占「行宽 - 页码」，其中还要扣掉最少两个引导点。
        val titleRoom = width - pageCells.length
        val minRoom = titleRoom - MIN_LEADER
        // 连「标题一格 + 两个引导点 + 页码」都放不下：这条不排，免得排出一行认不出的东西。
        if (minRoom < 1) return emptyList()
        val prefix = BLANK.toString().repeat(indent)
        if (titleCells.length <= minRoom) {
            return listOf(
                prefix + titleCells + LEADER.toString().repeat(titleRoom - titleCells.length) +
                    pageCells)
        }
        val chunks = splitTitle(titleCells, width, minRoom)
        if (chunks.isEmpty()) return emptyList()
        val last = chunks.removeAt(chunks.lastIndex)
        val out = ArrayList<String>(chunks.size + 1)
        chunks.forEach { out.add(prefix + it) }
        // 末行：标题最后一段 + 引导点 + 页码，页码仍右端对齐。
        out.add(prefix + last + LEADER.toString().repeat(titleRoom - last.length) + pageCells)
        return out
    }

    /**
     * 把标题切成若干段：前面每段尽量排满 [width]，最后一段不超过 [lastRoom]。
     *
     * 断点优先落在空方（词间）上，找不到合适的空方才硬切——目录里断在词中间
     * 比正文更难受，但也好过截断丢字。
     */
    private fun splitTitle(title: String, width: Int, lastRoom: Int): MutableList<String> {
        val chunks = ArrayList<String>()
        var rest = title
        while (rest.length > lastRoom) {
            val take = breakAt(rest, width)
            chunks.add(rest.substring(0, take))
            rest = rest.substring(take).trimStart(BLANK)
            if (rest.isEmpty()) break
        }
        if (rest.isNotEmpty()) chunks.add(rest)
        return chunks
    }

    /** 一段最多取 [width] 格：优先取到最近的空方之后，找不到就硬切。 */
    private fun breakAt(text: String, width: Int): Int {
        if (text.length <= width) return text.length
        val lastBlank = text.lastIndexOf(BLANK, width - 1)
        return if (lastBlank >= 2) lastBlank + 1 else width
    }

    /**
     * 整份目录的 BRF 文本：ASCII 盲文、CRLF、每 [linesPerPage] 行插换页符（末页不插）。
     */
    fun toBrf(
        entries: List<Entry>,
        columns: Int,
        linesPerPage: Int,
        translate: (String) -> String?,
    ): String {
        val lines = lines(entries, columns, translate)
        val sb = StringBuilder()
        lines.forEachIndexed { index, line ->
            sb.append(toAscii(line))
            if ((index + 1) % linesPerPage == 0 && index != lines.lastIndex) {
                sb.append('\u000C')
            } else if (index != lines.lastIndex) {
                sb.append("\r\n")
            }
        }
        return sb.toString()
    }

    /** 页码：一个数字号 + 逐位数字点位。 */
    fun pageCells(page: Int): String {
        val sb = StringBuilder()
        sb.append(NUMBER_SIGN)
        for (digit in page.coerceAtLeast(1).toString()) {
            sb.append((0x2800 + DIGIT_DOTS[digit - '0']).toChar())
        }
        return sb.toString()
    }

    /** 行内缩进：与导出器同口径，列表项缩两方、窄版面不缩。 */
    private fun indentFor(text: String, firstCell: Int, listCells: Set<Int>, columns: Int): String {
        if (listCells.isEmpty() || columns <= ListIndent.CELLS + 1) return ""
        var i = 0
        while (i < text.length && text[i] == BLANK) i++
        if (i >= text.length || firstCell + i !in listCells) return ""
        return BLANK.toString().repeat(ListIndent.CELLS)
    }

    /**
     * 章节起点映射成阅读流里的格序号。
     *
     * 盲文流按逐格源下标走；可读文本流没有盲文码位（一篇文章本身就是汉字），
     * 退回在流里按标题找，从上一个命中之后继续找，避免目录页里的同名旧条目冒领。
     */
    private fun chapterOffsets(
        stream: String,
        chapters: List<ReaderChapters.Chapter>,
        cellSources: List<CellSource>?,
    ): List<Int> {
        if (isBrailleStream(stream) && cellSources != null) {
            return brailleOffsets(stream, chapters, cellSources)
        }
        return textOffsets(stream, chapters)
    }

    private fun brailleOffsets(
        stream: String,
        chapters: List<ReaderChapters.Chapter>,
        cellSources: List<CellSource>,
    ): List<Int> {
        val offsets = ArrayList<Int>(chapters.size)
        var cell = 0
        var chapter = 0
        for (index in stream.indices) {
            if (chapter >= chapters.size) break
            if (stream[index].code in 0x2800..0x28FF) {
                val start = if (cell < cellSources.size) cellSources[cell].span?.start ?: -1 else -1
                while (chapter < chapters.size && start >= chapters[chapter].startChar) {
                    offsets.add(index)
                    chapter++
                }
                cell++
            }
        }
        while (offsets.size < chapters.size) offsets.add(stream.length)
        return offsets
    }

    private fun textOffsets(stream: String, chapters: List<ReaderChapters.Chapter>): List<Int> {
        var from = 0
        return chapters.map { chapter ->
            var hit = stream.indexOf(chapter.title, from)
            if (hit < 0) hit = stream.indexOf(chapter.title)
            if (hit >= 0) from = hit + chapter.title.length
            if (hit < 0) stream.length else hit
        }
    }

    private fun isBrailleStream(stream: String): Boolean {
        val end = minOf(stream.length, 512)
        for (i in 0 until end) {
            if (stream[i].code in 0x2800..0x28FF) return true
        }
        return false
    }

    /** Unicode 盲文 → NABCC ASCII；空方与页内空白都写成空格。 */
    private fun toAscii(line: String): String {
        val sb = StringBuilder(line.length)
        for (c in line) {
            when {
                c == BLANK -> sb.append(' ')
                c.code in 0x2801..0x28FF ->
                    sb.append(BrailleFileDecoder.dotsToAscii(c.code - 0x2800) ?: '?')
                else -> Unit
            }
        }
        return sb.toString()
    }
}
