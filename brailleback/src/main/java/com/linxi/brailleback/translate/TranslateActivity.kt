/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 盲汉翻译工具页（工具箱第 5 项）：汉字 ↔ 盲文互转。
 *
 * 边界：
 * - 翻译一律走 service 进程的 TranslatorService（[TactileStripCaptionBridge]），
 *   本页不自建表、不做简化转换，翻译结果与阅读器/导出完全同源；
 * - 正向（汉字 → 盲文）输出 Unicode 盲文（U+2800 系列），可直接下发点显或复制；
 * - 反向（盲文 → 汉字）复用 [com.linxi.brailleback.BrailleBackTranslation]，
 *   表里没有的整词一律落「?」并计数，不静默编字（同汉字版导出的口径）；
 * - 直接粘贴 BRF 的 ASCII 盲文也能反译：见 [BrailleTextTranslate.prepareBrailleInput]。
 *
 * 无障碍：状态行走 live region 并 announceForAccessibility；盲文结果不朗读点位
 * （TalkBack 会把一串 U+2800 字符念成字符名，对用户毫无用处），只播「共 N 方」，
 * 需要内容时下发点显或复制；汉字结果正常朗读。
 */

package com.linxi.brailleback.translate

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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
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

/** 页面状态：只放数据，缺省值都在 Activity 里给。 */
internal data class TranslateUiState(
    val input: TextFieldValue,
    val result: String?,
    val resultIsBraille: Boolean,
    val resultDescription: String?,
    val status: String?,
    val working: Boolean,
)

/** 页面动作。集中成一个对象，避免 Composable 参数表越拉越长。 */
internal class TranslateActionBundle(
    val onInput: (TextFieldValue) -> Unit,
    val onToBraille: () -> Unit,
    val onToHanzi: () -> Unit,
    val onPush: () -> Unit,
    val onCopy: () -> Unit,
    val onClear: () -> Unit,
    val onBack: () -> Unit,
)

class TranslateActivity : AppCompatActivity(), Display.OnConnectionStateChangeListener {

    /** 点显薄封装：只在「下发」按钮里用，关闭时统一解绑。 */
    private var display: TactileStripDisplay? = null

    /** 只读连接状态观察客户端：只听状态、不发点位。 */
    private var observeClient: DisplayClient? = null

    /** 翻译桥；懒建，[onDestroy] 里在后台线程关闭（创建与销毁同一线程的约定）。 */
    @Volatile
    private var bridge: TactileStripCaptionBridge? = null

    private var inputField by mutableStateOf(TextFieldValue(""))
    private var result by mutableStateOf<String?>(null)
    private var resultIsBraille by mutableStateOf(false)
    private var resultDescription by mutableStateOf<String?>(null)
    private var status by mutableStateOf<String?>(null)
    private var working by mutableStateOf(false)
    private var displayConnected by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()

        display = TactileStripDisplay(this)
        observeClient = DisplayClient(this).apply {
            setOnConnectionStateChangeListener(this@TranslateActivity)
        }

