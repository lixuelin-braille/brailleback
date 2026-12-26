/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 中文盲文音乐通道（MusicXML → 盲文点位，GB/T 16431-2008）。
 *
 * 边界：
 * - 只做已核实的国标点位（5.1.1–5.1.10、5.5.1）；拍号(5.1.6)、调号(5.1.8)、
 *   连线(5.1.9)、音程同度号(5.5.1) 等写法未核清的条款不在本轮范围，见 docs/237。
 * - 输入只接受 MusicXML 文本（score-partwise）；不读 MIDI、不读图片乐谱、不做 OCR。
 * - 不做词谱双行排版，歌词不进来；多声部按 MusicXML 出现顺序串行写。
 */

package com.linxi.brailleback.music

import org.w3c.dom.Element
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory

/** 一段乐谱的编码结果。 */
data class MusicBrailleResult(
    /** U+2800..U+28FF 盲文字符串，空方为 U+2800；折行处是换行符 `\n`。 */
    val unicode: String,
    /** 每方一个字节的点位掩码；dot1=bit0 … dot8=bit7，与既有 displayDots 契约一致。 */
    val cells: IntArray,
    /** 6 或 8；8 点设备复用同一套 6 点点位，第 7/8 点保持 0。 */
    val dotsPerCell: Int,
    /** 跳过的缺音高音符（带小节号说明）；正常乐谱为空。 */
    val skippedNotes: List<String> = emptyList(),
)

/** 编码入口。 */
object MusicBraille {

    /** 每行默认 40 方（与 docs/157「每行 40 方上限」一致）。 */
    const val DEFAULT_CELLS_PER_LINE: Int = 40

    /**
     * 编码一份 MusicXML 乐谱。
     *
     * @param musicXml `<score-partwise>…</score-partwise>` 文本，可带 DOCTYPE。
     * @param dotsPerCell 6 或 8；6 点下高位必须为 0。
     * @param cellsPerLine 每行方数；<=0 表示不折行。一小节被截断时行末补小节未完号 ⠢。
     * @throws IllegalArgumentException 不是 MusicXML 乐谱，或出现七声音级之外的音名。
     */
    fun encode(
        musicXml: String,
        dotsPerCell: Int = 6,
        cellsPerLine: Int = DEFAULT_CELLS_PER_LINE,
    ): MusicBrailleResult {
        require(dotsPerCell == 6 || dotsPerCell == 8) { "dotsPerCell 只支持 6 或 8：$dotsPerCell" }
        val text = musicXml.trim()
        require(text.startsWith("<")) { "音乐通道只接受 MusicXML 文本" }
        val root = parseRoot(text)
        val encoder = MusicEncoder(dotsPerCell, cellsPerLine)
        return encoder.encode(root)
    }

    private fun parseRoot(text: String): Element {
        val root = parseDocument(text).documentElement
            ?: throw IllegalArgumentException("乐谱根节点为空")
        require(localNameOf(root) == "score-partwise" || localNameOf(root) == "score-timewise") {
            "只认 MusicXML 的 score-partwise / score-timewise，当前根节点是 ${localNameOf(root)}"
        }
        return root
    }

    private fun parseDocument(text: String): org.w3c.dom.Document {
        val factory = DocumentBuilderFactory.newInstance()
        // 乐谱 XML 自带 DOCTYPE（musicxml.dtd），联网取 DTD 会把整堂课卡死，直接关掉。
        trySetFeature(factory, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        trySetFeature(factory, "http://xml.org/sax/features/external-general-entities", false)
        trySetFeature(factory, "http://xml.org/sax/features/external-parameter-entities", false)
        factory.isNamespaceAware = false
        factory.isValidating = false
        val builder = factory.newDocumentBuilder()
        return try {
            builder.parse(org.xml.sax.InputSource(StringReader(text)))
        } catch (e: org.xml.sax.SAXException) {
            throw IllegalArgumentException("乐谱标记不完整或不是合法 XML，检查一下是不是少粘了结尾", e)
        } catch (e: java.io.IOException) {
            throw IllegalArgumentException("乐谱文本读不出来", e)
        }
    }

    private fun trySetFeature(factory: DocumentBuilderFactory, name: String, value: Boolean) {
        // 各家解析器支持度不同，设不上就算了：安全上也只影响 DTD 取不取。
        runCatching { factory.setFeature(name, value) }
    }
}
