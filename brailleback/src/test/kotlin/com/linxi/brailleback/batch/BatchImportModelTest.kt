/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 书架批量导入的计数口径单测。
 *
 * 这里断言的是「用户会听到什么」：成功数、已在书架、被挤掉的最旧本数。
 * 这三种数一旦算错，播报就会骗人——用户以为导入成功，书架里却没有那本书。
 */

package com.linxi.brailleback.batch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchImportModelTest {

    @Test
    fun `全部是新书`() {
        val tally = BatchImports.tally(
            picked = listOf("a", "b", "c"),
            existing = emptySet(),
            limit = 200,
        )
        assertEquals(3, tally.added)
        assertEquals(0, tally.duplicates)
        assertEquals(0, tally.dropped)
    }

    @Test
    fun `部分已在书架`() {
        val tally = BatchImports.tally(
            picked = listOf("a", "b", "c"),
            existing = setOf("a", "z"),
            limit = 200,
        )
        assertEquals(2, tally.added)
        assertEquals(1, tally.duplicates)
    }

    @Test
    fun `全都在书架`() {
        val tally = BatchImports.tally(
            picked = listOf("a", "b"),
            existing = setOf("a", "b"),
            limit = 200,
        )
        assertEquals(0, tally.added)
        assertEquals(2, tally.duplicates)
        assertTrue(tally.isEmpty.not())
    }

    @Test
    fun `同一本被点到两次只算一本`() {
        val tally = BatchImports.tally(
            picked = listOf("a", "a"),
            existing = emptySet(),
            limit = 200,
        )
        assertEquals(1, tally.added)
        assertEquals(0, tally.duplicates)
    }

    @Test
    fun `同一本既重复点又在书架里`() {
        val tally = BatchImports.tally(
            picked = listOf("a", "a", "b"),
            existing = setOf("a"),
            limit = 200,
        )
        assertEquals(1, tally.added)
        assertEquals(1, tally.duplicates)
    }

    @Test
    fun `超上限时算被挤掉的本数`() {
        val tally = BatchImports.tally(
            picked = listOf("a", "b", "c"),
            existing = setOf("x", "y"),
            limit = 4,
        )
        assertEquals(3, tally.added)
        assertEquals(1, tally.dropped)
    }

    @Test
    fun `刚好到上限不挤掉`() {
        val tally = BatchImports.tally(
            picked = listOf("a"),
            existing = setOf("x", "y"),
            limit = 3,
        )
        assertEquals(1, tally.added)
        assertEquals(0, tally.dropped)
    }

    @Test
    fun `书架本来就满且全是重复时不挤掉`() {
        val tally = BatchImports.tally(
            picked = listOf("x", "y"),
            existing = setOf("x", "y"),
            limit = 2,
        )
        assertEquals(0, tally.added)
        assertEquals(2, tally.duplicates)
        assertEquals(0, tally.dropped)
    }

    @Test
    fun `没选任何书`() {
        val tally = BatchImports.tally(picked = emptyList(), existing = setOf("x"), limit = 200)
        assertTrue(tally.isEmpty)
    }
}
