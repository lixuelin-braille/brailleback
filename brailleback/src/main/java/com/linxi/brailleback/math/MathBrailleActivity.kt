/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 中文数学盲文通道入口页（工作流 A）。
 *
 * 边界（与阅读器 / 图片点显流程互不影响）：
 * - 只接受 MathML 文本（`<math>…</math>`）或受控线性写法（见 [MathBraille] /
 *   [LinearMathParser]）；不做公式 OCR、不读图片公式。
 * - 点位下发复用既有 [com.linxi.brailleback.tactile.TactileStripDisplay] 薄封装，
 *   只依赖 client 模块 DisplayClient，不经过 DisplayManager。
 * - 中文 <mtext> 走既有 TranslatorService 桥；数学表全部在本模块内，不碰 service 模块、
 *   liblouis 表与 tablelist.xml。
 *
 * 交互口径（2026-12 改版）：本页只做「解析 → 展示」，不提供公式编辑。
 * 手机软键盘打 MathML 不现实，读屏用户在文本框上也只是空转，因此不设输入框、
 * 不设模板按钮、不设「转换」按钮：入口只有「从文件导入」和「解析剪贴板」两条，
 * 载入后立即解析并播报结果；切换 6/8 点时按同一份源文本立刻重算。
 *
 * 无障碍：结果文案直接进 TalkBack 朗读；状态行走 live region；6/8 点可切换。
 * 本页尚未在真实点显器上验证连接与落屏，仅完成代码层接线（见交付说明状态分层）。
 */

