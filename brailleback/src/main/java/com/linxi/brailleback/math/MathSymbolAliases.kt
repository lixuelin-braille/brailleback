/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 表里没有、但小学到初中数理化一定会遇到的几个字符：用「组合」而不是「编点位」解决。
 *
 * 原则：宁可少转一个符号，也不自己造点位。中国盲文（6 点）里没有为下面这几个
 * 字符单独定方，凭空给一个点位等于让用户读到一条错的盲文。能靠已有表项拼出
 * 同义写法的，就在入口处做同义替换；拼不出来的（⊙ 圆心、⌒ 弧）不做替换，
 * 让编码器照旧报「数学符号无表项」，至少读者知道这里没转出来。
 *
 * 替换表：
 * - ℃（U+2103）→ `°C`：℃ 本就是 °C 的合字，度符号 + 拉丁大写 C 各有表项。
 * - ″（U+2033，角度的秒）→ `′′`：表里只有 ′（分），秒按两个分符号排；
 *   这是排版上的同义展开，读音仍是「秒」。
 * - µ（U+00B5，微符号）→ μ（U+03BC，希腊小写 mu）：同一字形、同一含义，
 *   表只收了希腊字母那一侧。
 * - ·（U+00B7，教材里的乘号点）→ ⋅（U+22C5，数学点乘）：表收的是后者，
 *   教材排版多用前者，两者读音与含义完全一致。
 * - '（U+0027）与 ’（U+2019，Word 自动更正产物）→ ′（U+2032）：教材里的导数撇号。
 * - 组合弧 ⃖（U+20D6）/ ͆（U+0346）→ 弧号 ⌒ 前置；组合向量箭头 ⃗（U+20D7）→ 丢弃。
 */

package com.linxi.brailleback.math

internal object MathSymbolAliases {

    /** 长度有序不重要：各条互不重叠，逐个替换不会互相触发。 */
    private val replacements: List<Pair<String, String>> = listOf(
        "\u2103" to "\u00B0C",
        "\u2033" to "\u2032\u2032",
        "\u00B5" to "\u03BC",
        "\u00B7" to "\u22C5",
        // 导数撇号：教材与 Word 自动更正常打成 ASCII `'` 或排版单引号 `’`，
        // 表里只收了数学撇号 ′（U+2032），统一折成 ′，读音一致。
        "'" to "\u2032",
        "\u2019" to "\u2032",
    )

    /**
     * 上标字符（`x²`、`m³`、`10⁻³`）→ 线性上标写法。
     *
     * 教材里这些是直接打的单个字符，表里没有；展开成 `^2` 这种线性写法后走同一套
     * 上标结构。连续一段上标只发一个 `^`；带正负号的（`10⁻³`）整体加括号，
     * 读作「10 的 负3 次方」，不然 `10^-^3` 会被解析器当成两个上标。
     */
    private val SUPERSCRIPTS: Map<Char, String> = mapOf(
        '\u2070' to "0", '\u00B9' to "1", '\u00B2' to "2", '\u00B3' to "3",
        '\u2074' to "4", '\u2075' to "5", '\u2076' to "6", '\u2077' to "7",
        '\u2078' to "8", '\u2079' to "9", '\u207A' to "+", '\u207B' to "-",
        // 上标字母：`aⁿ·aᵐ`、`10ⁱ` 这类指数是字母而不是数字
        '\u207F' to "n", '\u1D50' to "m", '\u2071' to "i",
    )

    /**
     * 下标字符（`x₁`、`H₂O`、`SO₄²⁻`）→ 线性下标写法 `_1`。
     *
     * 从 Word/网页/教辅复制出来的公式常带单字符下标，表里没有这些字符；
     * 展开成 `_1` 后走既有下标结构，纯数字下标出低位数字，与手打 `x_1` 同一口径。
     */
    private val SUBSCRIPTS: Map<Char, String> = mapOf(
        '\u2080' to "0", '\u2081' to "1", '\u2082' to "2", '\u2083' to "3",
        '\u2084' to "4", '\u2085' to "5", '\u2086' to "6", '\u2087' to "7",
        '\u2088' to "8", '\u2089' to "9", '\u208A' to "+", '\u208B' to "-",
        '\u2090' to "a", '\u2091' to "e", '\u2092' to "o", '\u2093' to "x",
        // 2026-12-13 补字母下标：数列 `aₙ`、通项 `Sₙ`、组合 `Cᵣ` 从 Word/网页导出一律带
        // 单字符下标字母。展开成 `_n` 后走既有下标结构，与手打 `a_n` 同一口径，
        // 点位仍取表内的拉丁小写 n，不另造点位。
        '\u2099' to "n", '\u2096' to "k", '\u2098' to "m", '\u209A' to "p",
        '\u2095' to "s", '\u209C' to "t", '\u1D62' to "i", '\u1D63' to "r",
        '\u1D64' to "u", '\u1D65' to "v",
    )

