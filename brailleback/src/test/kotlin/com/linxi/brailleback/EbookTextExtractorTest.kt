/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * EbookTextExtractor 单元测试（纯 JVM，无 Android 依赖）。
 */

package com.linxi.brailleback

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EbookTextExtractorTest {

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

    private fun container(opfPath: String): String = """
        <?xml version="1.0" encoding="UTF-8"?>
        <container version="1.0"
            xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
          <rootfiles>
            <rootfile full-path="$opfPath"
                media-type="application/oebps-package+xml"/>
          </rootfiles>
        </container>
    """.trimIndent()

    private fun opf(vararg items: Pair<String, String>): String {
        val manifest = items.joinToString("\n") { (id, href) ->
            """    <item id="$id" href="$href" media-type="application/xhtml+xml"/>"""
        }
        val spine = items.joinToString("") { (id, _) ->
            """<itemref idref="$id"/>"""
        }
        return """
            <?xml version="1.0" encoding="UTF-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="2.0">
              <manifest>
            $manifest
              </manifest>
              <spine>$spine</spine>
            </package>
        """.trimIndent()
    }

    @Test
    fun `epub 按 spine 顺序取文字并去标签`() {
        val book = zip(
            "META-INF/container.xml" to container("OEBPS/content.opf"),
            "OEBPS/content.opf" to opf(
                "c1" to "text/ch1.xhtml",
                "c2" to "text/ch2.xhtml",
            ),
            "OEBPS/text/ch1.xhtml" to
                "<html><head><style>.x{color:red}</style></head><body>" +
                "<h1>第一章</h1><p>你好&amp;世界&#20320;！</p>" +
                "<script>bad()</script></body></html>",
            "OEBPS/text/ch2.xhtml" to "<html><body><p>第二章</p></body></html>",
        )

        val result = EbookTextExtractor.extract(book, "book.epub")

        assertTrue("应当是 Success，实际 $result", result is EbookTextExtractor.Result.Success)
        val text = (result as EbookTextExtractor.Result.Success).text
        assertTrue("缺第一章", text.contains("第一章"))
        assertTrue("实体未解码（期望 你好&世界你！）", text.contains("你好&世界你！"))
        assertTrue("缺第二章", text.contains("第二章"))
        assertTrue("章序反了", text.indexOf("第一章") < text.indexOf("第二章"))
        assertFalse("script 未剔除", text.contains("bad()"))
        assertFalse("style 未剔除", text.contains("color:red"))
        assertFalse("仍有标签残留", text.contains("<"))
    }

    @Test
    fun `epub 读取 OPF 中的 dc title 作为书名`() {
        val opfWithTitle = """
            <?xml version="1.0" encoding="UTF-8"?>
            <package xmlns="http://www.idpf.org/2007/opf"
                xmlns:dc="http://purl.org/dc/elements/1.1/" version="2.0">
              <metadata><dc:title>红星照耀中国</dc:title></metadata>
              <manifest>
                <item id="c1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
              </manifest>
              <spine><itemref idref="c1"/></spine>
            </package>
        """.trimIndent()
        val book = zip(
            "META-INF/container.xml" to container("OEBPS/content.opf"),
            "OEBPS/content.opf" to opfWithTitle,
            "OEBPS/ch1.xhtml" to "<html><body><p>图书在版编目（CIP）数据</p></body></html>",
        )

        val result = EbookTextExtractor.extract(book, "book.epub")

        assertTrue(result is EbookTextExtractor.Result.Success)
        assertEquals("红星照耀中国",
            (result as EbookTextExtractor.Result.Success).metadataTitle)
    }

    @Test
    fun `html 去标签并保留断行与实体`() {
        val html = "<html><body><p>第一行<br>第二行&nbsp;尾</p></body></html>"

        val result = EbookTextExtractor.extract(
            html.toByteArray(StandardCharsets.UTF_8), "page.HTML")

        assertTrue(result is EbookTextExtractor.Result.Success)
        val text = (result as EbookTextExtractor.Result.Success).text
        assertTrue("br 未断行: $text", text.contains("第一行\n第二行"))
        assertTrue("nbsp 未解码: $text", text.contains("\u00A0尾"))
    }

    @Test
    fun `shtml 与 html 同一条路`() {
        assertTrue(EbookTextExtractor.supports("章节1.SHTML"))
        val html = "<html><body><p>第一章</p><p>正文</p></body></html>"

        val result = EbookTextExtractor.extract(
            html.toByteArray(StandardCharsets.UTF_8), "章节1.shtml")

        assertTrue(result is EbookTextExtractor.Result.Success)
        val text = (result as EbookTextExtractor.Result.Success).text
        assertTrue("标签未剥: $text", !text.contains("<p>"))
        assertTrue("正文缺失: $text", text.contains("第一章") && text.contains("正文"))
    }

    @Test
    fun `缺少 container 的 zip 判定为无效 epub`() {
        val notEpub = zip("OEBPS/content.opf" to opf("c1" to "ch1.xhtml"))

        val result = EbookTextExtractor.extract(notEpub, "broken.epub")

        assertEquals(EbookTextExtractor.Result.Failure.NotEpub, result)
    }

    @Test
    fun `只有图片的 epub 报告没有文字`() {
        val opfText = """
            <?xml version="1.0" encoding="UTF-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="2.0">
              <manifest>
                <item id="img" href="images/a.png" media-type="image/png"/>
              </manifest>
              <spine><itemref idref="img"/></spine>
            </package>
        """.trimIndent()
        val book = zip(
            "META-INF/container.xml" to container("OEBPS/content.opf"),
            "OEBPS/content.opf" to opfText,
            "OEBPS/images/a.png" to "not-really-a-png",
        )

        val result = EbookTextExtractor.extract(book, "images.epub")

        assertEquals(EbookTextExtractor.Result.Failure.NoText, result)
    }

    @Test
    fun `markdown 原样返回且保留空行`() {
        val source = "第一段\n\n第二段"

        val result = EbookTextExtractor.extract(
            source.toByteArray(StandardCharsets.UTF_8), "notes.md")

        assertTrue(result is EbookTextExtractor.Result.Success)
        assertEquals(source, (result as EbookTextExtractor.Result.Success).text)
    }

    private fun wordXml(body: String): String = """
        <?xml version="1.0" encoding="UTF-8"?>
        <w:document
            xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
          <w:body>$body<w:sectPr/></w:body>
        </w:document>
    """.trimIndent()

    @Test
    fun `docx 按段落取正文并拼接 run`() {
        val body = """
            <w:p><w:r><w:t>第一段</w:t></w:r></w:p>
            <w:p><w:r><w:t>第二</w:t></w:r><w:r><w:t>段</w:t></w:r>
              <w:r><w:tab/><w:t>尾</w:t></w:r>
              <w:r><w:br/><w:t>换行</w:t></w:r></w:p>
            <w:p><w:r><w:t>第三段&amp;尾</w:t></w:r></w:p>
        """.trimIndent()
        val docx = zip("word/document.xml" to wordXml(body))

        val result = EbookTextExtractor.extract(docx, "report.docx")

        assertTrue("应当是 Success，实际 $result", result is EbookTextExtractor.Result.Success)
        val text = (result as EbookTextExtractor.Result.Success).text
        assertTrue("缺第一段: $text", text.contains("第一段"))
        assertTrue("run 未拼接: $text", text.contains("第二段"))
        assertTrue("tab 未变空格: $text", text.contains("段 尾"))
        assertTrue("br 未断行: $text", text.contains("尾\n换行"))
        assertTrue("实体未解码: $text", text.contains("第三段&尾"))
        assertTrue("段间未断行: $text", text.contains("第一段\n第二段"))
    }

    @Test
    fun `docx 读取 core properties 中的标题作为书名`() {
        val body = "<w:p><w:r><w:t>正文</w:t></w:r></w:p>"
        val core = """
            <?xml version="1.0" encoding="UTF-8"?>
            <cp:coreProperties
                xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties"
                xmlns:dc="http://purl.org/dc/elements/1.1/">
              <dc:title>康复 笔记 &amp; 练习</dc:title>
            </cp:coreProperties>
        """.trimIndent()
        val docx = zip(
            "word/document.xml" to wordXml(body),
            "docProps/core.xml" to core,
        )

        val result = EbookTextExtractor.extract(docx, "report.docx")

        assertTrue(result is EbookTextExtractor.Result.Success)
        assertEquals("康复 笔记 & 练习",
            (result as EbookTextExtractor.Result.Success).metadataTitle)
    }

    @Test
    fun `docx 表格按行还原并保留单元格间隔`() {
        val body = """
            <w:p><w:r><w:t>表前</w:t></w:r></w:p>
            <w:tbl>
              <w:tr>
                <w:tc><w:p><w:r><w:t>姓名</w:t></w:r></w:p></w:tc>
                <w:tc><w:p><w:r><w:t>年龄</w:t></w:r></w:p></w:tc>
                <w:tc><w:p><w:r><w:t>城市</w:t></w:r></w:p></w:tc>
              </w:tr>
              <w:tr>
                <w:tc><w:p><w:r><w:t>张三</w:t></w:r></w:p></w:tc>
                <w:tc><w:p><w:r><w:t>18</w:t></w:r></w:p></w:tc>
                <w:tc><w:p><w:r><w:t>北京</w:t></w:r></w:p></w:tc>
              </w:tr>
            </w:tbl>
            <w:p><w:r><w:t>表后</w:t></w:r></w:p>
        """.trimIndent()
        val docx = zip("word/document.xml" to wordXml(body))

        val result = EbookTextExtractor.extract(docx, "table.docx")

        assertTrue("应当是 Success，实际 $result", result is EbookTextExtractor.Result.Success)
        val text = (result as EbookTextExtractor.Result.Success).text
        assertEquals("表前\n姓名  年龄  城市\n张三  18  北京\n表后", text)
    }

    @Test
    fun `docx 单元格内多段落用空格连接`() {
        val body = """
            <w:tbl><w:tr>
              <w:tc><w:p><w:r><w:t>第一行</w:t></w:r></w:p><w:p><w:r><w:t>第二行</w:t></w:r></w:p></w:tc>
              <w:tc><w:p><w:r><w:t>右</w:t></w:r></w:p></w:tc>
            </w:tr></w:tbl>
        """.trimIndent()
        val docx = zip("word/document.xml" to wordXml(body))

        val text = (EbookTextExtractor.extract(docx, "cell.docx")
            as EbookTextExtractor.Result.Success).text
        assertEquals("第一行 第二行  右", text)
    }

    @Test
    fun `docx 公式转成盲文并接在正文里`() {
        val body = """
            <w:p><w:r><w:t>公式前</w:t></w:r>
              <m:oMathPara xmlns:m="http://schemas.openxmlformats.org/officeDocument/2006/math">
                <m:oMath>
                  <m:sSup>
                    <m:e><m:r><m:t>x</m:t></m:r></m:e>
                    <m:sup><m:r><m:t>2</m:t></m:r></m:sup>
                  </m:sSup>
                  <m:r><m:t>+2x+1=0</m:t></m:r>
                </m:oMath>
              </m:oMathPara>
              <w:r><w:t>公式后</w:t></w:r></w:p>
            <w:p>
              <m:oMathPara xmlns:m="http://schemas.openxmlformats.org/officeDocument/2006/math">
                <m:oMath>
                  <m:f>
                    <m:num><m:r><m:t>1</m:t></m:r></m:num>
                    <m:den><m:r><m:t>2</m:t></m:r></m:den>
                  </m:f>
                  <m:r><m:t>+</m:t></m:r>
                  <m:f>
                    <m:num><m:r><m:t>1</m:t></m:r></m:num>
                    <m:den><m:r><m:t>3</m:t></m:r></m:den>
                  </m:f>
                </m:oMath>
              </m:oMathPara>
            </w:p>
        """.trimIndent()
        val docx = zip("word/document.xml" to wordXml(body))

        val text = (EbookTextExtractor.extract(docx, "math.docx")
            as EbookTextExtractor.Result.Success).text

        assertTrue("上标公式未出盲文: $text", text.contains("⠰⠭⠌⠆⠀⠖⠼⠃⠰⠭⠀⠖⠼⠁⠀⠶⠼⠚"))
        assertTrue("分数未出盲文: $text", text.contains("⠼⠁⠆⠀⠖⠼⠁⠒"))
        assertTrue("公式前后正文丢失: $text", text.contains("公式前"))
        assertTrue("公式前后正文丢失: $text", text.contains("公式后"))
    }

    @Test
    fun `docx 遇到不支持的公式结构仍保留可见文字`() {
        val body = """
            <w:p>
              <m:oMathPara xmlns:m="http://schemas.openxmlformats.org/officeDocument/2006/math">
                <m:oMath>
                  <m:nary>
                    <m:sub><m:r><m:t>i=1</m:t></m:r></m:sub>
                    <m:sup><m:r><m:t>n</m:t></m:r></m:sup>
                    <m:e><m:r><m:t>a</m:t></m:r></m:e>
                  </m:nary>
                </m:oMath>
              </m:oMathPara>
            </w:p>
        """.trimIndent()
        val docx = zip("word/document.xml" to wordXml(body))

        val text = (EbookTextExtractor.extract(docx, "nary.docx")
            as EbookTextExtractor.Result.Success).text

        assertTrue("公式内容被静默丢弃: $text", text.contains("⠰⠊"))
        assertTrue("公式内容被静默丢弃: $text", text.contains("⠁"))
    }

    @Test
    fun `没有 document_xml 的 docx 判定无效 Word`() {
        val broken = zip("word/styles.xml" to "<styles/>")

        assertEquals(
            EbookTextExtractor.Result.Failure.NotWord,
            EbookTextExtractor.extract(broken, "broken.docx"),
        )
        assertEquals(
            EbookTextExtractor.Result.Failure.NotWord,
            EbookTextExtractor.extract("not a zip".toByteArray(), "fake.docx"),
        )
    }

    @Test
    fun `只有图片的 docx 报告没有文字`() {
        val body = """<w:p><w:r><w:drawing/></w:r></w:p>"""
        val docx = zip("word/document.xml" to wordXml(body))

        assertEquals(
            EbookTextExtractor.Result.Failure.NoText,
            EbookTextExtractor.extract(docx, "images.docx"),
        )
    }

    @Test
    fun `html 里的 MathML 走公式通道出盲文`() {
        val html = """
            <html><body>
              <p>已知 <math xmlns="http://www.w3.org/1998/Math/MathML"><mfrac>
                <mn>1</mn><mn>2</mn></mfrac></math> 米，求面积 S</p>
              <p><math><msup><mi>x</mi><mn>2</mn></msup><mo>+</mo><mn>2</mn>
                <mi>x</mi><mo>+</mo><mn>1</mn><mo>=</mo><mn>0</mn></math></p>
            </body></html>
        """.trimIndent()

        val text = (EbookTextExtractor.extract(html.toByteArray(), "page.html")
            as EbookTextExtractor.Result.Success).text

        assertTrue("分数未出盲文: $text", text.contains("⠼⠁⠆"))
        assertTrue("上标未出盲文: $text", text.contains("⠰⠭⠌⠆"))
        assertTrue("标签残留: $text", !text.contains("<math"))
        assertTrue("正文丢失: $text", text.contains("已知"))
        assertTrue("正文丢失: $text", text.contains("米，求面积 S"))
    }

    @Test
    fun `epub 章节里的 MathML 也走公式通道`() {
        val chapter = """
            <?xml version="1.0" encoding="UTF-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml"><body>
              <p>面积公式</p>
              <p><math xmlns="http://www.w3.org/1998/Math/MathML">
                <mi>S</mi><mo>=</mo><mi>π</mi><msup><mi>r</mi><mn>2</mn></msup>
              </math></p>
            </body></html>
        """.trimIndent()
        val book = zip(
            "META-INF/container.xml" to container("OEBPS/content.opf"),
            "OEBPS/content.opf" to opf("c1" to "ch1.xhtml"),
            "OEBPS/ch1.xhtml" to chapter,
        )

        val text = (EbookTextExtractor.extract(book, "book.epub")
            as EbookTextExtractor.Result.Success).text

        assertTrue("公式未出盲文: $text", text.contains("⠠⠎⠀⠶⠨⠏"))
        assertTrue("上标未出盲文: $text", text.contains("⠰⠗⠌⠆"))
        assertTrue("标签残留: $text", !text.contains("<math"))
        assertTrue("正文丢失: $text", text.contains("面积公式"))
    }

    @Test
    fun `MathML 转不了时保留可见文字而不是丢掉`() {
        val html = """<p>前<math><mtext>见附件</mtext></math>后</p>"""

        val text = (EbookTextExtractor.extract(html.toByteArray(), "page.htm")
            as EbookTextExtractor.Result.Success).text

        assertTrue("可见文字丢失: $text", text.contains("见附件"))
    }

    @Test
    fun `支持的后缀`() {
        assertTrue(EbookTextExtractor.supports("book.EPUB"))
        assertTrue(EbookTextExtractor.supports("page.html"))
        assertTrue(EbookTextExtractor.supports("report.docx"))
        assertTrue(EbookTextExtractor.supports("report.docm"))
        assertFalse(EbookTextExtractor.supports("book.pdf"))
        assertFalse(EbookTextExtractor.supports("legacy.doc"))
        assertFalse(EbookTextExtractor.supports("book.brf"))
        assertEquals(
            EbookTextExtractor.Result.Failure.NotEpub,
            EbookTextExtractor.extract("x".toByteArray(), "book.pdf"),
        )
    }
}
