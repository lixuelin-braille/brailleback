/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 批量翻译：把一整本**未翻译的明文**翻成盲文阅读流（纯 JVM，翻译器用函数注入）。
 *
 * 为什么批量要自己翻一遍：阅读器的翻译是「边翻边上屏」，绑在 Activity 的字段上
 * （进度、取消、成块推送），批量在后台线程里跑，拿不到那些状态。这里只保留翻译的
 * 结果口径，与阅读器逐段翻译完全一致：
 * - 按 `\n` 切段，空段照样留一个换行（阅读流里的段落边界必须在）；
 * - 每段 `translate(paragraph, -1, false)`，失败重试若干次，还失败就停在这一段；
 * - 点位用 `BrailleFileDecoder.cellsToUnicodeText` 转，与阅读器同一套映射。
 *
 * 不写阅读缓存：缓存的每一格还要回挂源字符下标，那个映射只有翻译器给的
 * `brailleToTextPositions` 才做得对；批量这边拿不到可靠映射时宁可不写，
 * 免得用户在阅读器里打开这本书看到位置全乱的点位。
 */

package com.linxi.brailleback.batch

import com.linxi.brailleback.BrailleFileDecoder

/** 翻译结果：[stream] 是盲文阅读流，[failedAtParagraph] 为 0 表示整本翻完。 */
internal data class BatchTranslated(
    val stream: String,
    val paragraphs: Int,
    val failedAtParagraph: Int = 0,
) {
    val ok: Boolean get() = failedAtParagraph == 0
}

internal object BatchTranslator {

    /**
     * 逐段翻译整本明文。
     *
     * [translate] 是 `translator.translate(para, -1, false)?.cells` 的包装；
     * [cancelled] 每次取段前问一次，用户点停止就保留已翻的部分往下走（不抛异常）。
     * [retries] 是失败重试次数（含首次），与阅读器的 `TRANSLATE_ATTEMPTS` 同量级。
     */
    fun translate(
        text: String,
        translate: (String) -> ByteArray?,
        cancelled: () -> Boolean = { false },
        retries: Int = 2,
    ): BatchTranslated {
        val out = StringBuilder(text.length)
        var index = 0
        var failedAt = 0
        var lineStart = 0
        var running = true
        // 逐行扫描，不 split：百万字的书 split 一次要多建上万个 String。
        while (lineStart <= text.length && running) {
            running = !cancelled()
            val lineEnd = text.indexOf('\n', lineStart).let { if (it < 0) text.length else it }
            val paragraph = text.substring(lineStart, lineEnd)
            lineStart = lineEnd + 1
            when {
                !running -> Unit
                paragraph.isBlank() -> out.append('\n')
                else -> {
                    index++
                    val cells = translateWithRetry(paragraph, translate, retries)
                    if (cells == null) {
                        failedAt = index
                        running = false
                    } else {
                        out.append(BrailleFileDecoder.cellsToUnicodeText(cells)).append('\n')
                    }
                }
            }
        }
        return BatchTranslated(out.toString(), index, failedAt)
    }

    /** 一段最多试 [retries] 次：翻译服务偶发返回空，重试一次往往就好了。 */
    private fun translateWithRetry(
        paragraph: String,
        translate: (String) -> ByteArray?,
        retries: Int,
    ): ByteArray? {
        var cells = translate(paragraph)
        var attempt = 1
        while (cells == null && attempt < retries) {
            cells = translate(paragraph)
            attempt++
        }
        return cells
    }
}
