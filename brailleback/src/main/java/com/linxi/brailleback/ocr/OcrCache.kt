/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 识别缓存的清理：同一张图 / 同一本扫描件认过就把文字留在 cache 里，
 * 重开不再等；但认错了（拍歪了、字太小、引擎换档）就要有办法让它重认一次。
 *
 * 缓存键统一是 uri 的 hashCode 十六进制——与 ReaderFileLoader.imageTextCache、
 * embeddedImageText 与 PdfOcrExtractor.cacheRoot 保持一致，改一处要一起改。
 */

package com.linxi.brailleback.ocr

import android.content.Context
import java.io.File

internal object OcrCache {

    /** 清掉这个 uri 的全部识别缓存；返回是否真的删了东西。 */
    fun clear(context: Context, uri: String): Boolean {
        val key = Integer.toHexString(uri.hashCode())
        val ocrDir = File(context.cacheDir, "ocr")
        var removed = false
        listOf("image-$key.txt", "doc-$key.txt").forEach { name ->
            val file = File(ocrDir, name)
            if (file.isFile && file.delete()) removed = true
        }
        val pdfDir = File(context.cacheDir, "pdf-ocr/$key")
        if (pdfDir.exists() && pdfDir.deleteRecursively()) removed = true
        return removed
    }
}
