/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 阅读器屏幕正文的纯 JVM 视图模型：按源文件类型分流——TEXT 源回显原文汉字，
 * BRF/BDO 等盲文源仍显示点字；页码、百分比、原文段位置、按行/段拆焦点都在这里
 * 算，不碰 mOffset/mPageOffsets，不影响点显器发送与导出内容。
 */

package com.linxi.brailleback

import kotlin.math.min
import kotlin.math.roundToInt

/** 屏幕正文来源类型。 */
enum class ReaderSourceKind { TEXT, BRAILLE, ASCII }

/** 一屏的屏幕视图数据；文案组装留给界面层。 */
data class ReaderPageView(
    val displayText: String,
    val focusSegments: List<String>,
    val currentUnit: Int,
    val totalUnits: Int,
    val percent: Int,
    val paragraphIndex: Int,
    val paragraphCount: Int,
    /** 与 [focusSegments] 一一对应的阅读流起始偏移；旧测试不传时为空。 */
    val focusOffsets: List<Int> = emptyList(),
    /** 与 [focusSegments] 一一对应：该段是否真的是原文段首（分页切出来的续段为 false）。 */
    val focusParagraphStarts: List<Boolean> = emptyList(),
)

/**
 * 正文列表里的一项 = 一段可聚焦文本 + 它属于第几页（0 基）。
 *
 * 正文现在是一条可以往下滚的焦点流：屏幕里摆的不止本页的段，
 * 还接着后面几页的段，焦点滑到页末会自然进到下一页的段。
 * 页号不必等翻页动作，看「当前第一段落在哪一页」就知道了。
 */
data class ReaderSegment(
    val text: String,
    val pageIndex: Int,
    /** 这一段在阅读流里的真实起始偏移；滚动/点击同步点显器就靠它。 */
    val offset: Int = 0,
    /** 这一段是不是真正的原文段首；分页切出来的续段不补段首空格。 */
    val isParagraphStart: Boolean = true,
)

object ReaderSourceModel {

    /**
     * 构建一屏视图。
     *
     * @param kind 源类型
     * @param sourceText TEXT 源的原始明文（翻译前文本）；盲文源可为空
     * @param brailleScreenText 现有盲文屏显文本（screenAt 输出），盲文源与退回点字时用
     * @param spans 逐格源区间（翻译流）；无则 null。按**盲文格序号**索引，
     *   不含段间换行格（与点位 JSON 导出共用同一份，口径不能改）
     * @param stream 当前阅读流；给出时把 [offset]（流内字符位置）换算成盲文格序号，
     *   并在段间落换行，屏显才与点显器读到的那一格对得上。无则按 [offset] 直接当格序号
     * @param offset 当前屏起点在阅读流的偏移
     * @param count 当前屏可见格数
     * @param currentUnit 0 基当前屏序号
     * @param totalUnits 总屏数
     */
    fun build(
        kind: ReaderSourceKind,
        sourceText: String,
        brailleScreenText: String,
        spans: List<CellSource>?,
        offset: Int,
        count: Int,
        currentUnit: Int,
        totalUnits: Int,
        stream: CharSequence? = null,
    ): ReaderPageView {
        val rawDisplayText = when (kind) {
            ReaderSourceKind.TEXT -> {
                // 未翻译的汉字原文流本身就是纯文本，直接按流偏移切片；
                // 走原文比例映射会在空行/换行长度不同时错位。
                if (spans == null && stream != null) {
                    val from = offset.coerceIn(0, stream.length)
                    val to = min(from + count.coerceAtLeast(1), stream.length)
                    stream.sliceOf(from, to)
                } else {
                    reconstructSource(spans, offset, count, stream)
                        ?: proportionalSlice(sourceText, offset, count)
                            .ifEmpty { brailleScreenText }
                }
            }
            ReaderSourceKind.BRAILLE,
            ReaderSourceKind.ASCII -> brailleScreenText
        }
        // TEXT 源保留 CRLF 时，逐字还原会把 \r 也送进屏幕/读屏；显示层统一去掉。
        val displayText = if (kind == ReaderSourceKind.TEXT) {
            rawDisplayText.replace("\r", "")
        } else {
            rawDisplayText
        }

        val length = when {
            sourceText.isNotEmpty() -> sourceText.length
            else -> brailleScreenText.length
        }
        val percent = percent(offset, length, currentUnit, totalUnits)
        val (paragraphIndex, paragraphCount) = paragraphAt(sourceText, offset, length)

        val segments = displayText.split('\n')
            .filter { it.isNotBlank() }
        val focus = segments.ifEmpty { listOf(displayText) }
        val offsets = focusOffsets(
            kind = kind,
            displayText = displayText,
            focusSegments = focus,
            stream = stream,
            offset = offset,
            count = count,
        )
        val paragraphStarts = focus.indices.map { i ->
            val at = offsets.getOrElse(i) { offset }
            if (stream == null || kind != ReaderSourceKind.TEXT) {
                true
            } else if (at <= 0 || at > stream.length) {
                at <= 0
            } else {
                val prev = stream[at - 1]
                prev == '\n' || prev == '\r'
            }
        }
        return ReaderPageView(
            displayText = displayText,
            focusSegments = focus,
            currentUnit = currentUnit,
            totalUnits = totalUnits,
            percent = percent,
            paragraphIndex = paragraphIndex,
            paragraphCount = paragraphCount,
            focusOffsets = offsets,
            focusParagraphStarts = paragraphStarts,
        )
    }

