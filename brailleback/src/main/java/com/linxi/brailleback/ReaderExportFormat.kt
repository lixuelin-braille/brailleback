/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 阅读器导出：格式文案映射与旧折行偏好迁移（自 ReaderExport.kt 拆出，保持单文件函数数在 detekt 阈值内）。
 */

package com.linxi.brailleback

import com.linxi.brailleback.compose.ReaderDialog
import com.linxi.brailleback.export.ExportFormatCatalog
import com.linxi.brailleback.export.ExportPlan
import com.linxi.brailleback.export.ExportSettingId
import com.linxi.brailleback.export.ExportSettingsModel
import com.linxi.brailleback.export.ExportSettingsStore
import com.linxi.brailleback.export.ReaderExportDialogModel

internal fun exportFormatLabelRes(format: BrailleExportFormat): Int =
    ExportFormatCatalog.entryOf(format).labelRes

internal fun exportFormatDescRes(format: BrailleExportFormat): Int =
    ExportFormatCatalog.entryOf(format).descRes

/** 导出折行方式：统一从 [ExportPlan.wrapMode] 取，不再在调用侧另读旧偏好。 */
internal fun BrailleReaderActivity.exportWrapMode(): BrailleWrapMode = exportPlan().wrapMode

/** 弹窗顶部那句「方数从哪来」：实时方数 / 未连接回落 / 固定方数三种说法。 */
internal fun BrailleReaderActivity.followNote(plan: ExportPlan): String = when {
        plan.liveCells != null ->
            getString(R.string.braille_reader_export_setup_hint_live, plan.liveCells)
        plan.followFallback ->
            getString(R.string.braille_reader_export_setup_hint_fallback, plan.columns)
        else -> getString(R.string.braille_reader_export_setup_hint_fixed, plan.columns)
    }

/** 导出格式选择列表：按目录顺序列出六种格式与用途说明，当前项带「（当前）」。 */
internal fun BrailleReaderActivity.showExportFormatDialog() {
        val plan = exportPlan()
        val currentKey = ExportFormatCatalog.keyOf(plan.format)
        val currentSuffix = getString(R.string.braille_reader_export_cells_current)
        val labels = ExportFormatCatalog.entries.map { entry ->
            val choiceLabel = getString(entry.labelRes)
            if (entry.key == currentKey) {
                ReaderExportDialogModel.markCurrent(choiceLabel, currentSuffix)
            } else {
                choiceLabel
            }
        }
        val descriptions = ExportFormatCatalog.entries.map { getString(it.descRes) }
        readerDialog = ReaderDialog.ExportFormatChoices(
            title = getString(R.string.braille_reader_export_format_title),
            labels = labels,
            descriptions = descriptions,
        )
    }

/** 格式列表选一条：写回同一 store 并播报，再回导出主弹窗刷新「开始导出」摘要。 */
internal fun BrailleReaderActivity.onExportFormatPicked(index: Int) {
        val key = ReaderExportDialogModel.formatChoiceKey(index)
            ?: run { readerDialog = null; return }
        ExportSettingsStore.put(this, ExportSettingId.FORMAT, key)
        announce(getString(
            R.string.export_settings_changed, "导出格式",
            ExportSettingsModel.labelOf(ExportSettingsModel.FORMATS, key)))
        showExportSetup()
    }
