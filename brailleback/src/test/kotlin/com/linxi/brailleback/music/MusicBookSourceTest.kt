/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 「音乐文档 → 虚拟书」三件套口径：块＝原文一行，盲文格逐格挂到块首下标，
 * 与 math/MathBookSourceTest 同一套结构断言；具体点位归 JianpuParserTest。
 */

package com.linxi.brailleback.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicBookSourceTest {

    private val twoMeasureScore = """
        <score-partwise version="4.0"><part-list><score-part id="P1"><part-name>谱例</part-name></score-part></part-list><part id="P1"><measure number="1"><note><pitch><step>C</step><octave>4</octave></pitch><type>quarter</type></note></measure><measure number="2"><note><pitch><step>D</step><octave>4</octave></pitch><type>quarter</type></note><barline location="right"><bar-style>light-heavy</bar-style></barline></measure></part></score-partwise>
    """.trimIndent()

    private fun nonNewline(s: String) = s.count { it != '\n' }

    @Test
    fun `空输入出空书 不崩`() {
        val book = MusicBookSource.build("", MusicKind.JIANPU)
        assertEquals(0, book.lines)
        assertEquals(0, book.cells)
        assertEquals("", book.brailleText)
        assertEquals(0, book.cellPositions.size)
    }

    @Test
    fun `简谱虚拟书 逐格下标与盲文格一一对应`() {
        val book = MusicBookSource.build("1 2 3 | 4 5 6", MusicKind.JIANPU, cellsPerLine = 40)
        assertEquals(MusicKind.JIANPU, book.kind)
        assertTrue(book.cells > 0)
        assertEquals(nonNewline(book.brailleText), book.cellPositions.size)
        assertTrue(book.cellPositions.all { it >= 0 && it < book.sourceText.length })
    }

    @Test
    fun `MusicXML 摘要一行一小节 盲文格非空`() {
        val book = MusicBookSource.build(twoMeasureScore, MusicKind.MUSICXML, cellsPerLine = 40)
        assertEquals(MusicKind.MUSICXML, book.kind)
        assertTrue(book.cells > 0)
        assertEquals(2, book.lines)
        assertTrue(book.sourceText.contains("小节 1: C4"))
        assertTrue(book.sourceText.contains("小节 2: D4"))
        assertEquals(nonNewline(book.brailleText), book.cellPositions.size)
        assertTrue(book.cellPositions.all { it >= 0 && it < book.sourceText.length })
    }

    @Test
    fun `折行 40 与 16 每行都不超宽`() {
        val jianpu = "1 2 3 4 5 6 7 | 1 2 3 4 5 6 7 | 1 2 3 4 5 6 7"
        for (width in listOf(40, 16)) {
            val book = MusicBookSource.build(jianpu, MusicKind.JIANPU, cellsPerLine = width)
            book.brailleText.split('\n').forEach { line ->
                assertTrue("宽 $width 下行超宽：${line.length}", line.length <= width)
            }
            assertEquals(nonNewline(book.brailleText), book.cellPositions.size)
        }
    }

    @Test
    fun `非法 XML 不出点位也不抛异常`() {
        val book = MusicBookSource.build("<score-partwise><note>", MusicKind.MUSICXML)
        assertEquals(0, book.cells)
        assertTrue(book.brailleText.isEmpty())
    }
}
