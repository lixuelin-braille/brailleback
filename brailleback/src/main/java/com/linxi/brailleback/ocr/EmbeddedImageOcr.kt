/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 图片型文档的兜底识别：epub / docx / pptx / odt 里几乎没有文字，正文就是一张张图。
 *
 * 口径：
 * - 只在这类文档「提取不到文字」时才走这里（正常有字文档不烧 OCR）；
 * - 按 zip 条目顺序取图，跳过 8 KB 以下的小图标/装饰图，最多 40 张；
 * - 每张图先报「识别中 第 i / 共 N 张」，识别失败不影响其余张；
 * - 输出带「第 i 张」页码行，页序与原文档大致对应（epub 的阅读顺序要解 opf，
 *   这里不猜，按 zip 内顺序给，够用户读通、也便于和原文核对）。
 */

package com.linxi.brailleback.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.util.zip.ZipInputStream

internal object EmbeddedImageOcr {

    /** 最多识别这么多张：再多就是一本图册，等一页页跑不如先读前几页。 */
    private const val MAX_IMAGES = 40

    /** 小图标、分隔线、装饰图：8 KB 以下基本没有可读文字。 */
    private const val MIN_IMAGE_BYTES = 8_000

    /** 解码长边：与拍照识字页一致。 */
    private const val MAX_SIDE = 2000

    private val ZIP_CONTAINERS = setOf("epub", "docx", "docm", "pptx", "ppsx", "odt", "fodt")

    private val IMAGE_EXT = setOf(
        "jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif",
    )

    /** 这个后缀是不是「zip 装图片」的文档。 */
    fun supports(name: String?): Boolean = extensionOf(name) in ZIP_CONTAINERS

    /**
     * 取出文档里的图片逐张识别，拼成带页码行的文本；没有图或全认不出返回 null。
     *
     * [onProgress] 在识别线程上调用，调用方自己切主线程播报。
     * [isCancelled] 取消标记：返回 true 时停在当前张，不再往后认；线程被中断也同样收尾。
     * 编号用原始图片下标：跳过空白/解码失败的图不重排序号，保留原序号便于和原文核对。
     */
    fun run(
        context: Context,
        bytes: ByteArray,
        onProgress: (String) -> Unit,
        isCancelled: () -> Boolean = { false },
    ): String? {
        val images = collectImages(bytes)
        if (images.isEmpty()) return null
        val engine = OcrEngine(context.applicationContext)
        return try {
            val entries = ArrayList<Pair<Int, String>>()
            for ((index, image) in images.withIndex()) {
                if (isCancelled() || Thread.currentThread().isInterrupted) break
                onProgress("识别中 第 ${index + 1} / ${images.size} 张")
                val bitmap = runCatching { decode(image) }.getOrNull()
                if (bitmap != null) {
                    val text = try {
                        OcrReaderText.of(engine.run(bitmap))
                    } finally {
                        bitmap.recycle()
                    }
                    entries += index to formatEntry(index, text)
                }
            }
            entries.joinToString("\n\n").ifBlank { null }
        } finally {
            engine.close()
        }
    }

    /** 单张条目排版：无文字的张保留原序号并注明，不编造内容。 */
    internal fun formatEntry(index: Int, text: String): String {
        val label = "第 ${index + 1} 张"
        return if (text.isBlank()) "$label（未识别到文字）" else "$label\n$text"
    }

    /** zip 里的图片字节，按条目顺序；超过 [MAX_IMAGES] 就不再收。 */
    private fun collectImages(bytes: ByteArray): List<ByteArray> {
        val images = ArrayList<ByteArray>()
        val stream = runCatching { ZipInputStream(ByteArrayInputStream(bytes)) }.getOrNull()
            ?: return emptyList()
        stream.use { zip ->
            var entry = runCatching { zip.nextEntry }.getOrNull()
            while (entry != null && images.size < MAX_IMAGES) {
                imageBytes(zip, entry.name)?.let { images += it }
                entry = runCatching { zip.nextEntry }.getOrNull()
            }
        }
        return images
    }

    /** 单个条目：不是图片、读不出、或小于阈值都返回 null（跳过这一张）。 */
    private fun imageBytes(zip: ZipInputStream, entryName: String): ByteArray? {
        val ext = entryName.substringAfterLast('.', "").lowercase()
        if (ext !in IMAGE_EXT) return null
        val data = runCatching { zip.readBytes() }.getOrNull() ?: return null
        return data.takeIf { it.size >= MIN_IMAGE_BYTES }
    }

    private fun decode(bytes: ByteArray): Bitmap {
        val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val width = info.size.width
            val height = info.size.height
            val longest = maxOf(width, height)
            if (longest > MAX_SIDE) {
                val scale = MAX_SIDE.toFloat() / longest
                decoder.setTargetSize((width * scale).toInt(), (height * scale).toInt())
            }
        }
    }

    private fun extensionOf(name: String?): String {
        val base = name?.trim()?.substringAfterLast('/')?.substringAfterLast('\\') ?: return ""
        val dot = base.lastIndexOf('.')
        if (dot <= 0 || dot == base.length - 1) return ""
        return base.substring(dot + 1).lowercase()
    }
}
