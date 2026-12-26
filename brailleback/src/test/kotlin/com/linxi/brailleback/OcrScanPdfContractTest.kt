/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * OCR 与扫描 PDF 四项改进的源码约定回归：防止日后重构时把关键接线改丢。
 */

package com.linxi.brailleback

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrScanPdfContractTest {

    private fun projectFile(path: String): File {
        val candidates = listOf(File(path), File("..", path), File("../..", path))
        return candidates.firstOrNull { it.isFile }
            ?: error("找不到项目文件：$path")
    }

    private fun text(path: String): String = projectFile(path).readText()

    private val base = "brailleback/src/main/java/com/linxi/brailleback/"

    @Test
    fun mixedPdfSeedsTextPagesAndContinuesSequentialOpen() {
        val loader = text(base + "ReaderFileLoader.kt")
        assertTrue(loader.contains("PdfOcrExtractor.seedTextPages(applicationContext, uri, extracted.pageTexts)"))
        val activity = text(base + "ocr/PdfOcrActivity.kt")
        assertTrue(activity.contains("pageStarts = joined.pageStarts"))
    }

    @Test
    fun pdfOcrUsesPersistentCacheAndScanPreprocessing() {
        val extractor = text(base + "ocr/PdfOcrExtractor.kt")
        assertTrue(extractor.contains("OcrCacheStore.pdfDir(context, uri.toString())"))
        assertTrue(extractor.contains("engine.run(bitmap, scanMode = true)"))
        val engine = text(base + "ocr/OcrEngine.kt")
        assertTrue(engine.contains("OcrPreprocess.enhanceScan(frame)"))
    }

    @Test
    fun scannedFeedPersistsTranslationsUnderPdfUri() {
        val feed = text(base + "ReaderPdfFeed.kt")
        assertTrue(feed.contains("mTranslationCacheUri = source"))
        assertTrue(feed.contains("ReaderTranslationCache.append("))
        assertTrue(feed.contains("shiftCells(deltaCells, base)"))
        assertTrue(feed.contains("ReaderTranslationCache.markScannedPrefix("))
        val translation = text(base + "ScannedTranslation.kt")
        assertTrue(translation.contains("readScannedPrefix"))
        assertTrue(translation.contains("markScannedPrefix"))
    }

    @Test
    fun sourceTextReaderContinuesPdfOcrInBackground() {
        val loader = text(base + "ReaderFileLoader.kt")
        assertTrue(loader.contains("enablePdfFeedAuto()"))
        val feed = text(base + "ReaderPdfFeed.kt")
        assertTrue(feed.contains("appendPlainTextStream(delta)"))
        assertTrue(feed.contains("appendSourceText(delta)"))
        assertTrue(feed.contains("mPdfFeedBusy || mPdfFeedTranslating || mTranslating"))
        assertTrue(!feed.contains("|| !mIsTranslated"))
    }

    @Test
    fun ocrKeepsLongLineNaturalWidth() {
        val models = text(base + "ocr/OcrModels.kt")
        assertTrue(models.contains("const val REC_MAX_WIDTH = 640"))
    }

    @Test
    fun previouslyReadScannedPdfOpensDirectlyAndOnlyNewBookShowsOcrPage() {
        val loader = text(base + "ReaderFileLoader.kt")
        assertTrue(loader.contains("cachedScannedPdf(e.uri)"))
        assertTrue(loader.contains("perBookOffsetKey(uri.toString())"))
        assertTrue(loader.contains("attachCachedPdfFeed("))
        assertTrue(loader.contains("PdfOcrActivity::class.java"))
        val extractor = text(base + "ocr/PdfOcrExtractor.kt")
        assertTrue(extractor.contains("fun cachedPrefix()"))
        val feed = text(base + "ReaderPdfFeed.kt")
        assertTrue(feed.contains("fun BrailleReaderActivity.attachCachedPdfFeed"))
        assertTrue(feed.contains("enablePdfFeedAuto()"))
    }

    @Test
    fun readerInputDialogsFocusFieldDirectlyAndKeepButtonsNext() {
        val dialogs = text(base + "compose/ReaderDialogs.kt")
        assertTrue(dialogs.contains("LocalSoftwareKeyboardController"))
        assertTrue(dialogs.contains("focusRequester.requestFocus()"))
        assertTrue(dialogs.contains("keyboard?.show()"))
        assertTrue(dialogs.contains("clearAndSetSemantics"))
        assertTrue(Regex("ReaderInputDialog\\(").findAll(dialogs).count() >= 6)
    }

    @Test
    fun scannedPdfPageSliderAndGotoShareOriginalPdfPages() {
        val navigator = text(base + "ReaderPageNavigator.kt")
        assertTrue(navigator.contains("currentPdfPageNumber() - 1"))
        assertTrue(navigator.contains("pdfTotalPages()"))
        val activity = text(base + "BrailleReaderActivity.kt")
        assertTrue(activity.contains("onPageScrubberSeek"))
        val jump = text(base + "ReaderPdfPageJump.kt")
        assertTrue(jump.contains("fun BrailleReaderActivity.onPageScrubberSeek"))
        assertTrue(jump.contains("fun BrailleReaderActivity.pdfTotalPages"))
        val bookmarks = text(base + "ReaderBookmarks.kt")
        assertTrue(bookmarks.contains("pdf_page_out_of_range"))
    }
}