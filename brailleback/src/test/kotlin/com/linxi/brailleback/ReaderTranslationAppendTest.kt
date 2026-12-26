/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 翻译增量追加的刷新判定：只有当前窗口贴着旧书尾时才重铺正文，
 * 用户停在前文时只轻量更新总页数，避免每两秒交块都整页重建。
 */

package com.linxi.brailleback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderTranslationAppendTest {

    @Test
    fun middleOfBookAppendDoesNotRefreshCurrentPage() {
        // 10 页的书，窗口只到第 3 页（0 基 2），文尾追加第 11 页不影响当前屏。
        assertFalse(shouldRefreshAfterAppend(windowEndUnit = 2, oldTotalUnits = 10))
        assertFalse(shouldRefreshAfterAppend(windowEndUnit = 8, oldTotalUnits = 10))
    }

    @Test
    fun windowTouchingOldTailRefreshesToShowNewPages() {
        // 窗口末页就是旧书尾（或超过），新页可能进入焦点窗口，需要重铺。
        assertTrue(shouldRefreshAfterAppend(windowEndUnit = 9, oldTotalUnits = 10))
        assertTrue(shouldRefreshAfterAppend(windowEndUnit = 10, oldTotalUnits = 10))
    }

    @Test
    fun emptyOrSinglePageBookAlwaysRefreshes() {
        assertTrue(shouldRefreshAfterAppend(windowEndUnit = 0, oldTotalUnits = 0))
        assertTrue(shouldRefreshAfterAppend(windowEndUnit = 0, oldTotalUnits = 1))
    }
}