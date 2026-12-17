/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 「原样保留原书排版」模式单测（纯 JVM）：
 * - 默认关闭时维持既有自动折行/折叠空行；
 * - 开启后保留行首空方、原始换行与全部空行，不自动折行、不补回行缩进；
 * - 与 buildRows 按空方边界折行的修复兼容（默认模式仍按空方折行）。
 */

package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BraillePreserveLayoutTest {

    private val space = '\u2800'

    @Test
    fun `原样阅读流保留行首空方全部空行与原始换行`() {
        val original = "${space}${space}⠁⠁${space}\n\n\n\n${space}${space}⠃⠃"
        val stream = BrailleFileDecoder.toReadingStream(original, preserveLayout = true)

        assertEquals("原样模式不得改行首空方/折叠空行/裁剪首尾", original, stream)

        val auto = BrailleFileDecoder.toReadingStream(original, preserveLayout = false)
        assertNotEquals("默认自动模式应继续折叠空行/裁剪首尾", original, auto)
        assertTrue("默认模式连续空行不超过 2 行", !auto.contains("\n\n\n\n"))
    }

    @Test
    fun `原样屏显不自动折行不补回行缩进且保留空行`() {
        val stream = "  ⠁⠁⠁${space}⠃⠃⠃\n\n⠉⠉"
        val original = BrailleFileDecoder.screenAt(
            stream, 0, cellsPerLine = 5, lines = 5, preserveLayout = true)
        assertEquals("原书三行应原样输出", "  ⠁⠁⠁${space}⠃⠃⠃\n\n⠉⠉", original)

        val auto = BrailleFileDecoder.screenAt(stream, 0, cellsPerLine = 5, lines = 5)
        assertNotEquals("默认模式应按 5 方折行并补回行缩进", original, auto)
        assertTrue("默认模式行宽不超过 5", auto.split('\n').all { it.length <= 5 })
    }

    @Test
    fun `原样屏显超长无空方行也不硬切`() {
        val longLine = "⠁".repeat(12)
        val preserved = BrailleFileDecoder.screenAt(
            longLine, 0, cellsPerLine = 4, lines = 2, preserveLayout = true)
        assertEquals("原样模式不切长行", longLine, preserved)

        val auto = BrailleFileDecoder.screenAt(longLine, 0, cellsPerLine = 4, lines = 2)
        assertEquals("默认模式仍按 4 方硬切", listOf("⠁⠁⠁⠁", "⠁⠁⠁⠁").joinToString("\n"), auto)
    }

    @Test
    fun `原样行表按原始换行给出每行起点`() {
        val stream = "  ⠁⠁\n\n⠃⠃\n"
        val starts = BrailleFileDecoder.lineStarts(
            stream, 0, cellsPerLine = 4, maxLines = 10, preserveLayout = true)
        assertEquals(listOf(0, 5, 6), starts.toList())

        val screen = BrailleFileDecoder.screenAt(
            stream, 0, cellsPerLine = 4, lines = 10, preserveLayout = true)
        assertEquals("行表行数与屏显行数一致", starts.size, screen.split('\n').size)
    }

    @Test
    fun `原样分页保留空行与超宽行且不折叠`() {
        val longLine = "⠁⠁${space}⠃⠃${space}⠉⠉"
        val text = "${space}${space}$longLine\n\n\n\n${space}${space}⠙⠙"
        val pages = BrailleFileDecoder.buildPages(
            text, cellsPerLine = 4, linesPerPage = 100, preserveLayout = true)
        val rows = pages.first().split('\n')

        assertEquals("原样模式下超宽行不折行", longLine, rows.first().trimStart(space))
        assertTrue("超过 2 个连续空行也必须保留", pages.first().contains("\n\n\n\n"))
        assertTrue("行首空方保留", rows.first().startsWith("${space}${space}"))

        // 兼容此前 buildRows 修复：默认模式仍按空方边界折行，不切断词。
        val auto = BrailleFileDecoder.buildPages(longLine, cellsPerLine = 5, linesPerPage = 100)
        val autoRows = auto.first().split('\n')
        assertTrue("默认模式超宽行应折成多行", autoRows.size > 1)
        assertTrue("默认模式每行不超过 5 方", autoRows.all { it.length <= 5 })
        assertEquals("默认模式内容不丢失", longLine, autoRows.joinToString(""))
    }

    @Test
    fun `原样分页尊重换页符且不丢行`() {
        val text = "⠁⠁\n\u000C⠃⠃\n"
        val pages = BrailleFileDecoder.buildPages(
            text, cellsPerLine = 4, linesPerPage = 10, preserveLayout = true)
        assertEquals("换页符应另起一页", 2, pages.size)
        assertEquals("⠁⠁", pages[0])
        assertEquals("⠃⠃", pages[1])
    }
}