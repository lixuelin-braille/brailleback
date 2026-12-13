/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 题号目录：题目文档（一份试卷）按 `1.`、`2．`、`一、` 分章，供书籍阅读的目录用。
 * 只在「这本书是题目文档」时启用（ReaderChapters.detect(itemNumbering = true)），
 * 普通书里的编号条目仍然按正文处理，不会被认成章节。
 */

package com.linxi.brailleback.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderChaptersItemTest {

    @Test
    fun `题号成章节 大题成卷`() {
        val text = listOf(
            "一、选择题",
            "1. 计算 1/2+1/3=5/6",
            "2. 解方程 x²-5x+6=0",
            "二、填空题",
            "3. 求根号 18 的值",
            "4. 化学方程式 CO2+Ca(OH)2=CaCO3↓+H2O",
        ).joinToString("\n")

        val chapters = ReaderChapters.detect(text, itemNumbering = true)
        assertEquals(listOf("一、选择题", "1. 计算 1/2+1/3=5/6", "2. 解方程 x²-5x+6=0",
            "二、填空题", "3. 求根号 18 的值", "4. 化学方程式 CO2+Ca(OH)2=CaCO3↓+H2O"),
            chapters.map { it.title })
        assertEquals(ReaderChapters.LEVEL_VOLUME, chapters.first().level)
        assertEquals(ReaderChapters.LEVEL_CHAPTER, chapters[1].level)
        // 起点落在各自行的行首，目录跳转才对得上。
        assertEquals(0, chapters.first().startChar)
        assertEquals(text.indexOf("1. 计算"), chapters[1].startChar)
    }

    @Test
    fun `零散编号不成目录`() {
        val text = "第一步\n1) 代入\n1) 再代入\n2. 结论"
        assertTrue(ReaderChapters.detect(text, itemNumbering = true).isEmpty())
    }

    @Test
    fun `关掉开关时不按题号分`() {
        val text = (1..5).joinToString("\n") { "$it. 第 $it 题" }
        assertTrue(ReaderChapters.detect(text).isEmpty())
        assertEquals(5, ReaderChapters.detect(text, itemNumbering = true).size)
    }
}
