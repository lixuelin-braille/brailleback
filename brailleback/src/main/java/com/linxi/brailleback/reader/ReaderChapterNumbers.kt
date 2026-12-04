/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 章节号解析：从「第1234章」「第十二回」「Chapter Twenty-One」里取出章号，
 * 也负责把用户在“跳到第几章”里输入的阿拉伯数字 / 中文数字 / 罗马数字转成整数。
 * 纯 JVM，不依赖 Android，方便单测。
 */

package com.linxi.brailleback.reader

object ReaderChapterNumbers {
    private const val CN_NUMBER_CHARS = "零〇一二三四五六七八九十百千万两"

    private val CN_DIGITS = mapOf(
        '零' to 0, '〇' to 0,
        '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4,
        '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9,
    )

    private val CN_UNITS = mapOf('十' to 10, '百' to 100, '千' to 1000)

    /** 只认“章/节/回/话/幕/场/课/讲”；“卷/部/篇/集/编/辑/册/单元”属于卷，不参与章号跳转。 */
    private val CN_CHAPTER = Regex(
        "第\\s*([0-9]+|[$CN_NUMBER_CHARS]+)\\s*(?:章|节|回|话|幕|场|课|讲)")

    /** 英文章号：Chapter 1 / Chapter IV / Chapter Twenty-One。 */
    private val EN_CHAPTER = Regex(
        "^\\s*(?:chapter|section|lesson|lecture|unit)\\s+" +
            "([0-9]+|[ivxlcdm]+|[a-z]+(?:[\\s-][a-z]+)?)\\b",
        RegexOption.IGNORE_CASE,
    )

    private val ROMAN = Regex("^[IVXLCDMivxlcdm]+$")

    private val EN_ONES = mapOf(
        "zero" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4,
        "five" to 5, "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9,
    )
    private val EN_TEENS = mapOf(
        "ten" to 10, "eleven" to 11, "twelve" to 12, "thirteen" to 13,
        "fourteen" to 14, "fifteen" to 15, "sixteen" to 16,
        "seventeen" to 17, "eighteen" to 18, "nineteen" to 19,
    )
    private val EN_TENS = mapOf(
        "twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50,
        "sixty" to 60, "seventy" to 70, "eighty" to 80, "ninety" to 90,
    )

    /**
     * 从章节标题里取章号；不是“章/节/回…”或没有编号时返回 null。
     * 这个函数不认“第X卷”，避免把卷号当成章号。
     */
    fun parseChapterNumber(title: String): Int? {
        val cn = CN_CHAPTER.find(title)
        if (cn != null) return parseToken(cn.groupValues[1])
        val en = EN_CHAPTER.find(title) ?: return null
        return parseToken(en.groupValues[1])
    }

    /** 用户输入：支持阿拉伯数字、中文数字、罗马数字。 */
    fun parseInput(raw: String): Int? {
        val s = raw.trim().replace(" ", "")
        if (s.isEmpty()) return null
        return parseToken(s)
    }

    private fun parseToken(token: String): Int? {
        token.toIntOrNull()?.let { return it }
        chineseToInt(token)?.let { return it }
        if (ROMAN.matches(token)) return romanToInt(token)
        return englishWordsToInt(token)
    }

    /**
     * 中文数字转整数，支持到“千万”级别：
     * 十二、二十、一百零二、一千二百三十四、一万零一、十万、一百万。
     * 连续数字写法（二〇二四）按十进制逐位拼接。
     */
    fun chineseToInt(raw: String): Int? {
        val s = raw.trim()
        if (s.isEmpty()) return null

        if (s.all { CN_DIGITS.containsKey(it) }) {
            val digits = s.mapNotNull { CN_DIGITS[it] }.joinToString("")
            return digits.toIntOrNull()
        }

        var total = 0
        var section = 0
        var number = 0
        var sawNumber = false

        for (c in s) {
            val digit = CN_DIGITS[c]
            if (digit != null) {
                number = digit
                sawNumber = true
                continue
            }
            when (c) {
                '十', '百', '千' -> {
                    val unit = CN_UNITS.getValue(c)
                    if (number == 0) number = 1
                    section += number * unit
                    number = 0
                    sawNumber = true
                }
                '万' -> {
                    section += number
                    total += (if (section == 0) 1 else section) * 10000
                    section = 0
                    number = 0
                    sawNumber = true
                }
                else -> return null
            }
        }
        if (!sawNumber) return null
        return total + section + number
    }

    private fun romanToInt(raw: String): Int? {
        val values = mapOf(
            'I' to 1, 'V' to 5, 'X' to 10, 'L' to 50,
            'C' to 100, 'D' to 500, 'M' to 1000,
        )
        val s = raw.uppercase()
        var total = 0
        var previous = 0
        for (c in s.reversed()) {
            val value = values[c] ?: return null
            if (value < previous) {
                total -= value
            } else {
                total += value
                previous = value
            }
        }
        return total.takeIf { it > 0 }
    }

    private fun englishWordsToInt(raw: String): Int? {
        val tokens = raw.lowercase().split(Regex("[\\s-]+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null
        var total = 0
        for (token in tokens) {
            val value: Int? = EN_ONES[token] ?: EN_TEENS[token] ?: EN_TENS[token]
            if (value != null) {
                total += value
                continue
            }
            if (token == "hundred") {
                total = (if (total == 0) 1 else total) * 100
                continue
            }
            return null
        }
        return total
    }
}