    /**
     * 给每个可聚焦段落找回它在阅读流里的起点：
     * - 原文纯文本流：直接按屏显文本里的换行位置加 [offset]；
     * - 翻译流/盲文流：[stream] 是按行分段的阅读流，取同一窗口内的非空行起点。
     */
    private fun focusOffsets(
        kind: ReaderSourceKind,
        displayText: String,
        focusSegments: List<String>,
        stream: CharSequence?,
        offset: Int,
        count: Int,
    ): List<Int> {
        if (focusSegments.isEmpty()) return emptyList()
        if (stream == null || kind != ReaderSourceKind.TEXT) {
            return List(focusSegments.size) { offset }
        }
        // 原文流（无跨度）的字符与屏显一一对应，换行符都算在内。
        return if (isPlainTextDisplay(displayText, stream, offset, count)) {
            plainTextFocusOffsets(displayText, focusSegments.size, offset)
        } else {
            // 翻译流：流里每行对应屏幕上一段；扫描窗口内非空行的起点。
            streamFocusOffsets(stream, focusSegments.size, offset, count)
        }
    }

    private fun plainTextFocusOffsets(
        displayText: String,
        targetSize: Int,
        offset: Int,
    ): List<Int> {
        val out = ArrayList<Int>(targetSize)
        var lineStart = 0
        var i = 0
        while (i <= displayText.length && out.size < targetSize) {
            val nl = displayText.indexOf('\n', i)
            val end = if (nl < 0) displayText.length else nl
            if (end > i && displayText.substring(i, end).isNotBlank()) {
                out.add(offset + lineStart)
            }
            if (nl < 0) break
            i = nl + 1
            lineStart = i
        }
        while (out.size < targetSize) out.add(offset)
        return out
    }

    private fun streamFocusOffsets(
        stream: CharSequence,
        targetSize: Int,
        offset: Int,
        count: Int,
    ): List<Int> {
        val out = ArrayList<Int>(targetSize)
        val from = offset.coerceIn(0, stream.length)
        val to = min(from + count.coerceAtLeast(1), stream.length)
        var i = from
        while (i <= to && out.size < targetSize) {
            var j = i
            var blank = true
            while (j < to && stream[j] != '\n') {
                if (stream[j] !in SEGMENT_BLANK_CHARS) blank = false
                j++
            }
            if (!blank && j > i) out.add(i)
            if (j >= to) break
            i = j + 1
        }
        while (out.size < targetSize) out.add(offset)
        return out
    }

