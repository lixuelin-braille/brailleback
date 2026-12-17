package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 屏幕分页折行（[BrailleFileDecoder.buildPages]）与点显器阅读对齐：
 * - 行宽已满时优先在空方边界折行（与 `wrapEnd` / `screenAt` 同口径）；
 * - 整行没有任何空方的超长连续串才硬切；
 * - 数字号/大写号等前缀指示符不得留在折行后的行尾。
 */
class BrailleBuildRowsWrapTest {

    private val blank = '\u2800'
    private val prefixNumber = '\u283C' // ⠼ 数字号
    private val prefixCapital = '\u2820' // ⠠ 大写号

    private fun rowsOf(text: String, cellsPerLine: Int): List<String> =
        BrailleFileDecoder.buildPages(text, cellsPerLine, linesPerPage = 1000)
            .first()
            .lines()

    @Test
    fun `长行优先在空方边界折行而不是切在词中间`() {
        val text = "⠁⠁⠁${blank}⠃⠃⠃${blank}⠉⠉⠉"
        val rows = rowsOf(text, cellsPerLine = 7)

        assertEquals("首行应回退到第一个空方边界（含该空方）", "⠁⠁⠁$blank", rows[0])
        assertEquals("剩余单词完整保留在下一行", "⠃⠃⠃${blank}⠉⠉⠉", rows[1])
        assertTrue("折行后不得丢失内容", rows.joinToString("") == text)
    }

    @Test
    fun `整段没有空方的超长串才按行宽硬切`() {
        val text = "⠁".repeat(15)
        val rows = rowsOf(text, cellsPerLine = 4)

        assertEquals(listOf(4, 4, 4, 3), rows.map { it.length })
        assertEquals("硬切也不能丢内容", text, rows.joinToString(""))
    }

    @Test
    fun `行尾不保留单个前缀符号`() {
        val text = "⠁⠁⠁$prefixNumber⠁⠁"
        val rows = rowsOf(text, cellsPerLine = 4)

        assertEquals("前缀号前的内容留在本行", "⠁⠁⠁", rows[0])
        assertEquals("前缀号连同被修饰的下一格推到下一行", "${prefixNumber}⠁⠁", rows[1])
        assertNotEquals("行尾不得是数字号", prefixNumber, rows[0].last())
        assertEquals("内容不得丢失", text, rows.joinToString(""))
    }

    @Test
    fun `连续多个前缀符号一起推到下一行`() {
        val text = "⠁⠁$prefixNumber$prefixCapital⠁⠁"
        val rows = rowsOf(text, cellsPerLine = 4)

        assertEquals(listOf("⠁⠁", "${prefixNumber}${prefixCapital}⠁⠁"), rows)
        assertEquals(text, rows.joinToString(""))
        for (row in rows.filterIndexed { index, _ -> index < rows.lastIndex }) {
            assertTrue("非末行行尾不得是前缀符号", row.last() != prefixNumber && row.last() != prefixCapital)
        }
    }

    @Test
    fun `带缩进段落按空方边界折行且保持行宽`() {
        val text = "${blank}${blank}⠁⠁${blank}⠃⠃${blank}⠉⠉⠉"
        val rows = rowsOf(text, cellsPerLine = 6)

        for (row in rows) {
            assertTrue("行宽超限：${row.length}", row.length <= 6)
        }
        assertEquals("首行保留原缩进两方", 2, rows[0].takeWhile { it == blank }.length)
        assertEquals("按 7.2 节回行顶格", 0, rows[1].takeWhile { it == blank }.length)
        // 折行只移动/保留空方，不得增删可见内容
        assertEquals("折行不得增删内容（含空方与缩进）", text, rows.joinToString(""))
    }

    @Test
    fun `任意行宽下折行不增删内容`() {
        val samples = listOf(
            "⠁⠁⠁${blank}⠃⠃${blank}⠉⠉⠉⠉${blank}⠙",
            "⠁".repeat(11),
            "⠁⠁⠁${prefixNumber}⠁${blank}⠃⠃${prefixCapital}⠃⠃⠃",
            "${prefixNumber}⠁⠁${prefixCapital}⠃⠃${blank}⠉⠉",
        )
        for (text in samples) {
            for (cells in 2..9) {
                val rows = rowsOf(text, cells)
                for (row in rows) {
                    assertTrue("cells=$cells 行宽超限：$row", row.length <= cells)
                }
                assertEquals("cells=$cells 折行后内容变化：$text", text, rows.joinToString(""))
            }
        }
    }
}