/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * DOCX / DOCM 结构解析单测：样式标题、outlineLvl、列表嵌套、引用/代码样式、
 * 表格行列、合并单元格线性化、分页与分节。
 */

package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WordDocumentParserTest {

    private val styles = """
        <?xml version="1.0" encoding="UTF-8"?>
        <w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
          <w:style w:type="paragraph" w:styleId="Heading1">
            <w:name w:val="heading 1"/>
          </w:style>
          <w:style w:type="paragraph" w:styleId="Heading2">
            <w:name w:val="heading 2"/>
          </w:style>
          <w:style w:type="paragraph" w:styleId="Quote">
            <w:name w:val="Quote"/>
          </w:style>
          <w:style w:type="paragraph" w:styleId="Code">
            <w:name w:val="Code"/>
          </w:style>
          <w:style w:type="paragraph" w:styleId="MyList">
            <w:name w:val="List Bullet"/>
          </w:style>
        </w:styles>
    """.trimIndent()

    private fun document(body: String): String = """
        <?xml version="1.0" encoding="UTF-8"?>
        <w:document
            xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
          <w:body>$body<w:sectPr/></w:body>
        </w:document>
    """.trimIndent()

    private val richBody = """
        <w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>第一章 总论</w:t></w:r></w:p>
        <w:p><w:pPr><w:pStyle w:val="Heading2"/></w:pPr><w:r><w:t>第一节 范围</w:t></w:r></w:p>
        <w:p><w:r><w:t>正文段落。</w:t></w:r></w:p>
        <w:p><w:pPr><w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr></w:pPr>
          <w:r><w:t>列表一</w:t></w:r></w:p>
        <w:p><w:pPr><w:numPr><w:ilvl w:val="1"/><w:numId w:val="1"/></w:numPr></w:pPr>
          <w:r><w:t>子列表</w:t></w:r></w:p>
        <w:p><w:pPr><w:pStyle w:val="Quote"/></w:pPr><w:r><w:t>引用文字</w:t></w:r></w:p>
        <w:p><w:pPr><w:pStyle w:val="Code"/></w:pPr><w:r><w:t>val x = 1</w:t></w:r></w:p>
        <w:tbl>
          <w:tr>
            <w:trPr><w:tblHeader/></w:trPr>
            <w:tc><w:p><w:r><w:t>姓名</w:t></w:r></w:p></w:tc>
            <w:tc><w:p><w:r><w:t>年龄</w:t></w:r></w:p></w:tc>
          </w:tr>
          <w:tr>
            <w:tc><w:tcPr><w:gridSpan w:val="2"/></w:tcPr>
              <w:p><w:r><w:t>合并单元格</w:t></w:r></w:p></w:tc>
          </w:tr>
        </w:tbl>
        <w:p><w:r><w:br w:type="page"/></w:r></w:p>
        <w:p><w:r><w:t>第二页</w:t></w:r></w:p>
        <w:p><w:pPr><w:sectPr/></w:pPr><w:r><w:t>节末</w:t></w:r></w:p>
        <w:p><w:r><w:t>下一节</w:t></w:r></w:p>
    """.trimIndent()

    @Test
    fun parsesHeadingStyleOutlineLevelsListsQuoteAndCode() {
        val doc = WordDocumentParser.parse(document(richBody), styles, formulaToBraille = { "公式" })
        val headings = doc.blocks.filterIsInstance<HeadingBlock>()
        assertEquals(listOf("第一章 总论", "第一节 范围"), headings.map { it.text })
        assertEquals(listOf(1, 2), headings.map { it.level })
        val paragraphs = doc.blocks.filterIsInstance<ParagraphBlock>()
        assertEquals(listOf("正文段落。", "第二页", "节末", "下一节"), paragraphs.map { it.text })
        val items = doc.blocks.filterIsInstance<ListItemBlock>()
        assertEquals(listOf("列表一", "子列表"), items.map { it.text })
        assertEquals(listOf(1, 2), items.map { it.depth })
        assertEquals("引用文字", doc.blocks.filterIsInstance<QuoteBlock>().single().text)
        val code = doc.blocks.filterIsInstance<CodeBlock>().single()
        assertEquals("val x = 1", code.text)
        assertTrue(doc.blocks.any { it is BreakBlock && it.kind == BreakKind.PAGE })
        assertTrue(doc.blocks.any { it is BreakBlock && it.kind == BreakKind.SECTION })
    }

    @Test
    fun parsesTableRowsAndLinearizesMergedCells() {
        val doc = WordDocumentParser.parse(document(richBody), styles, formulaToBraille = { "公式" })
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
    }

    @Test
    fun outlineLevelAndOmmmlFormulaSurviveStructuredParsing() {
        val body = """
            <w:p><w:pPr><w:outlineLvl w:val="0"/></w:pPr><w:r><w:t>无样式标题</w:t></w:r></w:p>
            <w:p><w:r><w:t>公式前</w:t></w:r>
              <m:oMathPara xmlns:m="http://schemas.openxmlformats.org/officeDocument/2006/math">
                <m:oMath><m:r><m:t>x=1</m:t></m:r></m:oMath>
              </m:oMathPara>
              <w:r><w:t>公式后</w:t></w:r></w:p>
        """.trimIndent()
        val doc = WordDocumentParser.parse(document(body), styles, formulaToBraille = { "公式点位" })
        assertEquals("无样式标题", doc.blocks.filterIsInstance<HeadingBlock>().single().text)
        assertEquals(1, doc.blocks.filterIsInstance<HeadingBlock>().single().level)
        val text = doc.render().text
        assertTrue(text.contains("公式前"))
        assertTrue(text.contains("公式点位"))
        assertTrue(text.contains("公式后"))
    }

    @Test
    fun simpleTableRemainsNonComplex() {
        val body = """
            <w:p><w:r><w:t>表前</w:t></w:r></w:p>
            <w:tbl>
              <w:tr>
                <w:tc><w:p><w:r><w:t>姓名</w:t></w:r></w:p></w:tc>
                <w:tc><w:p><w:r><w:t>年龄</w:t></w:r></w:p></w:tc>
              </w:tr>
              <w:tr>
                <w:tc><w:p><w:r><w:t>张三</w:t></w:r></w:p></w:tc>
                <w:tc><w:p><w:r><w:t>18</w:t></w:r></w:p></w:tc>
              </w:tr>
            </w:tbl>
        """.trimIndent()
        val doc = WordDocumentParser.parse(document(body), styles, formulaToBraille = { "公式" })
        val table = doc.blocks.filterIsInstance<TableBlock>().single()
        assertFalse(table.complex)
        assertEquals("表前\n姓名  年龄\n张三  18", doc.render().text)
    }
}