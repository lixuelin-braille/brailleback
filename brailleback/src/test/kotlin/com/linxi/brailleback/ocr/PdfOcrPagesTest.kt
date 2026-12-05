/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 扫描 PDF 逐页拼文本的约定：页码行、页间空行、空页不编造文字。
 */

package com.linxi.brailleback.ocr

import org.junit.Assert.assertEquals
import org.junit.Test

class PdfOcrPagesTest {

    @Test
    fun `cache name is one-based with four digits`() {
        assertEquals("p0001.txt", PdfOcrPages.cacheName(0))
        assertEquals("p0042.txt", PdfOcrPages.cacheName(41))
        assertEquals("p1234.txt", PdfOcrPages.cacheName(1233))
    }

    @Test
    fun `pages join with page lines and blank lines`() {
        val text = PdfOcrPages.join(
            listOf(
                0 to "第一页正文",
                1 to "第二页正文",
            ),
        )
        assertEquals("第 1 页\n第一页正文\n\n第 2 页\n第二页正文", text)
    }

    @Test
    fun `empty page keeps only its page line`() {
        val text = PdfOcrPages.join(
            listOf(0 to "有字", 1 to "   \n  ", 2 to " 末页  "),
        )
        assertEquals("第 1 页\n有字\n\n第 2 页\n\n第 3 页\n末页", text)
    }

    @Test
    fun `pages are ordered by index even if given out of order`() {
        val text = PdfOcrPages.join(listOf(1 to "后", 0 to "前"))
        assertEquals("第 1 页\n前\n\n第 2 页\n后", text)
    }
}
