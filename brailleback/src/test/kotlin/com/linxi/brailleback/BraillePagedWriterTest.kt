/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 分页产出器必须和 `BrailleExporter.export()` **逐字节一致**：
 * 批量改用逐页写盘之后，阅读器单本导出仍走老路径，两条路一旦有半个字节差，
 * 用户就会看到「同一本书批量导的和大厅导的不一样」。所以这里铺多种版面 + 折行 + 页眉组合，
 * 把「页用 FF 拼回去」的整份内容与 `export()` 的输出直接比对。
 */

package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Test

class BraillePagedWriterTest {

    /** 40 行、每行六组四点 + 空方，长度足够在窄版面里折行；带少量空行与 7/8 点。 */
    private val stream = buildString {
        repeat(40) { index ->
            if (index % 7 == 3) append("\n")
            append("⠁⠁⠁⠁ ⠃⠃⠃⠃ ⠉⠉⠉⠉ ⠙⠙⠙⠙ ⠑⠑⠑⠑ ⠋⠋⠋⠋")
            if (index % 11 == 5) append("⠿⡀") // 8 点：会被计成不可映射/八点
            append("\n")
        }
    }

    private fun digits(page: Int) = "⠼" + page.toString().map { "⠚⠁⠃⠉⠙⠑⠋⠛⠓⠊"[it - '0'] }.joinToString("")

    private fun assemble(pages: List<String>): String = pages.joinToString("\u000C\r\n")

    private fun check(
        geometry: PageGeometry,
        wrapMode: BrailleWrapMode,
        header: Boolean,
    ) {
        val streamIn = BrailleExporter.normalizeStream(stream)
        val pageHeader: ((Int) -> String)? = if (header) ::digits else null
        val expected = BrailleExporter.export(
            streamIn, BrailleExportFormat.BRF, geometry, wrapMode,
            rules = null, pageHeader = pageHeader, listCells = emptySet())

        val pages = ArrayList<String>()
        val writer = BraillePagedWriter(
            geometry = geometry,
            wrapMode = wrapMode,
            rules = null,
            pageHeader = pageHeader,
            listCells = emptySet(),
        ) { _, text -> pages += text }
        writer.feed(streamIn)
        writer.finish()

        val label = "${geometry.columns}方×${geometry.linesPerPage}行/$wrapMode/页眉=$header"
        assertEquals("$label 页数不一致", expected.content.count { it == '\u000C' } + 1, pages.size)
        assertEquals("$label 内容不一致", expected.content, assemble(pages))
        assertEquals("$label 不可映射计数", expected.unmappableCells, writer.unmappable)
        assertEquals("$label 丢弃字符计数", expected.droppedChars, writer.dropped)
        assertEquals("$label 八点计数", expected.eightDotCells, writer.eightDot)
    }

    @Test
    fun `16 方窄版面与导出器逐字节一致`() {
        check(PageGeometry(16, 25), BrailleWrapMode.CELL, header = false)
    }

    @Test
    fun `40 方按词折行与导出器逐字节一致`() {
        check(PageGeometry(40, 25), BrailleWrapMode.WORD, header = false)
    }

    @Test
    fun `带页码页眉且每页只有 3 行时逐字节一致`() {
        check(PageGeometry(30, 3), BrailleWrapMode.WORD, header = true)
    }

    @Test
    fun `每页 1 行且带页眉（保底一行正文）也一致`() {
        check(PageGeometry(20, 1), BrailleWrapMode.CELL, header = true)
    }

    @Test
    fun `分块喂入不改变结果`() {
        val geometry = PageGeometry(32, 20)
        val streamIn = BrailleExporter.normalizeStream(stream)
        val expected = BrailleExporter.export(
            streamIn, BrailleExportFormat.BRF, geometry, BrailleWrapMode.WORD,
            rules = null, pageHeader = null, listCells = emptySet())

        val pages = ArrayList<String>()
        val writer = BraillePagedWriter(geometry, BrailleWrapMode.WORD, null, null) { _, text ->
            pages += text
        }
        // 每 97 个字符喂一次：行会被切断，靠 writer 自己攒。
        streamIn.chunked(97).forEach { writer.feed(it) }
        writer.finish()
        assertEquals(expected.content, assemble(pages))
    }
}