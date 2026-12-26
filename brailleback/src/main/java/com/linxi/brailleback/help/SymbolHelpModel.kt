/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 符号帮助的数据模型与点位朗读格式化（纯 JVM，可单测）。
 *
 * 为什么单独放在一个文件里：
 * - 「点位一律用数字点序朗读」是硬要求，格式化只有一处实现，任何帮助页都走它，
 *   不允许各处自己拼字符串；
 * - 帮助内容全部由 MathSymbolHelp / MusicSymbolHelp 从 MathTables / MusicTables 现算，
 *   本文件不存任何点位，只做「位掩码 ↔ 点序号 ↔ 中文读法」的换算。
 */

package com.linxi.brailleback.help

/** 点位里的中文数字；点序号只有 1..6，超出范围直接报错而不是静默吞掉。 */
private val CHINESE_DIGITS = mapOf(
    1 to "一",
    2 to "二",
    3 to "三",
    4 to "四",
    5 to "五",
    6 to "六",
)

/** 一方点位（位掩码，dot1 = bit0 … dot6 = bit5）。 */
internal object SymbolHelpFormat {

    /** 位掩码 → 点序号串（如 `1-4-5-6`）；掩码为 0 的空方写成「空方」。 */
    fun dotsOf(mask: Int): String {
        if (mask == 0) return "空方"
        require(mask and 0xC0 == 0) { "第 7/8 点必须为 0：$mask" }
        return (1..6).filter { mask ushr (it - 1) and 1 == 1 }.joinToString("-")
    }

    /** 多方点位 → 用「、」连起来（如 `1-2-6、1-3`）。 */
    fun dotsOf(cells: List<IntArray>): String =
        cells.joinToString("、") { cell -> cell.joinToString("、") { dotsOf(it) } }

    /**
     * 朗读用的中文点序：`点 一 四 五 六`；多方写成 `点 一 二 六，点 一 三`。
     *
     * 空方读「空方」，不带点位；帮助页读的就是这一串，不是盲文字符。
     */
    fun pointsText(cells: List<IntArray>): String =
        cells.joinToString("，") { cell -> cell.joinToString("、") { readOne(it) } }

    private fun readOne(mask: Int): String {
        if (mask == 0) return "空方"
        require(mask and 0xC0 == 0) { "第 7/8 点必须为 0：$mask" }
        val digits = (1..6).filter { mask ushr (it - 1) and 1 == 1 }
            .map { CHINESE_DIGITS.getValue(it) }
        return "点 " + digits.joinToString(" ")
    }

    /** 盲文字符形态（U+2800 + 掩码）；只有连着点显器时才在界面上追加这一列。 */
    fun brailleText(cells: List<IntArray>): String =
        cells.joinToString("") { cell ->
            cell.joinToString("") { mask -> (0x2800 + mask).toChar().toString() }
        }
}

/** 帮助里的一行：名称、点位（表里原样）、朗读点序。 */
internal data class SymbolHelpRow(
    val name: String,
    val cells: List<IntArray>,
    /** 来源字符（仅唯一性自检用，界面不展示；结构标记行为 null）。 */
    val sourceChar: Char? = null,
) {
    val dots: String get() = SymbolHelpFormat.dotsOf(cells)
    val read: String get() = SymbolHelpFormat.pointsText(cells)
    val braille: String get() = SymbolHelpFormat.brailleText(cells)
}

/** 帮助分组；空分组不渲染（由界面层过滤，见 SymbolHelpActivity）。 */
internal data class SymbolHelpGroup(
    val label: String,
    val rows: List<SymbolHelpRow>,
)

/** 一整页帮助：分组顺序即读屏浏览顺序。 */
internal data class SymbolHelpCatalog(
    val title: String,
    val groups: List<SymbolHelpGroup>,
) {
    /** 只留下有内容的分组。 */
    val nonEmptyGroups: List<SymbolHelpGroup> get() = groups.filter { it.rows.isNotEmpty() }

    val rowCount: Int get() = nonEmptyGroups.sumOf { it.rows.size }
}
