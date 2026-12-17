/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * ODT / FODT 结构解析单测：标题层级、嵌套列表、引用/代码样式、分页样式、
 * 表格表头与合并单元格线性化。
 */

package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OdtDocumentParserTest {

    private val stylesXml = """
        <?xml version="1.0" encoding="UTF-8"?>
        <office:document-styles
            xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
            xmlns:style="urn:oasis:names:tc:opendocument:xmlns:style:1.0"
            xmlns:fo="urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0">
          <office:styles>
            <style:style style:name="Numbering_20_1" style:family="paragraph"/>
            <style:style style:name="Quotations" style:family="paragraph"/>
            <style:style style:name="Preformatted_20_Text" style:family="paragraph"/>
            <style:style style:name="PageBreak" style:family="paragraph">
              <style:paragraph-properties fo:break-before="page"/>
            </style:style>
          </office:styles>
        </office:document-styles>
    """.trimIndent()

    private val contentXml = """
        <?xml version="1.0" encoding="UTF-8"?>
        <office:document-content
            xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
            xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0"
            xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0">
          <office:body><office:text>
            <text:h text:outline-level="1">第一章 总览</text:h>
            <text:p>正文段落。</text:p>
            <text:list text:style-name="Numbering_20_1">
              <text:list-item>
                <text:p>一级编号</text:p>
                <text:list>
                  <text:list-item><text:p>二级项目</text:p></text:list-item>
                </text:list>
              </text:list-item>
            </text:list>
            <text:p text:style-name="Quotations">引用文字</text:p>
            <text:p text:style-name="Preformatted_20_Text">code line</text:p>
            <text:p text:style-name="PageBreak">新页内容</text:p>
            <table:table>
              <table:table-header-rows>
                <table:table-row>
                  <table:table-cell><text:p>姓名</text:p></table:table-cell>
                  <table:table-cell><text:p>年龄</text:p></table:table-cell>
                </table:table-row>
              </table:table-header-rows>
              <table:table-row>
                <table:table-cell table:number-columns-spanned="2">
                  <text:p>合并单元格</text:p>
                </table:table-cell>
              </table:table-row>
            </table:table>
          </office:text></office:body>
        </office:document-content>
    """.trimIndent()

    @Test
    fun parsesHeadingNestedListQuoteCodeAndPageBreak() {
        val doc = OdtDocumentParser.parse(contentXml, stylesXml)
        val heading = doc.blocks.filterIsInstance<HeadingBlock>().single()
        assertEquals("第一章 总览", heading.text)
        assertEquals(1, heading.level)
        val items = doc.blocks.filterIsInstance<ListItemBlock>()
        assertEquals(listOf("一级编号", "二级项目"), items.map { it.text })
        assertEquals(listOf(1, 2), items.map { it.depth })
        assertTrue(items.all { it.ordered })
        assertEquals("引用文字", doc.blocks.filterIsInstance<QuoteBlock>().single().text)
        assertEquals("code line", doc.blocks.filterIsInstance<CodeBlock>().single().text)
        val blocks = doc.blocks
        val pageBreakIndex = blocks.indexOfFirst { it is BreakBlock && it.kind == BreakKind.PAGE }
        val newPageIndex = blocks.indexOfFirst { it is ParagraphBlock && it.text == "新页内容" }
        assertTrue(pageBreakIndex >= 0)
        assertTrue(pageBreakIndex < newPageIndex)
    }

    @Test
    fun parsesTableHeaderAndMergedCellsWithLinearFallback() {
        val doc = OdtDocumentParser.parse(contentXml, stylesXml)
        val table = doc.blocks.filterIsInstance<TableBlock>().single()
        assertEquals(2, table.rows.size)
        assertEquals(listOf("姓名", "年龄"), table.rows[0].map { it.text })
        assertTrue(table.rows[0].all { it.header })
        assertEquals(1, table.headerRows)
        assertEquals("合并单元格", table.rows[1].single().text)
        assertEquals(2, table.rows[1].single().colSpan)
        assertTrue(table.complex)
        val text = doc.render().text
        assertTrue(text.contains("第1行（表头）：列1：姓名；列2：年龄"))
        assertTrue(text.contains("第2行：列1，跨2列：合并单元格"))
        assertTrue(doc.render().layout.headings.single().text == "第一章 总览")
    }
}