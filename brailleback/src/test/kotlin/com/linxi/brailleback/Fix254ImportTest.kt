/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 254 审查 02 分区（文档导入、解码与翻译缓存）边界单测：
 * 编码码表、HTML 实体、Markdown 行内、Word 编号、CRLF 归一、缓存 key 指纹、
 * HTML alt、RTF 中文重组、PDF 数字收尾断段、EPUB 媒体跳过。
 * 纯 JVM，无 Android 依赖。
 */

package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class Fix254ImportTest {

    // ------------------------------------------------------------------ 02-01 编码码表

    @Test
    fun `mobi encoding code page maps to charset`() {
        assertEquals(StandardCharsets.UTF_8, MobiTextExtractor.encodingCharset(65001))
        assertEquals("GBK", MobiTextExtractor.encodingCharset(936).name())
        assertEquals("Big5", MobiTextExtractor.encodingCharset(950).name())
        assertEquals("Shift_JIS", MobiTextExtractor.encodingCharset(932).name())
        assertEquals("EUC-KR", MobiTextExtractor.encodingCharset(949).name())
        // 未知编号与 1252 都按 windows-1252 兜底。
        assertEquals("windows-1252", MobiTextExtractor.encodingCharset(1252).name())
        assertEquals("windows-1252", MobiTextExtractor.encodingCharset(0).name())
        assertEquals("windows-1252", MobiTextExtractor.encodingCharset(-1).name())
    }

    // ------------------------------------------------------------------ 02-05 HTML 实体

    @Test
    fun `common typographic named entities are decoded`() {
        val text = EbookTextExtractor.decodeEntities(
            "&mdash; &ndash; &ldquo; &rdquo; &lsquo; &rsquo; &hellip; " +
                "&times; &divide; &sect; &bull; &middot; &deg; &plusmn;"
        )
        assertTrue(text.contains("—"))
        assertTrue(text.contains("–"))
        assertTrue(text.contains("“"))
        assertTrue(text.contains("”"))
        assertTrue(text.contains("‘"))
        assertTrue(text.contains("’"))
        assertTrue(text.contains("…"))
        assertTrue(text.contains("×"))
        assertTrue(text.contains("÷"))
        assertTrue(text.contains("§"))
        assertTrue(text.contains("•"))
        assertTrue(text.contains("·"))
        assertTrue(text.contains("°"))
        assertTrue(text.contains("±"))
        // 表外具名实体原样保留，不乱吃字符。
        assertEquals("&foobar;", EbookTextExtractor.decodeEntities("&foobar;"))
    }

    // ------------------------------------------------------------------ 02-06 Markdown 行内

    @Test
    fun `markdown inline markup is stripped keeping visible text`() {
        val source = "**粗体**和*斜体*与`代码`和[链接文字](http://example.com)和~~删除~~" +
            "以及![图注](pic.png)"
        val doc = MarkdownDocumentParser.parse("第一段 $source")
        val paragraph = doc.blocks.filterIsInstance<ParagraphBlock>().single()
        val text = paragraph.text
        assertTrue(text.contains("粗体"))
        assertTrue(text.contains("斜体"))
        assertTrue(text.contains("代码"))
        assertTrue(text.contains("链接文字"))
        assertTrue(text.contains("删除"))
        assertTrue(text.contains("图注"))
        assertFalse(text.contains("**"))
        assertFalse(text.contains("]("))
        assertFalse(text.contains("~~"))
        assertFalse(text.contains("!["))
    }

    @Test
    fun `markdown code fence keeps raw inline markers`() {
        val doc = MarkdownDocumentParser.parse("```\n**not bold** `code`\n```")
        val code = doc.blocks.filterIsInstance<CodeBlock>().single()
        assertTrue(code.text.contains("**not bold**"))
    }

    // ------------------------------------------------------------------ 02-04 Word 有序列表编号

    @Test
    fun `word ordered list numbers increment from numbering xml`() {
        val numbering = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:numbering xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:num w:numId="1"><w:abstractNumId w:val="0"/></w:num>
              <w:abstractNum w:abstractNumId="0">
                <w:lvl w:ilvl="0">
                  <w:start w:val="1"/>
                  <w:numFmt w:val="decimal"/>
                  <w:lvlText w:val="%1."/>
                </w:lvl>
              </w:abstractNum>
            </w:numbering>
        """.trimIndent()
        val body = """
            <w:p><w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr></w:pPr>
              <w:r><w:t>第一项</w:t></w:r></w:p>
            <w:p><w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr></w:pPr>
              <w:r><w:t>第二项</w:t></w:r></w:p>
            <w:p><w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr></w:pPr>
              <w:r><w:t>第三项</w:t></w:r></w:p>
        """.trimIndent()
        val document = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>$body<w:sectPr/></w:body>
            </w:document>
        """.trimIndent()

        val doc = WordDocumentParser.parse(document, null, { "公式" }, numberingXml = numbering)
        val items = doc.blocks.filterIsInstance<ListItemBlock>()
        assertEquals(listOf("第一项", "第二项", "第三项"), items.map { it.text })
        assertEquals(listOf("1.", "2.", "3."), items.map { it.marker })
        assertTrue(items.all { it.ordered })
        // 渲染后的正文带递增序号，而不是统一的 1.
        val rendered = doc.render().text
        assertTrue(rendered.contains("1. 第一项"))
        assertTrue(rendered.contains("2. 第二项"))
        assertTrue(rendered.contains("3. 第三项"))
    }

    @Test
    fun `word list without numbering falls back to incrementing markers`() {
        val body = """
            <w:p><w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr></w:pPr>
              <w:r><w:t>条目甲</w:t></w:r></w:p>
            <w:p><w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr></w:pPr>
              <w:r><w:t>条目乙</w:t></w:r></w:p>
        """.trimIndent()
        val document = """
            <?xml version="1.0" encoding="UTF-8"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>$body<w:sectPr/></w:body>
            </w:document>
        """.trimIndent()
        val doc = WordDocumentParser.parse(document, null, { "公式" })
        val items = doc.blocks.filterIsInstance<ListItemBlock>()
        assertEquals(listOf("1.", "2."), items.map { it.marker })
    }

    // ------------------------------------------------------------------ 02-08 CRLF 归一

    @Test
    fun `decode normalizes crlf and bare cr to lf`() {
        val bytes = "a\r\nb\rc".toByteArray(StandardCharsets.UTF_8)
        assertEquals("a\nb\nc", BrailleFileDecoder.decode(bytes))
    }

    // ------------------------------------------------------------------ 02-03 缓存 key 指纹

    @Test
    fun `cache key includes stable fingerprint and changes with it`() {
        val a = TranslationCacheKey.build("content://x/book", "zhcn-cbs", "size=1024;mtime=1700000000")
        val b = TranslationCacheKey.build("content://x/book", "zhcn-cbs", "size=1024;mtime=1700000000")
        val c = TranslationCacheKey.build("content://x/book", "zhcn-cbs", "size=2048;mtime=1700000000")
        assertEquals(a, b)
        assertTrue(a != c)
        // 查不到统计信息时是稳定的 unknown 口径。
        val unknown = TranslationCacheKey.fingerprint(null, null)
        assertEquals("stat=unknown", unknown)
        assertEquals(unknown, TranslationCacheKey.fingerprint(null, null))
    }

    // ------------------------------------------------------------------ 02-09 HTML img alt

    @Test
    fun `html img alt text is kept as caption`() {
        val doc = HtmlDocumentParser.parse(
            "<html><body><p>见图<img src=\"a.png\" alt=\"盲文点显器示意图\">收尾</p></body></html>"
        )
        val paragraph = doc.blocks.filterIsInstance<ParagraphBlock>().single()
        assertTrue(paragraph.text.contains("盲文点显器示意图"))
        assertTrue(paragraph.text.contains("收尾"))
    }

    @Test
    fun `html img without alt produces no noise`() {
        val doc = HtmlDocumentParser.parse(
            "<html><body><p>前文<img src=\"a.png\">后文</p></body></html>"
        )
        val paragraph = doc.blocks.filterIsInstance<ParagraphBlock>().single()
        assertEquals("前文 后文", paragraph.text)
    }

    // ------------------------------------------------------------------ 02-10 RTF 中文重组

    @Test
    fun `rtf consecutive hex bytes are regrouped as gbk`() {
        // 你 = C4 E3，好 = BA C3（GBK）。
        val rtf = "{\\rtf1\\ansi\\ansicpg936 正文\\'c4\\'e3\\'ba\\'c3 结束。\\par}"
        val out = LegacyTextExtractor.rtfToText(rtf)
        assertTrue(out.contains("你好"))
        assertTrue(out.contains("正文"))
    }

    @Test
    fun `rtf cp1252 hex behavior is preserved`() {
        val rtf = """{\rtf1\ansi caf\'e9 \'93quote\'94}"""
        assertEquals("café \u201Cquote\u201D", LegacyTextExtractor.rtfToText(rtf))
    }

    // ------------------------------------------------------------------ 02-07 PDF 数字收尾

    @Test
    fun `full line ending with a digit keeps merging`() {
        val line1 = "这是一段排得满满的正文内容一直写到版心右边才换行，行尾出现数字9"
        val line2 = "接着同一段继续往下写，并没有另起新的段落，仍然保持连贯的叙述。"
        val out = PdfParagraphs.rebuild("$line1\n$line2")
        assertEquals(1, out.split('\n').filter { it.isNotBlank() }.size)
    }

    // ------------------------------------------------------------------ 02-02 EPUB 媒体跳过

    @Test
    fun `epub skips media entries and still extracts text`() {
        val chapter = "<html><body><h1>第一章</h1><p>正文内容。</p></body></html>"
        val book = zip(
            "META-INF/container.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles>
                </container>
            """.trimIndent(),
            "OEBPS/content.opf" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="2.0">
                  <manifest>
                    <item id="c1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="img" href="images/a.png" media-type="image/png"/>
                  </manifest>
                  <spine><itemref idref="c1"/></spine>
                </package>
            """.trimIndent(),
            "OEBPS/ch1.xhtml" to chapter,
            "OEBPS/images/a.png" to "not-really-a-png",
        )
        val result = EbookTextExtractor.extract(book, "media.epub")
        assertTrue(result is EbookTextExtractor.Result.Success)
        val text = (result as EbookTextExtractor.Result.Success).text
        assertTrue(text.contains("第一章"))
        assertTrue(text.contains("正文内容。"))
    }

    // ------------------------------------------------------------------ 语料

    private fun zip(vararg entries: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, content) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(StandardCharsets.UTF_8))
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
