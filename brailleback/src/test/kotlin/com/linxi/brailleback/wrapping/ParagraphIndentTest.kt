package com.linxi.brailleback.wrapping

import com.googlecode.eyesfree.braille.translate.TranslationResult
import com.linxi.brailleback.Content
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 无障碍段落排版测试：段首空两方、强制行首、映射与光标平移。
 */
class ParagraphIndentTest {

    /** “第一段。\n\n第二段。”：汉字各占 1 方，换行占 0 方。 */
    private fun twoParagraphs(cursor: Int = -1): TranslationResult = TranslationResult(
        cells = ByteArray(8) { i -> if (i < 4) 0x01 else 0x02 },
        textToBraillePositions = intArrayOf(0, 1, 2, 3, 4, 4, 4, 5, 6, 7),
        brailleToTextPositions = intArrayOf(0, 1, 2, 3, 6, 7, 8, 9),
        cursorPosition = cursor
    )

    @Test
    fun `blank line is a paragraph break but single newline is not`() {
        val text = "第一段。\n\n第二段。"
        assertArrayEquals(intArrayOf(6), ParagraphIndent.findStarts(text))
        assertTrue(ParagraphIndent.findStarts("甲乙\n丙丁").isEmpty())
        // 换行之间夹空格（微信读书实测是“空格 + 两个换行”）也算空行。
        assertArrayEquals(intArrayOf(5), ParagraphIndent.findStarts("甲乙\n \n丙丁"))
        // 结尾空行不产生段首。
        assertTrue(ParagraphIndent.findStarts("甲乙\n\n").isEmpty())
    }

    @Test
    fun `crlf blank lines start at text not carriage return`() {
        val text = "第一段。\r\n\r\n第二段。\r\n\r\n"
        assertArrayEquals(intArrayOf(8), ParagraphIndent.findStarts(text))

        // 长文本只有单换行时按单换行分段，CRLF 同样只能落在下一行首字。
        val longText = "甲".repeat(50) + "\r\n" + "乙".repeat(50)
        assertArrayEquals(intArrayOf(52), ParagraphIndent.findStarts(longText))
    }

    @Test
    fun `paragraph navigation skips blank rendered paragraph`() {
        val text = "第一段。\n\n第二段。\n\n第三段。"
        val cells = byteArrayOf(1, 1, 1, 1, 0, 0, 0, 0, 0, 3, 3, 3, 3)
        val textToCell = intArrayOf(
            0, 1, 2, 3,
            4, 4,
            4, 5, 6, 7,
            8, 8,
            9, 10, 11, 12,
        )
        val translation = TranslationResult(
            cells = cells,
            textToBraillePositions = textToCell,
            brailleToTextPositions = IntArray(cells.size) { 0 },
            cursorPosition = -1,
        )
        val strategy = WordWrapStrategy()
        strategy.setParagraphMode(true, false)
        strategy.setContent(
            Content().setText(text).setSplitParagraphs(true).setParagraphIndent(true),
            translation,
            3,
        )

        assertTrue(strategy.panToNextParagraph())
        assertEquals(9, strategy.getDisplayStart())
        assertTrue(strategy.panToPreviousParagraph())
        assertEquals(0, strategy.getDisplayStart())
    }

    @Test
    fun `only long reading text enables paragraph layout`() {
        assertFalse(ParagraphIndent.shouldFormat("短\n\n文本"))
        assertFalse(ParagraphIndent.shouldFormat("长".repeat(120)))
        assertTrue(ParagraphIndent.shouldFormat("长".repeat(120) + "\n\n第二段"))
    }

    @Test
    fun `indent inserts two blank cells at paragraph start`() {
        val result = ParagraphIndent.apply("第一段。\n\n第二段。", twoParagraphs())
        assertEquals(10, result.cells.size)
        assertArrayEquals(
            byteArrayOf(1, 1, 1, 1, 0, 0, 2, 2, 2, 2),
            result.cells
        )
        // 段首字符（下标 6）从第 4 格移到第 6 格，前面的换行不动。
        assertArrayEquals(
            intArrayOf(0, 1, 2, 3, 4, 4, 6, 7, 8, 9),
            result.textToBraillePositions
        )
        // 插入的两方反向映射到第二段段首。
        assertArrayEquals(
            intArrayOf(0, 1, 2, 3, 6, 6, 6, 7, 8, 9),
            result.brailleToTextPositions
        )
        assertEquals(-1, result.cursorPosition)
    }

