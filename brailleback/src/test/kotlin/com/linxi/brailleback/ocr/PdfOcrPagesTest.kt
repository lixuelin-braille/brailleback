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

    @Test
    fun `printed page numbers at page edges are removed`() {
        val text = PdfOcrPages.join(
            listOf(
                0 to "001\n第一页正文",
                1 to "第二页正文\n002",
            ),
        )

        assertEquals("第 1 页\n第一页正文\n\n第 2 页\n第二页正文", text)
    }

    @Test
    fun `single digit chapter number merges into next line`() {
        val text = PdfOcrPages.join(listOf(0 to "1\n封阳县虽为县，却无县的实力。"))

        assertEquals("第 1 页\n1 封阳县虽为县，却无县的实力。", text)
    }

    @Test
    fun `running title with OCR typos is removed but title page is kept`() {
        val body = listOf(
            "心生表田记",
            "封阳县虽为县，却无县的实力，但县里的人却一直把自己当成城里人看待，",
            "这话说起来有些绕口，可当地的老百姓都这么讲，一代一代传了下来。",
            "日子久了，大家也就习以为常，没有人再去追究这句话到底对不对了。",
            "直到后来县里修了公路，来往的人多了，这种说法才慢慢有了些变化。",
            "有的人开始学着说普通话，有的人还是守着自己那套老话不肯改口。",
        ).joinToString("\n")

        val running = PdfOcrPages.join(listOf(0 to body), bookTitle = "出麦田记")
        val titlePage = PdfOcrPages.join(
            listOf(0 to "出麦田记\n与世俗无关"),
            bookTitle = "出麦田记",
        )

        assertEquals(false, running.contains("心生表田记"))
        assertEquals(true, running.contains("封阳县虽为县"))
        assertEquals(true, titlePage.contains("出麦田记"))
    }

    @Test
    fun `book title is taken from document path or file name`() {
        assertEquals(
            "出麦田记",
            PdfOcrPages.titleFromPath("primary:Download/Olib/出麦田记.pdf"),
        )
        assertEquals("红星照耀中国", PdfOcrPages.titleFromPath("红星照耀中国.epub"))
        assertEquals(null, PdfOcrPages.titleFromPath("   "))
    }
}
