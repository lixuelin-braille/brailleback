package com.linxi.brailleback

import com.googlecode.eyesfree.braille.translate.TranslationResult
import com.linxi.brailleback.reader.ReaderTextCursor
import kotlin.math.min

private fun isRawIndentSpace(ch: Char): Boolean =
    ch == ' ' || ch == '\t' || ch == '\u3000' || ch == '\u2800' || ch == '\u00A0'

/** 原文模式切出的一屏：实际送显文字 + 正文在流里的起始偏移 + 前置段落标记长度。 */
internal data class RawScreenText(
    val text: String,
    val bodyStart: Int,
    val prefixLength: Int,
)

/** 原文模式「跳到页尾」的结果：最后一屏的起点和这一页最后一个正文字符的偏移。 */
internal data class RawPageEndTarget(
    val viewStart: Int,
    val lastSourceOffset: Int,
)

/**
 * 未翻译原文（汉字直显）模式下的屏幕切分。
 *
 * 原文流里存的是汉字，点显器上显示的是翻译后的盲文方；一个汉字通常占 2~3 方。
 * 所以「一屏 42 格」不能直接当成「走 42 个汉字」，也不能按屏幕汉字行宽来切。
 * 这里统一按「译成盲文后不超过点显器实际格数」来计算每一屏的起止。
 *
 * 段首原有空格（一个或多个、半角或全角）与段落标记合并：不管原文开头有几格
 * 空白，都只保留两个空方的段落标记，不叠成四方。
 */
internal object ReaderRawText {
    private fun lineEndAt(stream: CharSequence, start: Int): Int {
        var lineEnd = start
        while (lineEnd < stream.length &&
            stream[lineEnd] != '\n' && stream[lineEnd] != '\r'
        ) {
            lineEnd++
        }
        return lineEnd
    }

    /** 段首有段落标记时跳过原文自带的缩进空格，返回正文首字位置。 */
    private fun contentStart(
        stream: CharSequence,
        start: Int,
        lineEnd: Int,
        prefixAt: (Int) -> String,
    ): Int {
        var at = start
        if (prefixAt(start).isNotEmpty()) {
            while (at < lineEnd && isRawIndentSpace(stream[at])) at++
        }
        return at
    }

