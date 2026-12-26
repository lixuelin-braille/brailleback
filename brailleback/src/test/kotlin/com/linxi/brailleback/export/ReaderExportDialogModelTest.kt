/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 阅读器导出弹窗索引 → 动作映射、格式 / 方数选项顺序（纯 JVM 单测）。
 * 序号一旦在界面侧被改乱，这里先红，避免「点第 3 条却进了设置页」。
 */

package com.linxi.brailleback.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReaderExportDialogModelTest {

    @Test
    fun `顶层索引映射到动作`() {
        assertEquals(ExportSetupAction.START, ReaderExportDialogModel.actionAt(0))
        assertEquals(ExportSetupAction.FORMAT, ReaderExportDialogModel.actionAt(1))
        assertEquals(ExportSetupAction.CELLS, ReaderExportDialogModel.actionAt(2))
        assertEquals(ExportSetupAction.SETTINGS, ReaderExportDialogModel.actionAt(3))
        assertEquals(ExportSetupAction.DISMISS, ReaderExportDialogModel.actionAt(-1))
        assertEquals(ExportSetupAction.DISMISS, ReaderExportDialogModel.actionAt(4))
        assertEquals(ExportSetupAction.DISMISS, ReaderExportDialogModel.actionAt(99))
    }

    @Test
    fun `格式选项顺序与设置页一致`() {
        assertEquals(
            listOf("brf", "brl", "unicode", "hanzi", "original", "toc"),
            ReaderExportDialogModel.FORMAT_CHOICES,
        )
        assertEquals(
            ExportSettingsModel.FORMATS.map { it.first },
            ReaderExportDialogModel.FORMAT_CHOICES,
        )
    }

    @Test
    fun `格式键与序号双向查找`() {
        assertEquals("brf", ReaderExportDialogModel.formatChoiceKey(0))
        assertEquals("unicode", ReaderExportDialogModel.formatChoiceKey(2))
        assertEquals("toc", ReaderExportDialogModel.formatChoiceKey(5))
        assertNull(ReaderExportDialogModel.formatChoiceKey(6))
        assertNull(ReaderExportDialogModel.formatChoiceKey(-1))

        assertEquals(0, ReaderExportDialogModel.formatChoiceIndex("brf"))
        assertEquals(4, ReaderExportDialogModel.formatChoiceIndex("original"))
        assertEquals(-1, ReaderExportDialogModel.formatChoiceIndex("pdf"))
    }

    @Test
    fun `方数选项顺序固定为跟随 固定档 自定义`() {
        assertEquals(
            listOf("follow", "40", "32", "30", "16", ExportCustomLayout.CUSTOM_KEY),
            ReaderExportDialogModel.CELL_CHOICES,
        )
    }

    @Test
    fun `方数键与序号双向查找`() {
        assertEquals("follow", ReaderExportDialogModel.cellsChoiceKey(0))
        assertEquals("16", ReaderExportDialogModel.cellsChoiceKey(4))
        assertEquals(ExportCustomLayout.CUSTOM_KEY, ReaderExportDialogModel.cellsChoiceKey(5))
        assertNull(ReaderExportDialogModel.cellsChoiceKey(6))
        assertNull(ReaderExportDialogModel.cellsChoiceKey(-1))

        assertEquals(0, ReaderExportDialogModel.cellsChoiceIndex("follow"))
        assertEquals(5, ReaderExportDialogModel.cellsChoiceIndex(ExportCustomLayout.CUSTOM_KEY))
        assertEquals(-1, ReaderExportDialogModel.cellsChoiceIndex("28"))
    }

    @Test
    fun `当前项标签追加当前标注`() {
        assertEquals(
            "每行 28 方（自定义）（当前）",
            ReaderExportDialogModel.markCurrent("每行 28 方（自定义）", "（当前）"),
        )
    }
}