/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 阅读器文件读取：格式校验、URI 读流、解码分派、铺流收尾与重读。
 * 同包扩展函数，状态字段仍留在 BrailleReaderActivity；不引入 DI 框架。
 */

package com.linxi.brailleback

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.widget.Toast
import com.linxi.brailleback.bookshelf.BookWordCount
import com.linxi.brailleback.bookshelf.BookWordCountStore
import com.linxi.brailleback.ocr.EmbeddedImageOcr
import com.linxi.brailleback.compose.BookshelfController
import com.linxi.brailleback.compose.ReaderDialog
import com.linxi.brailleback.bookshelf.TitleSource
import com.linxi.brailleback.music.MusicFileImport
import com.linxi.brailleback.ocr.OcrEngine
import com.linxi.brailleback.ocr.OcrCacheStore
import com.linxi.brailleback.ocr.OcrReaderText
import com.linxi.brailleback.ocr.PDF_OCR_EXTRA_AUTO
import com.linxi.brailleback.ocr.PdfOcrActivity
import com.linxi.brailleback.ocr.PdfOcrExtractor
import com.linxi.brailleback.ocr.PdfOcrPages
import com.linxi.brailleback.ocr.ScannedPdfException
import com.linxi.brailleback.reader.OpenWithFormats
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * 单次能装下的源文字上限（字符）。
 *
 * 翻译后的点位流不再按 2 字节/格存 String，长过 [COMPACT_STREAM_THRESHOLD] 就切到
 * 一格一字节的紧凑流 + 两位一格的源下标（见 [BrailleCellStream]），所以真正的
 * 限制变成了源文本身：2000 万字源文约 40MB，加盲文流 52MB、源下标 13MB，
 * 合计 105MB 左右，256MB 堆的手机也装得下。
 *
 * 这里放到 2400 万字：再往上单本书的目录、搜索、导出都已经没有实际阅读价值，
 * 提前说清楚「拆成几册」比装到一半崩掉好。
 */
private const val MAX_SOURCE_CHARS = 24_000_000

/** 图片识别的解码长边：与拍照识字页一致，再大只是烧内存。 */
private const val IMAGE_MAX_SIDE = 2000

/** 单个文件读入内存的字节上限：128MB，再大直接判「文件过大」，避免整包进堆 OOM。 */
private const val MAX_FILE_BYTES = 128L * 1024 * 1024

internal fun BrailleReaderActivity.loadFile(uri: Uri, targetOffset: Int? = null) {
        // 书架里存着的图片：不送文本解码（JPEG 会解出一堆乱码），
        // 就在这个阅读页里认出文字，认完照常翻译、翻页、存进度。
        if (looksLikeImage(uri)) {
            loadImageOcr(uri)
            return
        }
        takeReadGrant(uri)
        try {
            loadBytes(uri, resetPosition = true, targetOffset = targetOffset)
        } catch (e: Exception) {
            setReaderStatus("")
            val msg = loadFailureText(e)
            notifyUser(msg, Toast.LENGTH_LONG)
            if (e.isPermissionDenial()) {
                pendingRecoverOffset = targetOffset
                askForFileAgain()
            } else {
                openOpenFailedDialog(msg)
            }
        }
    }

    /**
     * 补一次持久化授权。
     *
     * 从书架「最近」重开时拿到的是当初记下的 content:// 地址，App 升级后
     * 系统可能已经收回授权；这里再要一次（拿不到不报错，留给 [loadFailureText] 兜）。
     */
internal fun BrailleReaderActivity.takeReadGrant(uri: Uri) {
        if (uri.scheme != "content") return
        try {
            contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: SecurityException) {
            Log.i(BrailleReaderActivity.LOG_TAG, "take grant refused: ${e.message}")
        }
    }

    /**
     * 打开失败的提示语。
     *
     * 授权失效是**常事**（升级、清理、换机都会碰上），而它抛出来的是一句英文异常，
     * 直接念给盲人用户听等于什么都没说；这种情形换成「怎么办」。
     */
internal fun BrailleReaderActivity.loadFailureText(e: Throwable): String {
        val msg = e.message ?: ""
        return if (e.isPermissionDenial()) {
            getString(R.string.braille_reader_err_permission_lost)
        } else {
            getString(R.string.braille_reader_load_fail, msg)
        }
    }

    /** 是不是「没权限读这个 uri」，而不是格式/内容问题。 */
internal fun Throwable.isPermissionDenial(): Boolean {
        val msg = message ?: ""
        return this is SecurityException ||
            msg.contains("Permission Denial") ||
            msg.contains("EACCES") ||
            msg.contains("ACTION_OPEN_DOCUMENT")
    }

/** 取下一次加载的代际号：新一次加载递增，旧线程回调比对不上即丢弃。 */
private fun BrailleReaderActivity.nextLoadGeneration(): Int = loadGeneration.incrementAndGet()

/** 当前是否仍是最新一次加载的代际。 */
private fun BrailleReaderActivity.isCurrentLoadGeneration(gen: Int): Boolean =
    loadGeneration.get() == gen

/** 已读扫描件的缓存正文 + 交给阅读器的续认信息；没有从第 1 页起的连续缓存时为 null。 */
private data class CachedScannedPdf(
    val text: String,
    val feed: CachedPdfFeed,
)

/**
 * 读扫描件缓存：只认从第 1 页起连续的已识别页。
 *
 * 返回 null 表示这是第一次打开的新书（或缓存不完整），仍走识别页。
 */
