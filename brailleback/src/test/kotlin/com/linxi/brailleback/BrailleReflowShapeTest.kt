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

    /** 一段 119 方、词宽 9 方，接近真实段落流的样子（首词不会比一行还长）。 */
    private fun longPara(): String = para(9, 9, 9, 9, 9, 9, 9, 9, 9, 9, 9, 9)

    /** 段落流：一段一行、超长、零缩进 → 段首补两方、段间不插空行。 */
    @Test
    fun flowSourceGetsParagraphIndentWithoutBlankLines() {
        val source = (1..3).joinToString("\n") { longPara() } // 每段 119 方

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

    /** 形态判定必须与点显器方数无关：同一本书换设备，不能换一种排法。 */
    @Test
    fun shapeDetectionDoesNotDependOnDisplayWidth() {
        // 已排版的书：28 方一行、段首两方。16 方设备上以前会被误判成段落流。
        val laidOut = (1..5).joinToString("\n") { "$blank$blank${para(8, 8, 8)}" }
        for (w in listOf(16, 20, 30, 40)) {
            val out = BrailleFileDecoder.reflowUnicodeBraille(laidOut, width = w)
            assertEquals("宽 $w 不该插空行", 0, blankLineCount(out))
            // 只允许原书自带的段首两方，不许再叠一层
            assertTrue("宽 $w 多加了缩进：$out", lines(out).all { it.takeWhile { c -> c == blank }.length <= 2 })
            assertEquals("宽 $w 丢了点位", nonBlank(laidOut), nonBlank(out))
        }

        // 段落流的书：119 方一段，任何方数下都要认成流、段首都补两方
        val flowing = (1..3).joinToString("\n") { longPara() }
        for (w in listOf(16, 30, 40)) {
            val out = BrailleFileDecoder.reflowUnicodeBraille(flowing, width = w)
            assertEquals("宽 $w 段首数不对", 3, lines(out).count { it.startsWith("$blank$blank") })
            assertEquals("宽 $w 不该插空行", 0, blankLineCount(out))
            assertEquals("宽 $w 丢了点位", nonBlank(flowing), nonBlank(out))
        }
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
