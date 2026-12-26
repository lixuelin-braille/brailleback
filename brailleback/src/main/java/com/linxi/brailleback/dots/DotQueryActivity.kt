/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 点位查字工具页（工具箱第 4 项）：
 * - 点位 → 读法：输入 `1-4-5`，就地算出这是哪一方、英文字母/数字/标点里是什么；
 * - 点位 → 汉字：把整串点位交给 service 反译；
 * - 文字 → 点位：把一个词交给 service 正向转成盲文，再逐方拆成 `1-4-5 2-3`。
 *
 * 本地的那一半（解析、点型描述、Unicode 换算）全在 [DotQuery]，本页只负责输入、
 * 异步桥与出口。文案里必须留一句「中文盲文单独一方只是声母/韵母」，否则用户会
 * 以为一方就是一个汉字。
 */

package com.linxi.brailleback.dots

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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.googlecode.eyesfree.braille.display.Display
import com.googlecode.eyesfree.braille.display.DisplayClient
import com.linxi.brailleback.BrailleFileDecoder
import com.linxi.brailleback.R
import com.linxi.brailleback.TextLimits
import com.linxi.brailleback.tactile.TactileStripCaptionBridge
import com.linxi.brailleback.tactile.TactileStripDisplay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 页面状态。 */
internal data class DotsUiState(
    val input: TextFieldValue,
    val cells: List<Int>,
    val detail: String?,
    val hanzi: String?,
    val working: Boolean,
    val status: String?,
)

/** 页面动作。 */
internal class DotsActionBundle(
    val onInput: (TextFieldValue) -> Unit,
    val onQuery: () -> Unit,
    val onReverse: () -> Unit,
    val onPush: () -> Unit,
    val onCopy: () -> Unit,
    val onClear: () -> Unit,
    val onBack: () -> Unit,
)

class DotQueryActivity : AppCompatActivity(), Display.OnConnectionStateChangeListener {

    private var display: TactileStripDisplay? = null
    private var observeClient: DisplayClient? = null
    private var bridge: TactileStripCaptionBridge? = null

    private var inputField by mutableStateOf(TextFieldValue(""))
    private var cells by mutableStateOf<List<Int>>(emptyList())
    private var detail by mutableStateOf<String?>(null)
    private var hanzi by mutableStateOf<String?>(null)
    private var working by mutableStateOf(false)
    private var status by mutableStateOf<String?>(null)
    private var displayConnected by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()

        display = TactileStripDisplay(this)
        observeClient = DisplayClient(this).apply {
            setOnConnectionStateChangeListener(this@DotQueryActivity)
        }

