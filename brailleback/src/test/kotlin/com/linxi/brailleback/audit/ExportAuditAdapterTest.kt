/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 体检适配层单测：全部走真实 BrailleLineWrap 折行，不 mock 折行结果，
 * 断言的是「导出的真实行列」经适配后能触发 / 不触发对应检查。
 */

package com.linxi.brailleback.audit

import com.linxi.brailleback.BrailleWrapMode
import com.linxi.brailleback.CellSource
import com.linxi.brailleback.PageGeometry
import com.linxi.brailleback.SourceSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportAuditAdapterTest {

    private val blank = '\u2800'

    private fun cell(dots: Int): Char = (0x2800 + dots).toChar()

    /** 一格对应一个源字符，位置取给定下标。 */
    private fun src(text: String, pos: Int): CellSource =
        CellSource(SourceSpan(pos, pos + 1, text), text)

    @Test
    fun `按真实折行重建的行永远不超过版面行宽，不误报超宽行`() {
        // 12 个四格词，词间一个空方：共 59 格，30 方版面折成 2 行。
        val stream = List(12) { cell(1).toString().repeat(4) }.joinToString(blank.toString())
        val input = ExportAuditAdapter.build(
            stream = stream,
            geometry = PageGeometry(30, 25),
            wrapMode = BrailleWrapMode.WORD,
        )

        val lines = input.paragraphs.flatten()
        assertEquals(2, lines.size)
        assertTrue("折行结果不得越过版面行宽", lines.all { it.text.length <= 30 })
        // 超宽行是折行函数的回归护栏：真实折行下不该响。
        assertEquals(0, BrailleAudit.audit(input).countByKind(AuditIssueKind.OVERWIDE_LINE))
    }

    @Test
    fun `段落末行只剩一格时报末行孤字并带页行号`() {
        // 三格、行宽两格：硬切成两行，末行只剩一格。
        val stream = cell(1).toString().repeat(3)
        val report = BrailleAudit.audit(
            ExportAuditAdapter.build(stream, PageGeometry(2, 25), BrailleWrapMode.WORD),
        )

        assertEquals(1, report.countByKind(AuditIssueKind.ORPHAN_LINE))
        val issue = report.issues.single()
        assertEquals(1, issue.page)
        assertEquals(2, issue.line)
        assertTrue(issue.message.contains("第 1 段末行只剩 1 个字"))
    }

    @Test
    fun `逐格源区间可把行首闭标点映射回原文并报避头点违例`() {
        // 甲 ␣ ，乙 —— 行宽两格，第二行恰好从闭标点「，」起头。
        val stream = "${cell(1)}$blank${cell(3)}${cell(4)}"
        val input = ExportAuditAdapter.build(
            stream = stream,
            geometry = PageGeometry(2, 25),
            wrapMode = BrailleWrapMode.WORD,
            cellSources = listOf(src("甲", 0), CellSource.NONE, src("，", 1), src("乙", 2)),
        )

        assertEquals("，乙", input.paragraphs[0][1].sourceText)
        val report = BrailleAudit.audit(input)
        assertEquals(1, report.countByKind(AuditIssueKind.PUNCTUATION_AVOIDANCE))
        val issue = report.issues.single()
        assertEquals(1, issue.page)
        assertEquals(2, issue.line)
        assertTrue(issue.message.contains("行首为闭标点"))
    }

    @Test
    fun `干净的三段流不报任何问题且页行号按版面切分`() {
        val stream = (1..3).joinToString("\n") { cell(it).toString().repeat(4) }
        val input = ExportAuditAdapter.build(
            stream = stream,
            geometry = PageGeometry(30, 2),
            wrapMode = BrailleWrapMode.WORD,
        )

        val report = BrailleAudit.audit(input)
        assertTrue(report.isClean)
        assertEquals(3, input.paragraphs.size)
        assertEquals(1, input.paragraphs[0].single().page)
        // 每页两行：第二段落在本页第 2 行。
        assertEquals(2, input.paragraphs[1].single().lineInPage)
        // 每页两行：第三行落在第 2 页第 1 行。
        assertEquals(2, input.paragraphs[2].single().page)
        assertEquals(1, input.paragraphs[2].single().lineInPage)
        // 没给逐格源区间时整列给 null，不按字数猜原文。
        assertNull(input.paragraphs[0].single().sourceText)
    }
}
