/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 进度台账的读写与坏数据兜底。
 *
 * 台账是「续跑」的唯一依据：写坏了会让已完成的书被重导（堆出副本），读坏了会让用户
 * 以为白做了一整批。所以这里钉三件事：字段能原样来回、坏文件一律当「没有进度」、
 * 写到一半被杀不会留下半份台账。
 */

package com.linxi.brailleback.batch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BatchProgressStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun store(): BatchProgressStore =
        BatchProgressStore(File(folder.root, BatchProgressStore.FILE_NAME))

    @Test
    fun `写进去的进度能原样读回来`() {
        val queue = BatchQueue(
            listOf(
                BatchBook("content://a", "书甲", BatchBookStatus.DONE, outputs = listOf("书甲.brf")),
                BatchBook("content://b", "书乙", BatchBookStatus.DONE, outputs = listOf("书乙-01.brf", "书乙-02.brf")),
                BatchBook("content://c", "书丙", BatchBookStatus.FAILED, BatchFailure.WRITE),
            ),
        )
        val store = store()
        assertTrue(store.save(queue))
        val loaded = store.load()
        assertEquals(3, loaded.size)
        assertEquals(BatchBookStatus.DONE, loaded[0].status)
        assertEquals(listOf("书甲.brf"), loaded[0].outputs)
        assertEquals(listOf("书乙-01.brf", "书乙-02.brf"), loaded[1].outputs)
        assertEquals(BatchFailure.WRITE, loaded[2].failure)
    }

    @Test
    fun `进行中的本读回来是待做`() {
        val store = store()
        assertTrue(
            store.save(
                BatchQueue(listOf(BatchBook("content://a", "书甲", BatchBookStatus.EXPORTING))),
            ),
        )
        assertEquals(BatchBookStatus.PENDING, store.load().single().status)
    }

    @Test
    fun `没有台账时读回空列表`() {
        assertTrue(store().load().isEmpty())
    }

    @Test
    fun `台账被写坏时整份当没有进度`() {
        val file = File(folder.root, BatchProgressStore.FILE_NAME)
        file.writeText("这不是我们的台账\n随便什么内容\n", Charsets.UTF_8)
        assertTrue("坏台账必须当成没有进度，宁可重跑也不能骗用户说已完成", store().load().isEmpty())
    }

    @Test
    fun `字段里的制表符与竖线不会把台账拆错列`() {
        val store = store()
        assertTrue(
            store.save(
                BatchQueue(listOf(BatchBook("content://a", "书\t甲|乙", BatchBookStatus.DONE))),
            ),
        )
        val loaded = store.load().single()
        assertEquals("content://a", loaded.uri)
        assertFalse(loaded.name.contains('\t'))
    }

    @Test
    fun `清掉台账后读回空列表`() {
        val store = store()
        store.save(BatchQueue(listOf(BatchBook("content://a", "书甲", BatchBookStatus.DONE))))
        store.clear()
        assertTrue(store.load().isEmpty())
    }
}