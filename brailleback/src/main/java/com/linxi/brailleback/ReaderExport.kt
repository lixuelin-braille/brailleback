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
import com.linxi.brailleback.audit.AuditIssue
import com.linxi.brailleback.audit.AuditReport
import com.linxi.brailleback.audit.ExportAuditAdapter
import com.linxi.brailleback.compose.ReaderDialog
import com.linxi.brailleback.export.ExportCustomLayout
import com.linxi.brailleback.export.ExportPlan
import com.linxi.brailleback.export.exportPageHeader
import com.linxi.brailleback.export.ExportRuntime
import com.linxi.brailleback.export.ExportSettingId
import com.linxi.brailleback.export.ExportSettingsComposeActivity
import com.linxi.brailleback.export.ExportSettingsModel
import com.linxi.brailleback.export.ExportSettingsStore
import com.linxi.brailleback.export.ExportSetupAction
import com.linxi.brailleback.export.ReaderExportDialogModel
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
        notifyUser(getString(R.string.braille_reader_export_cancelled), Toast.LENGTH_SHORT)
    }

/**
 * 导出入口：按当前设置展示「开始导出 / 格式 / 方数 / 回设置页」四条路。
 *
 * 格式与方数入口都与「盲文导出设置」读写同一个 store：在这里临时改格式、固定档或
 * 自定义版面，设置页回来读到的是同一份；每页行数、页码等更多设置仍去设置页改。
 */
internal fun BrailleReaderActivity.showExportSetup() {
        val plan = exportPlan()
        val label = getString(exportFormatLabelRes(plan.format))
        // 原文件另存与目录页不按版面/页码排版：只说格式，不念方数与行数。
        val simple = plan.format == BrailleExportFormat.ORIGINAL ||
            plan.format == BrailleExportFormat.TOC_BRF
        val start = if (simple) {
            getString(R.string.braille_reader_export_setup_start_simple, label)
        } else {
            val pages = getString(
                if (plan.pageNumbers) R.string.braille_reader_export_setup_pages_on
                else R.string.braille_reader_export_setup_pages_off)
            getString(
                R.string.braille_reader_export_setup_start,
                label, plan.columns, plan.linesPerPage, pages)
        }
        readerDialog = ReaderDialog.ExportFormat(
            getString(R.string.braille_reader_export_setup_title),
            listOf(
                start,
                getString(R.string.braille_reader_export_setup_format, label),
                getString(R.string.braille_reader_export_setup_cells, plan.columns),
                getString(R.string.braille_reader_export_setup_edit),
            ),
            listOf(
                getString(exportFormatDescRes(plan.format)),
                getString(R.string.braille_reader_export_setup_format_desc),
                getString(R.string.braille_reader_export_setup_cells_desc),
                getString(R.string.braille_reader_export_setup_edit_desc),
            ),
            if (simple) getString(R.string.braille_reader_export_setup_no_layout_hint)
            else followNote(plan),
        )
    }

/** 对话框选完：0 开始导出、1 选格式、2 选方数、3 去设置页；越界一律关掉。 */
internal fun BrailleReaderActivity.onExportPicked(index: Int) {
        when (ReaderExportDialogModel.actionAt(index)) {
            ExportSetupAction.START -> startExportBySettings()
            ExportSetupAction.FORMAT -> showExportFormatDialog()
            ExportSetupAction.CELLS -> showExportCellsDialog()
            ExportSetupAction.SETTINGS -> {
                readerDialog = null
                startActivity(Intent(this, ExportSettingsComposeActivity::class.java))
            }
            ExportSetupAction.DISMISS -> readerDialog = null
        }
    }