private fun BrailleReaderActivity.cachedScannedPdf(uri: Uri): CachedScannedPdf? {
    // 必须确实读过这本 PDF：混合型 PDF 第一次打开时会把文字层页先写进缓存，
    // 那时页 1 也可能有「缓存」，但书还是新书，仍应走识别页补齐缺字页。
    val prefs = getSharedPreferences(BrailleReaderActivity.PREFS_NAME, Context.MODE_PRIVATE)
    if (!prefs.contains(perBookOffsetKey(uri.toString()))) {
        Log.i(BrailleReaderActivity.LOG_TAG, "scanned pdf first open (no reading progress)")
        return null
    }
    val extractor = runCatching { PdfOcrExtractor(applicationContext, uri) }.getOrNull() ?: return null
    return try {
        val prefix = extractor.cachedPrefix()
        if (prefix.isEmpty()) {
            null
        } else {
            val title = PdfOcrPages.titleFromPath(displayNameOf(uri))
            val joined = PdfOcrPages.joinWithPageStarts(prefix, title)
            if (joined.text.isBlank()) {
                null
            } else {
                CachedScannedPdf(
                    joined.text,
                    CachedPdfFeed(
                        uri = uri,
                        title = title,
                        totalPages = extractor.pageCount,
                        nextPage = prefix.size,
                        pageStarts = joined.pageStarts,
                    ),
                )
            }
        }
    } catch (e: Exception) {
        Log.w(BrailleReaderActivity.LOG_TAG, "read scanned pdf cache failed: ${e.message}")
        null
    } finally {
        extractor.close()
    }
}

    /**
     * 读取并解码文件，重建阅读流。
     *
     * 按文件名后缀分派：`.bdo`/`.bdoc` 走二进制结构化解码，其余按文本解码。
     * 解码后再做内容类型检测：已是盲文点位/ASCII 盲文的直接进入阅读流；
     * 明眼文字（txt 电子书）则进入**翻译模式**——后台线程调用翻译服务
     * 转成盲文点显（屏幕与点显器均显示盲文，与原书排版一致）。
     *
     * @param targetOffset 非 null 时流就绪后直接跳到该偏移（用于续读）；
     *   null 则按 [resetPosition] 决定从 0 还是按比例保持。
     */
