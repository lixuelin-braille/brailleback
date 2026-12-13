/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 「题目文档 → 虚拟书」的三件套口径：块＝原文一行，盲文格逐格挂到块首下标，
 * 阅读器据此屏幕显示原文、点显器只吃盲文。这里只钉结构与对齐，不测具体点位
 * （点位归 MathBraille / ChemBraille 各自的测试）。
 */

package com.linxi.brailleback.math

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MathBookSourceTest {

    /** 假中文提供者：一段文字出等长的一串点（逐字一方），够用来数格与对齐。 */
    private val fakeChinese = ChineseBrailleProvider { text -> "⠿".repeat(text.count { it != '\n' }) }

    private fun nonNewline(s: String) = s.count { it != '\n' }

    @Test
    fun `每行一块 逐格下标落在本行行首`() {
        val text = "1. 计算 1/2+1/3\n2. 求根号 x 的值\n"
        val book = MathBookSource.build(text, fakeChinese)

        // 行数与源一致：MathDocumentBraille 只按源文本的 '\n' 出 '\n'。
        assertEquals(text.count { it == '\n' }, book.brailleText.count { it == '\n' })
        // 逐格下标与盲文格一一对应（不含换行）。
        assertEquals(nonNewline(book.brailleText), book.cellPositions.size)
        assertTrue(book.cellPositions.isNotEmpty())

        // 第一行的格全部挂在 0 上，第二行的格全部挂在第二行行首（第 1 行长度 + 1）。
        val secondLineStart = text.indexOf('\n') + 1
        val firstLineCells = book.brailleText.substringBefore('\n').length
        assertEquals(0, book.cellPositions.first())
        assertEquals(secondLineStart, book.cellPositions[firstLineCells])
        assertTrue(book.cellPositions.all { it == 0 || it == secondLineStart })
    }

    @Test
    fun `空行留白 不占格`() {
        val text = "题干\n\n选项"
        val book = MathBookSource.build(text, fakeChinese)
        assertEquals(2, book.brailleText.count { it == '\n' })
        assertEquals(nonNewline(book.brailleText), book.cellPositions.size)
        // 最后一行（选项）挂在 "题干\n\n" 之后。
        assertEquals(text.lastIndexOf('\n') + 1, book.cellPositions.last())
    }

    @Test
    fun `空文档不产出`() {
        val book = MathBookSource.build("", fakeChinese)
        assertEquals("", book.brailleText)
        assertEquals(0, book.cellPositions.size)
    }

    @Test
    fun `没有中文提供者时原文行整行算未译出`() {
        val book = MathBookSource.build("甲乙丙\n1/2", null)
        // 有公式的那行能出方，纯汉字那行原样回退，按「未译出」计数。
        assertTrue(book.emptyLines >= 1)
        assertEquals(nonNewline(book.brailleText), book.cellPositions.size)
    }
}
