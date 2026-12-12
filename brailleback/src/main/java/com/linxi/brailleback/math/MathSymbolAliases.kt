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
 */

package com.linxi.brailleback.math

internal object MathSymbolAliases {

    /** 长度有序不重要：三条互不重叠，逐个替换不会互相触发。 */
    private val replacements: List<Pair<String, String>> = listOf(
        "\u2103" to "\u00B0C",
        "\u2033" to "\u2032\u2032",
        "\u00B5" to "\u03BC",
        "\u00B7" to "\u22C5",
    )

    /** 数理化里表内没有、但能同义展开的字符，统一在这里换成有表项的写法。 */
    fun normalize(text: String): String {
        if (text.isEmpty()) return text
        var out = text
        for ((from, to) in replacements) {
            if (out.contains(from)) out = out.replace(from, to)
        }
        return out
    }
}
