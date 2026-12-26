/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 「盲文导出设置」的数据模型与迁移规则（纯 JVM，可单测）。
 *
 * 这一节是「集中」：把原本散在导出流程里的默认值收成一处，按钮侧只读这里，不再各留一套硬编码。
 * 本轮只搬不改进：所有默认值保持与现有流程一致（页面/分拆用 30 方 25 行、拆卷按页、同名改名）。
 *
 * 每个设置项的朗读口径固定为：项名 → 当前值 → 改动后影响（[ExportSettingRow.readText]），
 * 改完立刻生效并播报新值（界面层做，见 ExportSettingsComposeActivity）。
 */

package com.linxi.brailleback.export

/** 一项设置的标识；顺序由 [ExportSettingsModel.groups] 决定，界面不能另排。 */
internal enum class ExportSettingId {
    FORMAT,
    LINE_CELLS,
    WRAP_MODE,
    PAGE_LINES,
    PAGE_NUMBERS,
    VOLUME_LIMIT,
    SPLIT_MODE,
    NAME_RULE,
    EXPORT_DIR,
    DUPLICATE_POLICY,
    BATCH_SIZE,
}

/** 当前取值集合；全部是「键 + 展示名」的形式，方便存偏好与朗读。 */
internal data class ExportSettingsValues(
    val format: String = "brf",
    val lineCells: String = "follow",
    /** 折行方式：word / cell / none，默认按词断。 */
    val wrapMode: String = "word",
    val pageLines: Int = 25,
    val pageNumbers: Boolean = false,
    // 沿用现有拆分默认：按页拆 500 页一卷（BrfSplit.DEFAULT_PAGES_PER_VOLUME），搬家不改行为。
    val volumeLimit: Int = 500,
    val splitMode: String = "page",
    val nameRule: String = "book_index",
    val exportDir: String = "",
    val duplicatePolicy: String = "rename",
    // 一批多少本：超过就自动分批，批与批之间不打扰用户（见 docs/241 第 8 节）。
    val batchSize: Int = 40,
)

internal data class ExportSettingRow(
    val id: ExportSettingId,
    val name: String,
    val value: String,
    val effect: String,
) {
    /** 读屏原文：项名 → 当前值 → 改动后影响。 */
    val readText: String get() = "$name，当前值 $value，改动后影响 $effect"
}

internal data class ExportSettingGroup(val label: String, val rows: List<ExportSettingRow>)

internal object ExportSettingsModel {

    const val GROUP_FORMAT = "格式"
    const val GROUP_LAYOUT = "版面"
    const val GROUP_SPLIT = "拆分"
    const val GROUP_BATCH = "批量"

    /**
     * 选项表：值 → 读法。值写进偏好，读法给读屏。
     *
     * 六个值与 [com.linxi.brailleback.BrailleExportFormat] 的六档真实格式一一对应：
     * BRF = NABCC ASCII 点序、BRL = Unicode 盲文、Unicode 文本、汉字反译、
     * 原文件另存、目录 BRF。标签必须与菜单 strings 逐字一致（阅读器导出对话框
     * 与设置页说的是同一份格式名，不能各叫各的）。
     */
    val FORMATS: List<Pair<String, String>> =
        ExportFormatCatalog.entries.map { it.key to it.settingsLabel }
    val LINE_CELLS = listOf(
        "follow" to "跟随点显",
        "40" to "每行 40 方",
        "32" to "每行 32 方",
        "30" to "每行 30 方（中文常用）",
        "16" to "每行 16 方",
        ExportCustomLayout.CUSTOM_KEY to "自定义…",
    )

    /** 每页行数固定档；落盘是 int，这里用字符串键与选择表对齐。 */
    val PAGE_LINES_OPTIONS = listOf(
        "25" to "25 行",
        "30" to "30 行",
        "40" to "40 行",
        ExportCustomLayout.CUSTOM_KEY to "自定义…",
    )

    /** 方数固定档键（不含跟随与自定义占位），供「是否手填自定义」判定。 */
    private val FIXED_CELL_KEYS: Set<String> =
        LINE_CELLS.map { it.first }
            .filter { it != "follow" && it != ExportCustomLayout.CUSTOM_KEY }
            .toSet()

    /** 行数固定档数值，供「是否手填自定义」判定。 */
    private val FIXED_LINE_VALUES: Set<Int> =
        PAGE_LINES_OPTIONS.mapNotNull { it.first.toIntOrNull() }.toSet()

