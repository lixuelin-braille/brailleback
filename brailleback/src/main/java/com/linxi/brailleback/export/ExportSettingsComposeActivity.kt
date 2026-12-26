/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 「盲文导出设置」页：四组（格式 / 版面 / 拆分 / 批量），逐行可聚焦。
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

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.linxi.brailleback.R
import com.linxi.brailleback.compose.SettingsChoiceDialog
import com.linxi.brailleback.compose.settingsSectionHeader

@OptIn(ExperimentalMaterial3Api::class)
class ExportSettingsComposeActivity : AppCompatActivity() {

    private var values by mutableStateOf(ExportSettingsValues())
    private var dialog by mutableStateOf<ExportSettingId?>(null)

    /** 选中「自定义…」后打开的数字输入项；null 表示没开。 */
    private var customFor by mutableStateOf<ExportSettingId?>(null)

    private val pickDir = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            // 选目录时一并申请持久写权限：否则重启后设置里还显示这个目录，写盘却会 EACCES。
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            } catch (e: SecurityException) {
                android.util.Log.w("ExportSettings", "目录权限无法持久化：${e.message}")
            }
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
            val pendingCustom = customFor
            if (pendingCustom != null) {
                SettingsCustomNumberDialog(
                    spec = SettingsCustomNumberSpec(
                        title = customTitle(pendingCustom),
                        hint = customHint(pendingCustom),
                        initial = customInitial(pendingCustom),
                        invalidMessage = customInvalid(pendingCustom),
                        min = if (pendingCustom == ExportSettingId.LINE_CELLS) {
                            ExportCustomLayout.MIN_CELLS
                        } else {
                            ExportCustomLayout.MIN_LINES
                        },
                        max = if (pendingCustom == ExportSettingId.LINE_CELLS) {
                            ExportCustomLayout.MAX_CELLS
                        } else {
                            ExportCustomLayout.MAX_LINES
                        },
                        okLabel = getString(android.R.string.ok),
                        cancelLabel = getString(R.string.compose_settings_back),
                    ),
                    onConfirm = { confirmCustom(pendingCustom, it) },
                    onDismiss = { customFor = null },
                )
            }
        }
    }

    /** 该行对应的选项表（值 → 读法）；返回空表示这一项不是选选项。 */
    private fun optionPairs(id: ExportSettingId): List<Pair<String, String>> = when (id) {
        ExportSettingId.FORMAT -> ExportSettingsModel.FORMATS
        ExportSettingId.LINE_CELLS -> ExportSettingsModel.LINE_CELLS
        ExportSettingId.WRAP_MODE -> ExportSettingsModel.WRAP_MODES
        ExportSettingId.PAGE_LINES -> ExportSettingsModel.PAGE_LINES_OPTIONS
        ExportSettingId.PAGE_NUMBERS -> listOf("on" to "带页码", "off" to "不带页码")
        // 取值范围与 BrfSplit 的 MIN/MAX_PAGES_PER_VOLUME（100..2000）对齐。
        ExportSettingId.VOLUME_LIMIT ->
            listOf("100" to "100", "500" to "500", "1000" to "1000", "2000" to "2000")
        ExportSettingId.SPLIT_MODE -> ExportSettingsModel.SPLIT_MODES
        ExportSettingId.NAME_RULE -> ExportSettingsModel.NAME_RULES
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
        ExportSettingId.LINE_CELLS ->
            if (ExportSettingsModel.isCustomCells(values)) ExportCustomLayout.CUSTOM_KEY
            else values.lineCells
        ExportSettingId.WRAP_MODE -> values.wrapMode
        ExportSettingId.PAGE_LINES ->
            if (ExportSettingsModel.isCustomLines(values)) ExportCustomLayout.CUSTOM_KEY
            else values.pageLines.toString()
        ExportSettingId.PAGE_NUMBERS -> if (values.pageNumbers) "on" else "off"
        ExportSettingId.VOLUME_LIMIT -> values.volumeLimit.toString()
        ExportSettingId.SPLIT_MODE -> values.splitMode
        ExportSettingId.NAME_RULE -> values.nameRule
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

    /** 选固定档：写偏好 → 重新读 → 播报新值；选「自定义…」先弹数字输入框。 */
    private fun apply(id: ExportSettingId, key: String) {
        if (key == ExportCustomLayout.CUSTOM_KEY) {
            // 选「自定义…」先关掉选项列表，避免两层弹窗同时叠在屏幕上。
            dialog = null
            customFor = id
            return
        }
        dialog = null
        ExportSettingsStore.put(this, id, key)
        values = ExportSettingsStore.load(this)
        announceChanged(id)
    }

    /** 自定义数字确认：校验通过才写偏好并关闭；非法输入留在弹窗内由组件报错。 */
    private fun confirmCustom(id: ExportSettingId, raw: String) {
        val parsed = when (id) {
            ExportSettingId.LINE_CELLS -> ExportCustomLayout.parseCells(raw)
            ExportSettingId.PAGE_LINES -> ExportCustomLayout.parseLines(raw)
            else -> null
        } ?: return
        customFor = null
        dialog = null
        ExportSettingsStore.put(this, id, parsed.toString())
        values = ExportSettingsStore.load(this)
        announceChanged(id)
    }

    /** 写后重读 → 播报新值；每一步都走同一个 store，按钮侧读到的是同一份。 */
    private fun announceChanged(id: ExportSettingId) {
        val row = ExportSettingsModel.groups(values)
            .flatMap { it.rows }
            .firstOrNull { it.id == id } ?: return
        announce(getString(R.string.export_settings_changed, row.name, row.value))
    }

    private fun customTitle(id: ExportSettingId): String = when (id) {
        ExportSettingId.LINE_CELLS -> getString(R.string.export_settings_custom_cells_title)
        ExportSettingId.PAGE_LINES -> getString(R.string.export_settings_custom_lines_title)
        else -> getString(R.string.export_settings_choose)
    }

    private fun customHint(id: ExportSettingId): String = when (id) {
        ExportSettingId.LINE_CELLS -> getString(R.string.export_settings_custom_cells_hint)
        ExportSettingId.PAGE_LINES -> getString(R.string.export_settings_custom_lines_hint)
        else -> ""
    }

    private fun customInvalid(id: ExportSettingId): String = when (id) {
        ExportSettingId.LINE_CELLS -> getString(R.string.export_settings_custom_invalid_cells)
        ExportSettingId.PAGE_LINES -> getString(R.string.export_settings_custom_invalid_lines)
        else -> ""
    }

    /** 预填当前有效值：跟随点显 / 非法值留空，让用户重输；已有数字直接带上。 */
    private fun customInitial(id: ExportSettingId): String = when (id) {
        ExportSettingId.LINE_CELLS ->
            ExportCustomLayout.parseCells(values.lineCells)?.toString() ?: ""
        ExportSettingId.PAGE_LINES -> values.pageLines.toString()
        else -> ""
    }

    private fun announce(message: String) {
        window.decorView.announceForAccessibility(message)
    }
}

