/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 老式办公文档的文本提取：Word 97-2003（.doc）、OpenDocument（.odt / 平铺 .fodt）、
 * RTF（.rtf）。三者都是「明眼文字容器」，抽出来的正文照旧交给翻译链路，
 * 与 txt / EPUB 走同一条路。
 *
 * 各自的取字办法：
 * - .doc 是二进制复合文档，格式复杂，硬写等于重造轮子 —— 用 Apache POI 的
 *   HWPF（WordExtractor），这是这份格式唯一成熟的 JVM 实现。
 * - .odt / .fodt 是 zip + XML（content.xml），格式本身公开且简单，用平台自带的
 *   SAX 解析即可；引 ODF Toolkit 会把 xerces 拖进来，在 Android 上反而容易
 *   和平台的 XML 实现打架。
 * - .rtf 是纯文本控制字标记，没有靠谱的 Android 库（Apache Tika 太重、其余
 *   要么只写不读、要么年久失修），这里按 RTF 1.9 的语法做控制字剥离。
 */

package com.linxi.brailleback

import org.apache.poi.hwpf.HWPFDocument
import org.apache.poi.hwpf.extractor.WordExtractor
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.SAXParserFactory

object LegacyTextExtractor {

    /** 走本提取器的后缀。 */
    private val SUPPORTED_EXT = setOf("doc", "odt", "fodt", "rtf")

    /** ODF 的正文固定在这个条目里。 */
    private const val ODF_CONTENT_PATH = "content.xml"

    /** 单个 zip 条目的解压上限，防 zip 炸弹。 */
    private const val MAX_ENTRY_BYTES = 32L * 1024 * 1024

    sealed interface Result {
        data class Success(val text: String) : Result

        sealed interface Failure : Result {
            /** 空文件。 */
            data object EmptyFile : Failure
            /** 容器能打开，但里面没有文字（纯图片、纯表格框线等）。 */
            data object NoText : Failure
            /** 结构坏了、有密码、或不是它声称的格式。 */
            data object Broken : Failure
        }
    }

    fun supports(fileName: String?): Boolean = extensionOf(fileName) in SUPPORTED_EXT

    fun extract(bytes: ByteArray, fileName: String?): Result {
        if (bytes.isEmpty()) return Result.Failure.EmptyFile
        return when (extensionOf(fileName)) {
            "doc" -> fromDoc(bytes)
            "odt" -> fromOdf(bytes, flat = false)
            "fodt" -> fromOdf(bytes, flat = true)
            "rtf" -> fromRtf(bytes)
            else -> Result.Failure.Broken
        }
    }

    private fun extensionOf(fileName: String?): String =
        fileName?.substringAfterLast('.', "")?.lowercase() ?: ""

    // ------------------------------------------------------------------
    // Word 97-2003：交给 POI 的 HWPF
    // ------------------------------------------------------------------

    private fun fromDoc(bytes: ByteArray): Result = try {
        val text = ByteArrayInputStream(bytes).use { input ->
            HWPFDocument(input).use { document ->
                WordExtractor(document).use { it.text }
            }
        }
        succeeded(text)
    } catch (e: Exception) {
        Result.Failure.Broken
    }

    // ------------------------------------------------------------------
    // OpenDocument：zip 里的 content.xml（或平铺的整个 XML）
    // ------------------------------------------------------------------

    private fun fromOdf(bytes: ByteArray, flat: Boolean): Result = try {
        val xml = if (flat) bytes else unzipEntry(bytes, ODF_CONTENT_PATH)
            ?: return Result.Failure.Broken
        succeeded(odfXmlToText(xml))
    } catch (e: Exception) {
        Result.Failure.Broken
    }

