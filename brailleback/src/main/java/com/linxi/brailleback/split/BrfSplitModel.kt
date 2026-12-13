/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * BRF 拆分：把一个几 MB 的整本 BRF 切成几卷，逐字节拷贝、**不重排版**。
 *
 * 为什么按字节切：BRF 的「页」就是换页符 0x0C 划出来的一段，行就是 LF。
 * 只要切点落在换页符/换行之后，每一卷自己就是合法的 BRF，阅读器里的分页、
 * 缩进、页眉全都和原件一致；一旦解码成字符串再重新排版，用户的版面就被改了，
 * 而且原文件里那些「排版者故意留的空行」会被折叠掉，等于悄悄改写正文。
 *
 * 书签跟卷的问题：书签存的是**阅读流字符下标**（见 ReaderBookmarks），
 * 阅读流是原文按「空行折叠」重排出来的，字符下标 ≠ 字节下标。所以这里给了
 * [readingMap]，把阅读流下标换算回字节下标，再把字节下标换算成某卷里的
 * 新下标。只有整份文件都是单字节字符（纯 ASCII 的 BRF）时这换算才成立，
 * 调用方要先判 [isPlainAscii]。
 */

package com.linxi.brailleback.split

internal enum class BrfSplitUnit { PAGE, LINE }

/** 一卷在原件里的字节区间 [start, end)，以及它含多少页、多少行。 */
internal data class BrfVolume(
    val start: Int,
    val end: Int,
    val pages: Int,
    val lines: Int,
)

internal data class BrfSplitPlan(
    val volumes: List<BrfVolume>,
    val unit: BrfSplitUnit,
    val totalPages: Int,
    val totalLines: Int,
    val perVolume: Int,
) {
    /** 只有一卷就没什么可拆的：写出去只是一堆只剩一本的文件，纯添乱。 */
    val worthSplitting: Boolean get() = volumes.size > 1
}

internal object BrfSplit {

    /** 换页符：BRF 用它分页。 */
    const val FORM_FEED = 0x0C

    /** 换行：没有换页符时按它数行。 */
    const val LINE_FEED = 0x0A

    const val DEFAULT_PAGES_PER_VOLUME = 500
    const val MIN_PAGES_PER_VOLUME = 100
    const val MAX_PAGES_PER_VOLUME = 2000
    const val PAGE_STEP = 100

    const val DEFAULT_LINES_PER_VOLUME = 12_500
    const val MIN_LINES_PER_VOLUME = 2_500
    const val MAX_LINES_PER_VOLUME = 50_000
    const val LINE_STEP = 2_500

    /** 阅读流里由「块与块之间的换行」造出来的字符：它不对应原文任何字节。 */
    const val NO_SOURCE = -1

    /**
     * 阅读流里连续空行最多保留几行。必须与 `BrailleFileDecoder.collapseBlocks`
     * 的 [MAX_BLANK_ROWS] 同值，否则 [readingMap] 与阅读流对不上，书签会漂。
     */
    const val MAX_BLANK_ROWS = 2

    /** 原件里有没有换页符。有就按页拆，没有只能按行拆。 */
    fun unitOf(bytes: ByteArray): BrfSplitUnit =
        if (bytes.any { (it.toInt() and 0xFF) == FORM_FEED }) BrfSplitUnit.PAGE else BrfSplitUnit.LINE

    fun defaultPerVolume(unit: BrfSplitUnit): Int = when (unit) {
        BrfSplitUnit.PAGE -> DEFAULT_PAGES_PER_VOLUME
        BrfSplitUnit.LINE -> DEFAULT_LINES_PER_VOLUME
    }

    fun stepOf(unit: BrfSplitUnit): Int = when (unit) {
        BrfSplitUnit.PAGE -> PAGE_STEP
        BrfSplitUnit.LINE -> LINE_STEP
    }

    fun clampPerVolume(unit: BrfSplitUnit, value: Int): Int = when (unit) {
        BrfSplitUnit.PAGE ->
            value.coerceIn(MIN_PAGES_PER_VOLUME, MAX_PAGES_PER_VOLUME)
        BrfSplitUnit.LINE ->
            value.coerceIn(MIN_LINES_PER_VOLUME, MAX_LINES_PER_VOLUME)
    }

