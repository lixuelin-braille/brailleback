/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback.reader

/**
 * 阅读流的「原书行 / 段落」边界计算（纯函数，便于单测）。
 *
 * 阅读流约定（见 BrailleFileDecoder.toReadingStream）：
 * - 每一行源文本是一行，行与行之间一个换行符 `\n`；
 * - 连续空行折叠成一个空行，空行表现为相邻两个换行符之间没有内容（即 `\n\n`）；
 * - 段落 = 由空行隔开的非空行组（与作者原有的「空行当段落断点」约定一致）。
 */
object ReaderTextCursor {

    private fun isBlankChar(c: Char): Boolean =
        c == ' ' || c == '\t' || c == '\r' || c == '\u00A0' || c == '\u2800'

    private fun isPageTrailingBlank(c: Char): Boolean =
        c == '\n' || c == '\r' || c == '\u2800' || c == ' ' || c == '\t' || c == '\u00A0'

    private fun lineEnd(stream: CharSequence, lineStart: Int): Int {
        var i = lineStart.coerceIn(0, stream.length)
        while (i < stream.length && stream[i] != '\n') i++
        return i
    }

    private fun isBlankLine(stream: CharSequence, lineStart: Int, lineEnd: Int): Boolean {
        for (i in lineStart until lineEnd) {
            if (!isBlankChar(stream[i])) return false
        }
        return true
    }

    private fun lineStartOf(stream: CharSequence, offset: Int): Int {
        if (stream.isEmpty()) return 0
        var pos = offset.coerceIn(0, stream.length - 1)
        // 偏移落在行尾换行符上时算作上一行（行尾）；落在连续换行的后一个上时，
        // 说明这一格正是空行本身，按空行处理。
        if (stream[pos] == '\n' && pos > 0 && stream[pos - 1] != '\n') pos -= 1
        var i = pos
        while (i > 0 && stream[i - 1] != '\n') i--
        return i
    }

    private fun prevLineStart(stream: CharSequence, lineStart: Int): Int {
        if (lineStart <= 0) return -1
        // lineStart 指向本行第一个字符，它前一个字符是换行符。
        var end = lineStart - 1
        var start = end
        while (start > 0 && stream[start - 1] != '\n') start--
        return start.coerceAtMost(end)
    }

    private fun nextLineStart(stream: CharSequence, lineStart: Int): Int {
        val end = lineEnd(stream, lineStart)
        if (end >= stream.length) return -1
        return end + 1
    }

    /**
     * 当前页末尾显示时，窗口从哪里开始铺：
     * 把这一页最后一个非空白内容放在窗口末尾（整页不足一屏就从页首铺）。
     * 用于 K1+K3 之外的下一页边界键：跳到当前这一页的结尾，不是整本书末尾。
     */
    fun pageEndViewStart(
        stream: CharSequence,
        pageStart: Int,
        pageEndExclusive: Int,
        windowCells: Int,
    ): Int {
        if (stream.isEmpty()) return 0
        val start = pageStart.coerceIn(0, stream.length)
        val end = pageEndExclusive.coerceIn(start, stream.length)
        var contentEnd = end
        while (contentEnd > start && isPageTrailingBlank(stream[contentEnd - 1])) contentEnd--
        if (contentEnd <= start) return start
        val width = windowCells.coerceAtLeast(1)
        return (contentEnd - width).coerceAtLeast(start)
    }

    /** 当前偏移所在行的开头。 */
    fun lineStart(stream: CharSequence, offset: Int): Int {
        if (stream.isEmpty()) return 0
        return lineStartOf(stream, offset)
    }

    /**
     * 跳到本行末尾时，窗口从哪里开始铺：
     * 把这一行最后一个非空白字符放在窗口最后一格（整行不足一屏就从行首铺）。
     */
    fun lineEndViewStart(stream: CharSequence, offset: Int, windowCells: Int): Int {
        if (stream.isEmpty()) return 0
        val ls = lineStartOf(stream, offset)
        val le = lineEnd(stream, ls)
        var contentEnd = le
        while (contentEnd > ls && isBlankChar(stream[contentEnd - 1])) contentEnd--
        if (contentEnd <= ls) return ls
        val width = windowCells.coerceAtLeast(1)
        return (contentEnd - width).coerceAtLeast(ls)
    }

    /** 从 [lineStart] 所在非空段往上走到本段第一行行首。 */
    private fun paragraphStartOfLine(stream: CharSequence, lineStart: Int): Int {
        var start = lineStart
        var prev = prevLineStart(stream, start)
        while (prev >= 0) {
            val prevEnd = lineEnd(stream, prev)
            if (isBlankLine(stream, prev, prevEnd)) break
            start = prev
            prev = prevLineStart(stream, start)
        }
        return start
    }

    /**
     * 上一段开头：
     * - 在段落中间：先回到本段开头；
     * - 已在段首或空行上：跳过空行，回到上一段的开头；
     * - 前面没有上一段：返回原偏移（调用方可据此播报「已到开头」）。
     */
    fun prevParagraphStart(
        stream: CharSequence,
        offset: Int,
        singleLineParagraphs: Boolean = false,
    ): Int {
        if (stream.isEmpty()) return offset
        val clamped = offset.coerceIn(0, stream.length)
        val ls = lineStartOf(stream, clamped.coerceAtMost(stream.length - 1))
        val le = lineEnd(stream, ls)
        val blank = isBlankLine(stream, ls, le)
        if (!blank) {
            if (singleLineParagraphs) {
                if (clamped > ls) return ls
            } else {
                val paraStart = paragraphStartOfLine(stream, ls)
                if (clamped > paraStart) {
                    return paraStart
                }
            }
        }
        var cursorLine = if (blank) ls else prevLineStart(stream, ls)
        while (cursorLine >= 0) {
            val end = lineEnd(stream, cursorLine)
            if (!isBlankLine(stream, cursorLine, end)) {
                return if (singleLineParagraphs) cursorLine else paragraphStartOfLine(stream, cursorLine)
            }
            cursorLine = prevLineStart(stream, cursorLine)
        }
        return offset
    }

    /**
     * 下一段开头：
     * - 在当前段内：跳到下一个非空段的开头；
     * - 在空行上：跳到下一个非空段的开头；
     * - 后面没有下一段：返回原偏移。
     */
    fun nextParagraphStart(
        stream: CharSequence,
        offset: Int,
        singleLineParagraphs: Boolean = false,
    ): Int {
        if (stream.isEmpty()) return offset
        val clamped = offset.coerceIn(0, stream.length)
        val ls = lineStartOf(stream, clamped.coerceAtMost(stream.length - 1))
        val le = lineEnd(stream, ls)
        val inNonBlankParagraph = !isBlankLine(stream, ls, le)
        var cursorLine = ls
        if (singleLineParagraphs) {
            // 中文文本的翻译流里每一行就是一个段落，空行只是段间空行。
            cursorLine = nextLineStart(stream, ls)
        } else if (inNonBlankParagraph) {
            // 先走出当前非空段（连续非空行的最后一行），再跳过空行找下一段。
            cursorLine = nextLineStart(stream, ls)
            while (cursorLine >= 0) {
                val end = lineEnd(stream, cursorLine)
                if (isBlankLine(stream, cursorLine, end)) break
                cursorLine = nextLineStart(stream, cursorLine)
            }
        }
        while (cursorLine in 0 until stream.length) {
            val end = lineEnd(stream, cursorLine)
            if (!isBlankLine(stream, cursorLine, end)) {
                return cursorLine
            }
            cursorLine = nextLineStart(stream, cursorLine)
        }
        return offset
    }
}
