/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 盲文显示换行/平移策略（Kotlin 版）。
 * 包含国标排版规则：避头点 / 避尾点（行首不得留标点、行尾不得留开括号）。
 */

package com.linxi.brailleback.wrapping

import android.util.Log
import android.util.SparseIntArray
import com.googlecode.eyesfree.braille.translate.TranslationResult
import com.linxi.brailleback.Content
import com.linxi.brailleback.isClosingPunctuation
import com.linxi.brailleback.isOpeningPunctuation

/**
 * Handles the presentation of braille content that doesn't completely fit on
 * the braille display.
 *
 * Indicates a position in braille that marks an acceptable place to start a
 * new line, while indicating that the cell at the given position should not be
 * removed. For example, you can mark the first braille position after a hyphen
 * as an unremovable break point, since you wouldn't want it to be truncated.
 *
 * Note: in the current line-breaking algorithm, there is an implicit
 * unremovable break point placed on the first braille position after a
 * contiguous string of removable break points. It is acceptable, but not
 * necessary, to explicitly mark the first braille position after a string of
 * removable break points as an unremovable break point.
 */
@Suppress("TooManyFunctions") // 换行/断点/段落/光标算法同属一个排版状态机，拆分会共享大量内部表
abstract class WrapStrategy {

    protected var mContent: Content? = null
    protected var mTranslation: TranslationResult? = null

    /**
     * An array where the keys are translated positions that should always
     * correspond to the left-most position on the braille display if at all
     * included.  This is used to split the output at line breaks.  The values
     * are not used and currently set to [SPLIT_POINT].
     */
    protected val mSplitPoints = SparseIntArray()

    /**
     * An array where the keys are positions in braille at which we prefer new
     * lines to begin. The values are either [UNREMOVABLE_BREAK_POINT] or
     * [REMOVABLE_BREAK_POINT].
     */
    protected val mBreakPoints = SparseIntArray()

    /**
     * The precomputed line breaks that are used during panning. Positions
     * marked with [LINE_BREAK] mark the beginning of a line; thus the line
     * break occurs right before such positions. The offset from one line break
     * to another is not necessarily less than or equal to the width of the
     * display; the line breaking algorithm may arrange the line breaks such
     * that removable break points are truncated at the end of a line.
     */
    private val mLineBreaks = SparseIntArray()

    private var mDisplayStart: Int = 0
    private var mDisplayEnd: Int = 0
    private var mDisplayWidth: Int = 0
    private var mIsValid: Boolean = false

    /**
     * 段落阅读模式：只把原文里的「空行」（段落边界）当作强制断点，
     * 段落内部的单个换行忽略、文字连续铺满点显器。K1/K3 的翻屏逻辑
     * 完全不受影响，仍由 [panLeft]/[panRight] 在这些断点之间移动。
     */
    private var mReadByParagraph: Boolean = false

    /** 段落开始时是否用两个空方作为标记（仅段落阅读模式下生效）。 */
    private var mParagraphStartMarker: Boolean = false

    /** 是否由调用方显式配置过段落模式；未配置时沿用内容自身的段落标记。 */
    private var mParagraphModeConfigured: Boolean = false

    /**
     * 原文中每个段落（包括首段 0）在当前译文里的起始格坐标。
     *
     * 与 [mSplitPoints] 分开保存：即使关掉「按段落阅读」，按段落跳转键
     * 仍应跳过整段，而不是退化成按行跳。只用于 K1+K2 / K2+K3 的段间跳转，
     * 不影响 K1/K3 翻屏。
     */
    private val mParagraphStarts = ArrayList<Int>()

    /** 原文一个逻辑行在盲文译文中的起止格（end 为不含）。 */
    private data class TextLine(val startCell: Int, val endCell: Int)

    /**
     * 原文按换行符切出的逻辑行。行首/行尾键按它跳转，跨 App 不依赖
     * 对方有没有实现无障碍动作。段间是空行时，一行正好是一段。
     */
    private val mTextLines = ArrayList<TextLine>()

