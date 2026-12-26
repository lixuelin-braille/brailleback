/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 电子书/文档容器文本提取：EPUB（zip + OPF spine）、HTML/XHTML、Markdown、
 * Word（.docx/.docm 的 word/document.xml）。
 * 纯 Kotlin，无 Android 依赖，可在 JVM 单测里跑。
 *
 * 为什么单独一层：阅读器只认识两种东西——盲文点位/ASCII 盲文，和明眼文字。
 * EPUB、DOCX 都是 zip 容器，直接按文本解码会得到一坨二进制；这里先把容器
 * 拆成纯文字，后面的「明眼文字 → 盲文」翻译链路完全复用 txt 那条路。
 */

package com.linxi.brailleback

import com.linxi.brailleback.math.MathBraille
import com.linxi.brailleback.math.OmmlToMathml
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URLDecoder
import java.util.zip.ZipInputStream
import javax.xml.parsers.ParserConfigurationException
import org.xml.sax.SAXException

object EbookTextExtractor {

    /** EPUB 的入口清单，路径固定。 */
    private const val CONTAINER_PATH = "META-INF/container.xml"

    /** DOCX/DOCM 的正文，OOXML 规定的位置。 */
    private const val WORD_DOCUMENT_PATH = "word/document.xml"

    /** DOCX/DOCM 的文件属性，书名在 core.xml 的 <dc:title> 里。 */
    private const val WORD_CORE_PATH = "docProps/core.xml"

    /** 单个 zip 条目的解压上限；一章 XHTML 正常远小于这个值。 */
    private const val MAX_ENTRY_BYTES = 16L * 1024 * 1024

    /** 整本解压上限，防 zip 炸弹。 */
    private const val MAX_TOTAL_BYTES = 128L * 1024 * 1024

    /** 走本提取器而不是直接文本解码的后缀。 */
    private val SUPPORTED_EXT = setOf(
        "epub", "html", "htm", "xhtml", "xht", "shtml", "shtm", "md", "markdown",
        "docx", "docm")

    /** 公式占位符的私有区边界；正文不会出现这两个字符。 */
    internal const val MATH_MARK_OPEN = '\uE000'
    internal const val MATH_MARK_CLOSE = '\uE001'

    /** Word 公式转盲文失败时的原因细分（05-04）：便于报告里说清是解析、编码还是公式本身为空。 */
    enum class FormulaFallbackReason {
        /** OMML 不是合法 XML、根节点为空，或转换阶段抛异常。 */
        OMML_CONVERT_FAILED,
        /** OMML 转出了 MathML，但 MathBraille 编码阶段不支持其中的标签/字符。 */
        MATHML_ENCODE_FAILED,
        /** 转换与编码都没报错，但公式里没有任何可出方的文字（空公式/只含无文字结构）。 */
        EMPTY_FORMULA,
    }

    /**
     * 一条公式退回记录。[detail] 是底层异常消息，供日志排查；
     * [placeholder] 为 true 表示连 `<m:t>` 可见文字都没有，正文里落的是「〔公式〕」占位。
     */
    data class FormulaFallback(
        val reason: FormulaFallbackReason,
        val detail: String? = null,
        val placeholder: Boolean = false,
    )

    /** 单个 OMML 公式转换结果：成功给盲文点位；失败退回可见文字/占位并带原因。 */
    internal data class FormulaConversion(
        val text: String,
        val fallback: FormulaFallback? = null,
    )

    sealed interface Result {
        /**
         * 提取成功，[text] 是明眼文字，交给翻译链路；[structured] 保留同一份结构块。
         * [metadataTitle] 是 EPUB/Word 文件自带的书名（没有就是 null）：
         * 它比正文首行可靠，书架优先用它，找不到才退回原来的首行规则。
         */
        data class Success(
            val text: String,
            val structured: StructuredDocument? = null,
            /** Word 公式退回记录（仅 DOCX 可能非空）；旧调用方不传时为空表。 */
            val formulaFallbacks: List<FormulaFallback> = emptyList(),
            val metadataTitle: String? = null,
        ) : Result