internal fun BrailleReaderActivity.loadBytes(uri: Uri, resetPosition: Boolean, targetOffset: Int? = null) {
        // 大书解码在后台可能要等：进线程前先给常驻状态与一次播报，别让用户对着空屏猜。
        setReaderStatus(getString(R.string.braille_reader_opening))
        announce(getString(R.string.braille_reader_opening))
        // 本次加载代际号：进入后台线程前取好，回调回到主线程时比对，代际已变说明
        // 用户又开了新书/重读过，旧结果一律丢弃，不弹旧 Toast、不启动旧翻译、不覆盖标题/流。
        val myGen = nextLoadGeneration()
        // 排版模式在进后台线前拍快照：解码与 setBrailleStream 使用同一口径。
        val preserveLayout = isPreserveLayoutEnabled()
        // 扫描件分批：此时正文只是第一批，等全部分页 OCR 完再算字数，不缓存半本假数。
        val scannedFeedPending = mPdfFeed != null
        // 字数归属的书：扫描临时 txt 归原 PDF（与进度键同一口径）。
        val wordCountUri = mProgressKeyUri ?: uri.toString()
        // 读文件 + 解码是 IO/CPU 密集操作（txt/bdo 可能数 MB），放在后台线程，
        // 避免阻塞主线程导致打开大书时卡顿/ANR；UI 更新（startTranslation /
        // setBrailleStream）回到主线程执行。失败时在主线程 Toast 提示。
        Thread {
            // 文件没下完时 mobi 只解出前半本：文本照常显示，但要当场说清楚，
            // 否则用户读到结尾会以为书就到这儿。
            var incomplete = false
            var document: StructuredDocument? = null
            var metadataTitle: String? = null
            // 已读扫描件直接走缓存正文时记下 PDF 身份与续认断点，回到主线程再挂上。
            var cachedPdf: CachedPdfFeed? = null
            val decoded: Pair<String, String?>? = try {
                val name = displayNameOf(uri)
                checkSupportedFormat(name)
                val bytes = readAllBytes(uri)
                // 阳光盲文图书馆电子书：正文是 PUA 私用区字符（U+E234～E273），
                // 先按阳光 docx 解；命中 PUA 走盲文链路，EPUB/HTML/Markdown/普通
                // Word 等明眼文字容器仍交提取器，再进翻译链路。
                //
                // 重排版宽取 mDisplayCells：连上点显器时它是驱动上报的
                // numTextCells（实际文本列数，不含状态格；Metec 42 格 =
                // 40 文本列 + 2 状态格）；未连接 / 未上报时兜底 DEFAULT_CELLS=40。
                val sunshineRaw = BrailleFileDecoder.decodeSunshineDocx(bytes)
                val text = when {
                    sunshineRaw != null && BrailleFileDecoder.isSunshinePua(sunshineRaw) ->
                        if (preserveLayout) {
                            // 原样模式：只转成标准 Unicode 盲文，保留原书每行宽度/缩进/空行。
                            BrailleFileDecoder.sunshineToUnicode(sunshineRaw)
                        } else {
                            BrailleFileDecoder.reflowSunshine(sunshineRaw, width = mDisplayCells)
                        }
                    // 掌上书苑 UMD：zlib 块 + UTF-16LE 正文。
                    UmdTextExtractor.supports(name) ->
                        when (val extracted = UmdTextExtractor.extract(bytes)) {
                            is UmdTextExtractor.Result.Success -> extracted.text
                            is UmdTextExtractor.Result.Failure ->
                                throw IllegalStateException(umdFailureMessage(extracted))
                        }
                    // Kindle 电子书：.mobi/.azw3/.prc，PalmDB + PalmDOC。
                    // 放在 PDF 之前：它自己不可能是 ZIP，但签名判定最保险。
                    MobiTextExtractor.supports(name) ->
                        when (val extracted = MobiTextExtractor.extract(bytes)) {
                            is MobiTextExtractor.Result.Success -> {
                                incomplete = extracted.truncated
                                extracted.text
                            }
                            is MobiTextExtractor.Result.Failure ->
                                throw IllegalStateException(mobiFailureMessage(extracted))
                        }
                    // CHM：ITSF 容器 + LZX 块解压，取 htm/txt 正文。
                    ChmTextExtractor.supports(name) ->
                        when (val extracted = ChmTextExtractor.extract(bytes)) {
                            is ChmTextExtractor.Result.Success -> extracted.text
                            is ChmTextExtractor.Result.Failure ->
                                throw IllegalStateException(chmFailureMessage(extracted))
                        }
                    // PDF 先走文字层：它自己也带 zip 结构（有些 PDF 是），
                    // 不能落到下面的容器分派里。
                    // 没有文字层（扫描件）不在这里硬失败：抛 ScannedPdfException，
                    // 由外层把用户带到逐页识别页 PdfOcrActivity。
                    PdfTextExtractor.supports(name) ->
                        when (val extracted = PdfTextExtractor.extract(bytes, this)) {
                            is PdfTextExtractor.Result.Success -> extracted.text
                            is PdfTextExtractor.Result.Mixed -> {
                                // 混合型 PDF：有文字层的页直接写进逐页缓存，缺文字层的页交给 OCR 页补齐。
                                PdfOcrExtractor.seedTextPages(applicationContext, uri, extracted.pageTexts)
                                Log.i(BrailleReaderActivity.LOG_TAG,
                                    "mixed pdf: textPages=${extracted.pageTexts.size} " +
                                        "ocrPages=${extracted.ocrPages.size}")
                                throw ScannedPdfException(uri,
                                    pdfFailureMessage(PdfTextExtractor.Result.Failure.NoTextLayer))
                            }
                            is PdfTextExtractor.Result.Failure ->
                                if (extracted == PdfTextExtractor.Result.Failure.NoTextLayer) {
                                    throw ScannedPdfException(uri, pdfFailureMessage(extracted))
                                } else {
                                    throw IllegalStateException(pdfFailureMessage(extracted))
                                }
                        }
                    // 幻灯片：.ppt/.pps 走 POI HSLF，.pptx/.ppsx 走 zip+XML。
                    // 取每页文字与备注，页码单独成行，便于按页定位。
                    SlideTextExtractor.supports(name) ->
                        when (val extracted = SlideTextExtractor.extract(bytes, name)) {
                            is SlideTextExtractor.Result.Success -> extracted.text
                            is SlideTextExtractor.Result.Failure ->
                                if (extracted == SlideTextExtractor.Result.Failure.NoText) {
                                    embeddedImageText(bytes, name, uri)
                                        ?: throw IllegalStateException(
                                            slideFailureMessage(extracted))
                                } else {
                                    throw IllegalStateException(slideFailureMessage(extracted))
                                }
                        }
                    // 老式办公文档：.doc（POI/HWPF）、.odt/.fodt（zip + XML）、.rtf（控制字剥离）。
                    LegacyTextExtractor.supports(name) ->
                        when (val extracted = LegacyTextExtractor.extract(bytes, name)) {
                            is LegacyTextExtractor.Result.Success -> {
                                document = extracted.structured
                                extracted.text
                            }
                            is LegacyTextExtractor.Result.Failure ->
                                if (extracted == LegacyTextExtractor.Result.Failure.NoText) {
                                    embeddedImageText(bytes, name, uri)
                                        ?: throw IllegalStateException(
                                            legacyFailureMessage(extracted))
                                } else {
                                    throw IllegalStateException(legacyFailureMessage(extracted))
                                }
                        }
                    EbookTextExtractor.supports(name) ->
                        when (val extracted = EbookTextExtractor.extract(bytes, name)) {
                            is EbookTextExtractor.Result.Success -> {
                                document = extracted.structured
                                metadataTitle = extracted.metadataTitle
                                extracted.text
                            }
                            is EbookTextExtractor.Result.Failure ->
                                if (extracted == EbookTextExtractor.Result.Failure.NoText) {
                                    embeddedImageText(bytes, name, uri)
                                        ?: throw IllegalStateException(
                                            ebookFailureMessage(extracted))
                                } else {
                                    throw IllegalStateException(ebookFailureMessage(extracted))
                                }
                        }
                    else ->
                        when (val document =
                                BrailleFileDecoder.decodeDocument(
                                    bytes, name, textCells = mDisplayCells,
                                    preserveLayout = preserveLayout)) {
                            is BrailleFileDecoder.DecodedDocument.Decoded -> document.text
                            is BrailleFileDecoder.DecodedDocument.Failure ->
                                throw IllegalStateException(loadFailureMessage(document))
                        }
                }
                // 整部合集（几百章、上千万字）在 200MB 堆上装不下：建页表时必 OOM。
                // 提前说清楚，让用户用 Calibre 拆成几册，别让进程直接崩。
                if (text.length > MAX_SOURCE_CHARS) {
                    throw IllegalStateException(
                        getString(R.string.braille_reader_err_source_too_large,
                            text.length / 10000))
                }
                // 扫描件的临时正文没有自己的书名，标题与书架都跟原 PDF 走。
                val bookName = mProgressKeyUri
                    ?.let { displayNameOf(Uri.parse(it)) }
                    ?.takeIf { it.isNotBlank() }
                    ?: name
                text to bookName
            } catch (e: EmbeddedOcrCancelledException) {
                // 用户点了内嵌图 OCR 的「取消」：不弹打开失败，静默收尾并回到空状态。
                Log.i(BrailleReaderActivity.LOG_TAG, "embedded ocr cancelled: ${e.message}")
                runOnUiThread {
                    if (isCurrentLoadGeneration(myGen)) {
                        if (readerDialog is ReaderDialog.OcrProgress) readerDialog = null
                        setReaderStatus("")
                    }
                }
                null
            } catch (e: ScannedPdfException) {
                // 已经读过/认过的扫描件：不再进「正在识别第 X 页」，直接拿已有缓存正文进阅读器，
                // 剩余页由阅读器自动续认。只有第 1 页起一份缓存都没有的新书才去识别页。
                val cached = cachedScannedPdf(e.uri)
                if (cached != null) {
                    cachedPdf = cached.feed
                    Log.i(BrailleReaderActivity.LOG_TAG,
                        "scanned pdf cache hit: pages=${cached.feed.pageStarts.size}/${cached.feed.totalPages}")
                    cached.text to (displayNameOf(e.uri) ?: e.uri.lastPathSegment ?: "book.pdf")
                } else {
                    // 新扫描件：不是「坏了」，是缺文字层。直接带到逐页识别页，
                    // 用户在那里认完一页或整本再回阅读器。
                    Log.w(BrailleReaderActivity.LOG_TAG, "scanned pdf: ${e.message}")
                    runOnUiThread {
                        if (isFinishing) return@runOnUiThread
                        if (!isCurrentLoadGeneration(myGen)) return@runOnUiThread
                        Toast.makeText(this, e.message, Toast.LENGTH_LONG).show()
                        val intent = Intent(this, PdfOcrActivity::class.java).apply {
                            data = e.uri
                            // 进来就整本识别，识别完直接回阅读器正文——用户不用再点「识别全书」。
                            putExtra(PDF_OCR_EXTRA_AUTO, true)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        startActivity(intent)
                        // 阅读器此时还没有任何正文，留着只会是一张空白页；关掉它，
                        // 用户从识别页返回直接回到书架/主屏。
                        finish()
                    }
                    null
                }
            } catch (e: Exception) {
                // 打开失败只弹 Toast 的话，事后查日志什么都看不到；把栈留在日志里。
                Log.w(BrailleReaderActivity.LOG_TAG, "load failed: ${e.message}", e)
                if (!isFinishing) {
                    runOnUiThread {
                        if (!isCurrentLoadGeneration(myGen)) return@runOnUiThread
                        setReaderStatus("")
                        val msg = loadFailureText(e)
                        notifyUser(msg, Toast.LENGTH_LONG)
                        if (e.isPermissionDenial()) {
                            pendingRecoverOffset = targetOffset
                            askForFileAgain()
                        } else {
                            openOpenFailedDialog(msg)
                        }
                    }
                }
                null
            }
            if (decoded == null || isFinishing || !isCurrentLoadGeneration(myGen)) {
                return@Thread
            }
            val text = decoded.first
            val name = decoded.second
            Log.i(BrailleReaderActivity.LOG_TAG, "load done: name=$name chars=${text.length}")
            // 解析出完整正文后缓存总字数（纯 JVM 计数，不在这里碰界面）。
            // 盲文点位、乐谱、缺页残本、尚未认完的扫描 PDF 都不算，避免显示假数据。
            if (!incomplete && !scannedFeedPending) {
                runCatching {
                    val ext = name?.substringAfterLast('.', "").orEmpty().lowercase()
                    val countable = BookWordCount.isCountableFormat(ext) &&
                        !BrailleFileDecoder.isBrailleFileName(name.orEmpty()) &&
                        MusicFileImport.classify(name.orEmpty(), text) == null &&
                        BrailleFileDecoder.detectKind(text) ==
                        BrailleFileDecoder.ContentKind.TEXT
                    if (countable) {
                        BookWordCount.count(text)?.let {
                            BookWordCountStore.write(applicationContext, wordCountUri, it)
                        }
                    }
                }.onFailure { Log.w(BrailleReaderActivity.LOG_TAG, "word count skipped: ${it.message}") }
            }
            runOnUiThread {
                if (!isCurrentLoadGeneration(myGen)) return@runOnUiThread
                // 已读扫描件：把原 PDF 身份、页起点和后台续认断点挂好，再按普通原文铺正文。
                cachedPdf?.let { attachCachedPdfFeed(it) }
                // 音乐文档：.musicxml/.xml 认文件名，.txt 认内容（正文像简谱才算），
                // 判出来就按「乐谱虚拟书」打开，不再走通用翻译路径。
                val musicKind = MusicFileImport.classify(name, text)
                if (musicKind != null) {
                    mFileUri = uri
                    mFileName = name
                    openMusicText(text, name, uri)
                    return@runOnUiThread
                }
                // 记住这本书的 uri 与文件名：书签、翻译缓存、重新翻译都按它们定位。
                mFileUri = uri
                mFileName = name
                // 顶部标题跟着书走；保留扩展名会挤占本来就窄的标题栏。
                // 平台 ActionBar 不一定跟随 Activity.setTitle 刷新，显式改一次 title。
                readerBookTitle(name).takeIf { it.isNotEmpty() }?.let { setReaderTitle(it) }
                // 缺页的提醒要抢在「翻译完成」之前说，否则会被后一句播报盖掉。
                if (incomplete) {
                    val warn = getString(R.string.braille_reader_warn_incomplete)
                    notifyUser(warn, Toast.LENGTH_LONG)
                }
                // 后缀本身是电子盲文（.brf/.brl/.bdo/.bdoc）就直接读点位，不送翻译：
                // 内容启发式只在后缀不表态时才用，因为部分 BRF 的 ASCII 组成
                // 跟普通英文正文分不开，会被判成明眼文字白翻一遍。
                val kind = BrailleFileDecoder.detectKind(text).let { detected ->
                    if (detected == BrailleFileDecoder.ContentKind.TEXT &&
                        BrailleFileDecoder.isBrailleFileName(name)) {
                        BrailleFileDecoder.ContentKind.ASCII
                    } else {
                        detected
                    }
                }
                when (kind) {
                    BrailleFileDecoder.ContentKind.TEXT -> {
val layout = document?.render()?.layout
                        mDocumentLayout = layout
                        mSourceText = text
                        mSourceKind = ReaderSourceKind.TEXT
                        // 扫描件正文是临时 txt：书架、标题都记回原 PDF，别多出一条“第 1 页”。
                        val shelfUri = mProgressKeyUri ?: uri.toString()
                        // 普通文档：先记书进书架，标题才落得住（recordTitle 只更新已存在的条目）；
                        // setBrailleStream 里还会再记一次，两次写的是同一条记录。
                        // 外部打开、还没确认保存的暂存书不记书架：退出时点「取消」不能多出书名。
                        if (!mPendingExternalSave) {
                            BookshelfController.recordRecent(
                                this, shelfUri, name ?: readerBookTitle(name))
                        }
                        // 文件自带书名（EPUB/Word）比正文首行可靠：先记它，首行就盖不动了。
                        metadataTitle?.let {
                            BookshelfController.recordTitle(this, shelfUri, it, TitleSource.METADATA)
                        }
                        if (mProgressKeyUri == null) {
                            BookshelfController.recordFirstLineTitle(
                                this, shelfUri, text, OpenWithFormats.extOfName(name))
                        }
                        // 本地用法：汉字书先按原文打开，不自动翻译；保留文档结构元数据，
                        // 用户手动翻译或导出时仍会按最新的结构化排版流程走。
                        showSourceText(text, name, uri, resetPosition, targetOffset)
                    }
                    BrailleFileDecoder.ContentKind.ASCII -> {
                        mDocumentLayout = null
                        mSourceText = ""
                        mSourceKind = ReaderSourceKind.ASCII
                        setBrailleStream(text, name, uri, resetPosition, targetOffset,
                            preserveLayout = preserveLayout)
                    }
                    BrailleFileDecoder.ContentKind.BRAILLE -> {
                        mDocumentLayout = null
                        mSourceText = ""
                        mSourceKind = ReaderSourceKind.BRAILLE
                        setBrailleStream(text, name, uri, resetPosition, targetOffset,
                            preserveLayout = preserveLayout)
                    }
                }
            }
        }.start()
    }

    /**
     * 解码失败的具体原因，翻成一句用户能听懂的话。
     *
     * 盲人用户看不到界面，只能听到这一句：必须说清是「文件空」「不是 bdo」
     * 还是「内容太少」，而不是统一的「不是有效的盲文文档」。
     */
internal fun BrailleReaderActivity.loadFailureMessage(
        failure: BrailleFileDecoder.DecodedDocument.Failure
    ): String = when (failure) {
        BrailleFileDecoder.DecodedDocument.Failure.EmptyFile ->
            getString(R.string.braille_reader_err_empty)
        BrailleFileDecoder.DecodedDocument.Failure.NotBwordArchive ->
            getString(R.string.braille_reader_err_not_bword)
        is BrailleFileDecoder.DecodedDocument.Failure.TooFewBrailleCells ->
            getString(R.string.braille_reader_err_too_few, failure.cellCount)
    }

    /**
     * 电子书容器提取失败的原因。和 bdo 的失败提示分开，用户听到的是
     * 「不是 EPUB」「只有图片」这种能据此行动的话。
     */
internal fun BrailleReaderActivity.ebookFailureMessage(
        failure: EbookTextExtractor.Result.Failure
    ): String = when (failure) {
        EbookTextExtractor.Result.Failure.EmptyFile ->
            getString(R.string.braille_reader_err_empty)
        EbookTextExtractor.Result.Failure.NotEpub ->
            getString(R.string.braille_reader_err_epub_invalid)
        EbookTextExtractor.Result.Failure.NotWord ->
            getString(R.string.braille_reader_err_word_invalid)
        EbookTextExtractor.Result.Failure.NoText ->
            getString(R.string.braille_reader_err_no_text)
        EbookTextExtractor.Result.Failure.TooLarge ->
            getString(R.string.braille_reader_err_too_large)
    }

    /**
     * 老式办公文档（.doc / .odt / .rtf）提取失败的原因。
     * 「读不出来」和「里面没字」是两种情况：前者要用户换文件或另存一份，
     * 后者说明文件本身只有图片或空白。
     */
internal fun BrailleReaderActivity.legacyFailureMessage(
        failure: LegacyTextExtractor.Result.Failure
    ): String = when (failure) {
        LegacyTextExtractor.Result.Failure.EmptyFile ->
            getString(R.string.braille_reader_err_empty)
        LegacyTextExtractor.Result.Failure.NoText ->
            getString(R.string.braille_reader_err_no_text)
        LegacyTextExtractor.Result.Failure.Broken ->
            getString(R.string.braille_reader_err_office_broken)
    }

    /**
     * Kindle 电子书（.mobi / .azw3 / .prc）提取失败的原因。
     * 压缩方式读不了与有 DRM 都不做兼容，直接让用户转 EPUB；损坏与「没正文」分开说。
     */
internal fun BrailleReaderActivity.mobiFailureMessage(
        failure: MobiTextExtractor.Result.Failure
    ): String = when (failure) {
        MobiTextExtractor.Result.Failure.EmptyFile ->
            getString(R.string.braille_reader_err_empty)
        MobiTextExtractor.Result.Failure.NotMobi ->
            getString(R.string.braille_reader_err_mobi_invalid)
        MobiTextExtractor.Result.Failure.Encrypted ->
            getString(R.string.braille_reader_err_mobi_drm)
        MobiTextExtractor.Result.Failure.CompressionUnsupported ->
            getString(R.string.braille_reader_err_mobi_compression)
        MobiTextExtractor.Result.Failure.Truncated ->
            getString(R.string.braille_reader_err_mobi_truncated)
        MobiTextExtractor.Result.Failure.NoText ->
            getString(R.string.braille_reader_err_no_text)
    }

    /**
     * UMD 提取失败的原因。漫画版与「加密/结构读不懂」要分开说：前者换格式就行，
     * 后者得换来源。
     */
internal fun BrailleReaderActivity.umdFailureMessage(
        failure: UmdTextExtractor.Result.Failure
    ): String = when (failure) {
        UmdTextExtractor.Result.Failure.NotUmd ->
            getString(R.string.braille_reader_err_umd_invalid)
        UmdTextExtractor.Result.Failure.Comic ->
            getString(R.string.braille_reader_err_umd_comic)
        UmdTextExtractor.Result.Failure.Broken ->
            getString(R.string.braille_reader_err_umd_broken)
        UmdTextExtractor.Result.Failure.NoText ->
            getString(R.string.braille_reader_err_no_text)
    }

    /**
     * 幻灯片提取失败的原因。纯图片幻灯片与「文件坏了」分开说：前者换资料，
     * 后者换来源。
     */
    internal fun BrailleReaderActivity.slideFailureMessage(
        failure: SlideTextExtractor.Result.Failure
    ): String = when (failure) {
        SlideTextExtractor.Result.Failure.EmptyFile ->
            getString(R.string.braille_reader_err_empty)
        SlideTextExtractor.Result.Failure.Broken ->
            getString(R.string.braille_reader_err_ppt_broken)
        SlideTextExtractor.Result.Failure.NoText ->
            getString(R.string.braille_reader_err_no_text)
    }

    /**
     * CHM 提取失败的原因：结构读不懂（老版本/加密/被截断）与「里面只有图」
     * 分开说——后者换个文字版本的书就行。
     */
    internal fun BrailleReaderActivity.chmFailureMessage(
        failure: ChmTextExtractor.Result.Failure
    ): String = when (failure) {
        ChmTextExtractor.Result.Failure.NotChm ->
            getString(R.string.braille_reader_err_chm_invalid)
        ChmTextExtractor.Result.Failure.Broken ->
            getString(R.string.braille_reader_err_chm_broken)
        ChmTextExtractor.Result.Failure.NoText ->
            getString(R.string.braille_reader_err_no_text)
        ChmTextExtractor.Result.Failure.TooLarge ->
            getString(R.string.braille_reader_err_source_too_large, 9600)
    }

    /**
     * PDF 提取失败的原因。扫描件与「文件坏了」要分开说：前者要用户换来源，
     * 后者是文件问题，混成一句「打开失败」用户没法判断下一步。
     */internal fun BrailleReaderActivity.pdfFailureMessage(
        failure: PdfTextExtractor.Result.Failure
    ): String = when (failure) {
        PdfTextExtractor.Result.Failure.NotPdf ->
            getString(R.string.braille_reader_err_pdf_invalid)
        PdfTextExtractor.Result.Failure.Encrypted ->
            getString(R.string.braille_reader_err_pdf_encrypted)
        PdfTextExtractor.Result.Failure.NoTextLayer ->
            getString(R.string.braille_reader_err_pdf_scanned)
        PdfTextExtractor.Result.Failure.TooManyPages ->
            getString(R.string.braille_reader_err_pdf_too_many_pages)
    }

    /** 铺入明眼原文流：只读原文，不启动翻译；导出或手动翻译时才转盲文。 */
internal fun BrailleReaderActivity.showSourceText(
        text: String,
        name: String?,
        uri: Uri,
        resetPosition: Boolean,
        targetOffset: Int? = null,
) {
        mSourceText = text
        mSourceKind = ReaderSourceKind.TEXT
        setBrailleStream(text, name, uri, resetPosition, targetOffset,
            isTranslated = false)
        // 扫描件正文已经能读：立刻开始后台续认，不等用户翻到末尾或重新点进来。
        enablePdfFeedAuto()
}

    /**
     * 设置盲文阅读流并完成收尾：记录最近打开、重建页表、刷新屏幕与点显器。
     * 翻译模式翻译完成后也走这里，与非翻译路径完全一致。
     */
@Suppress("LongParameterList")
internal fun BrailleReaderActivity.setBrailleStream(
        brailleText: String,
        name: String?,
        uri: Uri,
        resetPosition: Boolean,
        targetOffset: Int? = null,
        isTranslated: Boolean = false,
        cellSpans: List<CellSource>? = null,
        notifyLoaded: Boolean = true,
        preserveLayout: Boolean? = null,
        /** 实时翻译首块直接落紧凑结构：后续每 2 秒交块只做均摊 O(1) 追加，不再中途整本切档。 */
        preferCompact: Boolean = false,
    ) {
        val oldLength = mStream.length
val preserve = preserveLayout ?: isPreserveLayoutEnabled()
        mPreserveLayout = preserve
        mStream = if (mSourceKind == ReaderSourceKind.TEXT && !isTranslated) {
            // 汉字原文先不翻译：流里保留汉字本身，只统一换行，不把英文/符号转成点位。
            BrailleFileDecoder.toPlainReadingStream(brailleText)
        } else {
            BrailleFileDecoder.toReadingStream(brailleText, preserve)
        }
        mIsTranslated = isTranslated
        mCellSpans = cellSpans
        // 流换了内容，真实段落索引作废，下次跳段时重新扫。
        mParagraphIndex = null
        // 原文流每字占 1 格，翻译后每字约占 2.5 格：切换时按屏幕实测值重算一行几格。
        applyMeasuredScreenMetrics()
        // 超大盲文文件（几十兆的 brf/bdo）也走紧凑流，String 版会直接吃掉几百兆。
        // 必须等 mCellSpans 落位后再切：切档要连逐格源下标一起换。
        compactStreamIfHuge()
        if (preferCompact && mStream !is BrailleCellStream) compactCurrentStream()
        // 换一本新内容：上一本的到头播报标记复位，别压住新书真正的文末播报。
        mAnnouncedEnd = false
        // 每进一次流记一条：同一本书若出现两条以上，说明真的重复解码/翻译了。
        // 续读时按保存的内容锚点把旧偏移校回当前重排流里的同一个字：
        // 排版宽度变了会让数值偏移差几个字，但非空盲文内容顺序不变，锚点能找到。
        val effectiveTarget = targetOffset?.let { saved ->
            val anchor = savedProgressAnchor()
            val resolved = resolveProgressOffset(mStream, saved, anchor)
            if (resolved != saved) {
                Log.i(BrailleReaderActivity.LOG_TAG,
                    "progress re-anchor: saved=$saved resolved=$resolved len=${mStream.length}")
            }
            resolved
        }
        Log.d(BrailleReaderActivity.LOG_TAG, "stream set: len=${mStream.length} translated=$isTranslated " +
            "reset=$resetPosition target=$targetOffset effective=$effectiveTarget")
        // 记录最近打开（书架「最近」列表数据源），解码/翻译成功才算真正打开。
        // 扫描件的正文落在临时 txt 上，但书架身份是原 PDF：只更新原书那条，不再新增临时书。
        val shelfUri = mProgressKeyUri ?: uri.toString()
        // 外部打开、尚未确认保存的暂存书不进书架；退出时点「保存」才由阅读器写入长期副本。
        if (!mPendingExternalSave) {
            BookshelfActivity.recordRecent(this, shelfUri,
                name ?: uri.lastPathSegment ?: "file")
        }
        mRawScreenHistory.clear()
        if (effectiveTarget != null) {
            mOffset = effectiveTarget.coerceIn(0, maxOffset())
        } else if (resetPosition) {
            mOffset = 0
        } else if (oldLength > 0) {
            // 屏幕尺寸、点显器方数或原文/译文流切换后按位置比例还原，保持阅读进度。
            // 用 Long 计算：百万字长文的偏移乘积会超过 Int.MAX_VALUE，溢出会被夹成 0。
            mOffset = ((mOffset.toLong() * mStream.length) / oldLength)
                .toInt().coerceIn(0, maxOffset())
        }
        // 首屏内容已落地（或原文已铺好）：撤掉「正在打开」常驻状态；翻译链路随后会换成自己的状态。
        setReaderStatus("")
        // 续读传了 targetOffset，或原地换流（翻译/重排，resetPosition=false）时保留精确位置，
        // 不能吸附到手机版面页首；只有打开新文件、重置位置时才吸附到页首。
        rebuildPageOffsets(keepPosition = effectiveTarget != null || !resetPosition)
        // 续读就是把 mOffset 落回上次停的那一方：点显器从这一方起推，屏上行滑块
        // 也停在这一行。点显器与屏幕首字对齐（viewportAtOffset），定位光标续读时
        // 该格就是新一屏的第一方。不再额外播报「已回到上次位置」，位置本身就在屏上。
        showPage(viewportAtOffset = effectiveTarget != null)
        if (notifyLoaded) {
            notifyUser(getString(R.string.braille_reader_loaded, totalUnits()), Toast.LENGTH_SHORT)
        }
    }

    /**
     * 拒绝明确不支持的格式，避免用户打开 Word/PDF 等得到一堆乱码却以为是 bug。
     * 未列出的后缀（含无后缀）一律放行，按文本尝试解码。
     */
internal fun BrailleReaderActivity.checkSupportedFormat(name: String?) {
        val ext = name?.substringAfterLast('.', "")?.lowercase() ?: return
        if (ext in BrailleReaderActivity.UNSUPPORTED_EXT) {
            throw IllegalStateException(
                getString(R.string.braille_reader_unsupported_format, ext))
        }
    }

    /**
     * 顶部标题用的书名：去掉已知电子书后缀，其余原样保留。
     *
     * 只认 [OpenWithFormats.SUPPORTED_EXT] 里的后缀，避免把「第 1.2 章」这种
     * 文件名里的点误当成扩展名。无后缀、未知后缀都不动。
     */
internal fun readerBookTitle(name: String?): String {
        val full = name?.trim().orEmpty()
        if (full.isEmpty()) return full
        val ext = full.substringAfterLast('.', "").lowercase()
        if (ext !in OpenWithFormats.SUPPORTED_EXT) return full
        val stem = full.dropLast(ext.length + 1).trim()
        return stem.ifEmpty { full }
    }

    /** 把书名同时写到任务标题与平台 ActionBar：后者不保证跟随 setTitle 刷新。 */
internal fun BrailleReaderActivity.setReaderTitle(title: String) {
    setTitle(title)
    actionBar?.title = title
}

/** 取文件显示名（用于按后缀判断格式）；查询失败时回落到 URI 末段。 */
internal fun BrailleReaderActivity.displayNameOf(uri: Uri): String? {
    try {
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst()) {
                    return cursor.getString(idx)
                }
            }
        } catch (e: Exception) {
            // 部分 provider 不支持查询，回落到 URI 末段
        }
        return uri.lastPathSegment
    }

