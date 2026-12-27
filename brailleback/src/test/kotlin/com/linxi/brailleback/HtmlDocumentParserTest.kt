/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * HTML 结构解析单测：真实标题、段落换行、嵌套列表、引用、代码、简单表与复杂表、
 * 分隔线，以及 script/style/head 不混入正文。
 */

package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlDocumentParserTest {

    private val sample = """
        <html>
          <head><title>不应出现</title><style>p{color:red}</style></head>
          <body>
            <h1>第一章 总览</h1>
            <p>第一段<br>第二行 &amp; 实体&#x4F60;</p>
            <blockquote><p>引用内容</p></blockquote>
            <pre><code class="language-kotlin">fun main() {
    println(1)
}</code></pre>
            <ul>
              <li>甲<ul><li>乙</li></ul></li>
              <li>丙</li>
            </ul>
            <table>
              <thead><tr><th>姓名</th><th>年龄</th></tr></thead>
              <tbody><tr><td>张三</td><td>18</td></tr></tbody>
            </table>
            <table>
              <tr><th>合并</th><th>值</th></tr>
              <tr><td colspan="2">跨两列</td></tr>
            </table>
            <hr>
            <h2>第二节</h2>
            <script>badFunction()</script>
          </body>
        </html>
    """.trimIndent()

    @Test
    fun parsesHeadingsParagraphsQuoteAndCode() {
        val doc = HtmlDocumentParser.parse(sample)
        val headings = doc.blocks.filterIsInstance<HeadingBlock>()
        assertEquals(listOf("第一章 总览", "第二节"), headings.map { it.text })
        assertEquals(listOf(1, 2), headings.map { it.level })
        val paragraphs = doc.blocks.filterIsInstance<ParagraphBlock>()
        assertEquals("第一段\n第二行 & 实体你", paragraphs.first().text)
        assertEquals("引用内容", doc.blocks.filterIsInstance<QuoteBlock>().single().text)
        val code = doc.blocks.filterIsInstance<CodeBlock>().single()
        assertEquals("kotlin", code.language)
        assertTrue(code.text.contains("    println(1)"))
        val text = doc.render().text
        assertFalse(text.contains("不应出现"))
        assertFalse(text.contains("badFunction"))
        assertFalse(text.contains("color:red"))
        assertTrue(doc.blocks.any { it is BreakBlock && it.kind == BreakKind.SECTION })
    }

    @Test
    fun parsesNestedListsWithDepth() {
        val doc = HtmlDocumentParser.parse(sample)
        val items = doc.blocks.filterIsInstance<ListItemBlock>()
        assertEquals(listOf("甲", "乙", "丙"), items.map { it.text })
        assertEquals(listOf(1, 2, 1), items.map { it.depth })
        val text = doc.render().text
        assertTrue(text.contains("• 甲\n   • 乙\n• 丙") || text.contains("• 甲\n  • 乙\n• 丙"))
    }

    @Test
    fun headingIgnoresDecorativeImageAltWhenRealTextExists() {
        val doc = HtmlDocumentParser.parse(
            """
            <h2><img alt="wx" src="Image00059.jpg" />
             红军旅伴</h2>
            """.trimIndent(),
        )
        val heading = doc.blocks.filterIsInstance<HeadingBlock>().single()
        assertEquals("红军旅伴", heading.text)
    }

    @Test
    fun headingFallsBackToImageAltWhenThereIsNoText() {
        val doc = HtmlDocumentParser.parse(
            """<h2><img alt="第一章 出发" src="cover.jpg" /></h2>""",
        )
        val heading = doc.blocks.filterIsInstance<HeadingBlock>().single()
        assertEquals("第一章 出发", heading.text)
    }

    @Test
    fun simpleTableStaysRowBasedAndComplexTableLinearizes() {
        val doc = HtmlDocumentParser.parse(sample)
        val tables = doc.blocks.filterIsInstance<TableBlock>()
        assertEquals(2, tables.size)
        val simple = tables[0]
        assertFalse(simple.complex)
        assertEquals(1, simple.headerRows)
        assertEquals(listOf("姓名", "年龄"), simple.rows[0].map { it.text })
        assertEquals(listOf("张三", "18"), simple.rows[1].map { it.text })
        val complex = tables[1]
        assertTrue(complex.complex)
        val text = doc.render().text
        assertTrue(text.contains("姓名  年龄\n张三  18"))
        assertTrue(text.contains("第1行（表头）：列1：合并；列2：值"))
        assertTrue(text.contains("第2行：列1，跨2列：跨两列"))
    }
}