    val WRAP_MODES = listOf(
        "word" to "按词断",
        "cell" to "按方数硬切",
        "none" to "不折行",
    )
    val SPLIT_MODES = listOf("page" to "按页拆", "cells" to "按方数拆")
    val NAME_RULES = listOf("book_index" to "书名 + 序号", "book_only" to "只用书名")
    val DUPLICATE_POLICIES = listOf("rename" to "改名", "skip" to "跳过", "overwrite" to "覆盖")

    /** 键 → 读法；未知值原样回显，不吞成默认值（避免「用户明明设过却显示别的」）。 */
    fun labelOf(options: List<Pair<String, String>>, key: String): String =
        options.firstOrNull { it.first == key }?.second ?: key

    fun formatLabel(values: ExportSettingsValues) = labelOf(FORMATS, values.format)
    fun cellsLabel(values: ExportSettingsValues) = cellsLabelOf(values.lineCells)
    fun wrapModeLabel(values: ExportSettingsValues) = labelOf(WRAP_MODES, values.wrapMode)
    fun splitModeLabel(values: ExportSettingsValues) = labelOf(SPLIT_MODES, values.splitMode)
    fun nameRuleLabel(values: ExportSettingsValues) = labelOf(NAME_RULES, values.nameRule)
    fun duplicateLabel(values: ExportSettingsValues) = labelOf(DUPLICATE_POLICIES, values.duplicatePolicy)

    /**
     * 每行方数读法：固定档 / 跟随点显走选项表；落在范围内的手填数字念成
     * 「每行 N 方（自定义）」，不把数字键裸露出来；非法值回落原值回显。
     */
    fun cellsLabelOf(key: String): String = when {
        key == ExportCustomLayout.CUSTOM_KEY -> "自定义…"
        ExportCustomLayout.isCustomCellsKey(key, FIXED_CELL_KEYS) ->
            "每行 ${key.trim()} 方（自定义）"
        else -> labelOf(LINE_CELLS, key)
    }

    /** 每页行数读法：固定档念「N 行」，手填数字念成「每页 N 行（自定义）」。 */
    fun linesLabelOf(lines: Int): String {
        val fixed = PAGE_LINES_OPTIONS.firstOrNull { it.first == lines.toString() }
        return fixed?.second ?: "每页 $lines 行（自定义）"
    }

    /** 当前方数是否手填自定义（设置页选中态 / 提示用）。 */
    fun isCustomCells(values: ExportSettingsValues): Boolean =
        ExportCustomLayout.isCustomCellsKey(values.lineCells, FIXED_CELL_KEYS)

    /** 当前行数是否手填自定义。 */
    fun isCustomLines(values: ExportSettingsValues): Boolean =
        ExportCustomLayout.isCustomLinesValue(values.pageLines, FIXED_LINE_VALUES)

    const val SPLIT_MODE_PAGE = "page"

    /** 每卷上限单位：按页拆用「页」，按方数/行数拆用「行」。 */
    internal fun volumeUnit(splitMode: String): String =
        if (splitMode == SPLIT_MODE_PAGE) "页" else "行"

    /** 上限行名随拆分方式变：按页拆念「每卷页数」，按行/方数拆念「每卷行数」。 */
    internal fun volumeRowName(splitMode: String): String =
        if (splitMode == SPLIT_MODE_PAGE) "每卷页数" else "每卷行数"

    internal fun volumeRowEffect(splitMode: String): String =
        if (splitMode == SPLIT_MODE_PAGE) "超过多少页拆卷；调小会拆出更多卷"
        else "超过多少行拆卷；调小会拆出更多卷"

