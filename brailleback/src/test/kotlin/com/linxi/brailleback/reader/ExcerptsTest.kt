/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 摘录取文的边界：按空行分段、前后各取 2 段、到书首书末截断不补空串、
 * 同段多书签只出一份、\r\n 兼容、空输入空结果。
 */

package com.linxi.brailleback.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExcerptsTest {

    /** 8 段，每段一句话，段间一个空行。 */
    private val eight = (1..8).joinToString("\n\n") { "第${it}段" }

    @Test
    fun hitInFirstParagraphClampsAtBookStart() {
        val excerpts = Excerpts.build(eight, listOf(0))

        assertEquals(1, excerpts.size)
        assertEquals(listOf("第1段", "第2段", "第3段"), excerpts[0].paragraphs)
    }

    @Test
    fun hitInLastParagraphClampsAtBookEnd() {
        val last = eight.lastIndexOf("第8段")
        val excerpts = Excerpts.build(eight, listOf(last))

        assertEquals(listOf("第6段", "第7段", "第8段"), excerpts[0].paragraphs)
    }

    @Test
    fun takesExactlyTwoParagraphsEitherSide() {
        // 命中第 2 段：只能往前取到第 1 段，第 4 段（+2）是最后允许的一段。
        val hit = eight.indexOf("第2段")
        val excerpts = Excerpts.build(eight, listOf(hit))
        assertEquals(listOf("第1段", "第2段", "第3段", "第4段"), excerpts[0].paragraphs)
        assertTrue(excerpts[0].paragraphs.none { it.isBlank() })
    }

    @Test
    fun thirdParagraphBeyondWindowIsNotIncluded() {
        // 命中第 4 段：前后各 2 段正好是第 2..6 段，第 7 段不许混进来。
        val hit = eight.indexOf("第4段")
        val excerpts = Excerpts.build(eight, listOf(hit))

        assertEquals(listOf("第2段", "第3段", "第4段", "第5段", "第6段"),
            excerpts[0].paragraphs)
    }

    @Test
    fun twoBookmarksInSameParagraphProduceOneExcerpt() {
        val hit = eight.indexOf("第4段")
        val excerpts = Excerpts.build(eight, listOf(hit, hit + 2))

        assertEquals(1, excerpts.size)
        assertEquals(hit, excerpts[0].charPosition)
    }

    @Test
    fun distinctParagraphsAreOrderedByPosition() {
        val later = eight.indexOf("第6段")
        val earlier = eight.indexOf("第2段")
        val excerpts = Excerpts.build(eight, listOf(later, earlier))

        assertEquals(2, excerpts.size)
        assertEquals(earlier, excerpts[0].charPosition)
        assertEquals(later, excerpts[1].charPosition)
    }

    @Test
    fun crlfIsTreatedAsBlankLineSeparatorAndStripped() {
        val text = "第1段\r\n\r\n第2段\r\n\r\n第3段"
        val hit = text.indexOf("第2段")
        val excerpts = Excerpts.build(text, listOf(hit))

        assertEquals(listOf("第1段", "第2段", "第3段"), excerpts[0].paragraphs)
        assertTrue(excerpts[0].paragraphs.none { it.contains('\r') })
    }

    @Test
    fun consecutiveBlankLinesAreOneSeparator() {
        val text = "第1段\n\n\n\n第2段\n\n\n第3段"
        val hit = text.indexOf("第2段")
        val excerpts = Excerpts.build(text, listOf(hit))

        assertEquals(listOf("第1段", "第2段", "第3段"), excerpts[0].paragraphs)
    }

    @Test
    fun emptyInputYieldsEmptyList() {
        assertTrue(Excerpts.build("", listOf(0)).isEmpty())
        assertTrue(Excerpts.build(eight, emptyList()).isEmpty())
        assertTrue(Excerpts.build("", emptyList()).isEmpty())
    }

    @Test
    fun outOfRangePositionsAreIgnored() {
        assertTrue(Excerpts.build(eight, listOf(-1, eight.length + 10)).isEmpty())
    }

    @Test
    fun positionOnBlankBoundaryBelongsToNextParagraph() {
        // 第 1 段之后那个空行（\n\n 的第二个 \n）归到第 2 段。
        val blank = eight.indexOf("第2段") - 1
        val excerpts = Excerpts.build(eight, listOf(blank))

        assertEquals(1, excerpts.size)
        assertTrue(excerpts[0].paragraphs.contains("第2段"))
    }

    @Test
    fun zeroWindowReturnsOnlyHitParagraph() {
        val hit = eight.indexOf("第5段")
        val excerpts = Excerpts.build(eight, listOf(hit), before = 0, after = 0)

        assertEquals(listOf("第5段"), excerpts[0].paragraphs)
    }

    @Test
    fun sectionIndexesMatchBuildGrouping() {
        val a = eight.indexOf("第3段")
        val b = eight.indexOf("第4段")
        val sections = Excerpts.sectionIndexes(eight, listOf(a, b))

        assertEquals(listOf(2, 3), sections)
        assertEquals(-1, Excerpts.sectionIndexes(eight, listOf(eight.length + 1)).single())
    }
}
