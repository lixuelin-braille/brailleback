/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback.wrapping

import com.googlecode.eyesfree.braille.translate.TranslationResult

/**
 * 无障碍长文本的段落排版。
 *
 * 点显器没有“行”的概念：整段文字是一串连续的格，换行符在盲文表里也被
 * 定义成 0 方。这里把原文中的空行当作段边界：
 *
 * - 每个段首插入 [INDENT_CELLS] 个空白方（国标正文抬头空两方）；
 * - 段首由 [WrapStrategy] 记为强制换行点，下一段从行首开始显示。
 *
 * 只处理“至少一个空行分隔”的文本。微信读书等阅读器把整页正文放在一个
 * content-desc 里，段间用 `空格 + \n\n` 分隔；单个换行可能是排版软换行，
 * 不当成段落，避免把每个视觉行都缩进两方。
 */
object ParagraphIndent {
    /** 正文抬头空两方（GB/T 15720-2008 7.2）。 */
    const val INDENT_CELLS = 2

    /** 低于此长度不启用段落排版，避免影响按钮、菜单等短节点。 */
    const val MIN_READING_LENGTH = 80

    /** 判断这段文字是否值得按段落排版（长文本 + 至少一个空行）。 */
    fun shouldFormat(text: CharSequence?): Boolean =
        text != null && text.length >= MIN_READING_LENGTH && findStarts(text).isNotEmpty()

    /**
     * 返回每个段首在原文中的字符下标。
     *
     * 段落分隔必须是两个及以上换行（中间允许夹空格/制表符），即空行；
     * 单个换行按软换行处理。第一段不返回：分页阅读的页首可能是上一段
     * 的续行，贸然缩进会伪造段首。
     */
    fun findStarts(text: CharSequence): IntArray {
        val blank = findStarts(text, minNewlines = 2)
        // 微信读书这类整页正文以空行分段；但晨光阅读等整页文本只用单个
        // 换行分段。若全文几乎没有空行、却有很多单换行，就把单换行也当
        // 段界；含有成片空行分段的文本仍保持“单换行是软换行”的旧规则。
        if (text.length < MIN_READING_LENGTH) {
            return blank
        }
        val any = findStarts(text, minNewlines = 1)
        if (blank.isEmpty() && any.isNotEmpty()) {
            return any
        }
        if (any.size >= blank.size * 3 && any.size > blank.size) {
            return any
        }
        return blank
    }

    private fun findStarts(text: CharSequence, minNewlines: Int): IntArray {
        val starts = ArrayList<Int>()
        var i = 0
        while (i < text.length) {
            if (!isLineBreakChar(text[i])) {
                i++
                continue
            }
            var j = i
            var newlines = 0
            while (j < text.length) {
                val c = text[j]
                if (isLineBreakChar(c)) {
                    newlines++
                    // CRLF 是一次换行，不能拆成两次空行，也不能把 \r 当成段首正文。
                    if (c == '\r' && j + 1 < text.length && text[j + 1] == '\n') {
                        j++
                    }
                    j++
                } else if (isIndentSpace(c)) {
                    j++
                } else {
                    break
                }
            }
            if (newlines >= minNewlines && j < text.length) {
                starts.add(j)
            }
            i = if (j > i) j else i + 1
        }
        return starts.toIntArray()
    }

    private fun isLineBreakChar(ch: Char): Boolean =
        ch == '\n' || ch == '\r' || ch == '\u000B' || ch == '\u000C' ||
            ch == '\u0085' || ch == '\u2028' || ch == '\u2029'

    private data class IndentEdit(
        val rangeStart: Int,
        val rangeEnd: Int,
        val textStart: Int,
    )

    private fun isIndentSpace(ch: Char): Boolean =
        ch == ' ' || ch == '\t' || ch == '\u00A0' || ch == '\u3000' ||
            ch == '\u200B' || ch == '\uFEFF' || ch == '\u2060' ||
            (ch.isWhitespace() && !isLineBreakChar(ch))

    /**
     * 段落分隔用的换行符（`\n` / `\r`）在 liblouis 表里也会翻成空方。
     * 微信读书页面的段间是空行，这些换行空方要和段落标记合并，不能
     * 在段首叠加成四方。
     */
    private fun isParagraphGapChar(ch: Char): Boolean =
        isIndentSpace(ch) || ch == '\n' || ch == '\r'

