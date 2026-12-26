/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 扫描版 PDF 的逐页识别：PdfRenderer 渲染一页 → OcrEngine 识别 → 文本落缓存。
 *
 * 口径：
 * - 一次只开一页位图，识别完立刻 recycle；600 页的书不能按页堆内存。
 * - 每页结果写 cacheDir/pdf-ocr/<uri 摘要>/pNNNN.txt，第二次翻回同一页不再重算；
 * - 渲染宽度按 1600 px 算（A4 595pt 约 2.7 倍）：小五号字约 20px，落在 small 档
 *   的最佳区间；再大只会更慢。
 * - 不猜版面：每页文本按视觉行给，页与页之间空一行，页序与 PDF 页一致。
 */

package com.linxi.brailleback.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import java.io.Closeable
import java.io.File
import java.io.IOException

internal class PdfOcrExtractor(
    private val context: Context,
    val uri: Uri,
) : Closeable {

    private val descriptor: android.os.ParcelFileDescriptor
    private val renderer: PdfRenderer

    init {
        descriptor = context.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IOException("打不开 PDF：$uri")
        renderer = PdfRenderer(descriptor)
        // 第一次访问时把旧 cacheDir 里的识别结果迁到持久目录，免得升级后整本重认。
        runCatching { cacheRoot() }
    }

    val pageCount: Int get() = renderer.pageCount

    /** 渲染一页到长边约 [RENDER_WIDTH] 的软件位图；调用方负责 recycle。 */
    fun render(pageIndex: Int): Bitmap {
        val page = renderer.openPage(pageIndex)
        try {
            val scale = RENDER_WIDTH.toFloat() / page.width
            val width = RENDER_WIDTH
            val height = (page.height * scale).toInt().coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            // PDF 页默认透明底，不铺白会识别出黑底白字的反相图。
            bitmap.eraseColor(Color.WHITE)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            return bitmap
        } finally {
            page.close()
        }
    }

    /**
     * 取第 [pageIndex] 页（0 起）的文本：先查缓存，没有再渲染 + 识别。
     *
     * [engine] 由调用方持有并复用——每次新建 ONNX 会话要 150 ms 以上，
     * 逐页新建会让整本书慢一倍。
     *
     * [force] 为 true 时先删旧缓存再重认（单页重认入口用）；空白/失败结果不落缓存，
     * 避免空缓存把该页永久跳过。
     */
    fun pageText(pageIndex: Int, engine: OcrEngine, force: Boolean = false): String {
        val cache = cacheFile(pageIndex)
        if (force && cache.isFile) runCatching { cache.delete() }
        if (cache.isFile) {
            runCatching { return cache.readText() }
        }
        val started = SystemClock.elapsedRealtime()
        val bitmap = render(pageIndex)
        val result = try {
            // 扫描页统一做灰度对比度增强 + 倾斜纠偏；双栏版面由 OcrTextLayout 处理。
            engine.run(bitmap, scanMode = true)
        } finally {
            bitmap.recycle()
        }
        // 真机测速用：渲染多少、OCR 多少、多少行，日志里能直接读出来。
        Log.i("PdfOcr", "page ${pageIndex + 1}: render ${SystemClock.elapsedRealtime() - started} ms " +
            "(含 ocr ${result.elapsedMs} ms) lines=${result.lines.size}")
        val text = OcrReaderText.of(result)
        if (OcrCacheStore.shouldCacheText(text)) {
            OcrCacheStore.writeText(context, cache, text)
        }
        return text
    }

    /** 这一页是否已认过（只查缓存，不渲染不识别）。 */
    fun isCached(pageIndex: Int): Boolean = cacheFile(pageIndex).isFile

    /** 缓存落点：同一个 uri 的同一页共用一份，换设备/清缓存才会重算。 */
    fun cacheFile(pageIndex: Int): File =
        File(cacheRoot(), PdfOcrPages.cacheName(pageIndex))

    /**
     * 已识别过的页（0 起页号 → 文本），按页号排序；只读缓存，不触发识别。
     * 整本识别中断后，存书架时用它拼出「已认过的那些页」。
     */
    fun cachedPages(): List<Pair<Int, String>> = (0 until pageCount).mapNotNull { index ->
        val file = cacheFile(index)
        if (!file.isFile) return@mapNotNull null
        runCatching { index to file.readText() }.getOrNull()
    }

    /**
     * 从第 1 页起连续已缓存的页。
     *
     * 再次打开已读扫描件时用它直接铺正文：有这一段就说明不是第一次打开，
     * 不该再让用户停在「正在识别第 X 页」；剩下的页交给后台续认。
     */
    fun cachedPrefix(): List<Pair<Int, String>> =
        PdfOcrPages.contiguousPrefix(cachedPages())

    private fun cacheRoot(): File = OcrCacheStore.pdfDir(context, uri.toString())

    override fun close() {
        // PdfRenderer.close() 只放它自己那份引用，openFileDescriptor 拿到的 fd
        // 要自己关，否则整本书翻完进程里会一直留着一个打开的 fd。
        runCatching { renderer.close() }
        runCatching { descriptor.close() }
    }

    internal companion object {
        /**
         * 把混合型 PDF 里已有文字层的页直接写进逐页缓存：
         * 之后 PdfOcrActivity 只对缺文字层的页渲染 OCR，页序与缓存链路不变。
         */
        fun seedTextPages(context: Context, uri: Uri, pages: Map<Int, String>) {
            if (pages.isEmpty()) return
            val root = runCatching { OcrCacheStore.pdfDir(context, uri.toString()) }.getOrNull()
                ?: return
            root.mkdirs()
            pages.forEach { (index, text) ->
                val file = File(root, PdfOcrPages.cacheName(index))
                runCatching { file.writeText(text) }
            }
            OcrCacheStore.enforceLimit(context, preserve = root)
        }

        /** 渲染宽度：1600 px 时 A4 页高约 2263 px，单页位图约 14 MB。 */
        const val RENDER_WIDTH = 1600
    }
}
