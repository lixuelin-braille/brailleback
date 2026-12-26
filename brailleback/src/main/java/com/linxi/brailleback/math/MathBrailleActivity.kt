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
import androidx.compose.material3.OutlinedButton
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
import com.linxi.brailleback.R
import com.linxi.brailleback.bookshelf.BookKind
import com.linxi.brailleback.compose.BookshelfController
import com.linxi.brailleback.help.SymbolHelpActivity
import com.linxi.brailleback.help.openSymbolHelp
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

                    // 符号帮助：内容由 MathTables 现算（SymbolHelpActivity），点位读中文点序。
                    OutlinedButton(
                        onClick = {
                            openSymbolHelp(this@MathBrailleActivity, SymbolHelpActivity.SOURCE_MATH)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(getString(R.string.math_help_button)) }

                    // 05-11：本页按「只展示正文」口径设计，不提供单条公式输入框；
                    // 这里把边界写明，避免读屏用户误以为漏了入口。
                    Text(
                        text = getString(R.string.math_page_note),
                        style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.fillMaxWidth(),
                    )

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
     * 题目文档不在本页排版：整篇交给**书籍阅读**当一本「虚拟书」打开——
     * 屏幕显示原文（一道题一行），点显器只吃盲文，翻页 / 目录 / 进度 / 书签
     * 全部复用阅读器那一套（见 ReaderMathBook.openMathDocument）。
     *
     * 本页只当入口：选完文件先入架（类型记为数理化），再统一跳到书籍阅读页，
     * 不在这里留一份排版壳。
     */
    private fun saveAndOpen(uri: Uri) {
        val saved = BookshelfController.saveToolImport(this, uri, BookKind.MATH)
        if (saved) {
            val name = BookshelfController.resolveDisplayName(this, uri)
                ?: BookshelfController.fallbackName(uri.toString())
            showStatus(getString(R.string.bookshelf_import_single_done, name))
        }
        startActivity(BookshelfController.readerIntent(this, uri, BookKind.MATH))
        finish()
    }

    private fun readDocumentUri(uri: Uri) = saveAndOpen(uri)

    /** DEBUG 钩子：按绝对路径打开题目文档（仅 BuildConfig.DEBUG 分支可达）。 */
    private fun readDocumentFile(path: String) {
        val file = File(path)
        if (!file.isFile) {
            showStatus("文件不存在：$path")
            return
        }
        saveAndOpen(Uri.fromFile(file))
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
