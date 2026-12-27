/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 两级目录契约：卷（第X卷/部/篇/集）是第 0 级，章（第X章/节/回、序言、尾声…）是第 1 级；
 * group() 只在真的有两组以上时才给结果，没卷、只有一个卷都退回平铺；
 * 卷之前先出现的章归「开头」组；卷下 0 章不列出。
 */

package com.linxi.brailleback.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderChaptersLevelTest {

    private fun chaptersOf(text: String) = ReaderChapters.detect(text)

    @Test
    fun volumeUnitsAreLevelZero() {
        val text = "第一卷 落难江湖\n第一章 入城\n第二部 少年时\n第二篇 出山\n第三集 归途"
        val chapters = chaptersOf(text)

        assertEquals(
            listOf(
                ReaderChapters.LEVEL_VOLUME,
                ReaderChapters.LEVEL_CHAPTER,
                ReaderChapters.LEVEL_VOLUME,
                ReaderChapters.LEVEL_VOLUME,
                ReaderChapters.LEVEL_VOLUME,
            ),
            chapters.map { it.level },
        )
    }

    @Test
    fun namedHeadingsAreLevelChapter() {
        val chapters = chaptersOf("序言\n正文\n尾声\n正文")

        assertEquals(listOf("序言", "尾声"), chapters.map { it.title })
        assertTrue(chapters.all { it.level == ReaderChapters.LEVEL_CHAPTER })
    }

    @Test
    fun groupSplitsChaptersByVolume() {
        val chapters = chaptersOf(
            "第一卷 落难江湖\n第一章 入城\n第二章 出城\n第二卷 归途\n第三章 重逢",
        )

        val groups = ReaderChapters.group(chapters)

        assertEquals(2, groups.size)
        assertEquals("第一卷 落难江湖", groups[0].title)
        assertEquals(1, groups[0].startIndex)
        assertEquals(2, groups[0].count)
        assertEquals("第二卷 归途", groups[1].title)
        assertEquals(4, groups[1].startIndex)
        assertEquals(1, groups[1].count)
        assertFalse(groups[0].isHead)
    }

    @Test
    fun bookWithoutVolumesHasNoGroups() {
        val chapters = chaptersOf("第一章 入城\n第二章 出城\n尾声")

        assertTrue(ReaderChapters.group(chapters).isEmpty())
        assertTrue(ReaderChapters.group(emptyList()).isEmpty())
    }

    @Test
    fun chaptersBeforeFirstVolumeBecomeHeadGroup() {
        val chapters = chaptersOf("序章\n第一章 入城\n第一卷 落难江湖\n第二章 出城")

        val groups = ReaderChapters.group(chapters)

        assertEquals(2, groups.size)
        assertTrue("书名页之后、第一个卷之前的章要单独成组", groups[0].isHead)
        assertEquals(0, groups[0].startIndex)
        assertEquals(2, groups[0].count)
        assertEquals("", groups[0].title)
        assertEquals("第一卷 落难江湖", groups[1].title)
        assertEquals(3, groups[1].startIndex)
        assertEquals(1, groups[1].count)
    }

    @Test
    fun singleVolumeFallsBackToFlat() {
        // 只有一个卷时多一级只是多按一次，不如平铺。
        val chapters = chaptersOf("第一卷 落难江湖\n第一章 入城\n第二章 出城")

        assertTrue(ReaderChapters.group(chapters).isEmpty())
    }

    @Test
    fun volumeWithoutChaptersIsNotListed() {
        val chapters = chaptersOf(
            "第一卷 落难江湖\n第一章 入城\n第二卷 空卷\n第三卷 归途\n第二章 重逢",
        )

        val groups = ReaderChapters.group(chapters)

        assertEquals(2, groups.size)
        assertEquals("第一卷 落难江湖", groups[0].title)
        assertEquals(1, groups[0].count)
        assertEquals("第三卷 归途", groups[1].title)
        assertEquals(4, groups[1].startIndex)
        assertEquals(1, groups[1].count)
    }

    @Test
    fun allVolumesEmptyYieldsNoGroups() {
        val chapters = chaptersOf("第一卷 甲\n第二卷 乙\n第三卷 丙")

        assertTrue(ReaderChapters.group(chapters).isEmpty())
    }

    @Test
    fun groupCountsCoverEveryChapterAfterFirstVolume() {
        val sb = StringBuilder()
        repeat(3) { v ->
            sb.append("第").append(v + 1).append("卷 卷名\n")
            repeat(4) { c -> sb.append("第").append(c + 1).append("章 标题\n正文\n") }
        }
        val chapters = chaptersOf(sb.toString())

        val groups = ReaderChapters.group(chapters)

        assertEquals(3, groups.size)
        assertEquals(listOf(4, 4, 4), groups.map { it.count })
        // 每组都真的指向自己那几个章：前一条是它自己的卷标题，组内全是章。
        groups.forEach { g ->
            assertEquals(ReaderChapters.LEVEL_VOLUME, chapters[g.startIndex - 1].level)
            assertEquals(g.title, chapters[g.startIndex - 1].title)
            for (k in g.startIndex until g.startIndex + g.count) {
                assertEquals(ReaderChapters.LEVEL_CHAPTER, chapters[k].level)
            }
        }
    }

    @Test
    fun appendicesAfterLastVolumeBecomeTheirOwnGroup() {
        val chapters = listOf(
            ReaderChapters.Chapter("第一篇 正文", 0, ReaderChapters.LEVEL_VOLUME),
            ReaderChapters.Chapter("第一章 开端", 10),
            ReaderChapters.Chapter("第二章 发展", 20),
            ReaderChapters.Chapter("附一：译后记", 30),
            ReaderChapters.Chapter("附二：作者年表", 40),
        )

        val groups = ReaderChapters.group(chapters)

        assertEquals(2, groups.size)
        assertEquals("第一篇 正文", groups[0].title)
        assertEquals(2, groups[0].count)
        assertEquals("附录", groups[1].title)
        assertEquals(3, groups[1].startIndex)
        assertEquals(2, groups[1].count)
    }

    @Test
    fun detectStillDedupesAndKeepsHundredsOfEntries() {
        val dup = chaptersOf("第一章 落难\n第一章 落难\n正文")
        assertEquals(1, dup.size)

        val sb = StringBuilder()
        repeat(400) { i ->
            sb.append("第").append(i + 1).append("卷 卷名\n正文\n")
            sb.append("第").append(i + 1).append("章 标题\n正文\n")
        }
        val all = chaptersOf(sb.toString())
        assertEquals(800, all.size)
        // 不截断也不许把层级弄乱：卷仍是 0、章仍是 1。
        assertTrue(all.any { it.level == ReaderChapters.LEVEL_VOLUME })
        assertTrue(all.any { it.level == ReaderChapters.LEVEL_CHAPTER })
    }
}