/**
 * 这个 uri 是不是图片：先看后缀（书架存的 FileProvider uri 带 .jpg/.png），
 * 再问 provider 的 MIME（相册给的 uri 末段常常只是数字）。
 */
private fun BrailleReaderActivity.looksLikeImage(uri: Uri): Boolean {
    if (OpenWithFormats.isImage(OpenWithFormats.extOfUri(uri.toString()))) return true
    // provider 不认这个 uri（权限被收回等）时按「不是图片」处理，让后面的失败提示照常走。
    val mime = runCatching { contentResolver.getType(uri) }.getOrNull()
    return mime?.startsWith("image/") == true
}

/** 图片转「拍照识字」：阅读器读不了位图，留在这里只会解出乱码。 */
private fun BrailleReaderActivity.loadImageOcr(uri: Uri) {
    val name = displayNameOf(uri)
    val cache = imageTextCache(uri)
    val cached = if (cache.isFile) runCatching { cache.readText() }.getOrNull() else null
    if (!cached.isNullOrBlank()) {
        // 认过一次的图不再重认：一张 2000 px 的图要一两秒，重开一次就等一次不合理。
        showImageText(uri, name, cached)
        return
    }
    // 图片进来时先明确说一句，用户才知道这一两秒在干什么；读屏走 announce，无读屏才 Toast。
    notifyUser(R.string.ocr_working, Toast.LENGTH_SHORT)
    Thread {
        val text = try {
            val bitmap = decodeImage(uri)
            val result = try {
                val engine = OcrEngine(applicationContext)
                try {
                    engine.run(bitmap)
                } finally {
                    engine.close()
                }
            } finally {
                bitmap.recycle()
            }
            OcrReaderText.of(result).also { recognized ->
                if (recognized.isNotBlank()) {
                    OcrCacheStore.writeText(applicationContext, cache, recognized)
                }
            }
        } catch (e: Exception) {
            Log.w(BrailleReaderActivity.LOG_TAG, "图片识字失败 uri=$uri", e)
            null
        }
        runOnUiThread {
            if (!isFinishing) {
                if (text.isNullOrBlank()) {
                    notifyUser(R.string.ocr_empty, Toast.LENGTH_LONG)
                } else {
                    showImageText(uri, name, text)
                }
            }
        }
    }.start()
}

