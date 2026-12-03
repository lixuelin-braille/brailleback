/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 幻灯片的文本提取：PowerPoint 97-2003（.ppt / .pps）与新格式
 * （.pptx / .ppsx）。取的是每页文字框里的文字和备注，图片与排版一概不管 ——
 * 盲文阅读器要的只是「这一页讲了什么」。
 *
 * 两种容器的取字办法：
 * - 二进制 .ppt 是 OLE 复合文档，结构不适合手写，用 POI scratchpad 里的
 *   HSLF（项目里为了 .doc 已经引了这个依赖，不新增包体）。
 * - .pptx 是 zip + XML，每页一个 ppt/slides/slideN.xml，正文在 <a:t> 里；
 *   和 .odt 一样走平台自带的解压与正则，不引 poi-ooxml（那是 xmlbeans，
 *   包体和内存都不划算）。
 */

package com.linxi.brailleback

import org.apache.poi.hslf.usermodel.HSLFSlideShow
import org.apache.poi.hslf.usermodel.HSLFTextParagraph
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

object SlideTextExtractor {

    /** 二进制格式：OLE 复合文档。 */
    private val BINARY_EXT = setOf("ppt", "pps")

    /** zip + XML 的新格式。 */
    private val OOXML_EXT = setOf("pptx", "ppsx")

    /** 单个 zip 条目的解压上限，防 zip 炸弹。 */
    private const val MAX_ENTRY_BYTES = 32L * 1024 * 1024

    /** 单本解出来的文字上限：幻灯片是给人看的，超了多半是文件不对。 */
    private const val MAX_TOTAL_CHARS = 8 * 1024 * 1024

    sealed interface Result {
        data class Success(val text: String) : Result

        sealed interface Failure : Result {
            /** 空文件。 */
            data object EmptyFile : Failure
            /** 能打开，但一页文字都没有（纯图片幻灯片）。 */
            data object NoText : Failure
            /** 结构坏了、有密码、或不是它声称的格式。 */
            data object Broken : Failure
        }
    }

    fun supports(fileName: String?): Boolean {
        val ext = extensionOf(fileName)
        return ext in BINARY_EXT || ext in OOXML_EXT
    }

    fun extract(bytes: ByteArray, fileName: String?): Result {
        if (bytes.isEmpty()) return Result.Failure.EmptyFile
        val ext = extensionOf(fileName)
        val text = when {
            ext in BINARY_EXT -> fromBinary(bytes)
            ext in OOXML_EXT -> fromOoxml(bytes)
            else -> null
        } ?: return Result.Failure.Broken
        return if (text.isBlank()) Result.Failure.NoText else Result.Success(text)
    }

    private fun extensionOf(fileName: String?): String =
        fileName?.substringAfterLast('.', "")?.lowercase() ?: ""

    // ------------------------------------------------------------------
    // PowerPoint 97-2003：POI HSLF
    // ------------------------------------------------------------------

    private fun fromBinary(bytes: ByteArray): String? = try {
        ByteArrayInputStream(bytes).use { input ->
            HSLFSlideShow(input).use { show ->
                val out = StringBuilder()
                show.slides.forEachIndexed { index, slide ->
                    val page = StringBuilder()
                    appendParagraphs(page, slide.textParagraphs)
                    // 备注页就是「演讲稿」：讲座类 PPT 的干货常在这里。
                    slide.notes?.let { appendParagraphs(page, it.textParagraphs) }
                    if (page.isNotBlank() && out.length < MAX_TOTAL_CHARS) {
                        out.append("第 ").append(index + 1).append(" 页\n").append(page).append('\n')
                    }
                }
                out.toString()
            }
        }
    } catch (e: Exception) {
        null
    }

    /**
     * HSLF 的段落是「一组段落 = 一个文字框」，单段没有取字方法，
     * 只能整组交给静态方法 getText 拼，再按 \r 拆行。
     */
    private fun appendParagraphs(
        out: StringBuilder,
        groups: List<List<HSLFTextParagraph>>,
    ) {
        groups.forEach { group ->
            val block = HSLFTextParagraph.getText(group)
            if (block.isNullOrBlank()) return@forEach
            block.split('\r', '\n').forEach { raw ->
                val line = raw.trim()
                if (line.isNotEmpty()) out.append(line).append('\n')
            }
        }
    }
    // ------------------------------------------------------------------
    // .pptx / .ppsx：zip 里的 slideN.xml
    // ------------------------------------------------------------------

