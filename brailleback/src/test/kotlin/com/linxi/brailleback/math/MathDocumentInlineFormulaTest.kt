package com.linxi.brailleback.math

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 题目文档里的「行内公式」识别：文字线（中文翻译）与公式线（[MathBraille]）的分界。
 *
 * 两条硬约束：
 * 1. 认得出来的公式必须走公式通道，化学式优先（下标、元素号、数号都对）；
 * 2. 认不出来的（页码 `P12`、图号 `2-1`、纯中文）必须原样退回文字线，不许改字。
 */
class MathDocumentInlineFormulaTest {

    /** 原样返回：用来确认「哪一段没被公式通道接手」。 */
    private val identity = ChineseBrailleProvider { text -> text }

    private fun math(source: String): String = MathBraille.encode(source).unicode

    @Test
    fun `整行化学方程式走化学通道`() {
        assertEquals(
            "⠼⠃⠸⠓⠆⠀⠖⠸⠕⠆⠀⠶⠼⠃⠸⠓⠆⠕",
            MathDocumentBraille.encode("2H2+O2=2H2O", identity),
        )
    }

    @Test
    fun `题干里夹的公式单独出方，前后汉字段原样`() {
        val out = MathDocumentBraille.encode("已知v=s/t，求v", identity)
        assertTrue(out.startsWith("已知 "))
        assertTrue(out.contains(math("v=s/t")))
        assertTrue(out.endsWith("，求v"))
    }

    @Test
    fun `公式两侧已有空格时不重复加空格`() {
        val out = MathDocumentBraille.encode("求 2H2 + O2 = 2H2O 的产量", identity)
        assertEquals("求 " + math("2H2 + O2 = 2H2O") + " 的产量", out)
    }

    @Test
    fun `摄氏度 自带单位写法也接进公式通道`() {
        val out = MathDocumentBraille.encode("沸点100℃", identity)
        assertTrue(out.contains(math("100℃")))
        assertTrue(out.startsWith("沸点 "))
    }

    @Test
    fun `页码与图号不误判`() {
        val source = "见P12页，图2-1，第3题"
        assertEquals(source, MathDocumentBraille.encode(source, identity))
    }

    @Test
    fun `普通句子里的大写字母缩写不误判`() {
        val source = "用PH试纸测酸碱度"
        assertEquals(source, MathDocumentBraille.encode(source, identity))
    }

    @Test
    fun `已经是盲文点位的不重翻`() {
        val out = MathDocumentBraille.encode("面积⠼⠁⠚", identity)
        assertEquals("面积⠼⠁⠚", out)
    }

    @Test
    fun `换行处各自独立判定`() {
        val out = MathDocumentBraille.encode("第一行\nH2O\n第三行", identity)
        assertEquals("第一行\n" + math("H2O") + "\n第三行", out)
    }

    @Test
    fun `空文档不进任何通道`() {
        assertEquals("", MathDocumentBraille.encode("", identity))
    }

    @Test
    fun `物理公式里的汉字下标留在公式通道里`() {
        // 假的翻译服务：每个汉字一方 ⠭，这样汉字下标能整条对上点位。
        val hanzi = ChineseBrailleProvider { text -> "⠭".repeat(text.length) }
        val out = MathDocumentBraille.encode("浮力F浮=ρ液gV排", hanzi)
        // 浮力 → ⠭⠭；F → ⠠⠋；下发 ⠡…收尾 ⠱；= ⠶；ρ → ⠨⠗；g → ⠰⠛；V排 同理。
        assertTrue(out.startsWith("⠭⠭ ⠠⠋⠡⠭⠱⠀⠶⠨⠗⠡⠭⠱"))
        assertTrue(out.endsWith("⠰⠛⠠⠧⠡⠭⠱"))
    }

    @Test
    fun `汉字后面不是公式字符就退回文字线`() {
        assertEquals("速度v很大", MathDocumentBraille.encode("速度v很大", identity))
        assertEquals("用PH试纸测酸碱度", MathDocumentBraille.encode("用PH试纸测酸碱度", identity))
    }

    @Test
    fun `立方根与平均数上划线也进公式通道`() {
        val cube = MathDocumentBraille.encode("∛8=2", identity)
        assertTrue(cube.contains(MathBraille.encode("∛8=2").unicode))

        val bar = MathDocumentBraille.encode("平均数x\u0304=5", identity)
        assertTrue(bar.contains(MathBraille.encode("x\u0304=5").unicode))
        assertTrue(bar.startsWith("平均数"))
    }

    @Test
    fun `题干里的大括号方程组整段进公式通道`() {
        val out = MathDocumentBraille.encode("解方程组{x+y=5; x-y=1}", identity)
        assertTrue(out.contains(MathBraille.encode("{x+y=5; x-y=1}").unicode))
        assertTrue(out.startsWith("解方程组 "))
    }
}