    /**
     * 从 [from] 起最多能取出多少个原文汉字，使其翻译后的格数不超过 [maxCells]。
     * 段首可按 [prefixAt] 加两个空方（并扣掉原文自带的段首缩进空格）；
     * 同一段内不会跨换行。返回 0 表示当前位置不是可读正文（如换行符）。
     */
    fun fitFrom(
        stream: CharSequence,
        from: Int,
        maxCells: Int,
        prefixAt: (Int) -> String,
        cellCount: (String) -> Int,
    ): Int {
        if (stream.isEmpty() || maxCells <= 0) return 0
        val start = from.coerceIn(0, stream.length - 1)
        if (stream[start] == '\n' || stream[start] == '\r') return 0
        val lineEnd = lineEndAt(stream, start)
        val prefix = prefixAt(start)
        val bodyStart = contentStart(stream, start, lineEnd, prefixAt)
        val maxBySlack = lineEnd - bodyStart
        if (maxBySlack <= 0) return 0
        // 每个汉字最多按 4 方粗估上限，避免长段落时反复翻译超长前缀。
        val hiLimit = min(maxBySlack, maxCells * 4)
        var lo = 1
        var hi = hiLimit
        var best = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val candidate = prefix + stream.sliceOf(bodyStart, bodyStart + mid)
            if (cellCount(candidate) <= maxCells) {
                best = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        // 极端窄屏/异常表下至少前进一个字，避免按 K3 原地不动。
        return if (best > 0) best else 1
    }

    /** K3 往前翻一屏后的新起点；跳过段间换行，落到下一段正文开头。 */
    fun nextStart(
        stream: CharSequence,
        from: Int,
        maxCells: Int,
        prefixAt: (Int) -> String,
        cellCount: (String) -> Int,
    ): Int {
        if (stream.isEmpty()) return 0
        val start = from.coerceIn(0, stream.length)
        if (start >= stream.length) return stream.length
        val lineEnd = lineEndAt(stream, start)
        val bodyStart = contentStart(stream, start, lineEnd, prefixAt)
        val count = fitFrom(stream, start, maxCells, prefixAt, cellCount)
        var next = if (count > 0) bodyStart + count else lineEnd
        next = next.coerceAtMost(stream.length)
        while (next < stream.length &&
            (stream[next] == '\n' || stream[next] == '\r')
        ) {
            next++
        }
        return next
    }

    /** K1 往回翻一屏后的新起点；结束位置对齐到 [from] 前一个非换行字符。 */
    fun previousStart(
        stream: CharSequence,
        from: Int,
        maxCells: Int,
        prefixAt: (Int) -> String,
        cellCount: (String) -> Int,
    ): Int {
        if (stream.isEmpty() || maxCells <= 0) return 0
        var end = from.coerceIn(0, stream.length)
        while (end > 0 && (stream[end - 1] == '\n' || stream[end - 1] == '\r')) end--
        if (end <= 0) return 0
        var lineStart = end
        while (lineStart > 0 &&
            stream[lineStart - 1] != '\n' && stream[lineStart - 1] != '\r'
        ) {
            lineStart--
        }
        if (prefixAt(lineStart).isNotEmpty()) {
            // 段首原有缩进不参与切屏：先看“两空格 + 全段正文”能否一屏放下。
            var contentFrom = lineStart
            while (contentFrom < end && isRawIndentSpace(stream[contentFrom])) contentFrom++
            if (contentFrom >= end) return lineStart
            val wholeParagraph = prefixAt(lineStart) + stream.sliceOf(contentFrom, end)
            if (cellCount(wholeParagraph) <= maxCells) return lineStart
        }
        // 当前行内二分找最小起点，使 [s, end) 译成盲文不超过 maxCells。
        var lo = lineStart
        var hi = end - 1
        var best = end - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val candidate = prefixAt(mid) + stream.sliceOf(mid, end)
            if (cellCount(candidate) <= maxCells) {
                best = mid
                hi = mid - 1
            } else {
                lo = mid + 1
            }
        }
        return best
    }

    /** 从 [from] 起取一屏原文（可带段首前缀），同时给出正文起点前缀长度。 */
    fun displaySlice(
        stream: CharSequence,
        from: Int,
        maxCells: Int,
        prefixAt: (Int) -> String,
        cellCount: (String) -> Int,
    ): RawScreenText? {
        if (stream.isEmpty()) return null
        val start = from.coerceIn(0, stream.length - 1)
        val lineEnd = lineEndAt(stream, start)
        val prefix = prefixAt(start)
        val bodyStart = contentStart(stream, start, lineEnd, prefixAt)
        if (bodyStart >= lineEnd) return null
        val count = fitFrom(stream, start, maxCells, prefixAt, cellCount)
        if (count <= 0) return null
        return RawScreenText(
            text = prefix + stream.sliceOf(bodyStart, bodyStart + count),
            bodyStart = bodyStart,
            prefixLength = prefix.length,
        )
    }

