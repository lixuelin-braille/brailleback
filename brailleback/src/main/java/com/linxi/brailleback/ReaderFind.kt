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

import com.googlecode.eyesfree.braille.display.BrailleInputEvent
import com.googlecode.eyesfree.utils.LogUtils
import com.linxi.brailleback.compose.ReaderDialog
import com.linxi.brailleback.reader.ReaderChapters
import com.linxi.brailleback.search.FindHit
import com.linxi.brailleback.search.FindHits
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 书内查找后台任务：新一次确认或关弹窗时取消上一次，过期结果不再落地。 */
private var findJob: Job? = null

/** 查找请求序号：后台结果回来时与当前序号比对，防止旧请求覆盖新结果。 */
private var findToken: Int = 0

/** 明眼文字书查找的后台计算结果：纯数据，标签/弹窗回主线程再拼。 */
private data class TextFindOutcome(
    val hits: List<FindHit>,
    val offsets: List<Int>,
    val chapters: List<ReaderChapters.Chapter>,
    val truncated: Boolean,
)

/** 点位查找的后台计算结果。 */
private data class DotFindOutcome(
    val hits: List<Int>,
    val shown: List<Int>,
    val offsets: List<Int>,
    val cells: IntArray,
    val sourceTable: CellPositionSource?,
)

/** 「更多」→「查找」：明眼文字书按汉字找，盲文文件按点位串找。 */
internal fun BrailleReaderActivity.showFindInput() {
    if (mStream.isEmpty()) {
        toastNoContent()
        return
    }
    readerDialog = if (mSourceKind == ReaderSourceKind.TEXT) {
        ReaderDialog.FindInput(
            getString(R.string.braille_reader_find_title),
            getString(R.string.braille_reader_find_hint),
        )
    } else {
        ReaderDialog.FindInput(
            getString(R.string.braille_reader_find_dot_title),
            getString(R.string.braille_reader_find_dot_hint),
            dots = true,
        )
    }
}

/** 查找框里的文字：手机软键盘和点显器键盘都往这一份状态里写。 */
internal fun BrailleReaderActivity.onFindTextChanged(text: String) {
    val dialog = readerDialog as? ReaderDialog.FindInput ?: return
    if (dialog.text == text) return
    readerDialog = dialog.copy(text = text)
}

/**
 * 查找框打开时，点显器自带键盘敲进来的点位直接拼进输入框：
 * 一格一串数字（1～6），格与格之间自动补点号；回车确认，删除键退一格。
 * 没有这种键盘的用户照旧用手机软键盘，两条路共用同一个输入框。
 *
 * @return true 表示这个按键已被查找框吃掉，不再往下当翻页/跳转处理。
 */
internal fun BrailleReaderActivity.handleFindDisplayKey(command: Int, argument: Int): Boolean {
    val dialog = readerDialog as? ReaderDialog.FindInput ?: return false
    when (command) {
        BrailleInputEvent.CMD_BRAILLE_KEY -> {
            readerDialog = dialog.copy(text = appendDotCell(dialog.text, argument))
            return true
        }
        BrailleInputEvent.CMD_KEY_DEL, BrailleInputEvent.CMD_KEY_FORWARD_DEL -> {
            readerDialog = dialog.copy(text = dropLastDotCell(dialog.text))
            return true
        }
        BrailleInputEvent.CMD_KEY_ENTER -> {
            onFindConfirmed(dialog.text)
            return true
        }
    }
    return false
}

/** 一格的点位掩码 → "134" 这样的点位串；空方（掩码 0）给一个空格。 */
private fun appendDotCell(text: String, mask: Int): String {
    if (mask == 0) return if (text.isEmpty()) " " else "$text "
    val cell = buildString {
        for (dot in 1..6) {
            if (mask and (1 shl (dot - 1)) != 0) append(dot)
        }
    }
    return if (text.isEmpty()) cell else "$text.$cell"
}

/** 退一格：小数点或空格都当分隔符，退完把末尾多余的分隔去掉。 */
private fun dropLastDotCell(text: String): String {
    var end = text.length
    while (end > 0 && text[end - 1] == ' ') end--
    var i = end
    while (i > 0 && text[i - 1] != '.' && text[i - 1] != ' ') i--
    return text.substring(0, i).trimEnd('.', ' ')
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
    val dialog = readerDialog as? ReaderDialog.FindInput
    if (dialog?.dots == true || mSourceKind != ReaderSourceKind.TEXT) {
        confirmDotFind(q)
        return
    }
    scheduleTextFind(q)
}

