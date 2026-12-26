/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 阅读器翻译辅助：增量拼接、挂起位置恢复、表语言不匹配提示与逐段翻译循环。
 * 同包扩展函数；TranslatedChunk 为本文件顶层 internal 数据类。
 */

package com.linxi.brailleback

import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import com.googlecode.eyesfree.braille.translate.BrailleTranslator
import com.googlecode.eyesfree.braille.translate.TranslationResult
import com.linxi.brailleback.wrapping.HeadingLayout

/**
 * 单本最多翻多少格的上限，按当前堆实际有多大算。
 *
 * 一格的开销分两段：前 200 万格还是「UTF-16 字符（2 字节）+ 源下标 4 字节」，
 * 过了 [COMPACT_STREAM_THRESHOLD] 就换成「点位 1 字节 + 源下标 2 位 + 换行表」，
 * 实测约 1.3 字节/格。上限按 2 字节一格算，留一倍余量：
 * 512MB 堆（largeHeap）能算到 2 亿格，2000 万字合集（约 1.04 亿格）整本装得下；
 * 256MB 堆算到 8000 万格（约 1540 万字），再长按内存截断而不是 OOM。
 */
private const val MAX_BRAILLE_CELLS = 200_000_000
private const val MIN_BRAILLE_CELLS = 2_000_000
private const val BYTES_PER_CELL = 2
private const val HEAP_RESERVE_BYTES = 96L * 1024 * 1024

/**
 * 交块缓冲的初始容量（字符）。
 *
 * 块是按时间交的（2 秒一块），单块通常几千到几万字；这里给 8 万字起步，
 * 扩容一两次就够，且**交完就换新的**，不会随全书增长。
 */
private const val BATCH_START_CAPACITY = 80_000

/** 当前进程堆能撑多少格。 */
internal fun maxBrailleCells(
    maxMemory: Long = Runtime.getRuntime().maxMemory(),
): Int {
    val byHeap = ((maxMemory - HEAP_RESERVE_BYTES) / BYTES_PER_CELL).toInt()
    return byHeap.coerceIn(MIN_BRAILLE_CELLS, MAX_BRAILLE_CELLS)
}

    /**
     * 只往末尾追加一块翻译流。
     *
     * 追加不改动原有偏移，故页表按 keepPosition 重建；屏与点显器按当前位置刷新。
     * 翻译推进属于后台追内容：列表位置保持不动，不再 resetScroll 拽回第 1 页。
     */
internal fun BrailleReaderActivity.appendBrailleStream(deltaText: String, deltaCells: IntArray) {
        val before = mStream.length
        val oldUnits = totalUnits()
        val table = mCellSpans as? CellPositionSource
        if (table != null && table.sourceText == mSourceText) {
            // 表对象不换，只往尾部追加位置：屏显按格取字依赖的正是这一个表。
            when (table) {
                is CellSourceTable -> table.appendAll(deltaCells)
                is CompactCellSourceTable -> table.appendAll(deltaCells)
            }
        } else {
            mCellSpans = CellSourceTable(mSourceText, deltaCells)
        }
        // 大书的流是紧凑流：接着往尾巴追加，不重新拼串（拼一次就是几百兆）。
        val stream = mStream
        mStream = if (stream is BrailleCellStream) {
            stream.appendCells(deltaText)
        } else {
            stream.sliceOf(0) + deltaText
        }
        // 尾部追加了内容：段落索引按流长自动失效重建即可（这里显式清一次更稳妥）。
        mParagraphIndex = null
        // 长过阀值就切紧凑结构：后面的块直接往一字节/格的流里追，不再拼 String。
        compactStreamIfHuge()
        rebuildPageOffsetsIncremental(keepPosition = true)
        // 翻译往书尾追加时，用户若停在前文，当前屏与后面两页窗口都不会变化：
        // 不必每次交块都重铺正文（省掉一次段落重建与整页重组），只轻量更新总页数。
        // 只有窗口已经贴着旧书尾，新块才可能进入视口/后续焦点窗口，这时才重铺。
        if (shouldRefreshAfterAppend(mWindowEndUnit, oldUnits)) {
            showPage(resetScroll = false)
        } else {
            refreshPageCountAfterAppend()
        }
        Log.d(BrailleReaderActivity.LOG_TAG, "append: +${deltaText.length} stream=$before->${mStream.length} " +
            "cells=${mCellSpans?.size} units=${totalUnits()} pos=$mOffset")
    }

