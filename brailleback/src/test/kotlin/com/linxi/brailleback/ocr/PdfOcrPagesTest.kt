/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 扫描 PDF 逐页拼文本的约定：正文不再夹页码行、空页不编造文字、
 * 页起点单独返回供原 PDF 跳页，跨页断句接回同一段。
 */

package com.linxi.brailleback.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfOcrPagesTest {

    @Test
    fun `cache name is one-based with four digits`() {
        assertEquals("p0001.txt", PdfOcrPages.cacheName(0))
        assertEquals("p0042.txt", PdfOcrPages.cacheName(41))
        assertEquals("p1234.txt", PdfOcrPages.cacheName(1233))
    }

    @Test
    fun `contiguous cache prefix stops at first missing page`() {
        val prefix = PdfOcrPages.contiguousPrefix(
            listOf(0 to "第一页。", 1 to "第二页。", 3 to "第四页。"),
        )
        assertEquals(listOf(0 to "第一页。", 1 to "第二页。"), prefix)
    }

    @Test
    fun `contiguous cache prefix is empty when first page is missing`() {
        val prefix = PdfOcrPages.contiguousPrefix(
            listOf(1 to "第二页。", 2 to "第三页。"),
        )
        assertTrue(prefix.isEmpty())
    }

    @Test
    fun `pages join with blank lines and no page headers`() {
        val text = PdfOcrPages.join(
            listOf(
                0 to "第一页正文。",
                1 to "第二页正文。",
            ),
        )
        assertEquals("第一页正文。\n\n第二页正文。", text)
    }

    @Test
    fun `empty page does not add text and points at next page start`() {
        val joined = PdfOcrPages.joinWithPageStarts(
            listOf(0 to "有字。", 1 to "   \n  ", 2 to " 末页。 "),
        )
        assertEquals("有字。\n\n末页。", joined.text)
        assertEquals(0, joined.pageStarts[0])
        assertEquals("有字。\n\n".length, joined.pageStarts[1])
        assertEquals("有字。\n\n".length, joined.pageStarts[2])
    }

    @Test
    fun `pages are ordered by index even if given out of order`() {
        val text = PdfOcrPages.join(listOf(1 to "后一页。", 0 to "前一页。"))
        assertEquals("前一页。\n\n后一页。", text)
    }

    @Test
    fun `join with page starts returns offset for every page`() {
        val joined = PdfOcrPages.joinWithPageStarts(
            listOf(0 to "第一页正文。", 1 to "第二页正文。"),
        )
        assertEquals(0, joined.pageStarts[0])
        assertEquals(joined.text.indexOf("第二页正文。"), joined.pageStarts[1])
    }

    @Test
    fun `legacy page starts still recognize old page header format`() {
        val legacy = "第 1 页\n第一页\n\n第 2 页\n第二页"
        val starts = PdfOcrPages.pageStarts(legacy)
        assertEquals(2, starts.size)
        assertEquals("第 1 页", legacy.substring(starts[0], starts[0] + 5))
        assertEquals("第 2 页", legacy.substring(starts[1], starts[1] + 5))
    }

    @Test
    fun `body page line is not treated as a legacy page boundary`() {
        val starts = PdfOcrPages.pageStarts("正文\n第 2 页\n还是第一页正文")
        assertEquals(0, starts.size)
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
            ),
        )

        assertEquals(
            "${fullLine}${nextLine}\n$attribution\n$nextParagraph",
            text,
        )
    }

    @Test
    fun `page starts point at page body after paragraph rebuild`() {
        val fullLine = "文学乱世是坏事，也是好事。如果是爱好，是为自己灵魂而写，它就有价值。作"
        val nextLine = "者的见解和文笔颇好！"
        val joined = PdfOcrPages.joinWithPageStarts(
            listOf(0 to "$fullLine\n$nextLine", 1 to "第二页正文。"),
        )

        assertEquals(2, joined.pageStarts.size)
        assertTrue(joined.text.substring(joined.pageStarts[0])
            .startsWith("${fullLine}${nextLine}"))
        assertTrue(joined.text.substring(joined.pageStarts[1]).startsWith("第二页正文。"))
    }

    @Test
    fun `sentence split across pages is merged into one paragraph`() {
        val left = "他走到门口，回头看了一眼，心里想着"
        val right = "明天一定要把这件事办完。"
        val joined = PdfOcrPages.joinWithPageStarts(
            listOf(0 to left, 1 to right),
        )
        assertEquals(left + right, joined.text)
        assertEquals(left.length, joined.pageStarts[1])
    }

    @Test
    fun `page ending in sentence punctuation stays separate`() {
        val text = PdfOcrPages.join(listOf(0 to "第一页说完了。", 1 to "第二页另起一段。"))
        assertEquals("第一页说完了。\n\n第二页另起一段。", text)
    }

    @Test
    fun `printed page numbers at page edges are removed`() {
        val text = PdfOcrPages.join(
            listOf(
                0 to "001\n第一页正文。",
                1 to "第二页正文。\n002",
            ),
        )

        assertEquals("第一页正文。\n\n第二页正文。", text)
    }

    @Test
    fun `roman page number is removed and next chapter heading is not glued to previous page`() {
        val text = PdfOcrPages.join(
            listOf(
                0 to "目录\nxxxiii",
                1 to "第一回\n说楔子敷陈大义\n话说周进在省城要看贡院。",
            ),
        )

        assertFalse(text.contains("xxxiii"))
        assertTrue(text.contains("\n\n第一回"))
        assertFalse(text.contains("xxxiii第一回"))
    }

    @Test
    fun `next page starting with chapter heading stays separate even if previous page did not end a sentence`() {
        val text = PdfOcrPages.join(
            listOf(
                0 to "上一页最后一句没有标点",
                1 to "第二回\n王孝廉村学识同科\n正文开始。",
            ),
        )

        assertFalse(text.contains("没有标点第二回"))
        assertTrue(text.contains("\n\n第二回"))
    }

    @Test
    fun `single digit chapter number merges into next line`() {
        val text = PdfOcrPages.join(listOf(0 to "1\n封阳县虽为县，却无县的实力。"))

        assertEquals("1 封阳县虽为县，却无县的实力。", text)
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

        assertFalse(running.contains("心生表田记"))
        assertTrue(running.contains("封阳县虽为县"))
        assertTrue(titlePage.contains("出麦田记"))
    }

    @Test
    fun `running title with only final title character is removed`() {
        val body = listOf(
            "请一岁表细记",
            "封阳县虽为县，却无县的实力，但县里的人却一直把自己当成城里人看待，",
            "这话说起来有些绕口，可当地的老百姓都这么讲，一代一代传了下来。",
            "日子久了，大家也就习以为常，没有人再去追究这句话到底对不对了。",
            "直到后来县里修了公路，来往的人多了，这种说法才慢慢有了些变化。",
            "有的人开始学着说普通话，有的人还是守着自己那套老话不肯改口。",
        ).joinToString("\n")

        val running = PdfOcrPages.join(listOf(0 to body), bookTitle = "出麦田记")

        assertFalse(running.contains("请一岁表细记"))
        assertTrue(running.contains("封阳县虽为县"))
    }

    @Test
    fun `hui heading and subtitle are joined on one line and spaces in number are cleaned`() {
        val text = PdfOcrPages.join(
            listOf(
                0 to "第 三 回\n周学道校士拔真才① 胡屠户行凶闹捷报\n话说周进在省城要看贡院。",
                1 to "第 四 回\n荐亡斋和尚吃官司① 打秋风乡绅遭横事②\n话说老太太吩咐道。",
            ),
        )

        assertTrue(text.contains("第三回 周学道校士拔真才① 胡屠户行凶闹捷报"))
        assertTrue(text.contains("第四回 荐亡斋和尚吃官司① 打秋风乡绅遭横事②"))
        assertFalse(text.contains("第 四 回"))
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