/** 把识别到的文字接到阅读器正文流上；同样先读原文，不自动翻译。 */
private fun BrailleReaderActivity.showImageText(uri: Uri, name: String?, text: String) {
    mFileUri = uri
    mFileName = name
    mDocumentLayout = null
    readerBookTitle(name).takeIf { it.isNotEmpty() }?.let { setReaderTitle(it) }
    showSourceText(text, name, uri, resetPosition = true)
}

/** 识别结果的缓存：同一张图（同一 uri）只认一次。 */
private fun BrailleReaderActivity.imageTextCache(uri: Uri): File =
    OcrCacheStore.imageFile(applicationContext, uri.toString())

/**
 * 图片型文档（epub/docx/pptx/odt）提取不到文字时的兜底：逐张识别图里的字。
 * 结果按 uri 缓存——一本图册认一次要几十秒，重开时不该再等一遍。
 *
 * 识别期间在阅读页弹出进度弹窗（当前第 i / 共 N 张），带「取消」按钮：
 * 取消置 [BrailleReaderActivity.mEmbeddedOcrCancelled] 并中断加载线程，
 * [EmbeddedImageOcr.run] 在当前这一张结束后停下，加载线程抛 [EmbeddedOcrCancelledException]
 * 交给 loadBytes 静默收尾（不落缓存、不弹打开失败）。
 */
