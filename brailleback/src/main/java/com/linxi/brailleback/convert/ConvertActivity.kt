/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 盲文格式转换工具页（工具箱第 3 项）：Unicode ↔ BRF ASCII ↔ 阳光 PUA 三向互转。
 *
 * 纯本地转换，不依赖 service 进程，也不联网：输入进来、按目标格式重编码、
 * 原样保留转不了的方并计数。转换规则全部在 [BrailleFormatConvert] 里，
 * 本页只负责选格式、播报与出口（点显 / 复制）。
 *
 * 无障碍：结果不朗读点位（TalkBack 会把一串 U+2800/私用区字符念成字符名），
 * 只播「共 N 方」；要摸就下发点显，要带走就复制。
 */

package com.linxi.brailleback.convert

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.googlecode.eyesfree.braille.display.Display
import com.googlecode.eyesfree.braille.display.DisplayClient
import com.linxi.brailleback.BrailleFileDecoder
import com.linxi.brailleback.R
import com.linxi.brailleback.TextLimits
import com.linxi.brailleback.tactile.TactileStripDisplay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 页面状态。 */
internal data class ConvertUiState(
    val input: TextFieldValue,
    val result: String?,
    val resultDescription: String?,
    val target: BrailleFormat,
    val status: String?,
)

/** 页面动作。 */
internal class ConvertActionBundle(
    val onInput: (TextFieldValue) -> Unit,
    val onTarget: (BrailleFormat) -> Unit,
    val onConvert: () -> Unit,
    val onPush: () -> Unit,
    val onCopy: () -> Unit,
    val onClear: () -> Unit,
    val onBack: () -> Unit,
)

class ConvertActivity : AppCompatActivity(), Display.OnConnectionStateChangeListener {

    private var display: TactileStripDisplay? = null
    private var observeClient: DisplayClient? = null

    private var inputField by mutableStateOf(TextFieldValue(""))
    private var result by mutableStateOf<String?>(null)
    private var resultDescription by mutableStateOf<String?>(null)
    private var target by mutableStateOf(BrailleFormat.UNICODE)
    private var status by mutableStateOf<String?>(null)
    private var displayConnected by mutableStateOf(false)
    private var working by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()

        display = TactileStripDisplay(this)
        observeClient = DisplayClient(this).apply {
            setOnConnectionStateChangeListener(this@ConvertActivity)
        }

