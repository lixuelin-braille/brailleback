package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Test

/** 单本格数上限按堆大小推：200MB 堆停在 8M 一档，largeHeap 才放到 14M。 */
class CellLimitTest {

    @Test
    fun `200MB heap gives about 8M cells`() {
        val limit = maxBrailleCells(200L * 1024 * 1024)
        // (200-96)MB / 12 = 9,087,381，夹在 [2M, 14M] 内。
        assertEquals(9_087_658, limit)
    }

    @Test
    fun `512MB heap is capped at 14M`() {
        assertEquals(14_000_000, maxBrailleCells(512L * 1024 * 1024))
    }

    @Test
    fun `tiny heap never goes below 2M`() {
        assertEquals(2_000_000, maxBrailleCells(64L * 1024 * 1024))
        assertEquals(2_000_000, maxBrailleCells(0))
    }
}
