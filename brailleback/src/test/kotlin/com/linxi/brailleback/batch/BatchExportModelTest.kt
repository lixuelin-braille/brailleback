/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback.batch

import com.linxi.brailleback.BrailleExportFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 批量导出的纯逻辑单测。
 *
 * 钉的是三类口径：哪些格式能批量、文件名怎么拼、重名怎么让路。
 * 这三件事出错的表现都不是「报错」，而是覆盖旧文件、后缀对不上、
 * 或者目录页在批量里全军覆没——用户往往过很久才发现。
 */
class BatchExportModelTest {

    @Test
    fun tocIsNotBatchable() {
        // 目录页要两遍排版（先算页码再排正文），批量里成本翻倍且无目录的书必失败。
        assertFalse(BatchFormats.supports(BrailleExportFormat.TOC_BRF))
        assertEquals(
            listOf(
                BrailleExportFormat.BRF,
                BrailleExportFormat.BRL,
                BrailleExportFormat.UNICODE_TXT,
                BrailleExportFormat.HANZI_TXT,
                BrailleExportFormat.ORIGINAL,
            ),
            BatchFormats.formats,
        )
    }

    @Test
    fun onlyHanziNeedsTranslator() {
        BatchFormats.formats.forEach { format ->
            assertEquals(
                format == BrailleExportFormat.HANZI_TXT,
                BatchFormats.needsTranslator(format),
            )
        }
    }

    @Test
    fun fileNameFollowsFormatExtension() {
        assertEquals("语文第一册.brf", BatchNames.fileName("语文第一册", BrailleExportFormat.BRF))
        assertEquals("语文第一册.brl", BatchNames.fileName("语文第一册", BrailleExportFormat.BRL))
        assertEquals(
            "语文第一册.txt",
            BatchNames.fileName("语文第一册", BrailleExportFormat.UNICODE_TXT),
        )
    }

    @Test
    fun bookNameExtensionIsNotDoubled() {
        // 书架里的名字可能带后缀：主名只留一次，别拼成「书.brf.brf」。
        assertEquals("书.brf", BatchNames.fileName("书.brf", BrailleExportFormat.BRF))
    }

    @Test
    fun originalExportKeepsSourceExtension() {
        assertEquals(
            "书.docx",
            BatchNames.fileName("书", BrailleExportFormat.ORIGINAL, "书.docx"),
        )
        // 后缀取不到像样的（太长、带符号、空）就干脆不带点。
        assertEquals("书", BatchNames.fileName("书", BrailleExportFormat.ORIGINAL, "书"))
        assertEquals("书", BatchNames.fileName("书", BrailleExportFormat.ORIGINAL, "书.x/y"))
    }

    @Test
    fun illegalCharsAreReplaced() {
        assertEquals("a_b.brf", BatchNames.fileName("a/b", BrailleExportFormat.BRF))
    }

    @Test
    fun uniqueAddsSuffixBeforeExtension() {
        assertEquals(
            listOf("书.brf", "书-2.brf", "书-3.brf"),
            BatchNames.unique(listOf("书.brf", "书.brf", "书.brf")),
        )
    }

    @Test
    fun uniqueAvoidsNamesAlreadyInFolder() {
        assertEquals(
            listOf("书-2.brf"),
            BatchNames.unique(listOf("书.brf"), taken = setOf("书.brf")),
        )
    }

    @Test
    fun uniqueKeepsInputOrderAndDistinctNames() {
        val out = BatchNames.unique(listOf("b.brf", "a.brf", "b.brf"))
        assertEquals(listOf("b.brf", "a.brf", "b-2.brf"), out)
    }

    @Test
    fun uniqueHandlesNameWithoutExtension() {
        assertEquals(
            listOf("书", "书-2"),
            BatchNames.unique(listOf("书", "书")),
        )
    }

    @Test
    fun uniqueStaysDistinctWhenSuffixedNameIsAlsoTaken() {
        // 目录里已经有「书-2.brf」时，第二本必须继续往后让，不能撞上它。
        val out = BatchNames.unique(
            listOf("书.brf", "书.brf"),
            taken = setOf("书.brf", "书-2.brf"),
        )
        assertEquals(listOf("书-3.brf", "书-4.brf"), out)
        assertTrue(out.toSet().size == out.size)
    }
}