    private fun isPlainTextDisplay(
        displayText: String,
        stream: CharSequence,
        offset: Int,
        count: Int,
    ): Boolean {
        val from = offset.coerceIn(0, stream.length)
        val to = min(from + count.coerceAtLeast(1), stream.length)
        val slice = stream.sliceOf(from, to)
        return slice == displayText || slice.replace("\r", "") == displayText
    }

    /**
     * 由逐格跨度还原当前屏可见的原文；无跨度或还原为空返回 null。
     *
     * 一个汉字通常占多格（声母、韵母、调号各一格），这些格的跨度指向同一个源字。
     * 早先逐格 `append`，一个字被重复它占用的格数那么多次（“国国国国国国”）；
     * 这里改为**同一个源片段只在连续格的第一格出现一次**。
     */
    private fun reconstructSource(
        spans: List<CellSource>?,
        offset: Int,
        count: Int,
        stream: CharSequence?,
    ): String? {
        if (spans == null) return null
        if (spans is CellPositionSource) {
            // 紧凑表：直接按源字符下标走，跳过的相邻字按原文补齐（见 reconstructFromTable）。
            return reconstructFromTable(
                spans, offset, count,
                if (stream != null && countBrailleCells(stream) == spans.size) stream else null)
        }
        if (stream != null && countBrailleCells(stream) == spans.size) {
            return reconstructFromStream(spans, offset, count, stream)
        }
        return reconstructByCellIndex(spans, offset, count)
    }

    /** 相邻源字被跳过的最大补齐长度；超过视为跳转（换段/换章），不硬补。 */
    private const val MAX_GAP_CHARS = 200

    private val SEGMENT_BLANK_CHARS = setOf(' ', '\t', '\r', '\u00A0', '\u2800')

    /**
     * 紧凑逐格表版还原：[stream] 非 null 时 [offset] 是流内字符位置，否则按格序号。
     *
     * 词式分割下常出现相邻两个字的多格被压到同一个源位置（位置序列 0,0,1,1,2,2…），
     * 早先只按「与上一格相同就跳过」会把后一个字整字吞掉，屏显和播报就成了
     * 「身地」「举手之劳」这种缺字的句子。这里按源字符下标单调推进：
     * 位置前进超过 1 就把中间被跳过的原字按原文补齐，位置不前进则同一字的多格只出一次。
     */
    private fun reconstructFromTable(
        table: CellPositionSource,
        offset: Int,
        count: Int,
        stream: CharSequence?,
    ): String? {
        val sourceText = table.sourceText
        var index = 0
        var streamPos = 0
        if (stream != null) {
            val start = offset.coerceIn(0, stream.length)
            // 紧凑流二分换行表即得，大书不再每翻一页都从 0 数一遍
            index = stream.cellsBefore(start)
            streamPos = start
        } else {
            index = offset.coerceIn(0, table.size)
        }
        if (index >= table.size) return null
        val sb = StringBuilder()
        var remaining = count
        var lastPos = -1
        while (remaining > 0 && index < table.size) {
            if (stream != null) {
                if (streamPos >= stream.length) break
                if (stream[streamPos] == '\n') {
                    appendLineBreak(sb, sourceText, lastPos)
                    lastPos = -1
                    streamPos++
                    continue
                }
            }
            lastPos = appendCellChar(sb, sourceText, lastPos, table.charPosAt(index))
            remaining--
            index++
            if (stream != null) streamPos++
        }
        // 末段没有收尾换行：流已到末尾且该行映射塌缩时，同样按原文补齐。
        if (collapsedAtLineEnd(stream, streamPos, lastPos, sb)) {
            appendRestOfSourceLine(sb, sourceText, lastPos + 1)
        }
        return sb.toString().ifEmpty { null }
    }

