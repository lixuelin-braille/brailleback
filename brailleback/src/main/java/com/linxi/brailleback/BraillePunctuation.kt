/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

/**
 * 国标避头点 / 避尾点的字符判定。
 *
 * 显示路径（[com.linxi.brailleback.wrapping.WrapStrategy]）与导出路径
 * （[BrailleLineWrap]）必须用**同一张表**：两处各写一份，改了一边忘另一边，
 * 就会出现「屏幕版式合规、打印件标点落在行首」这种只在纸面上暴露的问题
 * （docs/153 §3.5 实测到的正是这种不一致）。
 *
 * 依据 GB/T 15720-2008 7.4 标点符号表：
 * - 闭标点（句号、逗号、顿号、分号、冒号、问号、叹号、右括号类、右引号类、
 *   省略号、间隔号）不得出现在行首；
 * - 开标点（左括号类、左引号类）不得出现在行尾。
 */

/** 闭标点：不得出现在盲文行首。 */
internal fun isClosingPunctuation(c: Char): Boolean = when (c) {
    '，', '。', '！', '？', '；', '：',
    '、', '）', '】', '》', '〉', '”',
    '’', '…', '·',
    ',', '.', '!', '?', ';', ':',
    ')', ']', '}', '>', '"', '\'' -> true
    else -> false
}

/** 开标点：不得出现在盲文行尾。 */
internal fun isOpeningPunctuation(c: Char): Boolean = when (c) {
    '（', '【', '［', '《', '〈', '〔',
    '{', '[', '(', '<',
    '“', '‘', '「', '『' -> true
    else -> false
}
