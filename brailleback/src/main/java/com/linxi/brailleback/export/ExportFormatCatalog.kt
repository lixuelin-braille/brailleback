/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 导出格式的单一目录：枚举 ↔ 设置键 ↔ 界面文案 ↔ 是否支持批量，全项目只此一份。
 *
 * 之前阅读器导出弹窗、设置页、书架批量弹窗各维护过一套标签/顺序/说明映射；
 * 现在都从这里取，新增或改名只改这一张表。
 */

package com.linxi.brailleback.export

import com.linxi.brailleback.BrailleExportFormat
import com.linxi.brailleback.R

/** 一种导出格式的完整描述。 */
internal data class ExportFormatEntry(
    val format: BrailleExportFormat,
    /** 写进 [ExportSettingsStore] 的稳定键，不随界面改动。 */
    val key: String,
    /** 设置页纯 JVM 模型使用的读法（与 strings 文案逐字一致）。 */
    val settingsLabel: String,
    val labelRes: Int,
    val descRes: Int,
    /** 批量导出是否支持：目录页要两遍排版，批量不开放。 */
    val batchable: Boolean,
)

internal object ExportFormatCatalog {

    /** 声明顺序即所有格式弹窗的展示顺序。 */
    val entries: List<ExportFormatEntry> = listOf(
        ExportFormatEntry(
            BrailleExportFormat.BRF, "brf", "BRF（ASCII 盲文）",
            R.string.braille_reader_export_fmt_brf,
            R.string.braille_reader_export_fmt_brf_desc,
            batchable = true,
        ),
        ExportFormatEntry(
            BrailleExportFormat.BRL, "brl", "BRL（Unicode 盲文）",
            R.string.braille_reader_export_fmt_brl,
            R.string.braille_reader_export_fmt_brl_desc,
            batchable = true,
        ),
        ExportFormatEntry(
            BrailleExportFormat.UNICODE_TXT, "unicode", "文本（Unicode 盲文）",
            R.string.braille_reader_export_fmt_utf,
            R.string.braille_reader_export_fmt_utf_desc,
            batchable = true,
        ),
        ExportFormatEntry(
            BrailleExportFormat.HANZI_TXT, "hanzi", "文本（汉字版，反译）",
            R.string.braille_reader_export_fmt_hanzi,
            R.string.braille_reader_export_fmt_hanzi_desc,
            batchable = true,
        ),
        ExportFormatEntry(
            BrailleExportFormat.ORIGINAL, "original", "原文件（不做转换）",
            R.string.braille_reader_export_fmt_orig,
            R.string.braille_reader_export_fmt_orig_desc,
            batchable = true,
        ),
        ExportFormatEntry(
            BrailleExportFormat.TOC_BRF, "toc", "目录（盲文）",
            R.string.braille_reader_export_fmt_toc,
            R.string.braille_reader_export_fmt_toc_desc,
            batchable = false,
        ),
    )

    /** 全部格式（阅读器 / 设置页弹窗顺序）。 */
    val formats: List<BrailleExportFormat> = entries.map { it.format }

    /** 批量可用的格式（过滤掉不支持批量的目录格式）。 */
    val batchEntries: List<ExportFormatEntry> = entries.filter { it.batchable }

    fun entryOf(format: BrailleExportFormat): ExportFormatEntry =
        entries.firstOrNull { it.format == format }
            ?: entries.first()

    fun entryOfKey(key: String): ExportFormatEntry? =
        entries.firstOrNull { it.key == key }

    fun keyOf(format: BrailleExportFormat): String = entryOf(format).key

    /** 序号 → 格式；越界或负数一律回落 BRF（默认格式）。 */
    fun formatAt(index: Int): BrailleExportFormat =
        formats.getOrElse(index) { BrailleExportFormat.BRF }
}