    /**
     * 换行格的收尾：先把映射塌缩时本行没取到的原字补齐，再换行。
     * 正常逐字映射时 [lastPos] 已在行尾，[appendRestOfSourceLine] 什么也不做。
     */
    private fun appendLineBreak(sb: StringBuilder, sourceText: CharSequence, lastPos: Int) {
        if (sb.isEmpty() || sb.endsWith('\n')) return
        // 表语言不匹配或表内无定义时，翻译器可能把整行标题的所有格都指回该行首字；
        // 只靠逐格取字会只剩“出/上/第/参”，所以段末按原文补齐。
        if (lastPos >= 0) appendRestOfSourceLine(sb, sourceText, lastPos + 1)
        sb.append('\n')
    }

    /**
     * 追加一格对应的源字，返回新的 [lastPos]。
     *
     * 位置前进超过 1 时把中间被跳过的原字补齐（最多 [MAX_GAP_CHARS]）；
     * 位置不动或回退视为同一源字的多格，只出一次。
     */
    private fun appendCellChar(
        sb: StringBuilder,
        sourceText: CharSequence,
        lastPos: Int,
        charPos: Int,
    ): Int {
        if (charPos < 0 || charPos >= sourceText.length) return lastPos
        when {
            lastPos < 0 -> sb.append(sourceText[charPos])
            charPos == lastPos -> Unit
            charPos > lastPos -> appendGap(sb, sourceText, lastPos, charPos)
            else -> Unit
        }
        return charPos
    }

    /** 把 [lastPos] 与 [charPos] 之间被跳过的原字补齐；跨度过大视为跳转，只取当前字。 */
    private fun appendGap(sb: StringBuilder, sourceText: CharSequence, lastPos: Int, charPos: Int) {
        if (charPos - lastPos <= MAX_GAP_CHARS) {
            sb.append(sourceText, lastPos + 1, charPos + 1)
        } else {
            sb.append(sourceText[charPos])
        }
    }

    /** 全流读完、最后一行没有收尾换行且映射塌缩时，需要补一行原文。 */
    private fun collapsedAtLineEnd(
        stream: CharSequence?,
        streamPos: Int,
        lastPos: Int,
        sb: StringBuilder,
    ): Boolean {
        if (stream == null || streamPos < stream.length || lastPos < 0) return false
        return sb.isNotEmpty() && !sb.endsWith('\n')
    }

    /**
     * 段末补齐：从 [from] 起把原文同一行剩余的字符接进 [sb]，遇到 CR/LF 停。
     *
     * 只用于逐格映射塌缩的情况；正常映射时 [from] 已指向行尾换行，函数什么也不做。
     * 这样既不重复正常行，也不会让“出版说明”只剩“出”。
     */
    private fun appendRestOfSourceLine(sb: StringBuilder, source: CharSequence, from: Int) {
        var i = from.coerceAtLeast(0)
        while (i < source.length && source[i] != '\n' && source[i] != '\r') {
            sb.append(source[i])
            i++
        }
    }

    /**
     * 跨度与阅读流逐格对齐（全流盲文格数 == 跨度数）时，沿阅读流走 [count] 格：
     * 段间换行落成屏显换行（正文才逐段可读），其余每格取对应跨度的源片段。
     */
    private fun reconstructFromStream(
        spans: List<CellSource>,
        offset: Int,
        count: Int,
        stream: CharSequence,
    ): String? {
        var index = stream.cellsBefore(offset.coerceIn(0, stream.length))
        if (index >= spans.size) return null
        val sb = StringBuilder()
        var remaining = count
        var pos = offset
        var previous: SourceSpan? = null
        while (remaining > 0 && pos < stream.length && index < spans.size) {
            val c = stream[pos]
            if (c == '\n') {
                if (sb.isNotEmpty() && !sb.endsWith('\n')) sb.append('\n')
                previous = null
            } else {
                val cell = spans[index]
                val text = cell.sourceText
                if (text != null && (previous == null || cell.span != previous)) {
                    sb.append(text)
                    previous = cell.span
                }
                remaining--
                index++
            }
            pos++
        }
        return sb.toString().ifEmpty { null }
    }

