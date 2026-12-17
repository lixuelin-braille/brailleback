/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 列表缩进：原文识别 + 导出悬垂缩进。口径见 docs/200。
 */

package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListIndentTest {

    @Test
    fun orderedAndBulletItemsAreRecognized() {
        assertTrue(ListIndent.isListItem("1. 苹果"))
        assertTrue(ListIndent.isListItem("  12、梨"))
        assertTrue(ListIndent.isListItem("3) 香蕉"))
        assertTrue(ListIndent.isListItem("a. apple"))
        assertTrue(ListIndent.isListItem("① 第一项"))
        assertTrue(ListIndent.isListItem("（一）总则"))
        assertTrue(ListIndent.isListItem("• 圆点项"))
        assertTrue(ListIndent.isListItem("- 短横项"))
        assertTrue(ListIndent.isListItem("* 星号项"))
    }

    @Test
    fun proseAndDividersAreNotItems() {
        assertFalse(ListIndent.isListItem("第一章 总则"))
        assertFalse(ListIndent.isListItem("正文里提到 1. 的情况"))
        assertFalse(ListIndent.isListItem("——"))
        assertFalse(ListIndent.isListItem(""))
        assertFalse(ListIndent.isListItem("   "))
        assertFalse(ListIndent.isListItem("2026年12月5日"))
    }

    @Test
    fun sourceOffsetsOnlyMarkItemLines() {
        val text = "前言\n1. 甲\n正文\n· 乙\n"
        assertEquals(setOf(3, 11), ListIndent.listStartOffsets(text))
    }

    @Test
    fun startCellsMapsItemOffsetToFirstCell() {
        val source = "1. 甲\n正文\n"
        // 第一格覆盖「1. 」；第二格是「甲」；第三格起是「正文」。
        val cells = listOf(
            CellSource(SourceSpan(0, 3, "1. "), "1. "),
            CellSource(SourceSpan(3, 4, "甲"), "甲"),
            CellSource(SourceSpan(5, 6, "正"), "正"),
            CellSource(SourceSpan(6, 7, "文"), "文"),
        )
        assertEquals(setOf(0), ListIndent.startCells(source, cells, cells.size))
    }

    @Test
    fun startCellsIsEmptyWithoutSource() {
        assertEquals(emptySet<Int>(), ListIndent.startCells(null, null, 10))
        assertEquals(emptySet<Int>(), ListIndent.startCells("1. 甲", null, 10))
    }

    @Test
    fun startCellsPrefersStructuredExplicitOffsets() {
        val source = "1. 正文编号\n• 真列表\n"
        val cells = listOf(
            CellSource(SourceSpan(0, 3, "1. "), "1. "),
            CellSource(SourceSpan(3, 7, "正文编号"), "正文编号"),
            CellSource(SourceSpan(8, 9, "•"), "•"),
            CellSource(SourceSpan(10, 13, "真列表"), "真列表"),
        )
        // 结构化解析明确指出第 8 字符才是列表项；正文里的「1.」不再误缩进。
        assertEquals(setOf(2), ListIndent.startCells(source, cells, cells.size, setOf(8)))
        assertEquals(emptySet<Int>(), ListIndent.startCells(source, cells, cells.size, emptySet()))
        // 没有结构元数据时保持旧启发式，向后兼容纯文本。
        assertEquals(setOf(0, 2), ListIndent.startCells(source, cells, cells.size))
    }

    @Test
    fun wrapIndentsEveryLineOfListItem() {
        val lines = BrailleLineWrap.wrap(
            "ABCDEFGHIJKLM", 10, BrailleWrapMode.WORD, ' ', null, 0, "  ")
        assertEquals(listOf("  ABCDEFGH", "  IJKLM"), lines)
    }

    @Test
    fun exportBrfAppliesHangingIndentToWholeItem() {
        val stream = buildString {
            for (c in "ABCDEFGHIJKLM") append(cellFor(c))
        }
        val result = BrailleExporter.export(
            stream = stream,
            format = BrailleExportFormat.BRF,
            geometry = PageGeometry(10, 25),
            listCells = setOf(0),
        )
        val lines = result.content.split("\r\n")
        assertEquals("  ABCDEFGH", lines[0])
        assertEquals("  IJKLM", lines[1])
        assertTrue(lines.all { it.length <= 10 })
    }

    @Test
    fun pageCountUsesIndentedWidthForListItems() {
        val geometry = PageGeometry(10, 2)
        // 无缩进：17 方按 10 方折成 2 行，正好一页；加两方悬垂缩进后每行只剩
        // 8 方，折成 3 行，跨到第二页。
        assertEquals(1, BrailleExporter.pageCount("ABCDEFGHIJKLMNOPQ", geometry))
        assertEquals(2, BrailleExporter.pageCount(
            "ABCDEFGHIJKLMNOPQ", geometry, listCells = setOf(0)))
    }

    private fun cellFor(c: Char): Char {
        for (dots in 1..0x3F) {
            if (BrailleFileDecoder.dotsToAscii(dots) == c) return (0x2800 + dots).toChar()
        }
        error("NABCC 表里没有 $c")
    }
}
