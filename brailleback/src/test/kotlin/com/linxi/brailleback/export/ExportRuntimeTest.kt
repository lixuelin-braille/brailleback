/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 「导出设置 → 导出方案」契约（纯 JVM）：
 *
 * 1. 六项里能落到导出参数的四项（格式/每行方数/每页行数/页码）一律以设置为准；
 * 2. 「跟随点显」取实时方数，没连上回落 40 方（不是沿用上次的固定版面）；
 * 3. 设置里 16 方这一档必须真的排成 16 方（旧的页内下限 20 方不能再生效）。
 */

package com.linxi.brailleback.export

import com.linxi.brailleback.BrailleExportFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportRuntimeTest {

    @Test
    fun `默认设置算出的方案与导出默认一致`() {
        val plan = ExportRuntime.plan(ExportSettingsValues(), liveCells = null)
        assertEquals(BrailleExportFormat.BRF, plan.format)
        assertEquals("跟随点显但没连接：回落 40 方", 40, plan.columns)
        assertTrue(plan.followFallback)
        assertNull(plan.liveCells)
        assertEquals(25, plan.linesPerPage)
        assertFalse("页码默认不带", plan.pageNumbers)
    }

    @Test
    fun `跟随点显取实时方数`() {
        val plan = ExportRuntime.plan(ExportSettingsValues(lineCells = "follow"), liveCells = 32)
        assertEquals(32, plan.columns)
        assertEquals(32, plan.liveCells)
        assertFalse(plan.followFallback)
        // 断连后再算一次：立刻回落 40，不留上次的 32。
        val off = ExportRuntime.plan(ExportSettingsValues(lineCells = "follow"), liveCells = null)
        assertEquals(ExportRuntime.FOLLOW_FALLBACK_CELLS, off.columns)
        assertTrue(off.followFallback)
    }

    @Test
    fun `固定方数档真的生效，16 方不再被抬到 20`() {
        val plan = ExportRuntime.plan(
            ExportSettingsValues(lineCells = "16", pageLines = 30, pageNumbers = true),
            liveCells = 32,
        )
        assertEquals("固定档不跟点显器走", 16, plan.columns)
        assertEquals(30, plan.linesPerPage)
        assertTrue(plan.pageNumbers)
        assertNull(plan.liveCells)
        assertFalse(plan.followFallback)
    }

    @Test
    fun `方数与行数越界被钳住`() {
        assertEquals(16, ExportRuntime.columnsOf("16", null).first)
        assertEquals("手填小于 16 的按 16 走", 16, ExportRuntime.columnsOf("8", null).first)
        assertEquals("大于 40 的按 40 走", 40, ExportRuntime.columnsOf("80", null).first)
        // 点显器上报不可信（0 / 8）时不采用，回落 40 方。
        assertTrue(ExportRuntime.columnsOf("follow", 8).second)
        assertEquals(40, ExportRuntime.columnsOf("follow", 8).first)
        // Metec 40+2 三键上报 42 格时，跟随点显按设备实宽 42 导出；80 方机仍不放开。
        assertEquals(42, ExportRuntime.columnsOf("follow", 42).first)
        assertFalse(ExportRuntime.columnsOf("follow", 42).second)
        assertTrue(ExportRuntime.columnsOf("follow", 80).second)
        val tall = ExportRuntime.plan(ExportSettingsValues(pageLines = 999), null)
        assertEquals(ExportRuntime.MAX_SETTINGS_LINES, tall.linesPerPage)
    }

    @Test
    fun `格式键映射到真实格式`() {
        assertEquals(BrailleExportFormat.BRF, ExportRuntime.formatOf("brf"))
        assertEquals(BrailleExportFormat.BRL, ExportRuntime.formatOf("brl"))
        assertEquals(BrailleExportFormat.UNICODE_TXT, ExportRuntime.formatOf("unicode"))
        assertEquals(BrailleExportFormat.HANZI_TXT, ExportRuntime.formatOf("hanzi"))
        assertEquals(BrailleExportFormat.ORIGINAL, ExportRuntime.formatOf("original"))
        assertEquals(BrailleExportFormat.TOC_BRF, ExportRuntime.formatOf("toc"))
        assertEquals("旧值 txt 按 Unicode 盲文文本理解", BrailleExportFormat.UNICODE_TXT,
            ExportRuntime.formatOf("txt"))
        assertEquals("未知值回落 BRF", BrailleExportFormat.BRF, ExportRuntime.formatOf("???"))
        // 设置里每个格式值都必须能映射（不能有「选了没反应」的选项）。
        ExportSettingsModel.FORMATS.forEach { (key, _) ->
            val mapped = ExportRuntime.formatOf(key)
            val expected = when (key) {
                "brf" -> BrailleExportFormat.BRF
                "brl" -> BrailleExportFormat.BRL
                "unicode" -> BrailleExportFormat.UNICODE_TXT
                "hanzi" -> BrailleExportFormat.HANZI_TXT
                "original" -> BrailleExportFormat.ORIGINAL
                "toc" -> BrailleExportFormat.TOC_BRF
                else -> error("未登记的格式键 $key")
            }
            assertEquals("格式值 $key 映射错了", expected, mapped)
        }
    }

    @Test
    fun `拆分方式键映射`() {
        assertEquals(ExportRuntime.SplitUnitKey.PAGE, ExportRuntime.splitUnit("page"))
        assertEquals(ExportRuntime.SplitUnitKey.CELLS, ExportRuntime.splitUnit("cells"))
        assertEquals("未知值按页拆", ExportRuntime.SplitUnitKey.PAGE, ExportRuntime.splitUnit("nope"))
    }
}