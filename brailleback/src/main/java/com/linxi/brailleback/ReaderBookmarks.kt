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
import org.json.JSONArray
import org.json.JSONObject

/** 一条书签：字符偏移 + 一句备注（可以为空，空备注显示原文预览）。 */
internal data class ReaderBookmark(val offset: Int, val note: String)

    /** 底部「书签」只做一件事：在当前页记一条；管理书签走「更多 → 书签夹」。 */
internal fun BrailleReaderActivity.addBookmarkHere() {
        if (mStream.isEmpty()) {
            toastNoContent()
            return
        }
        openBookmarkNote(mOffset, "")
    }

    /** 书签夹：列出全部书签供操作（点进来时还没有书签，就直接给当前页新建一条）。 */
internal fun BrailleReaderActivity.showBookmarks() {
        if (mStream.isEmpty()) {
            toastNoContent()
            return
        }
        val list = loadBookmarks()
        if (list.isEmpty()) {
            openBookmarkNote(mOffset, "")
            return
        }
        readerDialog = ReaderDialog.Bookmarks(
            getString(R.string.braille_reader_bookmarks_title_count, list.size),
            list.map { bookmarkLabel(it) },
            list.map { it.offset },
            list.map { it.note })
    }

    /** 点一条书签先不跳，先问要干什么：改备注、跳过去、还是删掉。 */
internal fun BrailleReaderActivity.onBookmarkPicked(which: Int) {
        val dialog = readerDialog as? ReaderDialog.Bookmarks ?: return
        val offset = dialog.offsets.getOrNull(which) ?: return
        val note = dialog.notes.getOrNull(which).orEmpty()
        readerDialog = ReaderDialog.BookmarkActions(
            getString(R.string.braille_reader_bm_actions_title),
            listOf(
                getString(R.string.braille_reader_bm_action_edit),
                getString(R.string.braille_reader_bm_action_jump),
                getString(R.string.braille_reader_bm_action_delete)),
            offset, note)
    }

internal fun BrailleReaderActivity.onBookmarkActionPicked(which: Int) {
        val dialog = readerDialog as? ReaderDialog.BookmarkActions ?: return
        when (which) {
            0 -> openBookmarkNote(dialog.offset, dialog.note)
            1 -> {
                readerDialog = null
                jumpToOffset(dialog.offset)
            }
            2 -> {
                // 单条删除也走删除确认弹窗，避免在操作菜单里误点一下直接丢书签。
                showDeleteBookmark(listOf(dialog.offset))
            }
        }
    }

    /** 打开备注输入框：新增时 [initial] 为空，编辑时带原备注。 */
internal fun BrailleReaderActivity.openBookmarkNote(offset: Int, initial: String) {
        readerDialog = ReaderDialog.BookmarkNote(
            getString(R.string.braille_reader_bm_note_title),
            getString(R.string.braille_reader_bm_note_hint),
            offset, initial)
    }

internal fun BrailleReaderActivity.onBookmarkNoteConfirmed(offset: Int, note: String) {
        readerDialog = null
        saveBookmarkAt(offset, note.trim())
        notifyUser(R.string.braille_reader_bm_note_saved, Toast.LENGTH_SHORT)
    }

internal fun BrailleReaderActivity.onBookmarkDeleteRequested() {
        val dialog = readerDialog as? ReaderDialog.Bookmarks ?: return
        showDeleteBookmark(dialog.offsets)
    }

internal fun BrailleReaderActivity.onBookmarkClearRequested() {
        // 清空是不可逆操作：先弹二次确认，确认后才清；取消什么都不做并播报一句。
        readerDialog = ReaderDialog.ClearAllBookmarks(
            title = getString(R.string.braille_reader_bm_folder),
            message = getString(R.string.braille_reader_bm_clear_all_confirm),
            confirmLabel = getString(R.string.braille_reader_bm_clear_all),
            cancelLabel = getString(android.R.string.cancel),
        )
    }

/** 清空确认弹窗：确认 → 真正清空书签。 */
internal fun BrailleReaderActivity.onBookmarkClearAllConfirmed() {
        readerDialog = null
        clearBookmarks()
    }

