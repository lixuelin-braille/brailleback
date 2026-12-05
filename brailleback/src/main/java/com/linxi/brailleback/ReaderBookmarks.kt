/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 阅读器书签、跳页、跳行、字号与无内容提示；从 ReaderTocBookmarks 拆出，
 * 让目录文件与书签文件都不超过 detekt 的 TooManyFunctions 阈值（40）。
 * 同包扩展函数，状态字段仍留在 BrailleReaderActivity；不引入 DI 框架。
 */

package com.linxi.brailleback

import android.content.Context
import android.util.Log
import android.widget.Toast
import com.googlecode.eyesfree.utils.SettingsStore
import com.linxi.brailleback.compose.ReaderDialog

    /** 书签：尚无书签时直接把当前页加为书签，否则弹出列表供跳转/删除。 */
internal fun BrailleReaderActivity.showBookmarks() {
        if (mStream.isEmpty()) {
            toastNoContent()
            return
        }
        val offsets = loadBookmarkOffsets()
        if (offsets.isEmpty()) {
            addBookmark()
            return
        }
        val labels = offsets.map { offsetLabel(it) }
        readerDialog = ReaderDialog.Bookmarks(
            getString(R.string.braille_reader_bookmarks_title), labels, offsets)
    }

internal fun BrailleReaderActivity.onBookmarkPicked(which: Int) {
        val dialog = readerDialog as? ReaderDialog.Bookmarks ?: return
        readerDialog = null
        if (which in dialog.offsets.indices) jumpToOffset(dialog.offsets[which])
    }

internal fun BrailleReaderActivity.onBookmarkDeleteRequested() {
        val dialog = readerDialog as? ReaderDialog.Bookmarks ?: return
        showDeleteBookmark(dialog.offsets)
    }

internal fun BrailleReaderActivity.onBookmarkClearRequested() {
        clearBookmarks()
        readerDialog = null
    }

    /** 删除单条书签。 */
internal fun BrailleReaderActivity.showDeleteBookmark(offsets: List<Int>) {
        val labels = offsets.map { offsetLabel(it) }
        readerDialog = ReaderDialog.DeleteBookmark(
            getString(R.string.braille_reader_bm_delete), labels, offsets)
    }

internal fun BrailleReaderActivity.onDeletePicked(which: Int) {
        val dialog = readerDialog as? ReaderDialog.DeleteBookmark ?: return
        val remaining = dialog.offsets.toMutableList().also { it.removeAt(which) }
        saveBookmarkOffsets(remaining)
        readerDialog = null
        Toast.makeText(this, R.string.braille_reader_bm_deleted,
            Toast.LENGTH_SHORT).show()
    }

internal fun BrailleReaderActivity.addBookmark() {
        val offsets = loadBookmarkOffsets()
        if (offsets.contains(mOffset)) {
            Toast.makeText(this, getString(R.string.braille_reader_bm_exists,
                currentUnit() + 1), Toast.LENGTH_SHORT).show()
            return
        }
        offsets.add(mOffset)
        offsets.sort()
        saveBookmarkOffsets(offsets)
        Toast.makeText(this, getString(R.string.braille_reader_bm_added,
            currentUnit() + 1), Toast.LENGTH_SHORT).show()
    }

    /** 跳到书签位置：落到该位置所在那一串盲文的词首，不劈字。 */
internal fun BrailleReaderActivity.jumpToOffset(offset: Int) {
        if (mStream.isEmpty()) return
        mOffset = BrailleFileDecoder.wordStartAtOrBefore(
            mStream, offset.coerceIn(0, maxOffset()))
        showPage()
    }

internal fun BrailleReaderActivity.offsetLabel(offset: Int): String =
        getString(R.string.braille_reader_bm_item,
            unitForOffset(offset) + 1, previewAt(offset))

    /** 取某偏移处的一行预览（去掉首尾空白方，按词边界截断，不劈字）。 */
internal fun BrailleReaderActivity.previewAt(offset: Int): String {
        val line = BrailleFileDecoder.screenAt(mStream, offset, mCellsPerLine, 1)
            .trim('\u2800')
        return BrailleFileDecoder.cutAtBoundary(line, BrailleReaderActivity.PREVIEW_CELLS)
    }

internal fun BrailleReaderActivity.clearBookmarks() {
        getSharedPreferences(BrailleReaderActivity.PREFS_NAME, Context.MODE_PRIVATE).edit()
            .remove(bookmarkKey()).apply()
        Toast.makeText(this, R.string.braille_reader_bm_cleared, Toast.LENGTH_SHORT).show()
    }

    /** 跳到指定页（阅读单元序号，从 1 开始）。 */