    @Test
    fun `cursor after paragraph start shifts with indent`() {
        assertEquals(7, ParagraphIndent.apply("第一段。\n\n第二段。", twoParagraphs(5)).cursorPosition)
        assertEquals(3, ParagraphIndent.apply("第一段。\n\n第二段。", twoParagraphs(3)).cursorPosition)
    }

    @Test
    fun `wrap strategy starts each paragraph on its own line after the indent`() {
        val text = "第一段。\n\n第二段。"
        val translation = ParagraphIndent.apply(text, twoParagraphs())
        val strategy = WordWrapStrategy()
        strategy.setContent(
            Content().setText(text).setParagraphIndent(true),
            translation,
            10
        )

        strategy.panTo(0, false)
        assertEquals(0, strategy.getDisplayStart())
        assertEquals(4, strategy.getDisplayEnd())

        assertTrue(strategy.panRight())
        assertEquals(4, strategy.getDisplayStart())
        assertEquals(10, strategy.getDisplayEnd())
        assertEquals(0.toByte(), translation.cells[4])
        assertEquals(0.toByte(), translation.cells[5])
        assertEquals(2.toByte(), translation.cells[6])
    }

    @Test
    fun `text without blank lines keeps original translation`() {
        val original = twoParagraphs()
        val result = ParagraphIndent.apply("甲乙\n丙丁", original)
        assertEquals(original, result)
    }

    /** “甲\n乙\n\n丙”：甲/乙在第一段（段内单换行），丙在第二段。 */
    private fun oneSoftBreakParagraphs(): TranslationResult = TranslationResult(
        cells = byteArrayOf(1, 2, 3),
        textToBraillePositions = intArrayOf(0, 0, 1, 1, 1, 2),
        brailleToTextPositions = intArrayOf(0, 2, 5),
        cursorPosition = -1,
    )

    @Test
    fun `paragraph mode ignores single newline inside paragraph`() {
        val text = "甲\n乙\n\n丙"
        val strategy = WordWrapStrategy()
        strategy.setParagraphMode(true, false)
        strategy.setContent(
            Content().setText(text).setSplitParagraphs(true).setParagraphIndent(true),
            oneSoftBreakParagraphs(),
            10,
        )

        strategy.panTo(0, false)
        // 甲/乙连续显示，只有空行后的丙才强制换行。
        assertEquals(0, strategy.getDisplayStart())
        assertEquals(2, strategy.getDisplayEnd())
        assertTrue(strategy.panRight())
        assertEquals(2, strategy.getDisplayStart())
        assertEquals(3, strategy.getDisplayEnd())
    }

    @Test
    fun `disabling paragraph mode restores line by line display`() {
        val text = "甲\n乙\n\n丙"
        val strategy = WordWrapStrategy()
        strategy.setParagraphMode(false, false)
        strategy.setContent(
            Content().setText(text).setSplitParagraphs(true).setParagraphIndent(true),
            oneSoftBreakParagraphs(),
            10,
        )

        strategy.panTo(0, false)
        assertEquals(0, strategy.getDisplayStart())
        assertEquals(1, strategy.getDisplayEnd())
        assertTrue(strategy.panRight())
        assertEquals(1, strategy.getDisplayStart())
        assertEquals(2, strategy.getDisplayEnd())
        assertTrue(strategy.panRight())
        assertEquals(2, strategy.getDisplayStart())
        assertEquals(3, strategy.getDisplayEnd())
    }

    @Test
    fun `paragraph start marker keeps two blank cells only when enabled`() {
        val text = "甲\n乙\n\n丙"
        val indented = ParagraphIndent.apply(text, oneSoftBreakParagraphs())

        val withMarker = WordWrapStrategy()
        withMarker.setParagraphMode(true, true)
        withMarker.setContent(
            Content().setText(text).setSplitParagraphs(true).setParagraphIndent(true),
            indented,
            10,
        )
        withMarker.panTo(0, false)
        assertEquals(0, withMarker.getDisplayStart())
        assertEquals(2, withMarker.getDisplayEnd())
        assertTrue(withMarker.panRight())
        assertEquals(2, withMarker.getDisplayStart())
        assertEquals(0.toByte(), indented.cells[2])
        assertEquals(0.toByte(), indented.cells[3])
        assertEquals(3.toByte(), indented.cells[4])

        val withoutMarker = WordWrapStrategy()
        withoutMarker.setParagraphMode(true, false)
        withoutMarker.setContent(
            Content().setText(text).setSplitParagraphs(true).setParagraphIndent(true),
            indented,
            10,
        )
        withoutMarker.panTo(0, false)
        // 关闭标记时断点落在丙的实字上，不把前面的两方空白拉到行首。
        assertEquals(0, withoutMarker.getDisplayStart())
        assertEquals(4, withoutMarker.getDisplayEnd())
        assertTrue(withoutMarker.panRight())
        assertEquals(4, withoutMarker.getDisplayStart())
    }

