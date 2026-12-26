/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 扫描件「边认边读」：识别分批送正文，但默认一路认到最后一页。
 *
 * 口径：
 * - PdfOcrActivity 每批只认几页就先给正文；它把「这本 PDF 是谁、下一批从第几页起」
 *   作为 extra 交给阅读器，阅读器记成 [PdfFeed]。
 * - 正文一能读（原文模式或翻译完成）就开始后台续认，一批 6 页；
 *   原文模式直接接到阅读流尾部，翻译模式等上一批翻完再开下一批，绝不并发追加。
 * - 追加只动流尾：位置原地不动、不重翻全书，读前面的人感觉不到。
 * - 不播报进度：读屏中途插话就是打断正文；用户读到文末时自然有内容接上。
 * - 用户先滑到文末也只是把同一套续认提前触发，不会开出两路。
 */

package com.linxi.brailleback

import android.net.Uri
import android.util.Log
import com.googlecode.eyesfree.braille.translate.BrailleTranslator
import com.linxi.brailleback.compose.BookshelfController
import com.linxi.brailleback.ocr.OcrEngine
import com.linxi.brailleback.ocr.PDF_OCR_EXTRA_NEXT_PAGE
import com.linxi.brailleback.ocr.PDF_OCR_EXTRA_PAGE_STARTS
import com.linxi.brailleback.ocr.PDF_OCR_EXTRA_PDF_URI
import com.linxi.brailleback.bookshelf.BookWordCount
import com.linxi.brailleback.bookshelf.BookWordCountStore
import com.linxi.brailleback.ocr.PDF_OCR_EXTRA_TOTAL_PAGES
import com.linxi.brailleback.ocr.PdfOcrExtractor
import com.linxi.brailleback.ocr.PdfOcrPages

/** 这本书的续认断点：从 [nextPage]（0 起）接着认，到 [totalPages] 为止。 */
internal data class PdfFeed(
    val uri: Uri,
    val nextPage: Int,
    val totalPages: Int,
    val bookTitle: String? = null,
) {
    val hasMore: Boolean get() = nextPage < totalPages
}

/** 再次打开已读扫描件时，直接交给阅读器的缓存正文信息。 */
internal data class CachedPdfFeed(
    val uri: Uri,
    val title: String?,
    val totalPages: Int,
    val nextPage: Int,
    val pageStarts: IntArray,
)

/** 一次续认识几页：与 PdfOcrActivity 的首批一致，后台跑，不必等太久。 */
private const val FEED_PAGES_PER_RUN = 6

/**
 * 从启动 intent 里接住续认断点；只有扫描件自动转场才带这些 extra。
 *
 * 顺手把「这本书真正的身份」记成进度键：正文落在临时 txt 上，每批一个新 uri，
 * 按 txt 存进度等于每批都从第 1 页开始；按 PDF uri 存才能接着上次的位置读。
 */
internal fun BrailleReaderActivity.attachPdfFeedFromIntent() {
    mDocumentLayout = null
    mTranslationCacheUri = null
    // 新版正文不再写「第 N 页」行，页起点单独随 intent 传来；普通书这里清空。
    mPdfPageStarts = intent?.getIntArrayExtra(PDF_OCR_EXTRA_PAGE_STARTS) ?: IntArray(0)
    val source = intent?.getStringExtra(PDF_OCR_EXTRA_PDF_URI)?.let(Uri::parse) ?: return
    // 缺省 -1 表示「没有下一批」：全部页都已就绪时 openInReader 不带 NEXT_PAGE，
    // 若按 0 兜底会把整本从第 1 页又续认一遍。
    val next = intent?.getIntExtra(PDF_OCR_EXTRA_NEXT_PAGE, -1) ?: -1
    val total = intent?.getIntExtra(PDF_OCR_EXTRA_TOTAL_PAGES, 0) ?: 0
    mProgressKeyUri = source.toString()
    // 旧的临时 OCR 文本条目（“第 1 页”）清掉：正文以后只归原 PDF 这一条。
    BookshelfController.removeTemporaryPdfOcrEntries(this)
    // 扫描件正文只是临时 txt，翻译缓存按原 PDF uri 存才能跨批次/重开命中。
    mTranslationCacheUri = source
    if (total > 0 && next in 0 until total) {
        mPdfFeed = PdfFeed(source, next, total, PdfOcrPages.titleFromPath(source.lastPathSegment))
        Log.i(BrailleReaderActivity.LOG_TAG, "pdf feed attached: next=${next + 1}/$total")
    }
}