/** 追加后是否需要重铺当前视口/窗口：窗口原本就贴着旧书尾时才需要。 */
internal fun shouldRefreshAfterAppend(windowEndUnit: Int, oldTotalUnits: Int): Boolean =
    oldTotalUnits <= 0 || windowEndUnit >= oldTotalUnits - 1

/** 追加只改变总页数、不重铺正文时的轻量状态同步。 */
internal fun BrailleReaderActivity.refreshPageCountAfterAppend() {
        val total = totalUnits()
        if (scrollState.pageCount == total && !mConnected) return
        val pageInfo = if (mConnected) {
            getString(R.string.braille_reader_page_cells,
                currentUnit() + 1, total, mDisplayCells)
        } else {
            scrollState.pageInfo
        }
        if (scrollState.pageCount == total && scrollState.pageInfo == pageInfo) return
        scrollState = scrollState.copy(pageInfo = pageInfo, pageCount = total)
    }

    /**
     * 正文往后长（扫描件续读到文末又认了新页）：原文与逐格源表同量追加。
     *
     * 必须在 [appendBrailleStream] 之前调用：那张表拿 `sourceText == mSourceText`
     * 判断「还是同一本书」，不同步追加就会退化成「只用增量重建一张表」，屏上取字全错位。
     */
internal fun BrailleReaderActivity.appendSourceText(delta: String) {
        if (delta.isEmpty()) return
        val table = mCellSpans as? CellPositionSource
        val grown = mSourceText + delta
        mSourceText = grown
        when (table) {
            is CellSourceTable ->
                if (table.sourceText.length + delta.length == grown.length) table.appendSource(delta)
            is CompactCellSourceTable ->
                if (table.sourceText.length + delta.length == grown.length) table.appendSource(delta)
            else -> Unit
        }
    }

    /**
     * 原文模式下把扫描件新认出来的正文接到阅读流尾部。
     *
     * 原文流没有盲文翻译这一步，直接追加同样的明眼文字；当前阅读位置保持在原段，
     * 只让可读范围往下长，用户接着往后滑就能读到新批次，不会被拽回页首。
     */
internal fun BrailleReaderActivity.appendPlainTextStream(delta: String) {
        val plain = BrailleFileDecoder.toPlainReadingStream(delta)
        if (plain.isEmpty()) return
        val before = mStream.length
        val stream = mStream
        mStream = if (stream is BrailleCellStream) {
            stream.appendCells(plain)
        } else {
            stream.sliceOf(0) + plain
        }
        mParagraphIndex = null
        rebuildPageOffsetsIncremental(keepPosition = true)
        showPage(resetScroll = false)
        Log.i(BrailleReaderActivity.LOG_TAG,
            "append source stream: +${plain.length} stream=$before->${mStream.length} " +
                "units=${totalUnits()} pos=$mOffset")
    }

    /**
     * 上次读到的位置可能还没翻到：记住目标偏移，等流长够了再一次性回去，
     * 免得刚开书就停在「还没翻完的部分末尾」。
     */
internal fun BrailleReaderActivity.restorePendingOffsetIfReached() {
        val target = mPendingRestoreOffset ?: return
        if (mStream.length <= target) return
        Log.d(BrailleReaderActivity.LOG_TAG, "restore pending: target=$target stream=${mStream.length}")
        mPendingRestoreOffset = null
        val resolved = resolveProgressOffset(mStream, target, savedProgressAnchor())
        mRawScreenHistory.clear()
        mOffset = resolved.coerceIn(0, maxOffset())
        rebuildPageOffsets(keepPosition = true)
        mOffset = resolved.coerceIn(0, maxOffset())
        showPage(viewportAtOffset = true)
        Log.d(BrailleReaderActivity.LOG_TAG, "restore applied: pos=$mOffset unit=${currentUnit()} units=${totalUnits()}")
        announce(getString(R.string.braille_reader_restored, currentUnit() + 1, totalUnits()))
    }

    /**
     * 内容语言与盲文表不匹配检测：中文/日文/韩文内容配非 CJK 表时，
     * liblouis 对表内无定义的字符会输出 \xNNNN/ 转义，屏幕成串乱码且
     * 无任何提示（与 S7 分词降级同款静默降级）。这里给出明确提示；
     * 是否切换盲文表属用户决策，不擅自改设置。
     */
