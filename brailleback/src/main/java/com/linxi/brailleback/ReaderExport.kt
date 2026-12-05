/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 阅读器导出：格式/版面选择、版面偏好读写、后台编码写盘与成功/失败播报、书名取定。
 * 同包扩展函数，状态字段仍留在 BrailleReaderActivity；不引入 DI 框架。
 */

package com.linxi.brailleback

import android.net.Uri
import android.util.Log
import android.widget.Toast
import com.googlecode.eyesfree.utils.SettingsStore
import com.linxi.brailleback.audit.AuditIssue
import com.linxi.brailleback.audit.AuditReport
import com.linxi.brailleback.audit.BrailleAudit
import com.linxi.brailleback.audit.ExportAuditAdapter
import com.linxi.brailleback.compose.ExportFormatCatalog
import com.linxi.brailleback.compose.ExportGeometryCatalog
import com.linxi.brailleback.compose.GeometryChoice
import com.linxi.brailleback.compose.ReaderDialog
import com.linxi.brailleback.reader.ReaderChapters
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

internal fun BrailleReaderActivity.onExportPicked(index: Int) {
        val format = ExportFormatCatalog.formatAt(index)
        pendingFormat = format
        // 原文件另存不看版面：字节原样复制，没有折行也没有分页，直接起 SAF。
        if (format == BrailleExportFormat.ORIGINAL) {
            startOriginalExport()
            return
        }
        // 汉字版也不看版面：反译出来的是普通文字，再按方数折行只会把句子切碎。
        if (format == BrailleExportFormat.HANZI_TXT) {
            startHanziExport()
            return
        }
        // 目录页按当前版面排版、页码引用正文页码，不再弹版面选择。
        if (format == BrailleExportFormat.TOC_BRF) {
            startTocExport()
            return
        }
        showGeometryDialog()
    }

    /** 当前可用作排版的版面项：连接点显器时第一项是「按点显器方数」。 */
internal fun BrailleReaderActivity.geometryChoices(): List<GeometryChoice> = ExportGeometryCatalog.choices(
        reportedCells = mReportedCells,
        fixedColumns = PageGeometry.PRESET_COLUMNS,
        fixedLines = PageGeometry.PRESET_LINES,
        linesForFollow = loadGeometry().linesPerPage,
        wrapMode = exportWrapMode(),
        pageNumbers = pageNumbersEnabled(),
        standardLayouts = PageGeometry.STANDARD_LAYOUTS,
    )

internal fun BrailleReaderActivity.showGeometryDialog() {
        val choices = geometryChoices()
        val labels = choices.map { choice ->
            when (choice) {
                is GeometryChoice.FollowDisplay -> getString(
                    R.string.braille_reader_export_geometry_follow,
                    choice.cells, choice.lines)
                is GeometryChoice.Fixed -> getString(
                    R.string.braille_reader_export_geometry_item,
                    choice.columns, choice.lines)
                is GeometryChoice.Standard -> getString(
                    R.string.braille_reader_export_geometry_standard,
                    choice.columns, choice.lines)
                GeometryChoice.Custom ->
                    getString(R.string.braille_reader_export_geometry_custom)
                is GeometryChoice.WrapToggle -> getString(
                    when (choice.mode) {
                        BrailleWrapMode.WORD -> R.string.braille_reader_export_wrap_word
                        BrailleWrapMode.CELL -> R.string.braille_reader_export_wrap_cell
                        BrailleWrapMode.NONE -> R.string.braille_reader_export_wrap_none
                    })
                is GeometryChoice.PageNumberToggle -> getString(
                    if (choice.enabled) R.string.braille_reader_export_page_number_on
                    else R.string.braille_reader_export_page_number_off)
            }
        }
        val reported = ExportGeometryCatalog.followCells(mReportedCells)
        val hint = if (reported != null) {
            getString(R.string.braille_reader_export_geometry_hint_connected, reported)
        } else {
            getString(R.string.braille_reader_export_geometry_hint_offline)
        }
        readerDialog = ReaderDialog.ExportGeometry(
            getString(R.string.braille_reader_export_geometry_title), labels, hint)
    }

