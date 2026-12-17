/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 中文数学盲文通道（工作流 A）。
 *
 * 边界：
 * - 本包只做数学公式 → 盲文点位；中文 <mtext> 不自带中文字表，通过可注入的
 *   [ChineseBrailleProvider] 走项目既有 TranslatorService / BrailleSegmenter 链路
 *   （Android 实现在 Activity 层注入，JVM 单测注入假实现）。
 * - 不做公式 OCR、不读图片公式；输入只接受 MathML 文本或受控线性写法。
 * - 表源为 Brailix cn_current（《中国盲文》6 点），纯 Kotlin 常量，运行期不依赖 Python。
 */

package com.linxi.brailleback.math

import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory

/** 一段数学公式的编码结果。 */
data class MathBrailleResult(
    /**
     * U+2800..U+28FF 盲文字符串，空方为 U+2800 字间隔。
     * 展示布局（`block = true`）下，方程组每行、矩阵每行之间是换行符 `\n`。
     */
    val unicode: String,
    /** 每方一个字节的点位掩码；dot1=bit0 … dot8=bit7，与既有 displayDots 契约一致。 */
    val cells: IntArray,
    /** 6 或 8；8 点设备复用同一套 6 点点位，第 7/8 点保持 0。 */
    val dotsPerCell: Int,
)

/**
 * 中文（自然语言）盲文提供者接口。
 *
 * 数学公式里的 `<mtext>`（如 `\text{三角形}`）是自然语言文本，不在数学符号表内；
 * Android 侧用 TranslatorService 桥接实现，JVM 单测用假实现替换，核心编码不碰 Android。
 */
fun interface ChineseBrailleProvider {
    /** 把一段自然语言文本翻成盲文 Unicode 串；不可用时返回空串（调用方按未知字符处理）。 */
    fun translateToUnicode(text: String): String
}

/** 编码入口。 */
object MathBraille {

    /**
     * 编码一段公式。
     *
     * @param input MathML 文本（`<math>…</math>`）或受控线性写法（见 [LinearMathParser]）。
     * @param dotsPerCell 6 或 8；6 点下高位必须为 0，8 点结构预留第 7/8 点。
     * @param chineseProvider `<mtext>` 中文翻译提供者；null 时 mtext 走数学表逐字符回退。
     * @throws IllegalArgumentException 含不支持的 MathML 标签、无表项的字符，或 6 点高位非 0。
     */
    fun encode(
        input: String,
        dotsPerCell: Int = 6,
        chineseProvider: ChineseBrailleProvider? = null,
        /**
         * 展示布局：方程组的每个方程、矩阵的每一行各自成行（`unicode` 里是换行符）。
         * 默认 false —— 文档正文里的行内公式必须留在同一行，不能把一段话劈开。
         */
        block: Boolean = false,
    ): MathBrailleResult {
        require(dotsPerCell == 6 || dotsPerCell == 8) { "dotsPerCell 只支持 6 或 8：$dotsPerCell" }
        val trimmed = input.trim()
        val root: Element = if (trimmed.startsWith("<")) {
            val mathml = MathmlNormalizer.normalize(parseMathml(MathSymbolAliases.normalize(trimmed)))
            normalizeTextNodes(mathml)
            mathml
        } else {
            // 化学式先走化学通道（下标不带符号、大小写与电荷另有口径）；
            // 不是化学式时 [ChemBraille.encode] 返回 null，落回受控线性写法。
            val chem = ChemBraille.encode(trimmed, dotsPerCell)
            if (chem != null) return chem
            // 线性通道先做同义展开，℃ / ″ / µ 这类字符才能进到受控字符集里。
            LinearMathParser.parse(MathSymbolAliases.normalize(trimmed))
        }
        val encoder = MathEncoder(dotsPerCell, chineseProvider, block)
        return encoder.encode(root)
    }

    private fun parseMathml(text: String): Element =
        parseXml(text).documentElement as? Element
            ?: throw IllegalArgumentException("MathML 根节点为空")

    /**
     * 解析 XML，把底层异常换成人话。
     *
     * 粘贴时被截断（少了 `</math>`）、或混进网页里的 `&nbsp;` 实体，都会落到这里；
     * 读屏用户听到的不能是 "org.xml.sax.SAXParseException"，得是一句能听懂的原因。
     * 原始异常挂在 cause 上，排障时在 logcat 里还查得到位置。
     */
    private fun parseXml(text: String): org.w3c.dom.Document {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = false
        factory.isValidating = false
        // 公式来自外部粘贴；关闭 DTD、外部实体与 XInclude。部分 XML 实现不支持
        // 这些特性时会抛异常，忽略即可，不影响普通 MathML 解析。
        runCatching {
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false)
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
            factory.isXIncludeAware = false
        }
        factory.isExpandEntityReferences = false
        val builder = factory.newDocumentBuilder()
        builder.setEntityResolver(org.xml.sax.EntityResolver { _, _ ->
            org.xml.sax.InputSource(StringReader(""))
        })
        return try {
            builder.parse(org.xml.sax.InputSource(StringReader(text)))
        } catch (e: org.xml.sax.SAXException) {
            // SAX 的原话是 "expected: END_TAG {}mfrac (position:END_DOCUMENT null@1:24 in
            // java.io.StringReader@…)"，念给读屏用户听等于没说，只留可操作的那半句；原件挂 cause。
            throw IllegalArgumentException("公式标记不完整或不是合法 XML，检查一下是不是少粘了结尾", e)
        } catch (e: java.io.IOException) {
            throw IllegalArgumentException("公式文本读不出来", e)
        }
    }

    /** 只归一文本节点里的全角/Unicode 变体符号；标签名与属性保持原样。 */
    private fun normalizeTextNodes(node: Node) {
        val children = node.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i) ?: continue
            if (child.nodeType == Node.TEXT_NODE) {
                child.nodeValue = MathFullwidth.normalize(child.nodeValue ?: "")
            } else {
                normalizeTextNodes(child)
            }
        }
    }
}