        sealed interface Failure : Result {
            data object EmptyFile : Failure
            data object NotEpub : Failure
            data object NotWord : Failure
            data object NoText : Failure
            data object TooLarge : Failure
        }
    }

    /** 这个文件后缀是否由本提取器处理。 */
    fun supports(fileName: String?): Boolean =
        extensionOf(fileName) in SUPPORTED_EXT

    /**
     * 从容器里取文字。
     *
     * EPUB 按 OPF spine 顺序拼接各章；HTML 与 Markdown 直接转纯文字。
     * 失败原因用类型区分，调用方可以分别给出「文件空 / 不是 EPUB /
     * 只有图片」三种提示，避免一句笼统的「打开失败」。
     */
    fun extract(bytes: ByteArray, fileName: String?): Result {
        if (bytes.isEmpty()) {
            return Result.Failure.EmptyFile
        }
        return when (extensionOf(fileName)) {
            "epub" -> extractEpub(bytes)
            "docx", "docm" -> extractWord(bytes)
            "html", "htm", "xhtml", "xht", "shtml", "shtm" -> {
                val document = HtmlDocumentParser.parse(BrailleFileDecoder.decode(bytes))
                val text = document.render().text
                if (text.isBlank()) Result.Failure.NoText else Result.Success(text, document)
            }
            "md", "markdown" -> {
                val document = MarkdownDocumentParser.parse(BrailleFileDecoder.decode(bytes))
                val text = document.render().text
                if (text.isBlank()) Result.Failure.NoText else Result.Success(text, document)
            }
            else -> {
                // 到这里说明 supports() 判定与 extract() 分派不一致。
                Result.Failure.NotEpub
            }
        }
    }

    private fun extensionOf(fileName: String?): String =
        fileName?.substringAfterLast('.', "")?.lowercase() ?: ""

    /**
     * 从 OPF 或 docProps/core.xml 里取文件自带的书名。
     *
     * 只认标准的 <dc:title>：这是作者自己写进文件的标题，比正文首行可靠。
     * 标签可能有命名空间前缀（dc:title / title），宁可不取也不拿正文猜。
     */
    private fun extractTitle(xml: ByteArray): String? {
        val text = BrailleFileDecoder.decode(xml)
        val raw = TITLE_TAG.find(text)?.groupValues?.get(1) ?: return null
        val plain = decodeEntities(raw.replace(INLINE_TAG, " "))
            .replace(WHITESPACE, " ")
            .trim()
        return plain.takeIf { it.isNotEmpty() }
    }

    // ------------------------------------------------------------------
    // EPUB
    // ------------------------------------------------------------------

    private fun extractEpub(bytes: ByteArray): Result {
        val entries = unzip(bytes) ?: return Result.Failure.TooLarge
        val container = entries[CONTAINER_PATH] ?: return Result.Failure.NotEpub
        val rootPath = parseRootFilePath(container)
            ?: entries.keys.firstOrNull { it.lowercase().endsWith(".opf") }
            ?: return Result.Failure.NotEpub
        val opfBytes = entries[rootPath] ?: return Result.Failure.NotEpub
        val packageDoc = parsePackage(opfBytes, rootPath)
        val chapterPaths = packageDoc.chapterPaths()
        val blocks = ArrayList<DocumentBlock>()
        for (path in chapterPaths) {
            val chapterBytes = entries[path] ?: continue
            val parsed = HtmlDocumentParser.parse(BrailleFileDecoder.decode(chapterBytes))
            if (parsed.blocks.isNotEmpty()) {
                if (blocks.isNotEmpty()) blocks += BreakBlock(BreakKind.SECTION)
                blocks += parsed.blocks
            }
        }
        val document = StructuredDocument(DocumentFormat.EPUB, blocks)
        val text = document.render().text
        val title = extractTitle(opfBytes)
        return if (text.isBlank()) Result.Failure.NoText else Result.Success(text, document, metadataTitle = title)
    }

