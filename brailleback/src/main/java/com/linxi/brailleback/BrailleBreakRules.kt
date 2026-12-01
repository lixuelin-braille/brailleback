/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

/**
 * 逐格避头点 / 避尾点约束表。
 *
 * 导出路径手上只有盲文流（一格一个字符），没有原文。要把国标的避头尾套到
 * 折行上，必须在导出前把「这一格是不是闭标点 / 开标点」先算成表，折行时按
 * 格下标查。表与阅读流一一对应：`noStart[i]` 为真表示第 i 格是闭标点，
 * 不能当行首；`noEnd[i]` 为真表示第 i 格是开标点，不能当行尾。
 *
 * 为什么不在折行里现算字符类：折行函数只认盲文格，判标点需要「格 → 原文
 * 字符」的映射；把映射塞进折行会把纯逻辑函数变成依赖阅读流的函数，也会让
 * 体检与导出各自重算一遍。这里一次算好，两条路径共用。
 */
class BrailleBreakRules internal constructor(
    private val noStart: BooleanArray,
    private val noEnd: BooleanArray,
) {

    /** 表中的格数；超出范围的格一律按「无约束」处理（安全方向）。 */
    val size: Int get() = noStart.size

    fun forbidsLineStart(cell: Int): Boolean =
        cell in noStart.indices && noStart[cell]

    fun forbidsLineEnd(cell: Int): Boolean =
        cell in noEnd.indices && noEnd[cell]

    companion object {

        /**
         * 从逐格源信息建表。
         *
         * @param cellCount 阅读流的格数（不含段落换行）
         * @param sourceText 原文；盲文文件导出时为空，此时返回 null（没有字符可判）
         * @param cellSources 逐格源区间，索引即格序号
         */
        fun fromCellSources(
            cellCount: Int,
            sourceText: CharSequence?,
            cellSources: List<CellSource>?,
        ): BrailleBreakRules? {
            if (cellCount <= 0 || sourceText.isNullOrEmpty() || cellSources == null) {
                return null
            }
            val n = minOf(cellCount, cellSources.size)
            if (n <= 0) {
                return null
            }
            val noStart = BooleanArray(n)
            val noEnd = BooleanArray(n)
            // CellSourceTable 走逐格源下标，避免为上百万格逐个 get() 造 CellSource
            // 对象（那会重演 docs 里记过的 190MB 临时对象问题）。
            if (cellSources is CellPositionSource) {
                for (i in 0 until n) {
                    val pos = cellSources.charPosAt(i)
                    if (pos !in sourceText.indices) continue
                    val c = sourceText[pos]
                    noStart[i] = isClosingPunctuation(c)
                    noEnd[i] = isOpeningPunctuation(c)
                }
            } else {
                for (i in 0 until n) {
                    val c = cellSources[i].sourceText?.firstOrNull() ?: continue
                    noStart[i] = isClosingPunctuation(c)
                    noEnd[i] = isOpeningPunctuation(c)
                }
            }
            return BrailleBreakRules(noStart, noEnd)
        }
    }
}
