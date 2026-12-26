package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 纯 JVM 覆盖翻译器为空时的兜底状态保留（06-01）。
 *
 * 翻译器未就绪不能静默出一屏空白：内容要记下「走了空翻译兜底」，
 * 原始文本仍保留，便于上层诊断与重试提示。
 */
class DisplayContentTranslatorFallbackTest {

    @Test
    fun nullTranslatorMarksContentUnavailable() {
        val content = Content("盲文")
        assertFalse(content.isTranslationUnavailable())

        val result = content.translateWithVerbatimBraille(null, 0, false)

        assertTrue(content.isTranslationUnavailable())
        assertEquals(0, result.cells.size)
        assertEquals(2, result.textToBraillePositions.size)
        assertEquals("盲文", content.getText())
    }

    @Test
    fun setTextResetsUnavailableFlag() {
        val content = Content("盲文")
        content.translateWithVerbatimBraille(null, 0, false)
        assertTrue(content.isTranslationUnavailable())

        content.setText("新文本")
        assertFalse(content.isTranslationUnavailable())
    }

    @Test
    fun emptyTextWithNullTranslatorKeepsZeroLengthMapping() {
        val content = Content("")
        val result = content.translateWithVerbatimBraille(null, 0, false)
        assertTrue(content.isTranslationUnavailable())
        assertEquals(0, result.cells.size)
        assertEquals(0, result.textToBraillePositions.size)
    }
}
