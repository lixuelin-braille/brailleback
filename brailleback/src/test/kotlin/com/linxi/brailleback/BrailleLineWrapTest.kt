/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 折行内核的纯逻辑单测：按词断不劈字、超宽才硬切、内容一字不丢。 */
class BrailleLineWrapTest {

    private fun cell(dots: Int): Char = (0x2800 + dots).toChar()

    private val blank = cell(0)
    private val a = cell(1)
    private val b = cell(2)
    private val c = cell(3)

    /** 与改造前完全一致的硬切，用于证明 CELL 模式没有漂移。 */
    private fun legacySlice(raw: String, columns: Int): List<String> {
        val out = ArrayList<String>()
        var i = 0
        while (i < raw.length) {
            out.add(raw.substring(i, minOf(i + columns, raw.length)))
            i += columns
        }
        return out
    }

    @Test
    fun cellModeMatchesLegacySlicing() {
        val samples = listOf(
            "",
            a.toString(),
            (1..39).joinToString("") { a.toString() } + blank,
            (1..80).joinToString("") { b.toString() },
            "$a$blank$b$blank$c$blank$a$blank$b$blank$c$blank",
        )
        for (sample in samples) {
            assertEquals("CELL 模式必须与旧硬切逐字符一致",
                legacySlice(sample, 20),
                BrailleLineWrap.wrap(sample, 20, BrailleWrapMode.CELL, blank))
        }
    }

    @Test
    fun wordModeBreaksAtBlankAndKeepsWidth() {
        // 30 个实方 + 空方 + 30 个实方，列宽 40：应在空方处断，而不是第 40 方硬切。
        val raw = (1..30).joinToString("") { a.toString() } + blank +
            (1..30).joinToString("") { b.toString() }
        val lines = BrailleLineWrap.wrap(raw, 40, BrailleWrapMode.WORD, blank)
        assertEquals(2, lines.size)
        assertEquals("第 1 行应停在空方（含空方共 31 方）", 31, lines[0].length)
        assertTrue("第 1 行以空方结尾", lines[0].last() == blank)
        assertTrue("每行不超列宽", lines.all { it.length <= 40 })
        assertEquals("内容必须一字不丢", raw, lines.joinToString(""))
    }

    @Test
    fun wordModeNeverSplitsWordWithRepeatedGaps() {
        // 每 10 方一个空方，列宽 25：每次都该断在空方上，行尾不会停在实方中间。
        val word = (1..10).joinToString("") { a.toString() }
        val raw = (1..6).joinToString(blank.toString()) { word } + blank
        val lines = BrailleLineWrap.wrap(raw, 25, BrailleWrapMode.WORD, blank)
        lines.dropLast(1).forEach { line ->
            assertTrue("整行必须有空方可断，实际行: ${line.length} 方", line.last() == blank)
            assertTrue("不超列宽", line.length <= 25)
        }
        assertEquals(raw, lines.joinToString(""))
    }

    @Test
    fun wordModeFallsBackToHardCutWhenNoBlank() {
        // 整窗都是实方（超长词）：没有断点，只能按列宽硬切。
        val raw = (1..90).joinToString("") { c.toString() }
        val lines = BrailleLineWrap.wrap(raw, 40, BrailleWrapMode.WORD, blank)
        assertEquals(listOf(40, 40, 10), lines.map { it.length })
        assertEquals(raw, lines.joinToString(""))
    }

    @Test
    fun wordModeDoesNotStartLineWithBlank() {
        // 连续两个空方：它们一起留在上一行行尾，下一行从实方开始。
        val raw = (1..20).joinToString("") { a.toString() } + "$blank$blank" +
            (1..20).joinToString("") { b.toString() }
        val lines = BrailleLineWrap.wrap(raw, 40, BrailleWrapMode.WORD, blank)
        assertTrue("下一行不得以空方开头", lines[1].first() != blank)
        assertEquals(raw, lines.joinToString(""))
    }

    @Test
    fun trailingShortLineIsKeptAsIs() {
        val raw = (1..50).joinToString("") { a.toString() }
        val lines = BrailleLineWrap.wrap(raw, 40, BrailleWrapMode.WORD, blank)
        assertEquals(listOf(40, 10), lines.map { it.length })
    }

    @Test
    fun emptyRawProducesNoLine() {
        assertEquals(emptyList<String>(),
            BrailleLineWrap.wrap("", 40, BrailleWrapMode.WORD, blank))
        assertEquals(emptyList<String>(),
            BrailleLineWrap.wrap("", 40, BrailleWrapMode.CELL, blank))
    }

    // ---------- 避头点 / 避尾点（导出路径） ----------

