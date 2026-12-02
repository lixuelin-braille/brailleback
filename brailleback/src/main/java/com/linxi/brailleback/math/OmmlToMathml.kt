/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * Word OMML（Office Math Markup Language）→ MathML。
 *
 * 只转 MathBraille 已支持的常用结构（分数、上下标、根号、定界符、矩阵、
 * 方程组、重音、上下限），其余节点按子内容展开，保证不丢字、不崩溃。
 * 纯 JVM，无 Android 依赖，可单测。
 */

package com.linxi.brailleback.math

import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory

object OmmlToMathml {

    /** 把一段 OMML（`<m:oMathPara>` / `<m:oMath>` 或裸片段）转成 `<math>`。 */
    fun convert(ommlXml: String): String {
        // Word 的命名空间通常声明在 document.xml 根上，单独抠出来的片段
        // 可能没有 xmlns:m；这里统一包一层，避免解析失败。
        val wrapped = "<ommlRoot $NAMESPACES>$ommlXml</ommlRoot>"
        val root = parse(wrapped)
        val math = elements(root).firstOrNull {
            local(it.tagName) == "oMathPara" || local(it.tagName) == "oMath"
        } ?: root
        val body = when (local(math.tagName)) {
            "oMathPara", "oMath" -> children(math)
            else -> convert(math)
        }
        return "<math>$body</math>"
    }

