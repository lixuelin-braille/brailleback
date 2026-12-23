/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderParagraphIndentTest {

    @Test
    fun paragraphWithoutLeadingBlanksGetsTwoCells() {
        assertEquals(
            "\u2800\u2800春天",
            indentTranslatedParagraph("春天")
        )
    }

    @Test
    fun existingIndentIsCompletedInsteadOfDoubled() {
        assertEquals(
            "\u2800\u2800春天",
            indentTranslatedParagraph("\u2800春天")
        )
        assertEquals(
            "\u2800\u2800春天",
            indentTranslatedParagraph("\u2800\u2800春天")
        )
    }

    @Test
    fun excessLeadingBlanksAreMergedIntoTwoParagraphMarkerCells() {
        assertEquals(
            "\u2800\u2800春天",
            indentTranslatedParagraph("\u2800\u2800\u2800\u2800春天")
        )
    }

    @Test
    fun emptyTranslationStaysEmpty() {
        assertEquals("", indentTranslatedParagraph(""))
    }
}