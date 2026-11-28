/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback.wrapping

import com.googlecode.eyesfree.braille.translate.TranslationResult

/**
 * 标题排版：按点显器宽度居中。
 *
 * 点显器没有排版引擎，居中只能靠左侧补空白方。标题比显示区窄时补
 * `(显示方数 - 标题方数) / 2` 方；标题放不下时保持原样，交给
 * [WrapStrategy] 正常换行/平移。
 */
object HeadingLayout {

    /**
     * 标题居中所需的最小左空方数（GB/T 44725-2024 4.5.1「正文标题应居中排，
     * 且标题前至少空 4 方」）。
     *
     * 这条下限不是为了好看，是为了**层级可辨识**：正文抬头空两方，标题若只
     * 空 1~3 方，摸起来和段首同一档，分不出"这是标题还是新段落"。20 方点显
     * 器上 13~18 方的标题、40 方上 33~38 方的标题正好落进这个区间，而公众号
     * 标题、章节名大量是这些长度。
     */
    const val MIN_PAD_CELLS = 4

    /**
     * 按层级排版：三级及以前居中，三级以下（[HeadingRules.FIRST_INDENT_LEVEL] 起）
     * 抬头 2 方、不居中（GB/T 44725-2024 4.5.1「三级以下标题抬头排」）。
     *
     * @param level 标题层级，0 表示"是标题但定不出级"，按居中处理
     */
    fun layout(translation: TranslationResult, displayWidth: Int, level: Int): TranslationResult =
        if (level >= HeadingRules.FIRST_INDENT_LEVEL) {
            indent(translation, displayWidth)
        } else {
            center(translation, displayWidth)
        }

    /**
     * 三级以下标题抬头：[cells] 方（默认与正文抬头同为 2 方）。
     *
     * 国标对三级以下只要求"抬头排（即另起一段，空 2 方）"，与正文段首同档是
     * 标准的原意——层级线索来自「（一）」「1.」这类编号本身，不靠空方拉开。
     *
     * 抬头后若超过显示宽度，说明这个标题本来就放不下，保持原样交给
     * [WrapStrategy] 折行，不要为了缩进而挤掉内容。
     */
    fun indent(
        translation: TranslationResult,
        displayWidth: Int,
        cells: Int = ParagraphIndent.INDENT_CELLS,
    ): TranslationResult {
        if (displayWidth <= 0 || cells <= 0) {
            return translation
        }
        if (translation.cells.isEmpty() || translation.cells.size + cells > displayWidth) {
            return translation
        }
        return shiftRight(translation, cells)
    }

    fun center(translation: TranslationResult, displayWidth: Int): TranslationResult {
        if (displayWidth <= 0) {
            return translation
        }
        val cells = translation.cells
        if (cells.isEmpty()) {
            return translation
        }
        val pad = (displayWidth - cells.size) / 2
        // 居中后左空不足 4 方：放弃居中，保持顶格。
        //
        // 顶格（0 方）与正文抬头（2 方）不同档，层级仍然可分；若退化成空两方，
        // 就与正文段首完全同档，等于放弃层级——那正是 4 方这条下限要防的事。
        // 顶格本身也是国标允许的排法（GB/T 44725-2024 4.2.3 一级标题顶格、
        // GB/T 15720-2008 7.5 诗歌每行顶格）。
        //
        // 完整的做法是先把标题按「屏宽 - 8」折成两三行（4.5.1「可多行排」），
        // 再逐行居中；点显器上标题是单个节点，主动折行要连映射一起重排，
        // 留作后续（见 docs/152 §4）。
        if (pad < MIN_PAD_CELLS) {
            return translation
        }
        return shiftRight(translation, pad)
    }

    /**
     * 在左侧插入 [pad] 个空白方，并把三张映射表一起右移。
     *
     * 映射必须同步：`textToBraillePositions` 整体加 pad，`brailleToTextPositions`
     * 前面补 0（空白方没有对应的原文字符），光标位置也加 pad。漏掉任何一张，
     * 折行时的避头尾判定与光标定位都会错位。
     */
    private fun shiftRight(translation: TranslationResult, pad: Int): TranslationResult {
        if (pad <= 0) {
            return translation
        }
        val cells = translation.cells
        val textToCell = translation.textToBraillePositions
        val cellToText = translation.brailleToTextPositions

        val newCells = ByteArray(cells.size + pad)
        cells.copyInto(newCells, destinationOffset = pad)

        val newTextToCell = IntArray(textToCell.size) { textToCell[it] + pad }
        val newCellToText = IntArray(newCells.size)
        for (i in 0 until pad) {
            newCellToText[i] = 0
        }
        for (i in cells.indices) {
            newCellToText[pad + i] = if (i < cellToText.size) cellToText[i] else 0
        }

        val newCursor = if (translation.cursorPosition >= 0) {
            translation.cursorPosition + pad
        } else {
            -1
        }

        return TranslationResult(newCells, newTextToCell, newCellToText, newCursor)
    }
}
