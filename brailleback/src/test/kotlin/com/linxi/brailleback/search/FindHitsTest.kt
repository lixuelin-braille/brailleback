/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 书内查找纯函数的契约：中文命中、ASCII 大小写折叠、重叠命中、空查询、超长截断。
 */

package com.linxi.brailleback.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FindHitsTest {

    @Test
    fun `中文按原样逐字命中`() {
        val hits = FindHits.hits("春天来了，春天又来了", "春天")
        assertEquals(2, hits.size)
        assertEquals(0, hits[0].charOffset)
        assertEquals(5, hits[1].charOffset)
        assertEquals("", hits[0].contextBefore)
        assertEquals("来了，春天又来了", hits[0].contextAfter)
    }

    @Test
    fun `前后文按 contextChars 截取且不越界`() {
        val text = "0123456789目标abcdefghij"
        val hit = FindHits.hits(text, "目标", contextChars = 4).single()
        assertEquals("6789", hit.contextBefore)
        assertEquals("abcd", hit.contextAfter)
    }

    @Test
    fun `ASCII 大小写不敏感而中文不受影响`() {
        val hits = FindHits.hits("Hello HELLO 你好", "hello")
        assertEquals(2, hits.size)
        assertEquals(0, hits[0].charOffset)
        assertEquals(6, hits[1].charOffset)
        // 中文查询不因 ASCII 折叠而误命中
        assertTrue(FindHits.hits("Hello", "你好").isEmpty())
    }

    @Test
    fun `重叠命中全部保留`() {
        // 「重重」在「重重重」里从 0 与 1 各命中一次。
        val hits = FindHits.hits("重重重", "重重")
        assertEquals(2, hits.size)
        assertEquals(listOf(0, 1), hits.map { it.charOffset })
    }

    @Test
    fun `空查询返回空`() {
        assertTrue(FindHits.hits("任何正文", "").isEmpty())
        assertTrue(FindHits.hits("", "任何").isEmpty())
        assertTrue(FindHits.find("任何正文", "").let { it.hits.isEmpty() && !it.truncated })
    }

    @Test
    fun `超过上限截断并标记`() {
        val text = "a".repeat(FindHits.MAX_HITS + 37)
        val result = FindHits.find(text, "a")
        assertEquals(FindHits.MAX_HITS, result.hits.size)
        assertTrue(result.truncated)
        // 序号连续、偏移就是原文位置
        assertEquals(0, result.hits.first().index)
        assertEquals(FindHits.MAX_HITS - 1, result.hits.last().index)
        assertEquals(FindHits.MAX_HITS - 1, result.hits.last().charOffset)
    }

    @Test
    fun `刚好到上限不算截断`() {
        val text = "a".repeat(FindHits.MAX_HITS)
        val result = FindHits.find(text, "a")
        assertEquals(FindHits.MAX_HITS, result.hits.size)
        assertFalse(result.truncated)
    }

    @Test
    fun `上下文里的换行折成空格`() {
        val hit = FindHits.hits("上一行\n目标\n下一行", "目标", contextChars = 5).single()
        assertEquals("上一行", hit.contextBefore)
        assertEquals("下一行", hit.contextAfter)
    }
}