/**
 * 再次打开已读扫描件：不经过识别页，直接用已有缓存正文进阅读器。
 *
 * 原 PDF 同时作为进度键与翻译缓存键；断点若还没到最后一页，后台续认会在
 * [enablePdfFeedAuto] 里自动接上，界面保持安静。
 */
internal fun BrailleReaderActivity.attachCachedPdfFeed(feed: CachedPdfFeed) {
    mDocumentLayout = null
    mProgressKeyUri = feed.uri.toString()
    mTranslationCacheUri = feed.uri
    mPdfPageStarts = feed.pageStarts
    BookshelfController.removeTemporaryPdfOcrEntries(this)
    mPdfFeed = if (feed.nextPage in 0 until feed.totalPages) {
        PdfFeed(feed.uri, feed.nextPage, feed.totalPages, feed.title)
    } else {
        null
    }
    Log.i(BrailleReaderActivity.LOG_TAG,
        "pdf cache attached: next=${feed.nextPage + 1}/${feed.totalPages} pages=${feed.pageStarts.size}")
}

/** 初始正文能读了就开自动续认：默认认到最后一页，不等用户翻到底。 */
internal fun BrailleReaderActivity.enablePdfFeedAuto() {
    val feed = mPdfFeed ?: return
    if (!feed.hasMore) return
    mPdfFeedAuto = true
    pumpPdfFeed()
}

/**
 * 文末再往下：还有没认的页就接着认。返回 true 表示这次「到头」的滑动被续认接管，
 * 不要播「已到文末」。自动续认正在跑时这里什么也不加，避免开出第二路。
 */
internal fun BrailleReaderActivity.continuePdfFeed(): Boolean {
    val feed = mPdfFeed ?: return false
    if (!feed.hasMore) return false
    mPdfFeedAuto = true
    if (mPdfFeedBusy || mPdfFeedTranslating || mTranslating) {
        announce(getString(R.string.pdf_feed_still_recognizing))
        return true
    }
    pumpPdfFeed()
    return true
}

/** 空闲就再认一批；上一批的翻译还没落完就等它（翻译完成会回调再来）。 */
internal fun BrailleReaderActivity.pumpPdfFeed() {
    val feed = mPdfFeed ?: return
    if (mPdfFeedBusy || mPdfFeedTranslating || mTranslating) return
    if (!feed.hasMore) {
        mPdfFeedAuto = false
        return
    }
    mPdfFeedBusy = true
    Thread({ recognizePdfFeed(feed) }, "pdf-feed").start()
}