    /** 有多个段落时返回 true，由调用方优先走本地段间跳转。 */
    fun hasParagraphNavigation(): Boolean = mParagraphStarts.size > 1

    /** 当前显示位置是否落在至少两个逻辑行构成的正文里。 */
    fun hasLineNavigation(): Boolean = mTextLines.isNotEmpty()

    /** 跳到当前逻辑行的行首（格坐标含段首两空方标记）。 */
    fun panToLineStart(): Boolean {
        if (!mIsValid) {
            return false
        }
        val line = currentTextLine() ?: return false
        if (mDisplayStart == line.startCell) {
            return false
        }
        val oldStart = mDisplayStart
        panTo(line.startCell, false)
        return mDisplayStart != oldStart
    }

    /** 跳到当前逻辑行的最后一个显示窗口（让行尾文字出现在屏幕上）。 */
    fun panToLineEnd(): Boolean {
        if (!mIsValid) {
            return false
        }
        val line = currentTextLine() ?: return false
        var targetStart = -1
        for (i in 0 until mLineBreaks.size() - 1) {
            val start = mLineBreaks.keyAt(i)
            val end = mLineBreaks.keyAt(i + 1)
            if (end <= line.startCell || start >= line.endCell) {
                continue
            }
            targetStart = start
        }
        if (targetStart < 0) {
            targetStart = line.startCell
        }
        if (mDisplayStart == targetStart) {
            return false
        }
        val oldStart = mDisplayStart
        panTo(targetStart, false)
        return mDisplayStart != oldStart
    }

    private fun currentTextLine(): TextLine? {
        if (mTextLines.isEmpty()) {
            return null
        }
        for (i in mTextLines.indices.reversed()) {
            val line = mTextLines[i]
            if (line.startCell <= mDisplayStart && mDisplayStart < line.endCell) {
                return line
            }
        }
        return mTextLines.firstOrNull { it.endCell > mDisplayStart }
    }

    /**
     * 跳到下一个段首（严格大于当前显示起点）。已经在最后一段或当前内容
     * 没有多段结构时返回 false，由调用方走原来的翻页/节点导航兜底。
     */
    fun panToNextParagraph(): Boolean {
        if (!mIsValid || mParagraphStarts.size <= 1) {
            return false
        }
        var target = mParagraphStarts.firstOrNull { it > mDisplayStart } ?: return false
        while (isBlankParagraphAt(target)) {
            target = mParagraphStarts.firstOrNull { it > target } ?: return false
        }
        val oldStart = mDisplayStart
        panTo(target, false)
        return mDisplayStart != oldStart
    }

    /**
     * 跳到上一个段首（严格小于当前显示起点）。当前在首段开头时返回 false。
     */
    fun panToPreviousParagraph(): Boolean {
        if (!mIsValid || mParagraphStarts.size <= 1) {
            return false
        }
        var target = mParagraphStarts.lastOrNull { it < mDisplayStart } ?: return false
        while (isBlankParagraphAt(target)) {
            target = mParagraphStarts.lastOrNull { it < target } ?: return false
        }
        val oldStart = mDisplayStart
        panTo(target, false)
        return mDisplayStart != oldStart
    }

    /** 段落落点整段是否全空；扫描版 OCR 里的空白段不应停住，直接跳到下一段。 */
    private fun isBlankParagraphAt(start: Int): Boolean {
        val cells = mTranslation?.cells ?: return true
        if (start >= cells.size) {
            return true
        }
        val nextStart = mParagraphStarts.firstOrNull { it > start } ?: cells.size
        if (nextStart <= start) {
            return true
        }
        for (i in start until nextStart) {
            if (cells[i].toInt() != 0) {
                return false
            }
        }
        return true
    }

    /** 由 DisplayManager 在读偏好后设置；在 setContent 之前调用。 */
    fun setParagraphMode(readByParagraph: Boolean, paragraphStartMarker: Boolean) {
        mReadByParagraph = readByParagraph
        mParagraphStartMarker = paragraphStartMarker
        mParagraphModeConfigured = true
    }