/**
 * 明眼文字书查找：原文扫描、偏移映射、章节检测都丢到后台，主线程只收结果上弹窗、播报。
 * 重复确认会取消上一次任务；关弹窗、退出页面或结果过期后，旧结果直接丢弃。
 */
private fun BrailleReaderActivity.scheduleTextFind(query: String) {
    findJob?.cancel()
    findToken++
    val token = findToken
    val sourceText = mSourceText
    val layout = mDocumentLayout
    val stream = mStream
    val table = (mCellSpans as? CellPositionSource)
        ?.takeIf { it.sourceText == sourceText }
    findJob = lifecycleScope.launch {
        val computed = withContext(Dispatchers.Default) {
            val result = FindHits.find(sourceText, query)
            if (result.hits.isEmpty()) {
                TextFindOutcome(emptyList(), emptyList(), emptyList(), truncated = false)
            } else {
                val offsets = findStreamOffsets(result.hits, query, table, stream)
                val chapters = ReaderChapters.detect(sourceText, layout = layout)
                TextFindOutcome(result.hits, offsets, chapters, result.truncated)
            }
        }
        withContext(Dispatchers.Main) {
            if (!findResultStillValid(token, query)) return@withContext
            applyTextFind(query, computed)
        }
    }
}

/** 后台结果回到主线程后落地：拼标签、弹结果列表、播报第一处（文案与原流程一致）。 */
private fun BrailleReaderActivity.applyTextFind(query: String, outcome: TextFindOutcome) {
    if (outcome.hits.isEmpty()) {
        announce(getString(R.string.braille_reader_find_not_found))
        return
    }
    val labels = outcome.hits.mapIndexed { ordinal, hit ->
        findHitLabel(ordinal, outcome.hits.size, hit, query, outcome.chapters)
    }
    readerDialog = ReaderDialog.FindHits(
        title = getString(R.string.braille_reader_find_results_title, outcome.hits.size),
        labels = labels,
        offsets = outcome.offsets,
        current = 0,
    )
    mFindHitsOpenedAt = SystemClock.uptimeMillis()
    // 列表一出来就先把点显器铺在第一处命中处，让人边听列表边摸这一处是不是要找的。
    previewFindHit(outcome.offsets.getOrElse(0) { -1 })
    // 一句话同时给出「找到几处」和第一处的位置/上下文，避免连着播报两句互相打断。
    var spoken = getString(R.string.braille_reader_find_found_detail, outcome.hits.size, labels[0])
    if (outcome.truncated) {
        spoken += "，" + getString(R.string.braille_reader_find_truncated, FindHits.MAX_HITS)
    }
    // 只把结果列出来，不自动跳：正文动不动，要等用户在列表里按「确定」。
    announce(spoken)
}

/** 后台结果落地前的防过期校验：任务未被新请求取代、页面未销毁、弹窗仍是本次查找输入。 */
private fun BrailleReaderActivity.findResultStillValid(token: Int, query: String): Boolean {
    if (token != findToken || isFinishing || isDestroyed) return false
    val dialog = readerDialog as? ReaderDialog.FindInput ?: return false
    return dialog.text.trim() == query
}

/**
 * 盲文流里按点位串找：解析 → **从头到尾扫整本书** → 列出每处并跳到第一处。
 * 点位串不合法（出现 0、7、8 或字母）时不关输入框，改一改还能再来。
 */
