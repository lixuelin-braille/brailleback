/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportProgressTest {

    @Test
    fun percentClampsAndHandlesEmptyTotal() {
        assertEquals(0, ExportProgress.percent(0, 100))
        assertEquals(50, ExportProgress.percent(50, 100))
        assertEquals(100, ExportProgress.percent(100, 100))
        assertEquals(100, ExportProgress.percent(150, 100))
        assertEquals(100, ExportProgress.percent(0, 0))
        assertEquals(100, ExportProgress.percent(10, -1))
        assertEquals(33, ExportProgress.percent(1, 3))
    }

    @Test
    fun shouldReportThrottlesSmallIncrementsButAlwaysEmitsFirstAndLast() {
        assertTrue(ExportProgress.shouldReport(previousPercent = -1, currentPercent = 0, elapsedMs = 0))
        assertTrue(ExportProgress.shouldReport(previousPercent = -1, currentPercent = 99, elapsedMs = 0))
        assertTrue(ExportProgress.shouldReport(previousPercent = 99, currentPercent = 100, elapsedMs = 1))
        assertTrue(ExportProgress.shouldReport(previousPercent = 10, currentPercent = 15, elapsedMs = 0))
        assertTrue(ExportProgress.shouldReport(previousPercent = 10, currentPercent = 11, elapsedMs = 1000))
        assertFalse(ExportProgress.shouldReport(previousPercent = 10, currentPercent = 11, elapsedMs = 999))
        assertFalse(ExportProgress.shouldReport(previousPercent = 10, currentPercent = 14, elapsedMs = 0))
    }
}