/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 目录章节切分契约：认「第X章」「序言」「尾声」这类标题行、记全书字符下标；
 * 正文里出现的「第三章的内容」不算标题；目录页与正文重复的标题只留一条。
 */

package com.linxi.brailleback.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderChaptersTest {

    @Test
    fun detectsNumberedChaptersWithGlobalOffsets() {
        val text = "第一章 落难\n正文内容\n第二章 出山\n正文"
        val chapters = ReaderChapters.detect(text)

        assertEquals(2, chapters.size)
        assertEquals("第一章 落难", chapters[0].title)
        assertEquals(0, chapters[0].startChar)
        assertEquals("第二章 出山", chapters[1].title)
        // "第一章 落难"(6) + \n + "正文内容"(4) + \n = 12
        assertEquals(12, chapters[1].startChar)
    }

    @Test
    fun longBodyLineMentioningChapterIsNotHeading() {
        val text = "第三章的内容如下，我们接着讲主角如何进城，以及他遇到的那位老人。\n第四章 归途"
        val chapters = ReaderChapters.detect(text)

        assertEquals(1, chapters.size)
        assertEquals("第四章 归途", chapters[0].title)
    }

    @Test
    fun shortChapterSentenceWithoutPunctuationIsNotHeading() {
        val text = "第三章的内容如下\n第四章 归途"
        val chapters = ReaderChapters.detect(text)

        assertEquals(1, chapters.size)
        assertEquals("第四章 归途", chapters[0].title)
    }

    @Test
    fun tocPageAndBodyDuplicateKeepsBodyEntry() {
        val text = buildString {
            append("目录\n")
            append("第一章 起始\n")
            append("第二章 发展\n")
            append("第三章 结束\n")
            append("第一章 起始\n")
            append("正文\n")
            append("第二章 发展\n")
            append("正文\n")
            append("第三章 结束\n")
            append("正文")
        }
        val chapters = ReaderChapters.detect(text)

        assertEquals(listOf("第一章 起始", "第二章 发展", "第三章 结束"),
            chapters.map { it.title })
        assertEquals(24, chapters[0].startChar)
        assertEquals(34, chapters[1].startChar)
        assertEquals(44, chapters[2].startChar)
    }

    @Test
    fun `bare chapter number runs from ocr toc page are dropped even before body is scanned`() {
        val text = "目录\n第十四 回\n第十五回\n第十六回\n第十七回\n第十八回"
        assertTrue(ReaderChapters.detect(text).isEmpty())
    }

    @Test
    fun `bare hui heading takes next line as chapter subtitle`() {
        val text = "第三回\n周学道校士拔真才① 胡屠户行凶闹捷报\n话说周进在省城要看贡院。"
        val chapters = ReaderChapters.detect(text)

        assertEquals(1, chapters.size)
        assertEquals("第三回 周学道校士拔真才 胡屠户行凶闹捷报", chapters[0].title)
        assertEquals(0, chapters[0].startChar)
    }

    @Test
    fun `ocr spaces inside chapter number are tolerated and normalized`() {
        val text = "第 三 回\n周学道校士拔真才① 胡屠户行凶闹捷报\n正文。\n\n" +
            "第 四 回\n荐亡斋和尚吃官司① 打秋风乡绅遭横事②\n话说老太太吩咐道。\n\n" +
            "第 五 回\n王秀才议立偏房 严监生疾终正寝\n正文。"

        val chapters = ReaderChapters.detect(text)

        assertEquals(
            listOf(
                "第三回 周学道校士拔真才 胡屠户行凶闹捷报",
                "第四回 荐亡斋和尚吃官司 打秋风乡绅遭横事",
                "第五回 王秀才议立偏房 严监生疾终正寝",
            ),
            chapters.map { it.title },
        )
        assertEquals("第 四 回".let { text.indexOf(it) }, chapters[1].startChar)
    }

    @Test
    fun `already joined hui heading with spaced number is normalized`() {
        val chapters = ReaderChapters.detect("第 四 回 荐亡斋和尚吃官司 打秋风乡绅遭横事\n正文。")

        assertEquals(1, chapters.size)
        assertEquals("第四回 荐亡斋和尚吃官司 打秋风乡绅遭横事", chapters[0].title)
        assertEquals(0, chapters[0].startChar)
    }

    @Test
    fun `merged toc line containing multiple chapter numbers is not a heading`() {
        val text = "第五十五回弹一曲高山流水添四客述往思来第五十六回刘尚书奉旨承祭神宗帝下诏旌贤\n正文"
        assertTrue(ReaderChapters.detect(text).isEmpty())
    }

    @Test
    fun detectsEnglishAndVolumeHeadings() {
        val text = "Chapter 1\nBody\nCHAPTER II\nBody\nPart 3\nBody\nPrologue\nBody"
        val chapters = ReaderChapters.detect(text)

        assertEquals(listOf("Chapter 1", "CHAPTER II", "Part 3", "Prologue"),
            chapters.map { it.title })
        assertEquals(listOf(1, 1, 0, 1), chapters.map { it.level })
    }

    @Test
    fun detectsVolumePrefixAndNamedVolumes() {
        val text = "卷一 少年\n第一章 入城\n下卷 归途\n第二章 重逢"
        val chapters = ReaderChapters.detect(text)

        assertEquals(listOf("卷一 少年", "第一章 入城", "下卷 归途", "第二章 重逢"),
            chapters.map { it.title })
        assertEquals(listOf(0, 1, 0, 1), chapters.map { it.level })
    }

    @Test
    fun detectsNamedHeadings() {
        val text = "序言\n正文\n尾声\n正文"
        val chapters = ReaderChapters.detect(text)

        assertEquals(listOf("序言", "尾声"), chapters.map { it.title })
    }

    @Test
    fun duplicateTocTitleKeptOnce() {
        val text = "第一章 落难\n第一章 落难\n正文"
        val chapters = ReaderChapters.detect(text)

        assertEquals(1, chapters.size)
        assertEquals(0, chapters[0].startChar)
    }

    @Test
    fun emptyOrUnstructuredTextYieldsNothing() {
        assertTrue(ReaderChapters.detect("").isEmpty())
        assertTrue(ReaderChapters.detect("一段没有任何标题的正文，\n只有几行。").isEmpty())
    }

    @Test
    fun hundredsOfChaptersAreKept() {
        val sb = StringBuilder()
        repeat(400) { i -> sb.append("第").append(i + 1).append("章 标题\n正文\n") }
        val chapters = ReaderChapters.detect(sb.toString())
        assertEquals(400, chapters.size)
    }

    @Test
    fun detectsMoreChapterUnitsAndPublishingHeadings() {
        val text = "导论\n第一话 相遇\n第二话 重逢\n第一单元 基础\n第一课 入门\n第二课 练习\n致谢\n参考文献"
        val chapters = ReaderChapters.detect(text)

        assertEquals(
            listOf("导论", "第一话 相遇", "第二话 重逢", "第一单元 基础",
                "第一课 入门", "第二课 练习", "致谢", "参考文献"),
            chapters.map { it.title })
        assertEquals(
            listOf(1, 1, 1, 0, 1, 1, 1, 1),
            chapters.map { it.level })
    }

    @Test
    fun detectsMarkdownHeadingsAndKeepsBodySentencesOut() {
        val text = "# 书名\n## 初遇\n## 重逢\n## 第三章的内容如下\n正文"
        val chapters = ReaderChapters.detect(text)

        assertEquals(listOf("书名", "初遇", "重逢"), chapters.map { it.title })
        assertEquals(listOf(0, 1, 1), chapters.map { it.level })
    }

    @Test
    fun tocPageDedupeIgnoresBracketAndPunctuationDifferences() {
        val text = "第一章（上）\n第二章（下）\n第一章 上\n第二章 下"
        val chapters = ReaderChapters.detect(text)

        assertEquals(listOf("第一章 上", "第二章 下"), chapters.map { it.title })
    }

    @Test
    fun blocksSplitThousandsOfChapters() {
        val chapters = (1..301).map {
            ReaderChapters.Chapter("第${it}章 标题", it * 10)
        }
        val blocks = ReaderChapters.blocks(chapters)

        assertEquals(2, blocks.size)
        assertEquals(listOf(200, 101), blocks.map { it.count })
        assertEquals("第1-200章", blocks[0].title)
        assertEquals("第201-301章", blocks[1].title)
        assertEquals(0, blocks[0].startIndex)
        assertEquals(200, blocks[1].startIndex)
    }

    @Test
    fun blocksSplitThreeThousandChapters() {
        val chapters = (1..3000).map {
            ReaderChapters.Chapter("第${it}章 标题", it * 10)
        }
        val blocks = ReaderChapters.blocks(chapters)

        assertEquals(15, blocks.size)
        assertEquals(200, blocks.first().count)
        assertEquals("第2801-3000章", blocks.last().title)
    }
}
