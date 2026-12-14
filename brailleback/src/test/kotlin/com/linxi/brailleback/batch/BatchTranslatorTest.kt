/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 批量翻译的结果口径：段边界、重试、失败停在哪一段、停止时保留已翻部分。
 *
 * 批量翻的是「整本几十万字」的明文，翻错一步的代价是用户拿到的整本书内容错位，
 * 所以这里把口径钉死在纯函数层，不依赖翻译服务与 Android。
 */

package com.linxi.brailleback.batch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchTranslatorTest {

    /** 假翻译器：把每段原样返回成两个点位的字节（`⠁⠃`），可指定第 N 段永远失败。 */
    private fun fake(failAt: Int = -1, flakyAt: Int = -1): (String) -> ByteArray? {
        var calls = 0
        return { paragraph ->
            calls++
            val index = paragraph.filter { it.isDigit() }.toIntOrNull() ?: 1
            when {
                index == failAt -> null
                index == flakyAt && calls % 2 == 1 -> null
                else -> byteArrayOf(0x01, 0x03)
            }
        }
    }

    @Test
    fun `逐段翻译并在段间留换行`() {
        val result = BatchTranslator.translate("段1\n\n段2\n", fake())
        assertTrue(result.ok)
        assertEquals(2, result.paragraphs)
        // 两段各两格盲文 + 换行；空段保留一个换行；末尾那个空段（原文本以换行结尾）也留一个换行，
        // 与阅读器逐段翻译的口径完全一致——批量与大屏读到的行数才不会差一行。
        assertEquals("⠁⠃\n\n⠁⠃\n\n", result.stream)
    }

    @Test
    fun `某段翻不出来就停在那一段且不导出半本书`() {
        val result = BatchTranslator.translate("段1\n段2\n段3\n", fake(failAt = 2))
        assertFalse(result.ok)
        assertEquals(2, result.failedAtParagraph)
        // 只翻出了第 1 段：后面的不再硬凑。
        assertEquals("⠁⠃\n", result.stream)
    }

    @Test
    fun `一次失败会重试成功`() {
        val result = BatchTranslator.translate("段1\n", fake(flakyAt = 1), retries = 2)
        assertTrue(result.ok)
        assertEquals(1, result.paragraphs)
    }

    @Test
    fun `停止后保留已翻部分并不算失败`() {
        var done = false
        val result = BatchTranslator.translate(
            text = "段1\n段2\n段3\n",
            translate = { paragraph ->
                if (paragraph.contains("2")) done = true
                byteArrayOf(0x01)
            },
            cancelled = { done },
        )
        // 第 2 段翻完后 cancelled 变真，第 3 段不再开翻。
        assertEquals(2, result.paragraphs)
        assertTrue(result.ok)
        assertEquals("⠁\n⠁\n", result.stream)
    }

    @Test
    fun `空本翻出空流也不报错`() {
        val result = BatchTranslator.translate("\n\n", fake())
        assertTrue(result.ok)
        assertEquals(0, result.paragraphs)
        assertEquals("\n\n\n", result.stream)
    }
}