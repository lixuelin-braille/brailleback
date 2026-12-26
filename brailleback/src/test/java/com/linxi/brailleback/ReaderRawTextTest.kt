package com.linxi.brailleback

import com.googlecode.eyesfree.braille.translate.TranslationResult
import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderRawTextTest {
    private val cellsPerTextChar: (String) -> Int = { text ->
        // 粗模拟：空方 1 格，汉字 2 格。
        text.sumOf { ch -> if (ch == ' ') 1 else 2 }
    }
    private val noPrefix: (Int) -> String = { "" }

    @Test
    fun fitFrom_usesTranslatedCellWidthNotSourceChars() {
        val stream = "一二三四五六七八九十"
        // 一屏 5 格，每字 2 格 → 只能放 2 个字，而不是 5 个字。
        assertEquals(2, ReaderRawText.fitFrom(stream, 0, 5, noPrefix, cellsPerTextChar))
    }

    @Test
    fun nextStart_walksScreenByScreenWithoutSkipping() {
        val stream = "一二三四五六七八九十"
        var at = 0
        val starts = mutableListOf<Int>()
        while (at < stream.length) {
            starts += at
            at = ReaderRawText.nextStart(stream, at, 5, noPrefix, cellsPerTextChar)
        }
        assertEquals(listOf(0, 2, 4, 6, 8), starts)
    }

    @Test
    fun nextStart_skipsParagraphBreakToNextParagraph() {
        val stream = "一二\n三四"
        assertEquals(3, ReaderRawText.nextStart(stream, 0, 5, noPrefix, cellsPerTextChar))
    }

    @Test
    fun previousStart_returnsPreviousScreenStart() {
        val stream = "一二三四五六七八九十"
        // 当前从下标 4 开始，往回一屏应回到 2（"三四"），不能退到 0 跳字。
        assertEquals(2, ReaderRawText.previousStart(stream, 4, 5, noPrefix, cellsPerTextChar))
        assertEquals(0, ReaderRawText.previousStart(stream, 2, 5, noPrefix, cellsPerTextChar))
    }

    @Test
    fun previousStart_fromNextParagraphReturnsLastScreenOfPrevious() {
        val stream = "一二三四\n五六"
        // 上一段 4 字，按 2 字一屏；从下一段开头往回应停在上一段最后一屏（下标 2）。
        assertEquals(2, ReaderRawText.previousStart(stream, 5, 5, noPrefix, cellsPerTextChar))
    }

    @Test
    fun displayText_countsParagraphIndentAgainstWidth() {
        val stream = "一二三"
        val prefixAt: (Int) -> String = { if (it == 0) "  " else "" }
        // 前缀占 2 格，剩 3 格只放得下 1 个汉字（2 格）。
        assertEquals("  一", ReaderRawText.displayText(stream, 0, 5, prefixAt, cellsPerTextChar))
    }

    @Test
    fun paragraphIndentMergesExistingLeadingSpacesIntoTwoCells() {
        val stream = "  一二三四"
        val prefixAt: (Int) -> String = { index ->
            var at = index
            while (at > 0 && stream[at - 1] == ' ') at--
            if (at == 0) "  " else ""
        }
        // 原文开头两个空格被段落标记替代，只保留两格空白；5 格宽能放 1 个汉字。
        assertEquals("  一", ReaderRawText.displayText(stream, 0, 5, prefixAt, cellsPerTextChar))
        assertEquals(1, ReaderRawText.fitFrom(stream, 0, 5, prefixAt, cellsPerTextChar))
        assertEquals(3, ReaderRawText.nextStart(stream, 0, 5, prefixAt, cellsPerTextChar))
        assertEquals("二三", ReaderRawText.displayText(stream, 3, 5, prefixAt, cellsPerTextChar))
        assertEquals(3, ReaderRawText.previousStart(stream, 5, 5, prefixAt, cellsPerTextChar))
        assertEquals(0, ReaderRawText.previousStart(stream, 3, 5, prefixAt, cellsPerTextChar))
    }

    @Test
    fun lineEndViewStart_fitsLastScreenByBrailleCells() {
        val stream = "一二三四五六七八九十"
        // 每字 2 格，一屏 5 格 → 一屏 2 个字；行尾最后一屏从下标 8 开始。
        assertEquals(8, ReaderRawText.lineEndViewStart(
            stream, 0, 5, noPrefix, cellsPerTextChar))
    }

    @Test
    fun lineEndViewStart_staysInsideCurrentLineAndIgnoresTrailingSpaces() {
        val stream = "一二三四  \n五六七八"
        // 第一行内容到「四」为止，宽 5 格只能放最后两个字「三四」。
        assertEquals(2, ReaderRawText.lineEndViewStart(
            stream, 0, 5, noPrefix, cellsPerTextChar))
    }

    @Test
    fun lineEndViewStart_shortLineStartsAtLineStart() {
        val stream = "一二\n三四五六七八九十"
        assertEquals(3, ReaderRawText.lineEndViewStart(
            stream, 3, 42, noPrefix, cellsPerTextChar))
    }

    @Test
    fun pageEndTarget_usesTranslatedCellsWithinCurrentPage() {
        val stream = "一二三四五六七八九十十一十二"
        // 每字 2 格，一屏 5 格 → 一屏 2 个字；这一页截止到下标 10（前 10 个字）。
        val target = ReaderRawText.pageEndTarget(
            stream, 0, 10, 5, noPrefix, cellsPerTextChar)
        assertEquals(8, target.viewStart)
        assertEquals(9, target.lastSourceOffset)
    }

    @Test
    fun pageEndTarget_limitsLastScreenToTheLineContainingPageEnd() {
        val stream = "一二三四五六\n七八九十"
        // 页范围跨两段，页末在第二段的「八」（下标 8），不能从上一段开始铺。
        val target = ReaderRawText.pageEndTarget(
            stream, 0, 9, 5, noPrefix, cellsPerTextChar)
        assertEquals(7, target.viewStart)
        assertEquals(8, target.lastSourceOffset)
    }

    @Test
    fun pageEndTarget_trimsTrailingBlankOnPageEnd() {
        val stream = "一二三四  \n五六  \n"
        val target = ReaderRawText.pageEndTarget(
            stream, 0, stream.length, 5, noPrefix, cellsPerTextChar)
        assertEquals(7, target.viewStart)
        assertEquals(8, target.lastSourceOffset)
    }

    @Test
    fun pageEndTarget_shortPageStartsAtPageStart() {
        val stream = "一二三四五六七八九十"
        val target = ReaderRawText.pageEndTarget(
            stream, 0, 4, 42, noPrefix, cellsPerTextChar)
        assertEquals(0, target.viewStart)
        assertEquals(3, target.lastSourceOffset)
    }

    @Test
    fun emptyStream_isSafe() {
        assertEquals(0, ReaderRawText.fitFrom("", 0, 42, noPrefix, cellsPerTextChar))
        assertEquals(0, ReaderRawText.nextStart("", 0, 42, noPrefix, cellsPerTextChar))
        assertEquals(0, ReaderRawText.previousStart("", 0, 42, noPrefix, cellsPerTextChar))
        assertEquals("", ReaderRawText.displayText("", 0, 42, noPrefix, cellsPerTextChar))
    }

    @Test
    fun rawScreenHistory_backReturnsExactPreviousStart() {
        val next: (Int) -> Int = { from ->
            when (from) {
                9522 -> 9537
                9537 -> 9555
                else -> from + 15
            }
        }
        // 独立重算的 previousStart 会把 9537 退回 9521，比刚才实际起点多带一个字。
        val previous: (Int) -> Int = { from -> if (from == 9537) 9521 else maxOf(0, from - 15) }
        val history = RawScreenHistory()
        assertEquals(9537, history.move(9522, 1, next, previous))
        assertEquals(9522, history.move(9537, -1, next, previous))
        assertEquals(9537, history.move(9522, 1, next, previous))
        assertEquals(9555, history.move(9537, 1, next, previous))
        assertEquals(9537, history.move(9555, -1, next, previous))
        assertEquals(9522, history.move(9537, -1, next, previous))
    }

    @Test
    fun rawScreenHistory_fallbackBackThenForwardReturnsToOriginalStart() {
        val next: (Int) -> Int = { from -> from + 15 }
        // 故意让独立回退偏早，确认第一次回退后 K3 仍按记录回到原来那一屏。
        val previous: (Int) -> Int = { from -> maxOf(0, from - 30) }
        val history = RawScreenHistory()
        assertEquals(30, history.move(60, -1, next, previous))
        assertEquals(60, history.move(30, 1, next, previous))
    }

    @Test
    fun rawScreenHistory_clearDropsStaleRoute() {
        val next: (Int) -> Int = { from -> from + 15 }
        val previous: (Int) -> Int = { from -> maxOf(0, from - 16) }
        val history = RawScreenHistory()
        assertEquals(15, history.move(0, 1, next, previous))
        history.clear()
        // 清理后按普通重算（15 - 16 → 0），不能再退回清理前的 0 记录之外。
        assertEquals(0, history.move(15, -1, next, previous))
    }

    @Test
    fun rawEndCursorCell_fullScreenStopsOnLastChar() {
        val render = rawRender("一二", cellCount = 42, map = IntArray(42) { it / 21 })
        assertEquals(41, rawEndCursorCell(render, displayCells = 42))
    }

    @Test
    fun rawEndCursorCell_notFullStopsOnBlankCellAfterText() {
        val render = rawRender("一二", cellCount = 40, map = IntArray(40) { minOf(it / 20, 1) })
        assertEquals(40, rawEndCursorCell(render, displayCells = 42))
    }

    @Test
    fun rawEndCursorCell_trailingBlankInsideScreenUsedFirst() {
        val render = rawRender("一二  ", cellCount = 42, map = IntArray(42) { minOf(it / 10, 3) })
        assertEquals(20, rawEndCursorCell(render, displayCells = 42))
    }

    private fun rawRender(text: String, cellCount: Int, map: IntArray): RawScreenRender =
        RawScreenRender(
            slice = RawScreenText(text = text, bodyStart = 0, prefixLength = 0),
            translation = TranslationResult(
                cells = ByteArray(cellCount),
                textToBraillePositions = IntArray(0),
                brailleToTextPositions = map,
                cursorPosition = -1,
            ),
        )
}