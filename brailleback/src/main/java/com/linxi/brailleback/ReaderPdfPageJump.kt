/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 扫描 PDF 的「原书页码」跳转：在已识别页里找起点，再换到当前阅读流的字符位置。
 * 纯计算放在这里，ReaderBookmarks 只负责弹窗和提示。
 */

package com.linxi.brailleback

import android.widget.Toast
import com.linxi.brailleback.ocr.PdfOcrPages

/** 各 PDF 页正文在源文本里的起点；新版由 intent/续认带下来，旧版正文仍按「第 N 页」行兼容。 */
internal fun BrailleReaderActivity.pdfPageStarts(): IntArray =
    mPdfPageStarts.takeIf { it.isNotEmpty() } ?: PdfOcrPages.pageStarts(mSourceText)

/** 已识别的原 PDF 页数（按 OCR 页码行顺序，1 页起算）。 */
internal fun BrailleReaderActivity.pdfRecognizedPages(): Int =
    pdfPageStarts().size

/** 这本书原 PDF 一共多少页：识别完以后 feed 会清空，所以要和已识别页取大值。 */
internal fun BrailleReaderActivity.pdfTotalPages(): Int =
    pdfTotalPageCount(pdfRecognizedPages(), mPdfFeed?.totalPages ?: 0)

/** 扫描 PDF 的页码滑块、读屏调节和跳页框统一按原 PDF 页算，普通书仍按屏页。 */
internal fun BrailleReaderActivity.usesPdfPageNumbers(): Boolean =
    mProgressKeyUri != null && pdfPageStarts().isNotEmpty()

internal fun pdfTotalPageCount(recognized: Int, feedTotal: Int): Int =
    maxOf(recognized, feedTotal).coerceAtLeast(1)

/** 原 PDF 页起点表里，[sourceOffset] 落在第几页（1 起）。 */
internal fun pdfPageAtSourceOffset(starts: IntArray, sourceOffset: Int): Int {
    if (starts.isEmpty()) return 1
    var lo = 0
    var hi = starts.lastIndex
    var answer = 0
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (starts[mid] <= sourceOffset) {
            answer = mid
            lo = mid + 1
        } else {
            hi = mid - 1
        }
    }
    return answer + 1
}

/** 原文阅读流只统一换行符；把流下标换回源文本下标，\r\n 才会对得上页起点。 */
internal fun plainStreamOffsetToSource(source: CharSequence, streamOffset: Int): Int {
    if (streamOffset <= 0 || source.isEmpty()) return 0
    var i = 0
    var consumed = 0
    while (i < source.length && consumed < streamOffset) {
        if (source[i] == '\r') {
            i += if (i + 1 < source.length && source[i + 1] == '\n') 2 else 1
        } else {
            i++
        }
        consumed++
    }
    return i.coerceAtMost(source.length)
}

/** 当前阅读位置落在原 PDF 第几页（1 起）。 */
internal fun BrailleReaderActivity.currentPdfPageNumber(): Int {
    val starts = pdfPageStarts()
    if (starts.isEmpty()) return 1
    val sourceOffset = currentSourceOffsetForPdfPage()
    return pdfPageAtSourceOffset(starts, sourceOffset).coerceIn(1, pdfTotalPages())
}

private fun BrailleReaderActivity.currentSourceOffsetForPdfPage(): Int {
    if (!mIsTranslated) {
        return if (mSourceText.indexOf('\r') < 0) {
            mOffset.coerceIn(0, mSourceText.length)
        } else {
            plainStreamOffsetToSource(mSourceText, mOffset)
        }
    }
    val table = mCellSpans as? CellPositionSource ?: return 0
    val cell = mStream.cellsBefore(mOffset).coerceAtLeast(0)
    val pos = table.charPosAt(cell).let { if (it >= 0) it else table.charPosAt(cell - 1) }
    return pos.coerceIn(0, mSourceText.length)
}

/**
 * 页码滑块拖动/读屏上下调时的落点：扫描 PDF 按原 PDF 页跳；
 * 普通书仍按阅读器屏页跳。
 */
internal fun BrailleReaderActivity.onPageScrubberSeek(index: Int) {
    if (!usesPdfPageNumbers()) {
        gotoUnit(index)
        return
    }
    val page = index + 1
    val recognized = pdfRecognizedPages()
    when {
        page in 1..recognized -> if (!jumpToPdfPage(page)) {
            toastPdfPageBlockedThrottled(R.string.pdf_page_translation_pending)
        }
        page > recognized -> toastPdfPageBlockedThrottled(
            R.string.pdf_page_not_recognized, recognized)
    }
}

/** 拖页经过还没识别的区域时只提示一次，避免手指没松就连续弹提示。 */
internal fun BrailleReaderActivity.toastPdfPageBlockedThrottled(resId: Int, vararg args: Any) {
    val now = android.os.SystemClock.elapsedRealtime()
    if (now - mLastPdfPageBlockedAt < 1500L) return
    mLastPdfPageBlockedAt = now
    Toast.makeText(this, getString(resId, *args), Toast.LENGTH_SHORT).show()
}

/**
 * 跳到原 PDF 第 [page] 页（1 起）；页未识别或还没翻到这一段时返回 false。
 *
 * 原文模式直接按当前字符位置落；已翻成盲文后用逐格源表把「第 N 页」的源下标
 * 换成对应盲文格，再由 [jumpToOffset] 落到词首。
 */
internal fun BrailleReaderActivity.jumpToPdfPage(page: Int): Boolean {
    val starts = pdfPageStarts()
    if (page !in 1..starts.size) return false
    val target = streamOffsetForPdfPage(starts[page - 1]) ?: return false
    jumpToOffset(target)
    return true
}

/** 源文字下标 → 当前阅读流下标；翻译后还没有对应格时返回 null。 */
private fun BrailleReaderActivity.streamOffsetForPdfPage(sourceOffset: Int): Int? {
    val table = mCellSpans as? CellPositionSource
    if (table != null && mIsTranslated) {
        val cell = findIndexCache.of(table).cellForSourceChar(sourceOffset)
        if (cell < 0) return null
        var seen = -1
        for (i in 0 until mStream.length) {
            if (mStream[i].code in 0x2800..0x28FF) {
                seen++
                if (seen == cell) return i
            }
        }
        return null
    }
    if (!mIsTranslated) {
        val prefix = mSourceText.substring(0, sourceOffset.coerceIn(0, mSourceText.length))
        return BrailleFileDecoder.toPlainReadingStream(prefix).length.coerceIn(0, maxOffset())
    }
    return null
}