        setContent {
            TranslateScreen(
                state = TranslateUiState(
                    input = inputField,
                    result = result,
                    resultIsBraille = resultIsBraille,
                    resultDescription = resultDescription,
                    status = status,
                    working = working,
                ),
                actions = TranslateActionBundle(
                    onInput = { inputField = it },
                    onToBraille = ::translateToBraille,
                    onToHanzi = ::translateToHanzi,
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
        // 桥的创建与销毁必须在同一线程：用独立线程关，不依赖 lifecycleScope
        // （Activity 销毁后它已被取消，launch 里的关闭根本不会执行）。
        val closing = bridge
        bridge = null
        if (closing != null) {
            Thread({ runCatching { closing.close() } }, "translate-bridge-close").start()
        }
        super.onDestroy()
    }

    // ------------------------------------------------------------------ 翻译

    /** 汉字 → 盲文。空输入、正在翻译都直接返回，不打断用户连点。 */
    private fun translateToBraille() {
        if (working) return
        if (!TextLimits.withinLimit(inputField.text)) {
            showStatus(getString(
                R.string.fix254_text_too_long, TextLimits.MAX_TOOL_INPUT_CHARS))
            return
        }
        val text = BrailleTextTranslate.prepareHanziInput(inputField.text)
        if (text.isEmpty()) {
            showStatus(getString(R.string.translate_need_input))
            return
        }
        runAsync(
            block = { bridgeOrCreate().toBraille(text) },
            onSuccess = { cells ->
                val count = BrailleTextTranslate.cellCount(cells)
                if (count == 0) {
                    showStatus(getString(R.string.translate_failed, "no cells"))
                    return@runAsync
                }
                result = cells
                resultIsBraille = true
                resultDescription = getString(R.string.translate_result_braille_label, count)
                showStatus(getString(R.string.translate_braille_done, count))
            },
            onFailure = { showStatus(getString(R.string.translate_failed, it.message ?: "")) },
        )
    }

    /** 盲文 → 汉字。ASCII 盲文（BRF）先按 NABCC 表转成 Unicode 再反译。 */
    private fun translateToHanzi() {
        if (working) return
        if (!TextLimits.withinLimit(inputField.text)) {
            showStatus(getString(
                R.string.fix254_text_too_long, TextLimits.MAX_TOOL_INPUT_CHARS))
            return
        }
        val text = BrailleTextTranslate.prepareBrailleInput(inputField.text)
        if (text.isEmpty()) {
            showStatus(getString(R.string.translate_need_input))
            return
        }
        val noCells = !BrailleTextTranslate.hasAnyCell(text)
        runAsync(
            block = { bridgeOrCreate().toHanzi(text) },
            onSuccess = { back ->
                result = back.text
                resultIsBraille = false
                resultDescription = null
                val chars = BrailleTextTranslate.charCount(back.text)
                val message = buildString {
                    append(getString(R.string.translate_hanzi_done, chars))
                    if (back.uncertainCount > 0) {
                        append(' ')
                        append(getString(R.string.translate_hanzi_uncertain, back.uncertainCount))
                    }
                    if (noCells) {
                        append(' ')
                        append(getString(R.string.translate_no_cells))
                    }
                }
                showStatus(message)
            },
            onFailure = { showStatus(getString(R.string.translate_failed, it.message ?: "")) },
        )
    }

    /**
     * 后台翻译 → 主线程回填。桥在本线程创建（桥内部自建 HandlerThread 并 post，
     * 不阻塞），随后同步等它返回。
     *
     * 异常面分三类，都只能落一句「翻译失败」：桥自身抛 IllegalStateException
     * （未就绪 / 超时 / 线程不在 / 空结果），Binder 把远端异常（服务崩溃、DeadObject）
     * 转成 RuntimeException，桥 / 依赖抛出的 Error（OOM、AssertionError 等）。
     * 普通异常原样上抛给 [onFailure]；非 Exception 的 Throwable 包成 IllegalStateException
     * 再交 [onFailure]（签名仍是 [Exception]）；协程取消（CancellationException）
     * 按正常路径向上抛，不折算成失败。本页唯一的调用边界兜底，故豁免 TooGenericExceptionCaught。
     */
    @Suppress("TooGenericExceptionCaught")
    private fun <T> runAsync(
        block: (TactileStripCaptionBridge) -> T,
        onSuccess: (T) -> Unit,
        onFailure: (Exception) -> Unit,
    ) {
        working = true
        status = getString(R.string.translate_working)
        lifecycleScope.launch(Dispatchers.IO) {
            var returned: T? = null
            var failure: Exception? = null
            try {
                returned = block(bridgeOrCreate())
            } catch (e: CancellationException) {
                // 协程取消是正常路径：原样上抛，不算翻译失败。
                throw e
            } catch (e: Exception) {
                // 桥自己抛的 IllegalStateException，或 Binder 转来的 RuntimeException。
                failure = e
            } catch (e: Throwable) {
                // 桥 / 依赖抛 Error（OOM、AssertionError 等）：包成 Exception 交给
                // onFailure，不让它逃出协程崩页面。
                failure = IllegalStateException(e.message, e)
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

    // ------------------------------------------------------------------ 出口

    /** 只对盲文结果可用：把结果整串按点位下发，换行/空方落成空方。 */
    private fun pushToDisplay() {
        val text = result ?: return
        if (!resultIsBraille) {
            showStatus(getString(R.string.translate_no_cells))
            return
        }
        val bytes = ByteArray(text.length) { BrailleFileDecoder.toDots(text[it]).toByte() }
        display?.show(bytes, text)
        val note = if (displayConnected) {
            getString(R.string.translate_push_connected)
        } else {
            getString(R.string.translate_push_not_connected)
        }
        showStatus(getString(R.string.translate_push_done, note))
    }

    private fun copyResult() {
        val text = result ?: return
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("translate", text))
        Toast.makeText(this, R.string.translate_copied, Toast.LENGTH_SHORT).show()
    }

    private fun clearAll() {
        inputField = TextFieldValue("")
        result = null
        resultIsBraille = false
        resultDescription = null
        status = null
    }

    override fun onConnectionStateChanged(state: Int) {
        displayConnected = state == Display.STATE_CONNECTED
    }

    /** 状态既进 live region 也主动播报：读屏在编辑框里时不会自动读下方文本。 */
    private fun showStatus(message: String) {
        status = message
        window.decorView.announceForAccessibility(message)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TranslateScreen(
    state: TranslateUiState,
    actions: TranslateActionBundle,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.translate_title), maxLines = 1) },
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
                label = { Text(stringResource(R.string.translate_input_hint)) },
                placeholder = { Text(stringResource(R.string.translate_input_example)) },
                modifier = Modifier.fillMaxWidth(),
                minLines = 3,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = actions.onToBraille,
                    enabled = !state.working,
                    modifier = Modifier.weight(1f),
                ) { Text(stringResource(R.string.translate_to_braille)) }
                Button(
                    onClick = actions.onToHanzi,
                    enabled = !state.working,
                    modifier = Modifier.weight(1f),
                ) { Text(stringResource(R.string.translate_to_hanzi)) }
                TextButton(onClick = actions.onClear) {
                    Text(stringResource(R.string.translate_clear))
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(onClick = actions.onPush, enabled = state.resultIsBraille) {
                    Text(stringResource(R.string.translate_push))
                }
                TextButton(onClick = actions.onCopy, enabled = state.result != null) {
                    Text(stringResource(R.string.translate_copy))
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

/**
 * 结果区。盲文结果不朗读点位，只把「共 N 方」当 contentDescription；
 * 汉字结果照常朗读（那正是用户要听的内容）。
 */
@Composable
private fun ResultSection(state: TranslateUiState) {
    val text = state.result ?: return
    Text(
        text = stringResource(R.string.translate_result_label),
        style = MaterialTheme.typography.titleSmall,
    )
    if (state.resultIsBraille) {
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
    } else {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
