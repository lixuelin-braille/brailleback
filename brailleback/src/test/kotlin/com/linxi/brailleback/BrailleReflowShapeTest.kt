/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * Bword（Unicode 盲文）两种形态的分流重排单测：已排版的书不许被打散，
 * 段落流的书必须把段落认回来。
 */

package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrailleReflowShapeTest {

    private val blank = '\u2800'

    private fun word(n: Int): String = "⠁".repeat(n)

    private fun para(vararg lens: Int): String = lens.joinToString(blank.toString()) { word(it) }

    private fun lines(s: String): List<String> = s.split('\n')

    private fun nonBlank(s: String): String = s.filter { it != blank && it != '\n' }

    private fun maxCells(s: String): Int = lines(s).maxOf { l -> l.count { it != blank } }

    private fun blankLineCount(s: String): Int = lines(s).count { l -> l.isEmpty() || l.all { it == blank } }

    /** 段落流：一段一行、超长、零缩进 → 段首补两方、段间不插空行。 */
    @Test
    fun flowSourceGetsParagraphIndentWithoutBlankLines() {
        val source = (1..3).joinToString("\n") { para(9, 9, 9) } // 每段 29 方，16 方显器装不下

        val out = BrailleFileDecoder.reflowUnicodeBraille(source, width = 16)

        assertEquals(nonBlank(source), nonBlank(out))
        assertTrue("行宽越界：${maxCells(out)}", maxCells(out) <= 16)
        assertEquals("段间不该插空行", 0, blankLineCount(out))
        // 三段 → 三处段首，各空两方
        val starts = lines(out).count { it.startsWith("$blank$blank") }
        assertEquals(3, starts)
    }

    /** 已排版：行就是成品行，不许插空行、不许改缩进。 */
    @Test
    fun laidOutSourceIsLeftAlone() {
        val source = listOf(
            "$blank$blank${para(6, 6, 6)}",
            "$blank$blank${para(6, 6, 6)}",
            "$blank$blank${para(5, 5)}"
        ).joinToString("\n")

        val out = BrailleFileDecoder.reflowUnicodeBraille(source, width = 30)

        assertEquals(source, out)
        assertEquals(0, blankLineCount(out))
    }

    /** 已排版但行超出点显器方数：折行、续行顶格，段数不变。 */
    @Test
    fun laidOutSourceWrapsOnlyOverlongLines() {
        val source = "$blank$blank${para(10, 10, 10, 10)}" // 42 方，16 方显器装不下

        val out = BrailleFileDecoder.reflowUnicodeBraille(source, width = 16)

        assertEquals(nonBlank(source), nonBlank(out))
        assertTrue(maxCells(out) <= 16)
        assertTrue("首行要保住段首缩进", lines(out).first().startsWith("$blank$blank"))
        assertFalse("续行要顶格", lines(out)[1].startsWith(blank))
    }

    /** 行尾补位空方必须清掉。 */
    @Test
    fun trailingPadBlanksAreStripped() {
        val source = "${word(6)}$blank$blank$blank\n$blank$blank${word(4)}"

        val out = BrailleFileDecoder.reflowUnicodeBraille(source, width = 30)

        assertEquals(listOf(word(6), "$blank$blank${word(4)}"), lines(out))
    }

    /** 连续空行最多留两行。 */
    @Test
    fun longBlankRunsAreCappedAtTwo() {
        val source = "${word(5)}\n\n\n\n\n${word(5)}"

        val out = BrailleFileDecoder.reflowUnicodeBraille(source, width = 30)

        assertEquals(2, blankLineCount(out))
        assertEquals(2, lines(out).size - 2)
    }

    /** 段落流重排一遍后再喂回去，不能再变（形态判定要收敛，不能来回抖）。 */
    @Test
    fun flowOutputIsStableWhenReflowedAgain() {
        val source = (1..4).joinToString("\n") { para(9, 9, 9) }

        val once = BrailleFileDecoder.reflowUnicodeBraille(source, width = 16)
        val twice = BrailleFileDecoder.reflowUnicodeBraille(once, width = 16)

        assertEquals(once, twice)
    }
}
