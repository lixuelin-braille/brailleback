/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 书架显示名与扩展名归一单测：标题优先、去后缀、折叠空白、纯数字兜底。
 *
 * 守的是「念出来像个书名」：导出的「01.musicxml」不能原样念成一串数字，
 * 文件名内部的点号（第1.2章）不能被误当成扩展名剥掉。
 */

package com.linxi.brailleback.bookshelf

import org.junit.Assert.assertEquals
import org.junit.Test

class BookNamesTest {

    @Test
    fun `去掉音乐扩展名留下书名`() {
        assertEquals("书名", BookNames.displayName("书名.musicxml", "musicxml", null))
    }

    @Test
    fun `纯数字名归一为空串`() {
        assertEquals("", BookNames.displayName("1234.musicxml", "musicxml", null))
    }

    @Test
    fun `正文标题优先于文件名`() {
        assertEquals("正文章节", BookNames.displayName("01.musicxml", "musicxml", "正文章节"))
    }

    @Test
    fun `标题空白被折叠`() {
        assertEquals("正文 章节", BookNames.displayName("x", "txt", "  正文  章节  "))
    }

    @Test
    fun `名字内部多空格折叠成单空格`() {
        assertEquals("第 1 章", BookNames.displayName("  第  1  章 ", "txt", null))
    }

    @Test
    fun `只去与扩展名一致的后缀保留内部点号`() {
        assertEquals("第1.2章", BookNames.displayName("第1.2章.txt", "txt", null))
    }

    @Test
    fun `空名归一为空串`() {
        assertEquals("", BookNames.displayName(null, "txt", null))
        assertEquals("", BookNames.displayName("   ", "txt", null))
    }

    @Test
    fun `整串就是扩展名返回空串`() {
        assertEquals("", BookNames.displayName("txt", "txt", null))
    }

    @Test
    fun `扩展名从 uri 末段取小写并剥查询串片段`() {
        assertEquals("txt", BookNames.extOf("content://x/y.txt?q=1#f"))
        assertEquals("musicxml", BookNames.extOf("file:///dir/歌.MusicXML"))
        assertEquals("", BookNames.extOf("content://media/1000000123"))
        assertEquals("", BookNames.extOf(""))
    }

    @Test
    fun `扩展名不匹配时后缀保留`() {
        assertEquals("报告.pdf", BookNames.displayName("报告.pdf", "txt", null))
    }
}
