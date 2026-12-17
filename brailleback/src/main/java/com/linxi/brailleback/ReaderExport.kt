/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 阅读器导出：格式/版面选择、版面偏好读写、后台编码写盘与成功/失败播报、书名取定。
 * 同包扩展函数，状态字段仍留在 BrailleReaderActivity；不引入 DI 框架。
 */

package com.linxi.brailleback

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import com.googlecode.eyesfree.utils.SettingsStore
import com.linxi.brailleback.audit.AuditIssue
import com.linxi.brailleback.audit.AuditReport
import com.linxi.brailleback.audit.ExportAuditAdapter
import com.linxi.brailleback.compose.ReaderDialog
import com.linxi.brailleback.export.ExportPlan
import com.linxi.brailleback.export.ExportRuntime
import com.linxi.brailleback.export.ExportSettingsComposeActivity
import com.linxi.brailleback.export.ExportSettingsStore
import com.linxi.brailleback.reader.ReaderChapters
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun BrailleReaderActivity.exportFormatLabelRes(format: BrailleExportFormat): Int = when (format) {
        BrailleExportFormat.BRF -> R.string.braille_reader_export_fmt_brf
        BrailleExportFormat.BRL -> R.string.braille_reader_export_fmt_brl
        BrailleExportFormat.UNICODE_TXT -> R.string.braille_reader_export_fmt_utf
        BrailleExportFormat.HANZI_TXT -> R.string.braille_reader_export_fmt_hanzi
        BrailleExportFormat.ORIGINAL -> R.string.braille_reader_export_fmt_orig
        BrailleExportFormat.TOC_BRF -> R.string.braille_reader_export_fmt_toc
    }

internal fun BrailleReaderActivity.exportFormatDescRes(format: BrailleExportFormat): Int = when (format) {
        BrailleExportFormat.BRF -> R.string.braille_reader_export_fmt_brf_desc
        BrailleExportFormat.BRL -> R.string.braille_reader_export_fmt_brl_desc
        BrailleExportFormat.UNICODE_TXT -> R.string.braille_reader_export_fmt_utf_desc
        BrailleExportFormat.HANZI_TXT -> R.string.braille_reader_export_fmt_hanzi_desc
        BrailleExportFormat.ORIGINAL -> R.string.braille_reader_export_fmt_orig_desc
        BrailleExportFormat.TOC_BRF -> R.string.braille_reader_export_fmt_toc_desc
    }

/** 导出取消：无论后台在预检还是写盘，都先置协作式取消标记并切到「正在取消」提示。 */
internal fun BrailleReaderActivity.cancelExport() {
        if (!mExporting) {
            dismissExportProgress()
            return
        }
        if (mExportCancelled) return
        mExportCancelled = true
        val message = getString(R.string.braille_reader_export_cancelling)
        val current = readerDialog
        if (current is ReaderDialog.ExportProgress) {
            readerDialog = current.copy(message = message, cancelEnabled = false)
        } else {
            showExportProgress(message, progress = null, cancelEnabled = false)
        }
        announce(message)
    }

/** 导出进度对话框：有百分比就给确定进度，否则给不确定进度。 */
internal fun BrailleReaderActivity.showExportProgress(
        message: String,
        progress: Float?,
        cancelEnabled: Boolean = true,
    ) {
        readerDialog = ReaderDialog.ExportProgress(
            title = getString(R.string.braille_reader_export_progress_title),
            message = message,
            cancelLabel = getString(R.string.braille_reader_export_cancel_action),
            progress = progress,
            cancelEnabled = cancelEnabled,
        )
    }

/** 只关闭本链路自己的进度对话框，不误关用户可能新开的别的弹窗。 */
internal fun BrailleReaderActivity.dismissExportProgress() {
        if (readerDialog is ReaderDialog.ExportProgress) readerDialog = null
    }

/** 预检阶段取消：尚未选保存位置也没有目标文件，直接收尾播报。 */
private fun BrailleReaderActivity.finishExportCancelledBeforeWrite() {
        dismissExportProgress()
        mExporting = false
        mExportCancelled = false
        announce(getString(R.string.braille_reader_export_cancelled))
        Toast.makeText(this, R.string.braille_reader_export_cancelled,
            Toast.LENGTH_SHORT).show()
    }

/**
 * 导出入口：只读展示设置里的当期取值，给「开始导出」与「回设置页」两条路。
 *
 * 为什么不再在这里选格式、选版面：这两项都进了「盲文导出设置」，页内再留一套
 * 就会出现「设置写 16 方、这次导出按 30 方」的分裂。要改就回设置页改（第 2 条）。
 */
internal fun BrailleReaderActivity.showExportSetup() {
        val plan = exportPlan()
        val pages = getString(
            if (plan.pageNumbers) R.string.braille_reader_export_setup_pages_on
            else R.string.braille_reader_export_setup_pages_off)
        val start = getString(
            R.string.braille_reader_export_setup_start,
            getString(exportFormatLabelRes(plan.format)),
            plan.columns,
            plan.linesPerPage,
            pages,
        )
        readerDialog = ReaderDialog.ExportFormat(
            getString(R.string.braille_reader_export_setup_title),
            listOf(start, getString(R.string.braille_reader_export_setup_edit)),
            listOf(
                getString(exportFormatDescRes(plan.format)),
                getString(R.string.braille_reader_export_setup_edit_desc),
            ),
            followNote(plan),
        )
    }