/** 后台认下一批：只碰缓存与 OCR，不碰界面字段。 */
private fun BrailleReaderActivity.recognizePdfFeed(feed: PdfFeed) {
    mPdfFeedThread = Thread.currentThread()
    var next = feed.nextPage
    var failure: String? = null
    val pages = ArrayList<Pair<Int, String>>()
    val engine = runCatching { OcrEngine(applicationContext) }.getOrNull()
    val extractor = runCatching { PdfOcrExtractor(applicationContext, feed.uri) }.getOrNull()
    if (engine == null || extractor == null) {
        failure = getString(R.string.pdf_ocr_open_failed, feed.uri.lastPathSegment ?: "")
    } else {
        try {
            var fresh = 0
            // 销毁 / 停止时被 interrupt：循环条件直接收尾，不再往后认。
            while (next < feed.totalPages && !Thread.currentThread().isInterrupted) {
                val cached = extractor.isCached(next)
                if (!cached && fresh >= FEED_PAGES_PER_RUN) break
                if (!cached) fresh++
                val text = runCatching { extractor.pageText(next, engine) }.getOrDefault("")
                pages += next to text
                next++
            }
        } finally {
            extractor.close()
            engine.close()
            mPdfFeedThread = null
        }
    }
    val joined = if (pages.isEmpty()) null else PdfOcrPages.joinWithPageStarts(pages, feed.bookTitle)
    runOnUiThread {
        applyPdfFeedResult(
            feed, next,
            joined?.text ?: "",
            joined?.pageStarts ?: IntArray(0),
            failure,
        )
    }
}

/** 认完一批：先在界面上把断点挪好，再决定是追加正文还是就此停下。 */
private fun BrailleReaderActivity.applyPdfFeedResult(
    feed: PdfFeed,
    next: Int,
    text: String,
    pageStarts: IntArray,
    failure: String?,
) {
    mPdfFeedBusy = false
    if (isFinishing || isDestroyed) return
    if (failure != null) {
        // 认不出来就停：别一遍遍重试把阅读拖住。用户重新打开这本书会再试。
        mPdfFeedAuto = false
        Log.w(BrailleReaderActivity.LOG_TAG, "pdf feed stopped: $failure")
        return
    }
    mPdfFeed = feed.copy(nextPage = next).takeIf { it.hasMore }
    // 老格式（正文里还有「第 N 页」行）先接住已有页起点，再追加这一批。
    if (mPdfPageStarts.isEmpty()) {
        val legacy = PdfOcrPages.pageStarts(mSourceText)
        if (legacy.isNotEmpty()) mPdfPageStarts = legacy
    }
    val sep = when {
        mSourceText.isEmpty() || text.isEmpty() -> ""
        mSourceText.endsWith("\n\n") -> ""
        mSourceText.endsWith("\n") -> "\n"
        else -> "\n\n"
    }
    if (text.isBlank()) {
        // 这一批整批没字（全空白页）：页起点已记下，断点已前进，接着认下一批。
        appendPdfPageStarts(pageStarts, mSourceText.length + sep.length)
        cacheScannedWordCountIfComplete()
        pumpPdfFeed()
        return
    }
    val delta = sep + text + "\n\n"
    val base = mSourceText.length
    val textBase = base + sep.length
    if (!mIsTranslated) {
        appendPdfRawBatch(delta, textBase, pageStarts)
        return
    }
    val translator = mTranslatorManager.getTranslator()
    if (translator == null) {
        mPdfFeedAuto = false
        Log.w(BrailleReaderActivity.LOG_TAG, "pdf feed stopped: translator not ready")
        return
    }
    // 这一批在全书原文里的起点：逐段翻译给的是「批内下标」，直接追进表会全指到书开头。
    appendPdfPageStarts(pageStarts, textBase)
    appendSourceText(delta)
    // 全部分页 OCR 完成（feed 已无后续）才按逻辑 PDF uri 缓存总字数；分批途中不写半本假数。
    cacheScannedWordCountIfComplete()
    startPdfBatchTranslation(feed, translator, delta, base)
}

/** 记录一批 OCR 页在全书原文里的起点；没有起点时什么也不做。 */
private fun BrailleReaderActivity.appendPdfPageStarts(pageStarts: IntArray, base: Int) {
    if (pageStarts.isNotEmpty()) {
        mPdfPageStarts = mPdfPageStarts +
            IntArray(pageStarts.size) { base + pageStarts[it] }
    }
}

