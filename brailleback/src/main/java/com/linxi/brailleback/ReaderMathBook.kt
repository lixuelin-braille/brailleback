/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 题目文档在**书籍阅读**里打开：抽取文字 → 整篇出盲文 → 当一本普通书交给阅读器。
 *
 * 为什么不在数学页自己排版：翻页、目录、进度、书签、点显器方数适配、连续滚屏都在
 * 阅读器里，数学页再实现一遍必然两套规则打架。这里只做「内容源」这一件事。
 *
 * 屏幕显示原文（一道题一行），点显器只吃盲文；一行就是一个块（见 MathBookSource），
 * 两边不按字符对齐，翻页与行进度因此不受盲文格数影响。
 */

package com.linxi.brailleback

import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.linxi.brailleback.bookshelf.BookKind
import com.linxi.brailleback.compose.BookshelfController
import com.linxi.brailleback.math.AndroidChineseBrailleProvider
import com.linxi.brailleback.math.ImportOutcome
import com.linxi.brailleback.math.MathBookSource
import com.linxi.brailleback.math.MathFileImport
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 把一份题目文档（.docx/.epub/.html/.md/.txt）当书打开。
 *
 * @param uri 打开来源；用于最近打开与按书存进度
 */
internal fun BrailleReaderActivity.openMathDocument(uri: Uri) {
    val title = displayNameOf(uri) ?: uri.lastPathSegment ?: "题目"
    lifecycleScope.launch {
        val outcome = withContext(Dispatchers.IO) {
            runCatching {
                val extracted = extractForMath(uri, title)
                val provider = AndroidChineseBrailleProvider(applicationContext)
                val book = try {
                    MathBookSource.build(extracted.text, provider, dotsPerCell = 6)
                } finally {
                    provider.close()
                }
                book to extracted.formulaFallbacks
            }
        }
        outcome.onSuccess { (book, formulaFallbacks) ->
            if (book.brailleText.isBlank()) {
                Toast.makeText(
                    this@openMathDocument,
                    getString(R.string.math_bs_document_empty),
                    Toast.LENGTH_LONG,
                ).show()
                return@onSuccess
            }
            // 屏幕这一侧按「文本源」走：显示原文，翻译结果只推进点显器。
            mSourceKind = ReaderSourceKind.TEXT
            mSourceText = book.sourceText
            mMathBook = true
            setReaderTitle(title)
            setBrailleStream(
                brailleText = book.brailleText,
                name = title,
                uri = uri,
                resetPosition = true,
                isTranslated = true,
                cellSpans = CellSourceTable(book.sourceText, book.cellPositions),
            )
            // 数学文档常是 .docx/.epub/.txt，扩展名看不出「数理化」；书架下次渲染
            // 只能靠这里记下的类型，否则同一本书在架上一会儿是 Word 一会儿是数学。
            // 必须放在 setBrailleStream 之后：书是那一步才记进书架的。
            BookshelfController.recordKind(this@openMathDocument, uri.toString(), BookKind.MATH)
            val notes = buildList {
                if (book.emptyLines > 0) {
                    add(getString(R.string.math_book_lines_untranslated, book.emptyLines))
                }
                if (book.failedCount > 0) {
                    add(
                        getString(
                            R.string.math_book_failed_sample,
                            book.failedCount,
                            book.failedSample ?: "",
                        ),
                    )
                }
                if (formulaFallbacks.isNotEmpty()) {
                    add(formulaFallbackNote(formulaFallbacks))
                }
            }
            if (notes.isNotEmpty()) {
                Toast.makeText(this@openMathDocument, notes.joinToString("；"), Toast.LENGTH_LONG).show()
            }
            Log.d(
                BrailleReaderActivity.LOG_TAG,
                "math book: lines=${book.sourceText.count { it == '\n' } + 1} " +
                    "cells=${book.cellPositions.size} empty=${book.emptyLines}",
            )
        }.onFailure { e ->
            Toast.makeText(this@openMathDocument, loadFailureText(e), Toast.LENGTH_LONG).show()
            Log.w(BrailleReaderActivity.LOG_TAG, "math book failed: ${e.message}")
        }
    }
}

/** 抽取结果 + Word 公式退回明细（原因在 [EbookTextExtractor.FormulaFallbackReason] 里细分）。 */
private data class MathExtraction(
    val text: String,
    val formulaFallbacks: List<EbookTextExtractor.FormulaFallback>,
)

/** 与数学页同一套抽取口径：Word / EPUB / HTML / MD 走阅读器抽取器，其余按纯文本解码。 */
private fun BrailleReaderActivity.extractForMath(uri: Uri, name: String): MathExtraction {
    val bytes = if (uri.scheme == "file") {
        File(uri.path ?: fail("文件路径为空")).readBytes()
    } else {
        readAllBytes(uri)
    }
    if (!EbookTextExtractor.supports(name)) {
        val text = when (val decoded = MathFileImport.decode(bytes)) {
            is ImportOutcome.Ok -> decoded.text
            ImportOutcome.Empty -> ""
            ImportOutcome.TooLarge -> fail(getString(R.string.math_bs_document_too_large))
            is ImportOutcome.Failed -> fail(decoded.reason)
        }
        return MathExtraction(text, emptyList())
    }
    return when (val extracted = EbookTextExtractor.extract(bytes, name)) {
        is EbookTextExtractor.Result.Success -> MathExtraction(extracted.text, extracted.formulaFallbacks)
        is EbookTextExtractor.Result.Failure ->
            fail(getString(R.string.math_bs_document_failed, failureText(extracted)))
    }
}

/** Word 公式退回说明：按原因计数拼一句，比统一报「有空公式」能定位卡在哪一步。 */
private fun BrailleReaderActivity.formulaFallbackNote(
    fallbacks: List<EbookTextExtractor.FormulaFallback>,
): String {
    val counts = fallbacks.groupingBy { it.reason }.eachCount()
    val reasons = buildList {
        counts[EbookTextExtractor.FormulaFallbackReason.OMML_CONVERT_FAILED]?.let {
            add("${getString(R.string.math_formula_reason_parse)}×$it")
        }
        counts[EbookTextExtractor.FormulaFallbackReason.MATHML_ENCODE_FAILED]?.let {
            add("${getString(R.string.math_formula_reason_encode)}×$it")
        }
        counts[EbookTextExtractor.FormulaFallbackReason.EMPTY_FORMULA]?.let {
            add("${getString(R.string.math_formula_reason_empty)}×$it")
        }
    }
    return getString(R.string.math_book_formula_fallback, fallbacks.size, reasons.joinToString("、"))
}

/** 失败统一从这里出去，调用方只需一个 catch。 */
private fun fail(reason: String): Nothing = throw IllegalStateException(reason)

/** 抽取器的失败原因翻成人话；读屏不能念出类名。 */
private fun failureText(failure: EbookTextExtractor.Result.Failure): String = when (failure) {
    EbookTextExtractor.Result.Failure.EmptyFile -> "文件是空的"
    EbookTextExtractor.Result.Failure.NotEpub -> "不是有效的 EPUB"
    EbookTextExtractor.Result.Failure.NotWord -> "不是有效的 Word 文档"
    EbookTextExtractor.Result.Failure.NoText -> "里面没有文字，可能是扫描件或只有图片"
    EbookTextExtractor.Result.Failure.TooLarge -> "文档过大，未读取"
}