    /**
     * 流式遍历 zip：只缓存文本条目（container/OPF/NCX/章节 HTML/XHTML/Nav），
     * 图片/字体/音视频等媒体条目直接跳过、不读进内存。
     *
     * 之前把全部条目（含媒体）解压进 Map，带媒体的 EPUB 打开时堆暴涨；这里只保留
     * 正文解析需要的文本。总字节上限与单条上限保留，继续防压缩炸弹。
     */
    private fun unzip(bytes: ByteArray): Map<String, ByteArray>? {
        val result = LinkedHashMap<String, ByteArray>()
        var totalBytes = 0L
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val name = entry.name
                    if (isMediaEntry(name)) {
                        // 媒体条目跳过：不解压、不缓存。
                    } else if (isTextEntry(name)) {
                        val data = readEntry(zip, MAX_TOTAL_BYTES - totalBytes)
                            ?: return null
                        totalBytes += data.size
                        result[name] = data
                    }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        return result
    }

    /** 正文解析需要的文本条目：容器清单、OPF、NCX、章节 HTML/XHTML/Nav。 */
    private fun isTextEntry(name: String): Boolean {
        val n = name.lowercase()
        if (n == "meta-inf/container.xml") return true
        return n.endsWith(".opf") || n.endsWith(".ncx") || n.endsWith(".xhtml") ||
            n.endsWith(".html") || n.endsWith(".htm") || n.endsWith(".xht") ||
            n.endsWith(".shtml") || n.endsWith(".shtm") || n.endsWith(".nav")
    }

    /** 媒体后缀：图片 / 字体 / 音视频，正文链路用不到。 */
    private val MEDIA_EXT = setOf(
        "png", "jpg", "jpeg", "gif", "svg", "webp", "bmp", "ico", "icns",
        "mp3", "mp4", "ogg", "wav", "webm", "aac", "flac", "midi", "mid",
        "woff", "woff2", "ttf", "otf", "eot",
    )