    companion object {
        /**
         * Indicates a position in braille that marks an acceptable place to
         * start a new line, while indicating that the cell at the given
         * position should not be removed.
         */
        const val UNREMOVABLE_BREAK_POINT = 1

        /**
         * Indicates a position in braille that marks an acceptable place to
         * start a new line, while indicating that the cell at the given
         * position can be removed if it occurs at the beginning or end of a
         * line. For example, you can mark whitespace as a removable break
         * point because it is acceptable to elide whitespace in most contexts.
         */
        const val REMOVABLE_BREAK_POINT = 2

        /** Used in [mSplitPoints] to indicate a forced line break position. */
        const val SPLIT_POINT = 1

        /** Used in the computed array [mLineBreaks] to indicate line starts. */
        const val LINE_BREAK = 1
    }

    /**
     * Sets the current content context for the wrap strategy to calculate
     * panning positions. If any of these parameters change, you must call
     * [setContent] again; otherwise, the panning calculations done in methods
     * like [panTo] or [panLeft] will be incorrect.
     *
     * @param content The untranslated text content.
     * @param translation The translated braille content.
     * @param displayWidth The number of cells available on the display.
     */
    fun setContent(content: Content?, translation: TranslationResult?, displayWidth: Int) {
        if (content == null || translation == null || displayWidth <= 0
            || content.getText().isNullOrEmpty()) {
            mContent = null
            mTranslation = null
            mDisplayStart = 0
            mDisplayEnd = 0
            mDisplayWidth = 0
            mSplitPoints.clear()
            mParagraphStarts.clear()
            mTextLines.clear()
            mBreakPoints.clear()
            mLineBreaks.clear()
            mIsValid = false
            return
        }

        mContent = content
        mTranslation = translation
        mDisplayStart = 0
        mDisplayEnd = 0
        mDisplayWidth = displayWidth

        mSplitPoints.clear()
        calculateSplitPoints()
        calculateParagraphStarts()
        calculateTextLines()

        mBreakPoints.clear()
        calculateBreakPoints()

        mLineBreaks.clear()
        calculateLineBreaks(0)

        mIsValid = true
    }

    /**
     * 记录每个段落首字的盲文格坐标（首段固定在 0）。
     *
     * 与 [mSplitPoints] 不同，这里不受「按段落阅读」开关影响：段间跳转
     * 永远按整段走；即使当前显示在段中的第几屏，也一次跳到相邻段首。
     */
    private fun calculateParagraphStarts() {
        mParagraphStarts.clear()
        val content = mContent ?: return
        val translation = mTranslation ?: return
        val text = content.getText() ?: return
        val starts = ParagraphIndent.findStarts(text)
        if (starts.isEmpty()) {
            return
        }
        val textToCell = translation.textToBraillePositions
        val numCells = translation.cells.size
        val startMarker = if (mParagraphModeConfigured) {
            mParagraphStartMarker
        } else {
            content.isParagraphIndent()
        }
        mParagraphStarts.add(0)
        var last = 0
        for (start in starts) {
            val cell = adjustedStartCell(
                start, textToCell, numCells, translation.cells, startMarker)
            if (cell > last) {
                mParagraphStarts.add(cell)
                last = cell
            }
        }
    }

    private fun calculateTextLines() {
        mTextLines.clear()
        val content = mContent ?: return
        val translation = mTranslation ?: return
        val text = content.getText() ?: return
        val textToCell = translation.textToBraillePositions
        val numCells = translation.cells.size
        val startMarker = if (mParagraphModeConfigured) {
            mParagraphStartMarker
        } else {
            content.isParagraphIndent()
        }
        var i = 0
        while (i < text.length) {
            i = skipLineBreaks(text, i)
            if (i >= text.length) {
                break
            }
            val lineStart = i
            while (i < text.length && text[i] != '\n' && text[i] != '\r') {
                i++
            }
            val lineEnd = trimLineEnd(text, lineStart, i)
            val line = adjustedTextLine(
                lineStart, lineEnd, textToCell, numCells, translation.cells, startMarker)
            if (line != null) {
                mTextLines.add(TextLine(line.first, line.second))
            }
        }
    }

