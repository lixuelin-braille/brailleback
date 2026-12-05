/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 目录页：页码换算、引导点排版与 BRF 分页。口径见 docs/201。
 */

package com.linxi.brailleback

import com.linxi.brailleback.reader.ReaderChapters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrailleTocTest {

    private val blank = '\u2800'
    private val cell = '\u2801'

    @Test
    fun pageCellsUseNumberSignAndDigits() {
        assertEquals("\u283C\u2801", BrailleToc.pageCells(1))
        assertEquals("\u283C\u2801\u2803", BrailleToc.pageCells(12))
        assertEquals(BrailleToc.pageCells(1), BrailleToc.pageCells(0))
    }

    @Test
    fun linesPutVolumesFlushAndChaptersIndented() {
        val entries = listOf(
            BrailleToc.Entry("卷一", 1, ReaderChapters.LEVEL_VOLUME),
            BrailleToc.Entry("第一章", 5, ReaderChapters.LEVEL_CHAPTER),
        )
        val lines = BrailleToc.lines(entries, 20) { title -> title.map { cell }.joinToString("") }
        assertEquals(2, lines.size)
        assertEquals(20, lines[0].length)
        assertEquals(20, lines[1].length)
        // 卷顶格、章缩两方。
        assertEquals(cell, lines[0][0])
        assertEquals(blank.toString() + blank, lines[1].substring(0, 2))
        assertEquals(cell, lines[1][2])
        // 页码右端对齐：末格是页码的最后一位。
        assertEquals(BrailleToc.pageCells(1).last(), lines[0].last())
        assertEquals(BrailleToc.pageCells(5).last(), lines[1].last())
        // 至少留两个引导点。
        assertTrue(lines[0].count { it == '\u283C' } >= BrailleToc.MIN_LEADER)
    }

    @Test
    fun longTitleWrapsAndKeepsLeaderAndPageOnLastLine() {
        val entries = listOf(BrailleToc.Entry("很长的章节标题很长的章节标题很长的章节标题", 3, 1))
        val lines = BrailleToc.lines(entries, 20) { title -> title.map { cell }.joinToString("") }
        val page = BrailleToc.pageCells(3)
        assertTrue("长标题必须回行，不能截断成一行", lines.size >= 2)
        lines.forEach { line ->
            assertEquals(20, line.length)
            assertTrue("回行必须与首行同缩进", line.startsWith("$blank$blank"))
        }
        // 页码只出现在最后一行，前面的行不带页码。
        lines.dropLast(1).forEach { assertTrue(!it.endsWith(page)) }
        assertTrue(lines.last().endsWith(page))
    }

    @Test
    fun pagesFollowBodyLayout() {
        // 60 格分 6 段、每段 10 格；10 方宽时一段正好一行，3 行一页。
        val stream = (0 until 6).joinToString("\n") { cell.toString().repeat(10) }
        val sources = List(60) { CellSource(SourceSpan(it, it + 1, "x"), "x") }
        val chapters = listOf(
            ReaderChapters.Chapter("第一章", 0, ReaderChapters.LEVEL_CHAPTER),
            ReaderChapters.Chapter("第二章", 30, ReaderChapters.LEVEL_CHAPTER),
            ReaderChapters.Chapter("第三章", 50, ReaderChapters.LEVEL_CHAPTER),
        )
        val entries = BrailleToc.pageEntries(
            stream = stream,
            chapters = chapters,
            cellSources = sources,
            geometry = PageGeometry(10, 3),
            wrapMode = BrailleWrapMode.WORD,
            pageNumbers = false,
            listCells = emptySet(),
        )
        assertEquals(listOf(1, 2, 2), entries.map { it.page })
    }

    @Test
    fun brfInsertsFormFeedBetweenPages() {
        val entries = (1..3).map { BrailleToc.Entry("第${it}章", it, 1) }
        val brf = BrailleToc.toBrf(entries, 20, 2) { title -> title.map { cell }.joinToString("") }
        assertEquals(1, brf.count { it == '\u000C' })
        assertTrue(brf.contains("\r\n"))
        assertTrue(brf.isNotEmpty())
    }
}
