/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WeChatReadingPolicyTest {

    @Test
    fun weChatReadingUsesLinePanWithoutKeyNameCheck() {
        assertTrue(shouldPanWeChatLineKey(WECHAT_READING_PACKAGE, editingWithIme = false))
    }

    @Test
    fun otherAppsAndEditingDoNotUseWeChatBranch() {
        assertFalse(shouldPanWeChatLineKey("com.tencent.mm", editingWithIme = false))
        assertFalse(shouldPanWeChatLineKey(null, editingWithIme = false))
        assertFalse(shouldPanWeChatLineKey(WECHAT_READING_PACKAGE, editingWithIme = true))
    }

    @Test
    fun paragraphEdgePageTurnsOnlyInWeChatReadingOnMetecLineKeys() {
        assertTrue(shouldPageTurnWeChatParagraphEdge(
            WECHAT_READING_PACKAGE, editingWithIme = false, metecLineKeysPan = true))
        assertFalse(shouldPageTurnWeChatParagraphEdge(
            WECHAT_READING_PACKAGE, editingWithIme = true, metecLineKeysPan = true))
        assertFalse(shouldPageTurnWeChatParagraphEdge(
            WECHAT_READING_PACKAGE, editingWithIme = false, metecLineKeysPan = false))
        assertFalse(shouldPageTurnWeChatParagraphEdge(
            "com.tencent.mm", editingWithIme = false, metecLineKeysPan = true))
    }

    @Test
    fun fullScreenStopsOnLastCharacterForAnyWidth() {
        assertEquals(41, screenEndCursorCell(cells(42), 0, 42, 42))
        assertEquals(23, screenEndCursorCell(cells(24), 0, 24, 24))
        assertEquals(79, screenEndCursorCell(cells(80), 0, 80, 80))
    }

    @Test
    fun shortScreenStopsInCellAfterLastCharacter() {
        assertEquals(10, screenEndCursorCell(cells(10), 0, 10, 42))
        assertEquals(10, screenEndCursorCell(cells(10), 0, 10, 24))
        // 最后一段只有 7 方：光标应落在第 8 格（绝对 20），不是屏末
        val cells = ByteArray(27)
        for (i in 0 until 7) {
            cells[20 + i] = 1
        }
        assertEquals(27, screenEndCursorCell(cells, 20, 27, 42))
        // 内容有尾随空方时，短屏也停在空方上而不是最后一个字上
        val trailingSpace = ByteArray(40)
        for (i in 0 until 39) {
            trailingSpace[i] = 1
        }
        assertEquals(39, screenEndCursorCell(trailingSpace, 0, 40, 42))
    }

    @Test
    fun fullWidthWithTrailingBlankStopsImmediatelyAfterLastCharacter() {
        val cells = ByteArray(42)
        for (i in 0 until 39) {
            cells[i] = 1
        }
        assertEquals(39, screenEndCursorCell(cells, 0, 42, 42))
    }

    @Test
    fun blankOrEmptyScreenHasNoCursorCell() {
        assertEquals(-1, screenEndCursorCell(ByteArray(42), 0, 42, 42))
        assertEquals(-1, screenEndCursorCell(cells(10), 5, 5, 42))
        assertEquals(-1, screenEndCursorCell(ByteArray(0), 0, 0, 42))
    }

    @Test
    fun offscreenHorizontalNeighborIsNotVisible() {
        // 微信读书 ViewPager 预加载的上一页在屏幕左边：高度完全重合，
        // 宽度完全在容器外，不能再被当成「前面可见的焦点」。
        assertFalse(isSpanMostlyVisible(-1200, 0, 0, 1200))
        assertFalse(isSpanMostlyVisible(1200, 2400, 0, 1200))
        // 只在边上露一点点也不算可见。
        assertFalse(isSpanMostlyVisible(0, 1200, 1190, 2390))
    }

    @Test
    fun mostlyVisibleSpanStillCounts() {
        assertTrue(isSpanMostlyVisible(0, 1200, 0, 1200))
        // 超过三分之一可见，继续当作可见节点。
        assertTrue(isSpanMostlyVisible(0, 1200, 700, 1900))
        assertFalse(isSpanMostlyVisible(0, 0, 0, 1200))
        assertFalse(isSpanMostlyVisible(10, 5, 0, 1200))
    }

    private fun cells(count: Int): ByteArray = ByteArray(count) { 1 }
}