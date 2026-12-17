/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 目录章节优先使用结构化解析出的真实标题，而不是只认「第X章」。
 */

package com.linxi.brailleback.reader

import com.linxi.brailleback.DocumentFormat
import com.linxi.brailleback.HeadingBlock
import com.linxi.brailleback.ParagraphBlock
import com.linxi.brailleback.StructuredDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderChaptersStructuredTest {

    @Test
    fun realHeadingsBecomeChaptersEvenWithoutChapterKeywords() {
        val doc = StructuredDocument(
            DocumentFormat.HTML,
            listOf(
                HeadingBlock(1, "导言"),
                ParagraphBlock("这是没有「第X章」字样的正文。"),
                HeadingBlock(2, "内部标题"),
                ParagraphBlock("正文。"),
                HeadingBlock(2, "结语"),
            ),
        )
        val rendered = doc.render()
        val chapters = ReaderChapters.detect(rendered.text, layout = rendered.layout)
        assertEquals(listOf("导言", "内部标题", "结语"), chapters.map { it.title })
        assertEquals(
            listOf(ReaderChapters.LEVEL_VOLUME, ReaderChapters.LEVEL_CHAPTER, ReaderChapters.LEVEL_CHAPTER),
            chapters.map { it.level },
        )
        assertEquals(rendered.text.indexOf("内部标题"), chapters[1].startChar)
        // 没有结构元数据时，正文猜章节认不出「内部标题」这种真实小标题。
        val fallback = ReaderChapters.detect(rendered.text)
        assertTrue(fallback.none { it.title == "内部标题" })
    }

    @Test
    fun singleHeadingLevelProducesFlatChapters() {
        val doc = StructuredDocument(
            DocumentFormat.DOCX,
            listOf(
                HeadingBlock(1, "甲章"),
                ParagraphBlock("内容一"),
                HeadingBlock(1, "乙章"),
                ParagraphBlock("内容二"),
            ),
        )
        val rendered = doc.render()
        val chapters = ReaderChapters.detect(rendered.text, layout = rendered.layout)
        assertEquals(listOf("甲章", "乙章"), chapters.map { it.title })
        assertTrue(chapters.all { it.level == ReaderChapters.LEVEL_CHAPTER })
    }

    @Test
    fun tocAndCoverHeadingsAreStillExcluded() {
        val doc = StructuredDocument(
            DocumentFormat.DOCX,
            listOf(
                HeadingBlock(1, "目录"),
                HeadingBlock(1, "第一章"),
                HeadingBlock(1, "第二章"),
            ),
        )
        val rendered = doc.render()
        val chapters = ReaderChapters.detect(rendered.text, layout = rendered.layout)
        assertEquals(listOf("第一章", "第二章"), chapters.map { it.title })
    }

    @Test
    fun fewerThanTwoStructuredHeadingsFallsBackToTextRules() {
        val doc = StructuredDocument(
            DocumentFormat.HTML,
            listOf(
                HeadingBlock(1, "单独标题"),
                ParagraphBlock("第一章 正文标题\n正文内容\n第二章 下一章\n内容"),
            ),
        )
        val rendered = doc.render()
        val chapters = ReaderChapters.detect(rendered.text, layout = rendered.layout)
        assertEquals(listOf("第一章 正文标题", "第二章 下一章"), chapters.map { it.title })
    }
}