/** 方数选择列表：跟随点显 / 固定档 / 自定义…，当前项带「（当前）」标注。 */
internal fun BrailleReaderActivity.showExportCellsDialog() {
        val values = ExportSettingsStore.load(this)
        // 手填自定义数字时，当前项落在「自定义…」这一条上。
        val currentKey = if (ExportSettingsModel.isCustomCells(values)) {
            ExportCustomLayout.CUSTOM_KEY
        } else {
            values.lineCells
        }
        val currentSuffix = getString(R.string.braille_reader_export_cells_current)
        val labels = ReaderExportDialogModel.CELL_CHOICES.map { key ->
            val choiceLabel = ExportSettingsModel.cellsLabelOf(key)
            if (key == currentKey) {
                ReaderExportDialogModel.markCurrent(choiceLabel, currentSuffix)
            } else {
                choiceLabel
            }
        }
        val descriptions = List(ReaderExportDialogModel.CELL_CHOICES.size) {
            getString(R.string.braille_reader_export_setup_cells_desc)
        }
        readerDialog = ReaderDialog.ExportCells(
            title = getString(R.string.braille_reader_export_cells_title),
            labels = labels,
            descriptions = descriptions,
        )
    }

/** 方数列表选一条：固定档直接写回同一 store；「自定义…」进双输入弹窗。 */
internal fun BrailleReaderActivity.onExportCellsPicked(index: Int) {
        val key = ReaderExportDialogModel.cellsChoiceKey(index)
            ?: run { readerDialog = null; return }
        if (key == ExportCustomLayout.CUSTOM_KEY) {
            showExportCustomGeometryDialog()
            return
        }
        ExportSettingsStore.put(this, ExportSettingId.LINE_CELLS, key)
        announce(getString(
            R.string.export_settings_changed, "每行方数",
            ExportSettingsModel.cellsLabelOf(key)))
        showExportSetup()
    }

/** 自定义版面弹窗：预填当前有效值，方数 16–40、行数 1–60。 */
internal fun BrailleReaderActivity.showExportCustomGeometryDialog() {
        val values = ExportSettingsStore.load(this)
        readerDialog = ReaderDialog.ExportCustomGeometry(
            title = getString(R.string.braille_reader_export_custom_title),
            cellsHint = getString(R.string.braille_reader_export_custom_cells_hint),
            linesHint = getString(R.string.braille_reader_export_custom_lines_hint),
            initialCells = ExportCustomLayout.parseCells(values.lineCells)?.toString() ?: "",
            initialLines = values.pageLines.toString(),
            cellsInvalid = getString(R.string.braille_reader_export_custom_invalid_cells),
            linesInvalid = getString(R.string.braille_reader_export_custom_invalid_lines),
        )
    }

