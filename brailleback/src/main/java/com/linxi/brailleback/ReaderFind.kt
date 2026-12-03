/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 阅读器书内查找：输入词 → 在**明眼原文**上找 → 换成盲文流偏移 → 逐处跳转。
 * 同包扩展函数，状态字段仍留在 BrailleReaderActivity；纯查找规则见
 * search/FindHits，原文下标到格下标的反查见 search/SourceCellIndex。
 *
 * 为什么不能直接搜 mStream：翻译过的书，mStream 是盲文点位（U+2800 区），
 * 里面没有汉字，搜「春天」永远是 0 处。原文只在 mSourceText 里。
 * 盲文文件（BRF / BRL 源）没有原文，所以「更多」菜单根本不列「查找」。
 */

package com.linxi.brailleback

import com.linxi.brailleback.compose.ReaderDialog
import com.linxi.brailleback.reader.ReaderChapters
import com.linxi.brailleback.search.FindHit
import com.linxi.brailleback.search.FindHits

/** 「更多」→「查找」：只在明眼文字书上有意义，盲文文件连入口都不出现。 */
internal fun BrailleReaderActivity.showFindInput() {
    if (mStream.isEmpty()) {
        toastNoContent()
        return
    }
    if (mSourceKind != ReaderSourceKind.TEXT) return
    readerDialog = ReaderDialog.FindInput(
        getString(R.string.braille_reader_find_title),
        getString(R.string.braille_reader_find_hint),
    )
}

/**
 * 输入框确认：在原文里查，命中就换成流偏移、列出结果并直接跳到第一处。
 * 没命中时**不关输入框**，用户可以改一个词再来一次，不必重新走菜单。
 */
internal fun BrailleReaderActivity.onFindConfirmed(query: String) {
    val q = query.trim()
    if (q.isEmpty()) {
        announce(getString(R.string.braille_reader_find_empty))
        return
    }
    val result = FindHits.find(mSourceText, q)
    if (result.hits.isEmpty()) {
        announce(getString(R.string.braille_reader_find_not_found))
        return
    }
    val table = (mCellSpans as? CellPositionSource)?.takeIf { it.sourceText == mSourceText }
    val offsets = findStreamOffsets(result.hits, q, table)
    val chapters = ReaderChapters.detect(mSourceText)
    val labels = result.hits.mapIndexed { ordinal, hit ->
        findHitLabel(ordinal, result.hits.size, hit, q, chapters)
    }
    readerDialog = ReaderDialog.FindHits(
        title = getString(R.string.braille_reader_find_results_title, result.hits.size),
        labels = labels,
        offsets = offsets,
        current = 0,
    )
    // 一句话同时给出「找到几处」和第一处的位置/上下文，避免连着播报两句互相打断。
    var spoken = getString(R.string.braille_reader_find_found_detail, result.hits.size, labels[0])
    if (result.truncated) {
        spoken += "，" + getString(R.string.braille_reader_find_truncated, FindHits.MAX_HITS)
    }
    goToFindHit(0, offsets, labels, spoken)
}

/** 点列表里的某一处：原地跳过去，列表保持打开，方便接着挑。 */
internal fun BrailleReaderActivity.onFindHitPicked(which: Int) {
    val dialog = readerDialog as? ReaderDialog.FindHits ?: return
    if (which !in dialog.offsets.indices) return
    readerDialog = dialog.copy(current = which)
    goToFindHit(which, dialog.offsets, dialog.labels,
        dialog.labels.getOrElse(which) { "" })
}

/**
 * 「上一处 / 下一处」：在命中列表上连续走，不停留在列表点击。
 *
 * @param delta -1 上一处，+1 下一处；到头原地播报，不循环。
 */
internal fun BrailleReaderActivity.onFindStep(delta: Int) {
    val dialog = readerDialog as? ReaderDialog.FindHits ?: return
    if (dialog.offsets.isEmpty()) return
    val next = (dialog.current + delta).coerceIn(0, dialog.offsets.lastIndex)
    if (next == dialog.current) {
        announce(getString(
            if (delta > 0) R.string.braille_reader_find_last
            else R.string.braille_reader_find_first))
        return
    }
    readerDialog = dialog.copy(current = next)
    goToFindHit(next, dialog.offsets, dialog.labels,
        dialog.labels.getOrElse(next) { "" })
}

