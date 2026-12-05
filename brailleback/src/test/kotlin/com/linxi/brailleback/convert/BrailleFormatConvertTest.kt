/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 盲文格式转换：纯逻辑单测（三向互转、8 点保留、补位清理、BRF 换行）。
 */

package com.linxi.brailleback.convert

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrailleFormatConvertTest {

    private val hexA = '\u2801'   // 点 1
    private val hexB = '\u2802'   // 点 2
    private val blank = '\u2800'
    private val sevenDot = '\u2840' // 点位 64（点 7），三种目标格式都放不下

    @Test
    fun detectsThreeFormatsAndPlainText() {
        assertEquals(BrailleFormat.UNICODE, BrailleFormatConvert.detect("$hexA$hexB"))
        // 纯大写字母短串必须认成 BRF：这是工具箱最典型的输入，
        // 阅读器那套「非字母符号 > 12%」的启发式会把它误判成普通文本。
        assertEquals(BrailleFormat.BRF, BrailleFormatConvert.detect("HELLO"))
        assertEquals(BrailleFormat.BRF, BrailleFormatConvert.detect("#A"))
        assertEquals(BrailleFormat.SUNSHINE, BrailleFormatConvert.detect("\uE234\uE273"))
        // 含小写字母 = 明眼英文，不按 BRF 处理。
        assertNull(BrailleFormatConvert.detect("Hello"))
        assertNull(BrailleFormatConvert.detect("这是一段普通汉字"))
    }

    @Test
    fun unicodeToBrfUsesNabccAndSpaceForBlank() {
        // 点位 1 → 'A'，点位 2 → '1'（NABCC 的数字行，不是 'B'——'B' 是点位 3）。
        val out = BrailleFormatConvert.convert("$hexA$blank$hexB", BrailleFormat.BRF)
        assertEquals("A 1", out.text)
        assertEquals(2, out.cells)
    }

    @Test
    fun brfRoundTripsBackToSameUnicodeCells() {
        val brf = BrailleFormatConvert.convert("$hexA$hexB", BrailleFormat.BRF).text
        assertEquals("A1", brf)
        val back = BrailleFormatConvert.convert(brf, BrailleFormat.UNICODE)
        assertEquals("$hexA$hexB", back.text)
        assertEquals(2, back.cells)
    }

    @Test
    fun sunshineRoundTripsToSameCells() {
        val sun = BrailleFormatConvert.convert("$hexA$hexB", BrailleFormat.SUNSHINE)
        assertEquals("\uE234\uE235", sun.text)
        val back = BrailleFormatConvert.convert(sun.text, BrailleFormat.UNICODE)
        assertEquals("$hexA$hexB", back.text)
    }

    @Test
    fun eightDotCellsAreKeptAndCounted() {
        val brf = BrailleFormatConvert.convert(sevenDot.toString(), BrailleFormat.BRF)
        assertEquals(sevenDot.toString(), brf.text)
        assertEquals(1, brf.eightDot)

        val sun = BrailleFormatConvert.convert(sevenDot.toString(), BrailleFormat.SUNSHINE)
        assertEquals(sevenDot.toString(), sun.text)
        assertEquals(1, sun.eightDot)
    }

    @Test
    fun trailingBlankCellsAreTrimmedAndCounted() {
        val out = BrailleFormatConvert.convert("$hexA$blank$blank\n$hexB$blank", BrailleFormat.UNICODE)
        assertEquals("$hexA\n$hexB", out.text)
        assertEquals(3, out.trimmedBlanks)
    }

    @Test
    fun brfOutputUsesCrlf() {
        val out = BrailleFormatConvert.convert("$hexA\n$hexB", BrailleFormat.BRF)
        assertEquals("A\r\n1", out.text)
        assertTrue(out.text.contains("\r\n"))
    }

    @Test
    fun plainHanziIsKeptAndCounted() {
        val out = BrailleFormatConvert.convert("$hexA 汉", BrailleFormat.UNICODE)
        assertEquals("$hexA 汉", out.text)
        assertEquals(1, out.cells)
        assertEquals(1, out.plainChars)
    }
}