    /**
     * 原文行尾跳转：窗口从哪一字符开始铺，才能让本行最后内容落在本屏末尾。
     *
     * 不能照搬普通文本的「行尾减 42 个字符」：原文里一个汉字通常占 2~3 方，
     * 减 42 个字会让窗口落在离行尾还很远的地方，看起来像没跳到行尾。
     * 这里按译成盲文后的真实格数反推最后一个能放下「到行尾为止」的起点。
     */
    fun lineEndViewStart(
        stream: CharSequence,
        offset: Int,
        maxCells: Int,
        prefixAt: (Int) -> String,
        cellCount: (String) -> Int,
    ): Int {
        if (stream.isEmpty() || maxCells <= 0) return 0
        val lineStart = ReaderTextCursor.lineStart(stream, offset)
        var lineEnd = lineStart
        while (lineEnd < stream.length &&
            stream[lineEnd] != '\n' && stream[lineEnd] != '\r'
        ) {
            lineEnd++
        }
        var contentEnd = lineEnd
        while (contentEnd > lineStart && isRawIndentSpace(stream[contentEnd - 1])) {
            contentEnd--
        }
        if (contentEnd <= lineStart) return lineStart
        val prefix = prefixAt(lineStart)
        val bodyStart = contentStart(stream, lineStart, lineEnd, prefixAt)
        if (bodyStart >= contentEnd) return lineStart
        val whole = prefix + stream.sliceOf(bodyStart, contentEnd)
        if (cellCount(whole) <= maxCells) return lineStart
        // 找最靠左的起点，使 [起点, contentEnd) 这一整段仍能塞进一屏。
        var lo = bodyStart
        var hi = contentEnd - 1
        var best = contentEnd - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val candidate = prefixAt(mid) + stream.sliceOf(mid, contentEnd)
            if (cellCount(candidate) <= maxCells) {
                best = mid
                hi = mid - 1
            } else {
                lo = mid + 1
            }
        }
        return best
    }

    /** 原文模式「跳到页尾」：按实际盲文格数找出当前页最后一屏的起点和页末字符。 */
    fun pageEndTarget(
        stream: CharSequence,
        pageStart: Int,
        pageEndExclusive: Int,
        maxCells: Int,
        prefixAt: (Int) -> String,
        cellCount: (String) -> Int,
    ): RawPageEndTarget {
        if (stream.isEmpty() || maxCells <= 0) return RawPageEndTarget(0, -1)
        val start = pageStart.coerceIn(0, stream.length)
        val pageEnd = pageEndExclusive.coerceIn(start, stream.length)
        var contentEnd = pageEnd
        while (contentEnd > start && isPageTrailingBlank(stream[contentEnd - 1])) {
            contentEnd--
        }
        if (contentEnd <= start) return RawPageEndTarget(start, -1)
        // 原文一屏只能铺同一段（同一行）里的字，页尾最后一屏要落在页末字符所在的那一行。
        var lastLineStart = contentEnd - 1
        while (lastLineStart > start &&
            stream[lastLineStart - 1] != '\n' && stream[lastLineStart - 1] != '\r'
        ) {
            lastLineStart--
        }
        val lower = maxOf(start, lastLineStart)
        val prefix = prefixAt(lower)
        var bodyStart = lower
        if (prefix.isNotEmpty()) {
            while (bodyStart < contentEnd && isRawIndentSpace(stream[bodyStart])) bodyStart++
        }
        if (bodyStart >= contentEnd) return RawPageEndTarget(lower, -1)
        val whole = prefix + stream.sliceOf(bodyStart, contentEnd)
        val viewStart = if (cellCount(whole) <= maxCells) {
            lower
        } else {
            var lo = bodyStart
            var hi = contentEnd - 1
            var best = contentEnd - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val candidate = prefixAt(mid) + stream.sliceOf(mid, contentEnd)
                if (cellCount(candidate) <= maxCells) {
                    best = mid
                    hi = mid - 1
                } else {
                    lo = mid + 1
                }
            }
            best
        }
        return RawPageEndTarget(viewStart, contentEnd - 1)
    }

    private fun isPageTrailingBlank(ch: Char): Boolean =
        ch == '\n' || ch == '\r' || isRawIndentSpace(ch)

    /** 从 [from] 起取一屏原文（可带段首前缀），用于送显。 */
    fun displayText(
        stream: CharSequence,
        from: Int,
        maxCells: Int,
        prefixAt: (Int) -> String,
        cellCount: (String) -> Int,
    ): String = displaySlice(stream, from, maxCells, prefixAt, cellCount)?.text ?: ""
}

/** 原文模式下一屏的格数：连点显器时按实际格数，没连时按手机屏幕行宽。 */
internal fun BrailleReaderActivity.rawScreenCells(): Int =
    if (mConnected && mDisplayCells > 0) mDisplayCells else mCellsPerLine

/**
 * 原文流某位置是否段首；是则返回段首两个空方。
 * 段首前面可能已有原文自带的空格：往回越过这些空格再看是不是行首。
 * 这样无论原文缩进了几个空格，都只算一个段首标记，不会叠加。
 */
internal fun BrailleReaderActivity.rawIndentPrefixAt(offset: Int): String {
    // 原文模式（TEXT）固定段首两空方；这里不依赖 uiState，避免首屏还没
    // updateUiState 时缩进规则时有时无，导致首屏能放的字数和翻页对不上。
    if (mSourceKind != ReaderSourceKind.TEXT && !uiState.indentParagraphs) return ""
    if (offset < 0 || offset >= mStream.length) return ""
    val first = mStream[offset]
    if (first == '\n' || first == '\r') return ""
    var at = offset
    while (at > 0 && isRawIndentSpace(mStream[at - 1])) at--
    val atParagraphStart = at == 0 ||
        mStream[at - 1] == '\n' || mStream[at - 1] == '\r'
    return if (atParagraphStart) "  " else ""
}