    /** 四组（格式 / 版面 / 拆分 / 批量），项数 1+4+3+3 = 11。 */
    fun groups(values: ExportSettingsValues): List<ExportSettingGroup> = listOf(
        ExportSettingGroup(
            GROUP_FORMAT,
            listOf(
                row(
                    ExportSettingId.FORMAT,
                    "导出格式",
                    formatLabel(values),
                    "不同格式的写法与分页不同：BRF 分页可带页码，BRL 折行不分页，Unicode 文本不折行，汉字版不排版",
                ),
            ),
        ),
        ExportSettingGroup(
            GROUP_LAYOUT,
            listOf(
                row(
                    ExportSettingId.LINE_CELLS,
                    "每行方数",
                    cellsLabel(values),
                    "方数越少每行越短、行数越多；跟随点显按当前点显器上报的方数走",
                ),
                row(
                    ExportSettingId.WRAP_MODE,
                    "折行方式",
                    wrapModeLabel(values),
                    "按词断在词间空方换行；按方数硬切填满每行；不折行保留原书每行；只影响分页盲文格式",
                ),
                row(
                    ExportSettingId.PAGE_LINES,
                    "每页行数",
                    linesLabelOf(values.pageLines),
                    "只影响分页与页码位置，不影响文字",
                ),
                row(
                    ExportSettingId.PAGE_NUMBERS,
                    "页码",
                    if (values.pageNumbers) "带页码" else "不带页码",
                    "带页码时每页第一行印「第几页」占一行，正文可用行数少一行；只有 BRF 分页",
                ),
            ),
        ),
        ExportSettingGroup(
            GROUP_SPLIT,
            listOf(
                row(
                    ExportSettingId.VOLUME_LIMIT,
                    volumeRowName(values.splitMode),
                    "${values.volumeLimit} ${volumeUnit(values.splitMode)}",
                    volumeRowEffect(values.splitMode),
                ),
                row(
                    ExportSettingId.SPLIT_MODE,
                    "拆分方式",
                    splitModeLabel(values),
                    "按页拆按版面页数走，按方数拆只看方数上限",
                ),
                row(
                    ExportSettingId.NAME_RULE,
                    "拆分后命名",
                    nameRuleLabel(values),
                    "书名 + 序号会得到「书名-1.brf」这种名字，只用书名会重名，冲突时按同名处理规则办",
                ),
            ),
        ),
        ExportSettingGroup(
            GROUP_BATCH,
            listOf(
                row(
                    ExportSettingId.EXPORT_DIR,
                    "导出目录",
                    values.exportDir.ifBlank { "暂不可用（还没选过目录）" },
                    "批量导出会先落到这个目录；没选过就先让用户选一次",
                ),
                row(
                    ExportSettingId.DUPLICATE_POLICY,
                    "同名文件处理",
                    duplicateLabel(values),
                    "改名会在文件名后加序号；跳过不覆盖已有文件；覆盖会替换同名文件",
                ),
                row(
                    ExportSettingId.BATCH_SIZE,
                    "每批本数",
                    "${values.batchSize} 本",
                    "一次选超过这个数就自动分成几批跑，批与批之间不用你操作，只是让一次喘口气",
                ),
            ),
        ),
    )

    private fun row(id: ExportSettingId, name: String, value: String, effect: String) =
        ExportSettingRow(id = id, name = name, value = value, effect = effect)

    /**
     * 旧 key → 新 key 迁移：旧 key 存在就搬它的值，值不合法才回落默认。
     *
     * 迁移只在「新 key 还没有值」时生效，绝不覆盖用户已经在新设置里选过的值；
     * 搬家前后都保留用户原来的选择（不能因为改 key 把人家的设置变回默认）。
     */
    val LEGACY_ALIASES: Map<String, String> = mapOf(
        "braille_export_format" to "export_format",
        "export_line_cells" to "export_line_cells",
        "export_page_lines" to "export_page_lines",
        "brf_split_pages_per_volume" to "export_volume_limit",
        "batch_export_dir" to "export_dir",
        "batch_export_duplicate" to "export_duplicate_policy",
    )

    /** 按别名表算出「哪些旧值该搬到哪个新键」；纯函数，便于单测。 */
    fun migrations(raw: Map<String, Any?>): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        LEGACY_ALIASES.forEach { (oldKey, newKey) ->
            val old = raw[oldKey] ?: return@forEach
            if (raw.containsKey(newKey)) return@forEach
            out[newKey] = old
        }
        return out
    }

    /** 拆分后的文件名：书名 + 序号 + 扩展名（序号从 1 起，两位补零到 99 为止）。 */
    fun splitFileName(stem: String, index: Int, extension: String, rule: String): String {
        val base = stem.trim().ifEmpty { "volume" }
        val suffix = when (rule) {
            "book_only" -> ""
            else -> "-${index.toString().padStart(2, '0')}"
        }
        val ext = extension.removePrefix(".")
        return "$base$suffix.$ext"
    }
}