    private fun calculateSplitPoints() {
        val content = mContent ?: return
        val translation = mTranslation ?: return
        val text = content.getText() ?: return
        val textToCell = translation.textToBraillePositions
        val numCells = translation.cells.size
        // 显式配置后以用户设置为准；未配置时保留旧的「内容自标段落」行为，
        // 让纯排版测试及未接线调用方仍可单独使用 ParagraphIndent。
        val readByParagraph =
            if (mParagraphModeConfigured) mReadByParagraph else content.isParagraphIndent()
        val startMarker =
            if (mParagraphModeConfigured) mParagraphStartMarker else content.isParagraphIndent()

        if (readByParagraph) {
            // 段落边界统一由 ParagraphIndent.findStarts 判定（空行分段，或
            // 整页几乎只有单换行时按单换行分段）。断点落在段首首字对应的
            // 盲文格；若前面已有两个空方标记，则把断点前移两个格，让新屏
            // 开头先显示两个空格。
            val cells = paragraphSplitCells(
                text, textToCell, numCells, translation.cells, startMarker)
            for (cell in cells) {
                mSplitPoints.append(cell, SPLIT_POINT)
            }
            return
        }

        if (!content.isSplitParagraphs()) {
            return
        }
        for (cell in newlineSplitCells(text, textToCell, numCells)) {
            mSplitPoints.append(cell, SPLIT_POINT)
        }
    }

    protected abstract fun calculateBreakPoints()

    fun getDisplayStart(): Int {
        return Math.max(0, mDisplayStart)
    }

    fun getDisplayEnd(): Int {
        return Math.min(getDisplayStart() + mDisplayWidth, mDisplayEnd)
    }

    /**
     * Calculates the line breaks for the current content using the current
     * pivot point. The line breaks will occur such that the pivot point is
     * guaranteed to be at the beginning of some line.
     */
    private fun calculateLineBreaks(pivot: Int) {
        val translation = mTranslation ?: return
        // Add pivot as line break.
        mLineBreaks.append(pivot, LINE_BREAK)

        // Add line breaks after pivot.  Guard against a non-progressing line
        // end: the 避尾点/避头点 punctuation-avoidance can retreat the end back
        // to (or before) the start, which would spin this loop forever and
        // starve the display of updates.
        var current = pivot
        while (current < translation.cells.size) {
            val next = calculateDisplayEnd(current)
            current = if (next > current) next else current + 1
            if (current > translation.cells.size) {
                current = translation.cells.size
            }
            mLineBreaks.append(current, LINE_BREAK)
        }

        // Add line breaks before pivot.  Same progress guarantee backwards.
        current = pivot
        while (current > 0) {
            val next = calculateDisplayStart(current)
            current = if (next < current) next else current - 1
            if (current < 0) {
                current = 0
            }
            mLineBreaks.append(current, LINE_BREAK)
        }
    }

    /** Clamps the given position to the interval [0, length). */
    private fun clampPosition(position: Int): Int {
        val translation = mTranslation ?: return 0
        if (position <= 0) {
            return 0
        } else if (position >= translation.cells.size - 1) {
            return translation.cells.size - 1
        } else {
            return position
        }
    }

