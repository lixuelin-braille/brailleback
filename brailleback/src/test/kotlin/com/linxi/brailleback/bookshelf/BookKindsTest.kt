/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 书架类型与来源判定单测：扩展名粗分、记录优先、URI 前缀。
 *
 * 守的是用户听得到的口径：音乐/数学通道不能被扩展名粗分改回去，
 * content:// 带查询串也得认出是内容来源。
 */

package com.linxi.brailleback.bookshelf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BookKindsTest {

    @Test
    fun `musicxml 扩展名判为音乐`() {
        assertEquals(BookKind.MUSIC, BookKinds.of("musicxml", null))
    }

    @Test
    fun `xml 扩展名粗分为音乐`() {
        assertEquals(BookKind.MUSIC, BookKinds.of("xml", null))
    }

    @Test
    fun `brf 扩展名判为盲文`() {
        assertEquals(BookKind.BRAILLE, BookKinds.of("brf", null))
    }

    @Test
    fun `brl bdo bdoc 也都是盲文`() {
        assertEquals(BookKind.BRAILLE, BookKinds.of("brl", null))
        assertEquals(BookKind.BRAILLE, BookKinds.of("bdo", null))
        assertEquals(BookKind.BRAILLE, BookKinds.of("bdoc", null))
    }

    @Test
    fun `txt 其余文档归为普通文档`() {
        assertEquals(BookKind.DOCUMENT, BookKinds.of("txt", null))
        assertEquals(BookKind.DOCUMENT, BookKinds.of("docx", null))
        assertEquals(BookKind.DOCUMENT, BookKinds.of("", null))
    }

    @Test
    fun `记着数学时扩展名不覆盖`() {
        // 数学文档没有扩展名特征：.docx 被数学通道打开过就记 MATH，粗分不许改回去。
        assertEquals(BookKind.MATH, BookKinds.of("docx", BookKind.MATH))
    }

    @Test
    fun `记着音乐时扩展名不覆盖`() {
        assertEquals(BookKind.MUSIC, BookKinds.of("txt", BookKind.MUSIC))
    }

    @Test
    fun `大写扩展名也认`() {
        assertEquals(BookKind.MUSIC, BookKinds.of("MusicXML", null))
        assertEquals(BookKind.BRAILLE, BookKinds.of("BRF", null))
    }

    @Test
    fun `书架卡片只给特殊类型标类型标签`() {
        assertFalse(BookKind.DOCUMENT.showsKindLabelOnShelfCard())
        assertTrue(BookKind.MUSIC.showsKindLabelOnShelfCard())
        assertTrue(BookKind.MATH.showsKindLabelOnShelfCard())
        assertTrue(BookKind.BRAILLE.showsKindLabelOnShelfCard())
    }

    @Test
    fun `content uri 带查询串仍是内容来源`() {
        assertEquals(BookSource.CONTENT, BookKinds.sourceOf("content://x/y.txt?q=1"))
        assertEquals(BookSource.CONTENT, BookKinds.sourceOf("content://a/b.brf#frag"))
    }

    @Test
    fun `file uri 与其余 uri 来源`() {
        assertEquals(BookSource.FILE, BookKinds.sourceOf("file:///sdcard/书.txt"))
        assertEquals(BookSource.OTHER, BookKinds.sourceOf("mailto:book@example.com"))
        assertEquals(BookSource.OTHER, BookKinds.sourceOf(""))
    }
}
