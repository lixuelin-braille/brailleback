/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * Unicode 盲文（U+2800 系列）按点显器方数重排的单测（纯 JVM）。
 * 覆盖：行宽不越界、一方不丢、词不被拆、空行与段首缩进保留、超宽词硬切、
 * 幂等性与窄显器的页码阈值。
 */

package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrailleReflowUnicodeTest {

    private val blank = '\u2800'

    /** 造一个「词」：n 个点 1 的方，代表一坨连续点位。 */
    private fun word(n: Int): String = "⠁".repeat(n)

    /** 造一段：词之间用一个空方分隔。 */
    private fun para(vararg lens: Int): String = lens.joinToString(blank.toString()) { word(it) }

    /** 只留点位，丢掉空方与换行：重排前后必须完全一致，否则就是吞字。 */
    private fun nonBlank(s: String): String = s.filter { it != blank && it != '\n' }

    private fun lines(s: String): List<String> = s.split('\n')

    private fun maxNonBlankLine(s: String): Int = lines(s).maxOf { it.count { c -> c != blank } }

    @Test
    fun rewraps30To16WithoutLosingCells() {
        // 模拟 Bword 原书：30 方一行，段内是 4～7 方的词。
        val source = (1..12).joinToString("\n") { para(4, 5, 6, 7) }

        val out = BrailleFileDecoder.reflowUnicodeBraille(source, width = 16)

        assertEquals(nonBlank(source), nonBlank(out))
        assertTrue("行宽越界：${maxNonBlankLine(out)}", maxNonBlankLine(out) <= 16)
        // 22 方一段在 16 方显器上必然折成两行：12 段至少 24 行。
        assertTrue(lines(out).size >= 24)
    }

    @Test
    fun neverSplitsAWord() {
        val source = para(6, 6, 6, 6)
        val out = BrailleFileDecoder.reflowUnicodeBraille(source, width = 13)

        for (line in lines(out)) {
            val words = line.split(blank).filter { it.isNotEmpty() }
            for (w in words) {
                // 每个装出来的词都必须是原词之一，长度只能是 6
                assertEquals(6, w.length)
            }
        }
        assertEquals(nonBlank(source), nonBlank(out))
    }

    @Test
    fun keepsBlankLinesAndParagraphIndent() {
        val source = "${blank}${blank}${para(5, 5)}\n\n${blank}${blank}${para(5, 5)}"
        val out = BrailleFileDecoder.reflowUnicodeBraille(source, width = 20)

        assertTrue("空行没保留", out.contains("\n\n"))
        val bodyLines = lines(out).filter { it.isNotBlank() && it.any { c -> c != blank } }
        assertEquals(2, bodyLines.size)
        for (line in bodyLines) {
            assertTrue("段首两方缩进丢了：$line", line.startsWith("$blank$blank"))
        }
    }

    @Test
    fun hardSplitsOverlongRun() {
        // 一整串 40 方没有空方可断
        val source = word(40)
        val out = BrailleFileDecoder.reflowUnicodeBraille(source, width = 16)

        assertEquals(nonBlank(source), nonBlank(out))
        for (line in lines(out)) {
            assertTrue("硬切后仍然超宽：${line.length}", line.length <= 16)
        }
        // 40 方按 16 方切：16 + 16 + 8
        assertEquals(listOf(16, 16, 8), lines(out).map { it.length })
    }

    @Test
    fun isIdempotentWhenWidthMatches() {
        val source = (1..5).joinToString("\n") { para(4, 5, 6, 7) }
        val once = BrailleFileDecoder.reflowUnicodeBraille(source, width = 30)
        val twice = BrailleFileDecoder.reflowUnicodeBraille(once, width = 30)

        assertEquals(once, twice)
        assertTrue(maxNonBlankLine(once) <= 30)
    }

    @Test
    fun narrowDisplayDoesNotSwallowShortTailLines() {
        // 16 方显器：段落最后一行只剩 3 方，不能被页码阈值整段并走
        val source = para(5, 5, 5, 3)
        val out = BrailleFileDecoder.reflowUnicodeBraille(source, width = 16)

        assertEquals(nonBlank(source), nonBlank(out))
        assertTrue(maxNonBlankLine(out) <= 16)
    }
}