    /**
     * Pans the display to the indicated position.
     *
     * @param position The position (in braille cells) to which to pan.
     * @param fix If `true`, then the display will pan to `position` as if the
     *            user had manually panned there. If `false`, then the display
     *            will pan such that `position` becomes the leftmost cell.
     */
    fun panTo(position: Int, fix: Boolean) {
        if (!mIsValid) {
            return
        }
        val translation = mTranslation ?: return
        val pos = clampPosition(position)

        // If the position isn't one of the cached line breaks and we can't fix
        // the position, then we will need to recalculate all the line breaks
        // with the position as pivot.
        if (!fix && mLineBreaks.indexOfKey(pos) < 0) {
            mLineBreaks.clear()
            calculateLineBreaks(pos)
        }

        val index = findPointIndex(mLineBreaks, pos)
        if (index >= mLineBreaks.size() - 1) {
            // We need index, index + 1 to be valid.
            return
        }

        mDisplayStart = mLineBreaks.keyAt(index)
        mDisplayEnd = mLineBreaks.keyAt(index + 1)
    }

    /**
     * Moves the display starting and ending positions to the left of the
     * current content.
     *
     * @return `true` if the display was panned, or `false` if it's at the left
     *         edge.
     */
    fun panLeft(): Boolean {
        if (!mIsValid) {
            return false
        }
        val index = mLineBreaks.indexOfKey(mDisplayStart)
        if (index <= 0 || index >= mLineBreaks.size()) {
            return false
        }
        mDisplayStart = mLineBreaks.keyAt(index - 1)
        mDisplayEnd = mLineBreaks.keyAt(index)
        return true
    }

    /**
     * Moves the display starting and ending positions to the right of the
     * current content.
     *
     * @return `true` if the display was panned, or `false` if it's at the
     *         right edge.
     */
    fun panRight(): Boolean {
        if (!mIsValid) {
            return false
        }
        val index = mLineBreaks.indexOfKey(mDisplayEnd)
        if (index < 0 || index >= mLineBreaks.size() - 1) {
            return false
        }
        mDisplayStart = mLineBreaks.keyAt(index)
        mDisplayEnd = mLineBreaks.keyAt(index + 1)
        return true
    }

    /** 跳到当前这一页内容的最开头（第一屏第一格）。 */
    fun panToContentStart(): Boolean {
        if (!mIsValid || mLineBreaks.size() < 2) {
            return false
        }
        val oldStart = mDisplayStart
        panTo(0, false)
        return mDisplayStart != oldStart
    }

    /** 跳到当前这一页内容的最末尾，显示最后一屏。 */
    fun panToContentEnd(): Boolean {
        if (!mIsValid || mLineBreaks.size() < 2) {
            return false
        }
        val index = mLineBreaks.size() - 2
        val targetStart = mLineBreaks.keyAt(index)
        if (mDisplayStart == targetStart) {
            return false
        }
        mDisplayStart = targetStart
        mDisplayEnd = mLineBreaks.keyAt(index + 1)
        return true
    }

    private fun calculateDisplayEnd(start: Int): Int {
        val translation = mTranslation ?: return start
        val displayLimit = start + mDisplayWidth

        val splitLimit = findRightLimit(mSplitPoints, start, translation.cells.size)
        if (splitLimit <= displayLimit) {
            return splitLimit
        }

        val breakLimit = findLeftLimit(mBreakPoints, displayLimit + 1)
        if (breakLimit > start && !isParagraphIndentOnlyTail(start, breakLimit)) {
            // Extend the breakLimit until it reaches a character that is not a
            // removable break (whitespace padding is OK at end).
            var limit = breakLimit
            while (limit < translation.cells.size
                && mBreakPoints.get(limit) == REMOVABLE_BREAK_POINT) {
                limit++
            }
            return clampLineEndToWidth(
                start,
                avoidOpeningPunctuationAtLineEnd(avoidPunctuationAtLineStart(limit)))
        }

        return clampLineEndToWidth(
            start,
            avoidOpeningPunctuationAtLineEnd(avoidPunctuationAtLineStart(displayLimit)))
    }