/** 清空确认弹窗：取消 → 保留书签，只回一句播报。 */
internal fun BrailleReaderActivity.onBookmarkClearAllCancelled() {
        readerDialog = null
        notifyUser(R.string.braille_reader_bm_clear_cancelled, Toast.LENGTH_SHORT)
    }

    /** 删除单条书签。 */
internal fun BrailleReaderActivity.showDeleteBookmark(offsets: List<Int>) {
        val byOffset = loadBookmarks().associateBy { it.offset }
        val labels = offsets.map { offset ->
            byOffset[offset]?.let { bookmarkLabel(it) } ?: offsetLabel(offset)
        }
        readerDialog = ReaderDialog.DeleteBookmark(
            getString(R.string.braille_reader_bm_delete), labels, offsets)
    }

internal fun BrailleReaderActivity.onDeletePicked(which: Int) {
        val dialog = readerDialog as? ReaderDialog.DeleteBookmark ?: return
        val offset = dialog.offsets.getOrNull(which) ?: return
        removeBookmark(offset)
        readerDialog = null
        notifyUser(R.string.braille_reader_bm_deleted, Toast.LENGTH_SHORT)
    }

    /** 存一条书签：同一偏移只留一条，相当于改备注。 */
internal fun BrailleReaderActivity.saveBookmarkAt(offset: Int, note: String) {
        val list = loadBookmarks()
        val existing = list.indexOfFirst { it.offset == offset }
        if (existing >= 0) {
            list[existing] = ReaderBookmark(offset, note)
        } else {
            list.add(ReaderBookmark(offset, note))
        }
        list.sortBy { it.offset }
        saveBookmarks(list)
    }

internal fun BrailleReaderActivity.removeBookmark(offset: Int) {
        val list = loadBookmarks()
        list.removeAll { it.offset == offset }
        saveBookmarks(list)
    }

    /** 跳到书签位置：落到该位置所在那一串盲文的词首，不劈字。 */
internal fun BrailleReaderActivity.jumpToOffset(offset: Int) {
        if (mStream.isEmpty()) return
        mRawScreenHistory.clear()
        mOffset = BrailleFileDecoder.wordStartAtOrBefore(
            mStream, offset.coerceIn(0, maxOffset()))
        // 目录/书签跳转从落点这个字直接起屏，不按附近行首回退，标题行不会丢。
        showPage(viewportAtOffset = true)
    }

internal fun BrailleReaderActivity.offsetLabel(offset: Int): String =
        getString(R.string.braille_reader_bm_item,
            unitForOffset(offset) + 1, previewAt(offset))

    /** 书签优先显示备注；没写备注就退回原文预览，至少摸得出是哪一段。 */
internal fun BrailleReaderActivity.bookmarkLabel(b: ReaderBookmark): String =
        getString(R.string.braille_reader_bm_item, unitForOffset(b.offset) + 1,
            b.note.ifBlank { previewAt(b.offset) })

    /** 取某偏移处的一行预览（去掉首尾空白方，按词边界截断，不劈字）。 */
internal fun BrailleReaderActivity.previewAt(offset: Int): String {
        val line = BrailleFileDecoder.screenAt(
                mStream, offset, mCellsPerLine, 1, preserveLayout = mPreserveLayout)
            .trim('\u2800')
        return BrailleFileDecoder.cutAtBoundary(line, BrailleReaderActivity.PREVIEW_CELLS)
    }

internal fun BrailleReaderActivity.clearBookmarks() {
        getSharedPreferences(BrailleReaderActivity.PREFS_NAME, Context.MODE_PRIVATE).edit()
            .remove(bookmarkKey()).apply()
        notifyUser(R.string.braille_reader_bm_cleared, Toast.LENGTH_SHORT)
    }

    /** 跳到指定页（普通书按阅读单元；扫描 PDF 按已识别的原书页码，从 1 开始）。 */
internal fun BrailleReaderActivity.showGotoDialog() {
        if (mStream.isEmpty()) {
            toastNoContent()
            return
        }
        val pdfPages = if (usesPdfPageNumbers()) pdfRecognizedPages() else 0
        if (pdfPages > 0) {
            readerDialog = ReaderDialog.Goto(
                getString(R.string.braille_reader_goto_pdf_title),
                getString(R.string.braille_reader_goto_pdf_hint, pdfTotalPages(), pdfPages),
                pdfTotalPages().coerceAtLeast(1),
                getString(R.string.pdf_page_out_of_range, pdfTotalPages()))
            return
        }
        readerDialog = ReaderDialog.Goto(
            getString(R.string.braille_reader_goto_title),
            getString(R.string.braille_reader_goto_hint, totalUnits()),
            totalUnits().coerceAtLeast(1),
            getString(R.string.braille_reader_number_invalid, totalUnits().coerceAtLeast(1)))
    }

