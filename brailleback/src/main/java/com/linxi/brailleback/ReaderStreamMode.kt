/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 阅读流的两档存储：小书照旧用 String，大书换成紧凑结构。
 *
 * 为什么需要切档：一格在 String 里占 2 字节（UTF-16），逐格源下标在 IntArray 里
 * 占 4 字节，另加建页表/切窗口时的临时拷贝，实测约 16 字节/格。一本 2000 万字的
 * 合集（约 5200 万格）要 350MB 以上，512MB 堆也扛不住，翻译到一半就 OOM。
 * 换成 [BrailleCellStream]（一格 1 字节）+ [CompactCellSourceTable]（一格 2 位）后，
 * 同样一本书只要约 80MB，256MB 的机器也能整本翻完。
 *
 * 切档是**就地透明**的：偏移、页表、翻页、播报、进度记忆全按原偏移继续，
 * 内容一个字都不变，只是存法从 String 换成一格一字节。
 */

package com.linxi.brailleback

import android.util.Log
import kotlin.math.min

/**
 * 流长超过这么多字符就切档（非翻译整本加载的兜底阈值）。
 *
 * 取 200 万：String + IntArray 在 200 万格时约 32MB，仍在安全区；再往上
 * 就该换成 1 字节/格了。实时翻译不走这个阈值：第一块落地时就直接用紧凑结构存，
 * 免得翻到一半在主线程整本切档掉帧（实测 200 万格切档 78ms）。
 */
internal const val COMPACT_STREAM_THRESHOLD = 2_000_000

/** 搬源下标时每批的格数：一批 256KB，既不整本开数组，也不让循环松散。 */
private const val SPAN_CHUNK = 65_536

/**
 * 流够长就切到紧凑结构，返回是否切了。
 *
 * 只在内容**已经完整写进 [BrailleReaderActivity.mStream]** 之后调用：
 * 切档不改偏移、不改页表、不改格号，只换存储，所以调用方不用做任何善后。
 */
internal fun BrailleReaderActivity.compactStreamIfHuge(): Boolean {
    if (mStream is BrailleCellStream) return false
    if (mStream.length < COMPACT_STREAM_THRESHOLD) return false
    return compactCurrentStream()
}

/**
 * 把当前流就地换成紧凑结构（调用方已判定需要切档）。
 *
 * [BrailleCellStream.appendCells] 自己会识别非点位字符并置 hasForeignChars，
 * 这里不再预扫一遍整本；失败时保持原 String/原源表不动，调用方无需善后。
 */
internal fun BrailleReaderActivity.compactCurrentStream(): Boolean {
    val stream = mStream
    if (stream is BrailleCellStream) return false
    if (stream.isEmpty()) return false
    val started = System.currentTimeMillis()
    val compact = BrailleCellStream(stream.length)
    compact.appendCells(stream)
    // 兜底：校验之后还把非点位字符写进去了，就不换（宁可费内存也不能读成白板）。
    if (compact.hasForeignChars) {
        Log.i(BrailleReaderActivity.LOG_TAG,
            "compact skipped: 流里有非点位字符 len=${stream.length}")
        return false
    }
    val spans = mCellSpans
    var spanCount = -1
    val compactTable = if (spans is CellSourceTable) {
        spanCount = spans.size
        convertCellSourceTable(spans)
    } else {
        null
    }
    mStream = compact
    if (compactTable != null) mCellSpans = compactTable
    Log.i(BrailleReaderActivity.LOG_TAG,
        "stream compacted: len=${compact.length} cells=${compact.brailleCells} " +
            "spans=$spanCount elapsed=${System.currentTimeMillis() - started}ms")
    return true
}

/** 逐格源下标：原来 4 字节一格，这里按 delta 压成 2 位一格。 */
private fun convertCellSourceTable(spans: CellSourceTable): CompactCellSourceTable {
    val table = CompactCellSourceTable(spans.sourceText)
    table.reserve(spans.size)
    // 分块搬但复用同一块缓冲：既不整本造 IntArray，也不为每 256KB 反复分配。
    val buf = IntArray(min(SPAN_CHUNK, spans.size.coerceAtLeast(1)))
    var done = 0
    while (done < spans.size) {
        val n = min(buf.size, spans.size - done)
        spans.copyPositions(done, n, buf)
        table.appendAll(buf, n)
        done += n
    }
    return table
}