internal fun BrailleReaderActivity.warnIfTableMismatch(text: String, translator: BrailleTranslator) {
        if (!BrailleReaderActivity.CJK_CONTENT.containsMatchIn(text)) return
        val tableLang = translator.tableInfo?.locale?.language
        if (tableLang in BrailleReaderActivity.CJK_TABLE_LANGUAGES) return
        Toast.makeText(this,
            getString(R.string.braille_reader_table_mismatch,
                translator.tableInfo?.locale?.displayLanguage ?: "?"),
            Toast.LENGTH_LONG).show()
        Log.w(BrailleReaderActivity.LOG_TAG, "表不匹配：CJK 内容配 $tableLang 表，翻译可能输出转义乱码")
    }

    /**
     * 逐段翻译：明眼文本按段（\n 分隔）翻译成盲文点位，段间保留换行
     * （阅读流里段落边界仍在，点显器上体现为段间空方）。逐段调用
     * 而非整本一次，避免一次跨进程 AIDL 传输/翻译超大文本。
     */
    /**
     * 逐段翻译，同时按翻译结果的 brailleToTextPositions 生成逐格源区间。
     * 返回盲文阅读流与格级跨度列表；任一整段翻译失败返回 null。
     */
    /**
     * 一块翻译成果（**增量**，只含上次之后新翻的部分）。[done] 为 true 表示整本翻完
     * （或因失败停下），[failedAtParagraph] 为 0 表示没失败。
     * [text] 为空表示「这一块没有新内容，只是状态」。
     */
internal data class TranslatedChunk(
        val text: String,
        val cellPositions: IntArray,
        val done: Boolean,
        val failedAtParagraph: Int,
        val paragraphs: Int,
        /** 撞上单本格数上限而停下：不是翻译失败，得说「书太长」而不是「第 N 段坏了」。 */
        val overflowed: Boolean = false,
    )

    /**
     * 中文正文每个段落的第一行开头空两方（GB/T 15720-2008 7.2）。
     * 原文若已经靠空格转出了空方，或者空格比较多转出超过两方，都统一收成
     * 两方段落标记，避免叠成四方；只有全空白段才原样返回。
     */
    internal fun indentTranslatedParagraph(
        translated: String,
        indentCells: Int = PARAGRAPH_INDENT_CELLS
    ): String {
        if (translated.isEmpty() || indentCells <= 0) return translated
        var leading = 0
        while (leading < translated.length && translated[leading] == '\u2800') leading++
        if (leading >= translated.length) return translated
        return "\u2800".repeat(indentCells) + translated.substring(leading)
    }

    internal const val PARAGRAPH_INDENT_CELLS = 2

    /**
     * 逐段翻译，边翻边交块：每满 [BrailleReaderActivity.PUBLISH_INTERVAL_MS] 毫秒（或第一块攒够
     * [BrailleReaderActivity.FIRST_PUBLISH_CHARS] 字）就把当前成果交出去上屏，用户在后台翻译还在跑时
     * 就能开始读；收尾再交最后一块。
     *
     * 段落起点记在全书坐标系里，跨段不串位；逐格源下标进 int 缓冲，
     * 不用 List<CellSource>（378 万格逐格建对象会把 256MB 堆吃穿）。
     * 某段翻译失败时不再整本回退，而是把已经翻好的部分交出去并说明停在哪。
     *
     * 缓冲区**交完就清**：以前把整本攒在一个 StringBuilder + 一个大 int 缓冲里，
     * 交块只是「换了个下标」，2000 万字的合集光这两块就要 300MB，翻到一半必 OOM。
     * 现在每交一块就换新的缓冲，工作内存只跟「一块有多长」有关（2 秒量级），与全书多长无关。
     */
