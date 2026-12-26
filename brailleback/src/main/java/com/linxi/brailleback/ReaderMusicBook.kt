/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 乐谱文档在**书籍阅读**里打开：MusicXML / 简谱文本 → 整篇出盲文 → 当一本普通书交给阅读器。
 *
 * 与数学通道同一口径（见 ReaderMathBook.kt）：翻页、目录、进度、书签、点显推送都在阅读器里，
 * 这里只做「内容源」一件事。屏幕显示正文（简谱原文 / 每小节的音名摘要），点显器只吃点位，
 * 一行就是一个块，两边不按字符对齐。
 */

package com.linxi.brailleback

import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.linxi.brailleback.bookshelf.BookKind
import com.linxi.brailleback.bookshelf.TitleSource
import com.linxi.brailleback.compose.BookshelfController
import com.linxi.brailleback.music.MusicBook
import com.linxi.brailleback.music.MusicBookSource
import com.linxi.brailleback.music.MusicFileImport
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 把一份乐谱文件（.musicxml/.xml 或简谱 .txt）当书打开。
 *
 * @param uri 打开来源；用于最近打开与按书存进度
 */
internal fun BrailleReaderActivity.openMusicDocument(uri: Uri) {
    // 先占住 mFileUri：onResume 的「没有内容就恢复上次进度」据此判断，
    // 否则上一次的书会在异步编谱完成前抢进来，把刚打开的乐谱顶掉。
    mFileUri = uri
    val title = displayNameOf(uri)?.let { readerBookTitle(it) }
        ?.takeIf { it.isNotEmpty() }
        ?: getString(R.string.music_book_title_default)
    lifecycleScope.launch {
        val built = withContext(Dispatchers.Default) {
            runCatching {
                val decoded = MusicFileImport.decode(readMusicBytes(uri))
                val text = when (decoded) {
                    is MusicFileImport.DecodeResult.Ok -> decoded.text
                    is MusicFileImport.DecodeResult.DecodeFailed ->
                        throw IllegalStateException(decoded.reason)
                }
                val kind = MusicFileImport.classify(displayNameOf(uri), text)
                    ?: throw IllegalStateException(getString(R.string.music_book_not_music))
                MusicBookSource.build(text, kind, dotsPerCell = 6, cellsPerLine = musicLineCells())
            }
        }
        built.onSuccess { book -> showMusicBook(book, uri, title) }
            .onFailure { e ->
                Toast.makeText(
                    this@openMusicDocument,
                    loadFailureText(e),
                    Toast.LENGTH_LONG,
                ).show()
                Log.w(BrailleReaderActivity.LOG_TAG, "music book failed: ${e.message}")
            }
    }
}

/**
 * 已经解出正文的入口（阅读器通用加载流程里嗅出简谱时走这条，不再重复读文件）。
 *
 * @param text 文件正文；[name] 是文件名，用来判类型
 */
internal fun BrailleReaderActivity.openMusicText(text: String, name: String?, uri: Uri) {
    val title = readerBookTitle(name).takeIf { it.isNotEmpty() }
        ?: getString(R.string.music_book_title_default)
    lifecycleScope.launch {
        val built = withContext(Dispatchers.Default) {
            runCatching {
                val kind = MusicFileImport.classify(name, text)
                    ?: throw IllegalStateException(getString(R.string.music_book_not_music))
                MusicBookSource.build(text, kind, dotsPerCell = 6, cellsPerLine = musicLineCells())
            }
        }
        built.onSuccess { book -> showMusicBook(book, uri, title) }
            .onFailure { e ->
                Toast.makeText(this@openMusicText, loadFailureText(e), Toast.LENGTH_LONG).show()
                Log.w(BrailleReaderActivity.LOG_TAG, "music book failed: ${e.message}")
            }
    }
}

/**
 * 乐谱行宽：按点显器当前方数折，未连接时用 40。
 *
 * 折行只发生在小节边界（见 MusicBookSource），所以这里必须拿真实方数：
 * 16 方设备上按 40 方折出来的行，阅读器再按屏切就会把小节劈开。
 */
