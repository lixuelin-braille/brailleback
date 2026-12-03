/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 阅读流的两档存储：小书照旧用 String，大书换成紧凑结构。
 *
 * 为什么需要切档：一格在 String 里占 2 字节（UTF-16），逐格源下标在 IntArray 里
 * 占 4 字节，另加建页表/切窗口时的临时拷贝，实测约 16 字节/格。一本 2000 万字的
 * 合集（约 5200 万格）要 350MB 以上，512MB 堆也扛不住，翻译到一半就 OOM。
 * 换成 [BrailleCellStream]（一格 1 字节）+ [CompactCellSourceTable]（一格 2 位）后，
 * 同样一本书只要约 80MB，256MB 堆的机器也能整本翻完。
 *
 * 切档是**就地透明**的：偏移、页表、翻页、播报、进度记忆全按原偏移继续，
 * 内容一个字都不变，只是存法从 String 换成一格一字节。
 */

package com.linxi.brailleback

import android.util.Log
import kotlin.math.min

/**
 * 流长超过这么多字符就切档。
 *
 * 取 200 万：String + IntArray 在 200 万格时约 32MB，仍在安全区；再往上
 * 就该换成 1 字节/格了。切档本身要把整本读一遍、重建一次源下标表，
 * 放在 200 万格这一档约几十毫秒，用户感觉不到。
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
    val stream = mStream
    if (stream is BrailleCellStream) return false
    if (stream.length < COMPACT_STREAM_THRESHOLD) return false
    // 只有纯点位流（点位 + 段间换行）能压成一字节。还没翻译的原文流是汉字，
    // 压进去就只剩空方——那不是省内存，是把书读成白板。
    for (i in 0 until stream.length) {
        val c = stream[i]
        if (c != '\n' && c.code !in 0x2800..0x28FF) {
            Log.i(BrailleReaderActivity.LOG_TAG,
                "compact skipped: 流里有非点位字符 at=$i code=${c.code} len=${stream.length}")
            return false
        }
    }
    val started = System.currentTimeMillis()
    val compact = BrailleCellStream(stream.length)
    compact.appendCells(stream)
    // 兜底：校验之后还把非点位字符写进去了，就不换（宁可费内存也不能读成白板）。
    if (compact.hasForeignChars) return false
    mStream = compact
    var spanCount = -1
    val spans = mCellSpans
    if (spans is CellSourceTable) {
        spanCount = spans.size
        // 逐格源下标：原来 4 字节一格，这里按 delta 压成 2 位一格。
        // 分块搬，不整本造 IntArray（5200 万格那样要多占 200MB）。
        val table = CompactCellSourceTable(spans.sourceText)
        table.reserve(spans.size)
        var done = 0
        while (done < spans.size) {
            val n = min(SPAN_CHUNK, spans.size - done)
            val buf = IntArray(n)
            for (k in 0 until n) buf[k] = spans.charPosAt(done + k)
            table.appendAll(buf)
            done += n
        }
        mCellSpans = table
    }
    Log.i(BrailleReaderActivity.LOG_TAG,
        "stream compacted: len=${compact.length} cells=${compact.brailleCells} " +
            "spans=$spanCount elapsed=${System.currentTimeMillis() - started}ms")
    return true
}
