/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 扫描 PDF 的「原书页码」跳转：在已识别页里找起点，再换到当前阅读流的字符位置。
 * 纯计算放在这里，ReaderBookmarks 只负责弹窗和提示。
 */

package com.linxi.brailleback

import com.linxi.brailleback.ocr.PdfOcrPages

/** 各 PDF 页正文在源文本里的起点；新版由 intent/续认带下来，旧版正文仍按「第 N 页」行兼容。 */
internal fun BrailleReaderActivity.pdfPageStarts(): IntArray =
    mPdfPageStarts.takeIf { it.isNotEmpty() } ?: PdfOcrPages.pageStarts(mSourceText)

/** 已识别的原 PDF 页数（按 OCR 页码行顺序，1 页起算）。 */
internal fun BrailleReaderActivity.pdfRecognizedPages(): Int =
    pdfPageStarts().size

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