private fun BrailleReaderActivity.musicLineCells(): Int =
    mDisplayCells.takeIf { it in 8..BrailleReaderActivity.MAX_DISPLAY_CELLS } ?: MUSIC_DEFAULT_LINE_CELLS

/** 乐谱书落到阅读器：屏幕显示正文，点位只推进点显器（与数学书同一套接线）。 */
internal fun BrailleReaderActivity.showMusicBook(book: MusicBook, uri: Uri, title: String) {
    if (book.brailleText.isBlank()) {
        Toast.makeText(this, getString(R.string.music_book_empty), Toast.LENGTH_LONG).show()
        return
    }
    mSourceKind = ReaderSourceKind.TEXT
    mSourceText = book.sourceText
    mFileUri = uri
    mFileName = title
    setReaderTitle(title)
    setBrailleStream(
        brailleText = book.brailleText,
        name = title,
        uri = uri,
        resetPosition = true,
        isTranslated = true,
        cellSpans = CellSourceTable(book.sourceText, book.cellPositions),
    )
    // 必须在 setBrailleStream 之后：书是那一步才记进书架的，先记类型会因为
    // 「架子上没有这本书」直接丢掉。
    rememberMusicBook(uri, book.sourceText)
    val notes = buildList {
        if (book.emptyLines > 0) add(getString(R.string.music_book_lines_untranslated, book.emptyLines))
        if (book.extensionDashes > 0) add(getString(R.string.music_book_extension, book.extensionDashes))
        if (book.octaveOverflow > 0) add(getString(R.string.music_book_octave_clamped, book.octaveOverflow))
        if (book.skippedNotes.isNotEmpty()) {
            add(getString(R.string.music_book_skipped_notes, book.skippedNotes.size, book.skippedNotes.first()))
        }
    }
    if (notes.isNotEmpty()) {
        Toast.makeText(this, notes.joinToString("；"), Toast.LENGTH_LONG).show()
    }
    Log.d(
        BrailleReaderActivity.LOG_TAG,
        "music book: lines=${book.lines} cells=${book.cells} empty=${book.emptyLines}",
    )
}

/**
 * 把「这本书是乐谱」和它的谱面标题写回书架。
 *
 * 简谱是 `.txt`，扩展名猜不出类型；书架下次渲染只能靠这里记下的
 * [BookKind.MUSIC]。[workTitleOf] 拿到 `<work-title>` 时一并记下——
 * 显示名归一是「标题优先」，文件名常是「01.musicxml」这种导出来的一串数字。
 */
private fun BrailleReaderActivity.rememberMusicBook(uri: Uri, source: String) {
    val uriText = uri.toString()
    BookshelfController.recordKind(this, uriText, BookKind.MUSIC)
    workTitleOf(source)?.let {
        // 谱面标题比文件名可靠：来源记为 METADATA，压过正文首行、但压不过用户改名。
        BookshelfController.recordTitle(this, uriText, it, TitleSource.METADATA)
    }
}

/** MusicXML 的 `<work-title>`；没有就返回 null（简谱一般没有这一段）。 */
private val WORK_TITLE = Regex("<work-title>\\s*(.*?)\\s*</work-title>", RegexOption.DOT_MATCHES_ALL)

internal fun workTitleOf(source: String): String? =
    WORK_TITLE.find(source)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }

/** 读字节；编码由 MusicFileImport.decode 按 UTF-8 优先、GB18030 兜底判定。 */
private fun BrailleReaderActivity.readMusicBytes(uri: Uri): ByteArray =
    if (uri.scheme == "file") {
        File(uri.path ?: error("文件路径为空")).readBytes()
    } else {
        readAllBytes(uri)
    }

/** 乐谱默认行宽（点显器未连接时）。 */
internal const val MUSIC_DEFAULT_LINE_CELLS: Int = 40
