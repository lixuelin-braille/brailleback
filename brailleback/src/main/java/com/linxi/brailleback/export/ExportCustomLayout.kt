/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 导出自定义版面：每行方数 / 每页行数的取值范围、解析与「是否自定义」判定。
 *
 * 纯 JVM（不依赖 android.*），可直接在单元测试里覆盖边界与非法输入。
 * 范围口径与 [ExportRuntime] 的夹紧一致：
 * - 方数 16..40：下限 16 是掌上点显器的最窄一档，上限 40 对齐
 *   [com.linxi.brailleback.PageGeometry.MAX_COLUMNS]；
 * - 行数 1..60：与 [ExportRuntime.MIN_SETTINGS_LINES] / [ExportRuntime.MAX_SETTINGS_LINES] 一致。
 */

package com.linxi.brailleback.export

internal object ExportCustomLayout {

    /** 每行方数下限。 */
    const val MIN_CELLS = 16

    /** 每行方数上限（中文盲文版式规范上限）。 */
    const val MAX_CELLS = 40

    /** 每页行数下限。 */
    const val MIN_LINES = 1

    /** 每页行数上限。 */
    const val MAX_LINES = 60

    /** 选项表里代表「自定义…」的占位键；真正落盘的是数字串。 */
    const val CUSTOM_KEY = "custom"

    fun cellsInRange(value: Int): Boolean = value in MIN_CELLS..MAX_CELLS

    fun linesInRange(value: Int): Boolean = value in MIN_LINES..MAX_LINES

    /**
     * 解析每行方数；空串 / 非数字 / 越界一律返回 null。
     * 这里不偷偷夹紧：非法输入必须留给界面报错，不能安静落一个被改过头的值。
     */
    fun parseCells(raw: String?): Int? =
        raw?.trim()?.toIntOrNull()?.takeIf { cellsInRange(it) }

    /** 解析每页行数；口径同 [parseCells]。 */
    fun parseLines(raw: String?): Int? =
        raw?.trim()?.toIntOrNull()?.takeIf { linesInRange(it) }

    /**
     * 键是否为「自定义方数」：
     * - 跟随点显（`follow`）、固定档（40/32/30/16）与自定义占位键不算手填自定义；
     * - 落在范围内的其它整数（20/24/27/28…）算自定义；越界 / 非法键不算自定义。
     */
    fun isCustomCellsKey(key: String, fixedCells: Set<String>): Boolean {
        if (key == CUSTOM_KEY || key == "follow") return false
        val number = key.toIntOrNull() ?: return false
        return cellsInRange(number) && key !in fixedCells
    }

    /** 行数是否为自定义：固定档之外、仍落在范围内的整数算自定义。 */
    fun isCustomLinesValue(lines: Int, fixedLines: Set<Int>): Boolean =
        linesInRange(lines) && lines !in fixedLines
}
