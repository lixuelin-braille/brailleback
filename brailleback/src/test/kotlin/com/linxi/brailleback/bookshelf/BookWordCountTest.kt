/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 书架总字数口径与格式标签纯逻辑单测（零 Android 依赖）。
 */

package com.linxi.brailleback.bookshelf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.StringReader

class BookWordCountTest {

    @Test
    fun `只统计非空白非控制字符`() {
        // 3 个汉字 + 2 个字母 = 5；空格、换行、制表、控制符、BOM 都不算。
        assertEquals(5, BookWordCount.count("测 试\nab\t书\u0001\uFEFF"))
    }

    @Test
    fun `流式统计与字符串口径一致`() {
        val text = "第一段 hello world\n第二段 123"
        assertEquals(BookWordCount.count(text), BookWordCount.count(StringReader(text)))
    }

    @Test
    fun `空文本为 0 且书架不展示 0 字`() {
        assertEquals(0, BookWordCount.count(""))
        assertEquals(0, BookWordCount.count(" \n\t"))
        assertNull(BookWordCount.displayCount(0))
        assertNull(BookWordCount.displayCount(null))
        assertEquals(35, BookWordCount.displayCount(35))
    }

    @Test
    fun `盲文与乐谱格式不可靠不统计`() {
        assertFalse(BookWordCount.isCountableFormat("brf"))
        assertFalse(BookWordCount.isCountableFormat("BRL"))
        assertFalse(BookWordCount.isCountableFormat("bdo"))
        assertFalse(BookWordCount.isCountableFormat("musicxml"))
        assertTrue(BookWordCount.isCountableFormat("txt"))
        assertTrue(BookWordCount.isCountableFormat("epub"))
        assertTrue(BookWordCount.isCountableFormat("pdf"))
        assertTrue(BookWordCount.isCountableFormat("docx"))
    }

    @Test
    fun `导入只直接数纯文本`() {
        assertTrue(BookWordCount.isPlainTextExt("TXT"))
        assertTrue(BookWordCount.isPlainTextExt("md"))
        assertFalse(BookWordCount.isPlainTextExt("epub"))
        assertFalse(BookWordCount.isPlainTextExt("pdf"))
    }

    @Test
    fun `超过上限返回 null 不写截断假数`() {
        val huge = "a".repeat(BookWordCount.MAX_COUNTABLE_CHARS + 1)
        assertNull(BookWordCount.count(StringReader(huge)))
        assertNull(BookWordCount.count(huge))
    }

    @Test
    fun `格式标签按扩展名给出具体大写格式`() {
        assertEquals("TXT", BookFormats.specificExt(BookKind.DOCUMENT, "txt"))
        assertEquals("EPUB", BookFormats.specificExt(BookKind.DOCUMENT, "epub"))
        assertEquals("PDF", BookFormats.specificExt(BookKind.DOCUMENT, "PDF"))
        assertEquals("BRF", BookFormats.specificExt(BookKind.BRAILLE, "brf"))
        assertNull("乐谱走通道名，不显示扩展名", BookFormats.specificExt(BookKind.MUSIC, "txt"))
        assertNull("数理化走通道名，不显示扩展名", BookFormats.specificExt(BookKind.MATH, "docx"))
        assertNull("没有扩展名交给泛称兜底", BookFormats.specificExt(BookKind.DOCUMENT, ""))
    }

    @Test
    fun `书架百分比统一口径`() {
        assertEquals(0, BookProgress.percentOf(ProgressView.Unread))
        assertEquals(100, BookProgress.percentOf(ProgressView.Finished))
        assertEquals(35, BookProgress.percentOf(ProgressView.Percent(35)))
        assertEquals(34, BookProgress.percentOf(ProgressView.Cells(340, 1000)))
        // 长书刚开始读：至少 1%，不和未读 0% 混淆。
        assertEquals(1, BookProgress.percentOf(ProgressView.Cells(1, 1000)))
        // 未到末尾封顶 99。
        assertEquals(99, BookProgress.percentOf(ProgressView.Cells(999, 1000)))
        // 短书已开读不足 1% 也念 1%。
        assertEquals(1, BookProgress.view(1, 199).let { BookProgress.percentOf(it) })
    }
}