private fun BrailleReaderActivity.confirmDotFind(query: String) {
    val pattern = BrailleFileDecoder.parseDotQuery(query)
    if (pattern == null) {
        announce(getString(R.string.braille_reader_find_dot_bad))
        return
    }
    // 大文件扫一遍要点时间，先报一声，别让人以为没反应。
    announce(getString(R.string.braille_reader_find_dot_scanning))
    findJob?.cancel()
    findToken++
    val token = findToken
    val stream = mStream
    val kind = mSourceKind
    val sourceTable = (mCellSpans as? CellPositionSource)
        ?.takeIf { it.sourceText == mSourceText }
    findJob = lifecycleScope.launch {
        val computed = withContext(Dispatchers.Default) {
            val hits = BrailleFileDecoder.findDotPattern(stream, pattern)
            val shown = hits.take(ReaderFindLimits.DOT_LIST_MAX)
            val maxOffset = (stream.length - 1).coerceAtLeast(0)
            val offsets = shown.map { it.coerceIn(0, maxOffset) }
            val cells = if (kind == ReaderSourceKind.TEXT) {
                cellIndicesForOffsets(stream, offsets)
            } else {
                IntArray(offsets.size) { -1 }
            }
            DotFindOutcome(hits, shown, offsets, cells, sourceTable)
        }
        withContext(Dispatchers.Main) {
            if (!findResultStillValid(token, query)) return@withContext
            applyDotFind(computed)
        }
    }
}

/** 点位查找结果回到主线程后落地：拼标签、弹列表、铺首处预览、播报。 */
private fun BrailleReaderActivity.applyDotFind(outcome: DotFindOutcome) {
    val hits = outcome.hits
    if (hits.isEmpty()) {
        announce(getString(R.string.braille_reader_find_not_found))
        return
    }
    val shown = outcome.shown
    val offsets = outcome.offsets
    val withContext = mSourceKind == ReaderSourceKind.TEXT
    val cells = outcome.cells
    // 列表报「第几处、共几处、第几页」。
    // 只有汉字原文的书，才在后面再念一小段原文；盲文书不念——
    // 反译出来的字读屏念得又慢又不准，盲文那一段直接到点显器上摸。
    val labels = shown.mapIndexed { index, offset ->
        val head = getString(
            R.string.braille_reader_find_dot_item_page,
            index + 1, hits.size, pageOfOffset(offset) + 1)
        val tail = if (withContext && index < ReaderFindLimits.CONTEXT_ITEMS) {
            hitContextAfter(outcome.sourceTable, cells[index], offset)
        } else {
            ""
        }
        if (tail.isEmpty()) head else "$head，$tail"
    }
    readerDialog = ReaderDialog.FindHits(
        title = getString(R.string.braille_reader_find_dot_results_title, hits.size),
        labels = labels,
        offsets = offsets,
        current = 0,
    )
    mFindHitsOpenedAt = SystemClock.uptimeMillis()
    // 列表一出来，点显器就铺第一条命中处的点位：不用先跳进正文，
    // 上下移焦点时摸到的就是那一处后面的一小段盲文。
    previewFindHit(offsets[0])
    var spoken = getString(R.string.braille_reader_find_dot_results_title, hits.size)
    if (hits.size > shown.size) {
        spoken += "，" + getString(R.string.braille_reader_find_dot_list_capped, shown.size)
    }
    // 只列结果，不自动跳：让用户先听清楚、自己选中，再按「确定」进正文。
    announce(spoken + "，" + labels[0])
}

/** 点位查找列表的上限：只影响列出来的条数，不影响全书命中总数。 */
internal object ReaderFindLimits {
    const val DOT_LIST_MAX = 300
    /** 前多少条给「后面一小段」；再往后只报页号，省得算半天。 */
    const val CONTEXT_ITEMS = 80
}

/** 后面这一小段最多几个字。 */
private const val CONTEXT_CHARS = 18

/** 反译取多少格。太少定不准词，太多又拖慢。 */
private const val CONTEXT_CELLS = 10

/** 每个命中在流里是第几格（换行不算格）；顺着流走一遍，不逐条重扫。 */
private fun cellIndicesForOffsets(stream: CharSequence, offsets: List<Int>): IntArray {
    val out = IntArray(offsets.size) { -1 }
    var h = 0
    var cell = 0
    for (i in 0 until stream.length) {
        if (h < offsets.size && i == offsets[h]) {
            out[h] = cell
            h++
            if (h >= offsets.size) break
        }
        val c = stream[i]
        if (c != '\n' && c != '\r') cell++
    }
    return out
}

/**
 * 命中位置后面的一小段，用来自查「是不是这一处」。
 *
 * 翻译过的书有逐格源表，直接取原文那一段，最准；盲文文件没有原文，
 * 才拿阅读器当前的翻译表把这十格反译回来。反译不出字就只报页号。
 */