    private fun paragraphWithLeadingSpaces(spaces: Int): Pair<String, TranslationResult> {
        val second = "第二段。"
        val text = "第一段。\n\n" + " ".repeat(spaces) + second
        val cells = ByteArray(8 + spaces) { i ->
            when {
                i < 4 -> 1
                i < 4 + spaces -> 0
                else -> 2
            }
        }
        val textToCell = IntArray(text.length)
        for (i in 0..3) textToCell[i] = i
        textToCell[4] = 4
        textToCell[5] = 4
        val firstSecondCell = 4 + spaces
        for (j in 0 until spaces) textToCell[6 + j] = 4 + j
        for (j in second.indices) textToCell[6 + spaces + j] = firstSecondCell + j
        val cellToText = IntArray(cells.size)
        for (i in 0..3) cellToText[i] = i
        for (j in 0 until spaces) cellToText[4 + j] = 6 + j
        for (j in second.indices) cellToText[4 + spaces + j] = 6 + spaces + j
        return text to TranslationResult(cells, textToCell, cellToText, -1)
    }

    @Test
    fun `existing leading spaces merge into two blank marker cells`() {
        for (spaces in listOf(1, 2, 4, 6)) {
            val (text, original) = paragraphWithLeadingSpaces(spaces)
            val result = ParagraphIndent.apply(text, original)
            assertEquals(10, result.cells.size)
            assertArrayEquals(
                byteArrayOf(1, 1, 1, 1, 0, 0, 2, 2, 2, 2),
                result.cells
            )
            val start = text.indexOf("第二段。")
            assertEquals(6, result.textToBraillePositions[start])
        }
    }

    @Test
    fun `indentFirst treats the whole block as one paragraph`() {
        val translation = TranslationResult(
            cells = byteArrayOf(1, 2, 3),
            textToBraillePositions = intArrayOf(0, 1, 2),
            brailleToTextPositions = intArrayOf(0, 1, 2),
            cursorPosition = 2
        )
        val result = ParagraphIndent.apply("甲乙丙", translation, indentFirst = true)

        assertArrayEquals(byteArrayOf(0, 0, 1, 2, 3), result.cells)
        // 所有字符整体后移两方。
        assertArrayEquals(intArrayOf(2, 3, 4), result.textToBraillePositions)
        assertArrayEquals(intArrayOf(0, 0, 0, 1, 2), result.brailleToTextPositions)
        assertEquals(4, result.cursorPosition)
    }

    @Test
    fun `long page with only single newlines treats them as paragraph breaks`() {
        val text = "甲".repeat(50) + "\n" + "乙".repeat(50)
        assertArrayEquals(intArrayOf(51), ParagraphIndent.findStarts(text))
        assertTrue(ParagraphIndent.shouldFormat(text))
    }

    @Test
    fun `paragraph navigation jumps between paragraph starts`() {
        val text = "第一段。\n\n第二段。"
        val strategy = WordWrapStrategy()
        strategy.setParagraphMode(true, false)
        strategy.setContent(
            Content().setText(text).setSplitParagraphs(true).setParagraphIndent(true),
            twoParagraphs(),
            2,
        )
        assertTrue(strategy.hasParagraphNavigation())
        assertFalse(strategy.panToPreviousParagraph())
        assertTrue(strategy.panToNextParagraph())
        assertEquals(4, strategy.getDisplayStart())
        assertFalse(strategy.panToNextParagraph())
        assertTrue(strategy.panToPreviousParagraph())
        assertEquals(0, strategy.getDisplayStart())
    }

    @Test
    fun `paragraph navigation lands on the two blank marker cells`() {
        val text = "第一段。\n\n第二段。"
        val indented = ParagraphIndent.apply(text, twoParagraphs())
        val strategy = WordWrapStrategy()
        strategy.setParagraphMode(true, true)
        strategy.setContent(
            Content().setText(text).setSplitParagraphs(true).setParagraphIndent(true),
            indented,
            2,
        )
        assertTrue(strategy.panToNextParagraph())
        assertEquals(4, strategy.getDisplayStart())
        assertEquals(0.toByte(), indented.cells[strategy.getDisplayStart()])
        assertEquals(0.toByte(), indented.cells[strategy.getDisplayStart() + 1])
    }

