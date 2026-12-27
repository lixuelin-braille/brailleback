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

import com.linxi.brailleback.DocumentLayout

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
    private const val MAX_TITLE_CHARS = 60

    /** 目录最多给这么多条；几千章网文也要完整保留，不在 300 条处截断。 */
    private const val MAX_ENTRIES = 20000

    /** 先收集这么多候选标题，再做目录页去重；最终仍只输出 [MAX_ENTRIES] 条。 */
    private const val MAX_RAW_CANDIDATES = 30000

    /** 大目录分块大小：每块 200 章，避免一次铺几千条让读屏滑到崩溃。 */
    const val DEFAULT_BLOCK_SIZE = 200

    /** 连续多少条标题才算「目录页」；少于此数不做跨段去重。 */
    private const val TOC_RUN_MIN = 3

    /** 目录页相邻条目之间最多隔几行（允许空行或单独一行的页码）。 */
    private const val TOC_RUN_GAP = 3

    /** 题号：`1.` `2．` `3、` `4)` —— 题目文档、试卷的一题一行。 */
    private val ITEM_NUMBER = Regex("^\\s*(\\d{1,3})\\s*[.．、)）]\\s*(\\S.*)$")

    /** 大题号：`一、` `二、` —— 试卷里的题型分组。 */
    private val ITEM_SECTION = Regex("^\\s*([一二三四五六七八九十]{1,3})\\s*[、.．]\\s*(\\S.*)$")

    /** 题号目录至少要有这么多条才当真：零散编号（选项 1)、图注 2.）不当目录。 */
    private const val MIN_ITEM_CHAPTERS = 3

    /** 其中「连号递增」至少这么多条：一题一行才递增，正文条目通常不递增。 */
    private const val MIN_ITEM_ASCENDING = 3

    /** 目录页条目之间允许出现的「非标题行」：空行或只有页码 / 罗马数字。 */
    private val PAGE_NUMBER_LINE = Regex(
        "^[0-9０-９ivxlcdmIVXLCDM\\s\\-—.．、,，]+$")

    /** 中文章节编号用到的数字字符（含全角数字）。 */
    private const val NUMBER_CHARS = "0-9０-９零〇一二三四五六七八九十百千万两"

    /**
     * 章节标题：第X章/节/回/话/幕/场/课/讲，以及卷一级的第X卷/部/篇/集/编/辑/册/单元/季/部分。
     *
     * OCR 扫描件常在「第 / 数 / 单位」之间插空格（例如「第 四 回」），
     * 这里允许编号内部带空白；真正的标题显示前再由 [normalizeChapterNumberSpacing] 收紧。
     */
    private const val NUMBERED_PATTERN =
        "第\\s*[$NUMBER_CHARS](?:\\s*[$NUMBER_CHARS])*\\s*" +
            "([章节回话幕场课讲卷部篇集编辑册季]|单元|部分)"

    /** 把标题开头的「第 四 回」收紧成「第四回」，保留后面的回目与空白。 */
    private val CHAPTER_NUMBER_PREFIX = Regex(
        "^\\s*第\\s*([$NUMBER_CHARS](?:\\s*[$NUMBER_CHARS])*)\\s*" +
            "([章节回话幕场课讲卷部篇集编辑册季]|单元|部分)",
    )

    private val NUMBERED = Regex("^\\s*$NUMBERED_PATTERN")

    /** 只在标题里找编号段（不要求开头），用来排除把好几回粘成一行的目录页残片。 */
    private val NUMBERED_ANYWHERE = Regex(NUMBERED_PATTERN)

    /** 只有「第X回」三个字、后面没有回目的裸标题。 */
    private val BARE_HUI = Regex(
        "^第[0-9０-９零〇一二三四五六七八九十百千万两]+回$",
    )

    /** 只剩编号和单位（「第十四回」「第三章」），没有后面的标题文字。 */
    private val BARE_NUMBERED = Regex(
        "^第[0-9０-９零〇一二三四五六七八九十百千万两]+(?:[章节回话幕场课讲卷部篇集编辑册季]|单元|部分)$",
    )

    /** 「卷一」「卷二」这种不带「第」的卷标题；后面必须跟空白或分隔符，避免误认「卷起」。 */
    private val VOLUME_PREFIX = Regex(
        "^\\s*卷[0-9０-９零〇一二三四五六七八九十百千万两]+(?=\\s|$|[：:、.．\\-—])")

    /** 英文标题：Chapter 1 / Chapter IV / Chapter Twenty-One / Part 2 / Book 1 / Unit 3。 */
    private val ENGLISH_NUMBERED = Regex(
        "^\\s*(chapter|section|lesson|lecture|unit|part|book)\\s+" +
            "([0-9]+|[ivxlcdm]+|[a-z]+(?:[\\s-][a-z]+)?)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** Markdown ATX 标题：`# 标题`、`## 标题`，最多 6 个 #。 */
    private val MARKDOWN_HEADING = Regex(
        "^\\s{0,3}(#{1,6})\\s+(.+?)\\s*#*\\s*$")

    private val NAMED = listOf(
        "序", "序章", "序言", "自序", "代序", "前言", "引子", "楔子",
        "导论", "绪论", "引言", "导言", "结语", "结论",
        "尾声", "终章", "后记", "跋", "附录", "番外", "外传", "大结局",
        "出版说明", "译者序", "推荐序", "导读", "凡例", "编后记",
        "致谢", "参考文献", "索引", "注释", "年表", "大事记", "人物表",
    )

    /** 这些是目录页/封面页本身，不能当成一条章节。 */
    private val NON_HEADING = listOf(
        "目录", "contents", "tableofcontents", "封面", "版权", "版权页",
        "扉页", "书名页", "出版信息",
    )

    /** 没有「第」字的卷名，常见于网文合集或出版合集。 */
    private val VOLUME_NAMED = listOf(
        "上卷", "中卷", "下卷", "上篇", "中篇", "下篇",
        "上部", "中部", "下部", "上册", "中册", "下册",
        "上编", "中编", "下编", "上辑", "中辑", "下辑",
    )

    /** 英文固定名；不含 Contents，目录页本身不该成为一条章节。 */
    private val ENGLISH_NAMED = listOf(
        "prologue", "epilogue", "preface", "foreword",
        "introduction", "afterword", "appendix",
        "acknowledgments", "acknowledgements", "references",
        "bibliography", "index", "conclusion",
    )

    /** 编号后面直接跟这些字，基本是正文句子而不是标题。 */
    private val BODY_AFTER_UNIT = setOf(
        '的', '是', '在', '把', '被', '让', '使', '将',
        '又', '还', '就', '才', '不', '没', '有', '所',
    )

    /** 卷一级的单位：「第一卷」「第二部」「第三篇」「第四集」「第一单元」「第一部分」都算卷。 */
    private val VOLUME_UNITS = setOf(
        "卷", "部", "篇", "集", "编", "辑", "册", "季", "单元", "部分",
    )

    /** 去重用的噪声字符：空白、全角空格、各种标点。 */
    private val TITLE_NOISE = Regex("[\\s\\u3000\\p{P}]")

    private data class Candidate(
        val title: String,
        val key: String,
        val startChar: Int,
        val level: Int,
        val lineIndex: Int,
        /**
         * 本条与上一条候选之间的行是否「干净」：全是空行或页码行，才算目录页相邻条目。
         * 扫描时顺带记下来，目录页去重就不用回头按行下标取整表。
         */
        val gapClean: Boolean = true,
    )

    /**
     * 扫描全文，返回章节列表（至少两条才有意义，调用方自己判）。
     *
     * 行用 `splitToSequence` 惰性产出：大合集不再一次性把整本书的行表铺进堆；
     * 正则匹配只在向前扫描时逐行发生。本函数是纯 JVM 同步计算，调用方应放到后台线程。
     *
     * [layout] 来自 DOCX / ODT / EPUB / HTML / Markdown 的结构化解析；只要里面有
     * 至少两条真实标题，就直接以真实标题作目录，不再从正文猜「第X章」。
     *
     * @param text 明眼原文（翻译前的文本）
     */
    fun detect(
        text: String,
        itemNumbering: Boolean = false,
        layout: DocumentLayout? = null,
    ): List<Chapter> {
        if (text.isEmpty()) return emptyList()
        val structured = structuredChapters(text, layout)
        if (structured.size >= 2) return structured
        if (itemNumbering) {
            val items = itemChapters(text.splitToSequence('\n'))
            if (items.size >= MIN_ITEM_CHAPTERS) return items
        }
        val candidates = collectCandidates(text.splitToSequence('\n'))
        val kept = dropTocPageEntries(candidates)
        val out = buildChapters(withHuiSubtitles(text, kept))
        return if (out.size > MAX_ENTRIES) out.subList(0, MAX_ENTRIES) else out
    }

    /** 把「第 四 回」「第十四 回」开头的编号收紧成「第四回」「第十四回」。 */
    internal fun normalizeChapterNumberSpacing(title: String): String {
        val m = CHAPTER_NUMBER_PREFIX.find(title) ?: return title
        val number = m.groupValues[1].replace(Regex("\\s+"), "")
        val unit = m.groupValues[2]
        return title.substring(0, m.range.first) + "第" + number + unit +
            title.substring(m.range.last + 1)
    }

    /** 回目里 OCR 带出来的注码（①、②…）不进目录，正文原文仍保留。 */
    private val HUI_HEADING_PREFIX = Regex("^第[$NUMBER_CHARS]+回(?:\\s|$)")

    private fun tocHeadingTitle(raw: String): String {
        val normalized = normalizeChapterNumberSpacing(raw)
        if (!HUI_HEADING_PREFIX.containsMatchIn(normalized)) return normalized
        return normalized.replace(Regex("[①-⑳]"), "").replace(Regex("\\s+"), " ").trim()
    }

    /**
     * 扫描 PDF 的正文清理：单独一行的「第X回」（允许 OCR 插空格）紧跟回目时，
     * 拼回同一行，正文和目录都从「第X回 回目」这一整行起读。
     */
    internal fun mergeHuiHeadingLine(heading: String, nextLine: String): String? {
        val normalized = normalizeChapterNumberSpacing(heading.trim())
        if (!BARE_HUI.matches(normalized)) return null
        val subtitle = nextLine.trim().replace(Regex("\\s+"), " ")
        if (!isHuiSubtitle(subtitle)) return null
        return "$normalized $subtitle"
    }

    /** 正文里单独一行的「第X回」后面紧跟回目时，把回目拼进目录标题。 */
    private fun withHuiSubtitles(text: String, candidates: List<Candidate>): List<Candidate> =
        candidates.map { c ->
            val normalized = normalizeChapterNumberSpacing(c.title)
            if (!isBareHuiHeading(normalized)) {
                if (normalized == c.title) c else {
                    c.copy(title = normalized, key = normalizeForCompare(normalized))
                }
            } else {
                val subtitle = huiSubtitleAfter(text, c.startChar)
                if (subtitle == null) {
                    if (normalized == c.title) c else {
                        c.copy(title = normalized, key = normalizeForCompare(normalized))
                    }
                } else {
                    val title = normalized + " " + subtitle
                    c.copy(title = title, key = normalizeForCompare(title))
                }
            }
        }

    private fun isBareHuiHeading(title: String): Boolean =
        BARE_HUI.matches(title.replace(Regex("\\s+"), ""))

    private fun huiSubtitleAfter(text: String, headingStart: Int): String? {
        var end = text.indexOf('\n', headingStart)
        if (end < 0) return null
        while (end < text.length) {
            val start = end + 1
            val nextEnd = text.indexOf('\n', start).let { if (it < 0) text.length else it }
            val line = text.substring(start, nextEnd).trim()
            if (line.isNotEmpty()) return cleanHuiSubtitle(line)
            end = nextEnd
        }
        return null
    }

    private fun cleanHuiSubtitle(line: String): String? {
        val cleaned = line
            .replace(Regex("[①-⑳]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (isHuiSubtitle(cleaned)) cleaned else null
    }

    private fun isHuiSubtitle(text: String): Boolean {
        val checked = text.trim()
        if (checked.length !in 6..40) return false
        if (checked.last() in "。！？；，：…!?;:,") return false
        if (NUMBERED.containsMatchIn(checked) || isNonHeading(checked)) return false
        return true
    }

    /** 真实标题转目录：同级扁平，多级时最高一级当卷、其余当章。 */
    private fun structuredChapters(text: String, layout: DocumentLayout?): List<Chapter> {
        val headings = layout?.headings.orEmpty()
        if (headings.size < 2) return emptyList()
        val valid = headings.filter { heading ->
            val title = heading.text.trim()
            title.isNotEmpty() && title.length <= MAX_TITLE_CHARS &&
                heading.startChar >= 0 && heading.startChar < text.length &&
                !isNonHeading(title)
        }.sortedBy { it.startChar }
        if (valid.size < 2) return emptyList()
        val levels = valid.map { it.level }.distinct().sorted()
        val topLevel = levels.first()
        val hasHierarchy = levels.size >= 2
        val out = ArrayList<Chapter>()
        for (heading in valid) {
            val title = normalizeTitle(heading.text.trim())
            if (title.isEmpty()) continue
            if (out.isNotEmpty() && out.last().title == title) continue
            if (out.isNotEmpty() && out.last().startChar == heading.startChar) continue
            val chapterLevel = if (hasHierarchy && heading.level == topLevel) {
                LEVEL_VOLUME
            } else {
                LEVEL_CHAPTER
            }
            out += Chapter(title, heading.startChar, chapterLevel)
            if (out.size >= MAX_ENTRIES) break
        }
        return out
    }

    private fun normalizeTitle(raw: String): String =
        tocHeadingTitle(raw.replace(Regex("\\s+"), " ").trim())

    /**
     * 题号目录：只给「题目文档 / 试卷」这种一份题单用（`1.`、`2．`、`一、`）。
     *
     * 与正文章节目录分开：正文里的 `1.` 多半是步骤或图注，认成章节就成了假目录。
     * 这里要求题号大体连号递增，达不到条数就返回空，让调用方回落到章节目录。
     */
    private fun itemChapters(lines: Sequence<String>): List<Chapter> {
        val out = ArrayList<Chapter>()
        var offset = 0
        var lastNumber = 0
        var ascending = 0
        for (line in lines) {
            val start = offset
            offset += line.length + 1
            val raw = line.trim().trim('\r')
            val chapter = itemChapterAt(raw, start, lastNumber) ?: continue
            if (chapter.level == LEVEL_VOLUME) {
                lastNumber = 0
            } else {
                val number = ITEM_NUMBER.find(raw)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                if (number == lastNumber + 1) ascending++
                lastNumber = number
            }
            out.add(chapter)
            if (out.size >= MAX_ENTRIES) break
        }
        return if (ascending >= MIN_ITEM_ASCENDING) out else emptyList()
    }

    /**
     * 一行能否成为题号条目：先试大题（`一、`），再试题号（`1.`）。
     *
     * 题号必须比上一题大（[lastNumber]）——试卷里 `1) 2)` 这种选项编号会回头，不算。
     */
    private fun itemChapterAt(raw: String, start: Int, lastNumber: Int): Chapter? {
        if (raw.isEmpty() || raw.length > MAX_TITLE_CHARS) return null
        if (ITEM_SECTION.containsMatchIn(raw)) return Chapter(raw, start, LEVEL_VOLUME)
        val match = ITEM_NUMBER.find(raw) ?: return null
        val number = match.groupValues[1].toIntOrNull() ?: return null
        if (number <= lastNumber) return null
        return Chapter(raw, start, LEVEL_CHAPTER)
    }

    /** 逐行扫描，挑出可能是标题的行；最多收 [MAX_RAW_CANDIDATES] 条。 */
    private fun collectCandidates(lines: Sequence<String>): List<Candidate> {
        val candidates = ArrayList<Candidate>()
        var offset = 0
        var lineIndex = 0
        // 上一条候选之后的间隙是否还干净（空行 / 页码行）；一旦出现正文行就记脏，
        // 后续间隙行不必再留，避免把整本书的非候选行都攒进内存。
        var gapDirty = false
        for (line in lines) {
            val start = offset
            offset += line.length + 1
            val currentLine = lineIndex++
            val heading = candidateAt(line, start, currentLine)
            if (heading == null) {
                if (!gapDirty) {
                    val raw = line.trim().trim('\r')
                    if (raw.isNotEmpty() && !PAGE_NUMBER_LINE.matches(raw)) gapDirty = true
                }
                continue
            }
            candidates.add(heading.copy(gapClean = !gapDirty))
            if (candidates.size >= MAX_RAW_CANDIDATES) break
            gapDirty = false
        }
        return candidates
    }

    /** 解析一行；不是标题返回 null。 */
    private fun candidateAt(line: String, start: Int, lineIndex: Int): Candidate? {
        val rawTitle = line.trim().trim('\r')
        if (rawTitle.isEmpty()) return null
        val markdownHashes = MARKDOWN_HEADING.find(rawTitle)?.groupValues?.get(1)?.length
        val title = tocHeadingTitle(if (markdownHashes != null) {
            MARKDOWN_HEADING.find(rawTitle)?.groupValues?.get(2)?.trim().orEmpty()
        } else {
            rawTitle
        })
        if (title.isEmpty() || title.length > MAX_TITLE_CHARS) return null
        if (NUMBERED_ANYWHERE.findAll(title).count() > 1) return null
        val level = headingLevel(title) ?: markdownLevel(title, markdownHashes) ?: return null
        return Candidate(title, normalizeForCompare(title), start, level, lineIndex)
    }

    /** Markdown 的 # 当卷、## 及更深当章；例如 `# 书名`、`## 初遇`。 */
    private fun markdownLevel(title: String, markdownHashes: Int?): Int? {
        if (markdownHashes == null || looksLikeNumbered(title) || isNonHeading(title)) return null
        return if (markdownHashes == 1) LEVEL_VOLUME else LEVEL_CHAPTER
    }

    /** 去重成最终章节：相邻同名只留第一条，起点相同也只留一条。 */
    private fun buildChapters(candidates: List<Candidate>): List<Chapter> {
        val out = ArrayList<Chapter>()
        candidates.forEach { c ->
            // 同一标题连着出现（正文里重复印标题）只留第一条。
            if (out.isNotEmpty() && out.last().title == c.title) return@forEach
            if (out.isNotEmpty() && out.last().startChar == c.startChar) return@forEach
            out.add(Chapter(c.title, c.startChar, c.level))
        }
        return out
    }

    /**
     * 把章节按固定大小切成大目录块，供几千章网文使用。
     * 标题优先用首尾章号（第1-200章）；章号取不到时用全书序号。
     */
    fun blocks(
        chapters: List<Chapter>,
        startIndex: Int = 0,
        endIndex: Int = chapters.size,
        blockSize: Int = DEFAULT_BLOCK_SIZE,
    ): List<TocGroup> {
        if (blockSize <= 0) return emptyList()
        val start = startIndex.coerceIn(0, chapters.size)
        val end = endIndex.coerceIn(start, chapters.size)
        if (start >= end) return emptyList()
        val out = ArrayList<TocGroup>()
        var i = start
        while (i < end) {
            val last = minOf(i + blockSize, end) - 1
            val firstNumber = ReaderChapterNumbers.parseChapterNumber(chapters[i].title)
            val lastNumber = ReaderChapterNumbers.parseChapterNumber(chapters[last].title)
            val title = if (firstNumber != null && lastNumber != null &&
                lastNumber >= firstNumber
            ) {
                "第${firstNumber}-${lastNumber}章"
            } else {
                "第${i + 1}-${last + 1}章"
            }
            out.add(TocGroup(title, i, last - i + 1))
            i = last + 1
        }
        return out
    }

    /**
     * 去掉「目录页」里那些在正文中又出现一次的标题。
     *
     * 电子书导出常见结构是：目录页先把所有章节列一遍，随后正文又从第一章开始。
     * 旧逻辑只去掉相邻重复，目录页里的第一章和正文第一章隔了很多行，就会在
     * 目录里出现两套章节。这里把「连续多条、间距很小」的标题识别成目录页：
     * - 同一标题在目录页之后还出现：目录页里的那条全部丢掉，只留正文那条；
     * - 同一标题在目录页里自己重复：只留目录页里最后一条（通常已经接到正文）。
     *
     * 只在「目录页」内做这个判断，不碰散落在正文里的同名章节，所以多卷书里
     * 每一卷都有自己的「第一章」不会被误删。
     */
    private fun dropTocPageEntries(
        candidates: List<Candidate>,
    ): List<Candidate> {
        if (candidates.size < TOC_RUN_MIN) return candidates
        val lastByTitle = HashMap<String, Int>()
        candidates.forEachIndexed { index, c -> lastByTitle[c.key] = index }
        val drop = HashSet<Int>()
        var i = 0
        while (i < candidates.size) {
            var j = i
            while (j + 1 < candidates.size &&
                candidates[j + 1].lineIndex - candidates[j].lineIndex <= TOC_RUN_GAP &&
                candidates[j + 1].gapClean
            ) {
                j++
            }
            if (j - i + 1 >= TOC_RUN_MIN) {
                // OCR 目录页常只留下「第十四回」「第十五回」这种光秃秃的回数、每行一条；
                // 正文没识别到对应章节时不能拿它们充数（点了只会跳回目录页本身）。
                if ((i..j).all { isBareNumberedHeading(candidates[it].title) }) {
                    for (k in i..j) drop.add(k)
                } else {
                    val lastInside = HashMap<String, Int>()
                    for (k in i..j) lastInside[candidates[k].key] = k
                    for (k in i..j) {
                        val key = candidates[k].key
                        val last = lastByTitle[key] ?: k
                        if (last > j) {
                            // 正文里还有同一条：目录页这条不要。
                            drop.add(k)
                        } else if ((lastInside[key] ?: k) > k) {
                            // 目录页内部重复：只留最后一条。
                            drop.add(k)
                        }
                    }
                }
            }
            i = j + 1
        }
        return candidates.filterIndexed { index, _ -> index !in drop }
    }

    /**
     * 标题判定兼定层级：不是标题返回 null。
     *
     * 「第一卷」和「第一章」命中同一条编号正则，层级要靠最后那个单位字来分——
     * 所以取 [Regex.find] 命中的那一段（正则只吃到单位字为止），用它的末字判。
     */
    private fun headingLevel(title: String): Int? =
        when {
            isNonHeading(title) -> null
            NUMBERED.containsMatchIn(title) -> numberedLevel(title)
            VOLUME_PREFIX.containsMatchIn(title) -> LEVEL_VOLUME
            ENGLISH_NUMBERED.containsMatchIn(title) -> englishLevel(title)
            matchesAnyName(title, VOLUME_NAMED, '：') -> LEVEL_VOLUME
            matchesAnyName(title, NAMED, '：') -> LEVEL_CHAPTER
            matchesAnyName(title.lowercase(), ENGLISH_NAMED, ':') -> LEVEL_CHAPTER
            else -> null
        }

    /** 「第三章」「第二卷」这类中文编号；被判定为正文时返回 null。 */
    private fun numberedLevel(title: String): Int? {
        val m = NUMBERED.find(title) ?: return null
        // 「第三章的内容如下」这种正文也会命中编号正则：标题一般不以句号结尾，
        // 编号后直接跟「的 / 是 / 在 …」也按正文处理。
        if (title.endsWith("。") || title.endsWith("，")) return null
        val next = title.getOrNull(m.range.last + 1)
        if (next != null && next in BODY_AFTER_UNIT) return null
        val unit = m.groupValues.getOrNull(1).orEmpty()
        return if (unit in VOLUME_UNITS) LEVEL_VOLUME else LEVEL_CHAPTER
    }

    /** "Chapter 3" / "Part II" 这类英文编号；unit 是 part/book 时按卷。 */
    private fun englishLevel(title: String): Int? {
        val english = ENGLISH_NUMBERED.find(title) ?: return null
        if (title.endsWith(".") || title.endsWith(",")) return null
        val unit = english.groupValues[1].lowercase()
        if (ReaderChapterNumbers.parseInput(english.groupValues[2]) == null) return null
        return if (unit == "part" || unit == "book") LEVEL_VOLUME else LEVEL_CHAPTER
    }

    /** 命名标题：「序言」「尾声」、`序言`后带空格或冒号的都算。 */
    private fun matchesAnyName(title: String, names: Collection<String>, colon: Char): Boolean =
        names.any { title == it || title.startsWith("$it ") || title.startsWith("$it$colon") }

    private fun looksLikeNumbered(title: String): Boolean =
        NUMBERED.containsMatchIn(title) || VOLUME_PREFIX.containsMatchIn(title) ||
            ENGLISH_NUMBERED.containsMatchIn(title)

    private fun isAppendixTitle(title: String): Boolean = APPENDIX_TITLE.containsMatchIn(title)

    private fun isNonHeading(title: String): Boolean {
        val lower = title.lowercase()
        val key = normalizeForCompare(title)
        return NON_HEADING.any {
            lower == it || key == normalizeForCompare(it)
        }
    }

    /** 光秃秃的「第十四回」这类标题（只有回数，没有回目）。 */
    private fun isBareNumberedHeading(title: String): Boolean =
        BARE_NUMBERED.matches(title.replace(Regex("\\s+"), ""))

    /** Markdown / 目录页去重用：去掉空白、标点和大小写差异。 */
    private fun normalizeForCompare(title: String): String =
        title.lowercase().replace(TITLE_NOISE, "")

    /**
     * 卷名够不够叫附录：附一、附二、附录、附记这类。附录排在最后一卷之后出现时，
     * 要单独成组，不能继续算进最后一卷的标题数里。
     */
    private val APPENDIX_TITLE = Regex(
        "^\\s*附(?:录|记|篇)?(?:[一二三四五六七八九十0-9]+)?(?:[：:、.．\\s]|$)",
    )

    /** 附录组的固定名；只有各卷本身没叫附录、且附录接在章后面时才用它。 */
    private const val APPENDIX_GROUP_TITLE = "附录"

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
            if (count > 0) {
                val appendixAt = (start until j).firstOrNull { isAppendixTitle(chapters[it].title) }
                if (appendixAt != null && appendixAt > start) {
                    out.add(TocGroup(chapters[i].title, start, appendixAt - start))
                    out.add(TocGroup(APPENDIX_GROUP_TITLE, appendixAt, j - appendixAt))
                } else {
                    out.add(TocGroup(chapters[i].title, start, count))
                }
            }
            i = j
        }
        return if (out.size > 1) out else emptyList()
    }
}