private fun BrailleReaderActivity.embeddedImageText(
    bytes: ByteArray,
    name: String?,
    uri: Uri,
): String? {
    if (!EmbeddedImageOcr.supports(name)) return null
    val cache = OcrCacheStore.docFile(applicationContext, uri.toString())
    if (cache.isFile) {
        runCatching { cache.readText() }.getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
    }
    mEmbeddedOcrCancelled = false
    val title = getString(R.string.reader_ocr_progress_title)
    val working = getString(R.string.ocr_working)
    val cancelLabel = getString(R.string.ocr_cancel)
    runOnUiThread {
        if (!mEmbeddedOcrCancelled && !isFinishing && !isDestroyed) {
            readerDialog = ReaderDialog.OcrProgress(title, working, cancelLabel)
        }
    }
    val worker = Thread.currentThread()
    mEmbeddedOcrThread = worker
    val text = try {
        EmbeddedImageOcr.run(
            this,
            bytes,
            onProgress = { message ->
                runOnUiThread {
                    if (mEmbeddedOcrCancelled || isFinishing || isDestroyed) return@runOnUiThread
                    announce(message)
                    val current = readerDialog
                    if (current is ReaderDialog.OcrProgress) {
                        readerDialog = current.copy(message = message)
                    }
                }
            },
            isCancelled = { mEmbeddedOcrCancelled || isFinishing || isDestroyed },
        )
    } finally {
        if (mEmbeddedOcrThread === worker) mEmbeddedOcrThread = null
        runOnUiThread {
            if (readerDialog is ReaderDialog.OcrProgress) readerDialog = null
        }
    }
    if (mEmbeddedOcrCancelled || worker.isInterrupted) {
        throw EmbeddedOcrCancelledException()
    }
    if (text == null) return null
    // 空白结果不落缓存：避免空缓存把这张图永久标记为「已认过、无文字」。
    if (OcrCacheStore.shouldCacheText(text)) {
        OcrCacheStore.writeText(applicationContext, cache, text)
    }
    return text
}