    private fun isMediaEntry(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase() in MEDIA_EXT

    /** 读一个 zip 条目；单条或剩余总量超限都返回 null。 */
    private fun readEntry(zip: ZipInputStream, remainingBytes: Long): ByteArray? {
        val buffer = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        var entryBytes = 0L
        var read = zip.read(chunk)
        while (read > 0) {
            entryBytes += read
            if (entryBytes > MAX_ENTRY_BYTES || entryBytes > remainingBytes) {
                return null
            }
            buffer.write(chunk, 0, read)
            read = zip.read(chunk)
        }
        return buffer.toByteArray()
    }

    // ------------------------------------------------------------------
    // Word（.docx / .docm）
    // ------------------------------------------------------------------

    /**
     * DOCX 是 OOXML zip，正文全在 `word/document.xml`。
     *
     * 只取正文：页眉页脚、脚注、批注、图片里的文字都不在 document.xml，
     * 也就不还原——阅读器要的是可读的连续文字，不是版式。
     */
    private fun extractWord(bytes: ByteArray): Result {
        if (!looksLikeZip(bytes)) {
            return Result.Failure.NotWord
        }
        return when (val entry = readNamedEntry(bytes, WORD_DOCUMENT_PATH)) {
            EntryRead.Missing -> Result.Failure.NotWord
            EntryRead.TooLarge -> Result.Failure.TooLarge
            is EntryRead.Data -> {
                val stylesXml = (readNamedEntry(bytes, "word/styles.xml") as? EntryRead.Data)
                    ?.bytes?.let { BrailleFileDecoder.decode(it) }
                val numberingXml = (readNamedEntry(bytes, "word/numbering.xml") as? EntryRead.Data)
                    ?.bytes?.let { BrailleFileDecoder.decode(it) }
                val fallbacks = ArrayList<FormulaFallback>()
                val document = WordDocumentParser.parse(
                    BrailleFileDecoder.decode(entry.bytes), stylesXml,
                    formulaToBraille = { omml ->
                        val converted = formulaToBrailleDetailed(omml)
                        converted.fallback?.let { fallbacks.add(it) }
                        converted.text
                    },
                    numberingXml = numberingXml,
                )
                val text = document.render().text
                val title = readNamedEntry(bytes, WORD_CORE_PATH)
                    .let { it as? EntryRead.Data }
                    ?.let { extractTitle(it.bytes) }
                if (text.isBlank()) {
                    Result.Failure.NoText
                } else {
                    Result.Success(
                        text = text,
                        structured = document,
                        formulaFallbacks = fallbacks,
                        metadataTitle = title,
                    )
                }
            }
        }
    }

    /** DOCX 本来就是 zip；不是 zip 的多半是旧版 .doc 改了后缀，或文件损坏。 */
    private fun looksLikeZip(bytes: ByteArray): Boolean =
        bytes.size >= 2 &&
            bytes[0] == 'P'.code.toByte() &&
            bytes[1] == 'K'.code.toByte()

    private sealed interface EntryRead {
        class Data(val bytes: ByteArray) : EntryRead
        data object Missing : EntryRead
        data object TooLarge : EntryRead
    }

    /** 只解压指定条目，避免把 DOCX 里的图片全读进内存。 */
    private fun readNamedEntry(bytes: ByteArray, wantedPath: String): EntryRead {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (!entry.isDirectory &&
                    entry.name.equals(wantedPath, ignoreCase = true)
                ) {
                    val data = readEntry(zip, MAX_ENTRY_BYTES)
                        ?: return EntryRead.TooLarge
                    return EntryRead.Data(data)
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        return EntryRead.Missing
    }

    /**
     * OMML → MathML → 盲文；转不了就退回公式里的可见文字，不静默丢内容。
     * 兼容旧回调签名，详细结果走 [formulaToBrailleDetailed]。
     */
    internal fun formulaToBraille(omml: String): String = formulaToBrailleDetailed(omml).text

    /**
     * 带原因细分的公式转换：解析失败 / MathML 编码失败 / 公式本身无内容 分开记，
     * 避免所有失败最后只剩同一个「〔公式〕」占位，排障时分不清卡在哪一步。
     */
    internal fun formulaToBrailleDetailed(omml: String): FormulaConversion {
        val visible = visibleMathTextOrNull(omml)
        var convertError: String? = null
        val mathml = try {
            OmmlToMathml.convert(omml)
        } catch (e: SAXException) {
            convertError = e.message; null
        } catch (e: IOException) {
            convertError = e.message; null
        } catch (e: ParserConfigurationException) {
            convertError = e.message; null
        } catch (e: IllegalArgumentException) {
            convertError = e.message; null
        }
        if (mathml == null) {
            return fallback(visible, FormulaFallbackReason.OMML_CONVERT_FAILED, convertError)
        }
        if (isBlankMathml(mathml)) {
            return fallback(visible, FormulaFallbackReason.EMPTY_FORMULA, null)
        }
        var encodeError: String? = null
        val unicode = try {
            MathBraille.encode(mathml).unicode
        } catch (e: IllegalArgumentException) {
            encodeError = e.message; null
        } catch (e: ParserConfigurationException) {
            encodeError = e.message; null
        } catch (e: SAXException) {
            encodeError = e.message; null
        } catch (e: IOException) {
            encodeError = e.message; null
        }
        if (unicode == null) {
            return fallback(visible, FormulaFallbackReason.MATHML_ENCODE_FAILED, encodeError)
        }
        if (unicode.isBlank()) {
            return fallback(visible, FormulaFallbackReason.EMPTY_FORMULA, null)
        }
        return FormulaConversion(unicode)
    }

    private fun fallback(
        visible: String?,
        reason: FormulaFallbackReason,
        detail: String?,
    ): FormulaConversion {
        val placeholder = visible == null
        return FormulaConversion(
            text = visible ?: FORMULA_PLACEHOLDER,
            fallback = FormulaFallback(reason, detail, placeholder),
        )
    }

    private fun isBlankMathml(mathml: String): Boolean =
        mathml.replace(Regex("""\s+"""), "").let { it == "<math></math>" || it == "<math/>" }

    private fun visibleMathTextOrNull(omml: String): String? {
        val pieces = MATH_TEXT.findAll(omml)
            .map { decodeEntities(it.groupValues[1]) }
            .joinToString("")
            .trim()
        return pieces.ifEmpty { null }
    }

    internal const val FORMULA_PLACEHOLDER = "〔公式〕"

    private val MATH_TEXT = Regex(
        """<m:t(?:\s[^>]*)?>(.*?)</m:t>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )

    /** container.xml 里的第一个 rootfile full-path。 */
    private fun parseRootFilePath(container: ByteArray): String? {
        val text = BrailleFileDecoder.decode(container)
        val rootFileTag = ROOTFILE_TAG.find(text)?.value ?: return null
        return attribute(rootFileTag, "full-path")?.takeIf { it.isNotBlank() }
    }

    /** OPF 清单与 spine 的中间结果。 */
    private class PackageDoc(
        private val items: Map<String, Item>,
        private val spineIds: List<String>
    ) {
        class Item(val path: String, val mediaType: String) {
            val isHtml: Boolean
                get() = mediaType == "application/xhtml+xml" ||
                    mediaType == "text/html" ||
                    path.endsWith(".xhtml") || path.endsWith(".html") ||
                    path.endsWith(".htm")
        }

        /** spine 优先；spine 为空时退回清单里所有 HTML 条目。 */
        fun chapterPaths(): List<String> {
            if (spineIds.isNotEmpty()) {
                return spineIds.mapNotNull { items[it] }.filter { it.isHtml }.map { it.path }
            }
            return items.values.filter { it.isHtml }.map { it.path }
        }
    }

    private fun parsePackage(opf: ByteArray, rootPath: String): PackageDoc {
        val text = BrailleFileDecoder.decode(opf)
        val baseDir = rootPath.substringBeforeLast('/', "")
        val manifestItems = LinkedHashMap<String, PackageDoc.Item>()
        for (match in ITEM_TAG.findAll(text)) {
            val tag = match.value
            val id = attribute(tag, "id")
            val href = attribute(tag, "href")
            if (id.isNullOrBlank() || href.isNullOrBlank()) {
                continue
            }
            manifestItems[id] = PackageDoc.Item(
                path = resolvePath(baseDir, href),
                mediaType = (attribute(tag, "media-type") ?: "").lowercase(),
            )
        }
        val spine = ArrayList<String>()
        for (match in ITEMREF_TAG.findAll(text)) {
            val idRef = attribute(match.value, "idref")
            if (!idRef.isNullOrBlank()) {
                spine.add(idRef)
            }
        }
        return PackageDoc(manifestItems, spine)
    }

    /** 从标签文本里取属性值，单双引号都认。 */
    private fun attribute(tag: String, name: String): String? {
        val match = Regex(
            """\b${Regex.escape(name)}\s*=\s*(?:"([^"]*)"|'([^']*)')""")
            .find(tag) ?: return null
        return match.groupValues[1].ifEmpty { match.groupValues[2] }
    }