        setContent {
            ConvertScreen(
                state = ConvertUiState(
                    input = inputField,
                    result = result,
                    resultDescription = resultDescription,
                    target = target,
                    status = status,
                ),
                actions = ConvertActionBundle(
                    onInput = { inputField = it },
                    onTarget = { target = it },
                    onConvert = ::convert,
                    onPush = ::pushToDisplay,
                    onCopy = ::copyResult,
                    onClear = ::clearAll,
                    onBack = { finish() },
                ),
            )
        }
    }

    override fun onDestroy() {
        display?.close()
        display = null
        observeClient?.shutdown()
        observeClient = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------ 转换

    /** 转换放后台协程：长文本不在主线程跑；输入超长先明确拦下并提示。 */
    private fun convert() {
        if (working) return
        val raw = inputField.text
        if (raw.isBlank()) {
            showStatus(getString(R.string.convert_need_input))
            return
        }
        if (!TextLimits.withinLimit(raw)) {
            showStatus(getString(
                R.string.fix254_text_too_long, TextLimits.MAX_TOOL_INPUT_CHARS))
            return
        }
        working = true
        showStatus(getString(R.string.fix254_working))
        lifecycleScope.launch(Dispatchers.Default) {
            val detected = BrailleFormatConvert.detect(raw)
            val outcome = BrailleFormatConvert.convert(raw, target)
            withContext(Dispatchers.Main) {
                working = false
                result = outcome.text
                resultDescription = getString(R.string.convert_result_braille_label, outcome.cells)

                val head = if (detected == null) {
                    getString(R.string.convert_unknown)
                } else {
                    getString(R.string.convert_detected, getString(targetLabelRes(detected)))
                }
                val body = buildString {
                    append(getString(R.string.convert_done, outcome.cells))
                    if (outcome.eightDot > 0) append(getString(R.string.convert_eight_dot, outcome.eightDot))
                    if (outcome.plainChars > 0) {
                        append(getString(R.string.convert_plain_chars, outcome.plainChars))
                    }
                    if (outcome.trimmedBlanks > 0) {
                        append(getString(R.string.convert_trimmed, outcome.trimmedBlanks))
                    }
                }
                // 两行：先「识别成什么」，再「转成了什么」；读屏一次听完，不用用户再翻。
                showStatus("$head\n$body")
            }
        }
    }
    // ------------------------------------------------------------------ 出口

    /** 三种格式都能取点位（Unicode/PUA/NABCC 都由 [BrailleFileDecoder.toDots] 覆盖）。 */
    private fun pushToDisplay() {
        val text = result ?: return
        val bytes = ByteArray(text.length) { BrailleFileDecoder.toDots(text[it]).toByte() }
        display?.show(bytes, text)
        val note = if (displayConnected) {
            getString(R.string.convert_push_connected)
        } else {
            getString(R.string.convert_push_not_connected)
        }
        showStatus(getString(R.string.convert_push_done, note))
    }

    private fun copyResult() {
        val text = result ?: return
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("convert", text))
        Toast.makeText(this, R.string.convert_copied, Toast.LENGTH_SHORT).show()
    }

    private fun clearAll() {
        inputField = TextFieldValue("")
        result = null
        resultDescription = null
        status = null
    }

    override fun onConnectionStateChanged(state: Int) {
        displayConnected = state == Display.STATE_CONNECTED
    }

    private fun showStatus(message: String) {
        status = message
        window.decorView.announceForAccessibility(message)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConvertScreen(
    state: ConvertUiState,
    actions: ConvertActionBundle,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.convert_title), maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = actions.onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.compose_settings_back),
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = state.input,
                onValueChange = actions.onInput,
                label = { Text(stringResource(R.string.convert_input_hint)) },
                placeholder = { Text(stringResource(R.string.convert_input_example)) },
                modifier = Modifier.fillMaxWidth(),
                minLines = 3,
            )

            Text(
                text = stringResource(R.string.convert_target_label),
                style = MaterialTheme.typography.bodyMedium,
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BrailleFormat.entries.forEach { format ->
                    TargetRow(
                        title = stringResource(targetLabelRes(format)),
                        selected = state.target == format,
                        onClick = { actions.onTarget(format) },
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = actions.onConvert,
                    modifier = Modifier.weight(1f),
                ) { Text(stringResource(R.string.convert_action)) }
                TextButton(onClick = actions.onClear) {
                    Text(stringResource(R.string.convert_clear))
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(onClick = actions.onPush, enabled = state.result != null) {
                    Text(stringResource(R.string.convert_push))
                }
                TextButton(onClick = actions.onCopy, enabled = state.result != null) {
                    Text(stringResource(R.string.convert_copy))
                }
            }

            ResultSection(state)

            state.status?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}

private fun targetLabelRes(format: BrailleFormat): Int = when (format) {
    BrailleFormat.UNICODE -> R.string.convert_to_unicode
    BrailleFormat.BRF -> R.string.convert_to_brf
    BrailleFormat.SUNSHINE -> R.string.convert_to_sunshine
}

/** 结果区：不朗读点位，只把「共 N 方」当 contentDescription。 */
@Composable
private fun ResultSection(state: ConvertUiState) {
    val text = state.result ?: return
    Text(
        text = stringResource(R.string.convert_result_label),
        style = MaterialTheme.typography.titleSmall,
    )
    val description = state.resultDescription
    val modifier = if (description == null) {
        Modifier.fillMaxWidth()
    } else {
        Modifier
            .fillMaxWidth()
            .clearAndSetSemantics { contentDescription = description }
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodyLarge,
        modifier = modifier,
    )
}

/**
 * 目标格式单选行：整行 `selectable` + `Role.RadioButton`，选中态用 stateDescription 播报，
 * 与数学页/触觉页的单选行同一套做法。
 */
@Composable
private fun TargetRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val stateDesc = if (selected) stringResource(R.string.compose_settings_selected) else ""
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .semantics(mergeDescendants = true) { stateDescription = stateDesc }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(12.dp))
        Text(title)
    }
}
