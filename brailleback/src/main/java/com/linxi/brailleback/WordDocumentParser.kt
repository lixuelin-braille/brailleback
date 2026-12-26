/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * DOCX / DOCM 正文解析：读取 word/document.xml 与可选 word/styles.xml，
 * 识别标题层级（样式名 / outlineLvl）、列表（numPr + ilvl）、引用 / 代码样式、
 * 表格行列（含合并与嵌套的复杂表标记）、分页与分节。
 *
 * 纯 Kotlin + 平台 SAX，无 Android 依赖，可在 JVM 单测里跑。
 */

package com.linxi.brailleback

import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import javax.xml.parsers.SAXParserFactory

object WordDocumentParser {

    private const val WORD_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

    private val MATH_ELEMENT = Regex(
        """<(?:m:)?oMathPara\b[^>]*>.*?</(?:m:)?oMathPara>|<(?:m:)?oMath\b[^>]*>.*?</(?:m:)?oMath>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )

    private val STYLE_BLOCK = Regex(
        """<w:style\b[^>]*/>|<w:style\b[^>]*>.*?</w:style>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val ATTR_STYLE_ID = Regex("""w:styleId\s*=\s*"([^"]*)"|w:styleId\s*=\s*'([^']*)'""", RegexOption.IGNORE_CASE)
    private val ATTR_STYLE_NAME = Regex("""<w:name\b[^>]*w:val\s*=\s*"([^"]*)"|<w:name\b[^>]*w:val\s*=\s*'([^']*)'""", RegexOption.IGNORE_CASE)
    private val OUTLINE_VAL = Regex(
        """<w:outlineLvl\b[^>]*w:val\s*=\s*(?:"(-?\d+)"|'(-?\d+)')""",
        RegexOption.IGNORE_CASE,
    )
    private val PARAGRAPH_TAGS = setOf(
        "p", "pPr", "pStyle", "outlineLvl", "numPr", "ilvl", "numId",
    )
    private val TEXT_TAGS = setOf(
        "t", "tab", "br", "cr", "lastRenderedPageBreak", "pageBreakBefore",
    )

    internal data class StyleInfo(
        val name: String = "",
        val outlineLevel: Int? = null,
        val headingLevel: Int? = null,
        val quote: Boolean = false,
        val code: Boolean = false,
        val list: Boolean = false,
        val ordered: Boolean = false,
    )

    fun parse(
        xml: String,
        stylesXml: String? = null,
        formulaToBraille: (String) -> String,
        numberingXml: String? = null,
    ): StructuredDocument {
        val styles = parseStyles(stylesXml)
        val numbering = parseNumbering(numberingXml)
        val mathFragments = ArrayList<String>()
        val source = xml.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        val prepared = MATH_ELEMENT.replace(source) { match ->
            val index = mathFragments.size
            mathFragments += match.value
            "<w:r><w:t>$EbookTextExtractor.MATH_MARK_OPEN$index$EbookTextExtractor.MATH_MARK_CLOSE</w:t></w:r>"
        }
        val blocks = ArrayList<DocumentBlock>()
        val handler = WordHandler(styles, blocks, numbering)
        val factory = SAXParserFactory.newInstance()
        factory.isNamespaceAware = true
        val parser = factory.newSAXParser()
        parser.parse(ByteArrayInputStream(prepared.toByteArray(Charsets.UTF_8)), handler)
        return StructuredDocument(DocumentFormat.DOCX, replaceMath(blocks, mathFragments, formulaToBraille))
    }

    private fun parseStyles(xml: String?): Map<String, StyleInfo> {
        if (xml.isNullOrBlank()) return emptyMap()
        val styles = HashMap<String, StyleInfo>()
        for (match in STYLE_BLOCK.findAll(xml)) {
            val block = match.value
            val id = attribute(ATTR_STYLE_ID, block) ?: continue
            val name = attribute(ATTR_STYLE_NAME, block).orEmpty()
            val outline = attribute(OUTLINE_VAL, block)?.toIntOrNull()
                ?.takeIf { it in 0..8 }
            val key = "$id $name".lowercase()
            val heading = headingLevelOf(key, outline)
            val quote = key.contains("quote") || key.contains("引用") || key.contains("引言")
            val code = key.contains("code") || key.contains("代码") ||
                key.contains("preformatted") || key.contains("程序")
            val list = key.contains("list") || key.contains("列表") || key.contains("项目符号")
            val ordered = list && (key.contains("number") || key.contains("ordered") || key.contains("编号"))
            styles[id] = StyleInfo(name, outline, heading, quote, code, list, ordered)
        }
        return styles
    }

    private val ATTR_NUM_ID = Regex("""w:numId\s*=\s*"([^"]*)"|w:numId\s*=\s*'([^']*)'""", RegexOption.IGNORE_CASE)
    private val ATTR_ABSTRACT_ID = Regex("""w:abstractNumId\s*=\s*"([^"]*)"|w:abstractNumId\s*=\s*'([^']*)'""", RegexOption.IGNORE_CASE)
    private val ATTR_ILVL = Regex("""w:ilvl\s*=\s*"([^"]*)"|w:ilvl\s*=\s*'([^']*)'""", RegexOption.IGNORE_CASE)
    private val ATTR_START = Regex("""w:start\b[^>]*w:val\s*=\s*"(-?\d+)"|w:start\b[^>]*w:val\s*=\s*'(-?\d+)'""", RegexOption.IGNORE_CASE)
    private val ATTR_NUMFMT = Regex("""w:numFmt\b[^>]*w:val\s*=\s*"([^"]*)"|w:numFmt\b[^>]*w:val\s*=\s*'([^']*)'""", RegexOption.IGNORE_CASE)

    /** 单个编号层级的起始值与是否数字序号（decimal 类）。 */
    private class NumberingInfo(val start: Int, val decimal: Boolean)

    private class NumberingModel(
        private val numToAbstract: Map<String, String>,
        private val levels: Map<String, Map<Int, NumberingInfo>>,
    ) {
        fun levelInfo(numId: Int, ilvl: Int): NumberingInfo? {
            val abstract = numToAbstract[numId.toString()] ?: return null
            val map = levels[abstract] ?: return null
            return map[ilvl] ?: map[0]
        }
    }

    /**
     * 解析 word/numbering.xml：numId → abstractNumId → 各 ilvl 的 start/numFmt。
     * 只取还原序号所需的最小信息；numbering.xml 缺失或结构不完整时返回空模型，
     * 列表项退化为按出现顺序递增的序号（见 [WordHandler]）。
     */
    private fun parseNumbering(xml: String?): NumberingModel {
        if (xml.isNullOrBlank()) return NumberingModel(emptyMap(), emptyMap())
        val dotAll = setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        val numToAbstract = HashMap<String, String>()
        Regex("<w:num\\b[^>]*>.*?</w:num>", dotAll).findAll(xml).forEach { num ->
            val numId = attribute(ATTR_NUM_ID, num.value) ?: return@forEach
            // w:num 里通常写成子元素 <w:abstractNumId w:val="0"/>，个别文档也写成属性。
            val abstractId = attribute(ATTR_ABSTRACT_ID, num.value)
                ?: Regex("""w:abstractNumId\b[^>]*w:val\s*=\s*"([^"]+)"|w:abstractNumId\b[^>]*w:val\s*=\s*'([^']+)'""", RegexOption.IGNORE_CASE)
                    .find(num.value)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }
                ?: return@forEach
            numToAbstract[numId] = abstractId
        }
        val levels = HashMap<String, Map<Int, NumberingInfo>>()
        Regex("<w:abstractNum\\b[^>]*>.*?</w:abstractNum>", dotAll).findAll(xml).forEach { abs ->
            val absId = attribute(ATTR_ABSTRACT_ID, abs.value) ?: return@forEach
            val lvlMap = HashMap<Int, NumberingInfo>()
            Regex("<w:lvl\\b[^>]*>.*?</w:lvl>", dotAll).findAll(abs.value).forEach { lvl ->
                val ilvl = attribute(ATTR_ILVL, lvl.value)?.toIntOrNull() ?: return@forEach
                val start = attribute(ATTR_START, lvl.value)?.toIntOrNull() ?: 1
                val fmt = attribute(ATTR_NUMFMT, lvl.value) ?: ""
                lvlMap[ilvl] = NumberingInfo(start, fmt == "decimal" || fmt == "decimalEnclosedCircle")
            }
            levels[absId] = lvlMap
        }
        return NumberingModel(numToAbstract, levels)
    }

