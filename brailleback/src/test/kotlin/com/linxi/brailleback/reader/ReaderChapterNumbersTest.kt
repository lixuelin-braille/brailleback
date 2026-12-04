/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 章节号解析单测：中文数字、阿拉伯数字、罗马数字、英文数字，以及章/卷区分。
 */

package com.linxi.brailleback.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReaderChapterNumbersTest {
    @Test
    fun readsChineseChapterNumbers() {
        assertEquals(1, ReaderChapterNumbers.parseChapterNumber("第一章 初遇"))
        assertEquals(12, ReaderChapterNumbers.parseChapterNumber("第十二回 重逢"))
        assertEquals(1234, ReaderChapterNumbers.parseChapterNumber("第一千二百三十四章 标题"))
        assertEquals(204, ReaderChapterNumbers.parseChapterNumber("第204章 测试章节204"))
        assertEquals(10, ReaderChapterNumbers.parseChapterNumber("第十节 小结"))
        assertEquals(3, ReaderChapterNumbers.parseChapterNumber("第三话 出发"))
        assertEquals(7, ReaderChapterNumbers.parseChapterNumber("第七课 练习"))
    }

    @Test
    fun doesNotTreatVolumeAsChapter() {
        assertNull(ReaderChapterNumbers.parseChapterNumber("第一卷 风起"))
        assertNull(ReaderChapterNumbers.parseChapterNumber("第二部 云涌"))
        assertNull(ReaderChapterNumbers.parseChapterNumber("第一单元 基础"))
        assertNull(ReaderChapterNumbers.parseChapterNumber("第一部分 总论"))
    }

    @Test
    fun readsEnglishAndRomanNumbers() {
        assertEquals(11, ReaderChapterNumbers.parseChapterNumber("Chapter 11"))
        assertEquals(4, ReaderChapterNumbers.parseChapterNumber("Chapter IV"))
        assertEquals(21, ReaderChapterNumbers.parseChapterNumber("Chapter Twenty-One"))
        assertEquals(3, ReaderChapterNumbers.parseChapterNumber("Lesson Three"))
        assertNull(ReaderChapterNumbers.parseChapterNumber("Chapter Title"))
    }

    @Test
    fun parsesUserInput() {
        assertEquals(1234, ReaderChapterNumbers.parseInput("1234"))
        assertEquals(1234, ReaderChapterNumbers.parseInput("一千二百三十四"))
        assertEquals(12, ReaderChapterNumbers.parseInput("十二"))
        assertEquals(20, ReaderChapterNumbers.parseInput("二十"))
        assertEquals(102, ReaderChapterNumbers.parseInput("一百零二"))
        assertEquals(4, ReaderChapterNumbers.parseInput("IV"))
        assertEquals(21, ReaderChapterNumbers.parseInput("twenty-one"))
        assertNull(ReaderChapterNumbers.parseInput("abc"))
    }

    @Test
    fun parsesTenThousands() {
        assertEquals(10001, ReaderChapterNumbers.parseInput("一万零一"))
        assertEquals(100000, ReaderChapterNumbers.parseInput("十万"))
        assertEquals(1000000, ReaderChapterNumbers.parseInput("一百万"))
    }
}