/** 对话框选完：0 = 按设置开始导出，1 = 去设置页改；其余一律关掉。 */
internal fun BrailleReaderActivity.onExportPicked(index: Int) {
        when (index) {
            0 -> startExportBySettings()
            1 -> {
                readerDialog = null
                startActivity(Intent(this, ExportSettingsComposeActivity::class.java))
            }
            else -> readerDialog = null
        }
    }

/** 按设置直接起导出：格式、版面、页码在进线程前一次定死，中途不再变。 */
internal fun BrailleReaderActivity.startExportBySettings() {
        readerDialog = null
        mExportCancelled = false
        val plan = exportPlan()
        pendingFormat = plan.format
        when (plan.format) {
            // 这三条各有自己的写盘路径，不看版面也不看页码。
            BrailleExportFormat.ORIGINAL -> startOriginalExport()
            BrailleExportFormat.HANZI_TXT -> startHanziExport()
            BrailleExportFormat.TOC_BRF -> startTocExport()
            else -> startExport(plan.format)
        }
    }

/** 当期导出方案：格式/方数/行数/页码一律以「盲文导出设置」为准。 */
internal fun BrailleReaderActivity.exportPlan(): ExportPlan =
        ExportRuntime.plan(ExportSettingsStore.load(this), mReportedCells)

/** 弹窗顶部那句「方数从哪来」：实时方数 / 未连接回落 / 固定方数三种说法。 */
internal fun BrailleReaderActivity.followNote(plan: ExportPlan): String = when {
        plan.liveCells != null ->
            getString(R.string.braille_reader_export_setup_hint_live, plan.liveCells)
        plan.followFallback ->
            getString(R.string.braille_reader_export_setup_hint_fallback, plan.columns)
        else -> getString(R.string.braille_reader_export_setup_hint_fixed, plan.columns)
    }

    /**
     * 导出折行方式：按词 / 按方数 / 不折行，默认按词。
     *
     * 旧版本只存了一个布尔开关（`KEY_EXPORT_WORD_WRAP`），
     * 升级用户第一次进来时按它折算成两档，之后一律读新键。
     */
internal fun BrailleReaderActivity.exportWrapMode(): BrailleWrapMode {
        val prefs = SettingsStore.get(this)
        val saved = prefs.getString(BrailleReaderActivity.KEY_EXPORT_WRAP_MODE, null)
        if (saved != null) {
            return BrailleWrapMode.entries.firstOrNull { it.name == saved } ?: BrailleWrapMode.WORD
        }
        return if (prefs.getBoolean(BrailleReaderActivity.KEY_EXPORT_WORD_WRAP, true)) {
            BrailleWrapMode.WORD
        } else {
            BrailleWrapMode.CELL
        }
    }

/** 导出使用的版面：取设置（跟随点显时取实时方数，未连接回落 40 方）。 */
internal fun BrailleReaderActivity.resolvedGeometry(): PageGeometry = exportPlan().geometry

/** 导出页码：以设置里的「页码」一项为准（BRF 每页印「第 X 页」）。 */
internal fun BrailleReaderActivity.pageNumbersEnabled(): Boolean = exportPlan().pageNumbers

/**
 * 页眉生成器：把「第 N 页」正向译成盲文点位，交给编码层按 NABCC 回写。
 *
 * 为什么不用资源里写死的点阵：中文盲文「第」「页」和数符都随翻译表走，
 * 写死一份点阵等于绕开用户当前的表，换表后就对不上了。
 *
 * 只在 BRF 导出时使用（只有 BRF 分页）；翻译服务没就绪就返回 null，
 * 由调用方退回「无页码」的版面——总比导出一份页眉全是问号的文件强。
 */
internal fun BrailleReaderActivity.pageHeaderProvider(): ((Int) -> String)? {
        if (!pageNumbersEnabled()) return null
        val translator = mTranslatorManager.getTranslator() ?: return null
        val template = getString(R.string.braille_reader_export_page_label)
        val cache = HashMap<Int, String>()
        return { page ->
            cache.getOrPut(page) {
                val cells = translator.translate(template.format(page), 0)?.cells
                buildString {
                    cells?.forEach { byte ->
                        append((0x2800 + (byte.toInt() and 0x3F)).toChar())
                    }
                }
            }
        }
    }

