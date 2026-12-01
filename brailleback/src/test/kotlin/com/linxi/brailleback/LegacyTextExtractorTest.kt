package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 老式办公文档取字：RTF 控制字剥离、ODF（zip/平铺）正文、以及坏文件的失败归类。
 *
 * 语料都按各自规范的最小可用样本手写，不依赖任何外部文件。
 */
class LegacyTextExtractorTest {

    // ------------------------------------------------------------------ RTF

    @Test
    fun `rtf keeps body text and drops font and style tables`() {
        val rtf = """
            {\rtf1\ansi\ansicpg936\deff0
            {\fonttbl{\f0\fnil\fcharset134 SimSun;}}
            {\colortbl;\red0\green0\blue0;}
            \pard\f0\fs24 第一段正文。\par
            \pard 第二段正文。\par
            }
        """.trimIndent()
        val out = LegacyTextExtractor.rtfToText(rtf)
        assertEquals("第一段正文。\n第二段正文。", out)
    }

    @Test
    fun `rtf decodes unicode escapes with fallback chars`() {
        // \uN 后面按 \uc1 的约定跟一个替代字符，替代字符不能漏进正文。
        val rtf = """{\rtf1\ansi\uc1 盲\u25991?}"""
        assertEquals("盲文", LegacyTextExtractor.rtfToText(rtf))
    }

    @Test
    fun `rtf decodes hex escapes as cp1252`() {
        val rtf = """{\rtf1\ansi caf\'e9 \'93quote\'94}"""
        assertEquals("café \u201Cquote\u201D", LegacyTextExtractor.rtfToText(rtf))
    }

    @Test
    fun `rtf skips escaped braces and backslashes`() {
        val rtf = """{\rtf1\ansi 用 \{ \} 和 \\ 打出来的符号}"""
        assertEquals("用 { } 和 \\ 打出来的符号", LegacyTextExtractor.rtfToText(rtf))
    }

    @Test
    fun `rtf skips picture groups`() {
        val rtf = """{\rtf1\ansi 前{\pict\pngblip 89504e470d0a1a0a}后}"""
        assertEquals("前后", LegacyTextExtractor.rtfToText(rtf))
    }

    @Test
    fun `rtf extension is routed and parsed`() {
        val bytes = "{\\rtf1\\ansi hello\\par}".toByteArray(Charsets.US_ASCII)
        val result = LegacyTextExtractor.extract(bytes, "sample.rtf")
        assertTrue(result is LegacyTextExtractor.Result.Success)
        assertEquals("hello", (result as LegacyTextExtractor.Result.Success).text)
    }

    // ------------------------------------------------------------------ ODF

    @Test
    fun `odt text comes from content xml paragraphs`() {
        val result = LegacyTextExtractor.extract(odtZip(), "sample.odt")
        assertTrue(result is LegacyTextExtractor.Result.Success)
        val text = (result as LegacyTextExtractor.Result.Success).text
        // text:s c="2" 是两个空格，裸的 text:s 是一个空格。
        assertEquals("标题\n第一段正文，带  两个 空格。\n第二段正文。", text)
    }

    @Test
    fun `flat odt is parsed as plain xml`() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <office:document xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0"
                xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0">
              <office:body><office:text>
                <text:p>平铺文档的正文。</text:p>
              </office:text></office:body>
            </office:document>
        """.trimIndent()
        val result = LegacyTextExtractor.extract(xml.toByteArray(Charsets.UTF_8), "sample.fodt")
        assertTrue(result is LegacyTextExtractor.Result.Success)
        assertEquals("平铺文档的正文。", (result as LegacyTextExtractor.Result.Success).text)
    }

    @Test
    fun `odt without content entry is reported broken`() {
        val zip = ByteArrayOutputStream().also { buffer ->
            ZipOutputStream(buffer).use { zip ->
                zip.putNextEntry(ZipEntry("mimetype"))
                zip.write("application/vnd.oasis.opendocument.text".toByteArray())
            }
        }.toByteArray()
        assertEquals(
            LegacyTextExtractor.Result.Failure.Broken,
            LegacyTextExtractor.extract(zip, "broken.odt"),
        )
    }

    // ------------------------------------------------------------------ 失败归类

    @Test
    fun `empty file is empty not broken`() {
        assertEquals(
            LegacyTextExtractor.Result.Failure.EmptyFile,
            LegacyTextExtractor.extract(ByteArray(0), "a.doc"),
        )
    }

    @Test
    fun `random bytes are broken`() {
        val junk = ByteArray(512) { (it * 37 and 0xFF).toByte() }
        assertEquals(
            LegacyTextExtractor.Result.Failure.Broken,
            LegacyTextExtractor.extract(junk, "junk.doc"),
        )
    }

    @Test
    fun `blank rtf reports no text`() {
        val bytes = "{\\rtf1\\ansi\\par\\par}".toByteArray(Charsets.US_ASCII)
        assertEquals(
            LegacyTextExtractor.Result.Failure.NoText,
            LegacyTextExtractor.extract(bytes, "blank.rtf"),
        )
    }

    @Test
    fun `supports only legacy office suffixes`() {
        assertTrue(LegacyTextExtractor.supports("a.DOC"))
        assertTrue(LegacyTextExtractor.supports("a.odt"))
        assertTrue(LegacyTextExtractor.supports("a.FODT"))
        assertTrue(LegacyTextExtractor.supports("a.rtf"))
        assertTrue(!LegacyTextExtractor.supports("a.docx"))
        assertTrue(!LegacyTextExtractor.supports("a.txt"))
        assertTrue(!LegacyTextExtractor.supports(null))
    }

    // ------------------------------------------------------------------ 语料

    private fun odtZip(): ByteArray {
        val content = """
            <?xml version="1.0" encoding="UTF-8"?>
            <office:document-content
                xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0">
              <office:body><office:text>
                <text:h text:outline-level="1">标题</text:h>
                <text:p>第一段正文，带<text:s c="2"/>两个<text:s/>空格。</text:p>
                <text:p>第二段正文。</text:p>
              </office:text></office:body>
            </office:document-content>
        """.trimIndent()
        return ByteArrayOutputStream().also { buffer ->
            ZipOutputStream(buffer).use { zip ->
                zip.putNextEntry(ZipEntry("mimetype"))
                zip.write("application/vnd.oasis.opendocument.text".toByteArray())
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("content.xml"))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }.toByteArray()
    }
}