/** 自定义版面确认：方数与行数写回同一 store，回导出主弹窗并播报。 */
internal fun BrailleReaderActivity.onExportCustomLayoutConfirmed(cells: Int, lines: Int) {
        ExportSettingsStore.put(this, ExportSettingId.LINE_CELLS, cells.toString())
        ExportSettingsStore.put(this, ExportSettingId.PAGE_LINES, lines.toString())
        val summary = ExportSettingsModel.cellsLabelOf(cells.toString()) +
            "，" + ExportSettingsModel.linesLabelOf(lines)
        announce(getString(R.string.export_settings_changed, "自定义版面", summary))
        showExportSetup()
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
        return exportPageHeader(translator, getString(R.string.braille_reader_export_page_label))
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
                Log.w(BrailleReaderActivity.LOG_TAG, "导出页数预检已取消", e)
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
                // 估算失败不能当成 0 页继续：那会播报「共 0 页」并照常写盘。
                runOnUiThread { exportFail() }
                return@Thread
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
            notifyUser(R.string.braille_reader_export_orig_no_source, Toast.LENGTH_LONG)
            return
        }
        mExporting = true
        mExportCancelled = false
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
            notifyUser(R.string.braille_reader_export_orig_no_source, Toast.LENGTH_SHORT)
            return
        }
        if (uri == null) {
            mExporting = false
            notifyUser(R.string.braille_reader_export_cancelled, Toast.LENGTH_SHORT)
            return
        }
        startBypassExportProgress()
        Thread {
            try {
                copyOriginalVerified(source, uri)
            } catch (_: ExportCancelledException) {
                finishBypassCancelled(uri)
                return@Thread
            } catch (e: Exception) {
                Log.w(BrailleReaderActivity.LOG_TAG, "原文件另存失败", e)
                finishBypassFailure(uri)
                return@Thread
            }
            val fileName = displayNameOf(uri) ?: uri.lastPathSegment ?: ""
            finishBypassSuccess(uri, getString(R.string.braille_reader_export_orig_done, fileName))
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
            notifyUser(R.string.braille_reader_export_cancelled, Toast.LENGTH_SHORT)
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
    data class Success(
        val result: BrailleExportResult,
        val bytesWritten: Long,
    ) : ExportWriteOutcome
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
        var writtenBytes = 0L
        val fileName = displayNameOf(uri) ?: uri.lastPathSegment ?: "export"
        val sink = ReaderSafeSink.open(
            contentResolver, uri, job.format.mime, fileName,
        ) ?: throw IOException("openOutputStream returned null")
        return try {
            outputOpened = true
            val charset = if (job.format == BrailleExportFormat.BRF) {
                StandardCharsets.US_ASCII
            } else {
                StandardCharsets.UTF_8
            }
            // 流式逐段落盘：不在堆里攒整份输出串与整份字节数组，
            // 大书常驻内存只剩「当前页 / 行 / 一个文本批次」。
            val result = BrailleExporter.exportStreaming(
                stream, job.format, job.geometry, job.wrapMode,
                job.snapshot.breakRules, job.header, job.snapshot.listCells,
                isCancelled = cancelled,
                onProgress = onProgress,
            ) { text ->
                val bytes = text.toByteArray(charset)
                sink.write(bytes)
                writtenBytes += bytes.size
            }
            sink.close()
            // 写后回读：写流关掉后再按提交后的 uri 打开一次，字节数对不上就当写盘失败。
            val committed = sink.committedUri ?: uri
            if (!verifyExportReadback(committed, writtenBytes)) {
                throw IOException("readback mismatch: written=$writtenBytes")
            }
            ExportWriteOutcome.Success(result, writtenBytes)
        } catch (e: ExportCancelledException) {
            // 取消时中止临时件：旧文件保持不动，只清可能留下的半成品。
            sink.abort()
            val cleaned = ExportFileCleanup.deletePartial(contentResolver, uri)
            Log.w(BrailleReaderActivity.LOG_TAG, "导出已取消，半成品清理=$cleaned", e)
            ExportWriteOutcome.Cancelled(cleaned)
        } catch (e: Exception) {
            sink.abort()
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
        notifyUser(message, Toast.LENGTH_SHORT)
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
                // 打印预检复用本次版面与已排好的行；预检自身出错不牵连已写好的文件。
                val preflight = runCatching {
                    PrintPreflight.precheck(stream.split("\n"), auditGeometry)
                }.getOrNull()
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
                    preflight = preflight,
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
    /** 打印预检结果；null 表示未跑 / 不适用（与「跑了且通过」区分）。 */
    val preflight: PreflightReport? = null,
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
        val fileName = displayNameOf(uri) ?: uri.lastPathSegment ?: ""
        val issues = audit?.report?.issues.orEmpty()
        val kindCount = issues.map { it.kind }.distinct().size
        val skipped = audit?.report?.skippedChecks.orEmpty()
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
                audit == null -> append("；").append(
                    getString(R.string.braille_reader_audit_skipped_txt))
            }
            if (skipped.isNotEmpty()) {
                append("；").append(getString(
                    R.string.braille_reader_audit_skipped_items,
                    skipped.joinToString("、") { auditKindLabel(it) }))
            }
            // 打印预检结论：跑完报判定与问题项数；体检跑了但预检没跑出要明确说未完成。
            val preflight = audit?.preflight
            when {
                preflight != null -> append("；").append(
                    getString(R.string.fix254_preflight_result,
                        preflight.verdict.label, preflight.issues.size))
                audit != null -> append("；").append(
                    getString(R.string.fix254_preflight_skipped))
            }
        }
        val full = withExportFolder(message, uri)
        notifyUser(full, Toast.LENGTH_LONG)
        readerDialog = ReaderDialog.ExportDone(
            title = getString(R.string.braille_reader_export_done_title),
            message = full,
            folderUri = folderUriOfDocument(uri),
            openFolderLabel = getString(R.string.braille_reader_export_open_folder),
            closeLabel = getString(android.R.string.ok),
        )
        if (kindCount > 0 && audit != null) {
            // 有问题清单时先让用户看到清单；完成卡由体检关闭后不再强塞，结果已在播报里。
            showAuditList(issues, audit.paginated, audit.linesPerPage, skipped)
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
        skippedChecks: List<com.linxi.brailleback.audit.AuditIssueKind> = emptyList(),
    ) {
        val labels = ArrayList<String>()
        // 未执行的检查排在清单最前：读屏从第一条开始滑就能知道哪些项没查。
        if (skippedChecks.isNotEmpty()) {
            labels += getString(
                R.string.braille_reader_audit_skipped_items,
                skippedChecks.joinToString("、") { auditKindLabel(it) })
        }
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
            notifyUser(R.string.braille_reader_export_hanzi_no_translator, Toast.LENGTH_LONG)
            return
        }
        mExporting = true
        mExportCancelled = false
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
            notifyUser(R.string.braille_reader_export_cancelled, Toast.LENGTH_SHORT)
            return
        }
        val translator = mTranslatorManager.getTranslator()
        if (translator == null) {
            mExporting = false
            notifyUser(R.string.braille_reader_export_hanzi_no_translator, Toast.LENGTH_LONG)
            return
        }
        startBypassExportProgress()
        // 进线程前拍快照：转换途中换书会改写 mStream，导出的就不是用户看见的那一本了。
        val streamSnapshot = mStream
        Thread {
            try {
                if (isExportWorkCancelled()) {
                    finishBypassCancelled(uri)
                    return@Thread
                }
                val converted = BrailleBackTranslation.toHanzi(
                    BrailleExporter.normalizeStream(streamSnapshot.sliceOf(0)),
                ) { cells ->
                    if (isExportWorkCancelled()) throw ExportCancelledException()
                    translator.backTranslate(cells)
                }
                if (isExportWorkCancelled()) {
                    finishBypassCancelled(uri)
                    return@Thread
                }
                val header = if (converted.uncertainCount > 0) {
                    getString(R.string.braille_reader_export_hanzi_header, converted.uncertainCount)
                } else {
                    getString(R.string.braille_reader_export_hanzi_header_clean)
                }
                val bytes = "$header\n${converted.text}\n".toByteArray(StandardCharsets.UTF_8)
                writeVerifiedBytes(uri, bytes)
                val fileName = displayNameOf(uri) ?: uri.lastPathSegment ?: ""
                val message = getString(R.string.braille_reader_export_hanzi_done,
                    fileName, converted.uncertainCount)
                finishBypassSuccess(uri, message)
            } catch (_: ExportCancelledException) {
                finishBypassCancelled(uri)
            } catch (e: Exception) {
                Log.w(BrailleReaderActivity.LOG_TAG, "汉字版导出失败", e)
                finishBypassFailure(uri)
            }
        }.start()
    }

