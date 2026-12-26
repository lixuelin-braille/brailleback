/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * PDF 段落重建：PDF 抽出来的每一行都是**版面硬换行**，一句中文常常被切成
 * 三五行。翻译链路按 `\n` 分段，直接喂进去就会得到「一句一段、段段之间一片空方」
 * 的碎排版。这里按版面把硬换行拼回段落：一段一行，段间留一个空行。
 *
 * 纯 Kotlin，无 Android 依赖，可在 JVM 单测里跑（pdfbox 只在抽取那层用）。
 */

package com.linxi.brailleback

object PdfParagraphs {

    /** 行宽不到版心的这个比例 = 「短行」：版面上一段的最后一行，或标题。 */
    private const val SHORT_LINE_RATIO = 0.80

    /** 行宽达到版心的这个比例 = 「排满了」：这一行后面一定还接着内容。 */
    private const val FULL_LINE_RATIO = 0.95

    /** 句末标点。冒号、分号也算：PDF 里它们多半是「下面是清单」的引子。 */
    private const val SENTENCE_END = "。！？；：…!?;:"

    /** 句末标点后面的右引号、右括号：判断收尾时先跳过，再看前面的标点。 */
    private const val CLOSING_MARKS = "”’」』》〉）】)]}"

    /** 列表/条目开头：这类行必须自己起一段。 */
    private val LIST_PREFIXES = listOf(
        "·", "•", "●", "○", "■", "⚫", "-", "—", "*", "①", "②", "③", "④", "⑤"
    )

    /**
     * 按版面把硬换行拼回段落。
     *
     * @return 一段一行、段间一个空行；连续空行压成一个，首尾空白去掉。
     */
    fun rebuild(text: String): String {
        if (text.isBlank()) return ""
        val raw = text.split('\n')
        val lines = raw.map { it.trim() }
        val body = bodyWidth(lines)
        val out = StringBuilder()
        val current = StringBuilder()
        var previous = ""

        fun flush() {
            if (current.isNotEmpty()) {
                out.append(current).append('\n')
                current.clear()
            }
        }

        for (index in lines.indices) {
            val line = lines[index]
            if (line.isEmpty()) {
                flush()
                out.append('\n')
                previous = ""
                continue
            }
            if (current.isEmpty()) {
                current.append(line)
                previous = line
                continue
            }
            if (cutsBefore(raw[index], line, previous, body)) {
                flush()
                current.append(line)
            } else {
                join(current, previous, line)
            }
            previous = line
        }
        flush()
        return out.toString().trim().replace(Regex("\n{3,}"), "\n\n")
    }

    /**
     * 这一段是不是到此为止。
     *
     * 判断次序按信号强弱：空行（在外面处理）> 上一行没排满 > 条目符号 > 句号收口。
     * 特别注意「排满的一行以句号结尾」不算段落结束——中文一句正好切在版心边上很常见，
     * 后面还跟着同一段的下一句。
     */
    private fun cutsBefore(rawNext: String, next: String, previous: String, body: Int): Boolean {
        if (LIST_PREFIXES.any { next.startsWith(it) }) return true

        val previousWidth = visualWidth(previous)
        if (body > 0 && previousWidth < body * SHORT_LINE_RATIO) return true

        val previousEnd = previous.last()
        if (endsSentence(previous)) {
            val full = body > 0 && previousWidth >= body * FULL_LINE_RATIO
            // 排满就不收口，除非下一行明显缩进（段首缩进）——那确实是另起一段。
            if (!full) return true
            return rawNext.length > next.length && rawNext.startsWith("  ")
        }

        if (previousEnd.isDigit()) {
            // 数字收尾不无条件断段：上下两行都排满、下行没有明显变短，视为段内
            // 数字换行继续拼接；下行明显变短（页码 / 标题 / 缩进新段）才断段。
            val previousFull = body > 0 && previousWidth >= body * FULL_LINE_RATIO
            val nextMuchShorter = visualWidth(next) < previousWidth * SHORT_LINE_RATIO
            return nextMuchShorter || !previousFull
        }
        // 短得像个标题、又不以标点收尾：自己成段。
        return body > 0 && visualWidth(next) < body * 0.5 && !endsSentence(next)
    }

    /** 判断一行是不是已经说完一句；结尾的右引号、右括号不挡住前面的句末标点。 */
    private fun endsSentence(line: String): Boolean {
        var index = line.lastIndex
        while (index >= 0 && line[index] in CLOSING_MARKS) index--
        return index >= 0 && line[index] in SENTENCE_END
    }

    /**
     * 把 [next] 接在 [current] 后面。
     *
     * - 中文直接拼，不加空格（PDF 断行处本来就没有空格）。
     * - 英文行尾是连字符且下一行小写字母开头：去掉连字符直接拼（断词还原）。
     * - 两侧都是半角字母数字：补一个空格，否则两个词会粘在一起。
     */
    private fun join(current: StringBuilder, previous: String, next: String) {
        val prevLast = previous.lastOrNull()
        val nextFirst = next.firstOrNull()
        if (prevLast == '-' && nextFirst != null && nextFirst.isLowerCase() && nextFirst.code < 128) {
            current.setLength(current.length - 1)
            current.append(next)
            return
        }
        if (prevLast != null && nextFirst != null &&
            prevLast.code < 128 && nextFirst.code < 128 &&
            !prevLast.isWhitespace() && !nextFirst.isWhitespace()
        ) {
            current.append(' ')
        }
        current.append(next)
    }

    /** 版心宽度按这个分位数估：中位数会被大量短行（标题、条目）拉低，估小了就乱合并。 */
    private const val BODY_WIDTH_QUANTILE = 0.85

    /** 版心宽度：非空行宽度的 85% 分位数（全角按 2 格、半角按 1 格）。 */
    private fun bodyWidth(lines: List<String>): Int {
        val widths = lines.filter { it.isNotEmpty() }.map { visualWidth(it) }.sorted()
        if (widths.isEmpty()) return 0
        return widths[((widths.size - 1) * BODY_WIDTH_QUANTILE).toInt()]
    }

    /** 视觉宽度：全角/宽字符按两格算，行宽才能和版面列数对上。 */
    internal fun visualWidth(line: String): Int {
        var width = 0
        for (ch in line) width += if (ch.code > 0x2E7F || ch.code in 0xFF00..0xFFEF) 2 else 1
        return width
    }
}

