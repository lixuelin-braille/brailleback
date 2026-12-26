package com.linxi.brailleback.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 254 审查 05 分区简谱修复：
 * - 05-01 延音记号 `-`/`—` 不再把整行挡成未译；超标准时值的延音位计数上报；
 * - 05-07 八度后缀越界夹紧到 0..8 并计数，不抛异常。
 */
class JianpuParserFix254Test {

    @Test
    fun `05-01 一个延音记号按二分音符出方，整行不判未译`() {
        val result = JianpuParser.parse("5 -", MusicBraille.DEFAULT_CELLS_PER_LINE)
        assertEquals(0, result.emptyLines)
        assertFalse(result.brailleText.isBlank())
    }

    @Test
    fun `05-01 三个延音记号按全音符出方`() {
        val result = JianpuParser.parse("5 - - -", MusicBraille.DEFAULT_CELLS_PER_LINE)
        assertEquals(0, result.emptyLines)
        assertFalse(result.brailleText.isBlank())
        assertEquals(0, result.extensionDashes)
    }

    @Test
    fun `05-01 超出全音符的延音位按延续音头重复并计数`() {
        val result = JianpuParser.parse("5 - - - -", MusicBraille.DEFAULT_CELLS_PER_LINE)
        assertEquals(0, result.emptyLines)
        assertEquals(1, result.extensionDashes)
    }

    @Test
    fun `05-01 em dash 延音记号同样识别`() {
        val result = JianpuParser.parse("5 —", MusicBraille.DEFAULT_CELLS_PER_LINE)
        assertEquals(0, result.emptyLines)
        assertFalse(result.brailleText.isBlank())
    }

    @Test
    fun `05-01 前面没有音的延音记号整行未译出`() {
        val result = JianpuParser.parse("- 5", MusicBraille.DEFAULT_CELLS_PER_LINE)
        assertEquals(1, result.emptyLines)
        assertTrue(result.brailleText.isBlank())
    }

    @Test
    fun `05-07 八度后缀越界夹紧到 0 到 8 并计数`() {
        // 四个上点：rawOctave = 8，未越界；五个上点 rawOctave = 9，夹紧到 8。
        val result = JianpuParser.parse("1'''''", MusicBraille.DEFAULT_CELLS_PER_LINE)
        assertEquals(0, result.emptyLines)
        assertEquals(1, result.octaveOverflow)
        assertFalse(result.brailleText.isBlank())
    }

    @Test
    fun `05-07 下点越界同样夹紧`() {
        val result = JianpuParser.parse("1,,,,,", MusicBraille.DEFAULT_CELLS_PER_LINE)
        assertEquals(0, result.emptyLines)
        assertEquals(1, result.octaveOverflow)
    }
}
