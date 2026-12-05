/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 点位查字：把「1-4-5」这样的点位串和盲文方互相换算，并说清每一方是什么。
 * 纯逻辑、无 Android 依赖，可 JVM 单测；汉字 ↔ 盲文的双向翻译由页面走 service 桥。
 *
 * 口径：一个点型在不同表里读法不同，本工具**都列出来**，不替用户猜：
 * 点位 1 既是字母 a，也是数字 1 的位置（要前加数字符 ⠼ 才是 1），
 * 在中文盲文里还可能是某个声母/韵母——单独一方本来就不成字，要连写。
 */

package com.linxi.brailleback.dots

import com.linxi.brailleback.BrailleFileDecoder

/** 解析结果：[cells] 每方的点位值（0..255），[ignored] 被丢掉的坏方数。 */
internal data class ParsedDots(
    val cells: List<Int>,
    val ignored: Int,
)

internal object DotQuery {

    /** 点位值 → 小写字母（英文字母表 a..z），与 [BrailleFileDecoder] 同一份 NABCC 表反推。 */
    private val letters: Map<Int, Char> by lazy {
        val map = HashMap<Int, Char>()
        for (letter in 'a'..'z') {
            map[BrailleFileDecoder.toDots(letter.uppercaseChar())] = letter
        }
        map
    }

    /**
     * 点位值 → 数字；数字必须前加数字符，单独看只是字母位。
     *
     * **按标准英文盲文一 一对应自建**（1=a=点1、2=b=1-2 … 0=j=2-4-5），
     * 不从 `dotsToAscii` 反推：那张表是 BRF 的 ASCII 码序表，0x31 一项在本工程里
     * 落的是点位 2，跟教学口径的数字 1 不对应；照搬会把「数字 1」讲成别的点型。
     */
    private val digits: Map<Int, Char> by lazy {
        val map = HashMap<Int, Char>()
        "1234567890".forEachIndexed { i, digit ->
            map[BrailleFileDecoder.toDots(('a' + i).uppercaseChar())] = digit
        }
        map
    }

    /**
     * 解析点位串。不是点位串（含其它字符）返回 null，调用方转「文字 → 点位」路径。
     *
     * 允许的写法：`1-4-5`、`145`、`1 4 5`、多方空格分隔 `1-4-5 2-3`，
     * 组内分隔可用 `-` `.` `·` `、`，方与方之间可用空格/换行/`,`/`/`/`|`。
     * 点位只认 1..8；0 与 9 所在的那一方丢进 [ParsedDots.ignored]。
     */
    fun parse(raw: String): ParsedDots? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        if (!looksLikeDots(text)) return null

        var cells = ArrayList<Int>()
        var current = 0
        var touched = false
        var broken = false
        var ignored = 0

        fun flush() {
            if (touched) {
                if (broken) ignored++ else cells.add(current)
            }
            current = 0
            touched = false
            broken = false
        }

        for (c in text) {
            when {
                c in '1'..'8' -> {
                    current = current or (1 shl (c - '1'))
                    touched = true
                }
                c == '0' || c == '9' -> {
                    broken = true
                    touched = true
                }
                isCellSeparator(c) -> Unit
                else -> flush()
            }
        }
        flush()
        if (cells.isEmpty() && ignored == 0) return null
        return ParsedDots(cells, ignored)
    }

    /** 只判「有没有点位以外的实义字符」；顿号算组内分隔，逗号算方间分隔。 */
    private fun looksLikeDots(text: String): Boolean = text.all { c ->
        c in '1'..'8' || c in '0'..'9' || c.isWhitespace() || isCellSeparator(c) ||
            c == ',' || c == '，' || c == '/' || c == '|'
    }

    /**
     * 组内分隔（同一个方里的点位之间）：`1-4-5`、`1.4.5`、`1、4、5`。
     * 逗号与逗号句号没在这里——它们是方与方的分隔（`1-4-5，2-3`），走 flush。
     */
    private fun isCellSeparator(c: Char): Boolean = c == '-' || c == '.' || c == '·' || c == '、'

    /** 一方写成 `1-4-5`；空方写 `空`。 */
    fun formatCell(value: Int): String {
        if (value == 0) return "空"
        val parts = ArrayList<String>(4)
        for (dot in 1..8) {
            if (value and (1 shl (dot - 1)) != 0) parts.add(dot.toString())
        }
        return parts.joinToString("-")
    }

    /** 整串写成 `1-4-5 2-3`（方与方之间一个空格）。 */
    fun formatCells(values: List<Int>): String = values.joinToString(" ") { formatCell(it) }

    /** 点位值 → Unicode 盲文方（U+2800 起）。 */
    fun toUnicode(values: List<Int>): String {
        val sb = StringBuilder(values.size)
        for (v in values) sb.append((0x2800 + (v and 0xFF)).toChar())
        return sb.toString()
    }

    /**
     * 一方的读法，给读屏念：`字母 a；作数字时 1（前面要有数字符）；也用作标点「?」`。
     * 空方、7/8 点、表外点型各有明确说法，不留空白。
     */
    fun describe(value: Int): String {
        if (value == 0) return "空方"
        val parts = ArrayList<String>(3)
        letters[value]?.let { parts.add("字母 $it") }
        digits[value]?.let { parts.add("作数字时 $it（前面要有数字符）") }
        if (letters[value] == null && digits[value] == null) {
            BrailleFileDecoder.dotsToAscii(value)?.let { parts.add("也用作标点「$it」") }
        }
        if (parts.isEmpty()) {
            return if (value >= 64) {
                "含 7/8 点，英文字母/数字表里没有（只有 Unicode 与八点表能表示）"
            } else {
                "表外点型"
            }
        }
        return parts.joinToString("；")
    }

    /** 逐方描述，每方一行：`1-4-5：字母 m`。 */
    fun describeCells(values: List<Int>): String = values.joinToString("\n") { v ->
        "${formatCell(v)}：${describe(v)}"
    }
}