/** 汉字书按原文直接读：新批次直接接到原文流尾部，接着认下一批。 */
private fun BrailleReaderActivity.appendPdfRawBatch(
    delta: String,
    textBase: Int,
    pageStarts: IntArray,
) {
    appendPdfPageStarts(pageStarts, textBase)
    appendSourceText(delta)
    appendPlainTextStream(delta)
    cacheScannedWordCountIfComplete()
    mAnnouncedEnd = false
    Log.i(BrailleReaderActivity.LOG_TAG,
        "pdf feed appended source: +${delta.length} total=${mSourceText.length} " +
            "next=${mPdfFeed?.nextPage}")
    pumpPdfFeed()
}

/** 后台翻译这一批并追加到盲文流；批量之间不并发追加。 */
private fun BrailleReaderActivity.startPdfBatchTranslation(
    feed: PdfFeed,
    translator: BrailleTranslator,
    delta: String,
    base: Int,
) {
    mAnnouncedEnd = false
    mCancelTranslate = false
    mPdfFeedTranslating = true
    val cacheUri = mTranslationCacheUri ?: feed.uri
    val cacheTable = translationTableName()
    // 追加这一批译文前先撤掉前缀标记：中途被杀时不会把半批当完整缓存复用。
    ReaderTranslationCache.invalidateMarker(this, cacheUri, cacheTable)
    val translateThread = Thread({
        translateParagraphs(delta, translator,
            onPersist = { deltaText, deltaCells ->
                ReaderTranslationCache.append(
                    this, cacheUri, cacheTable, deltaText, shiftCells(deltaCells, base))
            },
            onChunk = { chunk ->
                runOnUiThread {
                    onPdfTranslationChunk(chunk, base, cacheUri, cacheTable)
                }
            })
    }, "pdf-feed-translate")
    mPdfFeedTranslateThread = translateThread
    translateThread.start()
}

/** 全部分页 OCR 完成后在后台统计并按逻辑 PDF uri 缓存字数；未完成或盲文/乐谱不写。 */
private fun BrailleReaderActivity.cacheScannedWordCountIfComplete() {
    if (mPdfFeed != null) return
    val key = mProgressKeyUri ?: return
    val snapshot = mSourceText
    if (snapshot.isEmpty()) return
    Thread({
        runCatching {
            BookWordCount.count(snapshot)?.let {
                BookWordCountStore.write(applicationContext, key, it)
            }
        }
    }, "pdf-word-count").start()
}

/** 一批译文的分片回流：追加盲文流，全部落完后推进下一批。 */
private fun BrailleReaderActivity.onPdfTranslationChunk(
    chunk: TranslatedChunk,
    base: Int,
    cacheUri: Uri,
    cacheTable: String,
) {
    // 销毁 / 停止：界面已收尾，或翻译线程被 interrupt，就不再追加点位。
    val interrupted = mPdfFeedTranslateThread?.isInterrupted == true
    if (isFinishing || isDestroyed || interrupted) {
        mPdfFeedTranslating = false
        mPdfFeedTranslateThread = null
        return
    }
    if (chunk.text.isNotEmpty()) {
        appendBrailleStream(chunk.text, shiftCells(chunk.cellPositions, base))
    }
    if (chunk.done) {
        // 这一批才落完，下一批接着来：两批的流尾不能交错。
        mPdfFeedTranslating = false
        mPdfFeedTranslateThread = null
        val stopped = mCancelTranslate
        mCancelTranslate = false
        if (!stopped && chunk.failedAtParagraph == 0) {
            ReaderTranslationCache.markScannedPrefix(this, cacheUri, cacheTable, mSourceText)
        }
        pumpPdfFeed()
    }
}

/** 把一批的批内源下标抬成全书下标；-1 保留为无映射。 */
internal fun shiftCells(positions: IntArray, base: Int): IntArray {
    if (base == 0) return positions
    return IntArray(positions.size) { i ->
        val p = positions[i]
        if (p < 0) p else p + base
    }
}