    private fun unzipEntry(bytes: ByteArray, wanted: String): ByteArray? {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && entry.name == wanted) {
                    return zip.readBounded(MAX_ENTRY_BYTES)
                }
                entry = zip.nextEntry
            }
        }
        return null
    }

    private fun ZipInputStream.readBounded(limit: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val read = read(buffer)
            if (read <= 0) break
            total += read
            if (total > limit) throw IllegalStateException("zip entry too large")
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    /** 用平台自带的 SAX 解析 ODF 的 content.xml（或平铺的整个文档）。 */
    private fun odfXmlToText(xml: ByteArray): String {
        val handler = OdfHandler()
        val factory = SAXParserFactory.newInstance()
        factory.isNamespaceAware = true
        val parser = factory.newSAXParser()
        parser.parse(ByteArrayInputStream(xml), handler)
        return handler.text()
    }

    /**
     * ODF 正文取字：段落、标题结尾换行，制表与换行元素照原样，表格单元格用制表符分开。
     *
     * 逐段攒文本再输出：content.xml 是缩进过的 XML，元素之间的换行与缩进空格会在
     * 字符回调里出现，不按段落收口就会在每段开头多出空格。
     */
    private class OdfHandler : DefaultHandler() {
        private val result = StringBuilder()
        private val paragraph = StringBuilder()
        private var insideNote = 0

        override fun startElement(
            uri: String?,
            localName: String?,
            qName: String?,
            attributes: Attributes?,
        ) {
            when (name(localName, qName)) {
                "s" -> {
                    // text:s c="3" —— 三个空格；异常值钳到 1..1024，防止超大属性撑爆文本。
                    val count = (attributes?.getValue("c")?.toIntOrNull() ?: 1).coerceIn(1, 1024)
                    repeat(count) { paragraph.append(' ') }
                }
                "tab" -> paragraph.append('\t')
                "line-break" -> paragraph.append('\n')
                "note" -> insideNote++
            }
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            when (name(localName, qName)) {
                "p", "h" -> {
                    result.append(paragraph.trim()).append('\n')
                    paragraph.clear()
                }
                "table-cell" -> paragraph.append('\t')
                "table-row" -> {
                    result.append(paragraph.trim()).append('\n')
                    paragraph.clear()
                }
                "note" -> if (insideNote > 0) insideNote--
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            // 脚注/尾注的正文不该混进正文流。
            if (insideNote > 0) return
            paragraph.appendRange(ch, start, start + length)
        }

        fun text(): String {
            if (paragraph.isNotEmpty()) {
                result.append(paragraph)
                paragraph.clear()
            }
            return normalize(result)
        }

        private fun name(localName: String?, qName: String?): String =
            (localName ?: qName?.substringAfterLast(':')).orEmpty()
    }

    // ------------------------------------------------------------------
    // RTF：控制字剥离
    // ------------------------------------------------------------------

    private fun fromRtf(bytes: ByteArray): Result = succeeded(rtfToText(BrailleFileDecoder.decode(bytes)))

    /** 这些目的地组里的内容是元数据或二进制，不是正文，整组跳过。 */
    private val RTF_SKIP_DESTINATIONS = setOf(
        "fonttbl", "colortbl", "stylesheet", "info", "pict", "object", "objdata",
        "header", "headerl", "headerr", "footer", "footerl", "footerr",
        "footnote", "annotation", "field", "fldinst", "listtable",
        "listoverridetable", "rsidtbl", "generator", "themedata",
        "colorschememapping", "latentstyles", "datastore", "filetbl", "revtbl",
        "pnseclvl", "bkmkstart", "bkmkend", "xmlnstbl", "mmathPr", "nonshppict",
    )

    /** cp1252 的 0x80～0x9F 与 Latin-1 不同，中文 RTF 里常见 \'hh 写这个区。 */
    private val CP1252_HIGH = mapOf(
        0x80 to '\u20AC', 0x82 to '\u201A', 0x83 to '\u0192', 0x84 to '\u201E',
        0x85 to '\u2026', 0x86 to '\u2020', 0x87 to '\u2021', 0x88 to '\u02C6',
        0x89 to '\u2030', 0x8A to '\u0160', 0x8B to '\u2039', 0x8C to '\u0152',
        0x8E to '\u017D', 0x91 to '\u2018', 0x92 to '\u2019', 0x93 to '\u201C',
        0x94 to '\u201D', 0x95 to '\u2022', 0x96 to '\u2013', 0x97 to '\u2014',
        0x98 to '\u02DC', 0x99 to '\u2122', 0x9A to '\u0161', 0x9B to '\u203A',
        0x9C to '\u0153', 0x9E to '\u017E', 0x9F to '\u0178',
    )

    internal fun rtfToText(rtf: String): String {
        val builder = StringBuilder(rtf.length / 2)
        var index = 0
        var depth = 0
        var skipDepth = -1
        var unicodeSkip = 1
        var pendingSkip = 0

        fun emitting(): Boolean = skipDepth < 0

        while (index < rtf.length) {
            val ch = rtf[index]
            when {
                ch == '{' -> {
                    depth++
                    index++
                }
                ch == '}' -> {
                    if (skipDepth >= depth) skipDepth = -1
                    depth--
                    index++
                }
                ch == '\\' -> {
                    index++
                    if (index >= rtf.length) break
                    val next = rtf[index]
                    if (next == '\'') {
                        // \'hh：一个字节
                        val hex = rtf.substring(index + 1, minOf(index + 3, rtf.length))
                        index += 3
                        if (emitting()) {
                            if (pendingSkip > 0) pendingSkip-- else builder.append(decodeByte(hex))
                        }
                    } else if (next.isLetter()) {
                        val wordStart = index
                        while (index < rtf.length && rtf[index].isLetter()) index++
                        val word = rtf.substring(wordStart, index)
                        var param: Int? = null
                        val paramStart = index
                        if (index < rtf.length && (rtf[index] == '-' || rtf[index].isDigit())) {
                            index++
                            while (index < rtf.length && rtf[index].isDigit()) index++
                            param = rtf.substring(paramStart, index).toIntOrNull()
                        }
                        if (index < rtf.length && rtf[index] == ' ') index++
                        if (!emitting()) continue
                        when (word) {
                            "par" -> builder.append('\n')
                            "line" -> builder.append('\n')
                            "tab" -> builder.append('\t')
                            "cell" -> builder.append('\t')
                            "row" -> builder.append('\n')
                            "uc" -> unicodeSkip = param ?: 1
                            "u" -> {
                                val code = param ?: 0
                                builder.append((if (code < 0) code + 65536 else code).toChar())
                                pendingSkip = unicodeSkip
                            }
                            in RTF_SKIP_DESTINATIONS ->
                                // 目的地组：从这一层开始整组跳过，遇到配对的 } 恢复。
                                skipDepth = depth
                        }
                    } else {
                        // 控制符号：\\ \{ \} \* 等
                        index++
                        if (!emitting()) continue
                        when (next) {
                            '\\', '{', '}' -> builder.append(next)
                            '*' -> skipDepth = depth
                            '~' -> builder.append('\u00A0')
                            '-' -> Unit
                            '_' -> builder.append('\u2011')
                            else -> Unit
                        }
                    }
                }
                ch == '\r' || ch == '\n' -> index++
                else -> {
                    index++
                    if (!emitting()) continue
                    if (pendingSkip > 0) {
                        pendingSkip--
                    } else {
                        builder.append(ch)
                    }
                }
            }
        }
        return normalize(builder)
    }

    private fun decodeByte(hex: String): Char {
        val value = hex.toIntOrNull(16) ?: return ' '
        return CP1252_HIGH[value] ?: value.toChar()
    }

    // ------------------------------------------------------------------
    // 收尾
    // ------------------------------------------------------------------

    private fun succeeded(raw: String?): Result {
        val text = normalizeCached(raw.orEmpty())
        return if (text.isBlank()) Result.Failure.NoText else Result.Success(text)
    }

    private fun normalize(builder: StringBuilder): String = normalizeCached(builder.toString())

    private fun normalizeCached(text: String): String =
        text.replace("\r\n", "\n")
            .replace(Regex("[ \\t]+\\n"), "\n")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
}