    /**
     * 「行尾断点」是否只覆盖段首缩进的空方。
     *
     * 段首会插入 [ParagraphIndent.INDENT_CELLS] 个空方，而 [WordWrapStrategy]
     * 把「空方之后的第一个实方」标成 `UNREMOVABLE_BREAK_POINT`。这个断点只能
     * 用作**行首**（下一行从段首正文开始），一旦被 [findLeftLimit] 当成**行尾**
     * 取走，这一行就只剩缩进本身：
     *
     * ```
     * [204,206)  只含插入的两方缩进  ← 纯空白行，缩进失效
     * [206,238)  段首正文被推到下一行
     * ```
     *
     * 只在「段首是一整块长连写、超过一屏宽仍无空格」时暴露，因为那时
     * 204~显示宽度之间再没有别的断点可退。判定条件三条同时成立才算：
     * 起点是段首（`mSplitPoints` 有记录）、跨度不超过一个缩进、且这段全是空方。
     */
    private fun isParagraphIndentOnlyTail(start: Int, limit: Int): Boolean {
        if (limit <= start || limit - start > ParagraphIndent.INDENT_CELLS) {
            return false
        }
        if (mSplitPoints.indexOfKey(start) < 0) {
            return false
        }
        val cells = mTranslation?.cells ?: return false
        for (i in start until limit) {
            if (cells[i] != 0.toByte()) {
                return false
            }
        }
        return true
    }

    /**
     * Keeps a computed line end inside the display width unless the extra
     * cells are elidable whitespace.
     *
     * 避头点（行首不得留标点）的做法是把标点收进上一行的行尾，这会让行尾
     * 越过显示宽度；而 [getDisplayEnd] 会按宽度截断、[panRight] 却跳到未
     * 截断的行尾，于是被推出宽度的标点永远不会被显示（内容丢失）。
     *
     * 行已排满时改用「回退断点」：让标点连同它前面的字符一起落到下一行。
     * 这样既不会丢内容，也保证下一行行首不是标点（国标排版：标点与前一
     * 字符一起下移），代价是该行少显示若干方。
     */
    private fun clampLineEndToWidth(start: Int, lineEnd: Int): Int {
        val translation = mTranslation ?: return lineEnd
        val numCells = translation.cells.size
        val displayLimit = Math.min(start + mDisplayWidth, numCells)
        if (lineEnd <= displayLimit) {
            return lineEnd
        }
        // 找出被推出显示范围的第一个闭标点；若只有空白被推出，
        // 属于可省略的尾随空白（removable break point），保持原值。
        var punct = displayLimit
        while (punct < lineEnd && !isCellClosingPunctuation(punct)) {
            punct++
        }
        if (punct >= lineEnd) {
            return lineEnd
        }
        // 回退到标点之前最近的非标点位置，使下一行行首是真实字符。
        var candidate = punct - 1
        while (candidate > start && isCellClosingPunctuation(candidate)) {
            candidate--
        }
        // 吸收回退后落在行尾的可省略空白。
        while (candidate > start
            && mBreakPoints.get(candidate - 1) == REMOVABLE_BREAK_POINT) {
            candidate--
        }
        if (candidate <= start) {
            // 极端情况（整行几乎全是标点）：保证算法推进，宁可让下一行
            // 以标点开头，也不能不前进或吞掉内容。
            candidate = Math.min(start + 1, numCells)
        }
        return candidate
    }

    private fun calculateDisplayStart(end: Int): Int {
        val translation = mTranslation ?: return end
        // Move end backwards until the character immediately preceding it is
        // not a removable break. In effect, we're "cancelling out" any
        // whitespace padding that occurred at the end.
        var e = end
        while (e > 0 && mBreakPoints.get(e - 1) == REMOVABLE_BREAK_POINT) {
            e--
        }
        val displayLimit = e - mDisplayWidth

        val splitLimit = findLeftLimit(mSplitPoints, e)
        if (splitLimit >= displayLimit) {
            return splitLimit
        }

        val breakLimit = findRightLimit(mBreakPoints, displayLimit - 1, translation.cells.size)
        if (breakLimit < e) {
            // Extend the breakLimit until it reaches a character that is not a
            // removable break (whitespace padding is not OK at the start).
            var limit = breakLimit
            while (limit < e && mBreakPoints.get(limit) == REMOVABLE_BREAK_POINT) {
                limit++
            }
            return avoidOpeningPunctuationAtLineEnd(
                avoidPunctuationAtLineStart(limit))
        }

        return avoidOpeningPunctuationAtLineEnd(
            avoidPunctuationAtLineStart(displayLimit))
    }

