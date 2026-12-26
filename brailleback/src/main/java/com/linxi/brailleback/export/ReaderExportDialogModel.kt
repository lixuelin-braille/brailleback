/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 阅读器导出弹窗的索引 → 动作映射、格式 / 方数选项顺序与标签拼装（纯 JVM，可单测）。
 *
 * 界面只负责拼文案和回调，分派规则收在这里：索引序号一旦在别处被改乱，
 * 单测先红，不会出现「点第 3 条却进了设置页」的静默错位。
 */

package com.linxi.brailleback.export

/** 导出弹窗顶层条目动作；越界索引归到 [DISMISS]，与旧「其余一律关掉」一致。 */
internal enum class ExportSetupAction {
    /** 0：按当前设置开始导出。 */
    START,

    /** 1：进导出格式选择。 */
    FORMAT,

    /** 2：进方数（版面）选择。 */
    CELLS,

    /** 3：去「盲文导出设置」页。 */
    SETTINGS,

    /** 索引越界：关闭弹窗，不做动作。 */
    DISMISS,
}

internal object ReaderExportDialogModel {

    const val START = 0
    const val FORMAT = 1
    const val CELLS = 2
    const val SETTINGS = 3

    /** 顶层顺序：0 开始导出、1 格式、2 方数、3 去设置页；越界一律关闭弹窗。 */
    fun actionAt(index: Int): ExportSetupAction = when (index) {
        START -> ExportSetupAction.START
        FORMAT -> ExportSetupAction.FORMAT
        CELLS -> ExportSetupAction.CELLS
        SETTINGS -> ExportSetupAction.SETTINGS
        else -> ExportSetupAction.DISMISS
    }

    /**
     * 导出格式选项顺序：直接取 [ExportFormatCatalog.entries] 的声明顺序，
     * 与设置页、阅读器、书架批量共用同一个键（brf / brl / unicode / hanzi / original / toc）。
     */
    val FORMAT_CHOICES: List<String> = ExportFormatCatalog.entries.map { it.key }

    /** 格式条目序号 → 格式键（brf / brl / unicode / hanzi / original / toc）；越界返回 null。 */
    fun formatChoiceKey(index: Int): String? = FORMAT_CHOICES.getOrNull(index)

    /** 格式键 → 条目序号；找不到返回 -1。 */
    fun formatChoiceIndex(key: String): Int =
        FORMAT_CHOICES.indexOf(key).let { if (it < 0) -1 else it }

    /**
     * 方数选项顺序：跟随点显 → 固定档 → 自定义…。
     * 键与设置页 [ExportSettingsModel.LINE_CELLS] 保持同一套，两边读写同一个 store。
     */
    val CELL_CHOICES: List<String> = listOf(
        "follow", "40", "32", "30", "16", ExportCustomLayout.CUSTOM_KEY,
    )

    /** 条目序号 → 方数键；越界返回 null。 */
    fun cellsChoiceKey(index: Int): String? = CELL_CHOICES.getOrNull(index)

    /** 方数键 → 条目序号；找不到返回 -1。 */
    fun cellsChoiceIndex(key: String): Int =
        CELL_CHOICES.indexOf(key).let { if (it < 0) -1 else it }

    /** 给当前项标签追加「（当前）」标注；纯拼装，便于单测。 */
    fun markCurrent(label: String, currentSuffix: String): String = "$label$currentSuffix"
}
