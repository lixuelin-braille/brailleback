/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 阅读器的真实段落索引（纯函数，便于单测）。
 *
 * 不再靠每次按键临时猜换行：
 * - TEXT 源（汉字原文流或按段翻译后的盲文流）：每个非空行就是一段，空行跳过；
 * - 盲文/ASCII 源：连续非空行组成一段，空行隔开。
 * 第一段也如实记录，不跳过。段落上下跳转、当前段判断都只查这张表。
 */

package com.linxi.brailleback.reader

class ReaderParagraphIndex internal constructor(
    val starts: IntArray,
    val ends: IntArray,
    val singleLineParagraphs: Boolean,
    val streamLength: Int,
) {
    val size: Int get() = starts.size

    /** 不超过 [offset] 的最后一个段落序号；空流或文字全空返回 -1。 */
    fun indexAtOrBefore(offset: Int): Int {
        if (starts.isEmpty()) return -1
        val target = offset.coerceIn(0, streamLength)
        var lo = 0
        var hi = starts.size - 1
        var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (starts[mid] <= target) {
                ans = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return ans
    }

    fun startOf(offset: Int): Int {
        val i = indexAtOrBefore(offset)
        return if (i >= 0) starts[i] else 0
    }

    fun endOf(offset: Int): Int {
        val i = indexAtOrBefore(offset)
        return if (i >= 0) ends[i] else 0
    }

    /** 当前所在段的段首（在段中间时先回本段段首）；没有上一段返回 null。 */
    fun paragraphStartForPrevious(offset: Int): Int? {
        if (starts.isEmpty()) return null
        val clamped = offset.coerceIn(0, streamLength)
        val i = indexAtOrBefore(clamped)
        if (i < 0) return starts.firstOrNull()
        if (clamped > starts[i] && clamped <= ends[i]) return starts[i]
        if (clamped > ends[i]) return starts[i]
        return starts.getOrNull(i - 1)
    }

    /** 下一段的段首；后面没有段落返回 null。 */
    fun nextParagraphStart(offset: Int): Int? {
        if (starts.isEmpty()) return null
        val clamped = offset.coerceIn(0, streamLength)
        val i = indexAtOrBefore(clamped)
        if (i < 0) return starts.firstOrNull()
        if (clamped < starts[i]) return starts[i]
        if (clamped > ends[i]) {
            // 落在两段之间的空行上：下一段就是 i + 1。
            return starts.getOrNull(i + 1)
        }
        return starts.getOrNull(i + 1)
    }

    companion object {
        private fun isBlankChar(c: Char): Boolean =
            c == ' ' || c == '\t' || c == '\r' || c == '\u00A0' || c == '\u2800'

        private fun isBlankLine(stream: CharSequence, start: Int, end: Int): Boolean {
            for (i in start until end) {
                if (!isBlankChar(stream[i])) return false
            }
            return true
        }

        fun build(
            stream: CharSequence,
            singleLineParagraphs: Boolean,
        ): ReaderParagraphIndex {
            val starts = ArrayList<Int>()
            val ends = ArrayList<Int>()
            if (stream.isNotEmpty()) {
                if (singleLineParagraphs) {
                    // 汉字书：非空行即段，空行跳过。
                    var lineStart = 0
                    while (lineStart <= stream.length) {
                        val newline = indexOfNewline(stream, lineStart)
                        val lineEnd = if (newline < 0) stream.length else newline
                        if (lineEnd > lineStart && !isBlankLine(stream, lineStart, lineEnd)) {
                            starts.add(lineStart)
                            ends.add(lineEnd)
                        }
                        if (newline < 0) break
                        lineStart = newline + 1
                    }
                } else {
                    // 盲文源：连续非空行合并成一段，空行隔开。
                    var groupStart = -1
                    var groupEnd = -1
                    var lineStart = 0
                    while (lineStart <= stream.length) {
                        val newline = indexOfNewline(stream, lineStart)
                        val lineEnd = if (newline < 0) stream.length else newline
                        if (lineEnd > lineStart && !isBlankLine(stream, lineStart, lineEnd)) {
                            if (groupStart < 0) groupStart = lineStart
                            groupEnd = lineEnd
                        } else if (groupStart >= 0) {
                            starts.add(groupStart)
                            ends.add(groupEnd)
                            groupStart = -1
                            groupEnd = -1
                        }
                        if (newline < 0) break
                        lineStart = newline + 1
                    }
                    if (groupStart >= 0) {
                        starts.add(groupStart)
                        ends.add(groupEnd)
                    }
                }
            }
            return ReaderParagraphIndex(
                starts.toIntArray(),
                ends.toIntArray(),
                singleLineParagraphs,
                stream.length,
            )
        }

        private fun indexOfNewline(stream: CharSequence, from: Int): Int {
            var i = from
            while (i < stream.length) {
                if (stream[i] == '\n') return i
                i++
            }
            return -1
        }
    }
}
