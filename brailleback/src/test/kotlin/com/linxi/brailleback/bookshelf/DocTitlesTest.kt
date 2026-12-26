/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 「正文首行当标题」的排除规则测试：一条规则一组用例，改动规则必须过这里。
 */

package com.linxi.brailleback.bookshelf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DocTitlesTest {

    @Test
    fun normalFirstLineIsUsedAsTitle() {
        assertEquals("我的康复训练笔记", DocTitles.firstLineTitle("我的康复训练笔记\n第一章 开始"))
    }

    @Test
    fun leadingBlankLinesAreSkipped() {
        // 文件前面常有空行与 BOM 残留，标题在第三个非空行也要认。
        assertEquals("期中复习要点", DocTitles.firstLineTitle("\n\n   \n期中复习要点\n正文……"))
    }

    @Test
    fun jianpuLineIsNotATitle() {
        assertNull(DocTitles.firstLineTitle("1 2 3 4 5 6 7 | 1 2 3 4 5 6 7"))
        assertNull(DocTitles.firstLineTitle("5 6 7 | 1 - - | 2 3 4"))
    }

    @Test
    fun formulaLineIsNotATitle() {
        assertNull(DocTitles.firstLineTitle("x^2 + y^2 = r^2"))
        assertNull(DocTitles.firstLineTitle("速度＝路程／时间"))
        assertNull(DocTitles.firstLineTitle("√(a+b) 的展开"))
        assertNull(DocTitles.firstLineTitle("S = π r²"))
    }

    @Test
    fun chapterNumberIsNotATitle() {
        assertNull(DocTitles.firstLineTitle("第一章 集合与函数"))
        assertNull(DocTitles.firstLineTitle("第 1 节 有理数"))
        assertNull(DocTitles.firstLineTitle("第3讲 一元一次方程"))
        assertNull(DocTitles.firstLineTitle("Chapter 3 Fractions"))
    }

    @Test
    fun pageNumberAndShortLinesAreNotTitles() {
        assertNull(DocTitles.firstLineTitle("12"))
        assertNull(DocTitles.firstLineTitle("序"))
        assertNull(DocTitles.firstLineTitle("————"))
    }

    @Test
    fun overlongLineIsNotATitle() {
        val long = "这是一整段正文".repeat(10)
        assertNull(DocTitles.firstLineTitle(long))
    }

    @Test
    fun titleAfterJunkLineIsFound() {
        // 首行是页码、第二行是公式、第三行才是标题：标题在候选范围内就取它。
        assertEquals(
            "物理实验报告",
            DocTitles.firstLineTitle("12\nF = m a\n物理实验报告\n正文"),
        )
    }

    @Test
    fun onlyFirstFiveNonEmptyLinesAreConsidered() {
        // 前 5 个非空行都不合格时不再往后找：第 6 行开始已经是正文。
        assertNull(DocTitles.firstLineTitle("1\n2\n3\n4\n5\n其实这是正文里的标题\n"))
    }

    @Test
    fun copyrightPageIsNotATitle() {
        // EPUB 的版权页常排在最前：不能把编目行当成书名，应继续找后面的真正标题。
        assertNull(DocTitles.firstLineTitle("图书在版编目（CIP）数据"))
        assertEquals(
            "红星照耀中国",
            DocTitles.firstLineTitle(
                "图书在版编目（CIP）数据\n红星照耀中国\n作者……"),
        )
    }

    @Test
    fun innerWhitespaceIsFolded() {
        // 名字里连续空白折叠成一个空格：读屏念「盲文 入门」，不是一长串停顿。
        assertEquals("盲文 入门", DocTitles.firstLineTitle("  盲文 \t 入门  \n正文"))
    }
}
