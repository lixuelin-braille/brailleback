/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 书架进度形态单测：未读 / 读完 / 统一报百分比（不再按方数报）。
 *
 * 口径与 ReaderProgressStore.readPercent 对齐：没总长或还在开头不念，
 * 到末尾才念读完，未读完百分比向下取整、封顶 99，偏移超总长不越界。
 */

package com.linxi.brailleback.bookshelf

import org.junit.Assert.assertEquals
import org.junit.Test

class BookProgressTest {

    @Test
    fun `没有总长判未读`() {
        assertEquals(ProgressView.Unread, BookProgress.view(340, 0))
        assertEquals(ProgressView.Unread, BookProgress.view(340, -1))
    }

    @Test
    fun `偏移为 0 判未读`() {
        assertEquals(ProgressView.Unread, BookProgress.view(0, 1000))
        assertEquals(ProgressView.Unread, BookProgress.view(-5, 1000))
    }

    @Test
    fun `偏移到末尾判读完`() {
        assertEquals(ProgressView.Finished, BookProgress.view(1000, 1000))
    }

    @Test
    fun `长书也报百分比并向下取整`() {
        assertEquals(ProgressView.Percent(34), BookProgress.view(340, 1000))
        assertEquals(ProgressView.Percent(99), BookProgress.view(116115, 116432))
    }

    @Test
    fun `短书报百分比并向下取整`() {
        // 5/40 = 12.5%，向下取整 12。
        assertEquals(ProgressView.Percent(12), BookProgress.view(5, 40))
    }

    @Test
    fun `偏移超过总长按读完不越界`() {
        assertEquals(ProgressView.Finished, BookProgress.view(1500, 1000))
    }

    @Test
    fun `未读完百分比封顶 99`() {
        assertEquals(ProgressView.Percent(99), BookProgress.view(99, 100))
    }

    @Test
    fun `总长 200 与 199 都统一报百分比`() {
        assertEquals(ProgressView.Percent(50), BookProgress.view(100, 200))
        assertEquals(ProgressView.Percent(50), BookProgress.view(100, 199))
    }
}
