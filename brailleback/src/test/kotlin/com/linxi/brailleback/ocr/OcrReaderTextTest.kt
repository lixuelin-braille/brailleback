/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 拍照识字结果拼文本的回归：行序、空行、置信度阈值。
 */

package com.linxi.brailleback.ocr

import org.junit.Assert.assertEquals
import org.junit.Test

class OcrReaderTextTest {

    private fun line(text: String, conf: Float) =
        OcrLine(text = text, confidence = conf, top = 0f, bottom = 10f)

    @Test
    fun `lines keep their visual order and blank line`() {
        val result = OcrResult(
            lines = listOf(line("第一行", 0.99f), line("", 0.0f), line("第三行", 0.95f)),
            elapsedMs = 1234,
        )
        assertEquals("第一行\n\n第三行", OcrReaderText.of(result))
    }

    @Test
    fun `trailing spaces are trimmed but leading spaces stay`() {
        val result = OcrResult(
            lines = listOf(line("  缩进两格  ", 0.9f)),
            elapsedMs = 10,
        )
        assertEquals("  缩进两格", OcrReaderText.of(result))
    }

    @Test
    fun `low confidence counts only lines under threshold`() {
        val result = OcrResult(
            lines = listOf(
                line("清楚", 0.95f),
                line("勉强", 0.57f),
                line("边界之上", 0.7f),
                line("很差", 0.2f),
            ),
            elapsedMs = 500,
        )
        // 恰好等于 0.7 不算低（阈值是「低于」）。
        assertEquals(2, OcrReaderText.lowConfidenceCount(result))
    }

    @Test
    fun `empty result yields empty text`() {
        val result = OcrResult(lines = emptyList(), elapsedMs = 3)
        assertEquals("", OcrReaderText.of(result))
        assertEquals(0, OcrReaderText.lowConfidenceCount(result))
    }
}
