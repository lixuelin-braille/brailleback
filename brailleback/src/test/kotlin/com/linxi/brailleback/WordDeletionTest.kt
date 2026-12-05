/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 删词：搜索查询串的纯逻辑测试。
 */

package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Test

class WordDeletionTest {

    @Test
    fun removesLastWordAndTrailingSpace() {
        assertEquals("你好 ", WordDeletion.dropLastWord("你好 世界 "))
    }

    /** 中文没有空格分词，整段连续汉字算一个词，一次清空。 */
    @Test
    fun continuousHanIsOneWord() {
        assertEquals("", WordDeletion.dropLastWord("你好世界"))
    }

    @Test
    fun keepsSeparatorBeforeWord() {
        assertEquals("", WordDeletion.dropLastWord("世界"))
        assertEquals("a b ", WordDeletion.dropLastWord("a b c"))
    }

    @Test
    fun emptyOrBlankStaysEmpty() {
        assertEquals("", WordDeletion.dropLastWord(""))
        assertEquals("", WordDeletion.dropLastWord("   "))
    }
}