/** 内嵌图 OCR 进度弹窗上点「取消」：置标记、关闭弹窗、中断加载线程并播报。 */
internal fun BrailleReaderActivity.cancelEmbeddedOcr() {
    if (readerDialog !is ReaderDialog.OcrProgress) return
    mEmbeddedOcrCancelled = true
    readerDialog = null
    mEmbeddedOcrThread?.interrupt()
    announce(getString(R.string.ocr_cancelled))
}

/** 内嵌图 OCR 被用户取消：加载层静默结束，不当成打开失败。 */
private class EmbeddedOcrCancelledException : Exception("用户取消图片识别")

/** 解码到最长边 2000：原图 4000 像素级只会白烧内存，识别精度靠的是有效像素密度。 */
private fun BrailleReaderActivity.decodeImage(uri: Uri): android.graphics.Bitmap {
    val source = android.graphics.ImageDecoder.createSource(contentResolver, uri)
    return android.graphics.ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        decoder.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
        val width = info.size.width
        val height = info.size.height
        val longest = maxOf(width, height)
        if (longest > IMAGE_MAX_SIDE) {
            val scale = IMAGE_MAX_SIDE.toFloat() / longest
            decoder.setTargetSize((width * scale).toInt(), (height * scale).toInt())
        }
    }
}

