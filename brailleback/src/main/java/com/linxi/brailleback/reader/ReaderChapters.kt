/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 目录的章节切分：从明眼原文里认「第X章/回/卷」「序言」「尾声」这类标题行。
 * 纯 JVM，不碰 Android：识别规则可单测，阅读器只负责把章节起始字映射到盲文流偏移。
 *
 * 为什么不再按页分组：一本 300 万字的书按 10 页一组能拆出上万条「第 1-10 页」，
 * 盲人用户听下来全是页码、没有任何可用来找内容的线索。章节标题是书自己给的
 * 结构，标书名、卷名比页码有用得多；识别不到时才退回分组。
 */

package com.linxi.brailleback.reader

object ReaderChapters {

    /**
     * 一章（或一卷）：[title] 是给用户听的短标题，[startChar] 是它在全文里的字符下标。
     *
     * [level] 是层级：0 = 卷/部/篇/集，1 = 章/节/回，以及序言、尾声这类固定名。
     * 默认 1 是为了让老的构造点（没有卷的平铺目录）不用改。
     */
    data class Chapter(val title: String, val startChar: Int, val level: Int = LEVEL_CHAPTER)

    /**
     * 卷目录里的一组：[title] 卷标题，[startIndex] 该组第一个条目在 chapters 里的下标，
     * [count] 该组有几个条目。
     *
     * [isHead] 为真是「正文开头、第一个卷标题之前」的那一组：这组的名字不是书里写的，
     * 调用方要换成自己的文案（「开头」），不能把它念成某个卷名。
     */
    data class TocGroup(
        val title: String,
        val startIndex: Int,
        val count: Int,
        val isHead: Boolean = false,
    )

    /** 层级：卷一级。 */
    const val LEVEL_VOLUME = 0
    /** 层级：章一级（也是默认值）。 */
    const val LEVEL_CHAPTER = 1

    /** 单章标题的最大长度：超过就该是正文了（长句里也会出现「第三章」）。 */
    private const val MAX_TITLE_CHARS = 32

    /** 目录最多给这么多条：再多听不过来，也点不过来。 */
    private const val MAX_ENTRIES = 300

    /** 章节标题：第X章/节/回/卷/部/篇/集，或序言、尾声这类固定名。 */
    private val NUMBERED = Regex(
        "^\\s*第[0-9０-９零〇一二三四五六七八九十百千万两]+\\s*[章节回卷部篇集]")
    private val NAMED = listOf(
        "序章", "序言", "自序", "代序", "前言", "引子", "楔子",
        "尾声", "终章", "后记", "跋", "附录", "番外", "外传", "大结局",
    )

    /** 卷一级的单位字：「第一卷」「第二部」「第三篇」「第四集」都算卷。 */
    private val VOLUME_UNITS = charArrayOf('卷', '部', '篇', '集')

    /**
     * 扫描全文，返回章节列表（至少两条才有意义，调用方自己判）。
     *
     * @param text 明眼原文（翻译前的文本）
     */
    fun detect(text: String): List<Chapter> {
        if (text.isEmpty()) return emptyList()
        val out = ArrayList<Chapter>()
        var offset = 0
        for (line in text.split('\n')) {
            val start = offset
            offset += line.length + 1
            val title = line.trim().trim('\r')
            if (title.isEmpty() || title.length > MAX_TITLE_CHARS) continue
            val level = headingLevel(title) ?: continue
            // 同一标题连着出现（小说目录页 + 正文标题）只留第一条
            if (out.isNotEmpty() && out.last().title == title) continue
            if (out.isNotEmpty() && out.last().startChar == start) continue
            out.add(Chapter(title, start, level))
            if (out.size >= MAX_ENTRIES) break
        }
        return out
    }

    /**
     * 标题判定兼定层级：不是标题返回 null。
     *
     * 「第一卷」和「第一章」命中同一条编号正则，层级要靠最后那个单位字来分——
     * 所以取 [Regex.find] 命中的那一段（正则只吃到单位字为止），用它的末字判。
     */
    private fun headingLevel(title: String): Int? {
        val m = NUMBERED.find(title)
        if (m != null) {
            // 「第三章的内容如下」这种正文也会命中编号正则，用长度与结尾兜一层：
            // 标题一般不长，也不以句号结尾。
            if (title.endsWith("。") || title.endsWith("，")) return null
            val unit = m.value.lastOrNull() ?: return null
            return if (unit in VOLUME_UNITS) LEVEL_VOLUME else LEVEL_CHAPTER
        }
        if (NAMED.any { title == it || title.startsWith("$it ") || title.startsWith("$it：") }) {
            return LEVEL_CHAPTER
        }
        return null
    }

    /**
     * 把章节列表按卷分组，供「先选卷、再选章」的两级目录用。
     *
     * 规则（边界都写在这里，调用方不用猜）：
     * - **没有卷**（没有任何 level=0 的条目）→ 返回空列表，调用方走老的单级平铺；
     * - **最多只剩一组** → 也返回空列表：只有一个卷时多一级只是让盲人用户多按一次，
     *   平铺更省事；
     * - 卷之后出现的章都归该卷，直到下一个卷标题；
     * - 第一个卷**之前**先出现的章归到一个 `isHead` 组（书名页后直接「第一章」很常见），
     *   这组没有书里的名字，[TocGroup.title] 留空由调用方填文案；
     * - 某卷下 0 章（连续两个卷标题）→ **不列出该卷**：它没有可读内容，
     *   念「共 0 章」既怪又占一次滑动；若全书所有卷都 0 章，结果自然为空，退回平铺。
     */
    fun group(chapters: List<Chapter>): List<TocGroup> {
        if (chapters.none { it.level == LEVEL_VOLUME }) return emptyList()
        val out = ArrayList<TocGroup>()
        var i = 0
        while (i < chapters.size && chapters[i].level != LEVEL_VOLUME) i++
        if (i > 0) out.add(TocGroup("", 0, i, isHead = true))
        while (i < chapters.size) {
            val start = i + 1
            var j = start
            while (j < chapters.size && chapters[j].level != LEVEL_VOLUME) j++
            val count = j - start
            if (count > 0) out.add(TocGroup(chapters[i].title, start, count))
            i = j
        }
        return if (out.size > 1) out else emptyList()
    }
}
