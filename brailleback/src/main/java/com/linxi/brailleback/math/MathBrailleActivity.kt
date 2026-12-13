/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 中文数学盲文通道入口页（工作流 A）。
 *
 * 边界（与阅读器 / 图片点显流程互不影响）：
 * - 只接受 MathML 文本（`<math>…</math>`）、受控线性写法或化学式（见 [MathBraille] /
 *   [LinearMathParser] / [ChemBraille]）；不做公式 OCR、不读图片公式。
 * - 中文 <mtext> 走既有 TranslatorService 桥；数学表全部在本模块内，不碰 service 模块。
 *
 * 交互口径（2026-12 第二次改版）：本页只展示正文，和阅读页一致。
 * 页面上不再有「从文件导入公式」「解析剪贴板」「推到点显」「复制盲文」按钮，
 * 也没有 6 点 / 8 点单选——留下的只有一段正文（盲文结果）和一行状态。
 * 内容由外部送进来：DEBUG 构建的 `formula_file` / `formula_text` / `document_file`，
 * 以及页面保留的唯一入口「导入题目文档」（整份试卷一次出盲文）。
 * 点档默认 6 点，DEBUG 可用 `dots` 覆盖。
 */

package com.linxi.brailleback.math

import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.linxi.brailleback.BuildConfig
import com.linxi.brailleback.EbookTextExtractor
import com.linxi.brailleback.R
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
class MathBrailleActivity : AppCompatActivity() {

    /** 中文 <mtext> 提供者；懒建，销毁切回 IO 线程。 */
    private var chineseProvider: AndroidChineseBrailleProvider? = null

    /** 当前待解析的源文本：只由外部送进来（Intent extra 或题目文档入口写入）。 */
    private var sourceText by mutableStateOf<String?>(null)
    private var result by mutableStateOf<MathBrailleResult?>(null)

    /** 题目文档（.docx/.epub/.html/.md/.txt）整篇转出来的盲文；与单条公式结果互斥。 */
    private var document by mutableStateOf<String?>(null)
    private var status by mutableStateOf<String?>(null)
    private var dotsPerCell by mutableStateOf(6)

    /** 唯一保留的入口：选题目文档，走阅读器同一套抽取器。 */
    private val openDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) readDocumentUri(uri) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()

        chineseProvider = AndroidChineseBrailleProvider(this)

        // [DEBUG-HOOK] 仅 DEBUG 构建：Intent extra 直接送内容，release 构建 BuildConfig.DEBUG=false，
        // 这一段不可达（页面在 release 里只靠「导入题目文档」获得正文）。
        if (BuildConfig.DEBUG) {
            intent.getStringExtra("formula_file")?.takeIf { it.isNotBlank() }?.let { path ->
                readFormulaFile(path)
            }
            intent.getStringExtra("formula_text")?.takeIf { it.isNotBlank() }?.let { text ->
                applySource(MathFileImport.fromText(text))
            }
            intent.getStringExtra("document_file")?.takeIf { it.isNotBlank() }?.let { path ->
                readDocumentFile(path)
            }
            // `dots`（6/8）覆盖点档位；非法值回落默认 6 点。
            val dotsRaw = intent.getStringExtra("dots")
                ?: intent.getIntExtra("dots", -1).takeIf { it >= 0 }?.toString()
            MathDebugParams.parseDots(dotsRaw)?.let { dotsPerCell = it }
        }

        setContent {
            Scaffold(
                topBar = {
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
                    // 唯一入口：一份试卷整篇进来。其余入口（导入公式、剪贴板、点档、推点显、
                    // 复制）按「只展示正文」的口径全部去掉。
                    Button(
                        onClick = { openDocumentLauncher.launch(DOCUMENT_MIMES) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(getString(R.string.math_bs_import_document)) }

                    // 正文：先盲文点位，后状态；两者都进 live region，读屏会直接念。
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
        // 桥的创建/销毁要在同一后台线程：切回 IO 再关。
        lifecycleScope.launch(Dispatchers.IO) { chineseProvider?.close() }
        chineseProvider = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------ 解析

    /** 解析 [sourceText]；空内容只提示，不清空既有结果。 */
    private fun convert() {
        val text = sourceText?.trim()
        if (text.isNullOrEmpty()) {
            showStatus(getString(R.string.math_bs_nothing_loaded))
            return
        }
        status = getString(R.string.math_converting)
        lifecycleScope.launch(Dispatchers.IO) {
            val outcome = try {
                MathBraille.encode(text, dotsPerCell, chineseProvider, block = true) to null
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

    // ------------------------------------------------------------------ 入口：公式文本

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

    /** 文档一律按文本解码，Word / EPUB / HTML 走阅读器抽取器。 */
    private fun buildDocumentOutcome(bytes: ByteArray, name: String): DocumentOutcome {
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
        return DocumentOutcome.Ok(MathDocumentBraille.encode(text, chineseProvider, dotsPerCell))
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

    /** 文档结果落页面：整篇盲文替换掉上一条公式结果，两者不同时显示。 */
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

    // ------------------------------------------------------------------ 状态

    private fun showStatus(message: String) {
        status = message
        window.decorView.announceForAccessibility(message)
    }
}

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
