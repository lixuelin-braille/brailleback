/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * ODT / FODT 正文解析：text:h 标题、text:p 段落、嵌套 text:list 列表、
 * 表格行列（含合并/重复列）、脚注剔除；样式名映射引用 / 代码 / 分页属性。
 * 纯 Kotlin + 平台 SAX，可在 JVM 单测里跑。
 */

package com.linxi.brailleback

import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import javax.xml.parsers.SAXParserFactory

object OdtDocumentParser {

    private val STYLE_BLOCK = Regex(
        """<style:style\b[^>]*/>|<style:style\b[^>]*>.*?</style:style>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val STYLE_NAME_ATTR = Regex("""\bstyle:name\s*=\s*(?:"([^"]*)"|'([^']*)')""", RegexOption.IGNORE_CASE)
    private val STYLE_FAMILY_ATTR = Regex("""\bstyle:family\s*=\s*(?:"([^"]*)"|'([^']*)')""", RegexOption.IGNORE_CASE)
    private val BREAK_BEFORE = Regex("""\bfo:break-before\s*=\s*"page"""", RegexOption.IGNORE_CASE)
    private val STYLE_HEADING = Regex("""\bstyle:default-outline-level\s*=\s*(\d+)""", RegexOption.IGNORE_CASE)

    internal data class StyleInfo(
        val name: String = "",
        val headingLevel: Int? = null,
        val quote: Boolean = false,
        val code: Boolean = false,
        val pageBreakBefore: Boolean = false,
        val listOrdered: Boolean = false,
    )

    fun parse(
        xml: String,
        stylesXml: String? = null,
    ): StructuredDocument {
        val styles = parseStyles(stylesXml ?: xml)
        val blocks = ArrayList<DocumentBlock>()
        val handler = OdtHandler(styles, blocks)
        val factory = SAXParserFactory.newInstance()
        factory.isNamespaceAware = true
        val parser = factory.newSAXParser()
        val source = xml.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        parser.parse(ByteArrayInputStream(source.toByteArray(Charsets.UTF_8)), handler)
        return StructuredDocument(DocumentFormat.ODT, blocks)
    }

    private fun parseStyles(xml: String): Map<String, StyleInfo> {
        if (xml.isBlank()) return emptyMap()
        val styles = HashMap<String, StyleInfo>()
        for (match in STYLE_BLOCK.findAll(xml)) {
            val block = match.value
            val name = attrRegex(STYLE_NAME_ATTR, block).orEmpty()
            val family = attrRegex(STYLE_FAMILY_ATTR, block).orEmpty()
            if (name.isNotEmpty() && (family.isEmpty() || family == "paragraph" || family == "text")) {
                val key = name.lowercase().replace('_', ' ').replace('-', ' ')
                val outline = STYLE_HEADING.find(block)?.groupValues?.get(1)?.toIntOrNull()
                val heading = outline?.takeIf { it in 1..6 }
                    ?: Regex("(?:heading|标题)\\s*([1-6])")
                        .find(key)?.groupValues?.get(1)?.toIntOrNull()
                val quote = key.contains("quot") || key.contains("引用") || key.contains("引言")
                val code = key.contains("preformat") || key.contains("source") ||
                    key.contains("code") || key.contains("代码")
                val ordered = key.contains("number") || key.contains("ordered") ||
                    key.contains("编号") || key.contains("list 1")
                styles[name] = StyleInfo(
                    name = name,
                    headingLevel = heading,
                    quote = quote,
                    code = code,
                    pageBreakBefore = BREAK_BEFORE.containsMatchIn(block),
                    listOrdered = ordered,
                )
            }
        }
        return styles
    }

    private fun attrRegex(regex: Regex, block: String): String? {
        val match = regex.find(block) ?: return null
        return match.groupValues.drop(1).firstOrNull { it.isNotEmpty() }
    }

    private class ParaState(
        val heading: Boolean,
        val level: Int,
        val styleName: String?,
    ) {
        val text = StringBuilder()
        var pageBreak: Boolean = false
    }

    private class CellState {
        val text = StringBuilder()
        var colSpan: Int = 1
        var rowSpan: Int = 1
        var repeated: Int = 1
        var covered: Boolean = false

        fun appendParagraph(value: String) {
            val trimmed = value.trim()
            if (trimmed.isEmpty()) return
            if (text.isNotEmpty()) text.append(' ')
            text.append(trimmed)
        }
    }

    private class TableState {
        val rows = ArrayList<List<TableCell>>()
        var currentRow: MutableList<TableCell>? = null
        var cell: CellState? = null
        var complex: Boolean = false
        var rowHeader: Boolean = false
    }

    private class OdtHandler(
        private val styles: Map<String, StyleInfo>,
        private val blocks: MutableList<DocumentBlock>,
    ) : DefaultHandler() {
        private val paragraphs = ArrayList<ParaState>()
        private val tables = ArrayList<TableState>()
        private val listStack = ArrayList<Boolean>()
        private var inNote = 0
        private var inHeaderRows = 0

        override fun startElement(uri: String?, localName: String?, qName: String?, attrs: Attributes?) {
            val local = name(localName, qName)
            when (local) {
                "note" -> inNote++
                "h" -> startParagraph(
                    attrs, heading = true, level = attr(attrs, "outline-level")?.toIntOrNull() ?: 1)
                "p" -> startParagraph(attrs, heading = false, level = 0)
                "s" -> {
                    if (inNote == 0) {
                        val count = (attr(attrs, "c")?.toIntOrNull() ?: 1).coerceIn(1, 1024)
                        paragraphs.lastOrNull()?.text?.append(" ".repeat(count))
                    }
                }
                "tab" -> if (inNote == 0) paragraphs.lastOrNull()?.text?.append('\t')
                "line-break" -> if (inNote == 0) paragraphs.lastOrNull()?.text?.append('\n')
                "soft-page-break" -> paragraphs.lastOrNull()?.pageBreak = true
                "list" -> listStack += isOrderedList(attrs)
                "list-header" -> Unit
                "table" -> tables += TableState()
                "table-header-rows" -> inHeaderRows++
                "table-row" -> tables.lastOrNull()?.let {
                    it.currentRow = ArrayList()
                    it.rowHeader = inHeaderRows > 0
                }
                "table-cell" -> startCell(attrs, covered = false)
                "covered-table-cell" -> startCell(attrs, covered = true)
            }
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            when (name(localName, qName)) {
                "note" -> if (inNote > 0) inNote--
                "p", "h" -> finishParagraph()
                "list" -> if (listStack.isNotEmpty()) listStack.removeAt(listStack.lastIndex)
                "table-cell", "covered-table-cell" -> finishCell()
                "table-row" -> finishRow()
                "table-header-rows" -> if (inHeaderRows > 0) inHeaderRows--
                "table" -> finishTable()
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (inNote > 0) return
            paragraphs.lastOrNull()?.text?.appendRange(ch, start, start + length)
        }

        private fun startParagraph(attrs: Attributes?, heading: Boolean, level: Int) {
            paragraphs += ParaState(heading, level.coerceIn(1, 6), styleNameOf(attrs))
        }

        private fun startCell(attrs: Attributes?, covered: Boolean) {
            val table = tables.lastOrNull() ?: return
            val cell = CellState()
            cell.covered = covered
            cell.colSpan = (attr(attrs, "number-columns-spanned")?.toIntOrNull() ?: 1).coerceIn(1, 99)
            cell.rowSpan = (attr(attrs, "number-rows-spanned")?.toIntOrNull() ?: 1).coerceIn(1, 99)
            cell.repeated = (attr(attrs, "number-columns-repeated")?.toIntOrNull() ?: 1)
                .coerceIn(1, 64)
            if (cell.colSpan > 1 || cell.rowSpan > 1 || cell.repeated > 1 || covered) {
                table.complex = true
            }
            table.cell = cell
        }

        private fun finishParagraph() {
            val para = paragraphs.removeAt(paragraphs.lastIndex)
            val raw = para.text.toString().replace("\r\n", "\n").replace('\r', '\n')
            val text = raw.split('\n').joinToString("\n") { it.trim() }.trim()
            val table = tables.lastOrNull()
            if (table != null) {
                table.cell?.appendParagraph(text)
            } else {
                emitParagraph(para, text)
            }
        }

        private fun emitParagraph(para: ParaState, text: String) {
            val info = para.styleName?.let { styles[it] } ?: StyleInfo()
            if (info.pageBreakBefore && blocks.isNotEmpty()) blocks += BreakBlock(BreakKind.PAGE)
            if (text.isNotEmpty()) {
                val block = when {
                    para.heading -> HeadingBlock(para.level, text.replace('\n', ' '))
                    listStack.isNotEmpty() -> {
                        val ordered = listStack.last()
                        ListItemBlock(
                            text = text.replace('\n', ' '),
                            depth = listStack.size.coerceIn(1, 6),
                            ordered = ordered || info.listOrdered,
                        )
                    }
                    info.code -> CodeBlock(text)
                    info.quote -> QuoteBlock(text)
                    info.headingLevel != null -> HeadingBlock(info.headingLevel, text.replace('\n', ' '))
                    else -> ParagraphBlock(text)
                }
                blocks += block
            }
            if (para.pageBreak) blocks += BreakBlock(BreakKind.PAGE)
        }

        private fun isOrderedList(attrs: Attributes?): Boolean {
            val styleName = attr(attrs, "style-name") ?: return listStack.lastOrNull() ?: false
            val info = styles[styleName]
            if (info?.listOrdered == true) return true
            val key = styleName.lowercase()
            return key.contains("number") || key.contains("ordered") || key.contains("编号")
        }

        private fun finishCell() {
            val table = tables.lastOrNull() ?: return
            val cell = table.cell ?: return
            val row = table.currentRow ?: ArrayList<TableCell>().also { table.currentRow = it }
            val text = cell.text.toString().trim()
            repeat(cell.repeated) {
                row += TableCell(
                    text = if (it == 0) text else "",
                    header = table.rowHeader,
                    colSpan = if (it == 0) cell.colSpan else 1,
                    rowSpan = if (it == 0) cell.rowSpan else 1,
                )
            }
            table.cell = null
        }

        private fun finishRow() {
            val table = tables.lastOrNull() ?: return
            val row = table.currentRow ?: return
            if (row.isNotEmpty()) table.rows += row
            table.currentRow = null
        }

        private fun finishTable() {
            if (tables.isEmpty()) return
            val table = tables.removeAt(tables.lastIndex)
            val rows = table.rows
            if (rows.isEmpty()) return
            val widths = rows.map { row -> row.sumOf { it.colSpan.coerceAtLeast(1) } }
            val complex = table.complex || widths.distinct().size > 1 ||
                (widths.maxOrNull() ?: 0) > 6 ||
                rows.any { row -> row.any { it.rowSpan > 1 } }
            val parent = tables.lastOrNull()
            if (parent != null) {
                parent.complex = true
                val text = rows.mapIndexed { index, row ->
                    "第${index + 1}行：" + row.mapIndexed { col, cell ->
                        "列${col + 1}：${cell.text.ifEmpty { "（空）" }}"
                    }.joinToString("；")
                }.joinToString(" / ")
                parent.cell?.appendParagraph("嵌套表格：$text")
                return
            }
            val headerRows = rows.takeWhile { row -> row.isNotEmpty() && row.all { it.header } }.size
            blocks += TableBlock(rows, headerRows, complex)
        }

        private fun name(localName: String?, qName: String?): String =
            (localName ?: qName?.substringAfterLast(':')).orEmpty()

        private fun attr(attrs: Attributes?, local: String): String? {
            if (attrs == null) return null
            for (i in 0 until attrs.length) {
                val candidate = attrs.getLocalName(i)?.takeIf { it.isNotEmpty() }
                    ?: attrs.getQName(i)?.substringAfterLast(':')
                if (candidate == local) return attrs.getValue(i)
            }
            return null
        }
    }

    private fun styleNameOf(attrs: Attributes?): String? {
        if (attrs == null) return null
        for (i in 0 until attrs.length) {
            val local = attrs.getLocalName(i)?.takeIf { it.isNotEmpty() }
                ?: attrs.getQName(i)?.substringAfterLast(':')
            if (local == "style-name") return attrs.getValue(i)
        }
        return null
    }
}
