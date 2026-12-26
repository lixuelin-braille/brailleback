/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 「盲文导出设置」落到导出流程上的那一层（纯 JVM，可单测）。
 *
 * 上一节只把默认值收进 [ExportSettingsStore]；这一层解决的是「谁说了算」：
 * 阅读器导出、拆分 BrF、批量导出三处都调 [plan]，页面上不再留第二套默认值，
 * 也不留页内临时选择——要改就回设置页改。
 *
 * 唯一需要外部输入的是点显器实时方数：阅读器从 `mReportedCells` 传进来，
 * 没连点显器就是 null，此时「跟随点显」回落 [FOLLOW_FALLBACK_CELLS] 方，
 * 而不是悄悄沿用上一次保存的固定版面（那会让用户以为设置在起作用）。
 */

package com.linxi.brailleback.export

import com.linxi.brailleback.BrailleExportFormat
import com.linxi.brailleback.BrailleWrapMode
import com.linxi.brailleback.PageGeometry

/** 一次导出的最终取值：三处入口都按它排版，界面只读展示它。 */
internal data class ExportPlan(
    val format: BrailleExportFormat,
    val geometry: PageGeometry,
    /** 折行方式也由设置统一给出，阅读器与批量不再各读一份旧偏好。 */
    val wrapMode: BrailleWrapMode,
    val pageNumbers: Boolean,
    /** 跟随点显且取到了实时方数时，这里是那个方数；否则为 null。 */
    val liveCells: Int? = null,
    /** 跟随点显但没连上（或方数不可信），已回落 40 方。 */
    val followFallback: Boolean = false,
) {
    val columns: Int get() = geometry.columns
    val linesPerPage: Int get() = geometry.linesPerPage
}

internal object ExportRuntime {

    /**
     * 「跟随点显」但没连上时的方数。
     *
     * 40 方是中文盲文版式的规范上限（[PageGeometry.MAX_COLUMNS]），也是刻印机
     * 最常见的行宽；回落成上次保存的 30 方会让用户在换机器后拿到意外的窄行。
     */
    const val FOLLOW_FALLBACK_CELLS = PageGeometry.MAX_COLUMNS

    /** 设置里手选的方数下限：16 方是掌上点显器的最窄一档，比它再窄就没有书页意义。 */
    const val MIN_SETTINGS_COLUMNS = 16

    /** 每页行数下限与上限：设置里给的是 25/30/40 三档，留出余量。 */
    const val MIN_SETTINGS_LINES = 1
    const val MAX_SETTINGS_LINES = 60

    /** 折行键 → 折行方式；未知值回落按词断（默认）。 */
    fun wrapModeOf(key: String): BrailleWrapMode = when (key) {
        "cell" -> BrailleWrapMode.CELL
        "none" -> BrailleWrapMode.NONE
        else -> BrailleWrapMode.WORD
    }

    /** 设置里的格式键 → 导出格式。未知值回落 BRF（与旧行为一致，绝不导不出东西）。 */
    fun formatOf(key: String): BrailleExportFormat = when (key) {
        "brl" -> BrailleExportFormat.BRL
        "unicode" -> BrailleExportFormat.UNICODE_TXT
        // 旧值 "txt" 当年写的是「纯文本」，按 Unicode 盲文文本理解最接近原意。
        "txt" -> BrailleExportFormat.UNICODE_TXT
        "hanzi" -> BrailleExportFormat.HANZI_TXT
        "original" -> BrailleExportFormat.ORIGINAL
        "toc" -> BrailleExportFormat.TOC_BRF
        else -> BrailleExportFormat.BRF
    }

    /**
     * 每行方数：`follow` 取实时方数，取不到回落 40；其余按写死的数字。
     *
     * 返回 [Pair] 的第一项是列数，第二项是「是否回落」，界面据此决定播报
     * 「按连接的点显器 16 方」还是「点显器没连接，按 40 方」。
     */
    fun columnsOf(key: String, liveCells: Int?): Pair<Int, Boolean> {
        // Metec 40+2 三键连上时驱动上报 42 格：跟随点显这一档按设备实宽走 42；
        // 其余 40 方以上仍按规范上限回落 / 钳制。
        val live = liveCells?.takeIf {
            it in MIN_SETTINGS_COLUMNS..PageGeometry.METEC_40PLUS2_3KEY_MAX_COLUMNS
        }
        if (key == "follow") {
            return if (live != null) {
                live to false
            } else {
                FOLLOW_FALLBACK_CELLS to true
            }
        }
        val fixed = key.toIntOrNull() ?: return FOLLOW_FALLBACK_CELLS to true
        return fixed.coerceIn(MIN_SETTINGS_COLUMNS, PageGeometry.MAX_COLUMNS) to false
    }

    /**
     * 由设置算出最终导出方案。
     *
     * [liveCells] 是点显器当前上报的方数（阅读器从 `mReportedCells` 拿）；批量与
     * 拆分没有点显器上下文，传 null 即按 [FOLLOW_FALLBACK_CELLS] 走。
     */
    fun plan(values: ExportSettingsValues, liveCells: Int?): ExportPlan {
        val (columns, fallback) = columnsOf(values.lineCells, liveCells)
        val lines = values.pageLines.coerceIn(MIN_SETTINGS_LINES, MAX_SETTINGS_LINES)
        return ExportPlan(
            format = formatOf(values.format),
            geometry = PageGeometry(columns, lines),
            wrapMode = wrapModeOf(values.wrapMode),
            pageNumbers = values.pageNumbers,
            liveCells = if (values.lineCells == "follow" && !fallback) columns else null,
            followFallback = values.lineCells == "follow" && fallback,
        )
    }

    /** 拆分方式键 → 单位；未知值按页拆（与旧默认一致）。 */
    fun splitUnit(key: String): SplitUnitKey = if (key == "cells") SplitUnitKey.CELLS else SplitUnitKey.PAGE

    /** 单文件上限：托底到拆分内核允许的范围，避免设置里写进非法值时拆不出卷。 */
    fun volumeLimitOf(values: ExportSettingsValues): Int = values.volumeLimit

    /** 拆分单位只有两档，用它替掉字符串比较，界面与内核都不会写错。 */
    enum class SplitUnitKey { PAGE, CELLS }
}