    @Test
    fun `line start and line end stay within the current logical line`() {
        val text = "第一段。\n\n第二段。"
        val strategy = WordWrapStrategy()
        strategy.setParagraphMode(true, false)
        strategy.setContent(
            Content().setText(text).setSplitParagraphs(true).setParagraphIndent(true),
            twoParagraphs(),
            2,
        )
        strategy.panTo(0, false)
        assertTrue(strategy.hasLineNavigation())
        assertTrue(strategy.panRight()) // 0..2 -> 2..4
        assertEquals(2, strategy.getDisplayStart())
        assertTrue(strategy.panToLineStart())
        assertEquals(0, strategy.getDisplayStart())
        assertFalse(strategy.panToLineStart())
        assertTrue(strategy.panToLineEnd())
        assertEquals(2, strategy.getDisplayStart())

        assertTrue(strategy.panRight()) // -> 4..6 第二段
        assertTrue(strategy.panRight()) // -> 6..8
        assertEquals(6, strategy.getDisplayStart())
        assertTrue(strategy.panToLineStart())
        assertEquals(4, strategy.getDisplayStart())
        assertTrue(strategy.panToLineEnd())
        assertEquals(6, strategy.getDisplayStart())
        assertFalse(strategy.panToLineEnd())
    }

    @Test
    fun `content start and end jump inside the current page only`() {
        val text = "第一段。\n\n第二段。"
        val strategy = WordWrapStrategy()
        strategy.setParagraphMode(true, false)
        strategy.setContent(
            Content().setText(text).setSplitParagraphs(true).setParagraphIndent(true),
            twoParagraphs(),
            2,
        )
        strategy.panTo(0, false)
        assertTrue(strategy.panRight())
        assertTrue(strategy.panRight())
        assertEquals(4, strategy.getDisplayStart())

        assertTrue(strategy.panToContentEnd())
        assertEquals(6, strategy.getDisplayStart())
        assertEquals(8, strategy.getDisplayEnd())
        assertFalse(strategy.panToContentEnd())

        assertTrue(strategy.panToContentStart())
        assertEquals(0, strategy.getDisplayStart())
        assertFalse(strategy.panToContentStart())
    }

    @Test
    fun `newline blank cells merge into two blank marker cells`() {
        // 真实中文表里空行的两个换行符各翻出一个空方（0），不能和段落标记叠加成四方。
        val text = "第一段。\n\n第二段。"
        val cells = byteArrayOf(1, 1, 1, 1, 0, 0, 2, 2, 2, 2)
        val textToCell = intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9)
        val cellToText = intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9)
        val result = ParagraphIndent.apply(
            text,
            TranslationResult(cells, textToCell, cellToText, -1)
        )
        assertArrayEquals(byteArrayOf(1, 1, 1, 1, 0, 0, 2, 2, 2, 2), result.cells)
        assertEquals(6, result.textToBraillePositions[text.indexOf("第二段。")])
    }

    @Test
    fun `indentFirst keeps paragraph starts after the first`() {
        val result = ParagraphIndent.apply("第一段。\n\n第二段。", twoParagraphs(), indentFirst = true)
        // 段首两方 + 第二段两方：第一段 4 格，第二段 4 格，共 10 + 2 格。
        assertEquals(12, result.cells.size)
        assertArrayEquals(
            byteArrayOf(0, 0, 1, 1, 1, 1, 0, 0, 2, 2, 2, 2),
            result.cells
        )
    }

    @Test
    fun `later paragraph start with earlier mapped cell does not overlap edits`() {
        // 微信读书里个别字符的格位映射会回指；后一段的落点比前一段更靠前时，
        // 旧实现会把后一条缩进区间叠到前一条上，收尾复制整页时数组越界。
        val text = "甲".repeat(45) + "\n\n" + "乙".repeat(45) + "\n\n" + "丙".repeat(45)
        val cells = ByteArray(8) { 1 }
        val textToCell = IntArray(text.length)
        for (i in 0 until 45) textToCell[i] = i % 5
        textToCell[45] = 5
        textToCell[46] = 5
        textToCell[47] = 5
        for (i in 48..91) textToCell[i] = 5
        textToCell[92] = 4
        textToCell[93] = 4
        textToCell[94] = 3
        val result = ParagraphIndent.apply(
            text,
            TranslationResult(cells, textToCell, IntArray(8) { it }, -1)
        )

        // 后一段落点回指到上一段区间内，只能保留前一条缩进，不能叠写。
        assertEquals(10, result.cells.size)
        assertArrayEquals(
            byteArrayOf(1, 1, 1, 1, 1, 0, 0, 1, 1, 1),
            result.cells
        )
    }
}
