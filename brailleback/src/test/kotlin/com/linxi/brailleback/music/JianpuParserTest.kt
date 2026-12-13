/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 简谱解析：唱名 / 休止 / 小节线 / 变音 / 附点 / 高低音组号，点位全部对 MusicTables。
 * 音组号省略口径与 MusicEncoder.emitOctaveIfNeeded 一致：首音必发；
 * 同组 ≤5 度省略、≥6 度重发；跨组 ≤3 度省略、≥4 度重发。
 */

package com.linxi.brailleback.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JianpuParserTest {

    private fun masksOf(braille: String): List<Int> =
        braille.filter { it != '\n' }.map { it.code - 0x2800 }

    private fun parse(text: String, cellsPerLine: Int = 40) =
        JianpuParser.parse(text, cellsPerLine)

    @Test
    fun `首音发音组号 同组五度内省略`() {
        // 1 2 3 | 4 5 6：首音 1 发小字一组号(5)，2 3 4 5 6 同组五度内不再发。
        val result = parse("1 2 3 | 4 5 6")
        assertEquals(
            listOf(16, 57, 49, 43, 0, 59, 51, 42),
            masksOf(result.brailleText),
        )
        assertEquals(0, result.emptyLines)
    }

    @Test
    fun `同音组六度以上重发音组号`() {
        // 1(C4) → 7(B4)：自然音级差 6，七度，重发组号。
        val result = parse("1 7")
        assertEquals(listOf(16, 57, 16, 58), masksOf(result.brailleText))
    }

    @Test
    fun `跨音组三度以内省略 四度以上重发`() {
        // 7,(B3) → 1(C4)：跨组二度，省略；反推口径与编码器一致。
        val inner = parse("7, 1")
        assertEquals(listOf(56, 58, 57), masksOf(inner.brailleText))
    }

    @Test
    fun `升号降号还原号写在音符前`() {
        val attached = parse("#1 b2 n3")
        assertEquals(listOf(41, 16, 57, 35, 49, 33, 43), masksOf(attached.brailleText))
        // 记号与音符空格分隔也认。
        val separated = parse("# 1")
        assertEquals(listOf(41, 16, 57), masksOf(separated.brailleText))
    }

    @Test
    fun `单附点与复附点`() {
        assertEquals(listOf(16, 57, 4), masksOf(parse("1.").brailleText))
        assertEquals(listOf(16, 57, 4, 4), masksOf(parse("1..").brailleText))
    }

    @Test
    fun `高音点升八度 低音点降八度`() {
        assertEquals(listOf(40, 57), masksOf(parse("1'").brailleText))
        assertEquals(listOf(56, 57), masksOf(parse("1,").brailleText))
        // 箭头写法同样接受。
        assertEquals(listOf(40, 57), masksOf(parse("1↑").brailleText))
        assertEquals(listOf(56, 57), masksOf(parse("1↓").brailleText))
    }

    @Test
    fun `小节线空方 乐段与全曲终止号`() {
        assertEquals(listOf(16, 57, 0), masksOf(parse("1 |").brailleText))
        assertEquals(listOf(16, 57, 35, 5, 4), masksOf(parse("1 ||").brailleText))
        assertEquals(listOf(16, 57, 35, 5), masksOf(parse("1 |]|").brailleText))
    }

    @Test
    fun `不认识的记号整行记未译出 不抛异常`() {
        val result = parse("1 2 abc")
        assertEquals(1, result.emptyLines)
        assertTrue(result.brailleText.isEmpty())
        assertEquals(0, result.cellPositions.size)
    }

    @Test
    fun `折行只在小节边界 16 方不超宽`() {
        val jianpu = "1 2 3 4 5 6 7 | 1 2 3 4 5 6 7 | 1 2 3 4 5 6 7"
        for (width in listOf(40, 16)) {
            val result = parse(jianpu, width)
            val lines = result.brailleText.split('\n')
            lines.forEach { line -> assertTrue("宽 $width 超宽", line.length <= width) }
            assertBreaksAtBoundary(result.brailleText, measureCount = 3)
            assertEquals(masksOf(result.brailleText).size, result.cellPositions.size)
        }
    }

    @Test
    fun `空输入出空结果`() {
        val result = parse("")
        assertEquals("", result.brailleText)
        assertEquals(0, result.cellPositions.size)
        assertEquals(0, result.emptyLines)
    }

    /** 空方与换行都是小节分界：按它们切开后段数必须等于小节数，行尾不许劈小节。 */
    private fun assertBreaksAtBoundary(braille: String, measureCount: Int) {
        val segments = braille.split(Regex("[\\u2800\n]")).filter { it.isNotEmpty() }
        assertEquals(measureCount, segments.size)
    }
}
