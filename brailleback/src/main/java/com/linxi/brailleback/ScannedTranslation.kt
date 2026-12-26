/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 扫描件的翻译缓存续用：扫描件正文由临时 txt 承载，每批 uri 都变，
 * 不能按临时 txt 存翻译缓存；统一按原 PDF uri 作 key，并记住「已翻到原文哪个前缀」。
 *
 * 重开时：
 * - 已翻前缀覆盖全文：直接铺盲文流，不重翻，继续后台续认；
 * - 只覆盖前一段（这次又新认了几页）：先铺已翻前缀，只把新增尾部送翻译，
 *   翻完再写回同一个缓存；跨批与重开都不重复翻前面的页。
 */

package com.linxi.brailleback

import android.net.Uri
import android.util.Log

/** 翻译缓存的稳定 key：扫描件用原 PDF uri，普通书仍用当前文件 uri。 */
internal fun BrailleReaderActivity.translationCacheUri(): Uri? =
    mTranslationCacheUri ?: mFileUri

/**
 * 尝试用扫描件已翻译前缀直接恢复阅读流；返回 true 表示已接管（可能还带尾部翻译），
 * 返回 false 让调用方走普通全量翻译。
 */
internal fun BrailleReaderActivity.resumeScannedTranslation(
    text: String,
    name: String?,
    uri: Uri,
    resetPosition: Boolean,
    targetOffset: Int?,
): Boolean {
    val cacheUri = mTranslationCacheUri ?: return false
    val table = translationTableName()
    // 扫描件译文不带标题排版宽度依赖，按宽度 0 这组缓存读写。
    mTranslationLayoutWidth = 0
    val prefix = ReaderTranslationCache.readScannedPrefix(this, cacheUri, table, text)
        ?: return false
    if (prefix.stored.text.isEmpty()) return false
    if (prefix.sourceLength >= text.length) {
        mSourceText = text
        mSourceKind = ReaderSourceKind.TEXT
        setBrailleStream(prefix.stored.text, name, uri, resetPosition, targetOffset,
            isTranslated = true,
            cellSpans = CellSourceTable(text, prefix.stored.cells),
            notifyLoaded = false)
        Log.d(BrailleReaderActivity.LOG_TAG,
            "scanned translate cache hit: chars=${prefix.stored.text.length}")
        enablePdfFeedAuto()
        return true
    }
    val translator = mTranslatorManager.getTranslator() ?: return false
    val base = prefix.sourceLength
    val suffix = text.substring(base)
    mSourceText = text
    mSourceKind = ReaderSourceKind.TEXT
    mTranslating = true
    mCancelTranslate = false
    mPendingRestoreOffset = targetOffset
    // 追加尾部前先撤掉旧前缀标记：中途被杀/中断时不会被当成完整前缀复用。
    ReaderTranslationCache.invalidateMarker(this, cacheUri, table)
    setBrailleStream(prefix.stored.text, name, uri, resetPosition, targetOffset,
        isTranslated = true,
        cellSpans = CellSourceTable(text, prefix.stored.cells),
        notifyLoaded = false)
    warnIfTableMismatch(suffix, translator)
    Log.d(BrailleReaderActivity.LOG_TAG,
        "scanned translate prefix reuse: base=$base suffix=${suffix.length}")
    Thread({
        translateParagraphs(suffix, translator,
            onPersist = { deltaText, deltaCells ->
                ReaderTranslationCache.append(
                    this, cacheUri, table, deltaText, shiftCells(deltaCells, base))
            },
            onChunk = { chunk ->
                runOnUiThread {
                    handleScannedSuffixChunk(chunk, base, cacheUri, table)
                }
            })
    }, "scanned-translate-tail").start()
    return true
}

/** 扫描件新增尾部的翻译块：只往流尾追；整段成功翻完才写回前缀标记。 */
private fun BrailleReaderActivity.handleScannedSuffixChunk(
    chunk: TranslatedChunk,
    base: Int,
    cacheUri: Uri,
    table: String,
) {
    if (isFinishing || isDestroyed) {
        mTranslating = false
        return
    }
    if (chunk.text.isNotEmpty()) {
        appendBrailleStream(chunk.text, shiftCells(chunk.cellPositions, base))
    }
    restorePendingOffsetIfReached()
    if (!chunk.done) return
    mTranslating = false
    val stopped = mCancelTranslate
    mCancelTranslate = false
    val completed = !stopped && chunk.failedAtParagraph == 0
    if (completed) {
        ReaderTranslationCache.markScannedPrefix(this, cacheUri, table, mSourceText)
        enablePdfFeedAuto()
    }
    Log.d(BrailleReaderActivity.LOG_TAG,
        "scanned translate tail done: completed=$completed base=$base")
}