    /**
     * Avoids placing an opening punctuation at the END of a braille line
     * ("tail punctuation" / 避尾点 rule). If the cell just before `lineEnd`
     * maps to an opening bracket/quote, that character is pushed to the
     * beginning of the next line so a line never ends with an opening bracket.
     * (国标排版：行尾不得留开括号)
     */
    private fun avoidOpeningPunctuationAtLineEnd(lineEnd: Int): Int {
        val translation = mTranslation ?: return lineEnd
        if (lineEnd <= 1 || lineEnd > translation.cells.size) {
            return lineEnd
        }
        val btt = translation.brailleToTextPositions
        if (btt == null) {
            return lineEnd
        }
        val content = mContent ?: return lineEnd
        val text = content.getText()
        if (text == null) {
            return lineEnd
        }
        var pos = lineEnd - 1
        var retreat = 0
        val maxRetreat = mDisplayWidth
        while (pos >= 0 && retreat < maxRetreat) {
            val textPos = btt[pos]
            if (textPos < 0 || textPos >= text.length) {
                break
            }
            val c = text[textPos]
            if (!isOpeningPunctuation(c)) {
                break
            }
            val start = pos
            while (pos >= 0 && btt[pos] == textPos) {
                pos--
            }
            retreat += (start - pos)
        }
        if (retreat == 0) {
            return lineEnd
        }
        val result = pos + 1
        // 保护：若开括号已在行首（整行只有一个开括号），不再回退，避免死循环
        if (result <= 0) {
            return lineEnd
        }
        Log.d("TailPunct", "avoided line-end punct: cell "
            + lineEnd + " -> " + result + " retreatedCells=" + retreat)
        return result
    }

    /**
     * Avoids placing closing punctuation at the start of a braille line
     * ("head punctuation" / 避头点 rule). If the cell at `lineStart` maps to a
     * closing punctuation character, that character (and any following closing
     * punctuation) is pushed to the end of the previous line so that a line
     * never begins with a punctuation mark.
     */
    private fun avoidPunctuationAtLineStart(lineStart: Int): Int {
        val translation = mTranslation ?: return lineStart
        if (lineStart <= 0 || lineStart >= translation.cells.size) {
            return lineStart
        }
        val btt = translation.brailleToTextPositions
        if (btt == null) {
            return lineStart
        }
        val content = mContent ?: return lineStart
        val text = content.getText()
        if (text == null) {
            return lineStart
        }
        var pos = lineStart
        var skipped = 0
        val maxSkip = mDisplayWidth
        while (pos < translation.cells.size && skipped < maxSkip) {
            val textPos = btt[pos]
            if (textPos < 0 || textPos >= text.length) {
                break
            }
            val c = text[textPos]
            if (!isClosingPunctuation(c)) {
                break
            }
            // Skip all cells that belong to this punctuation character.
            var next = pos
            while (next < translation.cells.size && btt[next] == textPos) {
                next++
            }
            skipped += (next - pos)
            pos = next
        }
        if (skipped == 0) {
            return lineStart
        }
        // Also skip any removable whitespace after the punctuation so the
        // new line does not begin with a blank cell.
        while (pos < translation.cells.size
            && mBreakPoints.get(pos) == REMOVABLE_BREAK_POINT) {
            pos++
        }
        Log.d("HeadPunct", "avoided line-start punct: cell "
            + lineStart + " -> " + pos + " skippedCells=" + skipped)
        return pos
    }

    /** Returns `true` if the given braille cell maps to a closing punctuation. */
    private fun isCellClosingPunctuation(cell: Int): Boolean {
        val translation = mTranslation ?: return false
        val btt = translation.brailleToTextPositions ?: return false
        val text = mContent?.getText() ?: return false
        if (cell < 0 || cell >= translation.cells.size) {
            return false
        }
        val textPos = btt[cell]
        if (textPos < 0 || textPos >= text.length) {
            return false
        }
        return isClosingPunctuation(text[textPos])
    }
}

