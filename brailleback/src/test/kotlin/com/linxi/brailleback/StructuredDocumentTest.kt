/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 结构化块模型与渲染单测：标题/列表悬垂起点/表格线性化/分页分节/代码块。
 */

package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StructuredDocumentTest {

    @Test
    fun renderRecordsRealHeadingOffsetsAndHeadingLevels() {
        val doc = StructuredDocument(
            DocumentFormat.DOCX,
            listOf(
                HeadingBlock(1, "第一章 总论"),
                ParagraphBlock("这是正文。"),
                HeadingBlock(2, "摘要"),
            ),
        )
        val rendered = doc.render()
        assertEquals("第一章 总论\n这是正文。\n摘要", rendered.text)
        assertEquals(2, rendered.layout.headings.size)
        val first = rendered.layout.headings[0]
        assertEquals("第一章 总论", first.text)
        assertEquals(1, first.level)
        assertEquals(rendered.text.indexOf("第一章 总论"), first.startChar)
        assertEquals(1, rendered.layout.headingLevelAt(first.startChar))
        val second = rendered.layout.headings[1]
        assertEquals(2, rendered.layout.headingLevelAt(second.startChar))
    }

    @Test
    fun nestedListsRenderIndentAndRecordListStarts() {
        val doc = StructuredDocument(
            DocumentFormat.DOCX,
            listOf(
                ListItemBlock("父项", depth = 1),
                ListItemBlock("子项", depth = 2, ordered = true),
                ListItemBlock("孙项", depth = 3, marker = "3."),
                ParagraphBlock("段落"),
            ),
        )
        val rendered = doc.render()
        assertEquals("• 父项\n  1. 子项\n    3. 孙项\n段落", rendered.text)
        assertEquals(
            setOf(
                rendered.text.indexOf("• 父项"),
                rendered.text.indexOf("1. 子项"),
                rendered.text.indexOf("3. 孙项"),
            ),
            rendered.layout.listStartOffsets,
        )
        // 深层缩进不把列表符号本身算成行首：列表起点是第一个非空白字符的位置。
        assertEquals(rendered.text.indexOf("• 父项") + "• 父项\n  ".length,
            rendered.text.indexOf("1. 子项"))
        assertTrue(ListIndent.isListItem(rendered.text.lineSequence().toList()[1]))
    }

    @Test
    fun simpleTableRendersRowsAndCellsInOrder() {
        val doc = StructuredDocument(
            DocumentFormat.DOCX,
            listOf(
                ParagraphBlock("表前"),
                TableBlock(
                    rows = listOf(
                        listOf(TableCell("姓名", header = true), TableCell("年龄", header = true)),
                        listOf(TableCell("张三"), TableCell("十八")),
                    ),
                    headerRows = 1,
                ),
                ParagraphBlock("表后"),
            ),
        )
        assertEquals("表前\n姓名  年龄\n张三  十八\n表后", doc.render().text)
    }

    @Test
    fun complexTableFallsBackToReadableLinearizedRows() {
        val table = TableBlock(
            rows = listOf(
                listOf(
                    TableCell("项目", header = true, colSpan = 2),
                    TableCell("说明", header = true),
                ),
                listOf(
                    TableCell("甲", rowSpan = 2),
                    TableCell("第一项"),
                    TableCell("含；分号与，逗号"),
                ),
                listOf(
                    TableCell("第二项"),
                    TableCell(""),
                ),
            ),
            headerRows = 1,
            complex = true,
        )
        val text = StructuredDocument(DocumentFormat.HTML, listOf(table)).render().text
        assertTrue(text.contains("第1行（表头）：列1，跨2列：项目；列2：说明"))
        assertTrue(text.contains("第2行：列1，跨2行：甲；列2：第一项；列3：含；分号与，逗号"))
        assertTrue(text.contains("列2：（空）"))
        // 复杂表不依赖空格对齐，每行都明确标出行号和列号。
        assertFalse(text.contains("  项目  说明"))
    }

    @Test
    fun pageAndSectionBreaksSeparateBlocksButDoNotEchoAsText() {
        val doc = StructuredDocument(
            DocumentFormat.ODT,
            listOf(
                ParagraphBlock("第一页"),
                BreakBlock(BreakKind.PAGE),
                ParagraphBlock("第二页"),
                BreakBlock(BreakKind.SECTION),
                ParagraphBlock("第二节"),
            ),
        )
        assertEquals("第一页\n\n第二页\n\n第二节", doc.render().text)
    }

    @Test
    fun codeBlockKeepsInternalIndentationAndLines() {
        val doc = StructuredDocument(
            DocumentFormat.MARKDOWN,
            listOf(CodeBlock("fun main() {\n    println(1)\n}", "kotlin")),
        )
        assertEquals("fun main() {\n    println(1)\n}", doc.render().text)
    }
}