/**
 * 跳到第 [index] 处并播报它。
 *
 * 定位不走 [jumpToOffset]：它会把偏移回退到词首，而中文盲文流的分词之间
 * 一般没有空方，`wordStartAtOrBefore` 会一路退到段首，搜到的字就不在
 * 点显器首屏了。这里直接把阅读位置落到命中格，再交给 [showPage] 完成
 * 清屏/铺页/推点显器（与书签跳转同一套收尾，不另写一套）。
 *
 * 传 `viewportAtOffset = true` 让屏幕也从命中格铺起：showPage 默认从所在行
 * 行首铺，而点显器从 mOffset 推；命中落在行中时两边首字对不上，违反
 * 「跳完后点显器首行与屏幕首行一致」。这个开关只影响屏幕视口起点，
 * 行号（lineIndex）仍按 mPageLineStarts 从 mOffset 反查，语义不变。
 */
private fun BrailleReaderActivity.goToFindHit(
    index: Int,
    offsets: List<Int>,
    labels: List<String>,
    spoken: String,
) {
    val offset = offsets.getOrNull(index) ?: -1
    if (offset < 0) {
        announce(getString(R.string.braille_reader_find_not_ready))
        return
    }
    mOffset = offset.coerceIn(0, maxOffset())
    showPage(viewportAtOffset = true)
    announce(spoken.ifEmpty { labels.getOrNull(index).orEmpty() })
}

/**
 * 命中原文下标 → 阅读流偏移。
 *
 * 翻译流（有逐格源表且流里确有盲文点位）：原文下标 → 格下标（懒建的反查索引）
 * → 流内位置。还没翻成点位时阅读流本身就是原文（空行折叠不改变命中顺序），
 * 按同一序号取流内位置即可，不必硬套格表。
 */
private fun BrailleReaderActivity.findStreamOffsets(
    hits: List<FindHit>,
    query: String,
    table: CellPositionSource?,
): List<Int> {
    if (table != null) {
        val index = findIndexCache.of(table)
        return List(hits.size) { i ->
            val cell = index.cellForSourceChar(hits[i].charOffset)
            if (cell < 0) -1 else streamOffsetForCell(cell)
        }
    }
    // 流里已经有盲文点位却没有源表：映射不出来。宁可报「还没翻译到」，
    // 也不能把原文字下标当流偏移用——那会静默跳到完全无关的位置。
    if (mStream.any { it.code in 0x2800..0x28FF }) {
        return List(hits.size) { -1 }
    }
    // 还没翻成点位：阅读流本身就是原文（空行折叠不改变命中顺序），
    // 按同一序号取流内位置即可，不必硬套格表。
    val direct = FindHits.hits(mStream, query)
    return List(hits.size) { i ->
        direct.getOrNull(i)?.charOffset ?: hits[i].charOffset
    }
}

/** 第 [cell] 个盲文格在阅读流里的字符位置（流里还有段间换行，不是格 + 1）。 */
private fun BrailleReaderActivity.streamOffsetForCell(cell: Int): Int {
    var count = 0
    for (i in mStream.indices) {
        if (mStream[i].code in 0x2800..0x28FF) {
            if (count == cell) return i
            count++
        }
    }
    return -1
}

/**
 * 一处命中的朗读标签：「第 N 处，共 M 处，第 X 章，…前后文…」。
 *
 * 章节归属按原文里最后一个起始下标不超过命中位置的章节算；识别不到章节
 * （书里没有章节标题）就省略，不拿页号或段落号假装章节。
 */
private fun BrailleReaderActivity.findHitLabel(
    ordinal: Int,
    total: Int,
    hit: FindHit,
    query: String,
    chapters: List<ReaderChapters.Chapter>,
): String {
    val chapter = chapters.lastOrNull { it.startChar <= hit.charOffset }?.title
    val position = if (chapter != null) {
        getString(R.string.braille_reader_find_hit_chapter, ordinal + 1, total, chapter)
    } else {
        getString(R.string.braille_reader_find_hit, ordinal + 1, total)
    }
    val snippet = findSnippet(hit, query)
    return if (snippet.isEmpty()) position else "$position，$snippet"
}

/** 命中上下文：省略号表示前后还有正文，念出来能判断是不是要找的那一处。 */
private fun findSnippet(hit: FindHit, query: String): String {
    val sb = StringBuilder()
    if (hit.contextBefore.isNotEmpty()) sb.append('…').append(hit.contextBefore)
    sb.append(query)
    if (hit.contextAfter.isNotEmpty()) sb.append(hit.contextAfter).append('…')
    return sb.toString()
}
