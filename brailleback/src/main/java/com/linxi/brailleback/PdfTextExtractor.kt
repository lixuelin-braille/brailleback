/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * PDF 文字层提取：把 PDF 里的文字对象按阅读顺序取出来，交给后面的
 * 「明眼文字 → 盲文」翻译链路，和 txt/EPUB 完全同一条路。
 *
 * 只做文字层，不做 OCR：扫描件（整页是图片、没有文字对象）取不出字，
 * 这里明确报「没有文字层」，用户据此去换来源，而不是拿到一堆乱码。
 *
 * 为什么单独一个 object：pdfbox-android 依赖 Android 资源加载器，
 * 而 EbookTextExtractor 刻意保持纯 Kotlin（JVM 单测能跑），两者不能混在一起。
 */

package com.linxi.brailleback

import android.content.Context
import android.util.Log
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper

object PdfTextExtractor {

    /** 页面数上限：再长也不是拿来读的书，先挡在门外省得卡半天。 */
    private const val MAX_PAGES = 3000


    sealed interface Result {
        data class Success(val text: String) : Result
        /**
         * 混合型 PDF：一部分页有可用文字层（[pageTexts]，已按页清洗），
         * 另一部分页没有/文字极少（[ocrPages]，0 起页号），需要这些页单独走 OCR。
         */
        data class Mixed(
            val pageTexts: Map<Int, String>,
            val ocrPages: List<Int>,
            val pageCount: Int,
        ) : Result
        sealed interface Failure : Result {
            /** 不是有效 PDF，或解析中途出错。 */
            data object NotPdf : Failure
            /** 有打开密码，取不出内容。 */
            data object Encrypted : Failure
            /** 能打开但一页都没取到字：扫描件。 */
            data object NoTextLayer : Failure
            /** 页数超上限。 */
            data object TooManyPages : Failure
        }
    }

    fun supports(fileName: String?): Boolean =
        fileName?.substringAfterLast('.', "")?.lowercase() == "pdf"

    /**
     * 取 PDF 的文字层。
     *
     * @param context 只用于初始化 pdfbox 的资源加载器（CMap 等），传 null 也能跑，
     *   但遇到用 CID 字体的中文 PDF 可能取不出字，实际调用一律传 Activity。
     */
    fun extract(bytes: ByteArray, context: Context? = null): Result {
        if (bytes.isEmpty()) return Result.Failure.NotPdf
        return try {
            context?.let { PDFBoxResourceLoader.init(it.applicationContext) }
            PDDocument.load(bytes).use { document ->
                if (document.numberOfPages > MAX_PAGES) {
                    return Result.Failure.TooManyPages
                }
                // sortByPosition 按页面坐标重排，中文 PDF 的表格/双栏不至于串行。
                val marker = PdfPageLayerPolicy.PAGE_MARKER
                val stripper = PDFTextStripper().apply {
                    sortByPosition = true
                    // 页与页之间留一个空行：页边就是版面边界，段落重建到此为止。
                    lineSeparator = "\n"
                    // 不要 pdfbox 自己判段：它按行距猜出来的段边界和中文排版对不上，
                    // 还会在段间插空行，把本来接着的正文切成碎片。段落由 PdfParagraphs 重建。
                    paragraphStart = ""
                    paragraphEnd = ""
                    // 每页开头插标记，一次 getText 就能按页切开做文字层判定。
                    pageStart = marker
                    pageEnd = "\n"
                }
                val raw = stripper.getText(document)
                val pageCount = document.numberOfPages
                val hasContents = (0 until pageCount).map { document.getPage(it).hasContents() }
                val contentPageCount = hasContents.count { it }
                val chunks = PdfPageLayerPolicy.splitMarkedPages(raw, marker, contentPageCount)
                val pageRaws = chunks?.let {
                    PdfPageLayerPolicy.expandContentPages(it, hasContents)
                }
                if (pageRaws == null) {
                    return textResult(clean(raw.replace(marker, "")), pageCount)
                }
                val plan = PdfPageLayerPolicy.classify(pageRaws)
                when {
                    plan.textPages.isEmpty() -> Result.Failure.NoTextLayer
                    plan.ocrPages.isEmpty() ->
                        textResult(clean(raw.replace(marker, "")), pageCount)
                    else -> {
                        val textPages = LinkedHashMap<Int, String>()
                        plan.textPages.forEach { (index, pageRaw) ->
                            val pageText = clean(pageRaw)
                            if (pageText.isNotBlank()) textPages[index] = pageText
                        }
                        if (textPages.isEmpty()) {
                            Result.Failure.NoTextLayer
                        } else {
                            Log.i(
                                BrailleReaderActivity.LOG_TAG,
                                "pdf mixed pages=$pageCount textPages=${textPages.size} " +
                                    "ocrPages=${plan.ocrPages.size}",
                            )
                            Result.Mixed(textPages, plan.ocrPages, pageCount)
                        }
                    }
                }
            }
        } catch (e: InvalidPasswordException) {
            Result.Failure.Encrypted
        } catch (e: Exception) {
            Result.Failure.NotPdf
        }
    }

    private fun textResult(cleaned: String, pageCount: Int): Result {
        if (cleaned.isBlank()) return Result.Failure.NoTextLayer
        // 段落数是这条链路的验收指标：硬换行拼回去了，段数应明显少于版面行数。
        Log.i(
            BrailleReaderActivity.LOG_TAG,
            "pdf pages=$pageCount chars=${cleaned.length} " +
                "paragraphs=${cleaned.lines().count { it.isNotBlank() }}"
        )
        return Result.Success(cleaned)
    }

    /**
     * 去掉 PDF 抽取特有的脏东西：行尾多余空格、连续三个以上的空行压成一行空行、
     * 行首行尾的孤立控制字符。正文的相对缩进保留——那是分段的信号。
     */
    internal fun clean(text: String): String {
        val out = StringBuilder(text.length)
        var blankRun = 0
        for (raw in text.split('\n')) {
            val line = raw.trimEnd().filterNot { it == '\u0000' || it == '\u000C' }
            if (line.isBlank()) {
                blankRun++
                // 连续空行最多留一行：PDF 的分页、页眉留白会连出好几行空行。
                if (blankRun == 1) out.append('\n')
                continue
            }
            blankRun = 0
            out.append(line).append('\n')
        }
        // 版面硬换行拼回段落：一段一行，段间一个空行，翻译链路按行分段就对了。
        return PdfParagraphs.rebuild(out.toString())
    }
}