private fun BrailleReaderActivity.hitContextAfter(
    table: CellPositionSource?,
    cell: Int,
    offset: Int,
): String {
    if (table != null && cell in 0 until table.size) {
        val src = table.charPosAt(cell)
        if (src in mSourceText.indices) {
            val text = snippetFrom(mSourceText, src + 1)
            if (text.isNotEmpty()) {
                return getString(R.string.braille_reader_find_dot_after, text)
            }
        }
    }
    val cells = StringBuilder(CONTEXT_CELLS)
    var i = offset
    while (i < mStream.length && cells.length < CONTEXT_CELLS) {
        val c = mStream[i]
        i++
        if (c == '\n' || c == '\r') continue
        cells.append(c)
    }
    if (cells.isEmpty()) return ""
    val bytes = ByteArray(cells.length) { BrailleFileDecoder.toDots(cells[it]).toByte() }
    val raw = try {
        mTranslatorManager.getTranslator()?.backTranslate(bytes)
    } catch (e: IllegalStateException) {
        // 翻译器半途失效（换表/引擎重启）：这一段上下文就不念了，
        // 但一定要留痕——不然「有的格子念不出上下文」永远查不到原因。
        LogUtils.logWithTag(Log.WARN, TAG, "回译上下文失败：%s", e.toString())
        null
    } catch (e: IllegalArgumentException) {
        LogUtils.logWithTag(Log.WARN, TAG, "回译上下文参数不合法：%s", e.toString())
        null
    } ?: return ""
    val clean = raw.filter { it == ' ' || !it.isISOControl() }.trim()
    if (clean.isEmpty()) return ""
    return getString(R.string.braille_reader_find_dot_after, clean.take(CONTEXT_CHARS))
}

/** 从 [start] 起取一小段，遇换行就停，去掉开头的标点空白。 */
private fun snippetFrom(text: String, start: Int): String {
    if (start !in text.indices) return ""
    val sb = StringBuilder(CONTEXT_CHARS)
    var i = start
    while (i < text.length && sb.length < CONTEXT_CHARS) {
        val c = text[i]
        if (c == '\n' || c == '\r') break
        sb.append(c)
        i++
    }
    return sb.toString().trim().trimStart('，', '、', '。', '；', '：', '！', '？', ' ')
}

/** 日志标签：上下文回译失败只在 logcat 里可见，读屏用户听不到，所以要能事后查。 */
private const val TAG = "ReaderFind"

/** 某个流偏移落在第几页（从 0 起）；页表还没建好时给 0。 */
private fun BrailleReaderActivity.pageOfOffset(offset: Int): Int {
    if (mPageOffsets.isEmpty()) return 0
    val found = mPageOffsets.binarySearch(offset)
    val index = if (found >= 0) found else -found - 2
    return index.coerceIn(0, mPageOffsets.lastIndex)
}

/** 点列表里的某一处：原地跳过去，列表保持打开，方便接着挑。 */
/**
 * 点结果列表里的某一处：选中它并直接跳过去。
 * 读屏的「双击」就是这一下，和按「确定」效果一样；
 * 上下左右只是在条目间移焦点，不会触发这里。
 */
internal fun BrailleReaderActivity.onFindHitPicked(which: Int) {
    val dialog = readerDialog as? ReaderDialog.FindHits ?: return
    if (which !in dialog.offsets.indices) return
    if (!findHitsSettled()) return
    readerDialog = dialog.copy(current = which)
    goToFindHit(which, dialog.offsets, dialog.labels,
        dialog.labels.getOrElse(which) { "" })
}

/** 焦点移到哪一条就把它记成「当前选中」，正文不动；按确定时才跳这一条。 */
internal fun BrailleReaderActivity.onFindFocusChanged(which: Int) {
    val dialog = readerDialog as? ReaderDialog.FindHits ?: return
    if (which !in dialog.offsets.indices || which == dialog.current) return
    readerDialog = dialog.copy(current = which)
    // 只看不跳：点显器改铺这一条命中处的点位，让人先摸一段再决定要不要进去。
    previewFindHit(dialog.offsets[which])
}

