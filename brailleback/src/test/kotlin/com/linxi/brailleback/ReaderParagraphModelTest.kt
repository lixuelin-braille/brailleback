/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

import com.linxi.brailleback.compose.paragraphIndentBody
import com.linxi.brailleback.compose.paragraphIndentPrefix
import com.linxi.brailleback.reader.ReaderParagraphIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderParagraphModelTest {

    @Test
    fun paragraphIndexIncludesFirstParagraphAndSkipsBlankLines() {
        val text = "第一段\n\n第二段\n\n\n第三段"
        val index = ReaderParagraphIndex.build(text, singleLineParagraphs = true)
        assertEquals(3, index.size)
        assertEquals(listOf(text.indexOf("第一段"), text.indexOf("第二段"), text.indexOf("第三段")),
            index.starts.toList())
        assertNull(index.paragraphStartForPrevious(index.starts[0]))
        assertEquals(index.starts[0], index.paragraphStartForPrevious(index.starts[0] + 2))
        assertNull(index.nextParagraphStart(text.length))
        assertEquals(index.starts[1], index.nextParagraphStart(index.starts[0]))
        assertEquals(index.starts[1], index.nextParagraphStart(index.ends[0]))
    }

    @Test
    fun brailleParagraphGroupsContinuousLinesUntilBlankLine() {
        val text = "\u2800\u2800甲甲\n\u2800\u2800乙\n\n\u2800\u2800丙"
        val index = ReaderParagraphIndex.build(text, singleLineParagraphs = false)
        assertEquals(2, index.size)
        assertEquals(0, index.starts[0])
        assertEquals(text.indexOf("\u2800\u2800丙"), index.starts[1])
        assertEquals(text.indexOf("\n\n"), index.ends[0])
    }

    @Test
    fun plainReadingStreamKeepsAsciiAndNormalizesNewlines() {
        val source = "Hello, world!\r\n第二段\r结束"
        val plain = BrailleFileDecoder.toPlainReadingStream(source)
        assertEquals("Hello, world!\n第二段\n结束", plain)
        assertTrue(plain.contains("Hello"))
        assertTrue(plain.none { it.code in 0x2800..0x28FF })
    }

    @Test
    fun rawTextScreenModelKeepsRealParagraphOffsets() {
        val text = "第一段文字\n\n第二段文字"
        val view = ReaderSourceModel.build(
            kind = ReaderSourceKind.TEXT,
            sourceText = text,
            brailleScreenText = "",
            spans = null,
            offset = 0,
            count = text.length,
            currentUnit = 0,
            totalUnits = 1,
            stream = text,
        )
        assertEquals(listOf("第一段文字", "第二段文字"), view.focusSegments)
        assertEquals(listOf(0, text.indexOf("第二段文字")), view.focusOffsets)
        assertEquals(listOf(true, true), view.focusParagraphStarts)
        assertEquals("第一段文字\n\n第二段文字", view.displayText)
    }

    @Test
    fun continuationAtPageTopIsNotMarkedAsParagraphStart() {
        val text = "第一段文字继续往下\n第二段"
        val from = text.indexOf("继续")
        val view = ReaderSourceModel.build(
            kind = ReaderSourceKind.TEXT,
            sourceText = text,
            brailleScreenText = "",
            spans = null,
            offset = from,
            count = text.length - from,
            currentUnit = 1,
            totalUnits = 3,
            stream = text,
        )
        assertEquals(listOf("继续往下", "第二段"), view.focusSegments)
        assertEquals(listOf(false, true), view.focusParagraphStarts)
    }

    @Test
    fun screenIndentAddsTwoSpacesOnlyWhenMissing() {
        assertTrue(paragraphIndentPrefix("春天来了", true).equals("  "))
        assertEquals(0, paragraphIndentPrefix("春天来了", true).let { it.length - 2 })
        assertEquals("", paragraphIndentPrefix("春天来了", false))
        assertEquals("  ", paragraphIndentPrefix("  春天", true))
        assertEquals("  ", paragraphIndentPrefix("\u3000春天", true))
        assertEquals("", paragraphIndentPrefix("", true))
        assertEquals("春天", paragraphIndentBody("  春天", true))
        assertEquals("春天", paragraphIndentBody("\u3000\u3000春天", true))
        assertEquals("  春天", paragraphIndentBody("  春天", false))
    }
}