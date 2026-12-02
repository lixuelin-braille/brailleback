/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 原文件另存的文件名：书名清洗后接时间戳，扩展名只从源文件名里取。
 *
 * 这条路径的意义是「原版」——文件名也得说清是哪本书、哪种格式，
 * 否则一次导出好几个 .brf 之后在文件管理器里根本分不出谁是谁。
 */
class OriginalExportNameTest {

    @Test
    fun keepsSourceExtension() {
        assertEquals(
            "盲文教材20261202_1010.brf",
            originalExportName("盲文教材.brf", "盲文教材.brf", "20261202_1010"),
        )
    }

    @Test
    fun keepsDocxExtensionForSunshineBooks() {
        assertEquals(
            "语文20261202_1010.docx",
            originalExportName("语文.docx", "语文.docx", "20261202_1010"),
        )
    }

    @Test
    fun dropsExtensionWhenSourceNameHasNone() {
        // content:// 的 lastPathSegment 常常没有扩展名，不能把路径片段当后缀。
        assertEquals("book20261202_1010", originalExportName("book", "content://x/y", "20261202_1010"))
        assertEquals("book20261202_1010", originalExportName("book", null, "20261202_1010"))
    }

    @Test
    fun rejectsOverlongOrNonAlnumExtension() {
        assertEquals(
            "book20261202_1010",
            originalExportName("book", "x.verylongextension", "20261202_1010"),
        )
        assertEquals(
            "book20261202_1010",
            originalExportName("book", "x.b r", "20261202_1010"),
        )
        assertEquals(
            "book20261202_1010",
            originalExportName("book", "x.", "20261202_1010"),
        )
    }

    @Test
    fun sanitizesIllegalCharactersInBookName() {
        assertEquals(
            "a_b20261202_1010.brf",
            originalExportName("a/b.brf", "a/b.brf", "20261202_1010"),
        )
    }
}
