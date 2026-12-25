/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 普通文档「正文首行当标题」的判定规则：纯字符串，纯 JVM 可测。
 *
 * 为什么保守：文件名常是「01.docx」「扫描件」这类不可读的名字，正文首行往往就是
 * 真正的标题；但首行也可能是一行简谱、一道公式、一个「第一章」的大标题，或者干脆
 * 只有半个字。宁可退回去念文件名，也不能把「1 2 3 4 5」念成书名。
 *
 * 规则（任一不满足就跳过这一行，继续看下一行）：
 * 1. 只在前 [MAX_CANDIDATES] 个非空行里找，找到第一个合格的就用；
 * 2. 长度 2..40 字（去掉首尾空白、折叠内部空白之后再算）；
 * 3. 不是简谱行：整行只有 1-7、空格、小节线、休止点一类别谱字符；
 * 4. 不像公式：不含 = + ^ / √ × ÷ ≤ ≥ % 等运算与根号符号（含全角）；
 * 5. 不像章节序号：不匹配「第一章」「第 1 节」「Chapter 3」这类；
 * 6. 不是纯数字（页码）、不是纯符号行。
 */

package com.linxi.brailleback.bookshelf

internal object DocTitles {

    /** 只看前 5 个非空行：再往后就是正文了，标题不会藏在第七行。 */
    const val MAX_CANDIDATES = 5

    /** 标题最短 2 字：「序」这种单字当书名没有信息量。 */
    const val MIN_LEN = 2

    /** 标题最长 40 字：再长就不是标题，是一整句话或一段正文。 */
    const val MAX_LEN = 40

    /** 简谱行：只由音符数字 1-7、空格、小节线、点什么号、括号与分隔符组成。 */
    private val JIANPU = Regex("^[\\s1-7|.\\-()\\[\\]:,#\\uFF1A\\u3001\\u3002]{3,}$")

    /** 公式符号：命中任意一个就判成公式，不当标题（含全角写法）。 */
    private val FORMULA = Regex("[=+^/×÷≤≥√∑∫%±°²³⁴＝＋＾／＜＞]")

    /** 中文/日文式章节号：第一章、第 1 节、第3讲、第 12 回。 */
    private val CHAPTER_CN = Regex("^第\\s*[0-9０-９一二三四五六七八九十百零〇]+\\s*[章节講讲课部篇卷回]")

    /** 版权页/编目行：这些不是书名，遇到就跳过。 */
    private val COPYRIGHT_PAGE = Regex(
        "^(图书在版编目|CIP\\s*数据|版权页|版权所有|ISBN\\b)",
        RegexOption.IGNORE_CASE,
    )

    /** 英文式章节号：Chapter 3、Section 2.1、Unit 1、Lesson 5。 */
    private val CHAPTER_EN = Regex(
        "^(chapter|section|part|unit|lesson|book)\\s*[0-9]+",
        RegexOption.IGNORE_CASE,
    )

    /**
     * 取正文第一行像标题的文字；没有合格行返回 null（调用方保持原书名）。
     */
    fun firstLineTitle(text: String): String? {
        var candidates = 0
        for (raw in text.lineSequence()) {
            val line = fold(raw)
            if (line.isEmpty()) continue
            candidates++
            if (qualifies(line)) return line
            if (candidates >= MAX_CANDIDATES) return null
        }
        return null
    }

    private fun qualifies(line: String): Boolean =
        line.length in MIN_LEN..MAX_LEN &&
            // 纯数字是页码，不当书名。
            !line.all { it.isDigit() } &&
            !JIANPU.matches(line) &&
            !FORMULA.containsMatchIn(line) &&
            !CHAPTER_CN.containsMatchIn(line) &&
            !CHAPTER_EN.containsMatchIn(line) &&
            !COPYRIGHT_PAGE.containsMatchIn(line) &&
            // 纯符号行（既没有字也没有数字）：分隔线一类，跳过。
            line.any { it.isLetter() || it.isDigit() }

    /** 去首尾空白、把内部连续空白折叠成一个空格：与 BookNames 的归一同一套。 */
    private fun fold(text: String): String =
        text.trim().split(Regex("\\s+")).joinToString(" ")
}