    private fun fromOoxml(bytes: ByteArray): String? = try {
        val entries = readEntries(bytes)
        val slides = entries.first
        val notes = entries.second
        val out = StringBuilder()
        slides.entries.sortedBy { it.key }.forEach { (index, data) ->
            val page = StringBuilder(ooxmlToText(data))
            notes[index]?.let { noteBytes ->
                val note = ooxmlToText(noteBytes).trim()
                if (note.isNotEmpty()) {
                    if (page.isNotEmpty() && !page.endsWith("\n")) page.append('\n')
                    page.append("备注：").append('\n').append(note).append('\n')
                }
            }
            if (page.isNotBlank() && out.length < MAX_TOTAL_CHARS) {
                out.append("第 ").append(index).append(" 页\n").append(page).append('\n')
            }
        }
        out.toString()
    } catch (e: Exception) {
        null
    }

    /** `ppt/slides/slide3.xml` → 3；母版、版式不算。 */
    private fun slideIndexOf(name: String): Int? =
        SLIDE_PATH.find(name)?.groupValues?.get(1)?.toIntOrNull()

    private fun notesIndexOf(name: String): Int? =
        NOTES_PATH.find(name)?.groupValues?.get(1)?.toIntOrNull()

    private val SLIDE_PATH = Regex("^ppt/slides/slide(\\d+)\\.xml$")
    private val NOTES_PATH = Regex("^ppt/notesSlides/notesSlide(\\d+)\\.xml$")

    /**
     * 只留幻灯片 XML 与备注 XML，别的条目（媒体、主题）读进来就是浪费内存。
     * 返回「页码 → 字节」的两张表；页码用文件名里的数字，不解 XML 里的关系表。
     */
    private fun readEntries(bytes: ByteArray): Pair<Map<Int, ByteArray>, Map<Int, ByteArray>> {
        val slides = HashMap<Int, ByteArray>()
        val notes = HashMap<Int, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var entry = zip.nextEntry
            var total = 0L
            while (entry != null) {
                val name = entry.name
                if (!entry.isDirectory) {
                    val index = slideIndexOf(name) ?: notesIndexOf(name)
                    if (index != null) {
                        val data = zip.readEntryBytes()
                        total += data.size
                        if (total <= MAX_ENTRY_BYTES * 4) {
                            if (SLIDE_PATH.matches(name)) slides[index] = data else notes[index] = data
                        }
                    }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        return slides to notes
    }

    private fun ZipInputStream.readEntryBytes(): ByteArray {
        val buffer = java.io.ByteArrayOutputStream()
        val chunk = ByteArray(16 * 1024)
        var read = 0L
        while (true) {
            val n = read(chunk)
            if (n <= 0) break
            read += n
            if (read > MAX_ENTRY_BYTES) break
            buffer.write(chunk, 0, n)
        }
        return buffer.toByteArray()
    }

    private val PARAGRAPH = Regex("<a:p\\b.*?</a:p>", RegexOption.DOT_MATCHES_ALL)
    private val RUN_TEXT = Regex("<a:t\\b[^>]*>(.*?)</a:t>", RegexOption.DOT_MATCHES_ALL)
    private val LINE_BREAK = Regex("<a:br\\s*/?>")
    private val ENTITY = Regex("&(#x?[0-9a-fA-F]+|amp|lt|gt|quot|apos);")

    /** 一页幻灯片 XML → 逐段文字。段落里的多个 <a:t> 是一次排版的断行，直接接上。 */
    private fun ooxmlToText(xml: ByteArray): String {
        val source = String(xml, Charsets.UTF_8)
        val out = StringBuilder()
        for (paragraph in PARAGRAPH.findAll(source)) {
            var body = paragraph.value
            body = LINE_BREAK.replace(body, "\n")
            val line = RUN_TEXT.findAll(body)
                .joinToString("") { unescape(it.groupValues[1]) }
                .trim()
            if (line.isNotEmpty()) out.append(line).append('\n')
        }
        return out.toString()
    }

    private fun unescape(text: String): String = ENTITY.replace(text) { match ->
        val token = match.groupValues[1]
        when {
            token == "amp" -> "&"
            token == "lt" -> "<"
            token == "gt" -> ">"
            token == "quot" -> "\""
            token == "apos" -> "'"
            token.startsWith("#x") -> token.drop(2).toIntOrNull(16)
                ?.let { String(Character.toChars(it)) } ?: match.value
            token.startsWith("#") -> token.drop(1).toIntOrNull()
                ?.let { String(Character.toChars(it)) } ?: match.value
            else -> match.value
        }
    }
}