/** 一段原文译成盲文后的占格数；翻译器未就绪时按经验值粗估。 */
internal fun BrailleReaderActivity.rawCellCount(text: String): Int {
    if (text.isEmpty()) return 0
    val translator = mTranslatorManager.getTranslator()
    val cells = translator?.translate(text, text.length)?.cells?.size
    if (cells != null && cells > 0) return cells
    return (text.length * BrailleReaderActivity.CELLS_PER_SOURCE_CHAR)
        .toInt().coerceAtLeast(1)
}

/** 原文一屏的本地翻译结果：点位、点显文本和流偏移都由它换算。 */
internal data class RawScreenRender(
    val slice: RawScreenText,
    val translation: TranslationResult,
)

private fun BrailleReaderActivity.rawDisplayAnchor(offset: Int): Int {
    if (mStream.isEmpty()) return 0
    var at = offset.coerceIn(0, maxOffset())
    while (at < mStream.length && (mStream[at] == '\n' || mStream[at] == '\r')) at++
    if (at < mStream.length) return at
    at = maxOffset()
    while (at > 0 && (mStream[at] == '\n' || mStream[at] == '\r')) at--
    return at
}

/** 从 [offset] 起按最后一屏盲文格数切片，返回真正要送显的原文。 */
internal fun BrailleReaderActivity.rawDisplayTextAt(
    offset: Int,
    includeIndent: Boolean = true,
): String {
    if (mStream.isEmpty()) return ""
    val start = rawDisplayAnchor(offset)
    val prefixAt: (Int) -> String = { at ->
        if (includeIndent) rawIndentPrefixAt(at) else ""
    }
    return ReaderRawText.displayText(
        mStream, start, rawScreenCells(), prefixAt, ::rawCellCount,
    )
}

/** K3 原文翻屏：落到下一屏第一个原文字，不跨段、不按 42 个字粗暴跳。 */
internal fun BrailleReaderActivity.rawNextStart(offset: Int): Int =
    ReaderRawText.nextStart(
        mStream, offset, rawScreenCells(), ::rawIndentPrefixAt, ::rawCellCount,
    )

/** K1 原文翻屏：退回上一屏起点。 */
internal fun BrailleReaderActivity.rawPreviousStart(offset: Int): Int =
    ReaderRawText.previousStart(
        mStream, offset, rawScreenCells(), ::rawIndentPrefixAt, ::rawCellCount,
    )

/** 取一屏原文的本地翻译结果；翻译器暂不可用时返回 null，由调用方回退服务送显。 */
internal fun BrailleReaderActivity.rawScreenRender(
    offset: Int,
    includeIndent: Boolean = true,
): RawScreenRender? {
    if (mStream.isEmpty()) return null
    val start = rawDisplayAnchor(offset)
    val prefixAt: (Int) -> String = { at ->
        if (includeIndent) rawIndentPrefixAt(at) else ""
    }
    val slice = ReaderRawText.displaySlice(
        mStream, start, rawScreenCells(), prefixAt, ::rawCellCount,
    ) ?: return null
    val translator = mTranslatorManager.getTranslator() ?: return null
    val translation = runCatching {
        translator.translate(slice.text, slice.text.length)
    }.getOrNull() ?: return null
    if (translation.cells.isEmpty()) return null
    return RawScreenRender(slice, translation)
}

/** 把点显器上的第 [cell] 方反查到原文流里的字符偏移。 */
internal fun BrailleReaderActivity.rawSourceOffsetForCell(
    render: RawScreenRender,
    cell: Int,
): Int {
    val map = render.translation.brailleToTextPositions
    val textIndex = if (cell in map.indices) map[cell] else 0
    val bodyIndex = (textIndex - render.slice.prefixLength).coerceAtLeast(0)
    return (render.slice.bodyStart + bodyIndex).coerceIn(0, maxOffset())
}
