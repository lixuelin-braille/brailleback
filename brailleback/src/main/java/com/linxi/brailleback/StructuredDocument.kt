/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 普通结构化文档的统一中间模型：DOCX/DOCM、ODT、EPUB、HTML、Markdown 先解析成
 * 标题 / 段落 / 列表 / 引用 / 代码 / 表格 / 分页分节等块，再渲染成阅读器可用的
 * 明眼文字，并把真实标题、列表起点等版面信息留给目录与盲文排版使用。
 *
 * 纯 Kotlin，无 Android 依赖，可在 JVM 单测里跑。
 */

package com.linxi.brailleback

/** 文档容器格式；只影响渲染时段落是否按空行分隔等细节。 */
enum class DocumentFormat {
    DOCX,
    ODT,
    EPUB,
    HTML,
    MARKDOWN,
    UNKNOWN,
}

/** 结构块：没有单独建模的格式仍可只产出 ParagraphBlock。 */
sealed interface DocumentBlock

data class HeadingBlock(val level: Int, val text: String) : DocumentBlock

data class ParagraphBlock(val text: String) : DocumentBlock

/**
 * 列表项。[depth] 从 1 开始；[marker] 是原文档里的序号/圆点（没有时由渲染器补），
 * [ordered] 决定没有 marker 时补 "1. " 还是 "• "。
 */
data class ListItemBlock(
    val text: String,
    val depth: Int = 1,
    val ordered: Boolean = false,
    val marker: String? = null,
) : DocumentBlock

data class QuoteBlock(val text: String) : DocumentBlock

data class CodeBlock(val text: String, val language: String? = null) : DocumentBlock

data class TableCell(
    val text: String,
    val header: Boolean = false,
    val colSpan: Int = 1,
    val rowSpan: Int = 1,
)

/**
 * 表格：[complex] 为真（列数不齐、合并单元格、嵌套表格或列数过多）时，
 * 渲染器改用逐行逐列的线性化兜底，保证盲人用户能听清每个单元格属于哪一格。
 */
data class TableBlock(
    val rows: List<List<TableCell>>,
    val headerRows: Int = 0,
    val complex: Boolean = false,
) : DocumentBlock

enum class BreakKind { PAGE, SECTION }

data class BreakBlock(val kind: BreakKind) : DocumentBlock

/** 真实标题在渲染后正文里的位置，供目录直接使用。 */
data class HeadingRef(val level: Int, val text: String, val startChar: Int)

/** 渲染后的版面元数据：真实标题与结构化列表项行首在原文里的下标。 */
data class DocumentLayout(
    val headings: List<HeadingRef> = emptyList(),
    val listStartOffsets: Set<Int> = emptySet(),
) {
    private val headingByOffset: Map<Int, Int> by lazy {
        headings.associate { it.startChar to it.level }
    }

    fun headingLevelAt(offset: Int): Int? = headingByOffset[offset]

    companion object {
        val EMPTY = DocumentLayout()
    }
}

data class RenderedDocument(val text: String, val layout: DocumentLayout)

