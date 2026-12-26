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
import androidx.lifecycle.lifecycleScope
import com.googlecode.eyesfree.utils.LogUtils
import com.linxi.brailleback.BrailleExportFormat
import com.linxi.brailleback.BrailleReaderActivity
import com.linxi.brailleback.R
import com.linxi.brailleback.batch.BatchExportActivity
import com.linxi.brailleback.batch.BatchFormats
import com.linxi.brailleback.batch.BatchImportTally
import com.linxi.brailleback.batch.BatchImports
import com.linxi.brailleback.batch.BatchItem
import com.linxi.brailleback.bookshelf.BookInfo
import com.linxi.brailleback.bookshelf.BookKind
import com.linxi.brailleback.bookshelf.BookKinds
import com.linxi.brailleback.bookshelf.BookNames
import com.linxi.brailleback.bookshelf.BookProgress
import com.linxi.brailleback.bookshelf.DocTitles
import com.linxi.brailleback.bookshelf.ProgressView
import com.linxi.brailleback.bookshelf.TitleSource
import com.linxi.brailleback.bookshelf.showsKindLabelOnShelfCard
import com.linxi.brailleback.bookshelf.titleSourceWins
import com.linxi.brailleback.ocr.OcrCache
import com.linxi.brailleback.readProgressOffsets
import com.linxi.brailleback.reader.OpenWithFormats
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 书架里的一本书（存储条目的运行时形态）。
 *
 * [openedAt] 是上次打开时间（毫秒，0 = 旧数据未知）；[seq] 是入库序号，
 * 只为「同一毫秒打开两本书」这类并列情况提供稳定次序，不参与朗读。
 *
 * 2026-12-13 起补三样以前没存的东西，都是「渲染时才知道就晚了」的字段：
 * [sizeBytes] 在导入那一次从 provider 查（-1 = 没查到，别念成 0 字节）；
 * [kind] 记「这本书是用音乐/数学通道打开过的」，扩展名猜不出来的类型只能这样记；
 * [title] 是正文标题行或用户在书架里改的名字，显示名归一时用它兜住文件名。
 *
 * [titleSource] 记 [title] 的来路（首行 / 元数据 / 用户改名），决定谁能盖掉谁：
 * 用户改过的名字优先级最高，之后重开这本书、重新读首行都改不动它。
 */
internal data class ShelfBook(
    val uri: String,
    val name: String,
    val ext: String,
    val openedAt: Long,
    val seq: Long = 0L,
    val sizeBytes: Long = -1L,
    val kind: BookKind? = null,
    val title: String = "",
    val titleSource: TitleSource = TitleSource.NONE,
)

/**
 * 多选导入时一本书的 SAF 元数据（显示名 / 大小 / 类型），在后台线程查完一次性带回来。
 * 查不到的项按「名字兜底末段、大小 -1、类型按扩展名猜」落，单本失败不拖累整批。
 */
internal data class ImportMetadata(
    val uri: String,
    val name: String,
    val sizeBytes: Long,
    val kind: BookKind?,
)

/**
 * 书架的状态与动作控制器。
 *
 * 函数数超过 detekt 的 30：这里的每个函数都是「一个问题怎么答」——导入、筛选、批量、
 * 删除确认、进度换算、卡片文案各管一摊，拆成几个类只会把状态散开。与之对照，
 * 纯逻辑早就搬去了 `bookshelf` 包（BookInfo / BookKinds / BookNames / BookProgress /
 * DocTitles），这里剩下的是「有 Context 才能做的事」。
 */