internal fun BrailleReaderActivity.startExport(format: BrailleExportFormat) {
        // 原文件另存不排版、不分页，版面弹窗与页数播报对它都没有意义。
        if (format == BrailleExportFormat.ORIGINAL) {
            startOriginalExport()
            return
        }
        if (mExporting || isFinishing) return
        mExporting = true
        mExportCancelled = false
        pendingFormat = format
        val geometry = resolvedGeometry()
        // 折行方式同样在进线程前定死：页数播报和实际写盘必须按同一档折行，
        // 「不折行」时一段只算一行，页数和折行档对不上就会播报一个假页数。
        val wrapMode = exportWrapMode()
        // 页码也是进线程前定死：页眉占一行，页数、体检、写盘三处要用同一个容量。
        // 只有 BRF 分页，其余格式没有页可言，不做页眉。
        val header = if (format == BrailleExportFormat.BRF) pageHeaderProvider() else null
        val base = BrailleExporter.sanitizeFileName(currentBookName())
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.getDefault())
            .format(Date())
        val initialName = "$base$stamp.${format.extension}"

        // 播报要报「按这个版面共多少页」，得先把流铺成文本。
        // 大书的展开与页数预估一起放后台，并显示可取消的进度对话框。
        val streamSnapshot = mStream
        // 列表项的格序号也在主线程拍快照：页数播报、体检、写盘三处必须认同一份列表。
        val listCells = ListIndent.startCells(
            mSourceText, mCellSpans, mCellSpans?.size ?: 0, mDocumentLayout?.listStartOffsets)
        // 避头尾规则表同样进线程前拍快照：页数预估要和写盘按同一张表折行，
        // 否则预览页数会按「无避头尾」算，与文件里的真实页数对不上。
        val previewRules = mCellSpans?.let {
            BrailleBreakRules.fromCellSources(it.size, mSourceText, it)
        }
        showExportProgress(
            getString(R.string.braille_reader_export_progress_preparing),
            progress = null,
            cancelEnabled = true,
        )
        fun proceed(pages: Int) {
            if (isFinishing) {
                dismissExportProgress()
                mExporting = false
                return
            }
            if (mExportCancelled) {
                finishExportCancelledBeforeWrite()
                return
            }
            announce(getString(R.string.braille_reader_export_geometry_preview,
                geometry.columns, geometry.linesPerPage, pages))
            Toast.makeText(this, R.string.braille_reader_export_preparing,
                Toast.LENGTH_SHORT).show()
            when (format) {
                BrailleExportFormat.BRF -> brfExportLauncher.launch(initialName)
                BrailleExportFormat.BRL,
                BrailleExportFormat.UNICODE_TXT -> textExportLauncher.launch(initialName)
                // 已在函数开头分派给 startOriginalExport / startHanziExport / startTocExport，走不到这里。
                BrailleExportFormat.ORIGINAL,
                BrailleExportFormat.HANZI_TXT,
                BrailleExportFormat.TOC_BRF -> Unit
            }
        }
        Thread {
            val text = try {
                streamSnapshot.sliceOf(0)
            } catch (e: Exception) {
                Log.w(BrailleReaderActivity.LOG_TAG, "导出流展开失败: ${e.message}")
                runOnUiThread {
                    dismissExportProgress()
                    exportFail()
                }
                return@Thread
            }
            val pages = try {
                BrailleExporter.pageCount(
                    text, geometry, wrapMode, header != null, listCells, previewRules,
                    isCancelled = { mExportCancelled || isFinishing })
            } catch (e: ExportCancelledException) {
                Log.w(BrailleReaderActivity.LOG_TAG, "导出页数预检已取消: ${e.message}")
                runOnUiThread {
                    if (isFinishing) {
                        dismissExportProgress()
                        mExporting = false
                    } else {
                        finishExportCancelledBeforeWrite()
                    }
                }
                return@Thread
            } catch (e: Exception) {
                Log.w(BrailleReaderActivity.LOG_TAG, "导出页数估算失败: ${e.message}")
                0
            }
            runOnUiThread { proceed(pages) }
        }.start()
    }

/**
 * 原文件另存的文件名：书名（复用编码层同一套清洗）+ 时间戳 + 源文件扩展名。
 *
 * 扩展名只接受字母数字、长度 1..8：源文件名不带扩展名时宁可不带点，
 * 也不把 `book` 或 `content` 这种路径片段当后缀拼进去。
 */
internal fun originalExportName(bookName: String, sourceName: String?, stamp: String): String {
    val base = BrailleExporter.sanitizeFileName(bookName)
    val ext = sourceName
        ?.substringAfterLast('.', "")
        ?.lowercase(Locale.ROOT)
        ?.takeIf { it.length in 1..8 && it.all { c -> c.isLetterOrDigit() } }
    return if (ext != null) "$base$stamp.$ext" else base + stamp
}

/**
 * 原文件另存：把当前书的源文件逐字节复制出去，不解码、不折行、不转码。
 *
 * 这是唯一能拿到「原版」的导出路径。阅读流在装载时已按点显器方数重排，
 * 编码层再按导出版面折一次行——原书的换行与行宽在那两步里就没了，
 * 只有直接复制源文件字节才叫原版。
 *
 * 从翻译缓存恢复的书没有源文件（[mFileUri] 为空），这里不做假：明确播报没有原文件。
 */
internal fun BrailleReaderActivity.startOriginalExport() {
        if (mExporting || isFinishing) return
        val source = mFileUri
        if (source == null) {
            announce(getString(R.string.braille_reader_export_orig_no_source))
            Toast.makeText(this, R.string.braille_reader_export_orig_no_source,
                Toast.LENGTH_LONG).show()
            return
        }
        mExporting = true
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.getDefault()).format(Date())
        originalExportLauncher.launch(originalExportName(
            bookName = currentBookName(),
            sourceName = mFileName ?: source.lastPathSegment,
            stamp = stamp,
        ))
    }

