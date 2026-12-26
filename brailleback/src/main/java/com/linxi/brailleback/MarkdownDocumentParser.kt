/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * Markdown → 结构化块：ATX/Setext 标题、段落、嵌套列表、引用、围栏/缩进代码块、
 * GFM 管道表格、分隔线（作为分节）。纯 Kotlin，可在 JVM 单测里跑。
 */

package com.linxi.brailleback

object MarkdownDocumentParser {

    private val ATX_HEADING = Regex("^ {0,3}(#{1,6})[ \\t]+(.+?)[ \\t]*#*[ \\t]*$")
    private val SETEXT_UNDERLINE = Regex("^ {0,3}(=+|-+)[ \\t]*$")
    private val FENCE = Regex("^ {0,3}(`{3,}|~{3,})[ \\t]*(.*)$")
    private val THEMATIC_BREAK = Regex("^ {0,3}((\\*\\s*){3,}|(-\\s*){3,}|(_\\s*){3,})$")
    private val LIST_ITEM = Regex("^(\\s*)([-*+]|\\d{1,3}[.)])\\s+(.*)$")
    private val QUOTE_LINE = Regex("^ {0,3}>[ \\t]?(.*)$")
    private val TABLE_DELIMITER = Regex("^\\s*\\|?\\s*:?-{3,}:?\\s*(\\|\\s*:?-{3,}:?\\s*)+\\|?\\s*$")
    private val PIPE_SPLIT = Regex("(?<!\\\\)\\|")

    // 行内语法剥离：链接留文字、图片留 alt、代码/强调/删除线留内容。块级结构不动。
    private val IMAGE_LINK = Regex("!\\[([^\\]]*)\\]\\([^)]*\\)")
    private val LINK = Regex("\\[([^\\]]*)\\]\\([^)]*\\)")
    private val CODE_SPAN = Regex("`([^`]+)`")
    private val BOLD = Regex("\\*\\*([^*]+)\\*\\*|__([^_]+)__")
    private val DELETE = Regex("~~([^~]+)~~")
    private val ITALIC = Regex("\\*([^*\\s][^*]*)\\*|_([^_\\s][^_]*)_")

    /** 剥离行内 Markdown 标记，保留可见文字；代码块内容不经过这里。 */
    internal fun stripInline(source: String): String {
        var t = source
        t = IMAGE_LINK.replace(t) { it.groupValues[1] }
        t = LINK.replace(t) { it.groupValues[1] }
        t = CODE_SPAN.replace(t) { it.groupValues[1] }
        t = BOLD.replace(t) { it.groupValues[1].ifEmpty { it.groupValues[2] } }
        t = DELETE.replace(t) { it.groupValues[1] }
        t = ITALIC.replace(t) { it.groupValues[1].ifEmpty { it.groupValues[2] } }
        return t.trim()
    }

    fun parse(source: String): StructuredDocument {
        val lines = source.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val blocks = ArrayList<DocumentBlock>()
        val listIndents = ArrayList<Int>()
        var i = 0
        while (i < lines.size) {
            if (lines[i].isBlank()) {
                i++
                continue
            }
            i = parseBlockAt(lines, i, blocks, listIndents)
        }
        return StructuredDocument(DocumentFormat.MARKDOWN, blocks)
    }

    private fun parseBlockAt(
        lines: List<String>,
        start: Int,
        blocks: MutableList<DocumentBlock>,
        listIndents: MutableList<Int>,
    ): Int {
        val line = lines[start]
        val fence = FENCE.find(line)
        val atx = ATX_HEADING.find(line)
        val quote = QUOTE_LINE.find(line)
        val item = LIST_ITEM.find(line)
        return when {
            fence != null && isFenceLine(line) -> {
                val (block, next) = readFence(lines, start, fence)
                blocks += block
                listIndents.clear()
                next
            }
            atx != null -> {
                blocks += HeadingBlock(atx.groupValues[1].length, stripInline(atx.groupValues[2]))
                listIndents.clear()
                start + 1
            }
            start + 1 < lines.size && !line.startsWith("    ") &&
                !isSpecialStart(line) && SETEXT_UNDERLINE.matches(lines[start + 1]) -> {
                val level = if (lines[start + 1].trim().startsWith("=")) 1 else 2
                blocks += HeadingBlock(level, stripInline(line))
                listIndents.clear()
                start + 2
            }
            THEMATIC_BREAK.matches(line) -> {
                blocks += BreakBlock(BreakKind.SECTION)
                listIndents.clear()
                start + 1
            }
            looksLikeTableStart(lines, start) -> {
                val (table, next) = readTable(lines, start)
                blocks += table
                listIndents.clear()
                next
            }
            quote != null -> {
                val (block, next) = readQuote(lines, start)
                blocks += block
                listIndents.clear()
                next
            }
            item != null -> {
                val (block, next) = readListItem(lines, start, item, listIndents)
                blocks += block
                next
            }
            line.startsWith("    ") -> {
                val (code, next) = readIndentedCode(lines, start)
                blocks += code
                listIndents.clear()
                next
            }
            else -> {
                listIndents.clear()
                val (paragraph, next) = readParagraph(lines, start)
                blocks += paragraph
                next
            }
        }
    }