internal fun BrailleReaderActivity.onGeometryPicked(which: Int) {
        when (val choice = geometryChoices().getOrNull(which)) {
            is GeometryChoice.FollowDisplay -> {
                readerDialog = null
                saveFollowDisplay(true)
                startExport(pendingFormat ?: BrailleExportFormat.BRF)
            }
            is GeometryChoice.Fixed, is GeometryChoice.Standard -> {
                val page = ExportGeometryCatalog.fixedPage(choice) ?: return
                readerDialog = null
                saveFollowDisplay(false)
                saveGeometry(page)
                startExport(pendingFormat ?: BrailleExportFormat.BRF)
            }
            GeometryChoice.Custom, null -> {
                saveFollowDisplay(false)
                readerDialog = ReaderDialog.ExportCustomGeometry(
                    getString(R.string.braille_reader_export_geometry_title))
            }
            is GeometryChoice.WrapToggle -> {
                // 折行开关不导出、不关弹窗：换完一档立刻把弹窗按新状态重建，
                // 让用户马上听到「现在是哪一档」，再决定选哪个版面。
                val next = ExportGeometryCatalog.nextWrapMode(choice.mode)
                saveWrapMode(next)
                announce(getString(
                    when (next) {
                        BrailleWrapMode.WORD -> R.string.braille_reader_export_wrap_word_announce
                        BrailleWrapMode.CELL -> R.string.braille_reader_export_wrap_cell_announce
                        BrailleWrapMode.NONE -> R.string.braille_reader_export_wrap_none_announce
                    }))
                showGeometryDialog()
            }
            is GeometryChoice.PageNumberToggle -> {
                // 页码同理：先改状态、播报，再重建弹窗；不在这里导出。
                val next = !choice.enabled
                savePageNumbers(next)
                announce(getString(
                    if (next) R.string.braille_reader_export_page_number_on_announce
                    else R.string.braille_reader_export_page_number_off_announce))
                showGeometryDialog()
            }
        }
    }

internal fun BrailleReaderActivity.onCustomGeometryConfirmed(columns: Int, lines: Int) {
        val geometry = PageGeometry(
            columns.coerceIn(BrailleReaderActivity.EXPORT_MIN_COLUMNS, BrailleReaderActivity.EXPORT_MAX_COLUMNS),
            lines.coerceIn(BrailleReaderActivity.EXPORT_MIN_LINES, BrailleReaderActivity.EXPORT_MAX_LINES),
        )
        saveGeometry(geometry)
        saveFollowDisplay(false)
        readerDialog = null
        startExport(pendingFormat ?: BrailleExportFormat.BRF)
    }

internal fun BrailleReaderActivity.loadGeometry(): PageGeometry {
        val prefs = SettingsStore.get(this)
        val columns = prefs.getInt(BrailleReaderActivity.KEY_EXPORT_COLUMNS, PageGeometry.Default.columns)
        val lines = prefs.getInt(BrailleReaderActivity.KEY_EXPORT_LINES, PageGeometry.Default.linesPerPage)
        return PageGeometry(
            columns.coerceIn(BrailleReaderActivity.EXPORT_MIN_COLUMNS, BrailleReaderActivity.EXPORT_MAX_COLUMNS),
            lines.coerceIn(BrailleReaderActivity.EXPORT_MIN_LINES, BrailleReaderActivity.EXPORT_MAX_LINES),
        )
    }

internal fun BrailleReaderActivity.saveGeometry(geometry: PageGeometry) {
        SettingsStore.get(this).edit()
            .putInt(BrailleReaderActivity.KEY_EXPORT_COLUMNS, geometry.columns)
            .putInt(BrailleReaderActivity.KEY_EXPORT_LINES, geometry.linesPerPage)
            .apply()
    }

    /** 导出排版是否跟随点显器方数；默认开启，但只在有可用设备方数时才生效。 */
internal fun BrailleReaderActivity.followDisplayEnabled(): Boolean =
        SettingsStore.get(this).getBoolean(BrailleReaderActivity.KEY_EXPORT_FOLLOW_DISPLAY, true)