    /**
     * 组合符：改写成表里已有写法的「前置标记」或直接去掉。
     *
     * - `\u20D6`（组合左鱼叉，Word 公式「弧」的编码）与 `\u0346`（组合上拱）都表示
     *   字母上面一道弧，语义唯一，改写为弧号 `⌒` 前置（⌒ 点位见 MathTables，出处彗光）。
     * - `\u20D7`（组合右箭头）是向量记号。彗光与参考实现都没有它的点位（实跑都是只出
     *   字母、箭头丢弃、参考实现还带 UNKNOWN_PUNCT 告警），所以这里同样只去掉它，
     *   不编点位；读者至少能读到 a、|a|、点乘，不会整行退成原文。
     */
    private val COMBINING_ARC = charArrayOf('\u20D6', '\u0346')
    private const val COMBINING_VECTOR = '\u20D7'

    private fun expandSuperscripts(text: String): String {
        if (text.none { it in SUPERSCRIPTS }) return text
        val out = StringBuilder(text.length + 8)
        val run = StringBuilder()
        for (ch in text) {
            val mapped = SUPERSCRIPTS[ch]
            if (mapped == null) {
                appendRun(out, run)
                out.append(ch)
            } else {
                run.append(mapped)
            }
        }
        appendRun(out, run)
        return out.toString()
    }

    private fun appendRun(out: StringBuilder, run: StringBuilder) {
        if (run.isEmpty()) return
        val body = run.toString()
        run.setLength(0)
        // 电荷 / 负指数：`SO4²⁻` 展开成 `2-`，要读作「上标 负2」。把尾随的正负号挪到
        // 数前（`-2`、`+2`），否则 `^(2-)` 会被解析器当成「2 减 空」。
        val signed = body.dropLast(1)
        val fixed = when {
            // 单独的 `⁺`/`⁻`（`Na⁺`、`Cl⁻`）：意思是正一价、负一价，补个 1。
            body == "+" || body == "-" -> body + "1"
            body.length > 1 && body.last() in "+-" && signed.all { it.isDigit() } ->
                body.last() + signed
            else -> body
        }
        val needsParens = fixed.length > 1 && (fixed.contains('+') || fixed.contains('-'))
        out.append('^')
        if (needsParens) out.append('(').append(fixed).append(')') else out.append(fixed)
    }

    /** 数理化里表内没有、但能同义展开的字符，统一在这里换成有表项的写法。 */
    fun normalize(text: String): String {
        if (text.isEmpty()) return text
        var out = text
        for ((from, to) in replacements) {
            if (out.contains(from)) out = out.replace(from, to)
        }
        out = rewriteCombining(out)
        return expandSubscripts(expandSuperscripts(out))
    }

    /**
     * 组合符没法当独立字符发，只能改位置或去掉：
     * `AB⃖` → `⌒AB`（弧号前置到整段底字上），`a⃗` → `a`（向量箭头丢弃）。
     */
    private fun rewriteCombining(text: String): String {
        if (text.none { it in COMBINING_ARC || it == COMBINING_VECTOR }) return text
        val out = StringBuilder(text.length + 4)
        for (ch in text) {
            when {
                ch in COMBINING_ARC -> {
                    // 底字是紧挨在组合符前面的一段拉丁字母/数字，把弧号插到这段前面。
                    var start = out.length
                    while (start > 0 && (out[start - 1].isLetterOrDigit())) start--
                    out.insert(start, '\u2312'.toString())
                }
                ch == COMBINING_VECTOR -> Unit
                else -> out.append(ch)
            }
        }
        return out.toString()
    }

    /**
     * 连续一段下标只发一个 `_`：`x₁₂` → `x_12`，不然会成 `x_1_2`（两个下标）。
     */
    private fun expandSubscripts(text: String): String {
        if (text.none { it in SUBSCRIPTS }) return text
        val out = StringBuilder(text.length + 8)
        var inRun = false
        for (ch in text) {
            val mapped = SUBSCRIPTS[ch]
            if (mapped == null) {
                inRun = false
                out.append(ch)
            } else {
                if (!inRun) {
                    out.append('_')
                    inRun = true
                }
                out.append(mapped)
            }
        }
        return out.toString()
    }
}
