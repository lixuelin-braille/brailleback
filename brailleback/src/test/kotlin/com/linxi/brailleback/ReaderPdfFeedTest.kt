/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 扫描件续读的下标换算：逐段翻译给的是「批内下标」，追进逐格源表前必须抬成全书下标；
 * 漏了这一步，后面几批在屏上取到的字会全指回书开头。
 */

package com.linxi.brailleback

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ReaderPdfFeedTest {

    @Test
    fun shiftsBatchLocalPositionsIntoWholeBookCoordinates() {
        assertArrayEquals(
            intArrayOf(120, 121, 122, -1),
            shiftCells(intArrayOf(0, 1, 2, -1), 120),
        )
    }

    @Test
    fun firstBatchKeepsItsOwnArray() {
        val positions = intArrayOf(0, 5, -1)
        assertSame(positions, shiftCells(positions, 0))
    }
}
