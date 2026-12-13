package com.linxi.brailleback.math

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 化学通道回归。
 *
 * 期望值全部取自参考实现（Brailix cn_current）的实跑结果，输入写法按手机输入的
 * 常见形态改写（`\ce{H2SO4}` → `H2SO4`，`->` 与 `=` 两种连接符都收）。
 * 一句话：期望值是「抄来的」，不是「我觉得应该是」。
 */
class ChemBrailleTest {

    private fun braille(source: String): String = MathBraille.encode(source).unicode

    @Test
    fun `硫酸 下标不带上标符号 整串单字母元素只发一次化学式指示符`() {
        assertEquals("⠸⠓⠆⠎⠕⠲", braille("H2SO4"))
    }

    @Test
    fun `简单方程式 系数走数字号 加号与等号留前空方`() {
        val expected = "⠼⠃⠸⠓⠆⠀⠖⠸⠕⠆⠀⠶⠼⠃⠸⠓⠆⠕"
        assertEquals(expected, braille("2H2+O2=2H2O"))
        assertEquals(expected, braille("2H2 + O2 -> 2H2O"))
    }

    @Test
    fun `离子 带电物种逐元素加大写号 电荷用 46 前缀`() {
        assertEquals("⠠⠝⠁⠨⠖⠀⠖⠠⠉⠇⠨⠤", braille("Na+ + Cl-"))
    }

    @Test
    fun `电荷数量 数字号加数字 正电加护栏`() {
        assertEquals("⠠⠍⠛⠨⠼⠃⠠⠖", braille("Mg2+"))
        assertEquals("⠠⠕⠨⠼⠃⠤", braille("O2-"))
    }

    @Test
    fun `气体箭头紧贴化学式`() {
        assertEquals("⠸⠉⠕⠆⠰⠌", braille("CO2↑"))
    }

    @Test
    fun `结晶水 点紧贴 后面系数重发数字号`() {
        assertEquals("⠠⠉⠥⠸⠎⠕⠲⠄⠼⠑⠸⠓⠆⠕", braille("CuSO4.5H2O"))
    }

    @Test
    fun `三键紧贴两侧原子`() {
        assertEquals("⠸⠝⠿⠝", braille("N#N"))
    }

    @Test
    fun `括号组 组内独立判定大小写 括号后跟下标`() {
        assertEquals("⠠⠉⠁⠣⠸⠕⠓⠜⠆", braille("Ca(OH)2"))
    }

    @Test
    fun `多字母元素逐元素加大写号 单字母元素相邻共用一个化学式指示符`() {
        assertEquals(
            "⠠⠋⠑⠆⠠⠕⠒⠀⠖⠼⠉⠸⠉⠕⠀⠶⠼⠃⠠⠋⠑⠀⠖⠼⠉⠸⠉⠕⠆",
            braille("Fe2O3+3CO=2Fe+3CO2"),
        )
    }

    @Test
    fun `物理状态标注 括号加一次拉丁小写前缀`() {
        assertEquals("⠸⠓⠆⠕⠣⠰⠇⠜", braille("H2O(l)"))
    }

    @Test
    fun `物理式子和代数式不认成化学式`() {
        for (text in listOf("P=UI", "v=s/t", "3x+2=8", "x2+y2", "a+b")) {
            assertNull("不该认成化学式：$text", ChemFormula.parseOrNull(text))
        }
        // 认不出来就照旧走数学通道，不能因为多了一条化学通道就报错。
        assertEquals("⠠⠏⠀⠶⠠⠥⠊", braille("P=UI"))
    }

    // ------------------------------------------------ 本轮补的两个缺口符号

    @Test
    fun `比号与冒号同一方 初中比例式可用`() {
        assertEquals("⠼⠉⠒⠼⠙", braille("3:4"))
        assertEquals("⠼⠉⠒⠼⠙", braille("3∶4"))
    }

    @Test
    fun `圆心符号 按同形圆符号口径出方`() {
        assertEquals("⠫⠂⠠⠕", braille("⊙O"))
    }
}