/** 四组设置列表；每行一个焦点，读「项名，当前值 …，改动后影响 …」。 */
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

/** 自定义数字输入弹窗的静态内容；收成值对象，避免函数参数超过 detekt 阈值。 */
internal data class SettingsCustomNumberSpec(
    val title: String,
    val hint: String,
    val initial: String,
    val invalidMessage: String,
    val min: Int,
    val max: Int,
    val okLabel: String,
    val cancelLabel: String,
)

/**
 * 自定义数字输入弹窗（每行方数 / 每页行数共用）。
 *
 * 与阅读器侧 [com.linxi.brailleback.compose.NumberInputDialog] 同一套口径：
 * 用 label 念出范围；输错或越界不关窗，错误文案留在输入框下方并主动播报。
 * 组件不认识业务偏好键，区间与文案都由调用方给。
 */
@Composable
internal fun SettingsCustomNumberDialog(
    spec: SettingsCustomNumberSpec,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val title = spec.title
    val hint = spec.hint
    val initial = spec.initial
    val invalidMessage = spec.invalidMessage
    val min = spec.min
    val max = spec.max
    val okLabel = spec.okLabel
    val cancelLabel = spec.cancelLabel
    var input by remember { mutableStateOf(initial) }
    var error by remember { mutableStateOf<String?>(null) }
    val view = LocalView.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TextField(
                    value = input,
                    onValueChange = { input = it; error = null },
                    label = { Text(hint) },
                    isError = error != null,
                    singleLine = true,
                )
                error?.let { message ->
                    Text(
                        text = message,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .padding(top = 8.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val n = input.trim().toIntOrNull()
                if (n == null || n !in min..max) {
                    error = invalidMessage
                    view.announceForAccessibility(invalidMessage)
                } else {
                    error = null
                    onConfirm(input.trim())
                }
            }) { Text(okLabel) }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text(cancelLabel) }
        },
    )
}
