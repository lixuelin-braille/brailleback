/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * Markdown 结构解析单测：标题、嵌套列表、引用、代码块、GFM 表格、分隔线。
 */

package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownDocumentParserTest {

    private val sample = """
        # 第一章 概述

        这是第一段。
        第二行。

        > 引用一
        > 引用二

        - 第一项
          - 子项
            1. 孙项
        - 第二项

        ```kotlin
        fun main() = 1
        ```

        | 姓名 | 年龄 |
        | --- | ---: |
        | 张三 | 18 |
        | 李四 |

        ---

        ## 第二节

        标题
        ---
    """.trimIndent()

    @Test
    fun parsesHeadingsAndSetextHierarchy() {
        val doc = MarkdownDocumentParser.parse(sample)
        val headings = doc.blocks.filterIsInstance<HeadingBlock>()
        assertEquals(listOf("第一章 概述", "第二节", "标题"), headings.map { it.text })
        assertEquals(listOf(1, 2, 2), headings.map { it.level })
        val rendered = doc.render()
        assertEquals("第一章 概述", rendered.layout.headings.first().text)
        assertTrue(rendered.text.contains("第一章 概述"))
        assertFalse("Markdown 标题井号不该留在正文里", rendered.text.contains("# 第一章"))
    }

    @Test
    fun parsesNestedListDepthsAndMarkers() {
        val doc = MarkdownDocumentParser.parse(sample)
        val items = doc.blocks.filterIsInstance<ListItemBlock>()
        assertEquals(listOf("第一项", "子项", "孙项", "第二项"), items.map { it.text })
        assertEquals(listOf(1, 2, 3, 1), items.map { it.depth })
        assertEquals(listOf(false, false, true, false), items.map { it.ordered })
        val rendered = doc.render()
        assertTrue(rendered.text.contains("- 第一项\n\n  - 子项\n\n    1. 孙项\n\n- 第二项"))
        assertEquals(4, rendered.layout.listStartOffsets.size)
    }

    @Test
    fun parsesQuoteCodeTableAndSectionBreak() {
        val doc = MarkdownDocumentParser.parse(sample)
        val quote = doc.blocks.filterIsInstance<QuoteBlock>().single()
        assertEquals("引用一\n引用二", quote.text)
        val code = doc.blocks.filterIsInstance<CodeBlock>().single()
        assertEquals("kotlin", code.language)
        assertEquals("fun main() = 1", code.text)
        assertTrue(doc.blocks.any { it is BreakBlock && it.kind == BreakKind.SECTION })
        val table = doc.blocks.filterIsInstance<TableBlock>().single()
        assertEquals(1, table.headerRows)
        assertEquals(3, table.rows.size)
        assertEquals(listOf("姓名", "年龄"), table.rows[0].map { it.text })
        assertTrue(table.rows[0].all { it.header })
        assertTrue("列数不齐的 GFM 表标记为复杂表", table.complex)
        val rendered = doc.render().text
        assertTrue(rendered.contains("第1行（表头）：列1：姓名；列2：年龄"))
        assertTrue(rendered.contains("第3行：列1：李四"))
    }

    @Test
    fun plainParagraphsKeepBlankLineSeparation() {
        val doc = MarkdownDocumentParser.parse("第一段\n\n第二段")
        assertEquals("第一段\n\n第二段", doc.render().text)
        assertEquals(2, doc.blocks.filterIsInstance<ParagraphBlock>().size)
    }
}