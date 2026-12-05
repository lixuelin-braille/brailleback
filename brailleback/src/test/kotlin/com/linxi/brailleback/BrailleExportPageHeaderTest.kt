/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * BRF 页眉单测：页码占每页第一行、居中对齐、正文容量少一行、页数按同一容量算，
 * 以及「不开页码」时逐字节保持旧行为。
 */

package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrailleExportPageHeaderTest {

    private fun cell(dots: Int): Char = (0x2800 + dots).toChar()

    /** 六行、每行三个点位 1（NABCC 里是 `A`（六点制大写字母））。 */
    private fun sixLines(): String = (1..6).joinToString("\n") { "${cell(1)}${cell(1)}${cell(1)}" }

    @Test
    fun headerStartsEveryPageAndStealsOneContentLine() {
        val geometry = PageGeometry(columns = 10, linesPerPage = 4)
        val brf = BrailleExporter.export(
            sixLines(), BrailleExportFormat.BRF, geometry,
            pageHeader = { _ -> cell(1).toString() },
        ).content
        val pages = brf.split('\u000C')
        assertEquals("应切成两页", 2, pages.size)
        pages.forEach { page ->
            val lines = page.replace("\r\n", "\n").trimStart('\n').split('\n')
            // 页眉 1 行 + 正文 3 行
            assertEquals(4, lines.size)
            assertEquals("页眉居中：10 方里 1 方，左补 4 个空格", "    A", lines[0])
        }
        assertTrue("第二页页眉后仍是正文", pages[1].contains("AAA"))
    }

    @Test
    fun withoutHeaderBytesStayAsBefore() {
        val geometry = PageGeometry(columns = 10, linesPerPage = 4)
        val brf = BrailleExporter.export(sixLines(), BrailleExportFormat.BRF, geometry).content
        // 旧行为：4 行一页，页间是 FF + CRLF，末页不挂 FF。
        assertEquals(
            "AAA\r\nAAA\r\nAAA\r\nAAA\u000C\r\nAAA\r\nAAA",
            brf,
        )
    }

    @Test
    fun pageCountUsesTheSameContentCapacity() {
        val geometry = PageGeometry(columns = 10, linesPerPage = 4)
        val stream = (1..12).joinToString("\n") { "${cell(1)}${cell(1)}${cell(1)}" }
        assertEquals("每页 4 行：12 行 3 页", 3,
            BrailleExporter.pageCount(stream, geometry, BrailleWrapMode.WORD, pageNumbers = false))
        assertEquals("页眉吃掉一行：每页 3 行，12 行 4 页", 4,
            BrailleExporter.pageCount(stream, geometry, BrailleWrapMode.WORD, pageNumbers = true))
    }

    @Test
    fun tinyPageKeepsAtLeastOneContentLine() {
        val geometry = PageGeometry(columns = 10, linesPerPage = 1)
        val brf = BrailleExporter.export(
            sixLines(), BrailleExportFormat.BRF, geometry,
            pageHeader = { _ -> cell(1).toString() },
        ).content
        // 1 行一页时保底仍排一行正文，不能只剩页眉。
        assertTrue(brf.contains("AAA"))
        assertEquals(6, brf.split('\u000C').size)
    }
}