data class StructuredDocument(
    val format: DocumentFormat = DocumentFormat.UNKNOWN,
    val blocks: List<DocumentBlock> = emptyList(),
) {
    /** 渲染成明眼文字并记录标题/列表起点；同一份块模型重复渲染结果稳定。 */
    fun render(): RenderedDocument {
        val out = StringBuilder()
        val headings = ArrayList<HeadingRef>()
        val listStarts = HashSet<Int>()
        var pendingBreak = false
        for (block in blocks) {
            if (block is BreakBlock) {
                if (out.isNotEmpty()) pendingBreak = true
                continue
            }
            val text = renderBlock(block)
            if (text.isNotBlank()) {
                if (out.isNotEmpty()) {
                    val separator =
                        if (pendingBreak || format == DocumentFormat.MARKDOWN) "\n\n" else "\n"
                    out.append(separator)
                }
                pendingBreak = false
                val start = out.length
                out.append(text)
                if (block is HeadingBlock) {
                    headings += HeadingRef(block.level.coerceIn(1, 6), block.text.trim(), start)
                } else if (block is ListItemBlock) {
                    val indent = listIndent(block.depth)
                    listStarts += start + indent.length
                }
            }
        }
        return RenderedDocument(
            text = out.toString(),
            layout = DocumentLayout(headings, listStarts),
        )
    }

    private fun renderBlock(block: DocumentBlock): String = when (block) {
        is HeadingBlock -> normalizeLines(block.text, singleLine = true)
        is ParagraphBlock -> normalizeLines(block.text)
        is ListItemBlock -> renderListItem(block)
        is QuoteBlock -> normalizeLines(block.text)
        is CodeBlock -> normalizeCode(block.text)
        is TableBlock -> renderTable(block)
        is BreakBlock -> ""
    }

    private fun renderListItem(block: ListItemBlock): String {
        val body = normalizeLines(block.text, singleLine = true)
        if (body.isEmpty()) return ""
        val indent = listIndent(block.depth)
        val content = if (startsWithListMarker(body)) {
            body
        } else {
            val marker = block.marker?.trim()?.takeIf { it.isNotEmpty() }
                ?: if (block.ordered) "1." else "•"
            "$marker $body"
        }
        return indent + content
    }

    private fun listIndent(depth: Int): String =
        "  ".repeat((depth - 1).coerceIn(0, MAX_LIST_DEPTH - 1))

    private fun startsWithListMarker(text: String): Boolean =
        LIST_MARKER_PREFIX.containsMatchIn(text)

    private fun renderTable(block: TableBlock): String {
        val rows = block.rows.filter { row -> row.any { it.text.isNotBlank() } }
        if (rows.isEmpty()) return ""
        return if (block.complex) renderComplexTable(rows, block.headerRows)
        else rows.joinToString("\n") { row ->
            row.joinToString("  ") { normalizeLines(it.text, singleLine = true) }
        }
    }

    /**
     * 复杂表格的可读线性化：每行一段，每个单元格都带上「第几列」，合并单元格
     * 标注跨行/跨列数；不再尝试用空格对齐，避免点显器上列错位造成误读。
     */
    private fun renderComplexTable(rows: List<List<TableCell>>, headerRows: Int): String =
        rows.mapIndexed { index, row ->
            val label = if (index < headerRows) "第${index + 1}行（表头）" else "第${index + 1}行"
            val cells = row.mapIndexed { col, cell ->
                val text = normalizeLines(cell.text, singleLine = true).ifEmpty { "（空）" }
                val span = buildString {
                    if (cell.colSpan > 1) append("，跨${cell.colSpan}列")
                    if (cell.rowSpan > 1) append("，跨${cell.rowSpan}行")
                }
                "列${col + 1}$span：$text"
            }.joinToString("；")
            "$label：$cells"
        }.joinToString("\n")

    private fun normalizeLines(text: String, singleLine: Boolean = false): String {
        val lines = text.replace("\r\n", "\n").replace('\r', '\n')
            .split('\n')
            .map { it.trimEnd() }
        val cleaned = lines.joinToString("\n").trim()
        if (!singleLine) return cleaned
        return cleaned.split('\n').joinToString(" ") { it.trim() }.trim()
    }

    private fun normalizeCode(text: String): String {
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
            .map { it.trimEnd() }
        val start = lines.indexOfFirst { it.isNotBlank() }
        if (start < 0) return ""
        val end = lines.indexOfLast { it.isNotBlank() }
        return lines.subList(start, end + 1).joinToString("\n")
    }

    private companion object {
        const val MAX_LIST_DEPTH = 6
        val LIST_MARKER_PREFIX = Regex(
            "^(?:[-–—•·●○■□▪▫*+]|\\d{1,3}[.．、)）]|[①-⑳]|[（(][一二三四五六七八九十百\\d]{1,3}[)）])\\s*",
        )
    }
}
