/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 「盲文导出设置」页：五组（格式 / 版面 / 拆分 / 内容 / 批量），逐行可聚焦。
 *
 * 交互口径：
 * - 每行读「项名，当前值 X，改动后影响 …」；点进去弹选择列表，选完立刻写偏好并**主动播报**新值，
 *   不静默生效（盲人用户看不到数字变化，只能靠这一句确认）；
 * - 「导出目录」这种没法用选项表达的项，点进去让用户选一次目录，选完同样播报；
 * - 未导入文件时依赖文件的项（导出目录无值）读成「暂不可用」并说明原因；
 * - 值统一由 [ExportSettingsStore] 读写，导出流程（拆分 BrF / 批量导出）只读同一份，不再各留硬编码。
 */

@file:Suppress("TooManyFunctions")

package com.linxi.brailleback.export

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.linxi.brailleback.R
import com.linxi.brailleback.compose.SettingsChoiceDialog
import com.linxi.brailleback.compose.settingsSectionHeader

@OptIn(ExperimentalMaterial3Api::class)
class ExportSettingsComposeActivity : AppCompatActivity() {

    private var values by mutableStateOf(ExportSettingsValues())
    private var dialog by mutableStateOf<ExportSettingId?>(null)

    private val pickDir = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            ExportSettingsStore.put(this, ExportSettingId.EXPORT_DIR, uri.toString())
            values = ExportSettingsStore.load(this)
            announce(getString(R.string.export_settings_dir_changed))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        values = ExportSettingsStore.load(this)
        setContent {
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = { Text(getString(R.string.export_settings_title), maxLines = 1) },
                        navigationIcon = {
                            IconButton(onClick = { finish() }) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = getString(R.string.compose_settings_back),
                                )
                            }
                        },
                    )
                },
            ) { padding ->
                ExportSettingsScreen(
                    groups = ExportSettingsModel.groups(values),
                    openHint = getString(R.string.export_settings_open_hint),
                    onOpen = { id -> onRow(id) },
                    modifier = Modifier.padding(padding),
                )
            }
            val pending = dialog
            if (pending != null) {
                SettingsChoiceDialog(
                    title = getString(R.string.export_settings_choose),
                    entries = optionLabels(pending),
                    values = optionValues(pending),
                    currentValue = currentValueOf(pending),
                    cancelLabel = getString(R.string.compose_settings_back),
                    selectedLabel = getString(R.string.export_settings_selected),
                    unselectedLabel = getString(R.string.export_settings_unselected),
                    onSelect = { key -> apply(pending, key) },
                    onDismiss = { dialog = null },
                )
            }
        }
    }

    /** 该行对应的选项表（值 → 读法）；返回空表示这一项不是选选项。 */
    private fun optionPairs(id: ExportSettingId): List<Pair<String, String>> = when (id) {
        ExportSettingId.FORMAT -> ExportSettingsModel.FORMATS
        ExportSettingId.LINE_CELLS -> ExportSettingsModel.LINE_CELLS
        ExportSettingId.PAGE_LINES -> listOf("25" to "25 行", "30" to "30 行", "40" to "40 行")
        ExportSettingId.PAGE_NUMBERS -> listOf("on" to "带页码", "off" to "不带页码")
        // 取值范围与 BrfSplit 的 MIN/MAX_PAGES_PER_VOLUME（100..2000）对齐。
        ExportSettingId.VOLUME_LIMIT ->
            listOf("100" to "100", "500" to "500", "1000" to "1000", "2000" to "2000")
        ExportSettingId.SPLIT_MODE -> ExportSettingsModel.SPLIT_MODES
        ExportSettingId.NAME_RULE -> ExportSettingsModel.NAME_RULES
        ExportSettingId.KEEP_ORIGINAL -> listOf("on" to "保留", "off" to "不保留")
        ExportSettingId.KEEP_MARKERS -> listOf("on" to "保留", "off" to "不保留")
        ExportSettingId.DUPLICATE_POLICY -> ExportSettingsModel.DUPLICATE_POLICIES
        // 一批多少本：超过就自动分批（40 是默认，也是 120 本压测里的建议上限）。
        ExportSettingId.BATCH_SIZE ->
            listOf("40" to "40 本", "20" to "20 本", "60" to "60 本", "80" to "80 本")
        ExportSettingId.EXPORT_DIR -> emptyList()
    }

    private fun optionLabels(id: ExportSettingId) = optionPairs(id).map { it.second }
    private fun optionValues(id: ExportSettingId) = optionPairs(id).map { it.first }

    private fun currentValueOf(id: ExportSettingId): String = when (id) {
        ExportSettingId.FORMAT -> values.format
        ExportSettingId.LINE_CELLS -> values.lineCells
        ExportSettingId.PAGE_LINES -> values.pageLines.toString()
        ExportSettingId.PAGE_NUMBERS -> if (values.pageNumbers) "on" else "off"
        ExportSettingId.VOLUME_LIMIT -> values.volumeLimit.toString()
        ExportSettingId.SPLIT_MODE -> values.splitMode
        ExportSettingId.NAME_RULE -> values.nameRule
        ExportSettingId.KEEP_ORIGINAL -> if (values.keepOriginal) "on" else "off"
        ExportSettingId.KEEP_MARKERS -> if (values.keepMarkers) "on" else "off"
        ExportSettingId.DUPLICATE_POLICY -> values.duplicatePolicy
        ExportSettingId.BATCH_SIZE -> values.batchSize.toString()
        ExportSettingId.EXPORT_DIR -> values.exportDir
    }

    private fun onRow(id: ExportSettingId) {
        if (id == ExportSettingId.EXPORT_DIR) {
            pickDir.launch(null)
            return
        }
        dialog = id
    }

    /** 写偏好 → 重新读 → 播报新值；每一步都走同一个 store，按钮侧读到的是同一份。 */
    private fun apply(id: ExportSettingId, key: String) {
        dialog = null
        ExportSettingsStore.put(this, id, key)
        values = ExportSettingsStore.load(this)
        val row = ExportSettingsModel.groups(values)
            .flatMap { it.rows }
            .firstOrNull { it.id == id } ?: return
        announce(getString(R.string.export_settings_changed, row.name, row.value))
    }

    private fun announce(message: String) {
        window.decorView.announceForAccessibility(message)
    }
}

/** 五组设置列表；每行一个焦点，读「项名，当前值 …，改动后影响 …」。 */
@Composable
internal fun ExportSettingsScreen(
    groups: List<ExportSettingGroup>,
    openHint: String,
    onOpen: (ExportSettingId) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(modifier = modifier.fillMaxWidth()) {
        groups.forEach { group ->
            settingsSectionHeader(group.label)
            items(group.rows.size, key = { index -> "${group.label}#$index" }) { index ->
                val row = group.rows[index]
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clickable(onClickLabel = openHint) { onOpen(row.id) }
                        .semantics(mergeDescendants = true) {
                            contentDescription = row.readText
                        }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Text(
                        text = row.readText,
                        modifier = Modifier.clearAndSetSemantics {},
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }
        }
    }
}
