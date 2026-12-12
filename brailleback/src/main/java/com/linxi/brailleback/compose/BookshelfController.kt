/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 书架的状态与动作控制器。
 *
 * 2026-11-23：书架从独立 Activity 抽成控制器，供两处复用：
 * - 旧入口 [com.linxi.brailleback.BookshelfActivity] 仍是薄壳，直接渲染同一个
 *   [BookshelfScreen]；
 * - 主屏底部导航的「书籍阅读管理」Tab 内嵌同一套控制器与界面。
 *
 * 存储层刻意不动：书架用自己的 `bookshelf` 偏好文件，不与 `SettingsStore`
 * （默认偏好）共用；兼容旧两段/四段编码、上限 200，与既有用户书籍记录保持 ABI。
 *
 * 2026-11-28：条目朗读加「已读百分比」，并让「最近打开置顶」真正成立。
 * - 百分比来自阅读进度（off_/tot_ 两个键，见 ReaderProgressStore），只存偏移时代码
 *   根本算不出比例；
 * - 顺序不再依赖 StringSet 的迭代顺序：编码补第 5 段序号，解码后按
 *   「打开时间 → 序号」显式排序。Set 是无序集合，靠 `linkedSetOf` 之类的实现细节
 *   排序本质上是运气。
 */

package com.linxi.brailleback.compose

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.googlecode.eyesfree.utils.LogUtils
import com.linxi.brailleback.BrailleExportFormat
import com.linxi.brailleback.BrailleReaderActivity
import com.linxi.brailleback.R
import com.linxi.brailleback.batch.BatchExportActivity
import com.linxi.brailleback.batch.BatchFormats
import com.linxi.brailleback.batch.BatchImportTally
import com.linxi.brailleback.batch.BatchImports
import com.linxi.brailleback.batch.BatchItem
import com.linxi.brailleback.readProgressPercent
import com.linxi.brailleback.ocr.OcrCache
import com.linxi.brailleback.reader.OpenWithFormats

/**
 * 书架里的一本书（存储条目的运行时形态）。
 *
 * [openedAt] 是上次打开时间（毫秒，0 = 旧数据未知）；[seq] 是入库序号，
 * 只为「同一毫秒打开两本书」这类并列情况提供稳定次序，不参与朗读。
 */
internal data class ShelfBook(
    val uri: String,
    val name: String,
    val ext: String,
    val openedAt: Long,
    val seq: Long = 0L,
)

/** 百分比该念成什么；null 表示干脆不念。 */
internal enum class ProgressLabel {
    /** 念「已读 68%」。 */
    PERCENT,

    /** 念「已读完」：只有 offset 真的到流末尾才是这个。 */
    FINISHED,
}

/**
 * 百分比 → 朗读口径。
 *
 * 0% 不念（[com.linxi.brailleback.readProgressPercent] 已把它判成 null），
 * 100 只有读完才会出现，其余照实念。
 */
internal fun progressLabel(percent: Int?): ProgressLabel? = when {
    percent == null -> null
    percent >= 100 -> ProgressLabel.FINISHED
    percent > 0 -> ProgressLabel.PERCENT
    else -> null
}

internal class BookshelfController(private val activity: ComponentActivity) {

    /** 列表与对话框状态：内容来自偏好文件，onResume / 切换回来时整体刷新。 */
    internal var entries by mutableStateOf<List<BookshelfEntry>>(emptyList())
        private set

    internal var dialog by mutableStateOf<BookshelfDialog?>(null)
        private set

    /** 是否处在批量导出的选中模式；退出书架页或导完就复位。 */
    internal var selecting by mutableStateOf(false)
        private set

    /** 已勾选的书籍 uri。用 uri 而不是下标：列表会因「最近打开」重排。 */
    internal var selected by mutableStateOf<Set<String>>(emptySet())
        private set

    private var mBooks: List<ShelfBook> = emptyList()

