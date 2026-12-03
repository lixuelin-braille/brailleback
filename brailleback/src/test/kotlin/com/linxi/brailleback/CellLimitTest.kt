package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Test

/** 单本格数上限按堆大小推，一格按 2 字节算（紧凑流 1 字节 + 2 位源下标，留一倍余量）：200MB 堆约 5200 万格，largeHeap 的 512MB 堆顶到 2 亿格。 */
class CellLimitTest {

    @Test
    fun `200MB heap gives about 52M cells`() {
        val limit = maxBrailleCells(200L * 1024 * 1024)
        // (200-96)MB / 2 = 54,525,952，夹在 [2M, 2亿] 内。
        assertEquals(54_525_952, limit)
    }

    @Test
    fun `512MB heap is capped at 200M`() {
        assertEquals(200_000_000, maxBrailleCells(512L * 1024 * 1024))
    }

    @Test
    fun `tiny heap never goes below 2M`() {
        assertEquals(2_000_000, maxBrailleCells(64L * 1024 * 1024))
        assertEquals(2_000_000, maxBrailleCells(0))
    }
}
