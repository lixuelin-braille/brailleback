/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 扫描件「连起来读」：识别是分批的，但阅读不能分截。
 *
 * 口径：
 * - PdfOcrActivity 每批只认几页就先给正文；它把「这本 PDF 是谁、下一批从第几页起」
 *   作为 extra 交给阅读器，阅读器记成 [PdfFeed]。
 * - 用户读到文末再往后滑（onNeedMoreSegments 已到尽头）时，才去认下一批：
 *   不预先跑、不后台常驻，认完把新页文本追加进原文与盲文流，位置原地不动。
 * - 追加是「增量」：只翻译新这一批（translateParagraphs），再用 appendBrailleStream
 *   接到流尾；不重翻全书，长篇不会越读越慢。
 */

package com.linxi.brailleback

import android.net.Uri
import android.util.Log
import com.linxi.brailleback.ocr.OcrEngine
import com.linxi.brailleback.ocr.PDF_OCR_EXTRA_NEXT_PAGE
import com.linxi.brailleback.ocr.PDF_OCR_EXTRA_PDF_URI
import com.linxi.brailleback.ocr.PDF_OCR_EXTRA_TOTAL_PAGES
import com.linxi.brailleback.ocr.PdfOcrExtractor
import com.linxi.brailleback.ocr.PdfOcrPages

/** 这本书的续认断点：从 [nextPage]（0 起）接着认，到 [totalPages] 为止。 */
internal data class PdfFeed(
    val uri: Uri,
    val nextPage: Int,
    val totalPages: Int,
) {
    val hasMore: Boolean get() = nextPage < totalPages
}

/** 一次续认识几页：与 PdfOcrActivity 的首批一致，读到文末再等十来秒是能接受的。 */
private const val FEED_PAGES_PER_RUN = 6

/**
 * 从启动 intent 里接住续认断点；只有扫描件自动转场才带这些 extra。
 *
 * 顺手把「这本书真正的身份」记成进度键：正文落在临时 txt 上，每批一个新 uri，
 * 按 txt 存进度等于每批都从第 1 页开始；按 PDF uri 存才能接着上次的位置读。
 */
internal fun BrailleReaderActivity.attachPdfFeedFromIntent() {
    val source = intent?.getStringExtra(PDF_OCR_EXTRA_PDF_URI)?.let(Uri::parse) ?: return
    val next = intent?.getIntExtra(PDF_OCR_EXTRA_NEXT_PAGE, 0) ?: 0
    val total = intent?.getIntExtra(PDF_OCR_EXTRA_TOTAL_PAGES, 0) ?: 0
    mProgressKeyUri = source.toString()
    if (total > 0 && next < total) {
        mPdfFeed = PdfFeed(source, next, total)
        Log.i(BrailleReaderActivity.LOG_TAG, "pdf feed attached: next=${next + 1}/$total")
    }
}

/**
 * 文末再往下：接着认下一批。返回 true 表示这次「到头」的滑动被续认接管，
 * 不要播「已到文末」。
 */
internal fun BrailleReaderActivity.continuePdfFeed(): Boolean {
    val feed = mPdfFeed ?: return false
    if (mPdfFeedBusy || !feed.hasMore) return false
    if (!mIsTranslated) {
        // 原文流还没翻成盲文，追加点位没有落点；先说清楚，别让用户以为后面没内容。
        announce(getString(R.string.pdf_feed_translator_pending))
        return true
    }
    mPdfFeedBusy = true
    announce(getString(R.string.pdf_feed_working))
    Thread({ recognizePdfFeed(feed) }, "pdf-feed").start()
    return true
}

/** 后台认下一批：只碰缓存与 OCR，不碰界面字段。 */
private fun BrailleReaderActivity.recognizePdfFeed(feed: PdfFeed) {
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
            while (next < feed.totalPages) {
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
        }
    }
    val delta = if (pages.isEmpty()) "" else PdfOcrPages.join(pages) + "\n\n"
    runOnUiThread { applyPdfFeedResult(feed, next, delta, failure) }
}

/** 认完一批：先在界面上把断点挪好，再决定是追加正文还是只报一句。 */
private fun BrailleReaderActivity.applyPdfFeedResult(
    feed: PdfFeed,
    next: Int,
    delta: String,
    failure: String?,
) {
    mPdfFeedBusy = false
    if (isFinishing || isDestroyed) return
    if (failure != null) {
        announce(failure)
        return
    }
    mPdfFeed = feed.copy(nextPage = next).takeIf { it.hasMore }
    if (delta.isBlank()) {
        announce(getString(R.string.pdf_feed_empty))
        return
    }
    val translator = mTranslatorManager.getTranslator()
    if (translator == null) {
        // 翻译器没就绪：这批先不追加，断点已经前进，下次滑动会再认这批（命中缓存不重算）。
        announce(getString(R.string.pdf_feed_translator_pending))
        return
    }
    appendSourceText(delta)
    mCancelTranslate = false
    announce(getString(R.string.pdf_feed_appended, next, feed.totalPages))
    Thread({
        translateParagraphs(delta, translator,
            onPersist = { _, _ -> },
            onChunk = { chunk ->
                runOnUiThread {
                    if (!isFinishing && !isDestroyed && chunk.text.isNotEmpty()) {
                        appendBrailleStream(chunk.text, chunk.cellPositions)
                    }
                }
            })
    }, "pdf-feed-translate").start()
}