internal fun BrailleReaderActivity.translateParagraphs(
        text: String,
        translator: BrailleTranslator,
        onPersist: (String, IntArray) -> Unit,
        onChunk: (TranslatedChunk) -> Unit,
        documentLayout: DocumentLayout? = null,
        layoutWidth: Int = 0,
    ) {
        val startedAt = System.currentTimeMillis()
        val cellLimit = maxBrailleCells()
        Log.i(BrailleReaderActivity.LOG_TAG,
            "translate start: chars=${text.length} cellLimit=$cellLimit " +
                "maxHeap=${Runtime.getRuntime().maxMemory() / 1024 / 1024}MB")
        var index = 0
        /** 当前段首在**全书**坐标系里的字符下标：段落位置要跨段累加，不能只看段内。 */
        var paragraphStart = 0
        var invalidCells = 0
        var failedAt = 0
        var overflowed = false
        // 已交出去的总格数（上限判断看它 + 当前块），以及当前这一块的缓冲。
        var publishedCells = 0
        var batch = StringBuilder(BATCH_START_CAPACITY)
        var batchPositions = IntPositionBuffer(BATCH_START_CAPACITY)
        var lastPublishAt = SystemClock.uptimeMillis()

        fun publish(done: Boolean) {
            if (batch.isEmpty() && !done) return
            // 交出去的必须是**增量**：UI 侧只往流末尾追，整段重复交会翻倍铺流。
            val delta = batch.toString()
            val deltaCells = batchPositions.toIntArray()
            // 交完立刻换缓冲：旧的那块由 GC 收走，工作内存不随全书增长。
            batch = StringBuilder(BATCH_START_CAPACITY)
            batchPositions = IntPositionBuffer(BATCH_START_CAPACITY)
            publishedCells += delta.length
            lastPublishAt = SystemClock.uptimeMillis()
            // 先落盘再上屏：写盘顺序与 append 顺序一致，中途被杀也只丢最后一块。
            onPersist(delta, deltaCells)
            onChunk(TranslatedChunk(
                text = delta,
                cellPositions = deltaCells,
                done = done,
                failedAtParagraph = failedAt,
                paragraphs = index,
                overflowed = overflowed,
            ))
        }

        try {
            // 逐行扫描，不做 split：2000 万字的合集有二十万段，split 一次要建
            // 二十万个 String + 一个大数组，白白多出几十兆峰值。
            var lineStart = 0
            while (lineStart <= text.length) {
                // 用户点了「停止翻译」：保留已经翻好并落盘的部分，直接结束。
                if (mCancelTranslate) break
                val lineEnd = text.indexOf('\n', lineStart).let { if (it < 0) text.length else it }
                val paragraph = text.substring(lineStart, lineEnd)
                lineStart = lineEnd + 1
                if (paragraph.isBlank()) {
                    batch.append('\n')
                    paragraphStart += paragraph.length + 1
                    continue
                }
                index++
                val res = translateWithRetries(translator, paragraph, index)
                if (res == null) {
                    failedAt = index
                    break
                }
invalidCells += appendTranslatedParagraph(
                    res, paragraph, paragraphStart, batch, batchPositions,
                    documentLayout, layoutWidth)
                paragraphStart += paragraph.length + 1
                // 单本格数上限：整部合集（几百万字）翻出来的点位流能到上千万格，
                // 流 + 逐格源下标会把 200MB 堆吃穿。到线就停，已翻的照样能读。
                if (publishedCells + batch.length >= cellLimit) {
                    overflowed = true
                    if (failedAt == 0) failedAt = index
                    Log.w(BrailleReaderActivity.LOG_TAG,
                        "translate overflow: cells=${publishedCells + batch.length} atParagraph=$index")
                    break
                }
                val sincePublish = SystemClock.uptimeMillis() - lastPublishAt
                // 一次至少交够 BrailleReaderActivity.MIN_PUBLISH_CHARS，别把一段话当一页先推上去：
                // 冷启动等分词器的那几秒会把「2 秒交一块」的时钟提前打满。
                if (shouldPublish(batch.length, publishedCells, sincePublish)) {
                    publish(false)
                }
            }
        } catch (t: Throwable) {
            // 包括 OutOfMemoryError：别让翻译线程把进程带走，已翻好的部分照样交出去。
            Log.w(BrailleReaderActivity.LOG_TAG, "翻译中断: ${t.message}")
            if (failedAt == 0) failedAt = index + 1
        }

        Log.d(BrailleReaderActivity.LOG_TAG, "translate end: paragraphs=$index cells=${publishedCells + batch.length} " +
            "invalidCells=$invalidCells failedAt=$failedAt " +
            "elapsed=${System.currentTimeMillis() - startedAt}ms")
        publish(true)
    }

