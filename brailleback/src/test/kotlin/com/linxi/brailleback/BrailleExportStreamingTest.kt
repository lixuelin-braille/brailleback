/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 流式导出（EXP-01）契约：
 * - `exportStreaming` 逐段交给 sink 的拼回结果，必须与 `export` 整份导出**逐字节一致**，
 *   三类计数也一致；BRF / BRL / UNICODE_TXT 三条通道都要钉住。
 * - 协作式取消：`isCancelled` 返回真后在下一个段落 / 分页 / 批次边界抛
 *   [ExportCancelledException]，不再继续产出。
 */

package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrailleExportStreamingTest {

    private fun cell(dots: Int): Char = (0x2800 + dots).toChar()
    private val blank = cell(0)

    /** 40 行、每行几组实方 + 空方，带少量空行与 7/8 点，足够折行与分页。 */
    private val stream = buildString {
        repeat(40) { index ->
            if (index % 7 == 3) append("\n")
            append(cell(1).toString().repeat(4)).append(blank)
            append(cell(2).toString().repeat(4)).append(blank)
            append(cell(3).toString().repeat(4))
            if (index % 11 == 5) append(cell(64))
            append("\n")
        }
    }

    private fun digits(page: Int) =
        "⠼" + page.toString().map { "⠚⠁⠃⠉⠙⠑⠋⠛⠓⠊"[it - '0'] }.joinToString("")

    private fun collect(
        format: BrailleExportFormat,
        geometry: PageGeometry,
        wrapMode: BrailleWrapMode,
        header: Boolean,
        rules: BrailleBreakRules? = null,
        listCells: Set<Int> = emptySet(),
    ): Pair<String, BrailleExportResult> {
        val parts = ArrayList<String>()
        val result = BrailleExporter.exportStreaming(
            stream, format, geometry, wrapMode, rules,
            pageHeader = if (header) ::digits else null,
            listCells = listCells,
        ) { text -> parts += text }
        return parts.joinToString("") to result
    }

    @Test
    fun brfStreamingMatchesExportBytes() {
        val geometries = listOf(
            PageGeometry(16, 25), PageGeometry(40, 25), PageGeometry(30, 3),
        )
        for (geometry in geometries) {
            for (mode in BrailleWrapMode.entries) {
                for (header in listOf(false, true)) {
                    val expected = BrailleExporter.export(
                        stream, BrailleExportFormat.BRF, geometry, mode,
                        pageHeader = if (header) ::digits else null)
                    val (actual, result) = collect(
                        BrailleExportFormat.BRF, geometry, mode, header)
                    val label = "$geometry/$mode/header=$header"
                    assertEquals("$label 内容不一致", expected.content, actual)
                    assertEquals("$label 不可映射计数", expected.unmappableCells, result.unmappableCells)
                    assertEquals("$label 丢弃计数", expected.droppedChars, result.droppedChars)
                    assertEquals("$label 八点计数", expected.eightDotCells, result.eightDotCells)
                }
            }
        }
    }

    @Test
    fun brlStreamingMatchesExportBytes() {
        for (geometry in listOf(PageGeometry(20, 25), PageGeometry(30, 25))) {
            for (mode in BrailleWrapMode.entries) {
                val expected = BrailleExporter.export(
                    stream, BrailleExportFormat.BRL, geometry, mode)
                val (actual, result) = collect(BrailleExportFormat.BRL, geometry, mode, false)
                assertEquals("$geometry/$mode BRL 内容不一致", expected.content, actual)
                assertEquals(expected.droppedChars, result.droppedChars)
                assertEquals(expected.eightDotCells, result.eightDotCells)
            }
        }
    }

    @Test
    fun txtStreamingMatchesExportBytes() {
        val expected = BrailleExporter.export(stream, BrailleExportFormat.UNICODE_TXT)
        val (actual, result) = collect(
            BrailleExportFormat.UNICODE_TXT, PageGeometry.Default, BrailleWrapMode.WORD, false)
        assertEquals("TXT 内容不一致", expected.content, actual)
        assertEquals(expected.droppedChars, result.droppedChars)
        assertEquals(expected.eightDotCells, result.eightDotCells)
    }

    @Test
    fun cancelledBrfAbortsAfterFirstPage() {
        val geometry = PageGeometry(20, 2)
        var pages = 0
        val thrown = try {
            BrailleExporter.exportStreaming(
                stream, BrailleExportFormat.BRF, geometry, BrailleWrapMode.WORD,
                isCancelled = { pages >= 1 },
            ) { pages++ }
            null
        } catch (e: ExportCancelledException) {
            e
        }
        assertTrue("取消必须抛 ExportCancelledException", thrown is ExportCancelledException)
        assertTrue("第一页已落地后才中止", pages >= 1)
    }

    @Test
    fun cancelledBeforeAnyOutputThrows() {
        val parts = ArrayList<String>()
        val thrown = try {
            BrailleExporter.exportStreaming(
                stream, BrailleExportFormat.BRL, PageGeometry(20, 25), BrailleWrapMode.WORD,
                isCancelled = { true },
            ) { text -> parts += text }
            null
        } catch (e: ExportCancelledException) {
            e
        }
        assertTrue("一进段落边界就应取消", thrown is ExportCancelledException)
        assertTrue("取消时不得写出内容", parts.isEmpty())
    }

    @Test
    fun progressCallbackIsMonotonicAndReachesSourceTotal() {
        val big = buildString {
            repeat(1500) {
                append(cell(1).toString().repeat(5)).append(blank)
                append(cell(2).toString().repeat(5)).append('\n')
            }
        }
        val total = BrailleExporter.normalizeStream(big).length
        for (format in listOf(
            BrailleExportFormat.BRF,
            BrailleExportFormat.BRL,
            BrailleExportFormat.UNICODE_TXT,
        )) {
            val seen = ArrayList<Int>()
            BrailleExporter.exportStreaming(
                big, format, PageGeometry(20, 25), BrailleWrapMode.WORD,
                onProgress = { processed -> seen += processed },
            ) { _ -> }
            assertTrue("$format 应回调进度", seen.isNotEmpty())
            assertEquals("$format 最终进度应等于源总长", total, seen.last())
            assertTrue("$format 进度必须单调不减",
                seen.zipWithNext().all { (a, b) -> b >= a })
        }
    }

    @Test
    fun txtCancellationStillRespectsBatchBoundary() {
        val big = buildString { repeat(20_000) { append(cell(1)) } }
        var calls = 0
        val thrown = try {
            BrailleExporter.exportStreaming(
                big, BrailleExportFormat.UNICODE_TXT,
                isCancelled = { calls >= 1 },
            ) { calls++ }
            null
        } catch (e: ExportCancelledException) {
            e
        }
        assertTrue("文本批次边界应响应取消", thrown is ExportCancelledException)
    }
}