    /**
     * 导入书籍：系统文档选择器，支持一次多选；取消时回调为空表。
     *
     * 2026-12-12 从单选改成多选：资料一多，一次导一本点得手酸。
     * 单选时的老行为保留——只选了一本就照旧直接进阅读器。
     */
    private val importBookLauncher = activity.registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        when {
            uris.isEmpty() -> Unit
            uris.size == 1 -> onDocumentSelected(uris[0])
            else -> onDocumentsSelected(uris)
        }
    }

    /**
     * 朗读文本：书名 + 类型 + 上次打开时间 + 已读百分比（缺哪段省哪段）。
     *
     * 旧数据没有打开时间就不念时间；算不出百分比（没有总长、还在开头）就不念百分比，
     * 绝不念「已读 0%」——盲人用户会把「0%」当成「进度丢了」。
     */
    private fun describe(book: ShelfBook): String {
        val type = typeLabel(book.ext)
        val progress = progressText(book.uri)
        return when {
            book.openedAt > 0 && progress != null -> activity.getString(
                R.string.bookshelf_item_desc_progress, book.name, type,
                relativeTime(book.openedAt), progress)
            book.openedAt > 0 -> activity.getString(
                R.string.bookshelf_item_desc, book.name, type, relativeTime(book.openedAt))
            progress != null -> activity.getString(
                R.string.bookshelf_item_desc_no_time_progress, book.name, type, progress)
            else -> activity.getString(
                R.string.bookshelf_item_desc_no_time, book.name, type)
        }
    }

    private fun relativeTime(openedAt: Long): String = DateUtils.getRelativeTimeSpanString(
        openedAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()

    /** 已读百分比文案；null = 这本书没有可用进度，整段省略。 */
    private fun progressText(uri: String): String? {
        val percent = readProgressPercent(activity, uri) ?: return null
        return when (progressLabel(percent)) {
            ProgressLabel.FINISHED -> activity.getString(R.string.bookshelf_progress_done)
            ProgressLabel.PERCENT ->
                activity.getString(R.string.bookshelf_progress_percent, percent)
            null -> null
        }
    }

    private fun typeLabel(ext: String): String = when (ext) {
        "brf" -> activity.getString(R.string.bookshelf_type_brf)
        "bdo" -> activity.getString(R.string.bookshelf_type_bdo)
        "txt" -> activity.getString(R.string.bookshelf_type_txt)
        "epub" -> activity.getString(R.string.bookshelf_type_epub)
        "html", "htm", "xhtml" -> activity.getString(R.string.bookshelf_type_html)
        "md", "markdown" -> activity.getString(R.string.bookshelf_type_md)
        "docx", "docm" -> activity.getString(R.string.bookshelf_type_docx)
        "pdf" -> activity.getString(R.string.bookshelf_type_pdf)
        "doc" -> activity.getString(R.string.bookshelf_type_doc)
        "odt", "fodt" -> activity.getString(R.string.bookshelf_type_odt)
        "rtf" -> activity.getString(R.string.bookshelf_type_rtf)
        "mobi", "azw3", "prc" -> activity.getString(R.string.bookshelf_type_mobi)
        // 图片不是「书」：点开会进拍照识字，朗读时先说清楚这一步。
        in OpenWithFormats.IMAGE_EXT -> activity.getString(R.string.bookshelf_type_image)
        "" -> activity.getString(R.string.bookshelf_type_unknown)
        else -> ext.uppercase()
    }

    /** 一次性收集好的文案，让 Screen 不依赖 Context。 */
    internal fun labels(): BookshelfLabels = BookshelfLabels(
        title = activity.getString(R.string.bookshelf_title),
        importBook = activity.getString(R.string.bookshelf_import),
        importHint = activity.getString(R.string.bookshelf_import_hint),
        empty = activity.getString(R.string.bookshelf_empty),
        open = activity.getString(R.string.bookshelf_open),
        rename = activity.getString(R.string.bookshelf_rename),
        reocr = activity.getString(R.string.bookshelf_reocr),
        delete = activity.getString(R.string.bookshelf_delete),
        confirm = activity.getString(android.R.string.ok),
        cancel = activity.getString(android.R.string.cancel),
        batch = BatchLabels(
            enter = activity.getString(R.string.bookshelf_batch_enter),
            selectAll = activity.getString(R.string.bookshelf_batch_select_all),
            start = activity.getString(R.string.bookshelf_batch_start),
            exit = activity.getString(R.string.bookshelf_batch_exit),
            titleTemplate = activity.getString(R.string.bookshelf_batch_title),
            selected = activity.getString(R.string.bookshelf_batch_selected),
            unselected = activity.getString(R.string.bookshelf_batch_unselected),
            formatTitle = activity.getString(R.string.bookshelf_batch_format_title),
            formatItem = activity.getString(R.string.bookshelf_batch_format_item),
            more = activity.getString(R.string.bookshelf_batch_more),
            empty = activity.getString(R.string.bookshelf_batch_empty),
        ),
    )

    fun refreshList() {
        mBooks = loadBooks()
        // 百分比在构造 entry 时一次算好：Compose 层不碰偏好，分层不变。
        entries = mBooks.map { book ->
            BookshelfEntry(uri = book.uri, name = book.name, description = describe(book))
        }
        // 被删掉/重导入而消失的 uri 要从勾选里剔掉：否则「已选 3 本」里有一本
        // 已经不在列表上，导出去就少一本，而用户听到的仍是 3。
        if (selected.isNotEmpty()) {
            val alive = entries.map { it.uri }.toSet()
            selected = selected.filter { it in alive }.toSet()
        }
    }

    // ------------------------------------------------------------------
    // 屏幕回调（匿名实现，状态改动都收在这里）
    // ------------------------------------------------------------------

    /** 内部类型不能出现在 public 成员签名里，所以用匿名对象而不是让 Activity 实现接口。 */
    internal fun actions(): BookshelfActions = object : BookshelfActions {
        override fun onImport() {
            importBook()
        }

        override fun onOpen(entry: BookshelfEntry) {
            openInReader(Uri.parse(entry.uri))
        }

        /**
         * 长按条目 = 进多选并选上这一本。
         *
         * 以前长按弹「打开/重命名/重识别/删除」菜单；改成多选入口后，那些单本动作
         * 移到多选工具栏的「更多操作」里——长按一下就能连着勾几本，比先点「批量导出」
         * 再找书快得多。
         */
        override fun onEnterSelection(entry: BookshelfEntry) {
            if (!selecting) {
                selecting = true
                selected = emptySet()
            }
            selected = selected + entry.uri
            announceBatch(
                activity.getString(R.string.bookshelf_batch_item_selected, entry.name))
        }

        override fun onBatchMore() {
            val picked = entries.filter { it.uri in selected }
            if (picked.size != 1) {
                announceBatch(activity.getString(R.string.bookshelf_batch_more_one))
                return
            }
            val only = picked.single()
            dialog = BookshelfDialog.Menu(only, only.name)
        }

        override fun onDismissDialog() {
            dialog = null
        }

        override fun onMenuOpen(entry: BookshelfEntry) {
            dialog = null
            // 从多选里打开书就是「要读了」，多选状态留着只会回来时还挂着一排按钮。
            resetBatch()
            openInReader(Uri.parse(entry.uri))
        }

        override fun onMenuRename(entry: BookshelfEntry) {
            dialog = BookshelfDialog.Rename(entry.uri, entry.name)
        }

        override fun onMenuReocr(entry: BookshelfEntry) {
            dialog = null
            resetBatch()
            val cleared = OcrCache.clear(activity, entry.uri)
            Toast.makeText(
                activity,
                if (cleared) R.string.bookshelf_reocr_cleared else R.string.bookshelf_reocr_none,
                Toast.LENGTH_SHORT,
            ).show()
            // 清完立刻重开：用户点这一项就是想马上再认一次，不该还要再点一次「打开」。
            openInReader(Uri.parse(entry.uri))
        }

        override fun onMenuDelete(entry: BookshelfEntry) {
            dialog = BookshelfDialog.DeleteConfirm(
                uri = entry.uri,
                title = entry.name,
                message = activity.getString(
                    R.string.bookshelf_delete_confirm, entry.name),
            )
        }

        override fun onConfirmDelete() {
            val pending = dialog as? BookshelfDialog.DeleteConfirm
            dialog = null
            if (pending != null) removeBook(pending.uri)
        }

        override fun onConfirmRename(newName: String) {
            val pending = dialog as? BookshelfDialog.Rename
            dialog = null
            val name = newName.trim()
            if (pending != null && name.isNotEmpty()) {
                renameBook(pending.uri, name)
            }
        }

        override fun onBatchEnter() {
            selecting = true
            selected = emptySet()
            announceBatch(activity.getString(R.string.bookshelf_batch_hint))
        }

        override fun onBatchToggle(entry: BookshelfEntry) {
            val nowSelected = entry.uri !in selected
            selected = if (nowSelected) selected + entry.uri else selected - entry.uri
            announceBatch(
                activity.getString(
                    if (nowSelected) R.string.bookshelf_batch_item_selected
                    else R.string.bookshelf_batch_item_unselected,
                    entry.name,
                ))
        }

        override fun onBatchSelectAll() {
            selected = entries.map { it.uri }.toSet()
            announceBatch(
                activity.getString(R.string.bookshelf_batch_all_selected, selected.size))
        }

        override fun onBatchStart() {
            if (selected.isEmpty()) {
                announceBatch(activity.getString(R.string.bookshelf_batch_empty))
                return
            }
            val formats = BatchFormats.formats
            dialog = BookshelfDialog.BatchFormat(
                labels = formats.map { activity.getString(formatLabelRes(it)) },
                descriptions = formats.map { activity.getString(formatDescRes(it)) },
            )
        }

        override fun onBatchExit() {
            resetBatch()
            announceBatch(activity.getString(R.string.bookshelf_batch_exit_done))
        }

        override fun onBatchFormatPicked(index: Int) {
            dialog = null
            val format = BatchFormats.formats.getOrElse(index) { BrailleExportFormat.BRF }
            // 按书架顺序交出去：用户听到的「第一本、第二本」就是列表里的先后。
            val picks = entries.filter { it.uri in selected }
                .map { BatchItem(uri = it.uri, name = it.name) }
            resetBatch()
            if (picks.isEmpty()) {
                announceBatch(activity.getString(R.string.bookshelf_batch_empty))
                return
            }
            activity.startActivity(BatchExportActivity.intentOf(activity, picks, format))
        }
    }

    // ------------------------------------------------------------------
    // 批量导出
    // ------------------------------------------------------------------

    private fun resetBatch() {
        selecting = false
        selected = emptySet()
    }

    /** 选中状态的每一次变化都要念：盲人用户看不到勾，只能听。 */
    private fun announceBatch(message: String) {
        activity.window.decorView.announceForAccessibility(message)
    }

    /** 格式文案与阅读器导出弹窗同一套：批量不另写一份，避免两处说法打架。 */
    private fun formatLabelRes(format: BrailleExportFormat): Int = when (format) {
        BrailleExportFormat.BRF -> R.string.braille_reader_export_fmt_brf
        BrailleExportFormat.BRL -> R.string.braille_reader_export_fmt_brl
        BrailleExportFormat.UNICODE_TXT -> R.string.braille_reader_export_fmt_utf
        BrailleExportFormat.HANZI_TXT -> R.string.braille_reader_export_fmt_hanzi
        BrailleExportFormat.ORIGINAL -> R.string.braille_reader_export_fmt_orig
        BrailleExportFormat.TOC_BRF -> R.string.braille_reader_export_fmt_toc
    }

    private fun formatDescRes(format: BrailleExportFormat): Int = when (format) {
        BrailleExportFormat.BRF -> R.string.braille_reader_export_fmt_brf_desc
        BrailleExportFormat.BRL -> R.string.braille_reader_export_fmt_brl_desc
        BrailleExportFormat.UNICODE_TXT -> R.string.braille_reader_export_fmt_utf_desc
        BrailleExportFormat.HANZI_TXT -> R.string.braille_reader_export_fmt_hanzi_desc
        BrailleExportFormat.ORIGINAL -> R.string.braille_reader_export_fmt_orig_desc
        BrailleExportFormat.TOC_BRF -> R.string.braille_reader_export_fmt_toc_desc
    }

    // ------------------------------------------------------------------
    // 增：导入
    // ------------------------------------------------------------------

    private fun importBook() {
        importBookLauncher.launch(arrayOf("*/*"))
    }

    private fun onDocumentSelected(uri: Uri) {
        persistPermission(uri)
        addBook(uri)
        refreshList()
        openInReader(uri)
    }

    /**
     * 批量导入：多选一次，全部入架，**不自动开书**。
     *
     * 不自动开书是刻意的：一次选十本的人要的是「先都在架上」，
     * 而不是被推进第一本，然后逐本返回。
     *
     * 播报口径：主句念导入成功数；已在书架的、超上限被挤掉的各补一句——
     * 少念一句，用户就会以为文件丢了。
     */
    private fun onDocumentsSelected(uris: List<Uri>) {
        val existing = loadBooks()
        val tally = BatchImports.tally(
            picked = uris.map { it.toString() },
            existing = existing.map { it.uri }.toSet(),
            limit = BOOK_LIMIT,
        )
        // 倒序加入：addBook 插到首位，倒着插完，书架顺序就和用户选取顺序一致。
        for (uri in uris.reversed()) {
            // 权限拿不到持久化的（部分三方 provider）也照样入架：
            // 本次会话还能读，不能因为「下次可能失效」就把书丢掉。
            persistPermission(uri)
            addBook(uri)
        }
        refreshList()
        announceBatch(importSummary(tally))
    }

    /** 一句汇总：主句 + 需要时才补的两种补充说明。 */
    private fun importSummary(tally: BatchImportTally): String {
        val parts = ArrayList<String>(3)
        parts += activity.getString(R.string.bookshelf_import_batch_done, tally.added)
        if (tally.duplicates > 0) {
            parts += activity.getString(R.string.bookshelf_import_batch_duplicate, tally.duplicates)
        }
        if (tally.dropped > 0) {
            parts += activity.getString(
                R.string.bookshelf_import_batch_dropped, BOOK_LIMIT, tally.dropped)
        }
        return parts.joinToString(activity.getString(R.string.bookshelf_list_separator))
    }

    /** 持久化读权限；失败只留痕，不阻断入架。 */
    private fun persistPermission(uri: Uri) {
        try {
            activity.contentResolver.takePersistableUriPermission(uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: SecurityException) {
            // 部分 provider 不支持持久化，本次仍可打开；但要留痕，
            // 否则「重启后书打不开」会变成找不到原因的神秘问题。
            LogUtils.logWithTag(Log.WARN, TAG, "无法持久化 URI 权限：%s", e.toString())
        }
    }

    // ------------------------------------------------------------------
    // 存储（SharedPreferences：五段字符串集合，解码兼容四段/两段）
    // ------------------------------------------------------------------

    private fun loadBooks(): List<ShelfBook> = decode(
        activity.getSharedPreferences(PREFS_NAME, Activity.MODE_PRIVATE)
            .getStringSet(KEY_BOOKS, null))

    private fun saveBooks(books: List<ShelfBook>) {
        activity.getSharedPreferences(PREFS_NAME, Activity.MODE_PRIVATE).edit()
            .putStringSet(KEY_BOOKS, encode(books)).apply()
    }

    /** 导入后加入书架：去重置顶、上限 [BOOK_LIMIT]。 */
    private fun addBook(uri: Uri) {
        val name = displayNameOf(uri) ?: uri.lastPathSegment?.substringAfterLast("/") ?: "file"
        addBook(uri.toString(), name)
    }

    /**
     * provider 报的文件显示名。相册/文件管理器给的 uri 末段常是数字 ID，
     * 直接拿它当书名，读屏只会念一串数，用户分不清哪张是哪张。
     */
    private fun displayNameOf(uri: Uri): String? = try {
        activity.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
        }
    } catch (e: SecurityException) {
        Log.w(TAG, "查询文件名失败：${e.message}")
        null
    } catch (e: IllegalArgumentException) {
        Log.w(TAG, "查询文件名失败：${e.message}")
        null
    }

    private fun addBook(uri: String, name: String) {
        val books = loadBooks().toMutableList()
        books.removeAll { it.uri == uri }
        books.add(0, ShelfBook(
            uri = uri,
            name = name,
            ext = extOf(uri),
            openedAt = System.currentTimeMillis(),
            seq = nextSeq(books),
        ))
        while (books.size > BOOK_LIMIT) books.removeAt(books.size - 1)
        saveBooks(books)
    }

    private fun removeBook(uri: String) {
        val books = loadBooks().filterNot { it.uri == uri }
        saveBooks(books)
        refreshList()
        Toast.makeText(activity, R.string.bookshelf_deleted, Toast.LENGTH_SHORT).show()
    }

    private fun renameBook(uri: String, newName: String) {
        val books = loadBooks().map {
            if (it.uri == uri) it.copy(name = newName) else it
        }
        saveBooks(books)
        refreshList()
    }

    /** 带 URI 跳转阅读器。 */
    private fun openInReader(uri: Uri) {
        val intent = Intent(activity, BrailleReaderActivity::class.java).apply {
            putExtra(BrailleReaderActivity.EXTRA_URI, uri.toString())
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        activity.startActivity(intent)
    }

    companion object {
        private const val TAG = "BookshelfController"
        const val SEP = "\u0001"

        const val PREFS_NAME = "bookshelf"
        const val KEY_BOOKS = "books"
        const val BOOK_LIMIT = 200

        /**
         * 「最近打开在前」：先比打开时间，再比入库序号。
         *
         * 序号是给并列兜底的：同一毫秒导入/打开两本书时，openedAt 相同，
         * 只比时间就退化成 Set 的任意顺序，而序号在写入时就分好了先后。
         */
        internal val RECENT_FIRST: Comparator<ShelfBook> =
            compareByDescending<ShelfBook> { it.openedAt }.thenByDescending { it.seq }

        /** 新入库的序号 = 现有最大序号 + 1（老数据全 0，从 1 起排）。 */
        internal fun nextSeq(books: List<ShelfBook>): Long =
            (books.maxOfOrNull { it.seq } ?: 0L) + 1L

        /**
         * 从 uri 推断文件扩展名（小写，无扩展名返回空串）。
         *
         * 纯字符串解析，不走 `Uri.parse`：这段逻辑要在 JVM 单测里验证（老两段格式的
         * 兼容分支就靠它），Android 桩方法在单测里只会抛「not mocked」。
         */
        internal fun extOf(uri: String): String {
            val path = uri.substringBefore('?').substringBefore('#')
            val lastSegment = path.substringAfterLast('/')
            return lastSegment.substringAfterLast('.', "").lowercase()
        }

        /** 五段编码：uri, name, ext, openedAt, seq。 */
        internal fun encode(books: List<ShelfBook>): Set<String> =
            books.map {
                "${it.uri}$SEP${it.name}$SEP${it.ext}$SEP${it.openedAt}$SEP${it.seq}"
            }.toSet()

        /**
         * 解码：五段（新）/ 四段（2026-11 前）/ 两段（最早）都能读，老用户不丢书。
         * 解出来立刻按 [RECENT_FIRST] 排序并去重 —— StringSet 不保证迭代顺序，
         * 「最近打开置顶」必须在解码这一步显式成立。
         */
        internal fun decode(set: Set<String>?): List<ShelfBook> {
            if (set == null) return emptyList()
            return set.mapNotNull { s ->
                val p = s.split(SEP)
                when {
                    p.size >= 5 -> ShelfBook(
                        p[0], p[1], p[2],
                        p[3].toLongOrNull() ?: 0L, p[4].toLongOrNull() ?: 0L)
                    p.size >= 4 -> ShelfBook(
                        p[0], p[1], p[2], p[3].toLongOrNull() ?: 0L, 0L)
                    p.size == 2 -> ShelfBook(p[0], p[1], extOf(p[0]), 0L, 0L)
                    else -> null
                }
            }.sortedWith(RECENT_FIRST).distinctBy { it.uri }
        }

        /**
         * 记录一本打开过的书进书架（阅读器解码/翻译成功后调用）。
         * 去重置顶、上限 [BOOK_LIMIT]；同时刷新格式与打开时间供列表朗读。
         */
        fun recordRecent(context: Activity, uri: String, name: String) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Activity.MODE_PRIVATE)
            val list = decode(prefs.getStringSet(KEY_BOOKS, null)).toMutableList()
            // 已在书架里的书保留原书名：用户在书架改过名，或这条是「识字」自动命名的，
            // 不能因为阅读器报了个文件名就被改回去。
            val existing = list.firstOrNull { it.uri == uri }
            list.removeAll { it.uri == uri }
            list.add(0, ShelfBook(
                uri = uri,
                name = existing?.name ?: name,
                ext = extOf(uri),
                openedAt = System.currentTimeMillis(),
                seq = nextSeq(list),
            ))
            while (list.size > BOOK_LIMIT) list.removeAt(list.size - 1)
            prefs.edit().putStringSet(KEY_BOOKS, encode(list)).apply()
        }
    }
}
