/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback.compose

import com.linxi.brailleback.BrailleExportFormat
import com.linxi.brailleback.export.ExportFormatCatalog
import com.linxi.brailleback.export.ExportSettingsModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 导出格式目录的纯逻辑单测：序号与格式必须一一对应，越界回落 BRF。 */
class ExportFormatCatalogTest {

    @Test
    fun formatsFollowEnumDeclarationOrder() {
        assertEquals(BrailleExportFormat.entries, ExportFormatCatalog.formats)
    }

    @Test
    fun pickIndexMapsToSameFormat() {
        assertEquals(BrailleExportFormat.BRF, ExportFormatCatalog.formatAt(0))
        assertEquals(BrailleExportFormat.BRL, ExportFormatCatalog.formatAt(1))
        assertEquals(BrailleExportFormat.UNICODE_TXT, ExportFormatCatalog.formatAt(2))
        // 汉字版排在 Unicode 盲文后面、原文件另存前面：都是文本类，越靠前越常用。
        assertEquals(BrailleExportFormat.HANZI_TXT, ExportFormatCatalog.formatAt(3))
        assertEquals(BrailleExportFormat.ORIGINAL, ExportFormatCatalog.formatAt(4))
        // 目录页排在最后：它是独立 BRF，与四种正文导出不是同一类。
        assertEquals(BrailleExportFormat.TOC_BRF, ExportFormatCatalog.formatAt(5))
    }

    @Test
    fun outOfRangeIndexFallsBackToBrf() {
        assertEquals(BrailleExportFormat.BRF, ExportFormatCatalog.formatAt(-1))
        assertEquals(BrailleExportFormat.BRF, ExportFormatCatalog.formatAt(6))
        assertEquals(BrailleExportFormat.BRF, ExportFormatCatalog.formatAt(99))
    }

    @Test
    fun everyFormatAppearsExactlyOnce() {
        val labels = ExportFormatCatalog.formats
        // 三种盲文编码 + 汉字版 + 原文件另存 + 目录页
        assertEquals(6, labels.size)
        assertEquals(labels.toSet().size, labels.size)
        BrailleExportFormat.entries.forEach { format ->
            val picks = BrailleExportFormat.entries.indices.count {
                ExportFormatCatalog.formatAt(it) == format
            }
            assertEquals("格式 $format 在弹窗里只能出现一次", 1, picks)
        }
    }

    private fun source(path: String): String {
        val candidates = listOf(File(path), File("..", path), File("../..", path))
        return candidates.firstOrNull { it.isFile }?.readText()
            ?: error("找不到 $path（cwd=${System.getProperty("user.dir")}）")
    }

    @Test
    fun batchUsesUnifiedSettingsInsteadOfItsOwnFormatAndWrapCopies() {
        val batch = source("brailleback/src/main/java/com/linxi/brailleback/batch/BatchExportActivity.kt")
        assertFalse("批量页不得再接收书架另传的格式 extra", batch.contains("EXTRA_FORMAT"))
        assertFalse("批量页不得再自读旧折行偏好", batch.contains("storedWrapMode"))
        assertFalse("批量页不得再自写一份页眉翻译", batch.contains("private fun headerProvider"))
        assertTrue("批量格式必须来自统一导出计划", batch.contains(".takeIf { BatchFormats.supports(it) }"))
        assertTrue("批量折行必须来自统一导出计划", batch.contains("wrapMode = plan.wrapMode"))
        assertTrue("批量页眉必须走公共页眉生成器", batch.contains("exportPageHeader(translator"))
        assertTrue("批量入口不得再带格式参数", !batch.contains("items: List<BatchItem>,\n            format"))

        val shelf = source("brailleback/src/main/java/com/linxi/brailleback/compose/BookshelfController.kt")
        assertTrue("书架批量选格式必须写回统一设置",
            shelf.contains("ExportSettingsStore.put(activity, ExportSettingId.FORMAT"))
        assertFalse("书架不得再自维护一份格式标签映射", shelf.contains("private fun formatLabelRes"))
        assertFalse("书架不得再自维护一份格式说明映射", shelf.contains("private fun formatDescRes"))
        assertFalse("书架批量入口不得再向批量页传格式",
            shelf.contains("BatchExportActivity.intentOf(activity, picks, format"))
        val screen = source("brailleback/src/main/java/com/linxi/brailleback/compose/BookshelfScreen.kt")
        assertTrue("书架批量格式弹窗必须复用阅读器同一个 ListDialog",
            screen.contains("is BookshelfDialog.BatchFormat -> ListDialog(")
        )
        val readerFormat = source("brailleback/src/main/java/com/linxi/brailleback/ReaderExportFormat.kt")
        assertTrue("阅读器折行也必须来自统一导出计划",
            readerFormat.contains("exportPlan().wrapMode"))
    }

    @Test
    fun entriesAreSingleSourceForSettingsAndBatch() {
        assertEquals(
            ExportFormatCatalog.entries.map { it.key },
            ExportSettingsModel.FORMATS.map { it.first },
        )
        assertTrue(ExportFormatCatalog.entries
            .filterNot { it.batchable }
            .all { it.format == BrailleExportFormat.TOC_BRF })
        assertEquals(
            ExportFormatCatalog.entries.map { it.settingsLabel },
            ExportSettingsModel.FORMATS.map { it.second },
        )
        assertEquals(
            listOf(
                BrailleExportFormat.BRF,
                BrailleExportFormat.BRL,
                BrailleExportFormat.UNICODE_TXT,
                BrailleExportFormat.HANZI_TXT,
                BrailleExportFormat.ORIGINAL,
            ),
            ExportFormatCatalog.batchEntries.map { it.format },
        )
        assertTrue(ExportFormatCatalog.batchEntries.all { it.batchable })
        assertEquals(
            ExportFormatCatalog.entries.size,
            ExportFormatCatalog.entries.map { it.key }.toSet().size,
        )
    }
}