    private fun parse(text: String): Element {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = false
        factory.isValidating = false
        // docx 里的 XML 来自外部文件，禁用 DTD 与外部实体；部分实现不支持
        // 这些特性时会抛异常，忽略即可，不影响正常解析。
        runCatching {
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false)
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            factory.isXIncludeAware = false
        }
        factory.isExpandEntityReferences = false
        val builder = factory.newDocumentBuilder()
        val doc = builder.parse(org.xml.sax.InputSource(StringReader(text)))
        return doc.documentElement ?: throw IllegalArgumentException("OMML 根节点为空")
    }

    private fun local(name: String): String = name.substringAfter(':')

    private fun elements(parent: Element): List<Element> {
        val out = ArrayList<Element>()
        val nodes = parent.childNodes
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            if (node.nodeType == Node.ELEMENT_NODE) out.add(node as Element)
        }
        return out
    }

    private fun child(parent: Element, name: String): Element? =
        elements(parent).firstOrNull { local(it.tagName) == name }

    /** `<m:begChr m:val="["/>` 这类属性子节点的值。 */
    private fun prop(parent: Element?, name: String): String? =
        parent?.let { child(it, name) }?.let { attr(it, "val") }

    private fun attr(element: Element, name: String): String? {
        val withPrefix = element.getAttribute("m:$name")
        if (withPrefix.isNotEmpty()) return withPrefix
        val bare = element.getAttribute(name)
        return bare.ifEmpty { null }
    }

    private fun children(parent: Element): String =
        elements(parent).joinToString("") { convert(it) }

    private fun convert(element: Element): String = when (val name = local(element.tagName)) {
        in CONTAINERS -> children(element)
        "r" -> runText(element)
        "f" -> fraction(element)
        "sSup", "sSub", "sSubSup" -> scriptNode(name, element)
        "rad" -> radical(element)
        "d" -> delimiter(element)
        "m" -> matrix(element)
        "eqArr" -> equationArray(element)
        "acc", "bar", "groupChr" -> accent(element, name)
        "limLow", "limUpp" -> limit(element, name)
        "func" -> function(element)
        "nary" -> nary(element)
        else -> children(element)
    }

    private fun fraction(element: Element): String =
        "<mfrac>${content(element, "num")}${content(element, "den")}</mfrac>"

    private fun scriptNode(name: String, element: Element): String = when (name) {
        "sSup" -> script("msup", element, "e", "sup")
        "sSub" -> script("msub", element, "e", "sub")
        else -> script("msubsup", element, "e", "sub", "sup")
    }

    private fun radical(element: Element): String {
        val base = content(element, "e")
        val degree = child(element, "deg")
        val hide = prop(child(element, "radPr"), "degHide") in TRUTHY
        return if (degree != null && !hide) {
            "<mroot>$base${children(degree)}</mroot>"
        } else {
            "<msqrt>$base</msqrt>"
        }
    }

    private fun delimiter(element: Element): String {
        val props = child(element, "dPr")
        val begin = prop(props, "begChr") ?: "("
        val end = prop(props, "endChr") ?: ")"
        return buildString {
            append("<mrow>")
            if (begin != ".") append("<mo>${esc(begin)}</mo>")
            append(children(element))
            if (end != ".") append("<mo>${esc(end)}</mo>")
            append("</mrow>")
        }
    }

    private fun accent(element: Element, name: String): String = when (name) {
        "acc" -> over(element, prop(child(element, "accPr"), "chr") ?: "^")
        "bar" -> if (prop(child(element, "barPr"), "pos") == "top") {
            over(element, "¯")
        } else {
            under(element, "¯")
        }
        else -> over(element, prop(child(element, "groupChrPr"), "chr") ?: "⏞")
    }

    private fun limit(element: Element, name: String): String {
        val body = content(element, "e") + content(element, "lim")
        return if (name == "limLow") "<munder>$body</munder>" else "<mover>$body</mover>"
    }

    private fun function(element: Element): String =
        "<mrow>${content(element, "fName")}${content(element, "e")}</mrow>"

    private fun nary(element: Element): String {
        val chr = prop(child(element, "naryPr"), "chr") ?: "∑"
        val sub = child(element, "sub")?.let { children(it) }
        val sup = child(element, "sup")?.let { children(it) }
        val body = content(element, "e")
        return when {
            sub != null && sup != null ->
                "<mrow><munderover><mo>${esc(chr)}</mo>$sub$sup</munderover>$body</mrow>"
            sub != null -> "<mrow><munder><mo>${esc(chr)}</mo>$sub</munder>$body</mrow>"
            sup != null -> "<mrow><mover><mo>${esc(chr)}</mo>$sup</mover>$body</mrow>"
            else -> "<mrow><mo>${esc(chr)}</mo>$body</mrow>"
        }
    }

    private fun content(parent: Element, name: String): String =
        child(parent, name)?.let { children(it) } ?: ""

    private fun over(element: Element, mark: String): String =
        "<mover>${content(element, "e")}<mo>${esc(mark)}</mo></mover>"

    private fun under(element: Element, mark: String): String =
        "<munder>${content(element, "e")}<mo>${esc(mark)}</mo></munder>"

    private fun script(
        mathmlTag: String,
        element: Element,
        baseName: String,
        vararg partNames: String,
    ): String = buildString {
        append("<$mathmlTag>")
        append(child(element, baseName)?.let { children(it) } ?: "")
        for (name in partNames) {
            append(child(element, name)?.let { children(it) } ?: "")
        }
        append("</$mathmlTag>")
    }

    private fun matrix(element: Element): String = buildString {
        append("<mtable>")
        for (row in elements(element).filter { local(it.tagName) == "mr" }) {
            append("<mtr>")
            for (cell in elements(row).filter { local(it.tagName) == "e" }) {
                append("<mtd>")
                append(children(cell))
                append("</mtd>")
            }
            append("</mtr>")
        }
        append("</mtable>")
    }

    private fun equationArray(element: Element): String = buildString {
        append("<mtable>")
        for (cell in elements(element).filter { local(it.tagName) == "e" }) {
            append("<mtr><mtd>")
            append(children(cell))
            append("</mtd></mtr>")
        }
        append("</mtable>")
    }

    /** 取 `<m:r>` 下所有 `<m:t>` 的文字，按字符类切成 MathML 叶子。 */
    private fun runText(run: Element): String {
        val text = StringBuilder()
        fun collect(node: Node) {
            val kids = node.childNodes
            for (i in 0 until kids.length) {
                val kid = kids.item(i)
                if (kid.nodeType == Node.ELEMENT_NODE) {
                    val element = kid as Element
                    if (local(element.tagName) == "t") {
                        text.append(element.textContent ?: "")
                    } else {
                        collect(element)
                    }
                }
            }
        }
        collect(run)
        return tokenize(text.toString())
    }

    private fun tokenize(text: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when {
                ch.isWhitespace() -> i++
                ch.isDigit() -> {
                    val start = i
                    while (i < text.length && (text[i].isDigit() || text[i] == '.')) i++
                    out.append("<mn>").append(esc(text.substring(start, i))).append("</mn>")
                }
                isLetter(ch) -> {
                    val start = i
                    while (i < text.length && isLetter(text[i])) i++
                    out.append("<mi>").append(esc(text.substring(start, i))).append("</mi>")
                }
                ch in OPERATORS -> {
                    out.append("<mo>").append(esc(ch.toString())).append("</mo>")
                    i++
                }
                else -> {
                    val start = i
                    while (i < text.length && isOther(text[i])) i++
                    out.append("<mtext>").append(esc(text.substring(start, i))).append("</mtext>")
                }
            }
        }
        return out.toString()
    }

    private fun isLetter(ch: Char): Boolean =
        ch in 'a'..'z' || ch in 'A'..'Z' || ch in 'α'..'ω' || ch in 'Α'..'Ω'

    /** 不是空白、数字、字母、运算符的字符，整段归入 `mtext`。 */
    private fun isOther(ch: Char): Boolean =
        !ch.isWhitespace() && !ch.isDigit() && !isLetter(ch) && ch !in OPERATORS

    private fun esc(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")

    private val CONTAINERS = setOf(
        "oMathPara", "oMath", "e", "num", "den", "sup", "sub", "deg", "fName",
        "lim", "box", "borderBox", "phant", "mr",
    )

    private val TRUTHY = setOf("1", "on", "true")

    private val OPERATORS = setOf(
        '+', '-', '=', '<', '>', '≤', '≥', '±', '×', '÷', '·',
        '(', ')', '[', ']', '{', '}', '|', ',', ';', '!', '%',
    )

    /** 片段里可能用到的 OOXML 命名空间；多声明不影响解析。 */
    private const val NAMESPACES =
        "xmlns:m=\"http://schemas.openxmlformats.org/officeDocument/2006/math\" " +
            "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\" " +
            "xmlns:w14=\"http://schemas.microsoft.com/office/word/2010/wordml\" " +
            "xmlns:wp=\"http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing\" " +
            "xmlns:wp14=\"http://schemas.microsoft.com/office/word/2010/wordprocessingDrawing\" " +
            "xmlns:wpc=\"http://schemas.microsoft.com/office/word/2010/wordprocessingCanvas\" " +
            "xmlns:mc=\"http://schemas.openxmlformats.org/markup-compatibility/2006\" " +
            "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\" " +
            "xmlns:o=\"urn:schemas-microsoft-com:office:office\" " +
            "xmlns:v=\"urn:schemas-microsoft-com:vml\" " +
            "xmlns:w10=\"urn:schemas-microsoft-com:office:word\""
}
