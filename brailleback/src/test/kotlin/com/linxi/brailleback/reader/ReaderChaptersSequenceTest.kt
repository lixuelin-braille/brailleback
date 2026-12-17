/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 惰性行扫描契约：`splitToSequence` 逐行产出与原 `split('\n')` 口径一致；
 * 目录页相邻判定只认空行 / 页码行，夹了正文行就断开，不跨段误删章节。
 */

package com.linxi.brailleback.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderChaptersSequenceTest {

    @Test
    fun crlfLineEndingsDetectSameHeadings() {
        val lf = "第一章 落难\n正文内容\n第二章 出山\n正文"
        val crlf = lf.replace("\n", "\r\n")

        val chapters = ReaderChapters.detect(crlf)

        assertEquals(listOf("第一章 落难", "第二章 出山"), chapters.map { it.title })
        assertEquals(0, chapters[0].startChar)
        assertEquals(crlf.indexOf("第二章 出山"), chapters[1].startChar)
    }

    @Test
    fun bodyLineBetweenHeadingsBreaksTocRun() {
        // 两条标题之间夹一行正文：不该被当成连续目录页，目录页那条不参与跨段去重，
        // 正文里重复出现的同名标题与前面的目录条目都保留。
        val text = buildString {
            append("第一章 起始\n")
            append("这是一行正文，不是页码。\n")
            append("第二章 发展\n")
            append("第一章 起始\n")
            append("正文\n")
            append("第二章 发展\n")
        }

        val chapters = ReaderChapters.detect(text)

        assertEquals(
            listOf("第一章 起始", "第二章 发展", "第一章 起始", "第二章 发展"),
            chapters.map { it.title },
        )
    }

    @Test
    fun pageNumberGapKeepsTocRun() {
        // 目录页条目之间只隔一行页码：仍是连续目录页，目录页重复条目丢掉，只留正文那条。
        val text = buildString {
            append("目录\n")
            append("第一章 起始\n")
            append("12\n")
            append("第二章 发展\n")
            append("第一章 起始\n")
            append("正文\n")
            append("第二章 发展\n")
        }

        val chapters = ReaderChapters.detect(text)

        assertEquals(listOf("第一章 起始", "第二章 发展"), chapters.map { it.title })
        assertEquals(text.lastIndexOf("第一章 起始"), chapters[0].startChar)
        assertEquals(text.lastIndexOf("第二章 发展"), chapters[1].startChar)
    }

    @Test
    fun itemNumberingWorksWithCrlf() {
        val text = listOf(
            "一、选择题",
            "1. 计算 1/2+1/3=5/6",
            "2. 解方程 x²-5x+6=0",
            "3. 求根号 18 的值",
            "4. 化学方程式 CO2+Ca(OH)2=CaCO3↓+H2O",
        ).joinToString("\r\n")

        val chapters = ReaderChapters.detect(text, itemNumbering = true)

        assertEquals(5, chapters.size)
        assertEquals(0, chapters.first().startChar)
        assertEquals(text.indexOf("1. 计算"), chapters[1].startChar)
    }

    @Test
    fun blankLinesAroundHeadingsKeepOffsets() {
        val text = "\n\n序言\n\n正文\n\n尾声\n"

        val chapters = ReaderChapters.detect(text)

        assertEquals(listOf("序言", "尾声"), chapters.map { it.title })
        assertEquals(text.indexOf("序言"), chapters[0].startChar)
        assertEquals(text.indexOf("尾声"), chapters[1].startChar)
    }

    @Test
    fun sequenceHandlesLargeInputWithoutMaterializingWholeTable() {
        val sb = StringBuilder()
        repeat(1500) { i ->
            sb.append("第").append(i + 1).append("章 标题").append(i + 1).append('\n')
            sb.append("这是第").append(i + 1).append("章的正文，占一行。\n")
        }

        val chapters = ReaderChapters.detect(sb.toString())

        assertEquals(1500, chapters.size)
        assertTrue(chapters.all { it.startChar >= 0 })
        assertTrue(chapters.last().startChar < sb.length)
    }
}
