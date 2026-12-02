/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 导出层折行方式的单测：默认按词断、CELL 保留旧硬切、两种模式都不丢内容。 */
class BrailleExporterWrapTest {

    private fun cell(dots: Int): Char = (0x2800 + dots).toChar()

    private val blank = cell(0)

    /** 30 方实字符 + 空方 + 30 方实字符：40 方列宽下按词断应停在 31 方处。 */
    private fun spacedStream(): String =
        (1..30).joinToString("") { cell(1).toString() } + blank +
            (1..30).joinToString("") { cell(2).toString() }

    @Test
    fun brfWordWrapAtFortyColumns() {
        val result = BrailleExporter.export(
            spacedStream(), BrailleExportFormat.BRF, PageGeometry(40, 25))
        val lines = result.content.split("\r\n")
        assertEquals(2, lines.size)
        assertEquals("BRF 应在空方处断行（30 实方 + 1 空格）", 31, lines[0].length)
        assertTrue("行尾是空格", lines[0].endsWith(" "))
        assertTrue("每行不超过 40 方", lines.all { it.length <= 40 })
    }

    @Test
    fun brlWordWrapAtFortyColumns() {
        val result = BrailleExporter.export(
            spacedStream(), BrailleExportFormat.BRL, PageGeometry(40, 25))
        val lines = result.content.split("\r\n")
        assertEquals(2, lines.size)
        assertEquals(31, lines[0].length)
        assertEquals("行尾是空方", blank, lines[0].last())
    }

    @Test
    fun defaultThirtyColumnsAlsoWrapAtWordGaps() {
        // 默认 30 方：20 实方 + 空方 + 20 实方，应在空方处断成 21 方 + 20 方。
        val stream = (1..20).joinToString("") { cell(1).toString() } + blank +
            (1..20).joinToString("") { cell(2).toString() }
        val lines = BrailleExporter.export(stream, BrailleExportFormat.BRF)
            .content.split("\r\n")
        assertEquals(2, lines.size)
        assertEquals("默认行宽 30 方下在空方处断行", 21, lines[0].length)
        assertTrue("每行不超过默认 30 方", lines.all { it.length <= 30 })
    }

    @Test
    fun cellModeStaysAtLegacyFixedColumns() {
        val result = BrailleExporter.export(
            spacedStream(), BrailleExportFormat.BRF, PageGeometry(40, 25),
            wrapMode = BrailleWrapMode.CELL)
        val lines = result.content.split("\r\n")
        assertEquals("硬切应填满 40 方", 40, lines[0].length)
        assertEquals(2, lines.size)
    }

    @Test
    fun explicitWordModeEqualsDefault() {
        val stream = spacedStream()
        val geometry = PageGeometry(40, 25)
        assertEquals(
            BrailleExporter.export(
                stream, BrailleExportFormat.BRF, geometry, wrapMode = BrailleWrapMode.WORD)
                .content,
            BrailleExporter.export(stream, BrailleExportFormat.BRF, geometry).content)
    }

    @Test
    fun wrapModesKeepAllCellsExceptLineBreaks() {
        // 内容不丢：把折行后的行拼回去，应与原文一致（空格/空方都保留）。
        val stream = spacedStream()
        val geometry = PageGeometry(40, 25)
        val word = BrailleExporter.export(stream, BrailleExportFormat.BRF, geometry)
            .content.split("\r\n").joinToString("")
        assertEquals(60 + 1, word.length)
                // 空方回写为 ASCII 空格，所以拼回来是 61 个字符，其中 1 个是空格
        val cellMode = BrailleExporter.export(
            stream, BrailleExportFormat.BRF, geometry, wrapMode = BrailleWrapMode.CELL)
            .content.split("\r\n").joinToString("")
        assertEquals(word, cellMode)
    }

    @Test
    fun leadingBlanksDoNotMakeATinyLine() {
        // 段落以连续空方开头（缩进）时，空方不能被当成断点切出一行几乎空白的行；
        // 窗口内没有别的空方，就按列宽硬切，与改造前一致。
        val sb = StringBuilder()
        repeat(60) { sb.append(cell(1)) }
        sb.append('\n')
        sb.append(cell(0)).append(cell(0))
        (1..63).forEach { sb.append(cell(it)) }
        val geometry = PageGeometry(40, 25)
        val word = BrailleExporter.export(sb.toString(), BrailleExportFormat.BRF, geometry)
            .content.split("\r\n")
        val cellMode = BrailleExporter.export(
            sb.toString(), BrailleExportFormat.BRF, geometry, wrapMode = BrailleWrapMode.CELL)
            .content.split("\r\n")
        assertEquals("行数与硬切一致", cellMode.size, word.size)
        assertEquals("缩进段不得被切成空白短行",
            cellMode.map { it.length }, word.map { it.length })
        assertEquals(listOf(40, 20, 40, 25), word.map { it.length })
    }

    @Test
    fun noneModeKeepsOneParagraphPerLine() {
        // 不折行：一段一条长行，行宽不再受版面列数约束；段落换行照旧。
        val stream = spacedStream() + "\n" + (1..20).joinToString("") { cell(4).toString() }
        val geometry = PageGeometry(20, 25)
        val lines = BrailleExporter.export(
            stream, BrailleExportFormat.BRL, geometry, wrapMode = BrailleWrapMode.NONE)
            .content.split("\r\n")
        assertEquals(2, lines.size)
        assertEquals("第一段 61 方原样一行", 61, lines[0].length)
        assertEquals(20, lines[1].length)
    }

    @Test
    fun noneModeStillPagesByParagraphCount() {
        // 不折行时每段只占一行；按列宽折行时同样三段会被折成六行。页数必须跟着折行档走。
        val paragraph = (1..25).joinToString("") { cell(1).toString() }
        val stream = (1..3).joinToString("\n") { paragraph }
        val geometry = PageGeometry(20, 2)
        val text = BrailleExporter.export(
            stream, BrailleExportFormat.BRL, geometry, wrapMode = BrailleWrapMode.NONE)
        assertEquals(3, text.content.split("\r\n").size)
        assertEquals(
            "不折行：3 段 / 每页 2 行 = 2 页",
            2,
            BrailleExporter.pageCount(stream, geometry, BrailleWrapMode.NONE))
        assertEquals(
            "按列宽折行：3 段 × 2 行 = 6 行 / 每页 2 行 = 3 页",
            3,
            BrailleExporter.pageCount(stream, geometry, BrailleWrapMode.WORD))
    }

    @Test
    fun noneModeKeepsBrfPageBreaks() {
        // 不折行不影响分页符：BRF 每满每页行数仍插 FF。
        val stream = (1..5).joinToString("\n") { cell(1).toString() }
        val content = BrailleExporter.export(
            stream, BrailleExportFormat.BRF, PageGeometry(40, 2),
            wrapMode = BrailleWrapMode.NONE).content
        assertEquals(2, content.count { it == '\u000C' })
    }
}
