/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 书级并行的调度正确性：每本恰好被取一次、停下来就不再取新的、并行度可读可限。
 *
 * 并行一旦把同一本书派给两个 worker，产物就会出现两份同名文件（或一份被截断），
 * 这比慢十倍还糟。所以这条测试盯的是「派发不重复、不丢」。
 */

package com.linxi.brailleback.batch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Collections

class BatchParallelTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun books(n: Int) = (1..n).map { BatchBook("content://b/$it", "书$it") }

    @Test
    fun `并行四路每本恰好被取一次`() {
        val visited = Collections.synchronizedList(ArrayList<String>())
        BatchParallel.run(books(20), parallelism = 4, stopped = { false }) { book ->
            visited += book.uri
        }
        assertEquals(20, visited.size)
        assertEquals("派发不能重复也不能漏", 20, visited.toSet().size)
    }

    @Test
    fun `已完成的不会被再派一次`() {
        val list = books(6).mapIndexed { index, book ->
            if (index < 3) book.copy(status = BatchBookStatus.DONE) else book
        }
        val visited = Collections.synchronizedList(ArrayList<String>())
        BatchParallel.run(list, parallelism = 3, stopped = { false }) { book -> visited += book.uri }
        assertEquals(listOf("content://b/4", "content://b/5", "content://b/6").sorted(),
            visited.sorted())
    }

    @Test
    fun `停止后不再派新书但已派出的跑完`() {
        val visited = Collections.synchronizedList(ArrayList<String>())
        val list = books(50)
        BatchParallel.run(list, parallelism = 2, stopped = { visited.size >= 4 }) { book ->
            visited += book.uri
            Thread.sleep(2)
        }
        // 停止生效：不会把 50 本全派完；但至少派出去的都进了 visited。
        assertTrue("停止后不该继续派发，实际 ${visited.size} 本", visited.size < 50)
        assertTrue(visited.isNotEmpty())
    }

    @Test
    fun `单核时退化成当前线程串行`() {
        val visited = ArrayList<String>()
        val main = Thread.currentThread().name
        var sameThread = true
        BatchParallel.run(books(3), parallelism = 1, stopped = { false }) {
            if (Thread.currentThread().name != main) sameThread = false
            visited += it.uri
        }
        assertEquals(3, visited.size)
        assertTrue("parallelism=1 不该另起线程", sameThread)
    }

    @Test
    fun `并行度旋钮从文件读且被夹在 1 到 8`() {
        val dir = folder.root
        assertEquals("没有文件时默认串行", 1, BatchParallel.readParallelism(dir))
        File(dir, BatchParallel.KNOB_FILE).writeText("4", Charsets.UTF_8)
        assertEquals(4, BatchParallel.readParallelism(dir))
        File(dir, BatchParallel.KNOB_FILE).writeText("99", Charsets.UTF_8)
        assertEquals(BatchParallel.MAX_PARALLELISM, BatchParallel.readParallelism(dir))
        File(dir, BatchParallel.KNOB_FILE).writeText("垃圾", Charsets.UTF_8)
        assertEquals("读不出来就退回串行", 1, BatchParallel.readParallelism(dir))
    }
}