internal fun BrailleReaderActivity.saveFollowDisplay(enabled: Boolean) {
        SettingsStore.get(this).edit()
            .putBoolean(BrailleReaderActivity.KEY_EXPORT_FOLLOW_DISPLAY, enabled)
            .apply()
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

internal fun BrailleReaderActivity.saveWrapMode(mode: BrailleWrapMode) {
        SettingsStore.get(this).edit()
            .putString(BrailleReaderActivity.KEY_EXPORT_WRAP_MODE, mode.name)
            .apply()
    }

    /** 真正用于导出/播报的版面：跟随开启且有设备方数时按设备方数折行。 */
internal fun BrailleReaderActivity.resolvedGeometry(): PageGeometry = ExportGeometryCatalog.resolve(
        stored = loadGeometry(),
        followEnabled = followDisplayEnabled(),
        reportedCells = mReportedCells,
    )

/** 导出页码：BRF 每页页眉印「第 X 页」；默认开，关掉后版面容量恢复满行。 */
internal fun BrailleReaderActivity.pageNumbersEnabled(): Boolean =
        SettingsStore.get(this).getBoolean(BrailleReaderActivity.KEY_EXPORT_PAGE_NUMBERS, true)

internal fun BrailleReaderActivity.savePageNumbers(enabled: Boolean) {
        SettingsStore.get(this).edit()
            .putBoolean(BrailleReaderActivity.KEY_EXPORT_PAGE_NUMBERS, enabled)
            .apply()
    }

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
        // 小书本来就是 String，直接算；千万格级的紧凑流在后台展开，别在主线程摊 100MB。
        val streamSnapshot = mStream
        // 列表项的格序号也在主线程拍快照：页数播报、体检、写盘三处必须认同一份列表。
        val listCells = ListIndent.startCells(mSourceText, mCellSpans, mCellSpans?.size ?: 0)
        fun proceed(pages: Int) {
            announce(getString(R.string.braille_reader_export_geometry_preview,
                geometry.columns, geometry.linesPerPage, pages))
            Toast.makeText(this, R.string.braille_reader_export_preparing,
                Toast.LENGTH_SHORT).show()
            if (isFinishing) {
                mExporting = false
                return
            }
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
        if (streamSnapshot is String) {
            proceed(BrailleExporter.pageCount(
                streamSnapshot, geometry, wrapMode, header != null, listCells))
        } else {
            Thread {
                val text = streamSnapshot.sliceOf(0)
                val pages = try {
                    BrailleExporter.pageCount(
                        text, geometry, wrapMode, header != null, listCells)
                } catch (e: Exception) {
                    Log.w(BrailleReaderActivity.LOG_TAG, "导出页数估算失败: ${e.message}")
                    0
                }
                runOnUiThread { proceed(pages) }
            }.start()
        }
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
        val format = pendingFormat ?: BrailleExportFormat.BRF
        // 后台线程不碰 Activity 状态：先把版面定死再进线程，
        // 保证「播报的页数」和「写进文件的行列」是同一个版面。
        val geometry = resolvedGeometry()
        // 折行方式同样在主线程定死，后台线程只按参数编码。
        val wrapMode = exportWrapMode()
        // 体检与写盘必须看同一份流：导出期间在别处换书会改写这三个字段，
        // 那样体检的是新书、写盘的是旧书。和 geometry/wrapMode 一样进线程前拍快照。
        val streamSnapshot = mStream
        val cellSources = mCellSpans
        val sourceText = mSourceText
        // 页眉函数也在这里拍快照：页数播报、体检、写盘必须按同一份页码口径。
        val header = if (format == BrailleExportFormat.BRF) pageHeaderProvider() else null
        // 避头尾规则表也在这里拍快照：它和 cellSources 必须对应同一份阅读流，
        // 进线程后再取会被换书改写，导出结果与体检就会判定不一致。
        val breakRules = cellSources?.let {
            BrailleBreakRules.fromCellSources(it.size, sourceText, it)
        }
        val listCells = ListIndent.startCells(sourceText, cellSources, cellSources?.size ?: 0)
        Thread {
            // 紧凑流在这里展开成文本：导出与体检都按 String 走，形状不变。
            // 阳光格式的书（正文是 U+E234～U+E273 私用区点位）在这里统一换成
            // Unicode 盲文：写盘侧只认 U+2800，体检也按同一份流重建行，
            // 两边必须看同一份编码，否则格数与行列对不上。
            val stream = BrailleExporter.normalizeStream(streamSnapshot.sliceOf(0))
            val result = try {
                BrailleExporter.export(
                    stream, format, geometry, wrapMode, breakRules, header, listCells)
            } catch (e: Exception) {
                Log.w(BrailleReaderActivity.LOG_TAG, "导出编码失败: ${e.message}")
                null
            }
            if (result == null) {
                runOnUiThread { exportFail() }
                return@Thread
            }
            try {
                contentResolver.openOutputStream(uri)?.use { out ->
                    val bytes = if (format == BrailleExportFormat.BRF) {
                        result.content.toByteArray(StandardCharsets.US_ASCII)
                    } else {
                        result.content.toByteArray(StandardCharsets.UTF_8)
                    }
                    out.write(bytes)
                } ?: throw IOException("openOutputStream returned null")
                // 体检也在后台线程做：要按真实折行重走一遍全书，主线程扛不住。
                // 纯文本导出不折行、不插换页符，按版面切行只会报出文件里根本没有的问题，
                // 所以这种格式不做体检（不是静默失败：文件本来就没有行列）。
                val audit = if (format == BrailleExportFormat.UNICODE_TXT) {
                    null
                } else {
                    // 页眉占了每页第一行：体检的「页内行号」必须按正文容量算，
                    // 否则每条问题都会差一行，用户按提示翻页永远对不上。
                    val auditGeometry = if (header != null && format == BrailleExportFormat.BRF) {
                        geometry.copy(linesPerPage = (geometry.linesPerPage - 1).coerceAtLeast(1))
                    } else {
                        geometry
                    }
                    ExportAuditOutcome(
                        report = auditReport(
                            stream, cellSources, sourceText, auditGeometry, wrapMode, listCells),
                        paginated = format == BrailleExportFormat.BRF,
                        linesPerPage = auditGeometry.linesPerPage,
                    )
                }
                runOnUiThread { exportSuccess(uri, result, audit) }
            } catch (e: Exception) {
                Log.w(BrailleReaderActivity.LOG_TAG, "导出写盘失败: ${e.message}")
                runOnUiThread { exportFail() }
            }
        }.start()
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
 * 导出体检：按本次真实版面与折行方式重建行，跑五类检查。
 *
 * 只在后台线程调用（要整体重走一遍流）。入参是进线程前拍好的快照，不读 Activity 字段。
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
        BrailleAudit.audit(
            ExportAuditAdapter.build(
                stream = stream,
                geometry = geometry,
                wrapMode = wrapMode,
                cellSources = cellSources,
                sourceText = sourceText,
                listCells = listCells,
            ),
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
        mExporting = false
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

/** 目录导出入口：先确认翻译服务与章节都可用，否则明确拒绝，不生成空目录。 */
internal fun BrailleReaderActivity.startTocExport() {
        if (mExporting || isFinishing) return
        if (mTranslatorManager.getTranslator() == null) {
            announce(getString(R.string.braille_reader_export_hanzi_no_translator))
            Toast.makeText(this, R.string.braille_reader_export_hanzi_no_translator,
                Toast.LENGTH_LONG).show()
            return
        }
        val chapters = ReaderChapters.detect(mSourceText)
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
        Thread {
            val stream = BrailleExporter.normalizeStream(streamSnapshot.sliceOf(0))
            val chapters = ReaderChapters.detect(sourceText)
            val listCells = ListIndent.startCells(sourceText, cellSources, cellSources?.size ?: 0)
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
        mExporting = false
        announce(getString(R.string.braille_reader_export_fail))
        Toast.makeText(this, R.string.braille_reader_export_fail,
            Toast.LENGTH_LONG).show()
    }

internal fun BrailleReaderActivity.currentBookName(): String {
        val fromResolver = mFileUri?.let { displayNameOf(it) }
        return fromResolver ?: mFileUri?.lastPathSegment ?: "book"
    }
