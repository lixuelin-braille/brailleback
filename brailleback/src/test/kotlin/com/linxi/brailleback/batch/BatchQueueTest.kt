/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 批量队列的状态机、失败隔离、续跑幂等、计数汇总。
 *
 * 这几条是「几十本到上百本」能不能踏实跑完的底线：状态机错一步，用户看到的是
 * 「明明导完了却说还剩 3 本」；幂等错一步，续跑会把整批重导一遍、在原文件旁堆出一串副本。
 */

package com.linxi.brailleback.batch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchQueueTest {

    private fun books(n: Int) = (1..n).map { "content://book/$it" to "书$it" }

    @Test
    fun `新队列从第一本开始且都不在跑`() {
        val queue = BatchQueue.resume(books(3))
        assertEquals(3, queue.books.size)
        assertEquals("content://book/1", queue.nextPending()?.uri)
        assertEquals(0, queue.doneCount)
        assertEquals(3, queue.remainingCount)
        assertFalse(queue.isFinished)
    }

    @Test
    fun `落一本就前进一步且 update 幂等`() {
        var queue = BatchQueue.resume(books(3))
        queue = queue.update("content://book/1", BatchBookStatus.DONE, outputs = listOf("书1.brf"))
        assertEquals("content://book/2", queue.nextPending()?.uri)
        assertEquals(1, queue.doneCount)
        assertEquals(listOf("书1.brf"), queue.outputs())
        // 同一本重复落 DONE（重入、重复回调）不该改变任何东西。
        val again = queue.update("content://book/1", BatchBookStatus.DONE, outputs = listOf("书1.brf"))
        assertSame(queue, again)
    }

    @Test
    fun `单本失败不牵连后面的本`() {
        var queue = BatchQueue.resume(books(3))
        queue = queue.update("content://book/1", BatchBookStatus.FAILED, failure = BatchFailure.DECODE)
        // 剩下 = 待做 2 本 + 失败待重试 1 本（续跑会重试失败本，所以它也算剩下）。
        assertEquals(3, queue.remainingCount)
        assertEquals("content://book/2", queue.nextPending()?.uri)
        // 失败的那本不进 DONE，也不算成功。
        assertEquals(0, queue.doneCount)
        assertEquals(listOf("书1" to BatchFailure.DECODE), queue.failures())
    }

    @Test
    fun `失败清单按队列顺序并带上书名与原因`() {
        var queue = BatchQueue.resume(books(3))
        queue = queue.update("content://book/3", BatchBookStatus.FAILED, failure = BatchFailure.WRITE)
        queue = queue.update("content://book/1", BatchBookStatus.FAILED, failure = BatchFailure.OPEN)
        assertEquals(
            listOf("书1" to BatchFailure.OPEN, "书3" to BatchFailure.WRITE),
            queue.failures(),
        )
    }

    @Test
    fun `续跑沿用已完成的本，不重复排队`() {
        val previous = listOf(
            BatchBook("content://book/1", "书1", BatchBookStatus.DONE, outputs = listOf("书1.brf")),
            BatchBook("content://book/2", "书2", BatchBookStatus.FAILED, BatchFailure.DECODE),
        )
        val queue = BatchQueue.resume(books(3), previous)
        assertEquals(1, queue.doneCount)
        assertEquals(2, queue.remainingCount)
        // 已完成的不再出现在待办里，产物清单也跟着继承下来。
        assertEquals("content://book/2", queue.nextPending()?.uri)
        assertEquals(listOf("书1.brf"), queue.outputs())
        // 上次失败的这次重试：失败大多是一次性的（文件被占用、翻译服务刚起来）。
        assertEquals(0, queue.books.count { it.status == BatchBookStatus.FAILED })
    }

    @Test
    fun `全部完成后续跑是幂等的空队列`() {
        var queue = BatchQueue.resume(books(2))
        queue = queue.update("content://book/1", BatchBookStatus.DONE)
        queue = queue.update("content://book/2", BatchBookStatus.DONE)
        assertTrue(queue.isFinished)
        assertNull(queue.nextPending())
        val resumed = BatchQueue.resume(books(2), queue.books)
        assertEquals(2, resumed.doneCount)
        assertEquals(0, resumed.remainingCount)
        assertNull("已完成的不允许再排一次，否则续跑会重导", resumed.nextPending())
    }

    @Test
    fun `进行中的本落盘时退回待做`() {
        val book = BatchBook("content://book/1", "书1", BatchBookStatus.EXPORTING)
        assertEquals(BatchBookStatus.PENDING, book.persistedStatus)
        // 进程被杀之后不该以为自己还在做这本。
        val queue = BatchQueue.resume(listOf("content://book/1" to "书1"), listOf(book))
        assertEquals(1, queue.remainingCount)
    }

    @Test
    fun `计数汇总分出成功失败跳过三份`() {
        var queue = BatchQueue.resume(books(5))
        queue = queue.update("content://book/1", BatchBookStatus.DONE)
        queue = queue.update("content://book/2", BatchBookStatus.DONE)
        queue = queue.update("content://book/3", BatchBookStatus.FAILED, failure = BatchFailure.WRITE)
        queue = queue.update("content://book/4", BatchBookStatus.DONE)
        queue = queue.update("content://book/5", BatchBookStatus.DONE)
        val summary = queue.summary(skippedUris = setOf("content://book/4"))
        assertEquals(BatchSummary(success = 3, failed = 1, skipped = 1), summary)
        assertEquals(5, summary.total)
    }

    @Test
    fun `未知 uri 更新不改队列也不抛`() {
        val queue = BatchQueue.resume(books(2))
        assertSame(queue, queue.update("content://nope", BatchBookStatus.DONE))
        assertEquals(-1, queue.indexOf("content://nope"))
    }
}