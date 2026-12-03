package com.linxi.brailleback.wrapping

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 标题文字规则：章节标题、前后记、英文 Chapter；普通正文不误判。
 */
class HeadingRulesTest {

    @Test
    fun `chapter headings match`() {
        assertTrue(HeadingRules.looksLikeHeading("第一章 初见"))
        assertTrue(HeadingRules.looksLikeHeading("第12节 开始"))
        assertTrue(HeadingRules.looksLikeHeading("第七回"))
        assertTrue(HeadingRules.looksLikeHeading("第三卷 风起"))
        assertTrue(HeadingRules.looksLikeHeading("Chapter 3"))
        assertTrue(HeadingRules.looksLikeHeading("PART IV"))
    }

    @Test
    fun `front and back matter match`() {
        listOf("序", "序言", "跋", "前言", "后记", "尾声", "引言", "结语", "目录").forEach {
            assertTrue(it, HeadingRules.looksLikeHeading(it))
        }
    }

    @Test
    fun `ordinary prose is not a heading`() {
        assertFalse(HeadingRules.looksLikeHeading("这是正文里的一句话。"))
        assertFalse(HeadingRules.looksLikeHeading("一、先看第一个问题"))
        assertFalse(HeadingRules.looksLikeHeading("第"))
    }

    @Test
    fun `long or multiline text is not a heading`() {
        assertFalse(HeadingRules.looksLikeHeading("第一章" + "长".repeat(80)))
        assertFalse(HeadingRules.looksLikeHeading("第一章\n正文"))
    }

    // ---------- 层级（GB/T 44725-2024 4.5.1：三级以下抬头排） ----------

    @Test
    fun `levels follow book structure`() {
        assertEquals(HeadingRules.LEVEL_VOLUME, HeadingRules.levelOf("第三卷 风起"))
        assertEquals(HeadingRules.LEVEL_VOLUME, HeadingRules.levelOf("第二部"))
        assertEquals(HeadingRules.LEVEL_CHAPTER, HeadingRules.levelOf("第一章 初见"))
        assertEquals(HeadingRules.LEVEL_CHAPTER, HeadingRules.levelOf("第七回"))
        assertEquals(HeadingRules.LEVEL_SECTION, HeadingRules.levelOf("第12节 开始"))
        assertEquals(HeadingRules.LEVEL_SECTION, HeadingRules.levelOf("第三课"))
    }

    @Test
    fun `front and back matter are chapter level`() {
        listOf("序", "序言", "跋", "前言", "后记", "尾声", "引言", "结语", "目录", "Chapter 3", "PART IV")
            .forEach { assertEquals(it, HeadingRules.LEVEL_CHAPTER, HeadingRules.levelOf(it)) }
    }

    @Test
    fun `deep ordinals are level four and below`() {
        assertEquals(HeadingRules.LEVEL_ORDINAL_CN, HeadingRules.levelOf("第三条 适用范围"))
        assertEquals(HeadingRules.LEVEL_ORDINAL_PAREN, HeadingRules.levelOf("（一）总则"))
        assertEquals(HeadingRules.LEVEL_ORDINAL_PAREN, HeadingRules.levelOf("(2) 材料"))
        assertEquals(HeadingRules.LEVEL_ORDINAL_DIGIT, HeadingRules.levelOf("1. 概述"))
        assertEquals(HeadingRules.LEVEL_ORDINAL_DIGIT, HeadingRules.levelOf("3）结论"))
        assertEquals(HeadingRules.LEVEL_ORDINAL_DIGIT, HeadingRules.levelOf("①要点"))
    }

    @Test
    fun `cn ordinal without brackets is deliberately not leveled`() {
        // 「一、先看第一个问题」连标题都不算（见上一个用例），更不能定级：
        // 中文正文用「一、」开头的普通段落太多。
        assertNull(HeadingRules.levelOf("一、先看第一个问题"))
        assertFalse(HeadingRules.looksLikeHeading("一、先看第一个问题"))
    }

    @Test
    fun `prose and overlong text have no level`() {
        assertNull(HeadingRules.levelOf("这是正文里的一句话。"))
        assertNull(HeadingRules.levelOf("（一）" + "长".repeat(80)))
        assertNull(HeadingRules.levelOf("（一）\n第二行"))
        assertNull(HeadingRules.levelOf(null))
    }

    @Test
    fun `level table stays ordered from coarse to fine`() {
        // 抬头的分界线是 4：低于 4 居中、达到 4 抬头，顺序不能乱。
        assertTrue(HeadingRules.LEVEL_VOLUME < HeadingRules.LEVEL_CHAPTER)
        assertTrue(HeadingRules.LEVEL_CHAPTER < HeadingRules.LEVEL_SECTION)
        assertTrue(HeadingRules.LEVEL_SECTION < HeadingRules.FIRST_INDENT_LEVEL)
        assertEquals(HeadingRules.LEVEL_ORDINAL_CN, HeadingRules.FIRST_INDENT_LEVEL)
    }

    // ---------- 完整定级（节点语义 × 文字规则） ----------

    @Test
    fun `semantic heading without recognizable numbering is chapter level`() {
        // WebView 的 h1~h6 只报「是标题」，不报级别；文字也认不出层级时
        // 按章一级处理，保持原来的居中行为。
        assertEquals(HeadingRules.LEVEL_CHAPTER, HeadingRules.levelFor(true, "概述"))
        assertEquals(HeadingRules.LEVEL_CHAPTER, HeadingRules.levelFor(true, "编者的话"))
    }

    @Test
    fun `semantic heading with deep numbering is leveled by text`() {
        // 这条是 P1 的核心场景：前端把「（一）总则」标成了 heading，
        // 只按「是标题」处理会把它居中，而国标要求三级以下抬头排。
        assertEquals(HeadingRules.LEVEL_ORDINAL_PAREN, HeadingRules.levelFor(true, "（一）总则"))
        assertEquals(HeadingRules.LEVEL_ORDINAL_DIGIT, HeadingRules.levelFor(true, "1. 概述"))
        assertEquals(HeadingRules.LEVEL_ORDINAL_CN, HeadingRules.levelFor(true, "第三条 适用范围"))
        // 三级及以前仍居中
        assertEquals(HeadingRules.LEVEL_SECTION, HeadingRules.levelFor(true, "第12节 开始"))
        assertEquals(HeadingRules.LEVEL_CHAPTER, HeadingRules.levelFor(true, "第一章 初见"))
    }

    @Test
    fun `no semantics and unrecognizable text means not a heading`() {
        assertNull(HeadingRules.levelFor(false, "概述"))
        assertNull(HeadingRules.levelFor(false, "一、先看第一个问题"))
        // 但文字本身认得出来时，不需要语义也是标题
        assertEquals(HeadingRules.LEVEL_CHAPTER, HeadingRules.levelFor(false, "第一章 初见"))
    }

    @Test
    fun `semantics does not rescue overlong or multiline text`() {
        assertNull(HeadingRules.levelFor(true, "长".repeat(80)))
        assertNull(HeadingRules.levelFor(true, "概述" + "\n" + "正文"))
        assertNull(HeadingRules.levelFor(true, "   "))
    }
}