    private fun headingLevelOf(key: String, outline: Int?): Int? {
        val match = Regex("(?:heading|标题)\\s*([1-6])").find(key)
        if (match != null) return match.groupValues[1].toIntOrNull()
        if (Regex("(?:^|\\s)title(?:\\s|$)").containsMatchIn(key)) return 1
        if (outline != null && outline in 0..5) return outline + 1
        return null
    }

    private fun attribute(regex: Regex, block: String): String? {
        val match = regex.find(block) ?: return null
        return match.groupValues.drop(1).firstOrNull { it.isNotEmpty() }
    }

    private fun replaceMath(
        blocks: List<DocumentBlock>,
        fragments: List<String>,
        formulaToBraille: (String) -> String,
    ): List<DocumentBlock> {
        if (fragments.isEmpty()) return blocks
        // 每条公式只转换一次：原先 fix 在每个块里遍历全部公式，不管该块是否含标记，
        // 有 B 个块、F 条公式就会重复转换 B×F 次，退回原因也被重复计数。
        val converted = fragments.map(formulaToBraille)
        fun fix(text: String): String {
            var out = text
            for (index in fragments.indices) {
                val marker = "$EbookTextExtractor.MATH_MARK_OPEN$index$EbookTextExtractor.MATH_MARK_CLOSE"
                if (out.contains(marker)) {
                    out = out.replace(marker, " ${converted[index]} ")
                }
            }
            return out
        }
        return blocks.map { block ->
            when (block) {
                is HeadingBlock -> block.copy(text = fix(block.text))
                is ParagraphBlock -> block.copy(text = fix(block.text))
                is ListItemBlock -> block.copy(text = fix(block.text))
                is QuoteBlock -> block.copy(text = fix(block.text))
                is CodeBlock -> block.copy(text = fix(block.text))
                is TableBlock -> block.copy(
                    rows = block.rows.map { row ->
                        row.map { cell -> cell.copy(text = fix(cell.text)) }
                    },
                )
                is BreakBlock -> block
            }
        }
    }

