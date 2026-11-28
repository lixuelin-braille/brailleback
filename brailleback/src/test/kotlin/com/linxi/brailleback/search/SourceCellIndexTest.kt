/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 原文下标 → 格下标反查索引的契约：正常映射取首次出现、流续块后自动重建、无映射返回 -1。
 */

package com.linxi.brailleback.search

import com.linxi.brailleback.CellSourceTable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceCellIndexTest {

    @Test
    fun `同一源字的多个格取首次出现的格`() {
        // 「春」占 0、1 两格，「天」占 1 格：反查春→0、天→2。
        val table = CellSourceTable("春天", intArrayOf(0, 0, 1))
        val index = SourceCellIndex(table)
        assertEquals(0, index.cellForSourceChar(0))
        assertEquals(2, index.cellForSourceChar(1))
    }

    @Test
    fun `懒建：查询前不分配`() {
        val table = CellSourceTable("你好", intArrayOf(0, 1))
        val index = SourceCellIndex(table)
        assertFalse(index.isBuilt)
        index.cellForSourceChar(0)
        assertTrue(index.isBuilt)
    }

    @Test
    fun `流变长后自动重建`() {
        val table = CellSourceTable("你好世界", intArrayOf(0, 1))
        val index = SourceCellIndex(table)
        assertEquals(-1, index.cellForSourceChar(2))
        // 后台翻译续块：同一个表对象往尾部追加位置。
        table.appendAll(intArrayOf(2, 3))
        assertEquals(2, index.cellForSourceChar(2))
        assertEquals(3, index.cellForSourceChar(3))
        // 已有映射不因重建而改变（首次出现口径）。
        assertEquals(0, index.cellForSourceChar(0))
    }

    @Test
    fun `无映射与越界返回 -1`() {
        val table = CellSourceTable("你好", intArrayOf(0, -1, 99))
        val index = SourceCellIndex(table)
        assertEquals(-1, index.cellForSourceChar(-1))
        assertEquals(-1, index.cellForSourceChar(2))
        assertEquals(-1, index.cellForSourceChar(99))
        // 下标 1 本身没有格指向它。
        assertEquals(-1, index.cellForSourceChar(1))
    }

    @Test
    fun `显式失效后仍可重建`() {
        val table = CellSourceTable("甲乙", intArrayOf(0, 1))
        val index = SourceCellIndex(table)
        assertEquals(1, index.cellForSourceChar(1))
        index.invalidate()
        assertFalse(index.isBuilt)
        assertEquals(1, index.cellForSourceChar(1))
    }

    @Test
    fun `缓存换表则重建索引对象`() {
        val first = CellSourceTable("甲乙", intArrayOf(0, 1))
        val cache = FindIndexCache()
        val a = cache.of(first)
        assertTrue(a === cache.of(first))
        val second = CellSourceTable("丙丁", intArrayOf(0, 1))
        assertTrue(a !== cache.of(second))
    }
}