/** 一次至少交够 MIN_PUBLISH_CHARS；首块看 FIRST_PUBLISH_CHARS，其余看间隔。 */
private fun shouldPublish(batchLength: Int, publishedCells: Int, sincePublish: Long): Boolean =
    batchLength >= BrailleReaderActivity.MIN_PUBLISH_CHARS &&
        ((publishedCells == 0 && batchLength >= BrailleReaderActivity.FIRST_PUBLISH_CHARS) ||
            sincePublish >= BrailleReaderActivity.PUBLISH_INTERVAL_MS)

/** 翻译单段并保留原有重试口径；失败返回 null，由调用方记录停在第几段。 */
private fun translateWithRetries(
    translator: BrailleTranslator,
    paragraph: String,
    index: Int,
): TranslationResult? {
    val startedAt = System.currentTimeMillis()
    var res = translator.translate(paragraph, -1, false)
    var attempt = 1
    while (res == null && attempt < BrailleReaderActivity.TRANSLATE_ATTEMPTS) {
        Log.w(BrailleReaderActivity.LOG_TAG,
            "translate retry #$attempt at paragraph #$index len=${paragraph.length}")
        SystemClock.sleep(BrailleReaderActivity.TRANSLATE_RETRY_DELAY_MS)
        res = translator.translate(paragraph, -1, false)
        attempt++
    }
    if (res == null) {
        Log.w(BrailleReaderActivity.LOG_TAG,
            "translate null at paragraph #$index len=${paragraph.length} " +
                "elapsed=${System.currentTimeMillis() - startedAt}ms")
    }
    return res
}

/**
 * 把单段译文按标题层级排版后追加到当前块，并逐格回挂源字符下标。
 * 返回无映射格数（空白补位等），供收尾日志统计。
 */
private fun appendTranslatedParagraph(
    res: TranslationResult,
    paragraph: String,
    paragraphStart: Int,
    batch: StringBuilder,
    batchPositions: IntPositionBuffer,
    documentLayout: DocumentLayout?,
    layoutWidth: Int,
): Int {
    val headingLevel = documentLayout?.headingLevelAt(paragraphStart)
    val styled = if (headingLevel != null && layoutWidth > 0) {
        HeadingLayout.layout(res, layoutWidth, headingLevel)
    } else {
        res
    }
    val cells = styled.cells
    val toText = styled.brailleToTextPositions
    val translated = BrailleFileDecoder.cellsToUnicodeText(cells)
    var leadingBlank = 0
    while (leadingBlank < translated.length && translated[leadingBlank] == '\u2800') {
        leadingBlank++
    }
    val allBlank = leadingBlank >= translated.length
    val formatted = indentTranslatedParagraph(translated)
    // 段首统一成两格空方：这两格没有对应原文，记 -1；原文自带的段首空格格
    // 已经被合并掉，不再参与位置映射，否则屏显/查找会错位。
    var invalid = 0
    if (!allBlank) {
        repeat(PARAGRAPH_INDENT_CELLS) {
            batchPositions.add(-1)
            invalid++
        }
    }
    val firstMappedCell = if (allBlank) 0 else leadingBlank.coerceAtMost(cells.size)
    batch.append(formatted).append('\n')
    // 每格回挂到源字符：位置数组比格数短时缺的格按无映射补 -1，宁缺不串。
    for (cell in firstMappedCell until cells.size) {
        val pos = if (cell < toText.size) toText[cell] else -1
        val mapped = if (pos in paragraph.indices) paragraphStart + pos else -1
        if (mapped < 0) invalid++
        batchPositions.add(mapped)
    }
    return invalid
}

