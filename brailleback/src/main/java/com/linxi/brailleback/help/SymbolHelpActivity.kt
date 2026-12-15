/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 符号帮助页（数理化 / 乐谱共用一页，用 Intent extra 选表）。
 *
 * 无障碍口径（硬要求）：
 * - 内容全部由 [MathSymbolHelp] / [MusicSymbolHelp] 从 MathTables / MusicTables 现算，
 *   本页与这两个 builder 都不存点位，改表即改帮助，不会与编码器漂移；
 * - 每一行是「名称 → 点位 → 读法」，点位用数字点序（点 一 四 五 六），**不读盲文字符**；
 *   只有点显器真的连着（[BrailleBackService.isBrailleDisplayConnected]）才追加盲文字符一列；
 * - 逐行可聚焦（每行一个焦点，整行合并语义），分组标题是 heading，另有「跳到分组」按钮；
 * - 空分组不渲染：builder 给的分组若一行都没有就整组丢掉（见 [SymbolHelpCatalog.nonEmptyGroups]）。
 */

package com.linxi.brailleback.help

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.linxi.brailleback.BrailleBackService
import com.linxi.brailleback.R
import com.linxi.brailleback.compose.settingsSectionHeader
import kotlinx.coroutines.launch

class SymbolHelpActivity : AppCompatActivity() {

    /** 帮助来源：数理化或乐谱；不认识的取值按数理化。 */
    private fun sourceOf(): String =
        if (intent?.getStringExtra(EXTRA_SOURCE) == SOURCE_MUSIC) SOURCE_MUSIC else SOURCE_MATH

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()

        val source = sourceOf()
        val catalog = when (source) {
            SOURCE_MUSIC -> MusicSymbolHelp.catalog()
            else -> MathSymbolHelp.catalog()
        }
        val groups = catalog.nonEmptyGroups
        val titleRes = if (source == SOURCE_MUSIC) {
            R.string.symbol_help_music_title
        } else {
            R.string.symbol_help_math_title
        }
        // 点显器连着才给盲文字符列；没连就只有数字点序，避免读屏去念一堆盲文字符。
        val displayConnected = BrailleBackService.isBrailleDisplayConnected()
        // 分组在列表里的起始下标：第 0 项是「跳到分组」按钮，其后每组是 1 个标题 + N 行。
        val groupStarts = buildList {
            var index = 1
            groups.forEach { group ->
                add(group.label to index)
                index += 1 + group.rows.size
            }
        }

        setContent {
            val listState = rememberLazyListState()
            val scope = rememberCoroutineScope()
            var showJump by remember { mutableStateOf(false) }

            Scaffold(
                topBar = {
                    TopAppBar(
                        title = { Text(getString(titleRes), maxLines = 1) },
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
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(padding),
                ) {
                    item(key = "jump") {
                        // 次要动作（只是列表内的锚点跳转），不用实心主按钮：
                        // 一进页面最抢眼的位置应该留给内容，而不是一个导航辅助。
                        OutlinedButton(
                            onClick = { showJump = true },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        ) { Text(getString(R.string.symbol_help_jump)) }
                    }

                    if (groups.isEmpty()) {
                        item(key = "empty") {
                            Text(
                                text = getString(R.string.symbol_help_empty),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                            )
                        }
                    }

                    groups.forEach { group ->
                        settingsSectionHeader(group.label)
                        items(group.rows.size, key = { group.label + "#" + it }) { index ->
                            SymbolRowView(row = group.rows[index], displayConnected = displayConnected)
                        }
                    }
                }
            }

            if (showJump) {
                AlertDialog(
                    onDismissRequest = { showJump = false },
                    title = { Text(getString(R.string.symbol_help_jump_prompt)) },
                    text = {
                        Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                            groupStarts.forEach { (label, index) ->
                                TextButton(
                                    onClick = {
                                        showJump = false
                                        scope.launch { listState.scrollToItem(index) }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text(label) }
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { showJump = false }) {
                            Text(getString(R.string.compose_settings_back))
                        }
                    },
                )
            }
        }
    }

    /**
     * 一行符号：整行一个焦点，读「名称 → 点位 → 读法」（点显连着才加盲文字符）。
     *
     * 视觉上排成三列（名称 / 点位 / 读法）而不是一句话裹两行：八十多条上下连着看时，
     * 只有列对齐才能纵向扫读、比较两行的点位。朗读文本不变——整行用
     * clearAndSetSemantics 一次给出原先那一整句，读屏听到的还是同一句话，
     * 不会被拆成三段分别朗读。
     */
    @Composable
    private fun SymbolRowView(row: SymbolHelpRow, displayConnected: Boolean) {
        val text = if (displayConnected) {
            getString(R.string.symbol_help_row_braille, row.name, row.dots, row.read, row.braille)
        } else {
            getString(R.string.symbol_help_row, row.name, row.dots, row.read)
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .focusable()
                .clearAndSetSemantics { contentDescription = text }
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Text(
                text = row.name,
                modifier = Modifier.weight(1.2f),
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = row.dots,
                // 点位列比名称列略宽：最长的一方是 1-2-3-4-5-6，窄了会顶到读法列。
                modifier = Modifier
                    .weight(1.15f)
                    .padding(end = 8.dp),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = row.read,
                modifier = Modifier.weight(1.6f),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    companion object {
        const val EXTRA_SOURCE = "help_source"
        const val SOURCE_MATH = "math"
        const val SOURCE_MUSIC = "music"
    }
}
