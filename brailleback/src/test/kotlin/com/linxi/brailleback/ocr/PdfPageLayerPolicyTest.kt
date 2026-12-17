/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * PDF 逐页文字层判定的纯逻辑回归。
 */

package com.linxi.brailleback.ocr

import com.linxi.brailleback.PdfPageLayerPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfPageLayerPolicyTest {

    @Test
    fun textThresholdCountsVisibleCharsOnly() {
        val nineteen = "1234567890123456789   \n\u000C\u0000"
        assertEquals(19, PdfPageLayerPolicy.visibleChars(nineteen))
        assertTrue(PdfPageLayerPolicy.needsOcr(nineteen))
        val twenty = "12345678901234567890"
        assertEquals(20, PdfPageLayerPolicy.visibleChars(twenty))
        assertFalse(PdfPageLayerPolicy.needsOcr(twenty))
    }

    @Test
    fun classifySeparatesPlainScanAndMixedPages() {
        val prose = "这是一段足够长的正文内容，用来代表有文字层的页面。"
        val pageNumberOnly = "12"
        val blank = " \n\u000C "
        val plan = PdfPageLayerPolicy.classify(listOf(prose, pageNumberOnly, blank, prose + "2"))
        assertEquals(4, plan.pageCount)
        assertEquals(listOf(1, 2), plan.ocrPages)
        assertEquals(setOf(0, 3), plan.textPages.keys)
        assertTrue(plan.isMixed)
        assertTrue(plan.hasText)
    }

    @Test
    fun onlyScannedPagesHasNoText() {
        val plan = PdfPageLayerPolicy.classify(listOf("", "3", "   "))
        assertFalse(plan.hasText)
        assertFalse(plan.isMixed)
        assertEquals(listOf(0, 1, 2), plan.ocrPages)
    }

    @Test
    fun splitMarkedPagesHandlesLeadingMarker() {
        val marker = PdfPageLayerPolicy.PAGE_MARKER
        val raw = "${marker}第一页\n${marker}第二页\n"
        assertEquals(
            listOf("第一页\n", "第二页\n"),
            PdfPageLayerPolicy.splitMarkedPages(raw, marker, 2),
        )
    }

    @Test
    fun expandContentPagesRestoresBlankPagesWithoutContentStream() {
        val chunks = listOf("文字页", "")
        val hasContents = listOf(true, false, true)
        assertEquals(
            listOf("文字页", "", ""),
            PdfPageLayerPolicy.expandContentPages(chunks, hasContents),
        )
        assertNull(PdfPageLayerPolicy.expandContentPages(chunks, listOf(true, false)))
    }

    @Test
    fun splitMarkedPagesAcceptsNoLeadingMarkerAndRejectsMismatch() {
        val marker = PdfPageLayerPolicy.PAGE_MARKER
        val raw = "第一页\n${marker}第二页\n"
        assertEquals(
            listOf("第一页\n", "第二页\n"),
            PdfPageLayerPolicy.splitMarkedPages(raw, marker, 2),
        )
        assertNull(PdfPageLayerPolicy.splitMarkedPages(raw, marker, 3))
    }
}