    /**
     * 在每个段首整理出恰好 [INDENT_CELLS] 个空白方，并同步平移双向映射与光标。
     *
     * 段首原文可能自带空格，或前面的空行换行符会被翻成空白方：段落标记与
     * 它们合并，不管原来有几格空白都只保留两格——多了删掉、少了补齐、正好
     * 两格不动。段首首字的 `textToBraillePositions` 正好指向整理点之后，所以
     * 按该格整体处理。
     * [indentFirst] 为 true 时把下标 0 也当作段首（公众号这类“每段一个节点”
     * 的正文整块就是一段）。
     */
    fun apply(
        text: CharSequence?,
        translation: TranslationResult,
        indentFirst: Boolean = false
    ): TranslationResult {
        val starts = when {
            text == null -> IntArray(0)
            !indentFirst -> findStarts(text)
            // 整块内容就是一段正文（公众号每段一个节点）时，下标 0 也是段首。
            else -> intArrayOf(0) + findStarts(text)
        }
        if (starts.isEmpty()) {
            return translation
        }
        val cells = translation.cells
        val textToCell = translation.textToBraillePositions
        val cellToText = translation.brailleToTextPositions

        val edits = collectEdits(text, starts, cells, textToCell)
        if (edits.isEmpty()) {
            return translation
        }

        var deltaTotal = 0
        for (edit in edits) {
            deltaTotal += INDENT_CELLS - (edit.rangeEnd - edit.rangeStart)
        }
        val newCells = ByteArray(cells.size + deltaTotal)
        val newCellToText = IntArray(newCells.size)

        var pos = 0
        var out = 0
        for (edit in edits) {
            while (pos < edit.rangeStart) {
                newCells[out] = cells[pos]
                newCellToText[out] = if (pos < cellToText.size) cellToText[pos] else 0
                pos++
                out++
            }
            repeat(INDENT_CELLS) {
                newCells[out] = 0
                newCellToText[out] = edit.textStart
                out++
            }
            pos = edit.rangeEnd
        }
        while (pos < cells.size) {
            newCells[out] = cells[pos]
            newCellToText[out] = if (pos < cellToText.size) cellToText[pos] else 0
            pos++
            out++
        }

        val newTextToCell = IntArray(textToCell.size)
        for (i in textToCell.indices) {
            val old = textToCell[i]
            var shift = 0
            var result = old
            var resolved = false
            for (edit in edits) {
                if (i < edit.textStart) {
                    result = if (old in edit.rangeStart..edit.rangeEnd) {
                        edit.rangeStart + shift
                    } else {
                        old + shift
                    }
                    resolved = true
                    break
                }
                shift += INDENT_CELLS - (edit.rangeEnd - edit.rangeStart)
            }
            if (!resolved) result = old + shift
            newTextToCell[i] = result
        }

        val newCursor = normalizeCursor(translation.cursorPosition, edits)

        return TranslationResult(newCells, newTextToCell, newCellToText, newCursor)
    }

    /**
     * 每个段首把「原文自带的缩进空格 + 空行换行符翻出的空白方」整段换成恰好
     * 两格空白。微信读书的段间是空行，若只合并空格、不合并换行空方，段首就会
     * 叠成四方，像“1750年…”这种正好 40 方的日期行会被挤到下一行。换行本身仍由
     * WrapStrategy 的 split point 强制断行。
     */
    private fun collectEdits(
        text: CharSequence?,
        starts: IntArray,
        cells: ByteArray,
        textToCell: IntArray,
    ): List<IndentEdit> {
        val edits = ArrayList<IndentEdit>(starts.size)
        var lastAnchor = -1
        for (start in starts) {
            val edit = editForStart(text, start, cells, textToCell, lastAnchor) ?: continue
            // 字体/翻译映射偶尔回指，后段的锚点可能落到上一条缩进区间里。
            // 直接叠加会让 apply 的复制位置倒退，收尾时数组越界；这里只保留
            // 严格向后、且不与上一条重叠的区间，避免整页正文崩溃。
            if (edit.rangeEnd > lastAnchor) {
                val rangeStart = maxOf(edit.rangeStart, lastAnchor)
                val safeEdit = if (rangeStart == edit.rangeStart) {
                    edit
                } else {
                    edit.copy(rangeStart = rangeStart)
                }
                lastAnchor = safeEdit.rangeEnd
                edits.add(safeEdit)
            }
        }
        return edits
    }

    private fun editForStart(
        text: CharSequence?,
        start: Int,
        cells: ByteArray,
        textToCell: IntArray,
        lastAnchor: Int,
    ): IndentEdit? {
        var effectiveStart = start
        if (text != null) {
            while (effectiveStart < text.length && isIndentSpace(text[effectiveStart])) {
                effectiveStart++
            }
            if (effectiveStart >= text.length) return null
        }
        val anchor = (if (effectiveStart < textToCell.size) {
            textToCell[effectiveStart]
        } else {
            cells.size
        }).coerceIn(0, cells.size)
        if (anchor == lastAnchor) return null
        var spaceTextStart = effectiveStart
        while (spaceTextStart > 0 && text != null &&
            isParagraphGapChar(text[spaceTextStart - 1])
        ) {
            spaceTextStart--
        }
        val candidateStart = if (spaceTextStart < effectiveStart &&
            spaceTextStart < textToCell.size
        ) {
            textToCell[spaceTextStart].coerceIn(0, anchor)
        } else {
            anchor
        }
        // 合成测试里换行可能只占 0 方，此时 textToCell[换行] 会指向上一字符的
        // 实字格；只有候选区间全是空方才真的把它们合并掉。
        val rangeStart = if ((candidateStart until anchor).all { cells[it] == 0.toByte() }) {
            candidateStart
        } else {
            anchor
        }
        return IndentEdit(rangeStart, anchor, effectiveStart)
    }

    private fun normalizeCursor(oldCursor: Int, edits: List<IndentEdit>): Int {
        if (oldCursor < 0) return oldCursor
        var shift = 0
        for (edit in edits) {
            if (oldCursor < edit.rangeStart) return oldCursor + shift
            if (oldCursor <= edit.rangeEnd) {
                return if (oldCursor == edit.rangeEnd) {
                    edit.rangeStart + shift + INDENT_CELLS
                } else {
                    edit.rangeStart + shift
                }
            }
            shift += INDENT_CELLS - (edit.rangeEnd - edit.rangeStart)
        }
        return oldCursor + shift
    }
}