internal fun BrailleReaderActivity.showGotoDialog() {
        if (mStream.isEmpty()) {
            toastNoContent()
            return
        }
        readerDialog = ReaderDialog.Goto(
            getString(R.string.braille_reader_goto_title),
            getString(R.string.braille_reader_goto_hint, totalUnits()))
    }

internal fun BrailleReaderActivity.onGotoConfirmed(n: Int) {
        readerDialog = null
        if (n in 1..totalUnits()) {
            gotoUnit(n - 1)
        }
    }

    /**
     * 跳到本页第 [index] 行（0 基）。只在本页范围内动，不跨页：
     * 行进度条说的是「这一页有几行」，拖到底就是本页最后一行。
     */
internal fun BrailleReaderActivity.moveToPageLine(index: Int) {
        if (mStream.isEmpty() || mPageLineStarts.isEmpty()) return
        val i = index.coerceIn(0, mPageLineStarts.size - 1)
        val target = mPageLineStarts[i]
        if (target == mOffset) return
        Log.i(BrailleReaderActivity.LOG_TAG, "page line: -> $i offset=${mOffset} -> $target")
        mOffset = target
        sendToDisplay()
        showPage(resetScroll = true)
        saveProgress()
    }

    /**
     * 行滑块走到头还继续往前（[delta] = +1 下一页 / -1 上一页）：直接翻页，
     * 新页仍从第 1 行起铺。滚屏时拖到本页最后一行再往前，就顺势滚进下一页，
     * 不会像以前那样卡在页末一动不动。
     */
internal fun BrailleReaderActivity.onLineOverflow(delta: Int) {
        if (mStream.isEmpty()) return
        val target = (currentUnit() + delta).coerceIn(0, (totalUnits() - 1).coerceAtLeast(0))
        if (target == currentUnit()) {
            val msg = if (delta > 0) R.string.braille_reader_last_page else R.string.braille_reader_first_page
            Log.i(BrailleReaderActivity.LOG_TAG, "page overflow: 到头了 delta=$delta unit=${currentUnit()}")
            announce(getString(msg))
            return
        }
        Log.i(BrailleReaderActivity.LOG_TAG, "page overflow: delta=$delta unit ${currentUnit()} -> $target")
        gotoUnit(target)
    }

internal fun BrailleReaderActivity.showPageLineDialog() {        if (mStream.isEmpty()) {
            toastNoContent()
            return
        }
        readerDialog = ReaderDialog.PageLine(
            getString(R.string.braille_reader_page_line_title),
            getString(
                R.string.braille_reader_page_line_hint,
                mPageLineStarts.size.coerceAtLeast(1),
            ),
        )
    }

    /** 数字输入确认：用户说的是「第 10 行」，从 1 开始。 */
internal fun BrailleReaderActivity.onPageLineConfirmed(n: Int) {
        readerDialog = null
        if (n in 1..mPageLineStarts.size.coerceAtLeast(1)) {
            moveToPageLine(n - 1)
        }
    }

internal fun BrailleReaderActivity.showFontSizeDialog() {
        val labels = BrailleReaderActivity.FONT_SIZES.map {
            getString(R.string.braille_reader_font_size_item, it)
        }
        readerDialog = ReaderDialog.FontSize(
            getString(R.string.braille_reader_font_size_title), labels)
    }

internal fun BrailleReaderActivity.onFontSizePicked(index: Int) {
        readerDialog = null
        val size = BrailleReaderActivity.FONT_SIZES.getOrElse(index) { BrailleReaderActivity.DEFAULT_READER_FONT_SP }
        SettingsStore.get(this).edit()
            .putInt(BrailleReaderActivity.KEY_READER_FONT_SP, size)
            .apply()
        updateUiState()
    }

internal fun BrailleReaderActivity.toastNoContent() {
        Toast.makeText(this, R.string.braille_reader_no_content, Toast.LENGTH_SHORT).show()
    }

    /**
     * 书签按文件 URI 隔离存储，值为**字符偏移**。
     * 存偏移是为了让屏幕尺寸或点显器方数变化引起重排后仍能定位到原处。
     */
internal fun BrailleReaderActivity.bookmarkKey(): String = BrailleReaderActivity.KEY_BM_PREFIX + (mFileUri?.toString() ?: "")

internal fun BrailleReaderActivity.loadBookmarkOffsets(): MutableList<Int> {
        val raw = getSharedPreferences(BrailleReaderActivity.PREFS_NAME, Context.MODE_PRIVATE)
            .getStringSet(bookmarkKey(), null) ?: return ArrayList()
        return raw.mapNotNull { it.toIntOrNull() }.toMutableList().also { it.sort() }
    }

internal fun BrailleReaderActivity.saveBookmarkOffsets(offsets: List<Int>) {
        getSharedPreferences(BrailleReaderActivity.PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putStringSet(bookmarkKey(), offsets.map { it.toString() }.toSet())
            .apply()
    }