/** 查 provider 登记的文件大小；查不到/无此列/负值时返回 null，交给读取循环兜底。 */
private fun BrailleReaderActivity.queryDeclaredSize(uri: Uri): Long? {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (idx < 0 || !cursor.moveToFirst()) return null
                val size = cursor.getLong(idx)
                if (size < 0) null else size
            }
        } catch (e: Exception) {
            null
        }
    }

@Suppress("ThrowsCount")
internal fun BrailleReaderActivity.readAllBytes(uri: Uri): ByteArray {
        // 先按 provider 给出的文件大小预判超限：query 可能返回 null/无列/负值，一律安全忽略。
        val declaredSize = queryDeclaredSize(uri)
        if (declaredSize != null && declaredSize > MAX_FILE_BYTES) {
            throw IllegalStateException(getString(R.string.braille_reader_err_too_large))
        }
        contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0L
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                total += n
                // 读取循环累计超限同样立即抛出，避免继续读入/拷贝撑爆堆。
                if (total > MAX_FILE_BYTES) {
                    throw IllegalStateException(getString(R.string.braille_reader_err_too_large))
                }
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
        throw IllegalStateException("cannot open $uri")
    }

    /** 翻译流的段落结构已固定，与屏幕尺寸无关：只需按新阅读单元重建页表。 */
internal fun BrailleReaderActivity.reloadKeepingPosition() {
        val uri = mFileUri ?: return
        if (mIsTranslated) {
            rebuildPageOffsets(keepPosition = true)
            showPage()
            return
        }
        try {
            loadBytes(uri, resetPosition = false)
        } catch (e: Exception) {
            // 重读失败保留原有内容
        }
    }

