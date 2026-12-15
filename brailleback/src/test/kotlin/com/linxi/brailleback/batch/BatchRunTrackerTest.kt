package com.linxi.brailleback.batch

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 批量收口的三件小事：分批怎么分、预估什么时候才敢给、剩余本数怎么算。
 *
 * 这几条都是纯算术，放在这里锁死，改分批阈值或预估口径时能立刻发现被改坏的是什么。
 */
class BatchRunTrackerTest {

    @After
    fun tearDown() {
        BatchRunTracker.start(0, 0)
        BatchRunTracker.stop()
    }

    @Test
    fun `一百本按四十本分批是三批`() {
        assertEquals(3, BatchRunTracker.batchCountOf(100, 40))
        assertEquals(1, BatchRunTracker.batchCountOf(40, 40))
        assertEquals(2, BatchRunTracker.batchCountOf(41, 40))
        assertEquals(0, BatchRunTracker.batchCountOf(0, 40))
    }

    @Test
    fun `第几本落在第几批`() {
        assertEquals(1, BatchRunTracker.batchIndexOf(1, 40))
        assertEquals(1, BatchRunTracker.batchIndexOf(40, 40))
        assertEquals(2, BatchRunTracker.batchIndexOf(41, 40))
        assertEquals(3, BatchRunTracker.batchIndexOf(100, 40))
    }

    @Test
    fun `不足五本不给预估`() {
        BatchRunTracker.start(20, 40)
        repeat(4) { BatchRunTracker.finishBook(17.0, ok = true) }
        assertNull(BatchRunTracker.averageSeconds())
        assertNull(BatchRunTracker.remainingSeconds())
        BatchRunTracker.finishBook(17.0, ok = true)
        assertEquals(17.0, BatchRunTracker.averageSeconds()!!, 0.001)
    }

    @Test
    fun `剩余时间按已完成书的均值滚动算`() {
        BatchRunTracker.start(50, 40)
        repeat(10) { BatchRunTracker.finishBook(12.0, ok = true) }
        BatchRunTracker.finishBook(2.0, ok = false)
        // 10 本 12 秒 + 1 本 2 秒 → 均值 122/11 秒；还剩 50-10-1 = 39 本
        val avg = BatchRunTracker.averageSeconds()!!
        assertEquals(122.0 / 11.0, avg, 0.001)
        assertEquals(39, BatchRunTracker.remaining())
        assertEquals((avg * 39).toLong(), BatchRunTracker.remainingSeconds()!!)
    }

    @Test
    fun `已跳过与已失败都算落地不再计入剩余`() {
        BatchRunTracker.start(10, 40)
        BatchRunTracker.finishBook(1.0, ok = true, skippedBook = true)
        BatchRunTracker.finishBook(1.0, ok = false)
        assertEquals(1, BatchRunTracker.finished)
        assertEquals(1, BatchRunTracker.failed)
        assertEquals(8, BatchRunTracker.remaining())
    }

    @Test
    fun `分钟数向上取整且不小于一`() {
        assertEquals(1, BatchRunTracker.minutesOf(1))
        assertEquals(1, BatchRunTracker.minutesOf(60))
        assertEquals(2, BatchRunTracker.minutesOf(61))
        assertEquals(6, BatchRunTracker.minutesOf(330))
    }

    @Test
    fun `开跑后不再保留上一批的耗时样本`() {
        BatchRunTracker.start(5, 40)
        repeat(5) { BatchRunTracker.finishBook(30.0, ok = true) }
        assertTrue(BatchRunTracker.averageSeconds() != null)
        BatchRunTracker.start(5, 40)
        assertNull(BatchRunTracker.averageSeconds())
    }
}