    /** 跨度与阅读流对不上时的兜底：按格序号直接取，连续同一源片段只取一次。 */
    private fun reconstructByCellIndex(
        spans: List<CellSource>,
        offset: Int,
        count: Int,
    ): String? {
        if (offset >= spans.size) return null
        val end = min(offset + count, spans.size)
        val sb = StringBuilder()
        var previous: Any? = null
        for (i in offset until end) {
            val cell = spans[i]
            val text = cell.sourceText ?: continue
            val key = cell.span ?: text
            if (sb.isNotEmpty() && key == previous) continue
            sb.append(text)
            previous = key
        }
        return sb.toString().ifEmpty { null }
    }

    private fun isBrailleCell(c: Char): Boolean = c.code in 0x2800..0x28FF

    private fun countBrailleCells(stream: CharSequence): Int = stream.countBrailleCells()

    /** 跨度不可用时按偏移比例从原文取一段兜底。 */
    private fun proportionalSlice(text: String, offset: Int, count: Int): String {
        if (text.isEmpty()) return ""
        val ratio = if (text.length == 0) 0.0 else offset.toDouble() / text.length
        val start = (ratio * text.length).toInt().coerceIn(0, text.length)
        val end = min(start + count, text.length)
        return text.substring(start, end)
    }

    private fun percent(offset: Int, length: Int, currentUnit: Int, totalUnits: Int): Int {
        if (totalUnits <= 1) return 100
        if (currentUnit == totalUnits - 1) return 100
        if (length <= 0) return 0
        return (offset.toDouble() / length * 100).roundToInt().coerceIn(0, 99)
    }

    /**
     * 段落计数缓存：同一份原文（换书/扫描件续写才换对象或长度）只数一遍换行。
     * 翻译每交一块都会重铺当前屏，旧实现 `split('\n')` 每块都把百万字原文拆成
     * 十几万个 String，主线程每两秒卡几十毫秒；这里改为无分配扫换行并缓存结果。
     */
    private class ParagraphStats(
        val text: java.lang.ref.WeakReference<String>,
        val length: Int,
        val count: Int,
    )

    @Volatile
    private var paragraphStats: ParagraphStats? = null

    private fun paragraphCount(sourceText: String): Int {
        val cached = paragraphStats
        if (cached != null && cached.length == sourceText.length &&
            cached.text.get() === sourceText) {
            return cached.count
        }
        var count = 1
        var next = sourceText.indexOf('\n')
        while (next >= 0) {
            count++
            next = sourceText.indexOf('\n', next + 1)
        }
        paragraphStats = ParagraphStats(java.lang.ref.WeakReference(sourceText), sourceText.length, count)
        return count
    }

    private fun paragraphAt(
        sourceText: String,
        offset: Int,
        length: Int,
    ): Pair<Int, Int> {
        if (sourceText.isEmpty()) return -1 to 0
        val count = paragraphCount(sourceText)
        val ratio = if (length <= 0) 0.0 else offset.toDouble() / length
        val idx = (ratio * count).toInt().coerceIn(0, count - 1)
        return idx to count
    }

    /**
     * 按中文句读切分句群：保留句末标点（。！？；!?;），不在半句处断行。
     * 供排版与焦点分段共用。
     */
    fun clauses(paragraph: String): List<String> {
        val result = ArrayList<String>()
        var buf = StringBuilder()
        for (c in paragraph) {
            buf.append(c)
            if (c in "。！？；!?;") {
                result.add(buf.toString())
                buf = StringBuilder()
            }
        }
        if (buf.isNotEmpty()) result.add(buf.toString())
        return result.ifEmpty { listOf(paragraph) }
    }
}