        setContent {
            DotQueryScreen(
                state = DotsUiState(
                    input = inputField,
                    cells = cells,
                    detail = detail,
                    hanzi = hanzi,
                    working = working,
                    status = status,
                ),
                actions = DotsActionBundle(
                    onInput = { inputField = it },
                    onQuery = ::query,
                    onReverse = ::reverseToHanzi,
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
        // 桥的创建与销毁必须在同一线程：用独立线程关（Activity 销毁后 lifecycleScope
        // 已被取消，launch 里的关闭根本不会执行）。与盲汉翻译页同一套做法。
        val closing = bridge
        bridge = null
        if (closing != null) {
            Thread({ runCatching { closing.close() } }, "dots-bridge-close").start()
        }
        super.onDestroy()
    }

    // ------------------------------------------------------------------ 查询

    /**
     * 一个按钮两种路径：纯点位串就地算（毫秒级），其它当文字交给 service。
     * 判据与 [DotQuery.parse] 同一套，用户不用自己选方向。
     */
    private fun query() {
        if (working) return
        val raw = inputField.text.trim()
        if (raw.isEmpty()) {
            showStatus(getString(R.string.dots_need_input))
            return
        }
        if (!TextLimits.withinLimit(raw)) {
            showStatus(getString(
                R.string.fix254_text_too_long, TextLimits.MAX_TOOL_INPUT_CHARS))
            return
        }
        val parsed = DotQuery.parse(raw)
        if (parsed != null) {
            cells = parsed.cells
            hanzi = null
            detail = DotQuery.describeCells(parsed.cells)
            val message = buildString {
                append(getString(R.string.dots_cells_count, parsed.cells.size))
                if (parsed.ignored > 0) {
                    append(' ')
                    append(getString(R.string.dots_ignored, parsed.ignored))
                }
            }
            showStatus(message)
            return
        }

        runAsync(
            block = { bridgeOrCreate().toBraille(raw) },
            onSuccess = { braille ->
                val values = braille.map { BrailleFileDecoder.toDots(it) }
                val kept = values.filter { it in 0..255 }
                cells = kept
                detail = null
                hanzi = null
                showStatus(getString(R.string.dots_from_text, kept.size))
            },
            onFailure = { showStatus(getString(R.string.dots_failed, it.message ?: "")) },
        )
    }

    /** 整串点位 → 汉字。只有点位形态才有意义（文字已经走过正向路径）。 */
    private fun reverseToHanzi() {
        if (working) return
        if (cells.isEmpty()) {
            showStatus(getString(R.string.dots_need_input))
            return
        }
        val unicode = DotQuery.toUnicode(cells)
        runAsync(
            block = { bridgeOrCreate().toHanzi(unicode) },
            onSuccess = { back ->
                hanzi = back.text
                val chars = back.text.count { !it.isWhitespace() }
                val message = buildString {
                    append(getString(R.string.dots_hanzi_done, chars))
                    if (back.uncertainCount > 0) {
                        append(' ')
                        append(getString(R.string.translate_hanzi_uncertain, back.uncertainCount))
                    }
                }
                showStatus(message)
            },
            onFailure = { showStatus(getString(R.string.dots_failed, it.message ?: "")) },
        )
    }

    // ------------------------------------------------------------------ 出口

    private fun pushToDisplay() {
        if (cells.isEmpty()) {
            showStatus(getString(R.string.dots_need_input))
            return
        }
        val bytes = ByteArray(cells.size) { cells[it].toByte() }
        display?.show(bytes, DotQuery.formatCells(cells))
        val note = if (displayConnected) {
            getString(R.string.dots_push_connected)
        } else {
            getString(R.string.dots_push_not_connected)
        }
        showStatus(getString(R.string.dots_push_done, note))
    }

    /** 有点位就复制点位串（拿去跟打印店沟通最直接），否则复制反译出来的汉字。 */
    private fun copyResult() {
        val text = when {
            cells.isNotEmpty() -> DotQuery.formatCells(cells)
            hanzi != null -> hanzi
            else -> null
        }
        if (text == null) {
            showStatus(getString(R.string.dots_copy_empty))
            return
        }
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("dots", text))
        Toast.makeText(this, R.string.dots_copy_done, Toast.LENGTH_SHORT).show()
    }

    private fun clearAll() {
        inputField = TextFieldValue("")
        cells = emptyList()
        detail = null
        hanzi = null
        status = null
    }

    override fun onConnectionStateChanged(state: Int) {
        displayConnected = state == Display.STATE_CONNECTED
    }

    // ------------------------------------------------------------------ 异步

    /**
     * 后台翻译 → 主线程回填。异常面与盲汉翻译页一致：桥抛 IllegalStateException，
     * Binder 把远端异常转成 RuntimeException；这里是本页唯一的调用边界兜底，
     * 故豁免 TooGenericExceptionCaught。
     */
    @Suppress("TooGenericExceptionCaught")
    private fun <T> runAsync(
        block: (TactileStripCaptionBridge) -> T,
        onSuccess: (T) -> Unit,
        onFailure: (Exception) -> Unit,
    ) {
        working = true
        status = getString(R.string.dots_working)
        lifecycleScope.launch(Dispatchers.IO) {
            var returned: T? = null
            var failure: Exception? = null
            try {
                returned = block(bridgeOrCreate())
            } catch (e: CancellationException) {
                // 协程取消必须原样往上抛，不能被当成失败吞掉。
                throw e
            } catch (e: IllegalStateException) {
                failure = e
            } catch (e: RuntimeException) {
                failure = e
            }
            withContext(Dispatchers.Main) {
                working = false
                val cancelled = failure
                val value = returned
                when {
                    cancelled != null -> onFailure(cancelled)
                    value == null -> onFailure(IllegalStateException("翻译没有返回结果"))
                    else -> onSuccess(value)
                }
            }
        }
    }

    private fun bridgeOrCreate(): TactileStripCaptionBridge =
        bridge ?: TactileStripCaptionBridge(applicationContext).also { bridge = it }

    private fun showStatus(message: String) {
        status = message
        window.decorView.announceForAccessibility(message)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DotQueryScreen(
    state: DotsUiState,
    actions: DotsActionBundle,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.dots_title), maxLines = 1) },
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
                label = { Text(stringResource(R.string.dots_input_hint)) },
                placeholder = { Text(stringResource(R.string.dots_input_example)) },
                modifier = Modifier.fillMaxWidth(),
                minLines = 1,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = actions.onQuery,
                    enabled = !state.working,
                    modifier = Modifier.weight(1f),
                ) { Text(stringResource(R.string.dots_query)) }
                Button(
                    onClick = actions.onReverse,
                    enabled = !state.working && state.cells.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                ) { Text(stringResource(R.string.dots_reverse)) }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(onClick = actions.onClear) { Text(stringResource(R.string.dots_clear)) }
                TextButton(
                    onClick = actions.onPush,
                    enabled = state.cells.isNotEmpty(),
                ) { Text(stringResource(R.string.dots_push)) }
                TextButton(
                    onClick = actions.onCopy,
                    enabled = state.cells.isNotEmpty() || state.hanzi != null,
                ) { Text(stringResource(R.string.dots_copy)) }
            }

            if (state.cells.isNotEmpty()) {
                HorizontalDivider()
                ResultBlock(
                    label = stringResource(R.string.dots_cells_label),
                    body = DotQuery.formatCells(state.cells),
                )
                state.detail?.let {
                    ResultBlock(
                        label = stringResource(R.string.dots_detail_label),
                        body = it,
                    )
                }
            }

            state.hanzi?.let {
                ResultBlock(
                    label = stringResource(R.string.dots_hanzi_label),
                    body = it,
                )
            }

            Text(
                text = stringResource(R.string.dots_english_note),
                style = MaterialTheme.typography.bodySmall,
            )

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

/** 结果块：标签 + 正文；正文用可复制的纯文本，点位串不念成字符名。 */
@Composable
private fun ResultBlock(label: String, body: String) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(text = label, style = MaterialTheme.typography.titleSmall)
        Text(
            text = body,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
