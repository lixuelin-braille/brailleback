/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

import com.linxi.brailleback.audit.ExportAuditAdapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 导出路径的避头尾（GB/T 15720-2008 7.4）。
 *
 * 显示路径早就有避头尾，导出折行只有「往回找空方」，导致同一段文字
 * 屏幕上合规、打印件里闭标点落在行首（docs/153 §3.5 实测 20 方 2 处、40 方 1 处）。
 */
class BrailleExportPunctuationTest {

    private val blank = '\u2800'

    private fun cell(dots: Int): Char = (0x2800 + dots).toChar()

    /** 逐格建伪源信息：第 i 格对应原文第 i 个字符。 */
    private fun sources(stream: String, text: String): List<CellSource> {
        val out = ArrayList<CellSource>(stream.length)
        for (i in stream.indices) {
            val src = text.getOrNull(i)?.toString()
            out.add(
                if (src == null || stream[i] == blank) CellSource.NONE
                else CellSource(SourceSpan(i, i + 1, src), src)
            )
        }
        return out
    }

    @Test
    fun brlExportKeepsClosingPunctuationOffLineStart() {
        val a = cell(1)
        val b = cell(2)
        val comma = cell(3)
        val stream = "$a$a$blank$b$b$blank$comma$b$b"
        val text = "一二 三四 ，五六"
        val geometry = PageGeometry(6, 25)
        val rules = BrailleBreakRules.fromCellSources(stream.length, text, sources(stream, text))

        val plain = BrailleExporter.export(stream, BrailleExportFormat.BRL, geometry)
        val plainLines = plain.content.split("\r\n")
        assertTrue("对照组：没有规则表时第 2 行以闭标点开头",
            plainLines[1].startsWith(comma.toString()))

        val fixed = BrailleExporter.export(
            stream, BrailleExportFormat.BRL, geometry, BrailleWrapMode.WORD, rules)
        val lines = fixed.content.split("\r\n")
        assertFalse("第 2 行不得以闭标点开头", lines[1].startsWith(comma.toString()))
        assertTrue("每行不超列宽", lines.all { it.length <= 6 })
        assertEquals("内容一字不丢", stream, lines.joinToString(""))
    }

    /**
     * BRF 侧单独验一次：导出 BRF 时**空方已被回写成 ASCII 空格**，避头尾靠
     * `blank` 参数找上一处断点。传错空方字符（U+2800 而不是 ' '）就会退不动，
     * 但 BRL 用例完全发现不了，所以这里必须真验一次「第 2 行行首」。
     */
    @Test
    fun brfExportKeepsClosingPunctuationOffLineStart() {
        val a = cell(1)
        val comma = cell(3)
        // 第 5 格是窗口最后一个空方（按词折行就断在这里），第 6 格是闭标点——
        // 这正是「闭标点被顶到下一行行首」的原始形状；第 2 格留着空方，给退行用。
        val stream = "$a$a$blank$a$a$blank$comma$a$a"
        val text = "一二 三四 ，五六"
        val geometry = PageGeometry(6, 25)
        val rules = BrailleBreakRules.fromCellSources(stream.length, text, sources(stream, text))
        // NABCC 里闭标点对应哪个 ASCII 由点位决定，不写死字面量。
        val commaAscii = requireNotNull(BrailleFileDecoder.dotsToAscii(3)) {
            "NABCC 表里找不到点位 12 的映射，本用例前提失效"
        }

        val plain = BrailleExporter.export(stream, BrailleExportFormat.BRF, geometry)
        val plainLines = plain.content.split("\r\n")
        assertTrue("对照组：没有规则表时第 2 行以闭标点开头",
            plainLines[1].startsWith(commaAscii.toString()))

        val fixed = BrailleExporter.export(
            stream, BrailleExportFormat.BRF, geometry, BrailleWrapMode.WORD, rules)
        val lines = fixed.content.split("\r\n")
        assertFalse("第 2 行不得以闭标点开头", lines[1].startsWith(commaAscii.toString()))
        assertTrue("每行不超列宽", lines.all { it.length <= 6 })
        assertEquals("BRF 不增删字符（空格回写前后一致）",
            plainLines.joinToString("").length, lines.joinToString("").length)
    }

    @Test
    fun auditUsesSameWrappingAsExport() {
        // 体检按「没有避头尾」重走一遍，就会把合规的导出行报成行首标点。
        val a = cell(1)
        val b = cell(2)
        val comma = cell(3)
        val stream = "$a$a$blank$b$b$blank$comma$b$b"
        val text = "一二 三四 ，五六"
        val geometry = PageGeometry(6, 25)
        val cellSources = sources(stream, text)
        val rules = BrailleBreakRules.fromCellSources(stream.length, text, cellSources)

        val exported = BrailleExporter.export(
            stream, BrailleExportFormat.BRL, geometry, BrailleWrapMode.WORD, rules)
        val audit = ExportAuditAdapter.build(
            stream, geometry, BrailleWrapMode.WORD, cellSources, text)

        assertEquals("体检行必须与导出行逐行一致",
            exported.content.split("\r\n"),
            audit.paragraphs.flatten().map { it.text })
    }
}
