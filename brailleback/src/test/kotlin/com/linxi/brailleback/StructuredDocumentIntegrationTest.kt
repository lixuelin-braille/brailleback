/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 提取器 → 结构化块 → 阅读器版面/目录的贯通单测（DOCX / ODT / EPUB / HTML / MD）。
 */

package com.linxi.brailleback

import com.linxi.brailleback.reader.ReaderChapters
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StructuredDocumentIntegrationTest {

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

    private fun wordXml(body: String): String = """
        <?xml version="1.0" encoding="UTF-8"?>
        <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
          <w:body>$body<w:sectPr/></w:body>
        </w:document>
    """.trimIndent()

    private val wordStyles = """
        <?xml version="1.0" encoding="UTF-8"?>
        <w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
          <w:style w:type="paragraph" w:styleId="Heading1">
            <w:name w:val="heading 1"/>
          </w:style>
          <w:style w:type="paragraph" w:styleId="Heading2">
            <w:name w:val="heading 2"/>
          </w:style>
        </w:styles>
    """.trimIndent()

    @Test
    fun docxExtractionCarriesStructuredBlocksAndRealHeadings() {
        val body = """
            <w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>序曲</w:t></w:r></w:p>
            <w:p><w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr></w:pPr>
              <w:r><w:t>条目</w:t></w:r></w:p>
            <w:p><w:pPr><w:pStyle w:val="Heading2"/></w:pPr><w:r><w:t>第一乐章</w:t></w:r></w:p>
            <w:p><w:r><w:t>正文</w:t></w:r></w:p>
        """.trimIndent()
        val docx = zip(
            "word/document.xml" to wordXml(body),
            "word/styles.xml" to wordStyles,
        )
        val success = EbookTextExtractor.extract(docx, "book.docx")
        assertTrue(success is EbookTextExtractor.Result.Success)
        val structured = (success as EbookTextExtractor.Result.Success).structured
        assertNotNull(structured)
        assertEquals(DocumentFormat.DOCX, structured!!.format)
        assertTrue(structured.blocks.any { it is HeadingBlock && it.text == "序曲" })
        assertTrue(structured.blocks.any { it is ListItemBlock && it.text == "条目" })
        val rendered = structured.render()
        assertEquals(success.text, rendered.text)
        val chapters = ReaderChapters.detect(success.text, layout = rendered.layout)
        assertEquals(listOf("序曲", "第一乐章"), chapters.map { it.title })
        assertEquals(ReaderChapters.LEVEL_VOLUME, chapters[0].level)
        assertEquals(ReaderChapters.LEVEL_CHAPTER, chapters[1].level)
        assertTrue(rendered.layout.listStartOffsets.isNotEmpty())
    }

    @Test
    fun odtExtractionCarriesStructuredBlocks() {
        val content = """
            <?xml version="1.0" encoding="UTF-8"?>
            <office:document-content
                xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0">
              <office:body><office:text>
                <text:h text:outline-level="1">开篇</text:h>
                <text:p>正文</text:p>
                <text:list><text:list-item><text:p>项目</text:p></text:list-item></text:list>
              </office:text></office:body>
            </office:document-content>
        """.trimIndent()
        val odt = zip("content.xml" to content)
        val result = LegacyTextExtractor.extract(odt, "book.odt")
        assertTrue(result is LegacyTextExtractor.Result.Success)
        val success = result as LegacyTextExtractor.Result.Success
        assertNotNull(success.structured)
        assertEquals(DocumentFormat.ODT, success.structured!!.format)
        assertTrue(success.structured!!.blocks.any { it is HeadingBlock && it.text == "开篇" })
        assertTrue(success.structured!!.blocks.any { it is ListItemBlock && it.text == "项目" })
        assertEquals(success.text, success.structured!!.render().text)
    }

    @Test
    fun epubChaptersCombineIntoOneStructuredDocumentWithRealHeadings() {
        val container = """
            <?xml version="1.0" encoding="UTF-8"?>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles>
                <rootfile full-path="OEBPS/content.opf"
                    media-type="application/oebps-package+xml"/>
              </rootfiles>
            </container>
        """.trimIndent()
        val opf = """
            <?xml version="1.0" encoding="UTF-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="2.0">
              <manifest>
                <item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/>
                <item id="c2" href="c2.xhtml" media-type="application/xhtml+xml"/>
              </manifest>
              <spine><itemref idref="c1"/><itemref idref="c2"/></spine>
            </package>
        """.trimIndent()
        val c1 = """
            <html><body>
              <h1>晨光</h1>
              <p>第一章正文。</p>
              <ul><li>甲</li><li>乙</li></ul>
            </body></html>
        """.trimIndent()
        val c2 = """
            <html><body>
              <h1>夜色</h1>
              <p>第二章正文。</p>
            </body></html>
        """.trimIndent()
        val epub = zip(
            "META-INF/container.xml" to container,
            "OEBPS/content.opf" to opf,
            "OEBPS/c1.xhtml" to c1,
            "OEBPS/c2.xhtml" to c2,
        )
        val result = EbookTextExtractor.extract(epub, "book.epub")
        assertTrue(result is EbookTextExtractor.Result.Success)
        val success = result as EbookTextExtractor.Result.Success
        val structured = success.structured
        assertNotNull(structured)
        assertEquals(DocumentFormat.EPUB, structured!!.format)
        assertTrue(structured.blocks.any { it is BreakBlock && it.kind == BreakKind.SECTION })
        val headings = structured.blocks.filterIsInstance<HeadingBlock>()
        assertEquals(listOf("晨光", "夜色"), headings.map { it.text })
        val rendered = structured.render()
        assertEquals(success.text, rendered.text)
        val chapters = ReaderChapters.detect(success.text, layout = rendered.layout)
        assertEquals(listOf("晨光", "夜色"), chapters.map { it.title })
        assertTrue(chapters.all { it.level == ReaderChapters.LEVEL_CHAPTER })
        assertTrue(rendered.layout.listStartOffsets.size == 2)
    }

    @Test
    fun htmlAndMarkdownExtractionExposeStructuredDocument() {
        val html = """
            <html><body><h1>标题</h1><p>正文</p>
            <table><tr><th>列</th></tr></table></body></html>
        """.trimIndent()
        val htmlResult = EbookTextExtractor.extract(
            html.toByteArray(StandardCharsets.UTF_8), "page.html",
        )
        assertTrue(htmlResult is EbookTextExtractor.Result.Success)
        val htmlDoc = (htmlResult as EbookTextExtractor.Result.Success).structured
        assertNotNull(htmlDoc)
        assertEquals(DocumentFormat.HTML, htmlDoc!!.format)
        assertTrue(htmlDoc.blocks.any { it is TableBlock })

        val md = "# 标题\n\n- 一\n- 二\n"
        val mdResult = EbookTextExtractor.extract(
            md.toByteArray(StandardCharsets.UTF_8), "note.md",
        )
        assertTrue(mdResult is EbookTextExtractor.Result.Success)
        val mdDoc = (mdResult as EbookTextExtractor.Result.Success).structured
        assertNotNull(mdDoc)
        assertEquals(DocumentFormat.MARKDOWN, mdDoc!!.format)
        assertEquals(2, mdDoc.render().layout.listStartOffsets.size)
    }
}