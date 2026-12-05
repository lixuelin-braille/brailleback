/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 摘录导出：把书签处的**原文**拼成一份 md，交作业、做笔记用。
 *
 * 动线取舍：一次导出全书所有书签，而不是在书签列表里逐条点。读屏用户逐条
 * 操作的成本远高于「点一次、拿一个文件」，所以只有「更多 → 摘录导出」一个入口。
 *
 * 映射口径：书签存的是**阅读流偏移**，原文在 mSourceText 里；译文流靠逐格源表
 * （[CellSourceTable]）换回原文字符下标，未翻译的明文流本身就是原文、偏移直接可用。
 * 换不出来的（落在还没翻译到的尾部等）如实写进文件并播报，不静默丢、不编原文。
 */

package com.linxi.brailleback

import android.net.Uri
import android.util.Log
import android.widget.Toast
import com.linxi.brailleback.reader.Excerpts
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 一个书签的导出坐标。
 *
 * @param offset 阅读流偏移（书签原值，用来算页码和排序）
 * @param page 1 基页码，口径与 [offsetLabel] 一致（[unitForOffset] + 1）
 * @param charPosition 原文字符下标；-1 表示换不出来，导出时如实标注
 */
internal data class ExcerptTarget(
    val offset: Int,
    val page: Int,
    val charPosition: Int,
)

/** 摘录入口：没有书签就明说一句，有书签才起 SAF 保存框。 */
internal fun BrailleReaderActivity.startExcerptExport() {
    if (mExporting || isFinishing) return
    val offsets = loadBookmarks().map { it.offset }.sorted()
    if (offsets.isEmpty()) {
        announce(getString(R.string.braille_reader_excerpt_empty))
        Toast.makeText(this, R.string.braille_reader_excerpt_empty,
            Toast.LENGTH_SHORT).show()
        return
    }
    mExporting = true
    pendingExcerptOffsets = offsets
    val base = BrailleExporter.sanitizeFileName(currentBookName())
    val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.getDefault()).format(Date())
    val name = "$base${getString(R.string.braille_reader_excerpt_file_suffix)}$stamp.md"
    excerptExportLauncher.launch(name)
}

internal fun BrailleReaderActivity.onExcerptUri(uri: Uri?) {
    val offsets = pendingExcerptOffsets.orEmpty()
    pendingExcerptOffsets = null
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
    // 映射必须在主线程定死：mStream / mCellSpans 只在 UI 线程变，后台线程
    // 只拿算好的坐标去拼文本。
    val targets = excerptTargets(offsets)
    val bookName = currentBookName()
    val exportedAt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
    val sourceText = mSourceText
    Thread {
        val document = try {
            excerptMarkdown(bookName, exportedAt, sourceText, targets)
        } catch (e: Exception) {
            Log.w(BrailleReaderActivity.LOG_TAG, "摘录拼装失败: ${e.message}")
            null
        }
        if (document == null) {
            runOnUiThread { exportFail() }
            return@Thread
        }
        try {
            contentResolver.openOutputStream(uri)?.use { out ->
                out.write(document.markdown.toByteArray(StandardCharsets.UTF_8))
            } ?: throw IllegalStateException("openOutputStream returned null")
            runOnUiThread {
                mExporting = false
                val fileName = uri.lastPathSegment ?: ""
                val done = getString(
                    R.string.braille_reader_excerpt_done, document.exported, fileName)
                announce(done)
                Toast.makeText(this, done, Toast.LENGTH_LONG).show()
            }
        } catch (e: Exception) {
            Log.w(BrailleReaderActivity.LOG_TAG, "摘录写盘失败: ${e.message}")
            runOnUiThread { exportFail() }
        }
    }.start()
}