    /** 用「一格一字符」的假流建规则表：空方位置在原文里是半角空格。 */
    private fun rulesFor(stream: String, text: String): BrailleBreakRules? {
        val sources = ArrayList<CellSource>(stream.length)
        for (i in stream.indices) {
            val src = text.getOrNull(i)?.toString()
            sources.add(
                if (src == null || stream[i] == blank) CellSource.NONE
                else CellSource(SourceSpan(i, i + 1, src), src)
            )
        }
        return BrailleBreakRules.fromCellSources(stream.length, text, sources)
    }

    @Test
    fun closingPunctuationNeverStartsLine() {
        // 窗口末端正好落在「，」前的空方：没有避头尾时第 2 行以「，」开头。
        val stream = "一二${blank}三四${blank}，五六"
        val text = "一二 三四 ，五六"
        val rules = rulesFor(stream, text)

        val plain = BrailleLineWrap.wrap(stream, 6, BrailleWrapMode.WORD, blank)
        assertEquals("对照组：没有规则表时第 2 行确实以闭标点开头",
            '，', plain[1].first())

        val lines = BrailleLineWrap.wrap(stream, 6, BrailleWrapMode.WORD, blank, rules)
        assertTrue("第 2 行不得以闭标点开头", lines[1].first() != '，')
        assertTrue("每行不超列宽", lines.all { it.length <= 6 })
        assertEquals("内容一字不丢", stream, lines.joinToString(""))
    }

    @Test
    fun openingPunctuationNeverEndsLine() {
        // CELL 硬切正好切在「（」后面：没有避尾尾时第 1 行以开括号结尾。
        val stream = "一二${blank}三四（五六"
        val text = "一二 三四（五六"
        val rules = rulesFor(stream, text)

        val plain = BrailleLineWrap.wrap(stream, 6, BrailleWrapMode.CELL, blank)
        assertEquals("对照组：硬切让第 1 行以开括号结尾", '（', plain[0].last())

        val lines = BrailleLineWrap.wrap(stream, 6, BrailleWrapMode.CELL, blank, rules)
        assertTrue("第 1 行不得以开括号结尾", lines[0].last() != '（')
        assertTrue("每行不超列宽", lines.all { it.length <= 6 })
        assertEquals("内容一字不丢", stream, lines.joinToString(""))
    }

    @Test
    fun overlongWordWrapsAtSyllableBoundary() {
        // 每字两格（声母+韵母），20 格无空方：7 方一行必然切进音节中间。
        val chars = "一二三四五六七八九十"
        val stream = buildString { for (c in chars) append(c).append(c) }
        val sources = ArrayList<CellSource>(stream.length)
        for (i in stream.indices) {
            val pos = i / 2
            val ch = chars[pos].toString()
            sources.add(CellSource(SourceSpan(pos, pos + 1, ch), ch))
        }
        val rules = BrailleBreakRules.fromCellSources(stream.length, stream, sources)

        val plain = BrailleLineWrap.wrap(stream, 7, BrailleWrapMode.WORD, blank)
        assertEquals("对照组：无音节约束时硬切进音节中间", 7, plain[0].length)

        val lines = BrailleLineWrap.wrap(stream, 7, BrailleWrapMode.WORD, blank, rules)
        assertTrue("每行不超列宽", lines.all { it.length <= 7 })
        assertEquals("内容一格不丢", stream, lines.joinToString(""))
        var offset = 0
        for (l in lines) {
            offset += l.length
            assertEquals("断点必须落在音节起点", 0, offset % 2)
        }
        assertTrue("各行长度应是偶数（整音节）", lines.all { it.length % 2 == 0 })
    }

    @Test
    fun noEarlierBreakKeepsOriginalCut() {
        // 整段没有任何空方：退无可退，必须保持原断点（否则死循环或吞内容）。
        val stream = "一二三四五六，七"
        val rules = rulesFor(stream, stream)
        val lines = BrailleLineWrap.wrap(stream, 6, BrailleWrapMode.CELL, blank, rules)
        assertEquals("退无可退时保持原断点", '，', lines[1].first())
        assertEquals(stream, lines.joinToString(""))
    }

    @Test
    fun retreatNeverProducesBlankOnlyLine() {
        // 行首两个缩进空方，断点在「（」后：退过去只会得到一整行空方，不能退。
        val stream = "${blank}${blank}一二（三"
        val text = "  一二（三"
        val rules = rulesFor(stream, text)
        val lines = BrailleLineWrap.wrap(stream, 5, BrailleWrapMode.CELL, blank, rules)
        assertTrue("不得产出整行空方", lines.none { l -> l.all { it == blank } })
        assertEquals(stream, lines.joinToString(""))
    }
}
