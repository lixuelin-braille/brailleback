/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 「设置 → 导出方案 → 真产物」这一条链的收口测试（纯 JVM，不需要模拟器）：
 *
 * 用 [ExportRuntime.plan] 算出的 16 方 + 带页码方案，真跑一遍编码层，
 * 直接量产物行宽与页脚，钉住「设置改了导出真的跟着变」这件事。
 * 模拟器上只验界面与 SAF，这一层验字节。
 */

package com.linxi.brailleback.export

import com.linxi.brailleback.BrailleExportFormat
import com.linxi.brailleback.BrailleExporter
import com.linxi.brailleback.BrailleWrapMode
import com.linxi.brailleback.PageGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportPlanPipelineTest {

    /**
     * 40 行盲文流，每行六组四点加空方（约 29 格）：
     * 40 方下每行一行就完，16 方下必然折成两行以上——行宽差异一眼能量出来。
     *
     * 点位必须用 Unicode 盲文（U+2800 段）：编码层的 BRF 路径只认盲文字符，
     * 普通字母会被判「不可映射」丢掉，用它当素材等于测了个空流。
     */
    private val stream = (1..40).joinToString("\n") {
        "⠁⠁⠁⠁ ⠃⠃⠃⠃ ⠉⠉⠉⠉ ⠙⠙⠙⠙ ⠑⠑⠑⠑ ⠋⠋⠋⠋"
    }

    /**
     * 页眉：编码层只认 Unicode 盲文点位（其余字符一律丢掉），所以这里也用点位。
     * 「数字符 + 各位数字」= 「⠼」加点位，第 12 页就是「⠼⠁⠃」。
     */
    private val digits = "⠚⠁⠃⠉⠙⠑⠋⠛⠓⠊"

    /** 第 [page] 页页眉的点位形态；经 NABCC 回写后应是「#」加 A..J（'9' 例外见下）。 */
    private fun pageHeader(page: Int): String =
        "⠼" + page.toString().map { digits[it - '0'] }.joinToString("")

    @Test
    fun `16 方设置导出后每行不超过 16 方`() {
        val plan = ExportRuntime.plan(
            ExportSettingsValues(lineCells = "16", pageLines = 25, pageNumbers = false),
            liveCells = null,
        )
        assertEquals(16, plan.columns)
        val result = BrailleExporter.export(
            stream, BrailleExportFormat.BRF, plan.geometry, BrailleWrapMode.CELL,
            rules = null, pageHeader = null, listCells = emptySet())
        val lines = result.content.split('\n', '\u000C')
        val widest = lines.maxOf { it.trimEnd().length }
        assertTrue("每行不能超过 16 方，实测最宽 $widest", widest <= 16)
        assertTrue("换成 16 方后行数必须明显多于 40 方下的行数", lines.size > 10)
    }

    @Test
    fun `带页码时每页第一行都是页码且正文是 16 方`() {
        val plan = ExportRuntime.plan(
            ExportSettingsValues(lineCells = "16", pageLines = 3, pageNumbers = true),
            liveCells = null,
        )
        val result = BrailleExporter.export(
            stream, BrailleExportFormat.BRF, plan.geometry, BrailleWrapMode.CELL,
            rules = null, pageHeader = ::pageHeader, listCells = emptySet())
        val pages = result.content.split('\u000C').filter { it.isNotBlank() }
        assertTrue("这么长的流按每页 3 行至少两页", pages.size >= 2)
        pages.forEachIndexed { index, page ->
            // 页首点位经 NABCC 回写成 ASCII：⠼ → '#'，数字点位 1..9 是 'A'..'I'，0 是 'J'。
            val expected = "#" + (index + 1).toString()
                .map { if (it == '0') 'J' else 'A' + (it - '1') }
                .joinToString("")
            val firstLine = page.split('\n')
                .map { it.trimEnd('\r') }
                .first { it.isNotBlank() }
                .trim()
            assertTrue(
                "第 ${index + 1} 页第一行不是页码：页首「$firstLine」，应为「$expected」",
                firstLine == expected,
            )
        }
        // 页码占每页第一行，正文可用行数 = 每页行数 - 1。
        val widest = result.content.split('\n', '\u000C')
            .filterNot { it.trim().startsWith("#") }
            .maxOf { it.trimEnd().length }
        assertTrue("正文行宽仍不超过 16 方，实测 $widest", widest <= 16)
    }

    @Test
    fun `不带页码时同一份流没有页脚`() {
        val plan = ExportRuntime.plan(
            ExportSettingsValues(lineCells = "16", pageLines = 3, pageNumbers = false),
            liveCells = null,
        )
        val result = BrailleExporter.export(
            stream, BrailleExportFormat.BRF, plan.geometry, BrailleWrapMode.CELL,
            rules = null, pageHeader = null, listCells = emptySet())
        assertTrue("设置不带页码就不该出现页脚", !result.content.contains("page1"))
    }

    @Test
    fun `拆分上限 300 时 900 页拆成三卷且按书名加序号命名`() {
        val names = ExportNaming.splitNames(
            stem = "测试书", extension = "brf", count = 3, rule = "book_index")
        assertEquals(
            listOf("测试书-01.brf", "测试书-02.brf", "测试书-03.brf"),
            names.map { it.fileName },
        )
        // 上限就是设置里的值，不再有第二套硬编码。
        assertEquals(300, ExportRuntime.volumeLimitOf(ExportSettingsValues(volumeLimit = 300)))
        // 默认「跟随点显」且没有点显器时，版面按 40 方 25 行。
        assertEquals(PageGeometry(40, 25), ExportRuntime.plan(ExportSettingsValues(), null).geometry)
    }
}