/** 书签偏移 → 原文下标；一次扫流把所有偏移的格序号都算出来，不逐个从头数。 */
internal fun BrailleReaderActivity.excerptTargets(offsets: List<Int>): List<ExcerptTarget> {
    val table = (mCellSpans as? CellPositionSource)?.takeIf { it.sourceText == mSourceText }
    val stream = mStream
    val sourceText = mSourceText
    val cells = cellsForOffsets(stream, offsets)
    // 还没翻成点位时阅读流本身就是原文（与查找同一口径：空行折叠不改变顺序），
    // 偏移可以直接当原文字下标用；若流里已经有点位却没有源表，就只能如实报未映射。
    val plainStream = table == null && stream.none { it.code in BRAILLE_CELL_RANGE }
    return offsets.mapIndexed { i, offset ->
        val charPosition = when {
            table != null -> {
                val cell = cells[i]
                if (cell >= 0) table.charPosAt(cell) else -1
            }
            plainStream && offset in sourceText.indices -> offset
            else -> -1
        }
        ExcerptTarget(offset, unitForOffset(offset) + 1, charPosition)
    }
}

private val BRAILLE_CELL_RANGE = 0x2800..0x28FF

/** 每个偏移处的盲文格序号；该位置不是盲文格（段间换行、越界）时为 -1。 */
private fun cellsForOffsets(stream: CharSequence, offsets: List<Int>): IntArray {
    val result = IntArray(offsets.size) { -1 }
    if (stream.length == 0 || offsets.isEmpty()) return result
    val order = offsets.indices.sortedBy { offsets[it] }
    var next = 0
    var cell = 0
    for (i in stream.indices) {
        val isCell = stream[i].code in BRAILLE_CELL_RANGE
        while (next < order.size && offsets[order[next]] == i) {
            result[order[next]] = if (isCell) cell else -1
            next++
        }
        if (isCell) cell++
        if (next >= order.size) break
    }
    return result
}

/** 拼好的摘录文件内容，以及真正写进文件的处数（不含「还没翻译到」的占位）。 */
internal data class ExcerptDocument(val markdown: String, val exported: Int)

/**
 * 拼 md 全文。后台线程调用（[getString] 是线程安全的）。
 *
 * 取舍：原文里的 `#`、`*`、`-` 这类 md 标记字符**不转义**。摘录的用途是把作者
 * 写的原文原样交出去，转义会让照抄的人把反斜杠也抄进去；渲染出来的层级乱一点，
 * 比原文失真更可接受。
 *
 * 书签落在同一段时只出一份（读屏用户往往在同一页加好几个书签，不必重复念）；
 * 换不出原文下标的那一处照样占一个编号，正文写「这段还没翻译到，未导出」。
 */
internal fun BrailleReaderActivity.excerptMarkdown(
    bookName: String,
    exportedAt: String,
    sourceText: String,
    targets: List<ExcerptTarget>,
): ExcerptDocument {
    val positions = targets.map { it.charPosition }
    val sections = Excerpts.sectionIndexes(sourceText, positions)
    val excerpts = Excerpts.build(sourceText, positions.filter { it >= 0 })
    val sectionOrder = sections.filter { it >= 0 }.distinct().sorted()
    val excerptAt = sectionOrder.withIndex().associate { (i, section) -> section to i }

    val out = StringBuilder()
    out.append(getString(
        R.string.braille_reader_excerpt_md_header, bookName, exportedAt, excerpts.size))
    val emitted = HashSet<Int>()
    var index = 0
    targets.indices.forEach { i ->
        val target = targets[i]
        val section = sections[i]
        val excerpt = if (section >= 0) excerptAt[section]?.let(excerpts::getOrNull) else null
        if (excerpt == null) {
            index++
            out.append(getString(
                R.string.braille_reader_excerpt_md_unmapped, index, target.page))
            return@forEach
        }
        if (!emitted.add(section)) return@forEach
        index++
        out.append(getString(
            R.string.braille_reader_excerpt_md_section,
            index, target.page, excerpt.paragraphs.joinToString("\n\n")))
    }
    return ExcerptDocument(out.toString(), excerpts.size)
}
