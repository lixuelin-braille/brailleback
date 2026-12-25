/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 扫描版 PDF 的逐页识别页：没有文字层的 PDF 从阅读器被送到这里。
 *
 * 为什么不做成「打开就自动整本识别」：
 * 600 页 × 1–2 秒是十几分钟，用户看不到任何进度会以为卡死。这里给两条路——
 * 先认当前页（一秒级反馈），或确认后整本跑（有进度播报、可随时取消，
 * 已识别的页落缓存，下次接着来）。
 *
 * 无障碍：
 * - 页码与进度都是 liveRegion，翻页/识别开始/完成都会被读屏播报；
 * - 结果文本可聚焦、可逐行读；按钮全是大按钮，不画图标。
 */

package com.linxi.brailleback.ocr


import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.linxi.brailleback.BrailleReaderActivity
import com.linxi.brailleback.R
import com.linxi.brailleback.compose.ShelfTextStore
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class PdfOcrActivity : AppCompatActivity() {

    private var totalPages by mutableStateOf(0)
    private var currentPage by mutableStateOf(1)
    private var pageText by mutableStateOf<String?>(null)

    /** 当前展示文本对应每页原 PDF 的起跑位置；转交阅读器时用于按原 PDF 页跳转。 */
    private var cachedPageStarts = IntArray(0)
    private var status by mutableStateOf("")
    private var working by mutableStateOf(false)
    private var batchDone by mutableStateOf(0)
    private var errorText by mutableStateOf<String?>(null)
    private var askConfirmAll by mutableStateOf(false)

    /** 进来就整本识别、跑完直接进阅读器（从阅读器/书架打开扫描件时置 true）。 */
    private var autoPlay by mutableStateOf(false)

    private var extractor: PdfOcrExtractor? = null
    private var engine: OcrEngine? = null
    private var job: Job? = null

    /** 当前这本 PDF 的 uri：转交阅读器时一并带上，供它读到文末再续认。 */
    private var pdfUri: Uri? = null

    /** 从 PDF 文件名来的书名，用来清掉扫描页上重复的页眉。 */
    private var pdfTitle: String? = null

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intentUri()
        if (uri == null) {
            Toast.makeText(this, R.string.ocr_open_reader_failed, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        setContent {
            if (askConfirmAll) confirmBatch()
            Scaffold(topBar = { TopAppBar(title = { Text(getString(R.string.pdf_ocr_title)) }) }) { padding ->
                PdfOcrBody(padding)
            }
        }
        openDocument(uri)
    }

    /** 页面主体：状态、翻页、识别按钮与结果。抽出来只为让 onCreate 不超长。 */
    @Composable
    private fun PdfOcrBody(padding: PaddingValues) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (totalPages > 0) {
                Text(
                    text = getString(R.string.pdf_ocr_page_status, currentPage, totalPages),
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics {
                            liveRegion = LiveRegionMode.Polite
                            contentDescription = getString(
                                R.string.pdf_ocr_page_status, currentPage, totalPages)
                        },
                )
            }
            if (status.isNotEmpty()) {
                Text(
                    text = status,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics {
                            liveRegion = LiveRegionMode.Polite
                            contentDescription = status
                        },
                )
            }
            errorText?.let {
                Text(
                    text = it,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = it },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(
                    onClick = { goto(currentPage - 1) },
                    enabled = !working && currentPage > 1,
                    modifier = Modifier.weight(1f),
                ) { Text(getString(R.string.pdf_ocr_prev)) }
                Button(
                    onClick = { goto(currentPage + 1) },
                    enabled = !working && currentPage < totalPages,
                    modifier = Modifier.weight(1f),
                ) { Text(getString(R.string.pdf_ocr_next)) }
            }

            Button(
                onClick = { recognizePage() },
                enabled = !working && totalPages > 0,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(getString(R.string.pdf_ocr_recognize)) }

            val allLabel = getString(R.string.pdf_ocr_recognize_all, maxOf(totalPages, 0))
            Button(
                onClick = { askConfirmAll = true },
                enabled = !working && totalPages > 0,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(allLabel) }

            if (working) {
                OutlinedButton(
                    onClick = {
                        // 取消后不再自动进阅读器：用户既然停了，就留在这一页看他认过的内容。
                        autoPlay = false
                        job?.cancel()
                        working = false
                        status = getString(R.string.pdf_ocr_cancelled, batchDone, totalPages)
                        showCachedPages()
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(getString(R.string.pdf_ocr_cancel)) }
            }

            PageResult(pageText)
        }
    }

    /** 结果区：没有结果就只说一句提示，有结果才给「打开/存书架/复制」。 */
    @Composable
    private fun PageResult(shown: String?) {
        if (shown == null) {
            Text(getString(R.string.pdf_ocr_hint), modifier = Modifier.fillMaxWidth())
            return
        }
        Text(
            text = shown,
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = shown },
        )
        Button(
            onClick = { openInReader(shown, pageStarts = cachedPageStarts) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(getString(R.string.ocr_open_reader)) }
        Button(
            onClick = { saveToShelf() },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(getString(R.string.ocr_save_shelf)) }
        TextButton(
            onClick = { copyText(shown) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(getString(R.string.ocr_copy)) }
    }

    override fun onDestroy() {
        job?.cancel()
        extractor?.close()
        extractor = null
        engine?.close()
        engine = null
        super.onDestroy()
    }

    // ------------------------------------------------------------------
    // 打开
    // ------------------------------------------------------------------

    private fun intentUri(): Uri? =
        intent?.data ?: intent?.getStringExtra(EXTRA_URI)?.let(Uri::parse)

    private fun openDocument(uri: Uri) {
        pdfUri = uri
        pdfTitle = PdfOcrPages.titleFromPath(uri.lastPathSegment)
        status = getString(R.string.pdf_ocr_opening)
        val auto = intent?.getBooleanExtra(PDF_OCR_EXTRA_AUTO, false) == true
        lifecycleScope.launch {
            val opened = withContext(Dispatchers.IO) {
                runCatching { PdfOcrExtractor(applicationContext, uri) }
            }
            opened.fold(
                onSuccess = { extractor = it; totalPages = it.pageCount
                    if (totalPages <= 0) {
                        status = getString(R.string.pdf_ocr_no_pages)
                    } else if (auto) {
                        // 从阅读器/书架进来：不用点按钮，进来就整本识别，识别完直接进正文。
                        autoPlay = true
                        status = ""
                        recognizeAll()
                    } else {
                        status = ""
                    } },
                onFailure = { e -> errorText = getString(R.string.pdf_ocr_open_failed, e.message ?: "")
                    status = "" },
            )
        }
    }

    // ------------------------------------------------------------------
    // 识别
    // ------------------------------------------------------------------

    private fun goto(page: Int) {
        if (page !in 1..maxOf(totalPages, 1)) return
        currentPage = page
        pageText = null
        errorText = null
    }

    private fun recognizePage() {
        val ex = extractor ?: return
        working = true
        pageText = null
        errorText = null
        val index = currentPage - 1
        status = getString(R.string.pdf_ocr_working_page, currentPage)
        job = lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { ex.pageText(index, engine()) }
            }
            working = false
            status = ""
            result.fold(
                onSuccess = { text ->
                    if (text.isBlank()) {
                        errorText = getString(R.string.pdf_ocr_empty_page)
                    } else {
                        pageText = text
                    }
                },
                onFailure = { e ->
                    Log.w(TAG, "识别第 ${currentPage} 页失败", e)
                    errorText = getString(R.string.ocr_failed, e.message ?: "")
                },
            )
        }
    }

    /**
     * 整本识别：按页序跑，已识别的页命中缓存会直接跳过。
     *
     * 自动模式（从书架/阅读器进来）每次只新认 [AUTO_PAGES_PER_RUN] 页就先进正文：
     * 六百页的扫描书整本跑十几分钟，用户不该对着「识别中」干等；先给前几页能读，
     * 下次再打开这本，缓存命中跳过已认页，从断点往后接着认。
     */
    private fun recognizeAll() {
        val ex = extractor ?: return
        working = true
        batchDone = 0
        pageText = null
        errorText = null
        val auto = autoPlay
        status = ""
        job = lifecycleScope.launch {
            // 从第一处没缓存的页接着认：已认过的页不再从第 1 页逐个报进度，
            // 否则用户听到进度从 1 开始滚，会以为整本又重新识别了一遍。
            val start = withContext(Dispatchers.IO) {
                (0 until totalPages).firstOrNull { !ex.isCached(it) } ?: totalPages
            }
            val cachedPrefix = withContext(Dispatchers.IO) {
                runCatching { ex.cachedPages() }.getOrDefault(emptyList())
                    .filter { it.first < start }
            }
            val pages = ArrayList<Pair<Int, String>>(totalPages)
            pages += cachedPrefix
            batchDone = start
            status = if (start > 0) {
                getString(R.string.pdf_ocr_resume_from, start, start + 1)
            } else {
                getString(R.string.pdf_ocr_batch_progress, 0, totalPages)
            }
            var fresh = 0
            var index = start
            while (index < totalPages) {
                val cached = ex.isCached(index)
                if (auto && !cached && fresh >= AUTO_PAGES_PER_RUN) break
                val text = withContext(Dispatchers.IO) {
                    runCatching { ex.pageText(index, engine()) }
                }.getOrDefault("")
                pages += index to text
                if (!cached) fresh++
                batchDone = index + 1
                if (!cached || !auto) {
                    status = getString(R.string.pdf_ocr_batch_progress, batchDone, totalPages)
                }
                index++
            }
            working = false
            status = getString(R.string.pdf_ocr_batch_progress, batchDone, totalPages)
            val joined = PdfOcrPages.joinWithPageStarts(pages, pdfTitle)
            pageText = joined.text
            cachedPageStarts = joined.pageStarts
            if (auto) {
                // 自动识别跑完（或跑到本批上限）：不停在这一页让用户再点一次，直接送进阅读器正文。
                // 没认完就把断点一起带过去，阅读器读到文末会接着认，不需要再加一句「回书架再打开」。
                // 这里只交本次顺序跑过的页：混合型 PDF 里更靠后的文字层页已经预写缓存，
                // 若直接拿 cachedPages() 会把还没轮到的后文提前塞进正文，续认时又重复一遍。
                autoPlay = false
                openInReader(
                    joined.text,
                    feedNext = if (index >= totalPages) -1 else index,
                    pageStarts = joined.pageStarts,
                )
                finish()
            }
        }
    }

    private fun engine(): OcrEngine {
        engine?.let { return it }
        return OcrEngine(applicationContext).also { engine = it }
    }

    /** 把已经落在缓存里的页拼出来显示：整本跑到一半取消时，不能让用户看着一片空白。 */
    private fun showCachedPages() {
        val ex = extractor ?: return
        lifecycleScope.launch {
            val pages = withContext(Dispatchers.IO) {
                runCatching { ex.cachedPages() }.getOrDefault(emptyList())
            }
            if (pages.isNotEmpty()) {
                val joined = PdfOcrPages.joinWithPageStarts(pages, pdfTitle)
                pageText = joined.text
                cachedPageStarts = joined.pageStarts
            }
        }
    }

    // ------------------------------------------------------------------
    // 结果
    // ------------------------------------------------------------------

    /**
     * 转交阅读器。[feedNext] >= 0 时把「这本 PDF 是谁、下一批从第几页起」一并带过去：
     * 阅读器读到文末会接着认后面的页，而不是报「已到文末」。
     */
    private fun openInReader(
        text: String,
        feedNext: Int = -1,
        pageStarts: IntArray = IntArray(0),
    ) {
        try {
            val dir = File(cacheDir, "ocr").apply { mkdirs() }
            val file = File(dir, "pdf-ocr-${System.currentTimeMillis()}.txt")
            file.writeText(text, Charsets.UTF_8)
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(this, BrailleReaderActivity::class.java).apply {
                putExtra(BrailleReaderActivity.EXTRA_URI, uri.toString())
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val source = pdfUri
                if (source != null) {
                    // 原书 uri 一律带上：阅读器按它存进度，下一批打开才能接着上次的位置。
                    putExtra(PDF_OCR_EXTRA_PDF_URI, source.toString())
                    putExtra(PDF_OCR_EXTRA_TOTAL_PAGES, totalPages)
                    putExtra(PDF_OCR_EXTRA_PAGE_STARTS, pageStarts)
                    if (feedNext >= 0) putExtra(PDF_OCR_EXTRA_NEXT_PAGE, feedNext)
                }
            }
            startActivity(intent)
        } catch (e: java.io.IOException) {
            Log.w(TAG, "转交阅读器失败：${e.message}")
            Toast.makeText(this, R.string.ocr_open_reader_failed, Toast.LENGTH_LONG).show()
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "转交阅读器失败：${e.message}")
            Toast.makeText(this, R.string.ocr_open_reader_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun copyText(text: String) {
        val clipboard = getSystemService(Activity.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        clipboard.setPrimaryClip(
            android.content.ClipData.newPlainText(getString(R.string.pdf_ocr_title), text))
        Toast.makeText(this, R.string.ocr_copied, Toast.LENGTH_SHORT).show()
    }

    /**
     * 存进书架：把已识别过的页（缓存里有的）按页序拼成一本，跳过还没认的页，
     * 这样中断过整本识别也能先存个半本，不必整本重跑。
     */
    private fun saveToShelf() {
        val ex = extractor
        val fallback = pageText ?: return
        lifecycleScope.launch {
            val pages = if (ex == null) {
                emptyList()
            } else {
                withContext(Dispatchers.IO) {
                    runCatching { ex.cachedPages() }.getOrDefault(emptyList())
                }
            }
            val text = if (pages.isEmpty()) fallback else PdfOcrPages.join(pages, pdfTitle)
            val saved = ShelfTextStore.save(
                this@PdfOcrActivity, ShelfTextStore.defaultName(this@PdfOcrActivity), text)
            Toast.makeText(
                this@PdfOcrActivity,
                if (saved != null) R.string.ocr_saved_shelf else R.string.ocr_saved_shelf_failed,
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    @Composable
    private fun confirmBatch() {
        AlertDialog(
            onDismissRequest = { askConfirmAll = false },
            title = { Text(getString(R.string.pdf_ocr_confirm_title)) },
            text = { Text(getString(R.string.pdf_ocr_confirm_message, totalPages)) },
            confirmButton = {
                TextButton(onClick = { askConfirmAll = false; recognizeAll() }) {
                    Text(getString(R.string.pdf_ocr_confirm_ok))
                }
            },
            dismissButton = {
                TextButton(onClick = { askConfirmAll = false }) {
                    Text(getString(R.string.pdf_ocr_cancel))
                }
            },
        )
    }

    private companion object {
        const val TAG = "PdfOcr"

        /** 阅读器传来的 uri（也接受 data: 形式）。 */
        const val EXTRA_URI = "com.linxi.brailleback.extra.PDF_URI"

        /** 自动模式每批新认的页数：一页约 1–2 秒，六页还在能等住的范围内。 */
        const val AUTO_PAGES_PER_RUN = 6
    }
}

/** 「进来就整本识别、跑完直接进阅读器」的 extra；阅读器/书架分流扫描件时带进来。 */
internal const val PDF_OCR_EXTRA_AUTO = "com.linxi.brailleback.extra.PDF_AUTO"

/** 转交阅读器时告诉它「这本 PDF 是谁」：读到文末要接着认后面的页。 */
internal const val PDF_OCR_EXTRA_PDF_URI = "com.linxi.brailleback.extra.PDF_SOURCE"

/** 下一批从第几页（0 起）开始认。 */
internal const val PDF_OCR_EXTRA_NEXT_PAGE = "com.linxi.brailleback.extra.PDF_NEXT_PAGE"

/** 这本一共多少页。 */
internal const val PDF_OCR_EXTRA_TOTAL_PAGES = "com.linxi.brailleback.extra.PDF_TOTAL_PAGES"

/** 正文里每个 PDF 页的起始字符下标（不再往正文中写「第 N 页」行）。 */
internal const val PDF_OCR_EXTRA_PAGE_STARTS = "com.linxi.brailleback.extra.PDF_PAGE_STARTS"
