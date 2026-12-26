/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 数理化「符号帮助」内容：全部由 MathTables 现算，本文件不存任何点位。
 *
 * 取舍：
 * - 分组只是「筛表」的规则（按 role 或表名前缀），所以表里新增/删除符号时帮助自动跟着变，
 *   不会出现「帮助里有、编码器里没有」的漂移；
 * - 名称用一张小映射给常用符号配中文读法（加号、根号…），表里没有中文名的回落成
 *   「字符（类名）」，不猜、不编点位；
 * - 分组为空（表里一个条目都没有）时整组丢弃，界面层不会出现空标题。
 */

package com.linxi.brailleback.help

import com.linxi.brailleback.math.MathTables

internal object MathSymbolHelp {

    /** 常用符号的中文读法；只影响「名称」列，与点位无关。 */
    private val NAMES: Map<Char, String> = mapOf(
        '+' to "加号", '\u2212' to "减号", '-' to "连字符", '\u00D7' to "乘号", '\u00F7' to "除号",
        '*' to "星号乘", '/' to "斜杠除", '\u2215' to "分数线除",
        '=' to "等号", '\u2260' to "不等号", '<' to "小于号", '>' to "大于号",
        '\u2264' to "小于等于", '\u2265' to "大于等于", '\u2248' to "约等于",
        '\u00B1' to "正负号", '\u2245' to "全等号", '\u2261' to "恒等号",
        '\u00AC' to "非号", '\u2227' to "与号", '\u2228' to "或号",
        '\u2200' to "全称量词", '\u2203' to "存在量词",
        '\u2208' to "属于", '\u2209' to "不属于",
        '\u222A' to "并集", '\u2229' to "交集", '\u2205' to "空集",
        '\u221E' to "无穷", '\u2211' to "求和号", '\u220F' to "连乘号", '\u222B' to "积分号",
        '\u2220' to "角", '\u2225' to "平行", '\u22A5' to "垂直",
        '\u2312' to "弧号",
        '\u2192' to "右箭头", '\u21D2' to "推出", '\u21D4' to "等价",
        '\u00B0' to "度", '\u2032' to "分（撇）", '\u2033' to "秒（双撇）",
        '%' to "百分号", '\u2030' to "千分号", '!' to "阶乘", '\u221A' to "根号",
        '(' to "左圆括号", ')' to "右圆括号", '[' to "左方括号", ']' to "右方括号",
        '{' to "左花括号", '}' to "右花括号", '|' to "竖线", '\u2016' to "双竖线",
        ',' to "逗号", '.' to "小数点", ':' to "冒号",
        '\u2234' to "所以", '\u2235' to "因为",
    )

    private val ROLE_NAMES: Map<String, String> = mapOf(
        "op" to "运算符", "rel" to "关系符", "delim" to "定界符", "punct" to "标点",
        "shape" to "几何符号", "big_op" to "大型运算符", "accent" to "重音符",
    )

    private fun nameOf(ch: Char, role: String?): String {
        NAMES[ch]?.let { return it }
        val roleName = role?.let { ROLE_NAMES[it] } ?: "符号"
        return "$ch（$roleName）"
    }

    fun catalog(): SymbolHelpCatalog = SymbolHelpCatalog(
        title = "数理化符号帮助",
        groups = listOf(
            group("运算符") { symbolsIn("op") + symbolsIn("big_op") },
            group("关系符") { symbolsIn("rel") },
            group("希腊字母") { greek() },
            group("根号与分式") { structures("sqrt") + structures("fraction") },
            group("上下标") { structures("script") },
            group("化学式与电荷") { structures("chem") },
            // 弧号 ⌒ 单列「弧号」组，几何与形状组里剔除它，避免同一符号出现两次。
            group("几何与形状") { symbolsIn("shape", setOf('\u2312')) + structures("accent") },
            group("弧号") { symbolsOf('\u2312') },
            group("括号与标点") { symbolsIn("delim") + symbolsIn("punct") },
        ),
    )

    private fun group(label: String, rows: () -> List<SymbolHelpRow>) =
        SymbolHelpGroup(label = label, rows = rows())

    private fun symbolsIn(role: String, exclude: Set<Char> = emptySet()): List<SymbolHelpRow> =
        MathTables.symbols.entries
            .filter { it.value.role == role && it.key !in exclude }
            .map { SymbolHelpRow(nameOf(it.key, it.value.role), it.value.cells, it.key) }

    private fun symbolsOf(vararg chars: Char): List<SymbolHelpRow> =
        chars.toList().mapNotNull { ch ->
            MathTables.symbols[ch]?.let { SymbolHelpRow(nameOf(ch, it.role), it.cells, ch) }
        }

    private fun greek(): List<SymbolHelpRow> =
        MathTables.greekLower.map { SymbolHelpRow("${it.key}（希腊小写）", listOf(it.value)) } +
            MathTables.greekUpper.map { SymbolHelpRow("${it.key}（希腊大写）", listOf(it.value)) }

    /** 结构标记按表名前缀筛（表名是 Brailix 的 dotted name）。 */
    private fun structures(prefix: String): List<SymbolHelpRow> =
        MathTables.structures.entries
            .filter { it.key.startsWith(prefix) }
            .map { SymbolHelpRow(it.key, it.value) }
}
