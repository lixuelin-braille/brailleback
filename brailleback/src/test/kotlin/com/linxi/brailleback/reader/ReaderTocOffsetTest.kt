/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 可读文本流的目录定位单测：正文标题、目录页重复、几百章。
 */

package com.linxi.brailleback.reader

import com.linxi.brailleback.DocumentFormat
import com.linxi.brailleback.HeadingBlock
import com.linxi.brailleback.ParagraphBlock
import com.linxi.brailleback.StructuredDocument
import com.linxi.brailleback.chapterTextOffsets
import com.linxi.brailleback.currentChapterForOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderTocOffsetTest {
    private fun offsetsOf(text: String): List<Int> {
        val chapters = ReaderChapters.detect(text)
        return chapterTextOffsets(text, chapters, text.length - 1)
    }

    @Test
    fun mapsPlainChaptersToBodyTitles() {
        val text = "第1章 标题\n正文一\n第2章 标题\n正文二\n第3章 标题\n正文三"
        val offsets = offsetsOf(text)

        assertEquals(3, offsets.size)
        assertEquals(text.indexOf("第1章 标题"), offsets[0])
        assertEquals(text.indexOf("第2章 标题"), offsets[1])
        assertEquals(text.indexOf("第3章 标题"), offsets[2])
    }

    @Test
    fun skipsTocPageAndLandsOnBodyTitle() {
        val text = "目录\n第1章 标题\n第2章 标题\n第3章 标题\n正文开始\n" +
            "第1章 标题\n正文一\n第2章 标题\n正文二\n第3章 标题\n正文三"
        val offsets = offsetsOf(text)

        assertEquals(3, offsets.size)
        assertEquals(text.lastIndexOf("第1章 标题"), offsets[0])
        assertEquals(text.lastIndexOf("第2章 标题"), offsets[1])
        assertEquals(text.lastIndexOf("第3章 标题"), offsets[2])
    }

    @Test
    fun mapsStructuredHeadingsWithoutCellTable() {
        val doc = StructuredDocument(
            DocumentFormat.EPUB,
            listOf(
                HeadingBlock(1, "第一篇 探寻红色中国"),
                ParagraphBlock("正文一"),
                HeadingBlock(2, "一些未获解答的问题"),
                ParagraphBlock("正文二"),
                HeadingBlock(2, "去西安的慢车"),
                ParagraphBlock("正文三"),
            ),
        )
        val rendered = doc.render()
        val chapters = ReaderChapters.detect(rendered.text, layout = rendered.layout)
        val offsets = chapterTextOffsets(rendered.text, chapters, rendered.text.length - 1)

        assertEquals(listOf("第一篇 探寻红色中国", "一些未获解答的问题", "去西安的慢车"),
            chapters.map { it.title })
        assertEquals(rendered.text.indexOf("第一篇 探寻红色中国"), offsets[0])
        assertEquals(rendered.text.indexOf("一些未获解答的问题"), offsets[1])
        assertEquals(rendered.text.indexOf("去西安的慢车"), offsets[2])
    }

    @Test
    fun currentChapterWaitsAtFirstBeforeFirstHeading() {
        val targets = listOf(10, 500, 1000)
        assertEquals(0, currentChapterForOffset(targets, 0))
        assertEquals(0, currentChapterForOffset(targets, 10))
        assertEquals(1, currentChapterForOffset(targets, 900))
        assertEquals(2, currentChapterForOffset(targets, 2000))
    }

    @Test
    fun mapsHundredsOfChapters() {
        val sb = StringBuilder()
        repeat(205) { i ->
            sb.append("第").append(i + 1).append("章 测试章节").append(i + 1).append('\n')
            sb.append("这是第").append(i + 1).append("章的正文。\n")
        }
        val text = sb.toString()
        val offsets = offsetsOf(text)

        assertEquals(205, offsets.size)
        assertTrue(offsets.first() < 200)
        assertTrue(offsets.last() > text.length * 0.8)
        offsets.forEach { assertTrue(it in text.indices) }
    }
}
