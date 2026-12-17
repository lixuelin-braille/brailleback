/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * EXP-02 契约：导出前预览的 `BrailleExporter.pageCount` 必须复用真实折行内核，
 * 预估页数与 BRF 实际写盘页数一致——按词断、避头尾、悬垂缩进、页眉占行都要对上。
 */

package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Test

class BraillePageCountParityTest {

    private fun cell(dots: Int): Char = (0x2800 + dots).toChar()
    private val blank = cell(0)

    private fun realPages(content: String): Int =
        if (content.isEmpty()) 1 else content.count { it == '\u000C' } + 1

    /** 逐格建伪源信息：第 i 格对应原文第 i 个字符。 */
    private fun sources(stream: String, text: String): List<CellSource> {
        val out = ArrayList<CellSource>(stream.length)
        for (i in stream.indices) {
            val src = text.getOrNull(i)?.toString()
            out.add(
                if (src == null || stream[i] == blank) CellSource.NONE
                else CellSource(SourceSpan(i, i + 1, src), src)
            )
        }
        return out
    }

    /** 同一份流在给定版面 / 折行 / 规则下，预估页数必须等于真实导出页数。 */
    private fun assertParity(
        stream: String,
        geometry: PageGeometry,
        wrapMode: BrailleWrapMode,
        pageNumbers: Boolean,
        rules: BrailleBreakRules? = null,
        listCells: Set<Int> = emptySet(),
    ) {
        val header: ((Int) -> String)? = if (pageNumbers) { _ -> cell(1).toString() } else null
        val exported = BrailleExporter.export(
            stream, BrailleExportFormat.BRF, geometry, wrapMode, rules, header, listCells)
        val expected = realPages(exported.content)
        val actual = BrailleExporter.pageCount(
            stream, geometry, wrapMode, pageNumbers, listCells, rules)
        assertEquals("geometry=$geometry mode=$wrapMode 页眉=$pageNumbers", expected, actual)
    }

    @Test
    fun wordWrapGapsMatchRealPagination() {
        // 30 实方 + 空方 + 30 实方：40 方按词断停在 31 方，硬切会算成 40+20。
        val paragraph = (1..30).joinToString("") { cell(1).toString() } + blank +
            (1..30).joinToString("") { cell(2).toString() }
        val stream = (1..6).joinToString("\n") { paragraph }
        for (geometry in listOf(PageGeometry(40, 3), PageGeometry(30, 2))) {
            assertParity(stream, geometry, BrailleWrapMode.WORD, pageNumbers = false)
            assertParity(stream, geometry, BrailleWrapMode.WORD, pageNumbers = true)
        }
    }

    @Test
    fun punctuationRulesMatchRealPagination() {
        val a = cell(1)
        val b = cell(2)
        val comma = cell(3)
        val stream = "$a$a$blank$b$b$blank$comma$b$b\n".repeat(4)
        val text = "一二 三四 ，五六"
        val rules = BrailleBreakRules.fromCellSources(stream.length, text, sources(stream, text))
        val geometry = PageGeometry(6, 2)
        assertParity(stream, geometry, BrailleWrapMode.WORD, pageNumbers = false, rules = rules)
        assertParity(stream, geometry, BrailleWrapMode.WORD, pageNumbers = true, rules = rules)
    }

    @Test
    fun listIndentMatchesRealPagination() {
        val body = "ABCDEFGHIJKLMNOPQ".map { cell(1) }.joinToString("")
        val stream = "$body\n$body"
        val geometry = PageGeometry(10, 2)
        // 无缩进与带缩进两种口径都要和真实写盘对上。
        assertParity(stream, geometry, BrailleWrapMode.WORD, pageNumbers = false)
        assertParity(
            stream, geometry, BrailleWrapMode.WORD, pageNumbers = false,
            listCells = setOf(0))
    }

    @Test
    fun cellModeAndNoneModeMatchRealPagination() {
        val paragraph = (1..25).joinToString("") { cell(1).toString() }
        val stream = (1..5).joinToString("\n") { paragraph }
        val geometry = PageGeometry(20, 2)
        assertParity(stream, geometry, BrailleWrapMode.CELL, pageNumbers = false)
        assertParity(stream, geometry, BrailleWrapMode.NONE, pageNumbers = false)
        assertParity(stream, geometry, BrailleWrapMode.NONE, pageNumbers = true)
    }
}
