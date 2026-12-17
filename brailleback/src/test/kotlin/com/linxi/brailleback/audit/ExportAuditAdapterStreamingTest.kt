/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 流式体检必须与非流式 `build + BrailleAudit.audit` 逐条一致：
 * 同样的折行、页行号、避头尾原文映射、列表缩进、空段与末行孤字。
 */

package com.linxi.brailleback.audit

import com.linxi.brailleback.BrailleWrapMode
import com.linxi.brailleback.CellSource
import com.linxi.brailleback.PageGeometry
import com.linxi.brailleback.SourceSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportAuditAdapterStreamingTest {

    private fun cell(dots: Int): Char = (0x2800 + dots).toChar()
    private val blank = cell(0)

    private fun src(text: String, pos: Int): CellSource =
        CellSource(SourceSpan(pos, pos + 1, text), text)

    private fun assertParity(
        stream: String,
        geometry: PageGeometry,
        wrapMode: BrailleWrapMode,
        cellSources: List<CellSource>? = null,
        sourceText: String? = null,
        coveredChars: Set<Char> = emptySet(),
        listCells: Set<Int> = emptySet(),
        label: String = "",
    ) {
        val expected = BrailleAudit.audit(
            ExportAuditAdapter.build(
                stream = stream,
                geometry = geometry,
                wrapMode = wrapMode,
                cellSources = cellSources,
                sourceText = sourceText,
                coveredChars = coveredChars,
                listCells = listCells,
            ),
        )
        val actual = ExportAuditAdapter.audit(
            stream = stream,
            geometry = geometry,
            wrapMode = wrapMode,
            cellSources = cellSources,
            sourceText = sourceText,
            coveredChars = coveredChars,
            listCells = listCells,
        )
        assertEquals("$label 问题列表必须完全一致", expected, actual)
    }

    @Test
    fun punctuationAndOrphanIssuesMatchBuildAudit() {
        // 行宽两格：甲 ␣ ，乙 —— 第二行恰好从闭标点「，」起头；末行孤字也同时触发。
        val stream = "${cell(1)}$blank${cell(3)}${cell(4)}\n${cell(1)}${cell(1)}${cell(1)}"
        assertParity(
            stream = stream,
            geometry = PageGeometry(2, 25),
            wrapMode = BrailleWrapMode.WORD,
            cellSources = listOf(
                src("甲", 0), CellSource.NONE, src("，", 1), src("乙", 2),
            ),
            label = "punctuation+orphan",
        )
    }

    @Test
    fun crlfEmptyParagraphsTrailingNewlineAndListIndentMatchBuildAudit() {
        // 含 CRLF、中间空段、末尾换行与列表缩进（首行实方格号 2 落在 listCells）。
        val paragraph = "$blank$blank${cell(1).toString().repeat(5)}"
        val stream = "$paragraph\r\n\r\n$paragraph\r\n"
        assertParity(
            stream = stream,
            geometry = PageGeometry(4, 2),
            wrapMode = BrailleWrapMode.WORD,
            listCells = setOf(2),
            label = "crlf/list-indent",
        )
    }

    @Test
    fun uncoveredCharactersMatchWhenCoveredCharsProvided() {
        val stream = (1..3).joinToString("\n") { cell(1).toString().repeat(4) }
        assertParity(
            stream = stream,
            geometry = PageGeometry(30, 2),
            wrapMode = BrailleWrapMode.WORD,
            sourceText = "甲乙\n甲丙\n丁",
            coveredChars = setOf('甲', '乙'),
            label = "uncovered",
        )
    }

    @Test
    fun streamingAuditConsumesParagraphSequenceOnlyOnce() {
        var builds = 0
        val paragraphs = sequence {
            builds++
            yield(
                listOf(
                    AuditLine(1, 1, "⠁⠁⠁"),
                    AuditLine(1, 2, "⠁", sourceText = "甲"),
                ),
            )
            yield(listOf(AuditLine(1, 3, "⠁⠁")))
        }
        val report = BrailleAudit.auditStreaming(
            paragraphs = paragraphs,
            geometry = AuditGeometry(10, 4),
        )
        assertEquals("流式体检只能遍历序列一次", 1, builds)
        assertTrue(report.issues.any { it.kind == AuditIssueKind.ORPHAN_LINE })
    }
}