/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 扫描件页码口径回归：滑块与跳页框都按原 PDF 页；当前页由阅读位置落在哪一页决定。
 */

package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderPdfPageNumberingTest {

    @Test
    fun `source offset maps to containing pdf page`() {
        val starts = intArrayOf(0, 100, 250, 400)
        assertEquals(1, pdfPageAtSourceOffset(starts, 0))
        assertEquals(1, pdfPageAtSourceOffset(starts, 99))
        assertEquals(2, pdfPageAtSourceOffset(starts, 100))
        assertEquals(2, pdfPageAtSourceOffset(starts, 249))
        assertEquals(3, pdfPageAtSourceOffset(starts, 250))
        assertEquals(4, pdfPageAtSourceOffset(starts, 999))
    }

    @Test
    fun `source offset before first page still reports page one`() {
        assertEquals(1, pdfPageAtSourceOffset(intArrayOf(50, 100), 0))
        assertEquals(1, pdfPageAtSourceOffset(intArrayOf(), 0))
    }

    @Test
    fun `total pdf pages keeps feed total after only some pages are recognised`() {
        assertEquals(418, pdfTotalPageCount(recognized = 50, feedTotal = 418))
        assertEquals(418, pdfTotalPageCount(recognized = 418, feedTotal = 0))
        assertEquals(1, pdfTotalPageCount(recognized = 0, feedTotal = 0))
    }

    @Test
    fun `plain stream offset maps back across CRLF and CR`() {
        val source = "a\r\nb\rc"
        val stream = "a\nb\nc"
        assertEquals(0, plainStreamOffsetToSource(source, 0))
        assertEquals(1, plainStreamOffsetToSource(source, 1))
        assertEquals(3, plainStreamOffsetToSource(source, 2))
        assertEquals(4, plainStreamOffsetToSource(source, 3))
        assertEquals(5, plainStreamOffsetToSource(source, 4))
        assertEquals(0, plainStreamOffsetToSource(source, -1))
        assertEquals(6, plainStreamOffsetToSource(source, 99))
        assertEquals(stream.length, 5)
    }
}