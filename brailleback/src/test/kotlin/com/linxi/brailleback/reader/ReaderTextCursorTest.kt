/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback.reader

import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderTextCursorTest {

    // 偏移：第一行(0..2)\n(3) 第二行(4..6)\n(7) 空行\n(8)
    //      第三段首行(9..13)\n(14) 第三段第二行(15..20)\n(21) 空行\n(22) 结尾段(23..25)
    private val stream = "第一行\n第二行\n\n第三段首行\n第三段第二行\n\n结尾段"

    @Test
    fun lineStartFindsOriginalBookLineStart() {
        assertEquals(0, ReaderTextCursor.lineStart(stream, 0))
        assertEquals(0, ReaderTextCursor.lineStart(stream, 2))
        assertEquals(4, ReaderTextCursor.lineStart(stream, 5))
        assertEquals(4, ReaderTextCursor.lineStart(stream, 7))
        assertEquals(9, ReaderTextCursor.lineStart(stream, 12))
        assertEquals(15, ReaderTextCursor.lineStart(stream, 16))
        assertEquals(23, ReaderTextCursor.lineStart(stream, 25))
    }

    @Test
    fun lineEndViewStartShowsLastScreenOfOriginalLine() {
        // 第一行 3 格：窗口 2 格时从第 2 个字开始（显示“一行”）。
        assertEquals(1, ReaderTextCursor.lineEndViewStart(stream, 0, 2))
        // 窗口够宽：仍从行首开始。
        assertEquals(0, ReaderTextCursor.lineEndViewStart(stream, 0, 10))
        // 第三段第二行 6 个格，窗口 3 格时从最后 3 个字“第二行”开始。
        assertEquals(18, ReaderTextCursor.lineEndViewStart(stream, 15, 3))
    }

    @Test
    fun paragraphNavigationUsesBlankLinesAsBreaks() {
        // 段内先回本段开头。
        assertEquals(0, ReaderTextCursor.prevParagraphStart(stream, 5))
        assertEquals(0, ReaderTextCursor.prevParagraphStart(stream, 9))
        // 第二段中间：先回本段开头。
        assertEquals(9, ReaderTextCursor.prevParagraphStart(stream, 10))
        // 段首再往前：跳空行到上一段开头。
        assertEquals(9, ReaderTextCursor.prevParagraphStart(stream, 23))
        // 在开头没有上一段：原地返回。
        assertEquals(0, ReaderTextCursor.prevParagraphStart(stream, 0))

        assertEquals(9, ReaderTextCursor.nextParagraphStart(stream, 0))
        assertEquals(9, ReaderTextCursor.nextParagraphStart(stream, 5))
        assertEquals(23, ReaderTextCursor.nextParagraphStart(stream, 9))
        assertEquals(23, ReaderTextCursor.nextParagraphStart(stream, 16))
        // 在末段没有下一段：原地返回。
        assertEquals(23, ReaderTextCursor.nextParagraphStart(stream, 23))
    }

    @Test
    fun blankLineMovesToAdjacentParagraphs() {
        // 偏移 8 正好是空行所在位置。
        assertEquals(0, ReaderTextCursor.prevParagraphStart(stream, 8))
        assertEquals(9, ReaderTextCursor.nextParagraphStart(stream, 8))
        assertEquals(8, ReaderTextCursor.lineStart(stream, 8))
    }

    @Test
    fun chineseTextSingleNewlineActsAsParagraphBreak() {
        val lines = "第一段\n第二段\n\n第三段\n第四段"
        // 原文中文书每行就是一个译出的段落；空行跳过，不把连续行并成一段。
        assertEquals(4, ReaderTextCursor.nextParagraphStart(lines, 0, true))
        assertEquals(9, ReaderTextCursor.nextParagraphStart(lines, 4, true))
        assertEquals(13, ReaderTextCursor.nextParagraphStart(lines, 9, true))
        assertEquals(13, ReaderTextCursor.nextParagraphStart(lines, 13, true))

        // 段内先回本段行首；在段首再往前到上一段行首。
        assertEquals(4, ReaderTextCursor.prevParagraphStart(lines, 5, true))
        assertEquals(0, ReaderTextCursor.prevParagraphStart(lines, 4, true))
        assertEquals(0, ReaderTextCursor.prevParagraphStart(lines, 0, true))
    }

    @Test
    fun pageEndViewStartShowsLastContentOfCurrentPage() {
        val stream = "aaaa\nbbbb\ncccc\n"
        // 第一页 [0, 10) 含 a、b 两行（末尾换行不算内容）；窗口 4 方时从 b 行开头铺。
        assertEquals(5, ReaderTextCursor.pageEndViewStart(stream, 0, 10, 4))
        // 窗口够宽，整页从页首铺。
        assertEquals(0, ReaderTextCursor.pageEndViewStart(stream, 0, 10, 40))
        // 窗口 3 方时从 b 行第 2 个字开始铺。
        assertEquals(6, ReaderTextCursor.pageEndViewStart(stream, 0, 10, 3))
        // 全空白页安全返回 pageStart。
        assertEquals(0, ReaderTextCursor.pageEndViewStart("\n\n", 0, 2, 4))
    }

    @Test
    fun emptyStreamIsSafe() {
        assertEquals(0, ReaderTextCursor.lineStart("", 0))
        assertEquals(0, ReaderTextCursor.lineEndViewStart("", 0, 40))
        assertEquals(0, ReaderTextCursor.prevParagraphStart("", 0))
        assertEquals(0, ReaderTextCursor.nextParagraphStart("", 0))
    }
}