    private fun isFenceLine(line: String): Boolean = FENCE.matches(line)

    private fun isSpecialStart(line: String): Boolean =
        FENCE.matches(line) || ATX_HEADING.matches(line) || THEMATIC_BREAK.matches(line) ||
            QUOTE_LINE.matches(line) || LIST_ITEM.matches(line)

    private fun readFence(
        lines: List<String>,
        start: Int,
        fence: MatchResult,
    ): Pair<CodeBlock, Int> {
        val marker = fence.groupValues[1]
        val language = fence.groupValues[2].trim().ifEmpty { null }
        val body = ArrayList<String>()
        var i = start + 1
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trimStart()
            if (trimmed.startsWith(marker.take(1).repeat(marker.length)) &&
                trimmed.trimEnd().trimEnd(marker[0]).isEmpty()
            ) {
                i++
                break
            }
            body += line
            i++
        }
        return CodeBlock(body.joinToString("\n"), language) to i
    }

    private fun looksLikeTableStart(lines: List<String>, index: Int): Boolean =
        index + 1 < lines.size && '|' in lines[index] &&
            TABLE_DELIMITER.matches(lines[index + 1]) &&
            splitRow(lines[index]).size >= 2

    private fun readTable(lines: List<String>, start: Int): Pair<TableBlock, Int> {
        val header = splitRow(lines[start])
        val rows = ArrayList<List<TableCell>>()
        rows += header.mapIndexed { col, text ->
            TableCell(text, header = true, colSpan = 1, rowSpan = 1)
        }
        var complex = false
        var i = start + 2
        while (i < lines.size) {
            val line = lines[i]
            if (line.isBlank() || '|' !in line) break
            val cells = splitRow(line)
            if (cells.size != header.size) complex = true
            rows += cells.map { TableCell(it, header = false) }
            i++
        }
        val maxCols = rows.maxOfOrNull { it.size } ?: 0
        if (maxCols > MAX_SIMPLE_COLUMNS) complex = true
        return TableBlock(rows = rows, headerRows = 1, complex = complex) to i
    }

    private fun splitRow(line: String): List<String> {
        var raw = line.trim()
        if (raw.startsWith("|")) raw = raw.substring(1)
        if (raw.endsWith("|") && !raw.endsWith("\\|")) raw = raw.dropLast(1)
        return PIPE_SPLIT.split(raw).map { stripInline(it.trim().replace("\\|", "|")) }
    }

    private fun readQuote(lines: List<String>, start: Int): Pair<QuoteBlock, Int> {
        val body = ArrayList<String>()
        var i = start
        while (i < lines.size) {
            val match = QUOTE_LINE.find(lines[i]) ?: break
            body += stripInline(match.groupValues[1])
            i++
        }
        return QuoteBlock(body.joinToString("\n").trim()) to i
    }

    private fun readListItem(
        lines: List<String>,
        start: Int,
        match: MatchResult,
        listIndents: MutableList<Int>,
    ): Pair<ListItemBlock, Int> {
        val indent = indentWidth(match.groupValues[1])
        while (listIndents.isNotEmpty() && indent < listIndents.last()) {
            listIndents.removeAt(listIndents.lastIndex)
        }
        if (listIndents.isEmpty() || indent > listIndents.last()) {
            listIndents += indent
        }
        val depth = listIndents.size.coerceIn(1, MAX_DEPTH)
        val marker = match.groupValues[2]
        val ordered = marker.first().isDigit()
        val body = StringBuilder(stripInline(match.groupValues[3]))
        var i = start + 1
        var more = true
        while (i < lines.size && more) {
            val next = lines[i]
            if (next.isBlank() || isSpecialStart(next) || indentWidth(next) <= indent) {
                more = false
            } else {
                body.append(' ').append(stripInline(next.trim()))
                i++
            }
        }
        return ListItemBlock(body.toString(), depth, ordered, marker) to i
    }

    private fun readIndentedCode(lines: List<String>, start: Int): Pair<CodeBlock, Int> {
        val body = ArrayList<String>()
        var i = start
        var more = true
        while (i < lines.size && more) {
            val line = lines[i]
            if (line.isBlank()) {
                body += ""
                i++
            } else if (line.startsWith("    ")) {
                body += line.substring(4)
                i++
            } else {
                more = false
            }
        }
        return CodeBlock(body.joinToString("\n").trimEnd()) to i
    }

    private fun readParagraph(lines: List<String>, start: Int): Pair<ParagraphBlock, Int> {
        val body = ArrayList<String>()
        var i = start
        var more = true
        while (i < lines.size && more) {
            val line = lines[i]
            val stop = line.isBlank() ||
                (i > start && (isSpecialStart(line) || line.startsWith("    "))) ||
                (i > start && i + 1 < lines.size && SETEXT_UNDERLINE.matches(lines[i + 1]))
            if (stop) {
                more = false
            } else {
                body += line.trimEnd()
                i++
            }
        }
        return ParagraphBlock(stripInline(body.joinToString("\n").trim())) to i
    }

    private fun indentWidth(prefix: String): Int =
        prefix.sumOf { if (it == '\t') 4 else 1 }

    private const val MAX_DEPTH = 6
    private const val MAX_SIMPLE_COLUMNS = 6
}