    private class ParaState {
        val text = StringBuilder()
        var styleId: String? = null
        var headingLevel: Int? = null
        var ilvl: Int = 0
        var numId: Int? = null
        var quote: Boolean = false
        var code: Boolean = false
        var listStyle: Boolean = false
        var ordered: Boolean = false
        var pageBreak: Boolean = false
        var sectionAfter: Boolean = false
        var breakBefore: Boolean = false
        var inPPr: Boolean = false
    }

    private class CellState {
        val text = StringBuilder()
        var colSpan: Int = 1
        var rowSpan: Int = 1
        var merge: Boolean = false

        fun appendParagraph(value: String) {
            if (value.isBlank()) return
            if (text.isNotEmpty()) text.append(' ')
            text.append(value)
        }
    }

    private class TableState {
        val rows = ArrayList<List<TableCell>>()
        var currentRow: MutableList<TableCell>? = null
        var cell: CellState? = null
        var complex: Boolean = false
        var rowHeader: Boolean = false
    }

    private class WordHandler(
        private val styles: Map<String, StyleInfo>,
        private val blocks: MutableList<DocumentBlock>,
        private val numbering: NumberingModel,
    ) : DefaultHandler() {
        private val paragraphs = ArrayList<ParaState>()
        private val tables = ArrayList<TableState>()
        private var inText = false
        private var inNumPr = false

        /** 每个「numId:ilvl」编号序列的已用到的序号；缺 numbering.xml 时也按此递增。 */
        private val counters = HashMap<String, Int>()

        override fun startElement(uri: String?, localName: String?, qName: String?, attrs: Attributes) {
            val local = name(localName, qName)
            when (local) {
                in PARAGRAPH_TAGS -> onParagraphStart(local, attrs)
                in TEXT_TAGS -> onTextStart(local, uri, qName, attrs)
                else -> onStructureStart(local, attrs)
            }
        }

        private fun onParagraphStart(local: String, attrs: Attributes) {
            when (local) {
                "p" -> paragraphs += ParaState()
                "pPr" -> paragraphs.lastOrNull()?.inPPr = true
                "pStyle" -> onStyle(attrs)
                "outlineLvl" -> onOutline(attrs)
                "numPr" -> {
                    inNumPr = true
                    paragraphs.lastOrNull()?.let { it.numId = it.numId ?: 1 }
                }
                "ilvl" -> if (inNumPr) paragraphs.lastOrNull()?.ilvl =
                    attr(attrs, "val")?.toIntOrNull() ?: 0
                "numId" -> if (inNumPr) paragraphs.lastOrNull()?.numId =
                    attr(attrs, "val")?.toIntOrNull() ?: 1
            }
        }

        private fun onTextStart(
            local: String,
            uri: String?,
            qName: String?,
            attrs: Attributes,
        ) {
            when (local) {
                "t" -> if (isWordNs(uri, qName)) inText = true
                "tab" -> paragraphs.lastOrNull()?.text?.append(' ')
                "br" -> onBreak(attrs)
                "cr" -> paragraphs.lastOrNull()?.text?.append('\n')
                "lastRenderedPageBreak" -> paragraphs.lastOrNull()?.pageBreak = true
                "pageBreakBefore" -> {
                    val value = attr(attrs, "val")
                    if (value != "0" && value != "false") {
                        paragraphs.lastOrNull()?.breakBefore = true
                    }
                }
            }
        }

        private fun onStructureStart(local: String, attrs: Attributes) {
            when (local) {
                "tbl" -> tables += TableState()
                "tr" -> tables.lastOrNull()?.let { it.currentRow = ArrayList() }
                "tc" -> tables.lastOrNull()?.cell = CellState()
                "gridSpan" -> onGridSpan(attrs)
                "vMerge" -> onVMerge(attrs)
                "tblHeader" -> tables.lastOrNull()?.rowHeader = true
                "sectPr" -> {
                    val current = paragraphs.lastOrNull()
                    if (current != null) current.sectionAfter = true
                    else blocks += BreakBlock(BreakKind.SECTION)
                }
            }
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            val local = name(localName, qName)
            when (local) {
                "t" -> inText = false
                "numPr" -> inNumPr = false
                "pPr" -> paragraphs.lastOrNull()?.inPPr = false
                "p" -> finishParagraph()
                "tc" -> finishCell()
                "tr" -> finishRow()
                "tbl" -> finishTable()
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (!inText) return
            val para = paragraphs.lastOrNull() ?: return
            para.text.appendRange(ch, start, start + length)
        }

        private fun onStyle(attrs: Attributes) {
            val para = paragraphs.lastOrNull() ?: return
            val id = attr(attrs, "val") ?: return
            para.styleId = id
            val info = styles[id] ?: styles[id.lowercase()] ?: inferStyle(id)
            if (info.headingLevel != null) para.headingLevel = info.headingLevel
            if (info.quote) para.quote = true
            if (info.code) para.code = true
            if (info.list) {
                para.listStyle = true
                if (info.ordered) para.ordered = true
            }
        }

        private fun inferStyle(id: String): StyleInfo {
            val key = id.lowercase()
            return StyleInfo(
                name = id,
                headingLevel = headingLevelOf(key, null),
                quote = key.contains("quote") || key.contains("引用"),
                code = key.contains("code") || key.contains("代码"),
                list = key.contains("list") || key.contains("列表"),
                ordered = key.contains("number") || key.contains("编号"),
            )
        }

        private fun onOutline(attrs: Attributes) {
            val value = attr(attrs, "val")?.toIntOrNull() ?: return
            if (value in 0..5) paragraphs.lastOrNull()?.headingLevel = value + 1
        }

        private fun onBreak(attrs: Attributes) {
            val para = paragraphs.lastOrNull() ?: return
            val type = attr(attrs, "type")
            if (type == "page") para.pageBreak = true else para.text.append('\n')
        }

        private fun onGridSpan(attrs: Attributes) {
            val cell = tables.lastOrNull()?.cell ?: return
            cell.colSpan = (attr(attrs, "val")?.toIntOrNull() ?: 1).coerceIn(1, 99)
        }

        private fun onVMerge(attrs: Attributes) {
            val table = tables.lastOrNull() ?: return
            val cell = table.cell ?: return
            table.complex = true
            cell.merge = true
            if (attr(attrs, "val") != "continue") cell.rowSpan = 2
        }

        private fun finishParagraph() {
            val para = paragraphs.removeAt(paragraphs.lastIndex)
            val raw = para.text.toString().replace("\r\n", "\n").replace('\r', '\n')
            val text = raw.split('\n').joinToString("\n") { it.trim() }.trim()
            val table = tables.lastOrNull()
            if (table != null) {
                table.cell?.appendParagraph(text.replace('\n', ' '))
            } else {
                emitParagraphBlocks(para, text)
            }
        }

        private fun emitParagraphBlocks(para: ParaState, text: String) {
            if (para.breakBefore && blocks.isNotEmpty()) blocks += BreakBlock(BreakKind.PAGE)
            if (text.isNotEmpty()) {
                val heading = para.headingLevel
                val block = when {
                    heading != null -> HeadingBlock(heading.coerceIn(1, 6), text.replace('\n', ' '))
                    para.numId != null || para.listStyle -> {
                        val (ordered, marker) = resolveListMarker(para)
                        ListItemBlock(text.replace('\n', ' '), (para.ilvl + 1).coerceIn(1, 6),
                            ordered, marker)
                    }
                    para.code -> CodeBlock(text)
                    para.quote -> QuoteBlock(text)
                    else -> ParagraphBlock(text)
                }
                blocks += block
            }
            if (para.pageBreak) blocks += BreakBlock(BreakKind.PAGE)
            if (para.sectionAfter) blocks += BreakBlock(BreakKind.SECTION)
        }

        /**
         * 还原列表序号：numbering.xml 有对应层级就从 start 起算、按 numFmt 判数字/
         * 项目符号；缺 numbering 时按出现顺序递增。返回 (是否有序, 渲染用 marker)。
         */
        private fun resolveListMarker(para: ParaState): Pair<Boolean, String?> {
            val numId = para.numId
            val info = numId?.let { numbering.levelInfo(it, para.ilvl) }
            val decimal = when {
                info != null -> info.decimal
                // 有 numId 却查不到 numbering.xml：按注释约定退化为递增数字序号。
                numId != null -> true
                else -> para.ordered
            }
            val key = "${numId ?: 0}:${para.ilvl}"
            val start = info?.start ?: 1
            val next = (counters[key] ?: start - 1) + 1
            counters[key] = next
            return if (decimal) true to "$next." else false to "•"
        }

        private fun finishCell() {
            val table = tables.lastOrNull() ?: return
            val cell = table.cell ?: return
            val row = table.currentRow ?: ArrayList<TableCell>().also { table.currentRow = it }
            val value = cell.text.toString().trim()
            row += TableCell(
                text = value,
                header = table.rowHeader,
                colSpan = cell.colSpan,
                rowSpan = cell.rowSpan,
            )
            if (cell.merge || cell.colSpan > 1) table.complex = true
            table.cell = null
        }

        private fun finishRow() {
            val table = tables.lastOrNull() ?: return
            val row = table.currentRow ?: return
            if (row.isNotEmpty()) table.rows += row
            table.currentRow = null
            table.rowHeader = false
        }

        private fun finishTable() {
            if (tables.isEmpty()) return
            val table = tables.removeAt(tables.lastIndex)
            val rows = table.rows
            if (rows.isEmpty()) return
            val widths = rows.map { row -> row.sumOf { it.colSpan } }
            var complex = table.complex || widths.distinct().size > 1 ||
                (widths.maxOrNull() ?: 0) > 6
            if (rows.any { row -> row.any { it.rowSpan > 1 } }) complex = true
            val parent = tables.lastOrNull()
            if (parent != null) {
                parent.complex = true
                val linear = renderNested(rows)
                parent.cell?.appendParagraph("嵌套表格：$linear")
                return
            }
            val headerRows = rows.takeWhile { row -> row.isNotEmpty() && row.all { it.header } }.size
            blocks += TableBlock(rows = rows, headerRows = headerRows, complex = complex)
        }

        private fun renderNested(rows: List<List<TableCell>>): String =
            rows.mapIndexed { rowIndex, row ->
                val cells = row.mapIndexed { col, cell ->
                    "列${col + 1}：${cell.text.ifEmpty { "（空）" }}"
                }.joinToString("；")
                "第${rowIndex + 1}行：$cells"
            }.joinToString(" / ")

        private fun name(localName: String?, qName: String?): String =
            (localName ?: qName?.substringAfterLast(':')).orEmpty()

        private fun attr(attrs: Attributes, local: String): String? {
            for (i in 0 until attrs.length) {
                val candidate = attrs.getLocalName(i)?.takeIf { it.isNotEmpty() }
                    ?: attrs.getQName(i)?.substringAfterLast(':')
                if (candidate == local) return attrs.getValue(i)
            }
            return null
        }

        private fun isWordNs(uri: String?, qName: String?): Boolean =
            uri == WORD_NS || qName?.startsWith("w:") == true || uri == null
    }
}
