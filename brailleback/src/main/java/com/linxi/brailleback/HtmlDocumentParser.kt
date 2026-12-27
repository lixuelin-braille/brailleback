/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * HTML / XHTML → 结构化块。只做阅读器需要的轻量解析：标题、段落、嵌套列表、
 * 引用、代码块、表格、分隔线；script/style/head 丢弃，MathML 走既有盲文公式通道。
 * 纯 Kotlin，可在 JVM 单测里跑。
 */

package com.linxi.brailleback

object HtmlDocumentParser {

    private val HTML_MATH = Regex(
        """<math\b[^>]*>.*?</math>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val VOID_TAGS = setOf(
        "area", "base", "br", "col", "embed", "hr", "img", "input",
        "link", "meta", "param", "source", "track", "wbr",
    )
    private val SKIP_TAGS = setOf("script", "style", "head")
    private val BLOCK_TAGS = setOf(
        "html", "body",
        "p", "div", "section", "article", "header", "footer", "main", "nav",
        "aside", "h1", "h2", "h3", "h4", "h5", "h6", "ul", "ol", "li",
        "blockquote", "pre", "table", "hr", "dl", "dt", "dd", "figure",
        "figcaption", "address", "center",
    )
    private val HEADING_TAGS = mapOf(
        "h1" to 1, "h2" to 2, "h3" to 3, "h4" to 4, "h5" to 5, "h6" to 6,
    )

    fun parse(html: String): StructuredDocument {
        val mathFragments = ArrayList<String>()
        val prepared = HTML_MATH.replace(html) { match ->
            val index = mathFragments.size
            mathFragments += match.value
            "$EbookTextExtractor.MATH_MARK_OPEN$index$EbookTextExtractor.MATH_MARK_CLOSE"
        }
        val root = HtmlTreeParser(prepared).parse()
        val blocks = ArrayList<DocumentBlock>()
        HtmlBlockBuilder(blocks).visitChildren(root, QuoteContext(false))
        val replaced = replaceMath(blocks, mathFragments)
        return StructuredDocument(DocumentFormat.HTML, replaced)
    }

    private fun replaceMath(
        blocks: List<DocumentBlock>,
        fragments: List<String>,
    ): List<DocumentBlock> {
        if (fragments.isEmpty()) return blocks
        fun fix(text: String): String {
            var out = text
            for (index in fragments.indices) {
                out = out.replace(
                    "$EbookTextExtractor.MATH_MARK_OPEN$index$EbookTextExtractor.MATH_MARK_CLOSE",
                    " ${EbookTextExtractor.mathmlToBraille(fragments[index])} ",
                )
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

    private data class QuoteContext(val quote: Boolean)

    private class HtmlTreeParser(private val html: String) {
        private val root = Element("root", emptyMap())
        private val stack = ArrayList<Element>().apply { add(root) }

        fun parse(): Element {
            var i = 0
            while (i < html.length) {
                val lt = html.indexOf('<', i)
                if (lt < 0) {
                    appendText(html.substring(i))
                    i = html.length
                    continue
                }
                if (lt > i) appendText(html.substring(i, lt))
                i = consumeMarkup(lt)
            }
            return root
        }

        private fun consumeMarkup(lt: Int): Int {
            if (html.startsWith("<!--", lt)) return skipPast(lt + 4, "-->")
            if (html.startsWith("<![CDATA[", lt)) {
                val end = html.indexOf("]]>", lt + 9)
                if (end < 0) {
                    appendText(html.substring(lt + 9))
                    return html.length
                }
                appendText(html.substring(lt + 9, end))
                return end + 3
            }
            if (html.startsWith("<!", lt) || html.startsWith("<?", lt)) {
                return skipTagEnd(lt + 2)
            }
            val end = skipTagEnd(lt + 1)
            val token = html.substring(lt + 1, (end - 1).coerceAtLeast(lt + 1)).trim()
            if (token.startsWith("/")) {
                val name = token.substring(1).trim().substringBefore(' ').lowercase()
                closeTag(name)
                return end
            }
            return openTag(token, end)
        }

        private fun openTag(token: String, next: Int): Int {
            val selfClosing = token.endsWith("/")
            val raw = if (selfClosing) token.dropLast(1).trimEnd() else token
            val name = raw.substringBefore(' ').substringBefore('\t').lowercase()
            if (name in SKIP_TAGS) return skipSkipped(next, name)
            val attrs = parseAttributes(raw.substring(name.length))
            val element = Element(name, attrs)
            stack.last().children += element
            if (!selfClosing && name !in VOID_TAGS) stack += element
            return next
        }

        private fun skipSkipped(next: Int, name: String): Int {
            val close = "</$name"
            var index = next
            while (index < html.length) {
                val found = html.indexOf(close, index, ignoreCase = true)
                if (found < 0) return html.length
                val end = skipTagEnd(found + close.length)
                if (end > found) return end
                index = found + close.length
            }
            return html.length
        }

        private fun closeTag(name: String) {
            for (index in stack.lastIndex downTo 1) {
                if (stack[index].tag == name) {
                    while (stack.size > index) stack.removeAt(stack.lastIndex)
                    return
                }
            }
        }

        private fun appendText(raw: String) {
            if (raw.isEmpty()) return
            val text = EbookTextExtractor.decodeEntities(raw)
            val children = stack.last().children
            val last = children.lastOrNull()
            if (last is TextNode) last.text.append(text) else children += TextNode(StringBuilder(text))
        }

        private fun skipPast(from: Int, marker: String): Int {
            val found = html.indexOf(marker, from)
            return if (found < 0) html.length else found + marker.length
        }

        private fun skipTagEnd(from: Int): Int {
            var i = from
            var quote: Char? = null
            while (i < html.length) {
                val ch = html[i]
                if (quote != null) {
                    if (ch == quote) quote = null
                } else if (ch == '"' || ch == '\'') {
                    quote = ch
                } else if (ch == '>') {
                    return i + 1
                }
                i++
            }
            return html.length
        }

        private fun parseAttributes(source: String): Map<String, String> {
            if (source.isBlank()) return emptyMap()
            val map = LinkedHashMap<String, String>()
            var i = 0
            while (i < source.length) {
                i = skipWhitespace(source, i)
                if (i >= source.length) break
                val start = i
                while (i < source.length && !source[i].isWhitespace() && source[i] != '=') i++
                if (start == i) {
                    i++
                } else {
                    val name = source.substring(start, i).lowercase()
                    i = skipWhitespace(source, i)
                    val parsed = if (i < source.length && source[i] == '=') {
                        readValue(source, skipWhitespace(source, i + 1))
                    } else {
                        "" to i
                    }
                    map[name] = EbookTextExtractor.decodeEntities(parsed.first)
                    i = parsed.second
                }
            }
            return map
        }

        private fun readValue(source: String, start: Int): Pair<String, Int> {
            var i = start
            if (i < source.length && (source[i] == '"' || source[i] == '\'')) {
                val quote = source[i++]
                val begin = i
                while (i < source.length && source[i] != quote) i++
                val value = source.substring(begin, i)
                return value to if (i < source.length) i + 1 else i
            }
            val begin = i
            while (i < source.length && !source[i].isWhitespace()) i++
            return source.substring(begin, i) to i
        }

        private fun skipWhitespace(source: String, start: Int): Int {
            var i = start
            while (i < source.length && source[i].isWhitespace()) i++
            return i
        }
    }

    private class Element(val tag: String, val attrs: Map<String, String>) {
        val children = ArrayList<Any>()
    }

    private class TextNode(val text: StringBuilder)

    private class HtmlBlockBuilder(private val blocks: MutableList<DocumentBlock>) {

        fun visitChildren(element: Element, context: QuoteContext) {
            var inline = StringBuilder()
            for (child in element.children) {
                if (child is Element && child.tag in BLOCK_TAGS) {
                    flushInline(inline, context)
                    visitBlock(child, context)
                } else {
                    appendInline(child, inline)
                }
            }
            flushInline(inline, context)
        }

        private fun flushInline(buffer: StringBuilder, context: QuoteContext) {
            val text = normalizeInline(buffer.toString())
            buffer.clear()
            if (text.isEmpty()) return
            if (context.quote) blocks += QuoteBlock(text) else blocks += ParagraphBlock(text)
        }

        private fun visitBlock(element: Element, context: QuoteContext) {
            val tag = element.tag
            when {
                tag in HEADING_TAGS -> emitHeading(element, HEADING_TAGS.getValue(tag))
                tag == "p" -> emitParagraph(element, context)
                tag == "ul" || tag == "ol" -> visitList(element, 1, tag == "ol")
                tag == "blockquote" -> visitChildren(element, QuoteContext(true))
                tag == "pre" -> emitCode(element)
                tag == "table" -> emitTable(element)
                tag == "hr" -> blocks += BreakBlock(BreakKind.SECTION)
                tag == "dl" -> emitDefinitionList(element)
                tag == "dt" -> emitParagraph(element, context)
                tag == "dd" -> emitListItem(element, 1, ordered = false, marker = "•")
                else -> visitChildren(element, context)
            }
        }

        private fun emitHeading(element: Element, level: Int) {
            // 标题里已有正文文字时，忽略配图 alt（不少 EPUB 用装饰图 alt 占位，如 "wx"）；
            // 只有整条标题都靠图片表达、没有文字时，才退回用 alt 兜底。
            val text = normalizeInline(inlineOf(element, skipImageAlt = true))
                .ifEmpty { normalizeInline(inlineOf(element)) }
            if (text.isNotEmpty()) blocks += HeadingBlock(level, text)
        }

        private fun emitParagraph(element: Element, context: QuoteContext) {
            val text = normalizeInline(inlineOf(element))
            if (text.isEmpty()) return
            if (context.quote) blocks += QuoteBlock(text) else blocks += ParagraphBlock(text)
        }

        private fun visitList(list: Element, depth: Int, ordered: Boolean) {
            for (child in list.children) {
                if (child !is Element) continue
                val items = if (child.tag == "li") listOf(child) else child.children
                    .filterIsInstance<Element>().filter { it.tag == "li" }
                for (item in items) {
                    emitListItem(item, depth, ordered, marker = null)
                    for (nested in item.children.filterIsInstance<Element>()) {
                        if (nested.tag == "ul" || nested.tag == "ol") {
                            visitList(nested, (depth + 1).coerceAtMost(6), nested.tag == "ol")
                        }
                    }
                }
            }
        }

        private fun emitListItem(
            element: Element,
            depth: Int,
            ordered: Boolean,
            marker: String?,
        ) {
            val text = normalizeInline(inlineOf(element, skipLists = true))
            if (text.isNotEmpty()) blocks += ListItemBlock(text, depth, ordered, marker)
        }

        private fun emitCode(element: Element) {
            val codeChild = element.children.filterIsInstance<Element>()
                .firstOrNull { it.tag == "code" }
            val raw = rawText(codeChild ?: element)
            val text = raw.replace("\r\n", "\n").replace('\r', '\n')
                .split('\n').joinToString("\n") { it.trimEnd() }.trim('\n')
            if (text.isBlank()) return
            val language = codeChild?.attrs?.get("class")
                ?.split(Regex("\\s+"))?.firstOrNull { it.startsWith("language-") }
                ?.removePrefix("language-")
            blocks += CodeBlock(text, language)
        }

        private fun emitDefinitionList(element: Element) {
            var term = ""
            for (child in element.children.filterIsInstance<Element>()) {
                when (child.tag) {
                    "dt" -> term = normalizeInline(inlineOf(child), singleLine = true)
                    "dd" -> {
                        val body = normalizeInline(inlineOf(child), singleLine = true)
                        val text = if (term.isEmpty()) body else "$term：$body"
                        if (text.isNotBlank()) blocks += ParagraphBlock(text)
                    }
                }
            }
        }

        private fun emitTable(table: Element) {
            val rows = ArrayList<List<TableCell>>()
            collectRows(table, rows)
            if (rows.isEmpty()) return
            val complex = rows.any { row -> row.any { it.colSpan > 1 || it.rowSpan > 1 } } ||
                rows.map { it.size }.distinct().size > 1 ||
                (rows.maxOfOrNull { it.size } ?: 0) > 6 ||
                containsTag(table, "table")
            val headerRows = rows.takeWhile { row -> row.isNotEmpty() && row.all { it.header } }.size
            blocks += TableBlock(rows, headerRows, complex)
        }

        private fun collectRows(element: Element, out: MutableList<List<TableCell>>) {
            for (child in element.children.filterIsInstance<Element>()) {
                when (child.tag) {
                    "tr" -> out += collectCells(child)
                    "thead", "tbody", "tfoot" -> collectRows(child, out)
                }
            }
        }

        private fun collectCells(row: Element): List<TableCell> =
            row.children.filterIsInstance<Element>()
                .filter { it.tag == "th" || it.tag == "td" }
                .map { cell ->
                    val text = normalizeInline(inlineOf(cell), singleLine = true)
                    TableCell(
                        text = text,
                        header = cell.tag == "th" || cell.attrs.containsKey("scope"),
                        colSpan = (cell.attrs["colspan"]?.toIntOrNull() ?: 1).coerceIn(1, 99),
                        rowSpan = (cell.attrs["rowspan"]?.toIntOrNull() ?: 1).coerceIn(1, 99),
                    )
                }

        private fun containsTag(element: Element, tag: String): Boolean {
            for (child in element.children.filterIsInstance<Element>()) {
                if (child.tag == tag) return true
                if (containsTag(child, tag)) return true
            }
            return false
        }

        private fun inlineOf(
            element: Element,
            skipLists: Boolean = false,
            skipImageAlt: Boolean = false,
        ): String {
            val out = StringBuilder()
            for (child in element.children) {
                appendInline(child, out, skipLists, skipImageAlt)
            }
            return out.toString()
        }

        private fun rawText(element: Element): String {
            val out = StringBuilder()
            appendRaw(element, out)
            return out.toString()
        }

        private fun appendRaw(element: Element, out: StringBuilder) {
            for (child in element.children) {
                when (child) {
                    is TextNode -> out.append(child.text)
                    is Element -> if (child.tag !in SKIP_TAGS) appendRaw(child, out)
                }
            }
        }

        private fun appendInline(
            node: Any,
            out: StringBuilder,
            skipLists: Boolean = false,
            skipImageAlt: Boolean = false,
        ) {
            when (node) {
                is TextNode -> out.append(node.text)
                is Element -> {
                    if (node.tag in SKIP_TAGS) return
                    if (skipLists && (node.tag == "ul" || node.tag == "ol")) return
                    if (node.tag == "br") {
                        out.append(BR_MARK)
                        return
                    }
                    if (node.tag == "img") {
                        // alt 文本作为图注并入正文；alt 为空不生成噪声。
                        // 标题内有真实文字时不并入装饰图 alt，留空格避免前后文粘连。
                        val alt = if (skipImageAlt) "" else node.attrs["alt"].orEmpty().trim()
                        // 无论有无 alt 都留一个空格占位，避免前后文粘在一起。
                        out.append(if (alt.isEmpty()) " " else alt)
                        return
                    }
                    val blockInside = node.tag in BLOCK_TAGS && node.tag != "br"
                    if (blockInside) out.append(' ')
                    for (child in node.children) appendInline(child, out, skipLists, skipImageAlt)
                    if (blockInside) out.append(' ')
                }
            }
        }

        private fun normalizeInline(text: String, singleLine: Boolean = false): String {
            val pieces = text.split(BR_MARK)
            val cleaned = pieces.map { piece ->
                piece.replace(ASCII_WHITESPACE, " ").trim()
            }.filter { it.isNotEmpty() }
            return if (singleLine) cleaned.joinToString(" ") else cleaned.joinToString("\n")
        }

        private companion object {
            const val BR_MARK = '\u0007'
            val ASCII_WHITESPACE = Regex("[ \\t\\r\\n]+")
        }
    }
}