/** 段首文字对应的盲文格；开启段首空方标记时，若前两格为空方则把断点前移两格。 */
private fun adjustedStartCell(
    start: Int,
    textToCell: IntArray,
    numCells: Int,
    cells: ByteArray,
    startMarker: Boolean,
): Int {
    val cell = if (start < textToCell.size) textToCell[start] else numCells
    if (!startMarker) return cell
    if (cell < 2 || numCells < cell) return cell
    if (cells[cell - 1] != 0.toByte() || cells[cell - 2] != 0.toByte()) return cell
    return cell - 2
}

private fun skipLineBreaks(text: CharSequence, start: Int): Int {
    var i = start
    while (i < text.length && (text[i] == '\n' || text[i] == '\r')) {
        i++
    }
    return i
}

private fun trimLineEnd(text: CharSequence, lineStart: Int, lineEnd: Int): Int {
    var end = lineEnd
    while (end > lineStart
        && (text[end - 1].isWhitespace() || text[end - 1] == '\u200b')
    ) {
        end--
    }
    return end
}

private fun adjustedTextLine(
    lineStart: Int,
    lineEnd: Int,
    textToCell: IntArray,
    numCells: Int,
    cells: ByteArray,
    startMarker: Boolean,
): Pair<Int, Int>? {
    if (lineEnd <= lineStart) return null
    val startCell = adjustedStartCell(lineStart, textToCell, numCells, cells, startMarker)
    val endCell = if (lineEnd < textToCell.size) textToCell[lineEnd] else numCells
    return if (endCell > startCell) startCell to endCell else null
}

private fun paragraphSplitCells(
    text: CharSequence,
    textToCell: IntArray,
    numCells: Int,
    cells: ByteArray,
    startMarker: Boolean,
): List<Int> {
    val result = ArrayList<Int>()
    for (start in ParagraphIndent.findStarts(text)) {
        result.add(adjustedStartCell(start, textToCell, numCells, cells, startMarker))
    }
    return result
}

/** 非段落阅读（原行为）：每个换行后跳到下一段首个实字再设断点。 */
private fun newlineSplitCells(
    text: CharSequence,
    textToCell: IntArray,
    numCells: Int,
): List<Int> {
    // 跨 App 文本的 "\n \n" 等写法会在相邻两个断点间夹出纯空白碎片行，
    // 因此一次跳过整串空白，避免重复设点。
    val result = ArrayList<Int>()
    var i = 0
    while (i < text.length - 1) {
        if (text[i] == '\n') {
            var j = i + 1
            while (j < text.length
                && (text[j].isWhitespace() || text[j] == '\u200b')
            ) {
                j++
            }
            if (j >= text.length) {
                i = text.length
            } else {
                result.add(if (j < textToCell.size) textToCell[j] else numCells)
                i = j + 1
            }
        } else {
            i++
        }
    }
    return result
}

private fun findPointIndex(points: SparseIntArray, displayPosition: Int): Int {
    var index = points.indexOfKey(displayPosition)
    if (index >= 0) {
        // Exact match.
        return index
    }
    // One's complement gives index where the element would be inserted
    // in sorted order.
    index = index.inv()
    return if (index > 0) index - 1 else -1
}

private fun findLeftLimit(points: SparseIntArray, end: Int): Int {
    val index = findPointIndex(points, end)
    if (index >= 0) {
        val limit = points.keyAt(index)
        if (limit < end) {
            return limit
        }
        if (index > 0) {
            return points.keyAt(index - 1)
        }
    }
    return 0
}

private fun findRightLimit(points: SparseIntArray, start: Int, fallback: Int): Int {
    val index = findPointIndex(points, start) + 1
    if (index >= points.size()) {
        return fallback
    }
    return points.keyAt(index)
}