    private val ROOTFILE_TAG = Regex("""<[\w:]*rootfile\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val ITEM_TAG = Regex("""<[\w:]*item\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val ITEMREF_TAG = Regex("""<[\w:]*itemref\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val TITLE_TAG = Regex(
        """<(?:dc:)?title(?:\s[^>]*)?>(.*?)</(?:dc:)?title>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val INLINE_TAG = Regex("""<[^>]+>""")
    private val WHITESPACE = Regex("""\s+""")

    /**
     * 把 OPF 里的相对 href 解析成 zip 内的绝对路径。
     *
     * 处理 `../`、`./`、百分号转义与 `#fragment`；不处理指向其它协议的情况
     * （EPUB 规范禁止外部资源）。
     */
    private fun resolvePath(baseDir: String, href: String): String {
        val withoutFragment = href.substringBefore('#')
        val decoded = runCatching { URLDecoder.decode(withoutFragment, "UTF-8") }
            .getOrDefault(withoutFragment)
        val raw = if (decoded.startsWith("/")) {
            decoded.trimStart('/')
        } else if (baseDir.isEmpty()) {
            decoded
        } else {
            "$baseDir/$decoded"
        }
        val segments = ArrayList<String>()
        for (segment in raw.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (segments.isNotEmpty()) {
                    segments.removeAt(segments.size - 1)
                }
                else -> segments.add(segment)
            }
        }
        return segments.joinToString("/")
    }

    // ------------------------------------------------------------------
    // HTML → 纯文字
    // ------------------------------------------------------------------

    /**
     * 兼容旧调用：HTML / XHTML 仍可只取明眼文字；结构化解析在
     * [HtmlDocumentParser] 中完成，公式占位与盲文转换保持同一套行为。
     */
    internal fun htmlToText(html: String): String =
        HtmlDocumentParser.parse(html).render().text

    /** MathML → 盲文；转不了就退回公式里的可见文字，不静默丢内容。 */
    internal fun mathmlToBraille(mathml: String): String = try {
        MathBraille.encode(mathml).unicode
    } catch (_: Exception) {
        val visible = ANY_TAG.replace(mathml, "")
        decodeEntities(visible).trim().ifEmpty { "〔公式〕" }
    }

    private val ANY_TAG = Regex("<[^>]+>")

    /**
     * 实体解码：先数字实体，再具名实体。具名表覆盖中文电子书 / 中文排版
     * 最常见的标点与数学符号；表外的具名实体原样保留，交给后续链路。
     */
    internal fun decodeEntities(source: String): String {
        var text = source
        text = NUMERIC_ENTITY.replace(text) { match ->
            val isHex = match.groupValues[1].isNotEmpty()
            val code = runCatching {
                if (isHex) {
                    match.groupValues[2].toInt(16)
                } else {
                    match.groupValues[2].toInt()
                }
            }.getOrNull()
            if (code != null && code in MIN_CODE_POINT..MAX_CODE_POINT) {
                String(Character.toChars(code))
            } else {
                match.value
            }
        }
        text = NAMED_ENTITY.replace(text) { match ->
            NAMED_ENTITIES[match.groupValues[1]] ?: match.value
        }
        text = text.replace("&nbsp;", "\u00A0")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&amp;", "&")
        return text
    }

    private val NUMERIC_ENTITY = Regex("&#(x?)([0-9a-fA-F]+);")
    private val NAMED_ENTITY = Regex("&([a-zA-Z][a-zA-Z0-9]+);")

    /** 常用中文排版 / 数学符号具名实体；HTML 实体名大小写敏感，按原名查表。 */
    private val NAMED_ENTITIES = mapOf(
        "nbsp" to "\u00A0", "lt" to "<", "gt" to ">", "quot" to "\"",
        "apos" to "'", "amp" to "&",
        "mdash" to "—", "ndash" to "–",
        "ldquo" to "“", "rdquo" to "”", "lsquo" to "‘", "rsquo" to "’",
        "hellip" to "…", "times" to "×", "divide" to "÷", "sect" to "§",
        "bull" to "•", "middot" to "·", "deg" to "°", "plusmn" to "±",
        "laquo" to "«", "raquo" to "»", "copy" to "©", "reg" to "®",
        "trade" to "™", "cent" to "¢", "pound" to "£", "yen" to "¥",
        "euro" to "€", "micro" to "µ", "para" to "¶", "curren" to "¤",
        "brvbar" to "¦", "dagger" to "†", "Dagger" to "‡",
    )

    private const val MIN_CODE_POINT = 1
    private const val MAX_CODE_POINT = 0x10FFFF
}