/** 目录导出后台任务：重复进导出取消上一次，过期结果不落地。 */
private var tocExportJob: Job? = null

/** 目录导出检测序号：后台结果回来与当前序号比对，防旧请求覆盖新状态。 */
private var tocExportToken: Int = 0

/** 目录检测结果缓存：选完保存位置后写盘复用，避免对同一本书二次 detect。 */
private var tocDetectedChapters: List<ReaderChapters.Chapter>? = null
private var tocChaptersSource: String? = null

/** 目录导出入口：先确认翻译服务可用；章节检测放后台，主线程只收结果再弹文件选择器。 */
internal fun BrailleReaderActivity.startTocExport() {
        if (mExporting || isFinishing) return
        if (mTranslatorManager.getTranslator() == null) {
            notifyUser(R.string.braille_reader_export_hanzi_no_translator, Toast.LENGTH_LONG)
            return
        }
        // 章节检测也要标进度，检测期间和写盘期间一样可取消。
        startBypassExportProgress()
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
                if (mExportCancelled) {
                    dismissExportProgress()
                    mExporting = false
                    mExportCancelled = false
                    notifyUser(R.string.braille_reader_export_cancelled, Toast.LENGTH_SHORT)
                    return@withContext
                }
                val chapters = outcome.getOrElse {
                    Log.w(BrailleReaderActivity.LOG_TAG, "toc export detect failed: ${it.message}")
                    emptyList()
                }
                proceedTocExport(chapters)
            }
        }
    }