internal fun BrailleReaderActivity.onGotoConfirmed(n: Int) {
        readerDialog = null
        if (mProgressKeyUri != null) {
            val pages = pdfRecognizedPages()
            if (pages > 0) {
                val total = pdfTotalPages()
                when {
                    n !in 1..total -> Toast.makeText(this,
                        getString(R.string.pdf_page_out_of_range, total),
                        Toast.LENGTH_SHORT).show()
                    n > pages -> Toast.makeText(this,
                        getString(R.string.pdf_page_not_recognized, pages),
                        Toast.LENGTH_SHORT).show()
                    else -> if (!jumpToPdfPage(n)) {
                        Toast.makeText(this, R.string.pdf_page_translation_pending,
                            Toast.LENGTH_SHORT).show()
                    }
                }
                return
            }
        }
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
        mRawScreenHistory.clear()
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
        val maxLine = mPageLineStarts.size.coerceAtLeast(1)
        readerDialog = ReaderDialog.PageLine(
            getString(R.string.braille_reader_page_line_title),
            getString(R.string.braille_reader_page_line_hint, maxLine),
            maxLine,
            getString(R.string.braille_reader_number_invalid, maxLine),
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
        val cur = BrailleReaderActivity.FONT_SIZES.firstOrNull {
            it == getSharedPreferences(BrailleReaderActivity.PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(BrailleReaderActivity.KEY_READER_FONT_SP, BrailleReaderActivity.DEFAULT_READER_FONT_SP)
        } ?: BrailleReaderActivity.DEFAULT_READER_FONT_SP
        val labels = BrailleReaderActivity.FONT_SIZES.map {
            getString(R.string.braille_reader_font_size_item, it) +
                if (it == cur) getString(R.string.braille_reader_toc_current_suffix) else ""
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
        // 选完档位要念出所选字号，盲人用户不靠屏上高亮确认落点。
        notifyUser(getString(R.string.braille_reader_font_size_picked, size), Toast.LENGTH_SHORT)
    }

internal fun BrailleReaderActivity.toastNoContent() {
        notifyUser(R.string.braille_reader_no_content, Toast.LENGTH_SHORT)
    }

    /**
     * 书签按文件 URI 隔离存储，值为**字符偏移**。
     * 存偏移是为了让屏幕尺寸或点显器方数变化引起重排后仍能定位到原处。
     */
internal fun BrailleReaderActivity.bookmarkKey(): String =
        BrailleReaderActivity.KEY_BM_PREFIX +
            progressKeyUri(mFileUri?.toString() ?: "", mProgressKeyUri)

    /**
     * 读书签。新格式是一条 JSON 数组（每项 {"o":偏移,"n":"备注"}）；
     * 老版本存的是 StringSet<Int>，读到就当作“无备注”迁移过来，不能当作没书签。
     */
internal fun BrailleReaderActivity.loadBookmarks(): MutableList<ReaderBookmark> {
        val prefs = getSharedPreferences(BrailleReaderActivity.PREFS_NAME, Context.MODE_PRIVATE)
        val out = ArrayList<ReaderBookmark>()
        when (val raw = prefs.all[bookmarkKey()]) {
            is String -> runCatching {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    out.add(ReaderBookmark(o.optInt("o", 0), o.optString("n", "")))
                }
            }
            is Set<*> -> raw.forEach { v ->
                (v as? String)?.toIntOrNull()?.let { out.add(ReaderBookmark(it, "")) }
            }
        }
        out.sortBy { it.offset }
        return out
    }

internal fun BrailleReaderActivity.saveBookmarks(list: List<ReaderBookmark>) {
        val arr = JSONArray()
        list.forEach { b ->
            arr.put(JSONObject().put("o", b.offset).put("n", b.note))
        }
        getSharedPreferences(BrailleReaderActivity.PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(bookmarkKey(), arr.toString())
            .apply()
    }
