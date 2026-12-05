/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 点位查字的纯逻辑单测：点位串解析的宽容度、坏了怎么记账、一方的读法。
 */

package com.linxi.brailleback.dots

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DotQueryTest {

    /** 1-4-5 → 1 + 8 + 16 = 25（字母 d，也作数字 4）。 */
    private val d = 25

    /** 2-3 → 2 + 4 = 6（数字 6，也作标点 ? 的… 见断言里的说明）。 */
    private val s = 2 + 4

    @Test
    fun parsesHyphenatedAndBareDigits() {
        assertEquals(listOf(d), DotQuery.parse("1-4-5")?.cells)
        assertEquals(listOf(d), DotQuery.parse("145")?.cells)
        assertEquals(0, DotQuery.parse("1-4-5")?.ignored)
    }

    @Test
    fun parsesMultipleCellsWithAnySeparator() {
        assertEquals(listOf(d, s), DotQuery.parse("1-4-5 2-3")?.cells)
        // 顿号是同一个方里的点位分隔；逗号是方与方的分隔。
        assertEquals(listOf(d, s), DotQuery.parse("1、4、5 2、3")?.cells)
        assertEquals(listOf(d, s), DotQuery.parse("1-4-5，2-3")?.cells)
        assertEquals(listOf(d, s), DotQuery.parse("1.4.5/2.3")?.cells)
    }

    @Test
    fun plainTextIsNotDots() {
        assertNull(DotQuery.parse("hello"))
        assertNull(DotQuery.parse("汉"))
        assertNull(DotQuery.parse(""))
    }

    @Test
    fun badDigitOnlyKillsItsOwnCell() {
        val parsed = DotQuery.parse("1-0 2-3")
        assertNotNull(parsed)
        assertEquals(listOf(s), parsed?.cells)
        assertEquals(1, parsed?.ignored)
    }

    @Test
    fun formatsCellsBack() {
        assertEquals("1-4-5", DotQuery.formatCell(d))
        assertEquals("2-3", DotQuery.formatCell(s))
        assertEquals("空", DotQuery.formatCell(0))
        assertEquals("1-4-5 2-3", DotQuery.formatCells(listOf(d, s)))
    }

    @Test
    fun unicodeCellMapping() {
        assertEquals("\u2819", DotQuery.toUnicode(listOf(d)))
        assertEquals("\u2800", DotQuery.toUnicode(listOf(0)))
        // 点 7（64）落在 U+2840，八点区。
        assertEquals("\u2840", DotQuery.toUnicode(listOf(64)))
    }

    @Test
    fun describesBothReadingsOfOneCell() {
        assertEquals(
            "点位 1 既是字母 a，也在数字符后面当 1 用；描述必须把两件事都说出来",
            "字母 a；作数字时 1（前面要有数字符）",
            DotQuery.describe(1),
        )
    }

    @Test
    fun describesBlankAndEightDot() {
        assertEquals("空方", DotQuery.describe(0))
        assertTrue(DotQuery.describe(64), DotQuery.describe(64).contains("7/8 点"))
    }

    @Test
    fun describeCellsOnePerLine() {
        val text = DotQuery.describeCells(listOf(d, s))
        val lines = text.split('\n')
        assertEquals(2, lines.size)
        assertTrue(lines[0], lines[0].startsWith("1-4-5："))
        assertTrue(lines[1], lines[1].startsWith("2-3："))
    }
}
