/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * PDF 逐页文字层判定：纯 Kotlin，不依赖 pdfbox/Android，方便 JVM 单测。
 *
 * 扫描件里常混着几页真正的文字页（封面、版权页、目录），反过来文字版 PDF 也常
 * 夹一两页扫描图或空白页。按页统计可见字符：不到 [MIN_TEXT_CHARS] 就当作「这一页
 * 没有可用文字层」，交给 OCR 补齐；其余页直接复用文字层。
 */

package com.linxi.brailleback

internal object PdfPageLayerPolicy {

    /** 每页至少要有这么多个非空白字符才认为文字层可用（页码/页眉通常只有几个字）。 */
    const val MIN_TEXT_CHARS = 20

    /** 逐页提取时插在每页开头的私有区标记，正文中几乎不可能出现。 */
    const val PAGE_MARKER = "\uE000LX_PAGE_BREAK\uE001"

    data class Plan(
        val textPages: Map<Int, String>,
        val ocrPages: List<Int>,
        val pageCount: Int,
    ) {
        val hasText: Boolean get() = textPages.isNotEmpty()
        val isMixed: Boolean get() = textPages.isNotEmpty() && ocrPages.isNotEmpty()
    }

    fun visibleChars(text: String): Int =
        text.count { !it.isWhitespace() && it != '\u0000' && it != '\u000C' }

    fun needsOcr(pageText: String): Boolean = visibleChars(pageText) < MIN_TEXT_CHARS

    fun classify(pageTexts: List<String>): Plan {
        val textPages = LinkedHashMap<Int, String>()
        val ocrPages = ArrayList<Int>()
        pageTexts.forEachIndexed { index, raw ->
            if (needsOcr(raw)) ocrPages += index else textPages[index] = raw
        }
        return Plan(textPages, ocrPages, pageTexts.size)
    }

    /**
     * 按页标记切分 PDFBox 一次取出的整本原文；页数对不上返回 null，
     * 调用方退回整本处理，避免错位。
     */
    fun splitMarkedPages(raw: String, marker: String, expectedPages: Int): List<String>? {
        if (expectedPages <= 0) return emptyList()
        val parts = raw.split(marker)
        val pages = when {
            parts.size == expectedPages -> parts
            parts.size == expectedPages + 1 && parts.first().isEmpty() -> parts.drop(1)
            else -> return null
        }
        return pages
    }

    /**
     * PDFBox 只对 hasContents() 的页写出页标记；把切开的文本按 hasContents
     * 序列放回每一位，无内容的空白页补空串，保证下标与原 PDF 页号一致。
     */
    fun expandContentPages(chunks: List<String>, hasContents: List<Boolean>): List<String>? {
        if (chunks.size != hasContents.count { it }) return null
        val out = ArrayList<String>(hasContents.size)
        var index = 0
        for (has in hasContents) {
            out += if (has) chunks[index++] else ""
        }
        return out
    }
}