    /**
     * 排一遍拆法。
     *
     * 切点一律落在分隔符**之后**（`i + 1`）：换页符本身留在上一卷末尾，
     * 上一卷因此自带完整的最后一页；下一卷从新的页首开始。
     */
    fun plan(bytes: ByteArray, perVolume: Int): BrfSplitPlan {
        var formFeeds = 0
        var lineFeeds = 0
        var lastFormFeed = -1
        var lastLineFeed = -1
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            if (v == FORM_FEED) {
                formFeeds++
                lastFormFeed = i
            } else if (v == LINE_FEED) {
                lineFeeds++
                lastLineFeed = i
            }
        }
        val unit = if (formFeeds > 0) BrfSplitUnit.PAGE else BrfSplitUnit.LINE
        val target = clampPerVolume(unit, perVolume)
        // 最后一个分隔符后面还有内容时，那是没被分隔符收尾的一页/一行；
        // 不补这一下，一本 1200 页的书会念成「1199 页」。
        val tailPages = if (lastFormFeed < bytes.lastIndex) 1 else 0
        val tailLines = if (lastLineFeed < bytes.lastIndex) 1 else 0
        val totalPages = if (unit == BrfSplitUnit.PAGE) formFeeds + tailPages else 0
        val totalLines = if (unit == BrfSplitUnit.LINE) lineFeeds + tailLines else 0
        val volumes = ArrayList<BrfVolume>()
        var start = 0
        var seen = 0
        var pages = 0
        var lines = 0
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            val isBreak = (unit == BrfSplitUnit.PAGE && v == FORM_FEED) ||
                (unit == BrfSplitUnit.LINE && v == LINE_FEED)
            if (isBreak) {
                if (unit == BrfSplitUnit.PAGE) pages++ else lines++
                seen++
                if (seen >= target) {
                    volumes.add(BrfVolume(start, i + 1, pages, lines))
                    start = i + 1
                    seen = 0
                    pages = 0
                    lines = 0
                }
            }
        }
        if (start < bytes.size) {
            // 收尾那一卷只可能多出「没被分隔符收尾」的那一页/一行。
            volumes.add(BrfVolume(start, bytes.size, pages + tailPages, lines + tailLines))
        }
        return BrfSplitPlan(volumes, unit, totalPages, totalLines, target)
    }

    /** 文件名去掉后缀：`book.brf` → (`book`, `brf`)；没有后缀时 ext 为空。 */
    fun splitName(displayName: String): Pair<String, String> {
        val dot = displayName.lastIndexOf('.')
        val hasExt = dot > 0 && dot < displayName.length - 1
        val stem = if (hasExt) displayName.substring(0, dot) else displayName
        val ext = if (hasExt) displayName.substring(dot + 1) else ""
        return stem.ifEmpty { "book" } to ext
    }

    /** 卷名：`书名-卷03.brf`。后缀由调用方按语言取（中文「卷」/ 英文「Part」）。 */
    fun volumeName(stem: String, ext: String, suffix: String): String =
        if (ext.isEmpty()) "$stem-$suffix" else "$stem-$suffix.$ext"

    /** 整份文件是不是都可以单字节看待：书签换算只在这种文件上成立。 */
    fun isPlainAscii(bytes: ByteArray): Boolean = bytes.all { (it.toInt() and 0xFF) < 0x80 }

    /**
     * 阅读流每个字符 → 原文下标；[NO_SOURCE] 表示这个字符是块间换行。
     *
     * 口径必须和 `BrailleFileDecoder.toReadingStream` 一致：**每一行**是一个块，
     * 块与块之间各插一个换行；连续空行最多保留**两行**空块（原书用空行做段落间隔
     * 与页面填充，全折成 1 行会把竖式、图形的纵向位置抹平），每多一个空块就多一个
     * 换行（空块自己也占一次连接）。开头空行丢掉、结尾空块与结尾换行去掉。
     * 只有口径一致，书签下标才换算得回去（见 BrfSplitModelTest）。
     */
    fun readingMap(text: String): IntArray {
        val out = ArrayList<Int>(text.length)
        var pendingBlanks = 0
        var inLine = false
        for (i in text.indices) {
            val c = text[i]
            // CRLF 只算一个换行：\r 后面跟着 \n 时让 \n 去收尾，别数两次
            if (c == '\r' && i + 1 < text.length && text[i + 1] == '\n') continue
            val isBreak = c == '\n' || c == '\r' || c.code == FORM_FEED
            if (isBreak) {
                if (inLine) {
                    // 行末：这一行与下一块之间有一个换行
                    out.add(NO_SOURCE)
                    inLine = false
                } else if (pendingBlanks < MAX_BLANK_ROWS) {
                    pendingBlanks++
                }
            } else {
                if (!inLine) {
                    // 空行折出来的空块：每个都占一个换行，最多 [MAX_BLANK_ROWS] 个
                    if (out.isNotEmpty()) {
                        repeat(pendingBlanks) { out.add(NO_SOURCE) }
                    }
                    pendingBlanks = 0
                    inLine = true
                }
                out.add(i)
            }
        }
        // 文末换行后面没有下一块，那个分隔符不落地
        var size = out.size
        while (size > 0 && out[size - 1] == NO_SOURCE) size--
        return out.subList(0, size).toIntArray()
    }

    /** 阅读流下标 → 原文下标；落在块间换行上时取它前面最近的真实字符。 */
    fun rawOfReading(map: IntArray, readingIndex: Int): Int {
        if (map.isEmpty()) return -1
        var i = readingIndex.coerceIn(0, map.lastIndex)
        while (i >= 0 && map[i] == NO_SOURCE) i--
        return if (i < 0) -1 else map[i]
    }

    /**
     * 某一卷里的新阅读流下标：取这条原文下标在卷内阅读流里的落点。
     *
     * 找不到更靠后的落点（原文下标落在卷尾空白里）就退回最后一个真实字符，
     * 而不是随便给 0——书签跑到卷首比落错几格更让人迷惑。
     */
    fun readingOfRaw(sliceText: String, rawInSlice: Int): Int {
        val map = readingMap(sliceText)
        if (map.isEmpty()) return 0
        for (i in map.indices) {
            if (map[i] >= rawInSlice) return i
        }
        var i = map.lastIndex
        while (i > 0 && map[i] == NO_SOURCE) i--
        return i
    }
}