/**
 * 把点显器临时铺在某个命中处（不动正文 [mOffset]）。
 *
 * 列表浏览时用：摸到的是命中那几方后面的连续盲文，和跳进正文后看到的是同一段。
 */
internal fun BrailleReaderActivity.previewFindHit(offset: Int) {
    if (offset < 0) return
    mFindPreviewAt = offset.coerceIn(0, maxOffset())
    mCursorCell = 0
    if (mConnected) sendToDisplay()
}

/** 关掉当前弹窗；若刚才在预览命中，点显器退回正文那一屏。 */
internal fun BrailleReaderActivity.closeReaderDialog() {
    // 弹窗关掉时还在跑的查找后台任务一并取消，旧结果不得再弹列表/播报。
    findJob?.cancel()
    findToken++
    // 目录章节检测若还在后台跑，一并取消，旧结果不得覆盖新界面。
    cancelTocDetect()
    val wasPreview = mFindPreviewAt >= 0
    readerDialog = null
    if (wasPreview) {
        mFindPreviewAt = -1
        if (mConnected) sendToDisplay()
    }
}

/** 结果列表刚出来的这一下不认跳转：确认查找的那声回车常会跟着重发一次。 */
private fun BrailleReaderActivity.findHitsSettled(): Boolean =
    SystemClock.uptimeMillis() - mFindHitsOpenedAt >= FIND_SETTLE_MILLIS

/** 结果列表弹出后多久之内不接受跳转（毫秒）。 */
private const val FIND_SETTLE_MILLIS = 600L

/** 结果列表里按「确定」：这时才把正文位置和光标一起落到选中的那一处。 */
internal fun BrailleReaderActivity.onFindGoPicked() {
    val dialog = readerDialog as? ReaderDialog.FindHits ?: return
    if (dialog.offsets.isEmpty()) return
    if (!findHitsSettled()) return
    val index = dialog.current.coerceIn(0, dialog.offsets.lastIndex)
    goToFindHit(index, dialog.offsets, dialog.labels,
        dialog.labels.getOrElse(index) { "" })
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
    previewFindHit(dialog.offsets[next])
    announce(dialog.labels.getOrElse(next) { "" })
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
    mRawScreenHistory.clear()
    mOffset = offset.coerceIn(0, maxOffset())
    // 进去就把结果列表收掉：留着它，点显器的翻行键会先被弹窗挡掉，
    // 正文按了没反应，看着就像卡住、抖动。
    mFindPreviewAt = -1
    readerDialog = null
    showPage(viewportAtOffset = true)
    // 命中那一方直接点亮 7、8 点：用户不用猜关键词在当前光标前面还是后面。
    pinCursorToHit()
    val base = spoken.ifEmpty { labels.getOrNull(index).orEmpty() }
    announce(getString(R.string.braille_reader_find_jumped, base))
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
    stream: CharSequence,
): List<Int> {
    if (table != null) {
        val index = findIndexCache.of(table)
        val cellOffsets = streamCellOffsets(stream)
        return List(hits.size) { i ->
            val cell = index.cellForSourceChar(hits[i].charOffset)
            if (cell < 0) -1 else cellOffsets.getOrElse(cell) { -1 }
        }
    }
    // 流里已经有盲文点位却没有源表：映射不出来。宁可报「还没翻译到」，
    // 也不能把原文字下标当流偏移用——那会静默跳到完全无关的位置。
    if (stream.any { it.code in 0x2800..0x28FF }) {
        return List(hits.size) { -1 }
    }
    // 还没翻成点位：阅读流本身就是原文（空行折叠不改变命中顺序），
    // 按同一序号取流内位置即可，不必硬套格表。
    val direct = FindHits.hits(stream, query)
    return List(hits.size) { i ->
        direct.getOrNull(i)?.charOffset ?: hits[i].charOffset
    }
}

/**
 * 一次遍历阅读流，建立「格序号 → 流内字符位置」表；命中直接查表，
 * 不再每处命中都从头数格（结果口径不变：换行/回车不计格）。
 */
private fun streamCellOffsets(stream: CharSequence): IntArray {
    val offsets = ArrayList<Int>()
    for (i in 0 until stream.length) {
        if (stream[i].code in 0x2800..0x28FF) offsets.add(i)
    }
    return offsets.toIntArray()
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
