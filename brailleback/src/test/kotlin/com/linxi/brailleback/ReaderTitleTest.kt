/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 阅读器标题（书名）单元测试：只剥已知电子书后缀。
 */

package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderTitleTest {

    @Test
    fun `去掉已知电子书后缀`() {
        assertEquals("识别测试_表格公式", readerBookTitle("识别测试_表格公式.docx"))
        assertEquals("红楼梦", readerBookTitle("红楼梦.epub"))
        assertEquals("readme", readerBookTitle("readme.markdown"))
        assertEquals("盲文入门", readerBookTitle("盲文入门.brf"))
    }

    @Test
    fun `文件名里的点不当扩展名`() {
        assertEquals("第 1.2 章", readerBookTitle("第 1.2 章.txt"))
        assertEquals("v1.2", readerBookTitle("v1.2"))
        assertEquals("资料.2026.12", readerBookTitle("资料.2026.12"))
    }

    @Test
    fun `空名与未知后缀原样返回`() {
        assertEquals("", readerBookTitle(null))
        assertEquals("", readerBookTitle("  "))
        assertEquals("archive.rar", readerBookTitle("archive.rar"))
    }
}