/** 原文件字节原样复制到 SAF 目标；不跑体检（体检按阅读流建行，和原文件无关）。 */
internal fun BrailleReaderActivity.onOriginalExportUri(uri: Uri?) {
        val source = mFileUri
        if (isFinishing || source == null) {
            mExporting = false
            announce(getString(R.string.braille_reader_export_orig_no_source))
            return
        }
        if (uri == null) {
            mExporting = false
            announce(getString(R.string.braille_reader_export_cancelled))
            Toast.makeText(this, R.string.braille_reader_export_cancelled,
                Toast.LENGTH_SHORT).show()
            return
        }
        val resolver = contentResolver
        Thread {
            val bytes = try {
                var copied = 0L
                resolver.openInputStream(source)?.use { input ->
                    resolver.openOutputStream(uri)?.use { output ->
                        copied = input.copyTo(output)
                    } ?: throw IOException("openOutputStream returned null")
                } ?: throw IOException("openInputStream returned null")
                copied
            } catch (e: Exception) {
                Log.w(BrailleReaderActivity.LOG_TAG, "原文件另存失败: ${e.message}")
                null
            }
            runOnUiThread {
                mExporting = false
                if (bytes == null) {
                    exportFail()
                } else {
                    val message = getString(R.string.braille_reader_export_orig_done,
                        uri.lastPathSegment ?: "")
                    announce(message)
                    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

internal fun BrailleReaderActivity.onExportUri(uri: Uri?) {
        if (isFinishing) {
            dismissExportProgress()
            mExporting = false
            return
        }
        if (uri == null) {
            dismissExportProgress()
            mExporting = false
            announce(getString(R.string.braille_reader_export_cancelled))
            Toast.makeText(this, R.string.braille_reader_export_cancelled,
                Toast.LENGTH_SHORT).show()
            return
        }
        val format = pendingFormat ?: BrailleExportFormat.BRF
        // 后台线程不碰 Activity 状态：先把版面、折行、页眉与阅读流快照定死再进线程。
        // 体检与写盘必须看同一份流：导出期间在别处换书会改写这些字段。
        val geometry = resolvedGeometry()
        val wrapMode = exportWrapMode()
        val streamSnapshot = mStream
        val cellSources = mCellSpans
        val sourceText = mSourceText
        val layout = mDocumentLayout
        val header = if (format == BrailleExportFormat.BRF) pageHeaderProvider() else null
        val breakRules = cellSources?.let {
            BrailleBreakRules.fromCellSources(it.size, sourceText, it)
        }
        val listCells = ListIndent.startCells(
            sourceText, cellSources, cellSources?.size ?: 0, layout?.listStartOffsets)
        val job = ExportJob(
            uri = uri,
            format = format,
            geometry = geometry,
            wrapMode = wrapMode,
            header = header,
            snapshot = ExportSnapshot(streamSnapshot, cellSources, sourceText, listCells, breakRules),
        )
        showExportProgress(
            getString(R.string.braille_reader_export_progress_message, 0),
            progress = 0f,
            cancelEnabled = true,
        )
        runExportJob(job)
    }

/** 一次导出的全部快照：后台线程只读这些字段，不再回看 Activity。 */
private class ExportJob(
    val uri: Uri,
    val format: BrailleExportFormat,
    val geometry: PageGeometry,
    val wrapMode: BrailleWrapMode,
    val header: ((Int) -> String)?,
    val snapshot: ExportSnapshot,
)

private class ExportSnapshot(
    val stream: CharSequence,
    val cellSources: List<CellSource>?,
    val sourceText: String,
    val listCells: Set<Int>,
    val breakRules: BrailleBreakRules?,
)

private sealed interface ExportWriteOutcome {
    data class Success(val result: BrailleExportResult) : ExportWriteOutcome
    data class Cancelled(val cleaned: Boolean) : ExportWriteOutcome
    data object Failed : ExportWriteOutcome
}

/** 后台导出主线：展开流 → 流式写盘 → 成功后流式体检；失败/取消回主线程收尾。 */
private fun BrailleReaderActivity.runExportJob(job: ExportJob) {
        Thread {
            // 紧凑流在这里展开成文本；阳光 PUA 点位在这里统一换成 Unicode 盲文，
            // 写盘与体检必须看同一份编码，否则格数与行列对不上。
            val stream = BrailleExporter.normalizeStream(job.snapshot.stream.sliceOf(0))
            when (val outcome = writeStreamingExport(job, stream)) {
                is ExportWriteOutcome.Success ->
                    runExportAuditAndFinish(job, stream, outcome.result)
                is ExportWriteOutcome.Cancelled ->
                    runOnUiThread { finishExportCancelled(outcome.cleaned) }
                ExportWriteOutcome.Failed ->
                    runOnUiThread {
                        dismissExportProgress()
                        exportFail()
                    }
            }
        }.start()
    }

/**
 * 流式写盘：逐段落盘并回报进度；取消时删除 SAF 半成品，失败时清理已打开的半成品。
 * 这里返回结构化结果，主线程收尾与 UI 状态更新分离开，避免单个方法过长过复杂。
 */
private fun BrailleReaderActivity.writeStreamingExport(
        job: ExportJob,
        stream: String,
    ): ExportWriteOutcome {
        val uri = job.uri
        // 协作式取消：编码 / 写盘在段落、分页与文本批次边界复查；页面销毁或外部
        // 置取消标记后，下一个边界即中止，不会把整本书编码完才响应。
        val cancelled = { mExportCancelled || isFinishing }
        val onProgress = exportProgressReporter(stream.length)
        var outputOpened = false
        return try {
            val result = contentResolver.openOutputStream(uri)?.use { out ->
                outputOpened = true
                val charset = if (job.format == BrailleExportFormat.BRF) {
                    StandardCharsets.US_ASCII
                } else {
                    StandardCharsets.UTF_8
                }
                // 流式逐段落盘：不在堆里攒整份输出串与整份字节数组，
                // 大书常驻内存只剩「当前页 / 行 / 一个文本批次」。
                BrailleExporter.exportStreaming(
                    stream, job.format, job.geometry, job.wrapMode,
                    job.snapshot.breakRules, job.header, job.snapshot.listCells,
                    isCancelled = cancelled,
                    onProgress = onProgress,
                ) { text ->
                    out.write(text.toByteArray(charset))
                }
            } ?: throw IOException("openOutputStream returned null")
            ExportWriteOutcome.Success(result)
        } catch (e: ExportCancelledException) {
            // 取消时不管文件写到哪一步都删掉半成品，避免留下截断的盲文文件。
            val cleaned = ExportFileCleanup.deletePartial(contentResolver, uri)
            Log.w(BrailleReaderActivity.LOG_TAG, "导出已取消，半成品清理=$cleaned", e)
            ExportWriteOutcome.Cancelled(cleaned)
        } catch (e: Exception) {
            val cleaned = if (outputOpened) {
                ExportFileCleanup.deletePartial(contentResolver, uri)
            } else {
                false
            }
            Log.w(BrailleReaderActivity.LOG_TAG,
                "导出写盘失败（半成品清理=$cleaned）: ${e.message}")
            ExportWriteOutcome.Failed
        }
    }

/** 进度回调：按字符比例节流投递到主线程，只更新本链路自己的进度对话框。 */
private fun BrailleReaderActivity.exportProgressReporter(totalChars: Int): (Int) -> Unit {
        var lastReportedPercent = -1
        var lastReportMs = 0L
        return { done ->
            val percent = ExportProgress.percent(done, totalChars)
            val now = SystemClock.elapsedRealtime()
            if (ExportProgress.shouldReport(lastReportedPercent, percent, now - lastReportMs)) {
                lastReportedPercent = percent
                lastReportMs = now
                runOnUiThread {
                    if (mExporting && !mExportCancelled && !isFinishing &&
                        readerDialog is ReaderDialog.ExportProgress) {
                        showExportProgress(
                            getString(R.string.braille_reader_export_progress_message, percent),
                            progress = percent / 100f,
                            cancelEnabled = true,
                        )
                    }
                }
            }
        }
    }

/** 写盘阶段取消已清理半成品后回主线程收尾播报。 */
private fun BrailleReaderActivity.finishExportCancelled(cleaned: Boolean) {
        dismissExportProgress()
        mExporting = false
        mExportCancelled = false
        val message = getString(
            if (cleaned) R.string.braille_reader_export_cancelled_cleaned
            else R.string.braille_reader_export_cancelled)
        announce(message)
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

/** 写盘成功后做流式体检，再回主线程播报；体检失败不影响已写好的文件。 */
private fun BrailleReaderActivity.runExportAuditAndFinish(
        job: ExportJob,
        stream: String,
        result: BrailleExportResult,
    ) {
        val format = job.format
        try {
            // 纯文本导出不折行、不插换页符，按版面切行只会报出文件里根本没有的问题。
            val audit = if (format == BrailleExportFormat.UNICODE_TXT) {
                null
            } else {
                runOnUiThread {
                    if (mExporting && !isFinishing) {
                        showExportProgress(
                            getString(R.string.braille_reader_export_progress_checking),
                            progress = null,
                            cancelEnabled = false,
                        )
                    }
                }
                // 页眉占了每页第一行：体检的「页内行号」必须按正文容量算。
                val auditGeometry = if (job.header != null && format == BrailleExportFormat.BRF) {
                    job.geometry.copy(
                        linesPerPage = (job.geometry.linesPerPage - 1).coerceAtLeast(1))
                } else {
                    job.geometry
                }
                ExportAuditOutcome(
                    report = auditReport(
                        stream,
                        job.snapshot.cellSources,
                        job.snapshot.sourceText,
                        auditGeometry,
                        job.wrapMode,
                        job.snapshot.listCells,
                    ),
                    paginated = format == BrailleExportFormat.BRF,
                    linesPerPage = auditGeometry.linesPerPage,
                )
            }
            runOnUiThread {
                dismissExportProgress()
                exportSuccess(job.uri, result, audit)
            }
        } catch (e: Exception) {
            Log.w(BrailleReaderActivity.LOG_TAG, "导出体检收尾失败: ${e.message}")
            runOnUiThread {
                dismissExportProgress()
                exportFail()
            }
        }
    }

/**
 * 体检结论连同「这份文件有没有页」的排版事实。
 *
 * 为什么要把排版事实一起带出来：只有 BRF 插换页符（见 BrailleExporter），BRL 是连续行，
 * 对 BRL 报「第 X 页」等于报了个编出来的页码；宁可只报行号。
 */
internal data class ExportAuditOutcome(
    /** null 表示体检没跑完（异常），与「跑了且干净」必须能区分开。 */
    val report: AuditReport?,
    /** 导出的文件里是否真有分页（BRF 才有）。 */
    val paginated: Boolean,
    /** 本次版面的每页行数：不分页的格式要靠它把页内行号还原成连续行号。 */
    val linesPerPage: Int,
)

/**
 * 导出体检：按本次真实版面与折行方式逐段折行并流式统计五类检查，
 * 不再整本重建 `AuditInput.paragraphs` 行模型。
 *
 * 只在后台线程调用。入参是进线程前拍好的快照，不读 Activity 字段。
 * 体检自身出任何问题都不能牵连「文件已导出成功」这件事，所以异常一律吞掉并记日志，
 * 返回 null 由调用方播报「体检没做完」——不能让盲用户以为「没跑」等于「干净」。
 */
private fun BrailleReaderActivity.auditReport(
        stream: String,
        cellSources: List<CellSource>?,
        sourceText: String,
        geometry: PageGeometry,
        wrapMode: BrailleWrapMode,
        listCells: Set<Int> = emptySet(),
    ): AuditReport? = try {
        ExportAuditAdapter.audit(
            stream = stream,
            geometry = geometry,
            wrapMode = wrapMode,
            cellSources = cellSources,
            sourceText = sourceText,
            listCells = listCells,
        )
    } catch (e: Exception) {
        Log.w(BrailleReaderActivity.LOG_TAG, "导出体检失败: ${e.message}")
        null
    }

internal fun BrailleReaderActivity.exportSuccess(
        uri: Uri,
        result: BrailleExportResult,
        audit: ExportAuditOutcome? = null,
    ) {
        dismissExportProgress()
        mExporting = false
        mExportCancelled = false
        val warnings = buildList {
            if (result.unmappableCells > 0) {
                add(getString(R.string.braille_reader_export_warn_unmappable,
                    result.unmappableCells))
            }
            if (result.droppedChars > 0) {
                add(getString(R.string.braille_reader_export_warn_dropped,
                    result.droppedChars))
            }
            if (result.eightDotCells > 0) {
                add(getString(R.string.braille_reader_export_warn_eightdot,
                    result.eightDotCells))
            }
        }
        val fileName = uri.lastPathSegment ?: ""
        val issues = audit?.report?.issues.orEmpty()
        val kindCount = issues.map { it.kind }.distinct().size
        val message = buildString {
            append(getString(R.string.braille_reader_export_done, fileName))
            if (warnings.isNotEmpty()) {
                append("；").append(warnings.joinToString("；"))
            }
            when {
                // 体检汇总与导出计数并成同一句：同一件事不念两遍。
                // 不在这里说「清单已打开」：弹窗是下一步才设的，中间出错就成了假话。
                kindCount > 0 -> append("；").append(
                    getString(R.string.braille_reader_audit_summary, kindCount, issues.size))
                // 「没跑完」和「干净」必须是两句不同的话。
                audit != null && audit.report == null -> append("；").append(
                    getString(R.string.braille_reader_audit_skipped))
            }
        }
        announce(message)
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        if (kindCount > 0 && audit != null) {
            showAuditList(issues, audit.paginated, audit.linesPerPage)
        }
    }

/** 单类问题最多列这么多条：读屏要逐条念，清单太长就没法用。 */
private const val AUDIT_ROWS_PER_KIND = 20

/** 检查器已写在句首的「第 X 页第 Y 行」，摘掉后再按统一口径念一遍。 */
private val AUDIT_LOCATION_PREFIX = Regex("^第 \\d+ 页第 \\d+ 行")

/**
 * 「第几页第几行」→ 文件里的连续行号（1 起）。
 *
 * 给不分页的导出格式（BRL）用：那边只有连续行，报页号就是编数据。
 */
internal fun auditContinuousLine(page: Int, lineInPage: Int, linesPerPage: Int): Int =
    (page - 1) * linesPerPage + lineInPage

/** 逐条详情：复用 ListDialog 只读模式，不另造控件。 */
private fun BrailleReaderActivity.showAuditList(
        issues: List<AuditIssue>,
        paginated: Boolean,
        linesPerPage: Int,
    ) {
        val labels = ArrayList<String>()
        var index = 0
        issues.groupBy { it.kind }.forEach { (_, group) ->
            group.take(AUDIT_ROWS_PER_KIND).forEach { issue ->
                index++
                labels += auditRowLabel(issue, index, issues.size, paginated, linesPerPage)
            }
            val omitted = group.size - AUDIT_ROWS_PER_KIND
            if (omitted > 0) {
                labels += getString(R.string.braille_reader_audit_omitted, omitted)
            }
        }
        // 标题不带计数：类数与条数已经由播报句说过一遍，弹窗再念同样数字就是第二遍。
        readerDialog = ReaderDialog.AuditReport(
            title = getString(R.string.braille_reader_audit_title),
            labels = labels,
            closeLabel = getString(R.string.braille_reader_audit_close),
        )
    }

/**
 * 一条问题念成「第 N 条，共 M 条，第 X 页第 Y 行，<描述>」。
 *
 * 三种定位口径：
 * - 有页（BRF）：报页号 + 页内行号；
 * - 无页（BRL）：只报文件里的连续行号，页内行号按每页行数还原成全篇行号；
 * - 无定位（缩写密度这类整篇统计）：只报条号与描述。
 */
private fun BrailleReaderActivity.auditRowLabel(
        issue: AuditIssue,
        index: Int,
        total: Int,
        paginated: Boolean,
        linesPerPage: Int,
    ): String {
        val body = issue.message.replaceFirst(AUDIT_LOCATION_PREFIX, "").trim()
        val page = issue.page
        val line = issue.line
        return when {
            page != null && line != null && paginated ->
                getString(R.string.braille_reader_audit_item, index, total, page, line, body)
            page != null && line != null ->
                getString(R.string.braille_reader_audit_item_line, index, total,
                    auditContinuousLine(page, line, linesPerPage), body)
            else -> getString(R.string.braille_reader_audit_item_noline, index, total, body)
        }
    }

/**
 * 汉字版导出：把当前阅读流交给反译引擎，逐词反译后写 UTF-8 文本。
 *
 * 与盲文导出刻意分成两条路径：那边是「点位 → 字节」的排版问题（版面、折行、分页），
 * 这边是「点位 → 汉字」的语义问题，共用同一套版面弹窗只会把两套口径缠在一起。
 *
 * 翻译服务是异步绑定的：没就绪时明确说「不能反译」，不能导出一个只有问号的文件。
 */
internal fun BrailleReaderActivity.startHanziExport() {
        if (mExporting || isFinishing) return
        if (mTranslatorManager.getTranslator() == null) {
            announce(getString(R.string.braille_reader_export_hanzi_no_translator))
            Toast.makeText(this, R.string.braille_reader_export_hanzi_no_translator,
                Toast.LENGTH_LONG).show()
            return
        }
        mExporting = true
        pendingFormat = BrailleExportFormat.HANZI_TXT
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.getDefault()).format(Date())
        hanziExportLauncher.launch(
            "${BrailleExporter.sanitizeFileName(currentBookName())}$stamp.txt")
    }

/**
 * 汉字版写盘：反译在后台线程做（整本书可能上百万格），写盘与播报回主线程。
 *
 * 文件第一行是汇总「共 N 处不确定，已标出」——用 N2 的秤做「导出 → 反译 → 比对」时，
 * 这一行就是第一道零人工筛子：0 处才有可能逐字对上，非 0 直接送人工。
 */
internal fun BrailleReaderActivity.onHanziExportUri(uri: Uri?) {
        if (isFinishing) {
            mExporting = false
            return
        }
        if (uri == null) {
            mExporting = false
            announce(getString(R.string.braille_reader_export_cancelled))
            Toast.makeText(this, R.string.braille_reader_export_cancelled,
                Toast.LENGTH_SHORT).show()
            return
        }
        val translator = mTranslatorManager.getTranslator()
        if (translator == null) {
            mExporting = false
            announce(getString(R.string.braille_reader_export_hanzi_no_translator))
            Toast.makeText(this, R.string.braille_reader_export_hanzi_no_translator,
                Toast.LENGTH_LONG).show()
            return
        }
        // 进线程前拍快照：转换途中换书会改写 mStream，导出的就不是用户看见的那一本了。
        val streamSnapshot = mStream
        Thread {
            val converted = try {
                BrailleBackTranslation.toHanzi(
                    BrailleExporter.normalizeStream(streamSnapshot.sliceOf(0)),
                ) { cells -> translator.backTranslate(cells) }
            } catch (e: Exception) {
                Log.w(BrailleReaderActivity.LOG_TAG, "汉字版反译失败: ${e.message}")
                null
            }
            if (converted == null) {
                runOnUiThread { exportFail() }
                return@Thread
            }
            val header = if (converted.uncertainCount > 0) {
                getString(R.string.braille_reader_export_hanzi_header, converted.uncertainCount)
            } else {
                getString(R.string.braille_reader_export_hanzi_header_clean)
            }
            try {
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write("$header\n${converted.text}\n".toByteArray(StandardCharsets.UTF_8))
                } ?: throw IOException("openOutputStream returned null")
                val message = getString(R.string.braille_reader_export_hanzi_done,
                    uri.lastPathSegment ?: "", converted.uncertainCount)
                runOnUiThread {
                    mExporting = false
                    announce(message)
                    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                Log.w(BrailleReaderActivity.LOG_TAG, "汉字版写盘失败: ${e.message}")
                runOnUiThread { exportFail() }
            }
        }.start()
    }

/** 目录导出后台任务：重复进导出取消上一次，过期结果不落地。 */
private var tocExportJob: Job? = null

/** 目录导出检测序号：后台结果回来与当前序号比对，防旧请求覆盖新状态。 */
private var tocExportToken: Int = 0

/** 目录导出入口：先确认翻译服务可用；章节检测放后台，主线程只收结果再弹文件选择器。 */
internal fun BrailleReaderActivity.startTocExport() {
        if (mExporting || isFinishing) return
        if (mTranslatorManager.getTranslator() == null) {
            announce(getString(R.string.braille_reader_export_hanzi_no_translator))
            Toast.makeText(this, R.string.braille_reader_export_hanzi_no_translator,
                Toast.LENGTH_LONG).show()
            return
        }
        val sourceText = mSourceText
        val layout = mDocumentLayout
        tocExportJob?.cancel()
        tocExportToken++
        val token = tocExportToken
        tocExportJob = lifecycleScope.launch {
            val outcome = withContext(Dispatchers.Default) {
                runCatching { ReaderChapters.detect(sourceText, layout = layout) }
            }
            withContext(Dispatchers.Main) {
                if (!tocExportResultStillValid(token, sourceText)) return@withContext
                val chapters = outcome.getOrElse {
                    Log.w(BrailleReaderActivity.LOG_TAG, "toc export detect failed: ${it.message}")
                    emptyList()
                }
                proceedTocExport(chapters)
            }
        }
    }

/** 后台目录导出结果落地前的防过期校验：未被取代、页面存活、未在导出中、原文未换书。 */
private fun BrailleReaderActivity.tocExportResultStillValid(token: Int, sourceText: String): Boolean {
    if (token != tocExportToken || isFinishing || isDestroyed || mExporting) return false
    return mSourceText === sourceText
}

/** 检测结果回主线程后落地：空目录明确拒绝，否则置导出标志并弹文件选择器（口径同原流程）。 */
private fun BrailleReaderActivity.proceedTocExport(chapters: List<ReaderChapters.Chapter>) {
        if (chapters.size < 2) {
            announce(getString(R.string.braille_reader_export_toc_empty))
            Toast.makeText(this, R.string.braille_reader_export_toc_empty,
                Toast.LENGTH_LONG).show()
            return
        }
        mExporting = true
        pendingFormat = BrailleExportFormat.TOC_BRF
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.getDefault()).format(Date())
        tocExportLauncher.launch(
            "${BrailleExporter.sanitizeFileName(currentBookName())}目录$stamp.brf")
    }

/**
 * 目录写盘：章节页码要按正文真实折行算，整本扫一遍放后台线程。
 *
 * 页码口径与 BRF 导出一致（页码开关打开时每页页眉占一行），所以目录里的
 * 「第 N 页」和正文页眉印的「第 N 页」是同一个 N。
 */
internal fun BrailleReaderActivity.onTocExportUri(uri: Uri?) {
        if (isFinishing) {
            mExporting = false
            return
        }
        if (uri == null) {
            mExporting = false
            announce(getString(R.string.braille_reader_export_cancelled))
            Toast.makeText(this, R.string.braille_reader_export_cancelled,
                Toast.LENGTH_SHORT).show()
            return
        }
        val translator = mTranslatorManager.getTranslator()
        if (translator == null) {
            mExporting = false
            announce(getString(R.string.braille_reader_export_hanzi_no_translator))
            Toast.makeText(this, R.string.braille_reader_export_hanzi_no_translator,
                Toast.LENGTH_LONG).show()
            return
        }
        // 与正文导出同一份快照：版面、页数、折行、列表缩进都取此刻的值。
        val geometry = resolvedGeometry()
        val wrapMode = exportWrapMode()
        val pageNumbers = pageNumbersEnabled()
        val streamSnapshot = mStream
        val cellSources = mCellSpans
        val sourceText = mSourceText
        val layout = mDocumentLayout
        Thread {
            val stream = BrailleExporter.normalizeStream(streamSnapshot.sliceOf(0))
            val chapters = ReaderChapters.detect(sourceText, layout = layout)
            val listCells = ListIndent.startCells(
                sourceText, cellSources, cellSources?.size ?: 0, layout?.listStartOffsets)
            val content = try {
                val entries = BrailleToc.pageEntries(
                    stream, chapters, cellSources, geometry, wrapMode, pageNumbers, listCells)
                BrailleToc.toBrf(entries, geometry.columns, geometry.linesPerPage) { title ->
                    translator.translate(title, 0)?.cells?.let(::brailleOf)
                }
            } catch (e: Exception) {
                Log.w(BrailleReaderActivity.LOG_TAG, "目录生成失败: ${e.message}")
                null
            }
            if (content == null) {
                runOnUiThread { exportFail() }
                return@Thread
            }
            try {
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(content.toByteArray(StandardCharsets.US_ASCII))
                } ?: throw IOException("openOutputStream returned null")
                val message = getString(
                    R.string.braille_reader_export_toc_done, chapters.size)
                runOnUiThread {
                    mExporting = false
                    announce(message)
                    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                Log.w(BrailleReaderActivity.LOG_TAG, "目录写盘失败: ${e.message}")
                runOnUiThread { exportFail() }
            }
        }.start()
    }

/** 翻译结果的点位字节 → Unicode 盲文（与页眉同一套换算）。 */
private fun brailleOf(cells: ByteArray): String {
        val sb = StringBuilder(cells.size)
        for (cell in cells) sb.append((0x2800 + (cell.toInt() and 0x3F)).toChar())
        return sb.toString()
    }

internal fun BrailleReaderActivity.exportFail() {
        dismissExportProgress()
        mExporting = false
        mExportCancelled = false
        announce(getString(R.string.braille_reader_export_fail))
        Toast.makeText(this, R.string.braille_reader_export_fail,
            Toast.LENGTH_LONG).show()
    }

internal fun BrailleReaderActivity.currentBookName(): String {
        val fromResolver = mFileUri?.let { displayNameOf(it) }
        return fromResolver ?: mFileUri?.lastPathSegment ?: "book"
    }
