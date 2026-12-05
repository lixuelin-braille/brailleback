/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 汉字版反译的纯逻辑单测：边界（空方、换行、换页）、不确定标问号、明眼字符保留、
 * 八点方原样交给翻译表、行尾补空方被清掉。
 */

package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Test

class BrailleBackTranslationTest {

    /** 假翻译表：点位字节列表 → 汉字；未登记的组合返回 null（等价于真表「没有这组点位」）。 */
    private fun fake(dict: Map<List<Byte>, String>): (ByteArray) -> String? = { cells ->
        dict[cells.toList()]
    }

    private fun cell(dots: Int): Char = (0x2800 + dots).toChar()

    @Test
    fun wordsAreSeparatedByBlankCells() {
        val result = BrailleBackTranslation.toHanzi(
            "${cell(1)}${cell(0)}${cell(3)}",
            fake(mapOf(listOf<Byte>(1) to "啊", listOf<Byte>(3) to "波")),
        )
        assertEquals("啊 波", result.text)
        assertEquals(0, result.uncertainCount)
    }

    @Test
    fun undefinedCellsBecomeQuestionMarksAndAreCounted() {
        val result = BrailleBackTranslation.toHanzi(
            "${cell(1)}${cell(0)}${cell(2)}",
            fake(mapOf(listOf<Byte>(1) to "啊")),
        )
        assertEquals("啊 ?", result.text)
        assertEquals(1, result.uncertainCount)
    }

    @Test
    fun newlineAndFormFeedBothKeepLineBreaks() {
        val stream = "${cell(1)}\n${cell(1)}\u000C${cell(1)}"
        val result = BrailleBackTranslation.toHanzi(stream, fake(mapOf(listOf<Byte>(1) to "字")))
        assertEquals("字\n字\n字", result.text)
    }

    @Test
    fun plainCharactersAreKeptVerbatim() {
        val result = BrailleBackTranslation.toHanzi("A${cell(1)}", fake(emptyMap()))
        assertEquals("A?", result.text)
    }

    @Test
    fun trailingBlankPaddingIsTrimmedPerLine() {
        val stream = "${cell(1)}${cell(0)}${cell(0)}\n"
        val result = BrailleBackTranslation.toHanzi(stream, fake(mapOf(listOf<Byte>(1) to "字")))
        assertEquals("字\n", result.text)
    }

    @Test
    fun eightDotCellGoesToTranslatorAsFullBits() {
        // 第 8 点单独一方：点位 0x80，必须原样交给翻译表，不能当成「八点以上全丢」。
        var seen: List<Byte>? = null
        val result = BrailleBackTranslation.toHanzi(cell(0x80).toString()) { cells ->
            seen = cells.toList()
            "八"
        }
        assertEquals(listOf<Byte>(0x80.toByte()), seen)
        assertEquals("八", result.text)
    }

    @Test
    fun emptyStreamIsEmptyAndClean() {
        val result = BrailleBackTranslation.toHanzi("", fake(emptyMap()))
        assertEquals("", result.text)
        assertEquals(0, result.uncertainCount)
    }

    @Test
    fun sunshinePrivateUseCellsAreNormalizedFirst() {
        // 阳光书正文落在 U+E234 起：U+E234 对应点位 1，空方是 U+E273。
        val sunDots1 = 0xE234.toChar()
        val sunBlank = 0xE273.toChar()
        val result = BrailleBackTranslation.toHanzi(
            "$sunDots1$sunBlank$sunDots1",
            fake(mapOf(listOf<Byte>(1) to "字")),
        )
        assertEquals("字 字", result.text)
    }
}