/** 后台目录导出结果落地前的防过期校验：未被取代、页面存活、原文未换书。 */
private fun BrailleReaderActivity.tocExportResultStillValid(token: Int, sourceText: String): Boolean {
    if (token != tocExportToken || isFinishing || isDestroyed) return false
    return mSourceText === sourceText
}

/** 检测结果回主线程后落地：空目录明确拒绝，否则置导出标志并弹文件选择器（口径同原流程）。 */
private fun BrailleReaderActivity.proceedTocExport(chapters: List<ReaderChapters.Chapter>) {
        if (chapters.size < 2) {
            dismissExportProgress()
            mExporting = false
            mExportCancelled = false
            notifyUser(R.string.braille_reader_export_toc_empty, Toast.LENGTH_LONG)
            return
        }
        mExporting = true
        mExportCancelled = false
        pendingFormat = BrailleExportFormat.TOC_BRF
        // 缓存本次检测结果：选完保存位置写盘时直接复用，不再 detect 第二遍。
        tocChaptersSource = mSourceText
        tocDetectedChapters = chapters
        showExportProgress(
            getString(R.string.braille_reader_export_progress_working),
            progress = null,
            cancelEnabled = true,
        )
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
            dismissExportProgress()
            mExporting = false
            mExportCancelled = false
            notifyUser(R.string.braille_reader_export_cancelled, Toast.LENGTH_SHORT)
            return
        }
        val translator = mTranslatorManager.getTranslator()
        if (translator == null) {
            mExporting = false
            notifyUser(R.string.braille_reader_export_hanzi_no_translator, Toast.LENGTH_LONG)
            return
        }
        startBypassExportProgress()
        // 与正文导出同一份快照：版面、页数、折行、列表缩进都取此刻的值。
        val geometry = resolvedGeometry()
        val wrapMode = exportWrapMode()
        val pageNumbers = pageNumbersEnabled()
        val streamSnapshot = mStream
        val cellSources = mCellSpans
        val sourceText = mSourceText
        val layout = mDocumentLayout
        Thread {
            try {
                if (isExportWorkCancelled()) {
                    finishBypassCancelled(uri)
                    return@Thread
                }
                val stream = BrailleExporter.normalizeStream(streamSnapshot.sliceOf(0))
                // 复用预检阶段的章节检测结果：原文身份一致就不再二次 detect。
                val chapters = if (tocChaptersSource === sourceText) {
                    tocDetectedChapters ?: ReaderChapters.detect(sourceText, layout = layout)
                } else {
                    ReaderChapters.detect(sourceText, layout = layout)
                }
                if (isExportWorkCancelled()) {
                    finishBypassCancelled(uri)
                    return@Thread
                }
                val listCells = ListIndent.startCells(
                    sourceText, cellSources, cellSources?.size ?: 0, layout?.listStartOffsets)
                val entries = BrailleToc.pageEntries(
                    stream, chapters, cellSources, geometry, wrapMode, pageNumbers, listCells)
                val content = BrailleToc.toBrf(entries, geometry.columns, geometry.linesPerPage) { title ->
                    if (isExportWorkCancelled()) throw ExportCancelledException()
                    translator.translate(title, 0)?.cells?.let(::brailleOf)
                }
                if (isExportWorkCancelled()) {
                    finishBypassCancelled(uri)
                    return@Thread
                }
                val bytes = content.toByteArray(StandardCharsets.US_ASCII)
                writeVerifiedBytes(uri, bytes)
                val fileName = displayNameOf(uri) ?: uri.lastPathSegment ?: ""
                val message = getString(R.string.braille_reader_export_toc_done, chapters.size) +
                    "；" + getString(R.string.braille_reader_export_done, fileName)
                finishBypassSuccess(uri, message)
            } catch (_: ExportCancelledException) {
                finishBypassCancelled(uri)
            } catch (e: Exception) {
                Log.w(BrailleReaderActivity.LOG_TAG, "目录导出失败", e)
                finishBypassFailure(uri)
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
        notifyUser(R.string.braille_reader_export_fail, Toast.LENGTH_LONG)
    }

internal fun BrailleReaderActivity.currentBookName(): String {
        val fromResolver = mFileUri?.let { displayNameOf(it) }
        return fromResolver ?: mFileUri?.lastPathSegment ?: "book"
    }