package com.linxi.brailleback.math

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.lifecycle.lifecycleScope
import androidx.compose.ui.res.stringResource
import com.googlecode.eyesfree.braille.display.Display
import com.googlecode.eyesfree.braille.display.DisplayClient
import com.linxi.brailleback.BuildConfig
import com.linxi.brailleback.EbookTextExtractor
import com.linxi.brailleback.R
import com.linxi.brailleback.tactile.TactileStripDisplay
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
class MathBrailleActivity : AppCompatActivity(),
    Display.OnConnectionStateChangeListener {

    /** 点显薄封装：持有真正下发点位的 DisplayClient；关闭时统一解绑。 */
    private var display: TactileStripDisplay? = null

    /** 只读连接状态观察客户端：只听状态、不发点位。 */
    private var observeClient: DisplayClient? = null

    /** 中文 <mtext> 提供者；懒建，销毁切回 IO 线程。 */
    private var chineseProvider: AndroidChineseBrailleProvider? = null

    /**
     * 当前待解析的源文本：只由「导入文件」「解析剪贴板」写入，页面上不再有可编辑控件。
     * 切换 6/8 点时用它重算，因此解析完成后仍保留。
     */
    private var sourceText by mutableStateOf<String?>(null)
    private var result by mutableStateOf<MathBrailleResult?>(null)

    /** 题目文档（.docx/.epub/.html/.md/.txt）整篇转出来的盲文；与单条公式结果互斥。 */
    private var document by mutableStateOf<String?>(null)
    private var status by mutableStateOf<String?>(null)
    private var dotsPerCell by mutableStateOf(6)
    private var displayConnected by mutableStateOf(false)

    /** 选文件：系统文档选择器（文本 / XML / XHTML），取消时静默。 */
    private val openFormulaLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) readFormulaUri(uri) }

    /** 选题目文档：Word / EPUB / HTML / Markdown / 纯文本，走阅读器同一套抽取器。 */
    private val openDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) readDocumentUri(uri) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()

        display = TactileStripDisplay(this)
        observeClient = DisplayClient(this).apply {
            setOnConnectionStateChangeListener(this@MathBrailleActivity)
        }
        chineseProvider = AndroidChineseBrailleProvider(this)

        // [DEBUG-HOOK] 仅 DEBUG 构建：Intent extra `formula_file`（绝对路径）直接载入公式文件，
        // 绕过软键盘注入受限的测试 harness；release 构建 BuildConfig.DEBUG=false，此段不可达。
        if (BuildConfig.DEBUG) {
            intent.getStringExtra("formula_file")?.takeIf { it.isNotBlank() }?.let { path ->
                readFormulaFile(path)
            }
            // [DEBUG-HOOK] 同上，但走题目文档通道：按文件名判类型，全流程与选文件一致。
            intent.getStringExtra("document_file")?.takeIf { it.isNotBlank() }?.let { path ->
                readDocumentFile(path)
            }
            // [DEBUG-HOOK] `dots`（6/8）覆盖初始点档位；非法值回落默认 6 点。
            val dotsRaw = intent.getStringExtra("dots")
                ?: intent.getIntExtra("dots", -1).takeIf { it >= 0 }?.toString()
            MathDebugParams.parseDots(dotsRaw)?.let { dotsPerCell = it }
        }

        setContent {
            Scaffold(
                topBar = {
                    // 返回按钮：本页现在由主屏「工具」Tab 进入，要和另两个工具页
                    // （图片转点显、触觉图导出）保持一致——标题栏左侧一个带朗读标签的
                    // 返回键，读屏用户不必依赖系统返回手势退出。
                    TopAppBar(
                        title = { Text(getString(R.string.math_title), maxLines = 1) },
                        navigationIcon = {
                            IconButton(onClick = { finish() }) {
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
                    // 两个入口都直接出结果，没有「填完再点转换」这一步。
                    Button(
                        onClick = { openFormulaLauncher.launch(FORMULA_MIMES) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics {
                                contentDescription = getString(R.string.math_bs_import_file)
                            },
                    ) { Text(getString(R.string.math_bs_import_file)) }

                    TextButton(
                        onClick = ::parseClipboard,
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics {
                                contentDescription = getString(R.string.math_bs_parse_clipboard)
                            },
                    ) { Text(getString(R.string.math_bs_parse_clipboard)) }

                    TextButton(
                        onClick = { openDocumentLauncher.launch(DOCUMENT_MIMES) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics {
                                contentDescription = getString(R.string.math_bs_import_document)
                            },
                    ) { Text(getString(R.string.math_bs_import_document)) }

                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        DotRadioRow(
                            title = getString(R.string.tactile_strip_dots_6),
                            selected = dotsPerCell == 6,
                            onClick = { switchDots(6) },
                        )
                        DotRadioRow(
                            title = getString(R.string.tactile_strip_dots_8),
                            selected = dotsPerCell == 8,
                            onClick = { switchDots(8) },
                        )
                    }

                    result?.let { braille ->
                        Text(
                            text = braille.unicode,
                            style = androidx.compose.material3.MaterialTheme.typography.bodyLarge,
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }

                    document?.let { text ->
                        Text(
                            text = text,
                            style = androidx.compose.material3.MaterialTheme.typography.bodyLarge,
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TextButton(
                            onClick = ::pushToDisplay,
                            enabled = document != null || result != null,
                            modifier = Modifier.weight(1f),
                        ) { Text(getString(R.string.math_push)) }
                        TextButton(
                            onClick = ::copyResult,
                            enabled = document != null || result != null,
                            modifier = Modifier.weight(1f),
                        ) { Text(getString(R.string.math_copy)) }
                    }

                    status?.let { message ->
                        Text(
                            text = message,
                            style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        display?.close()
        display = null
        observeClient?.shutdown()
        observeClient = null
        // 桥的创建/销毁要在同一后台线程：切回 IO 再关。
        lifecycleScope.launch(Dispatchers.IO) { chineseProvider?.close() }
        chineseProvider = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------ 解析

    /** 用当前 6/8 点档位解析 [sourceText]；没有源文本时只提示，不清空既有结果。 */
    private fun convert() {
        val text = sourceText?.trim()
        if (text.isNullOrEmpty()) {
            showStatus(getString(R.string.math_bs_nothing_loaded))
            return
        }
        status = getString(R.string.math_converting)
        lifecycleScope.launch(Dispatchers.IO) {
            val outcome = try {
                MathBraille.encode(text, dotsPerCell, chineseProvider) to null
            } catch (e: Exception) {
                null to e.message
            }
            withContext(Dispatchers.Main) {
                val (braille, error) = outcome
                if (braille != null) {
                    result = braille
                    showStatus(getString(R.string.math_converted))
                } else {
                    result = null
                    showStatus(getString(R.string.math_error, error ?: ""))
                }
            }
        }
    }

    /** 切换点档位：改档后按同一份源文本重算，读屏用户不用再走一遍导入。 */
    private fun switchDots(dots: Int) {
        if (dots == dotsPerCell) return
        dotsPerCell = dots
        if (sourceText != null) convert()
    }

    // ------------------------------------------------------------------ 出口

    private fun pushToDisplay() {
        val unicode = document ?: result?.unicode ?: return
        val bytes = document?.let { documentCells(it) }
            ?: result?.let { r -> ByteArray(r.cells.size) { r.cells[it].toByte() } }
            ?: return
        display?.show(bytes, unicode)
        val note = if (displayConnected) {
            getString(R.string.math_connected)
        } else {
            getString(R.string.math_not_connected)
        }
        showStatus(getString(R.string.math_push_done, note))
    }

    private fun copyResult() {
        val unicode = document ?: result?.unicode ?: return
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("braille", unicode))
        Toast.makeText(this, R.string.math_copied, Toast.LENGTH_SHORT).show()
    }

    override fun onConnectionStateChanged(state: Int) {
        displayConnected = state == Display.STATE_CONNECTED
    }

    // ------------------------------------------------------------------ 入口：文件 / 剪贴板

    /** SAF Uri 受限读字节，IO 线程解码后回主线程直接解析。 */
    private fun readFormulaUri(uri: Uri) {
        lifecycleScope.launch(Dispatchers.IO) {
            val outcome = try {
                contentResolver.openInputStream(uri)?.use { readCapped(it) }
                    ?: ImportOutcome.Failed("无法打开文件")
            } catch (e: Exception) {
                ImportOutcome.Failed(e.message ?: "读取异常")
            }
            withContext(Dispatchers.Main) { applySource(outcome) }
        }
    }

    /** DEBUG 钩子：按绝对路径读本地公式文件（仅 BuildConfig.DEBUG 分支可达）。 */
    private fun readFormulaFile(path: String) {
        lifecycleScope.launch(Dispatchers.IO) {
            val outcome = try {
                val file = File(path)
                if (!file.isFile) ImportOutcome.Failed("文件不存在：$path")
                else readCapped(file.inputStream())
            } catch (e: Exception) {
                ImportOutcome.Failed(e.message ?: "读取异常")
            }
            withContext(Dispatchers.Main) { applySource(outcome) }
        }
    }

    /** 带 256 KB 上限的流式读取；超限直接判 TooLarge，不把整份大文件载入内存。 */
    private fun readCapped(input: InputStream): ImportOutcome {
        val buffer = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        var total = 0
        while (true) {
            val read = input.read(chunk)
            if (read < 0) break
            total += read
            if (total > MathFileImport.MAX_FILE_BYTES) return ImportOutcome.TooLarge
            buffer.write(chunk, 0, read)
        }
        return MathFileImport.decode(buffer.toByteArray())
    }

    /** 载入解析结果：成功就立刻解析，失败按原因给出可读提示。 */
    private fun applySource(outcome: ImportOutcome) {
        when (outcome) {
            is ImportOutcome.Ok -> {
                sourceText = outcome.text
                document = null
                convert()
            }
            ImportOutcome.Empty -> showStatus(getString(R.string.math_bs_file_empty))
            ImportOutcome.TooLarge -> showStatus(getString(R.string.math_bs_file_too_large))
            is ImportOutcome.Failed ->
                showStatus(getString(R.string.math_bs_file_failed, outcome.reason))
        }
    }

    /** 解析剪贴板里的公式：替代手机软键盘输入，复制比打字快。 */
    private fun parseClipboard() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = clipboard.primaryClip
        val text = if (clip != null && clip.itemCount > 0) {
            clip.getItemAt(0).coerceToText(this)?.toString()
        } else {
            null
        }
        if (text.isNullOrBlank()) {
            showStatus(getString(R.string.math_bs_clipboard_empty))
            return
        }
        if (text.toByteArray(Charsets.UTF_8).size > MathFileImport.MAX_FILE_BYTES) {
            showStatus(getString(R.string.math_bs_clipboard_too_large))
            return
        }
        sourceText = text
        document = null
        convert()
    }

    // ------------------------------------------------------------------ 入口：题目文档

    /**
     * 题目文档：`.docx` / `.docm` / `.epub` / `.html` / `.md` 走阅读器同一套抽取器
     * （[EbookTextExtractor]，里面的 Word 公式由它转成盲文点位），其余按纯文本读。
     * 抽取出来的汉字再交给 [MathDocumentBraille] 走翻译链路。
     */
    private fun readDocumentUri(uri: Uri) {
        lifecycleScope.launch(Dispatchers.IO) {
            val outcome: DocumentOutcome = try {
                val name = displayNameOf(uri) ?: uri.lastPathSegment.orEmpty()
                val stream = contentResolver.openInputStream(uri)
                if (stream == null) {
                    DocumentOutcome.Failed("文件打不开")
                } else {
                    val bytes = stream.use { readDocumentBytes(it) }
                    if (bytes == null) DocumentOutcome.TooLarge else buildDocumentOutcome(bytes, name)
                }
            } catch (e: Exception) {
                DocumentOutcome.Failed(e.message ?: "读取异常")
            }
            withContext(Dispatchers.Main) { applyDocument(outcome) }
        }
    }

    /** DEBUG 钩子：按绝对路径读题目文档（仅 BuildConfig.DEBUG 分支可达）。 */
    private fun readDocumentFile(path: String) {
        lifecycleScope.launch(Dispatchers.IO) {
            val outcome: DocumentOutcome = try {
                val file = File(path)
                if (!file.isFile) {
                    DocumentOutcome.Failed("文件不存在：$path")
                } else {
                    val bytes = file.inputStream().use { readDocumentBytes(it) }
                    if (bytes == null) DocumentOutcome.TooLarge else buildDocumentOutcome(bytes, file.name)
                }
            } catch (e: Exception) {
                DocumentOutcome.Failed(e.message ?: "读取异常")
            }
            withContext(Dispatchers.Main) { applyDocument(outcome) }
        }
    }

    /** 文档中没走阅读器抽取器的那几种（纯文本 / Markdown 之外），统一按文本解码。 */    private fun buildDocumentOutcome(bytes: ByteArray, name: String): DocumentOutcome {
        val text = when {
            EbookTextExtractor.supports(name) -> when (val extracted = EbookTextExtractor.extract(bytes, name)) {
                is EbookTextExtractor.Result.Success -> extracted.text
                is EbookTextExtractor.Result.Failure -> return DocumentOutcome.Failed(ebookFailureText(extracted))
            }
            else -> when (val decoded = MathFileImport.decode(bytes)) {
                is ImportOutcome.Ok -> decoded.text
                ImportOutcome.Empty -> return DocumentOutcome.Empty
                ImportOutcome.TooLarge -> return DocumentOutcome.TooLarge
                is ImportOutcome.Failed -> return DocumentOutcome.Failed(decoded.reason)
            }
        }
        if (text.isBlank()) return DocumentOutcome.Empty
        // 整篇翻译放到调用方的 IO 线程里做（这里一定跑在 IO），主线程只负责显示。
        return DocumentOutcome.Ok(MathDocumentBraille.encode(text, chineseProvider))
    }

    /** 带 16 MB 上限的流式读取；超过就直接判过大，不把整份文档塞进内存。 */
    private fun readDocumentBytes(input: InputStream): ByteArray? {
        val buffer = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        var total = 0
        while (true) {
            val read = input.read(chunk)
            if (read < 0) break
            total += read
            if (total > DOCUMENT_MAX_BYTES) return null
            buffer.write(chunk, 0, read)
        }
        return buffer.toByteArray()
    }

    private fun displayNameOf(uri: Uri): String? =
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }

    /** 计数器换了类型也不能指望读屏听懂类名，这里翻成人话。 */
    private fun ebookFailureText(failure: EbookTextExtractor.Result.Failure): String = when (failure) {
        EbookTextExtractor.Result.Failure.EmptyFile -> "文件是空的"
        EbookTextExtractor.Result.Failure.NotEpub -> "不是有效的 EPUB"
        EbookTextExtractor.Result.Failure.NotWord -> "不是有效的 Word 文档"
        EbookTextExtractor.Result.Failure.NoText -> "里面没有文字，可能是扫描件或只有图片"
        EbookTextExtractor.Result.Failure.TooLarge -> "文档过大，未读取"
    }

    /** 文档结果落页面：整篇转盲文后替换掉上一条公式结果，两者不同时显示。 */
    private fun applyDocument(outcome: DocumentOutcome) {
        when (outcome) {
            is DocumentOutcome.Ok -> {
                document = outcome.braille
                result = null
                sourceText = null
                showStatus(
                    getString(
                        R.string.math_bs_document_ready,
                        outcome.braille.count { it.code in 0x2800..0x28FF },
                    ),
                )
            }
            DocumentOutcome.Empty -> showStatus(getString(R.string.math_bs_document_empty))
            DocumentOutcome.TooLarge -> showStatus(getString(R.string.math_bs_document_too_large))
            is DocumentOutcome.Failed ->
                showStatus(getString(R.string.math_bs_document_failed, outcome.reason))
        }
    }

    /** 整篇盲文里的方按出现顺序摊成点位字节；换行等非盲文字符跳过。 */
    private fun documentCells(text: String): ByteArray {
        val cells = ByteArrayOutputStream()
        for (ch in text) {
            if (ch.code in 0x2800..0x28FF) cells.write(ch.code - 0x2800)
        }
        return cells.toByteArray()
    }

    // ------------------------------------------------------------------ 状态

    private fun showStatus(message: String) {
        status = message
        window.decorView.announceForAccessibility(message)
    }
}

/**
 * 文件选择 MIME 组合：纯文本、XML、XHTML。`.mathml` 无独立注册 MIME，设备 provider
 * 通常按 `text/plain` 或 `application/xml` 暴露，已被前两类覆盖。
 */
private val FORMULA_MIMES = arrayOf("text/*", "application/xml", "application/xhtml+xml")

/** 题目文档选择的 MIME：Word、EPUB、HTML、Markdown、纯文本。 */
private val DOCUMENT_MIMES = arrayOf(
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "application/epub+zip",
    "text/html",
    "text/markdown",
    "text/*",
)

/** 题目文档读取上限：一份试卷远小于这个数量级，超过就按「过大」处理而不是硬塞内存。 */
private const val DOCUMENT_MAX_BYTES = 16 * 1024 * 1024

/** 题目文档的三种失败形态，分别对应页面上一句人话。 */
private sealed class DocumentOutcome {
    /** [braille] 已在 IO 线程转好，主线程拿到就能直接显示。 */
    class Ok(val braille: String) : DocumentOutcome()
    data object Empty : DocumentOutcome()
    data object TooLarge : DocumentOutcome()
    class Failed(val reason: String) : DocumentOutcome()
}

/**
 * 6/8 点单选行：整行 `selectable` + `Role.RadioButton`，选中态用 stateDescription 播报，
 * TalkBack 可读当前档位（对齐触觉页单选行做法，仅作用于数学页，不改触觉页）。
 */
@Composable
private fun DotRadioRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val stateDesc = MathAccessibility.dotStateDescription(
        selected,
        stringResource(R.string.math_bs_selected),
        stringResource(R.string.math_bs_unselected),
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .semantics(mergeDescendants = true) { stateDescription = stateDesc }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(12.dp))
        Text(title)
    }
}
