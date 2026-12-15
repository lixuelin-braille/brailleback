/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 「盲文导出设置」的偏好读写（Android 侧薄壳）。
 *
 * 唯一规则：
 * - 读写都经过这里，导出流程只读 [load]，页面只写 [put]，不许各自记一份默认值；
 * - 第一次读时按 [ExportSettingsModel.migrations] 把旧 key 的值搬过来，新 key 已有值时不覆盖。
 */

package com.linxi.brailleback.export

import android.content.Context
import com.googlecode.eyesfree.utils.SettingsStore

internal object ExportSettingsStore {

    private const val K_FORMAT = "export_format"
    private const val K_CELLS = "export_line_cells"
    private const val K_PAGE_LINES = "export_page_lines"
    private const val K_PAGE_NUMBERS = "export_page_numbers"
    private const val K_VOLUME_LIMIT = "export_volume_limit"
    private const val K_SPLIT_MODE = "export_split_mode"
    private const val K_NAME_RULE = "export_name_rule"
    private const val K_KEEP_ORIGINAL = "export_keep_original"
    private const val K_KEEP_MARKERS = "export_keep_markers"
    private const val K_DIR = "export_dir"
    private const val K_DUPLICATE = "export_duplicate_policy"
private const val K_BATCH_SIZE = "export_batch_size"

    private val KEYS = listOf(
        "braille_export_format", K_FORMAT, "export_line_cells", K_CELLS,
        "export_page_lines", K_PAGE_LINES, K_PAGE_NUMBERS, "brf_split_pages_per_volume",
        K_VOLUME_LIMIT, K_SPLIT_MODE, K_NAME_RULE, K_KEEP_ORIGINAL, K_KEEP_MARKERS,
        "batch_export_dir", K_DIR, "batch_export_duplicate", K_DUPLICATE, K_BATCH_SIZE,
    )

    fun load(context: Context): ExportSettingsValues {
        val prefs = SettingsStore.get(context)
        migrate(prefs)
        val defaults = ExportSettingsValues()
        return ExportSettingsValues(
            format = prefs.getString(K_FORMAT, defaults.format) ?: defaults.format,
            lineCells = prefs.getString(K_CELLS, defaults.lineCells) ?: defaults.lineCells,
            pageLines = prefs.getInt(K_PAGE_LINES, defaults.pageLines),
            pageNumbers = prefs.getBoolean(K_PAGE_NUMBERS, defaults.pageNumbers),
            volumeLimit = prefs.getInt(K_VOLUME_LIMIT, defaults.volumeLimit),
            splitMode = prefs.getString(K_SPLIT_MODE, defaults.splitMode) ?: defaults.splitMode,
            nameRule = prefs.getString(K_NAME_RULE, defaults.nameRule) ?: defaults.nameRule,
            keepOriginal = prefs.getBoolean(K_KEEP_ORIGINAL, defaults.keepOriginal),
            keepMarkers = prefs.getBoolean(K_KEEP_MARKERS, defaults.keepMarkers),
            exportDir = prefs.getString(K_DIR, defaults.exportDir) ?: defaults.exportDir,
            duplicatePolicy = prefs.getString(K_DUPLICATE, defaults.duplicatePolicy)
                ?: defaults.duplicatePolicy,
            batchSize = prefs.getInt(K_BATCH_SIZE, defaults.batchSize),
        )
    }

    /** 迁移：旧 key → 新 key，值原样搬过去；新 key 已经有值就不动它。 */
    private fun migrate(prefs: android.content.SharedPreferences) {
        val raw = LinkedHashMap<String, Any?>()
        KEYS.forEach { key -> raw[key] = prefs.all[key] }
        val moves = ExportSettingsModel.migrations(raw)
        if (moves.isEmpty()) return
        val editor = prefs.edit()
        moves.forEach { (newKey, value) ->
            when (value) {
                is Int -> editor.putInt(newKey, value)
                is Boolean -> editor.putBoolean(newKey, value)
                is String -> editor.putString(newKey, value)
            }
        }
        editor.apply()
        android.util.Log.i("BrailleExportSettings", "migrated ${moves.size} legacy keys")
    }

    /** 写一项；只写一个键，其余保持不变。 */
    fun put(context: Context, id: ExportSettingId, value: String) {
        val prefs = SettingsStore.get(context)
        val editor = prefs.edit()
        when (id) {
            ExportSettingId.FORMAT -> editor.putString(K_FORMAT, value)
            ExportSettingId.LINE_CELLS -> editor.putString(K_CELLS, value)
            ExportSettingId.PAGE_LINES -> editor.putInt(K_PAGE_LINES, value.toIntOrNull() ?: 25)
            ExportSettingId.PAGE_NUMBERS -> editor.putBoolean(K_PAGE_NUMBERS, value == "on")
            ExportSettingId.VOLUME_LIMIT -> editor.putInt(K_VOLUME_LIMIT, value.toIntOrNull() ?: 100)
            ExportSettingId.SPLIT_MODE -> editor.putString(K_SPLIT_MODE, value)
            ExportSettingId.NAME_RULE -> editor.putString(K_NAME_RULE, value)
            ExportSettingId.KEEP_ORIGINAL -> editor.putBoolean(K_KEEP_ORIGINAL, value == "on")
            ExportSettingId.KEEP_MARKERS -> editor.putBoolean(K_KEEP_MARKERS, value == "on")
            ExportSettingId.EXPORT_DIR -> editor.putString(K_DIR, value)
            ExportSettingId.DUPLICATE_POLICY -> editor.putString(K_DUPLICATE, value)
            ExportSettingId.BATCH_SIZE ->
                editor.putInt(K_BATCH_SIZE, value.toIntOrNull() ?: 40)
        }
        editor.apply()
    }
}