@Suppress("TooManyFunctions")
internal class BookshelfController(
    private val activity: ComponentActivity,
    /** 后台调度：SAF 查询、元数据读取、偏好读写都在它上面跑；测试可换 TestDispatcher。 */
    private val backgroundDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** 导入协程作用域：默认挂宿主生命周期，页面销毁自动取消。 */
    private val scope: CoroutineScope = activity.lifecycleScope,
) {

    /** 多选导入进行中的协程；上一批未落定前再进选择器直接忽略，避免两批偏好写交错。 */
    private var importJob: Job? = null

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

    /** 当前类型筛选；null = 全部。列表只显示这一类，计数始终按全量算。 */
    internal var kindFilter by mutableStateOf<BookKind?>(null)
        private set

    /** 筛选按钮自己的文案（「筛选：全部」「筛选：乐谱」），读屏念入口就知道当前筛的是什么。 */
    internal var filterLabel by mutableStateOf("")

    /** 空列表时那一行的文案：没筛选用默认「书架是空的」，筛了某一类读「没有乐谱」。 */
    internal var emptyText by mutableStateOf("")

    /**
     * 筛选代数：每切换一次 +1。
     *
     * 屏幕靠它做两件事：回到列表顶部、把焦点放到第一本上并让读屏念出来。
     * 不用「筛选值变了」当触发：从「乐谱」切回「乐谱」也要重新定位。
     */
    internal var filterGeneration by mutableStateOf(0)
        private set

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
     * 一本书的句柄：显示名、类型、进度、时间、大小、来源一次算清。
     *
     * 卡片的每个字都只从这张表取——类型判定交给 `bookshelf/BookKinds`（记住的通道
     * 优先、扩展名粗分兜底），名称归一交给 `bookshelf/BookNames`，进度换算交给
     * `bookshelf/BookProgress`（有效进度统一报百分比，未读/读完单独报，0 偏移念「未读」）。
     * 这里不再有第二套判断。
     */
    private fun bookInfoOf(book: ShelfBook): BookInfo {
        val offsets = readProgressOffsets(activity, book.uri)
        return BookInfo(
            uri = book.uri,
            displayName = BookNames.displayName(book.name, book.ext, book.title),
            kind = BookKinds.of(book.ext, book.kind),
            ext = book.ext,
            progress = BookProgress.view(offsets.read, offsets.total),
            openedAt = book.openedAt,
            sizeBytes = book.sizeBytes,
            source = BookKinds.sourceOf(book.uri),
        )
    }

    /**
     * 卡片：视觉两行（书名 / 类型 · 进度 · 时间），读屏一条。
     *
     * 朗读顺序固定「书名 → 类型 → 进度 → 时间」：盲人用户不靠图标，
     * 进度必须念出来，不能只挂在视觉副行上。
     */
    private fun cardOf(book: ShelfBook): BookshelfEntry {
        val info = bookInfoOf(book)
        val name = info.displayName.ifEmpty { untitled(info.ext) }
        val kindLabel = if (info.kind.showsKindLabelOnShelfCard()) kindLabel(info.kind) else ""
        val progressLabel = progressLabel(info.progress)
        val timeLabel = if (info.openedAt > 0) relativeTime(info.openedAt) else ""
        val description = when {
            kindLabel.isNotEmpty() && timeLabel.isNotEmpty() -> activity.getString(
                R.string.bookshelf_item_desc_progress, name, kindLabel, progressLabel, timeLabel,
            )
            kindLabel.isNotEmpty() -> activity.getString(
                R.string.bookshelf_item_desc_no_time_progress, name, kindLabel, progressLabel,
            )
            timeLabel.isNotEmpty() -> activity.getString(
                R.string.bookshelf_item_desc_progress_no_kind, name, progressLabel, timeLabel,
            )
            else -> activity.getString(
                R.string.bookshelf_item_desc_no_time_progress_no_kind, name, progressLabel,
            )
        }
        val meta = listOf(kindLabel, progressLabel, timeLabel)
            .filter { it.isNotEmpty() }
            .joinToString(activity.getString(R.string.bookshelf_meta_separator))
        return BookshelfEntry(
            uri = info.uri,
            name = name,
            description = description,
            meta = meta,
            info = info,
        )
    }

    /** 归一后没有名字（`01.musicxml` 这类纯数字）时的占位：带上类型后缀，仍然能区分。 */
    private fun untitled(ext: String): String =
        if (ext.isEmpty()) activity.getString(R.string.bookshelf_name_untitled_no_ext)
        else activity.getString(R.string.bookshelf_name_untitled, ext.uppercase())

    private fun relativeTime(openedAt: Long): String = DateUtils.getRelativeTimeSpanString(
        openedAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()

    /** 类型标签：四类，读屏念的与视觉副行的是同一份文案。筛选里普通文档仍显示。 */
    private fun kindLabel(kind: BookKind): String = when (kind) {
        BookKind.MUSIC -> activity.getString(R.string.bookshelf_kind_music)
        BookKind.MATH -> activity.getString(R.string.bookshelf_kind_math)
        BookKind.BRAILLE -> activity.getString(R.string.bookshelf_kind_braille)
        BookKind.DOCUMENT -> activity.getString(R.string.bookshelf_kind_document)
    }

    /** 进度文案：未读 / 已读 12% / 已读完（统一报百分比，不报方数）。 */
    private fun progressLabel(view: ProgressView): String = when (view) {
        ProgressView.Unread -> activity.getString(R.string.bookshelf_progress_unread)
        ProgressView.Finished -> activity.getString(R.string.bookshelf_progress_done)
        is ProgressView.Percent ->
            activity.getString(R.string.bookshelf_progress_percent, view.percent)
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
        // 名字/类型/进度/时间在构造 entry 时一次算好：Compose 层不碰偏好，分层不变。
        entries = mBooks.map { cardOf(it) }.filter { kindFilter == null || it.info?.kind == kindFilter }
        filterLabel = activity.getString(
            R.string.bookshelf_filter, kindFilter?.let { filterKindLabel(it) } ?: allLabel())
        // 空筛选不能静默：告诉用户「这一类现在一本都没有」，而不是让人以为书架坏了。
        emptyText = if (kindFilter != null && entries.isEmpty()) {
            activity.getString(R.string.bookshelf_filter_empty, filterKindLabel(kindFilter!!))
        } else {
            activity.getString(R.string.bookshelf_empty)
        }
        // 被删掉/重导入而消失的 uri 要从勾选里剔掉：否则「已选 3 本」里有一本
        // 已经不在列表上，导出去就少一本，而用户听到的仍是 3。
        if (selected.isNotEmpty()) {
            val alive = entries.map { it.uri }.toSet()
            selected = selected.filter { it in alive }.toSet()
        }
    }

    /**
     * 切换类型筛选（null = 全部）。
     *
     * 只在列表里过滤，不动存储：筛掉的书写书架上仍然在。切换后屏幕会把焦点放到第一本，
     * 筛选为空时先念一句「没有乐谱」。
     */
    fun applyFilter(kind: BookKind?) {
        kindFilter = kind
        dialog = null
        refreshList()
        filterGeneration++
        // 空筛选不能静默：告诉用户「这一类现在一本都没有」，而不是让人以为书架坏了。
        // 有书时也要念第一本：切换后焦点会落到列表第一行，但读屏在不支持焦点跟随的
        // 环境里（或读屏被关掉时）只会安静地停在那里，主动播报一次最稳。
        val first = entries.firstOrNull()
        if (first != null) {
            activity.window?.decorView?.announceForAccessibility(first.description)
            Log.d(TAG, "filter applied: kind=${kind?.name ?: "ALL"} entries=${entries.size} first=${first.name}")
        } else {
            Toast.makeText(activity, emptyText, Toast.LENGTH_SHORT).show()
            activity.window?.decorView?.announceForAccessibility(emptyText)
            Log.d(TAG, "filter empty: ${kind?.name ?: "ALL"} -> $emptyText")
        }
    }

    /** 「全部」这一项的名字。 */
    internal fun allLabel(): String = activity.getString(R.string.bookshelf_filter_all)

    /** 五项筛选选项（全部 + 四类），每项后缀本数：全部 12 本、乐谱 3 本。 */
    internal fun filterOptions(): List<FilterOption> {
        val counts = mBooks.map { BookKinds.of(it.ext, it.kind) }.groupingBy { it }.eachCount()
        val option = { label: String, count: Int ->
            activity.getString(R.string.bookshelf_filter_option, label, count)
        }
        return listOf(FilterOption(null, option(allLabel(), mBooks.size))) +
            listOf(BookKind.MUSIC, BookKind.MATH, BookKind.BRAILLE, BookKind.DOCUMENT).map {
                FilterOption(it, option(filterKindLabel(it), counts[it] ?: 0))
            }
    }

    /** 筛选里的类型名：与卡片一致，唯独「数理化文档」在筛选里说成「数理化」（用户口径）。 */
    private fun filterKindLabel(kind: BookKind): String = when (kind) {
        BookKind.MATH -> activity.getString(R.string.bookshelf_filter_kind_math)
        else -> kindLabel(kind)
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
         * 长按条目 = 进入批量多选并把这一本选上（12-12 原逻辑）。
         *
         * 进入多选后长按只切换勾选，避免把「批量选书」误当成「打开单本菜单」；
         * 单本操作从底部「更多操作」进入居中对话框。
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

        /** 单入口：弹出「全部 / 乐谱 / 数理化 / 盲文电子书 / 普通文档」，每项带本数。 */
        override fun onFilterOpen() {
            dialog = BookshelfDialog.Filter(
                title = activity.getString(R.string.bookshelf_filter_title),
                options = filterOptions(),
            )
        }

        override fun onFilterPick(kind: BookKind?) {
            applyFilter(kind)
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
        if (uris.isEmpty()) return
        // 重复点击：上一批还在后台读 SAF / 写偏好，再起一批会让两批偏好写交错。
        if (importJob?.isActive == true) return
        val picked = uris.map { it.toString() }
        importJob = scope.launch {
            val tally = withContext(backgroundDispatcher) {
                val existing = loadBooks()
                val metadata = LinkedHashMap<String, ImportMetadata>(uris.size)
                for (uri in uris) {
                    // 权限持久化是 binder 调用，随元数据一起在后台做；失败只留痕，不阻断入架。
                    persistPermission(uri)
                    metadata[uri.toString()] = readImportMetadata(uri)
                }
                val plan = planBatchImport(
                    picked, existing, metadata, System.currentTimeMillis(), BOOK_LIMIT)
                saveBooks(plan.first)
                plan.second
            }
            // 协程已被取消（页面销毁）就不再碰界面状态与播报。
            ensureActive()
            refreshList()
            announceBatch(importSummary(tally))
        }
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
    // 存储（SharedPreferences：八段字符串集合，解码兼容五段/四段/两段）
    // ------------------------------------------------------------------

    private fun loadBooks(): List<ShelfBook> = decode(
        activity.getSharedPreferences(PREFS_NAME, Activity.MODE_PRIVATE)
            .getStringSet(KEY_BOOKS, null))

    private fun saveBooks(books: List<ShelfBook>) {
        activity.getSharedPreferences(PREFS_NAME, Activity.MODE_PRIVATE).edit()
            .putStringSet(KEY_BOOKS, encode(books)).apply()
    }

    /** 导入后加入书架：去重置顶、上限 [BOOK_LIMIT]。大小与类型在导入这一次就问清楚。 */
    private fun addBook(uri: Uri) {
        val uriText = uri.toString()
        val name = displayNameOf(uri) ?: uri.lastPathSegment?.substringAfterLast("/") ?: "file"
        addBook(
            uri = uriText,
            name = name,
            sizeBytes = sizeOf(uri),
            kind = BookKinds.of(extOf(uriText), null),
        )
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

    private fun addBook(uri: String, name: String, sizeBytes: Long, kind: BookKind?) {
        val books = loadBooks().toMutableList()
        books.removeAll { it.uri == uri }
        books.add(0, ShelfBook(
            uri = uri,
            name = name,
            ext = extOf(uri),
            openedAt = System.currentTimeMillis(),
            seq = nextSeq(books),
            sizeBytes = sizeBytes,
            kind = kind,
        ))
        while (books.size > BOOK_LIMIT) books.removeAt(books.size - 1)
        saveBooks(books)
    }

    /** provider 报的字节数；查不到返回 -1（列表里就不念大小，别念成 0）。 */
    private fun sizeOf(uri: Uri): Long = try {
        activity.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE)
            if (idx >= 0 && cursor.moveToFirst() && !cursor.isNull(idx)) cursor.getLong(idx) else -1L
        } ?: -1L
    } catch (e: SecurityException) {
        Log.w(TAG, "查询文件大小失败：${e.message}")
        -1L
    } catch (e: IllegalArgumentException) {
        Log.w(TAG, "查询文件大小失败：${e.message}")
        -1L
    }

    /**
     * 一本书的 SAF 元数据，后台线程读：显示名、大小、类型一次取齐。
     * 单本查询抛任何异常都不拖累整批——名字回退到 uri 末段，大小记 -1，类型仍按扩展名猜。
     */
    private fun readImportMetadata(uri: Uri): ImportMetadata {
        val uriText = uri.toString()
        val ext = extOf(uriText)
        val kind = BookKinds.of(ext, null)
        return runCatching {
            val name = displayNameOf(uri) ?: fallbackName(uriText)
            ImportMetadata(uriText, name, sizeOf(uri), kind)
        }.getOrElse { e ->
            Log.w(TAG, "读取文件元数据失败：${e.message}")
            ImportMetadata(uriText, fallbackName(uriText), -1L, kind)
        }
    }

    private fun removeBook(uri: String) {
        val books = loadBooks().filterNot { it.uri == uri }
        saveBooks(books)
        refreshList()
        Toast.makeText(activity, R.string.bookshelf_deleted, Toast.LENGTH_SHORT).show()
    }

    private fun renameBook(uri: String, newName: String) {
        // 用户改的名字写进 title 并标记为 USER：显示名归一是「标题优先」，写 title 才能盖住
        // 正文标题；USER 优先级最高，之后重开这本书记进来的首行/元数据都改不动它。
        val books = loadBooks().map {
            if (it.uri == uri) it.copy(title = newName, titleSource = TitleSource.USER) else it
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
         * uri 末段当书名兜底：去掉查询串与片段，末段为空时给「file」。
         * 纯字符串解析，不走 `Uri.parse`，可在 JVM 单测里验证。
         */
        internal fun fallbackName(uri: String): String =
            uri.substringBefore('?').substringBefore('#').substringAfterLast('/').ifEmpty { "file" }

        /**
         * 批量导入的纯计划：现有书架 + 选中 uri + 后台查到的元数据 → 落盘列表 + 计数。
         *
         * 不碰 Context / SAF / 偏好，可在 JVM 单测里验证顺序、去重、重名替换、上限挤掉。
         * 行为与原逐本 `addBook` 一致：倒序插首位（最终书架顺序 = 选取顺序），
         * 已在架上的 uri 先删旧条目再补新条目，序号取当前表最大 +1。
         */
        internal fun planBatchImport(
            picked: List<String>,
            existing: List<ShelfBook>,
            metadata: Map<String, ImportMetadata>,
            now: Long,
            limit: Int,
        ): Pair<List<ShelfBook>, BatchImportTally> {
            val wanted = picked.distinct()
            val tally = BatchImports.tally(wanted, existing.map { it.uri }.toSet(), limit)
            val books = existing.toMutableList()
            for (uri in wanted.reversed()) {
                books.removeAll { it.uri == uri }
                val meta = metadata[uri]
                val ext = extOf(uri)
                books.add(0, ShelfBook(
                    uri = uri,
                    name = meta?.name ?: fallbackName(uri),
                    ext = ext,
                    openedAt = now,
                    seq = nextSeq(books),
                    sizeBytes = meta?.sizeBytes ?: -1L,
                    kind = meta?.kind ?: BookKinds.of(ext, null),
                ))
            }
            while (books.size > limit) books.removeAt(books.size - 1)
            return books to tally
        }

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

        /** 九段编码：uri, name, ext, openedAt, seq, sizeBytes, kind, title, titleSource（老八段/五段/四段/两段照旧能读）。 */
        internal fun encode(books: List<ShelfBook>): Set<String> =
            books.map {
                "${it.uri}$SEP${it.name}$SEP${it.ext}$SEP${it.openedAt}$SEP${it.seq}" +
                    "$SEP${it.sizeBytes}$SEP${it.kind?.name.orEmpty()}$SEP${it.title}" +
                    "$SEP${if (it.titleSource == TitleSource.NONE) "" else it.titleSource.name}"
            }.toSet()

        /**
         * 解码：九段（2026-12）/ 八段 / 五段 / 四段（2026-11 前）/ 两段（最早）都能读，老用户不丢书。
         * 解出来立刻按 [RECENT_FIRST] 排序并去重 —— StringSet 不保证迭代顺序，
         * 「最近打开置顶」必须在解码这一步显式成立。
         */
        internal fun decode(set: Set<String>?): List<ShelfBook> {
            if (set == null) return emptyList()
            return set.mapNotNull { s ->
                val p = s.split(SEP)
                when {
                    p.size >= 9 -> ShelfBook(
                        p[0], p[1], p[2],
                        p[3].toLongOrNull() ?: 0L, p[4].toLongOrNull() ?: 0L,
                        p[5].toLongOrNull() ?: -1L,
                        bookKindOf(p[6]), p[7], titleSourceOf(p[8]))
                    p.size >= 8 -> ShelfBook(
                        p[0], p[1], p[2],
                        p[3].toLongOrNull() ?: 0L, p[4].toLongOrNull() ?: 0L,
                        p[5].toLongOrNull() ?: -1L,
                        bookKindOf(p[6]), p[7])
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

        /** 存的类型名读回枚举；空串/旧数据/以后删掉的枚举值都当「没记」处理，不崩。 */
        private fun bookKindOf(text: String): BookKind? =
            BookKind.entries.firstOrNull { it.name == text }

        /** 标题来源读回枚举；认不出来的按 [TitleSource.NONE]（等价「没记」）。 */
        private fun titleSourceOf(text: String): TitleSource =
            TitleSource.entries.firstOrNull { it.name == text } ?: TitleSource.NONE

        /**
         * 去掉扫描 PDF 早期留在书架里的临时 OCR 文本。
         *
         * 这些 `ocr-cache/pdf-ocr-时间戳.txt` 只是交给阅读器的中转文件，不是用户导入的书；
         * 现在正文归到原 PDF 名下，旧的重复条目顺手清掉（`ocr-shelf/` 里用户主动存的
         * 识字文本不匹配这个路径，不会被误删）。
         */
        fun removeTemporaryPdfOcrEntries(context: Activity) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Activity.MODE_PRIVATE)
            val list = decode(prefs.getStringSet(KEY_BOOKS, null))
            val kept = list.filterNot { isTemporaryPdfOcrUri(it.uri) }
            if (kept.size != list.size) {
                prefs.edit().putStringSet(KEY_BOOKS, encode(kept)).apply()
            }
        }

        /** 只认缓存目录里的 `pdf-ocr-*.txt` 中转文件，不碰用户主动存的书。 */
        internal fun isTemporaryPdfOcrUri(uri: String): Boolean =
            uri.contains("/ocr-cache/pdf-ocr-") && uri.endsWith(".txt")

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
                // 大小与类型是导入那一次查的，重开一本旧书不能把它们抹掉。
                sizeBytes = existing?.sizeBytes ?: -1L,
                kind = existing?.kind,
                title = existing?.title.orEmpty(),
                titleSource = existing?.titleSource ?: TitleSource.NONE,
            ))
            while (list.size > BOOK_LIMIT) list.removeAt(list.size - 1)
            prefs.edit().putStringSet(KEY_BOOKS, encode(list)).apply()
        }

        /**
         * 记下这本书的真实类型（音乐 / 数学）。
         *
         * 简谱是 `.txt`、数学是 `.docx`/`.epub`，扩展名都猜不出来；只有打开时走过
         * 对应通道才知道。记事本里没这本书（用户直接打开、没导入过书架）就先不记。
         */
        fun recordKind(context: Activity, uri: String, kind: BookKind) {
            updateBook(context, uri) { it.copy(kind = kind) }
        }

        /**
         * 记下书名标题，并记来路（首行 / 元数据 / 用户改名）。
         *
         * 只有比原来优先级更高才写得进去：首行 < 元数据 < 用户改名。
         * 因此用户改过的名字永不被 `<work-title>` 或正文首行顶回去。
         */
        fun recordTitle(context: Activity, uri: String, title: String, source: TitleSource) {
            if (title.isBlank() || source == TitleSource.NONE) return
            updateBook(context, uri) {
                val keep = it.title.isNotBlank() && !titleSourceWins(source, it.titleSource)
                if (keep) it else it.copy(title = title.trim(), titleSource = source)
            }
        }

        /**
         * 普通文档：正文首行当标题（规则见 `bookshelf/DocTitles`，保守排除简谱/公式/章节号）。
         *
         * 只在「没有更高优先级的标题」且类型不是乐谱/数理化时启用：音乐与数学书的第一行
         * 常是谱例或题目，拿来当书名只会误导。
         */
        fun recordFirstLineTitle(context: Activity, uri: String, text: String, ext: String) {
            val existing = decode(context.getSharedPreferences(PREFS_NAME, Activity.MODE_PRIVATE)
                .getStringSet(KEY_BOOKS, null)).firstOrNull { it.uri == uri } ?: return
            if (existing.titleSource.weight >= TitleSource.METADATA.weight) return
            val kind = BookKinds.of(existing.ext.ifEmpty { ext }, existing.kind)
            if (kind == BookKind.MUSIC || kind == BookKind.MATH) return
            val title = DocTitles.firstLineTitle(text) ?: return
            recordTitle(context, uri, title, TitleSource.FIRST_LINE)        }

        private fun updateBook(context: Activity, uri: String, transform: (ShelfBook) -> ShelfBook) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Activity.MODE_PRIVATE)
            val list = decode(prefs.getStringSet(KEY_BOOKS, null))
            if (list.none { it.uri == uri }) return
            prefs.edit().putStringSet(KEY_BOOKS, encode(list.map { if (it.uri == uri) transform(it) else it }))
                .apply()
        }
    }
}
