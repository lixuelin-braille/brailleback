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

    @Test
    fun `page starts point at each page header in text`() {
        val text = PdfOcrPages.join(
            listOf(0 to "第一页正文", 1 to "   ", 2 to "第三页正文"),
        )

        val starts = PdfOcrPages.pageStarts(text)

        assertEquals(3, starts.size)
        assertEquals("第 1 页", text.substring(starts[0], starts[0] + 5))
        assertEquals("第 2 页", text.substring(starts[1], starts[1] + 5))
        assertEquals("第 3 页", text.substring(starts[2], starts[2] + 5))
    }

    @Test
    fun `visual lines are rebuilt into paragraphs before joining`() {
        val fullLine = "文学乱世是坏事，也是好事。如果是爱好，是为自己灵魂而写，它就有价值。作"
        val nextLine = "者的见解和文笔颇好！"
        val attribution = "《废都》作者 贾平凹"
        val nextParagraph = "下一段正文同样排得满满的，一直排到版心的右边才换行，后面还要接着写下去"

        val text = PdfOcrPages.join(
            listOf(
                0 to "$fullLine\n$nextLine\n$attribution\n$nextParagraph",
                1 to "下一页",
            ),
        )

        assertEquals(
            "第 1 页\n${fullLine}${nextLine}\n$attribution\n$nextParagraph\n\n第 2 页\n下一页",
            text,
        )
    }

    @Test
    fun `page starts still point at page headers after paragraph rebuild`() {
        val fullLine = "文学乱世是坏事，也是好事。如果是爱好，是为自己灵魂而写，它就有价值。作"
        val nextLine = "者的见解和文笔颇好！"
        val text = PdfOcrPages.join(listOf(0 to "$fullLine\n$nextLine", 1 to "第二页正文"))

        val starts = PdfOcrPages.pageStarts(text)

        assertEquals(2, starts.size)
        assertEquals("第 1 页", text.substring(starts[0], starts[0] + 5))
        assertEquals("第 2 页", text.substring(starts[1], starts[1] + 5))
    }

    @Test
    fun `body page line does not shift page starts`() {
        // 正文里恰好有一行“第 2 页”时，只有 join 生成的页界才算数。
        val text = PdfOcrPages.join(
            listOf(0 to "正文\n第 2 页\n还是第一页正文", 1 to "第二页正文"),
        )

        val starts = PdfOcrPages.pageStarts(text)

        assertEquals(2, starts.size)
        assertEquals("第 2 页\n第二页正文", text.substring(starts[1]))
    }
}
