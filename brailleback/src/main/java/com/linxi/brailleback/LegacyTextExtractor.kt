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
import java.io.ByteArrayInputStream
import java.nio.charset.Charset
import java.util.zip.ZipInputStream

object LegacyTextExtractor {

    /** 走本提取器的后缀。 */
    private val SUPPORTED_EXT = setOf("doc", "odt", "fodt", "rtf")

    /** ODF 的正文固定在这个条目里。 */
    private const val ODF_CONTENT_PATH = "content.xml"

    /** ODF 的样式表条目（可选）。 */
    private const val ODF_STYLES_PATH = "styles.xml"

    /** 单个 zip 条目的解压上限，防 zip 炸弹。 */
    private const val MAX_ENTRY_BYTES = 32L * 1024 * 1024

    sealed interface Result {
        data class Success(
            val text: String,
            val structured: StructuredDocument? = null,
        ) : Result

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
        val contentBytes = if (flat) bytes else unzipEntry(bytes, ODF_CONTENT_PATH)
            ?: return Result.Failure.Broken
        val stylesXml = if (flat) null else unzipEntry(bytes, ODF_STYLES_PATH)
            ?.let { BrailleFileDecoder.decode(it) }
        val contentXml = BrailleFileDecoder.decode(contentBytes)
        val document = OdtDocumentParser.parse(contentXml, stylesXml)
        val text = document.render().text
        if (text.isBlank()) Result.Failure.NoText else Result.Success(text, document)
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
        val pendingBytes = java.io.ByteArrayOutputStream()
        var index = 0
        var depth = 0
        var skipDepth = -1
        var unicodeSkip = 1
        var pendingSkip = 0
        var codepage = 1252

        fun emitting(): Boolean = skipDepth < 0

        /** 连续 \'hh 字节攒够后按文档代码页重组解码；非 CJK 保持 CP1252 逐字节。 */
        fun flushPending() {
            if (pendingBytes.size() == 0) return
            builder.append(decodeBytes(pendingBytes.toByteArray(), codepage))
            pendingBytes.reset()
        }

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
                        // \'hh：一个字节；连续的字节先攒起来，遇到别的正文再按代码页重组。
                        val hex = rtf.substring(index + 1, minOf(index + 3, rtf.length))
                        index += 3
                        if (emitting()) {
                            if (pendingSkip > 0) {
                                pendingSkip--
                            } else {
                                pendingBytes.write(hex.toIntOrNull(16) ?: 0)
                            }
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
                        flushPending()
                        when (word) {
                            "par" -> builder.append('\n')
                            "line" -> builder.append('\n')
                            "tab" -> builder.append('\t')
                            "cell" -> builder.append('\t')
                            "row" -> builder.append('\n')
                            "uc" -> unicodeSkip = param ?: 1
                            "ansicpg" -> codepage = param ?: 1252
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
                        flushPending()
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
                    flushPending()
                    if (pendingSkip > 0) {
                        pendingSkip--
                    } else {
                        builder.append(ch)
                    }
                }
            }
        }
        flushPending()
        return normalize(builder)
    }

    /**
     * 按文档代码页重组 \'hh 字节：936 GBK / 950 Big5 / 932 Shift_JIS / 949 EUC-KR；
     * 其余（含 1252）保持 CP1252 逐字节解码。多字节解码失败再退回 CP1252。
     */
    private fun decodeBytes(bytes: ByteArray, codepage: Int): String {
        val charset = when (codepage) {
            936 -> runCatching { Charset.forName("GBK") }.getOrNull()
            950 -> runCatching { Charset.forName("Big5") }.getOrNull()
            932 -> runCatching { Charset.forName("Shift_JIS") }.getOrNull()
            949 -> runCatching { Charset.forName("EUC-KR") }.getOrNull()
            else -> null
        }
        if (charset != null) {
            runCatching { return String(bytes, charset) }
        }
        return bytes.map { decodeByte(it.toInt() and 0xFF) }.joinToString("")
    }

    private fun decodeByte(hex: String): Char {
        val value = hex.toIntOrNull(16) ?: return ' '
        return decodeByte(value)
    }

    private fun decodeByte(value: Int): Char =
        CP1252_HIGH[value] ?: value.toChar()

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
