package com.linxi.brailleback.math

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 一到九年级数理化常见写法的覆盖回归。
 *
 * 这批用例来自「各年级真题实测」暴露的踩坑点：整串小数、隐式乘号、前导负号、
 * 悬空单位符号，以及表里没有 ℃ / ″ / µ 时的同义展开。
 */
class MathGradeCoverageTest {

    private fun braille(source: String): String = MathBraille.encode(source).unicode

    // ------------------------------------------------------------------ 数字

    @Test
    fun `整串小数按数字内部小数点出方`() {
        // ⠼ 数字符号 + 0 + 小数点(⠂) + 2 + 5，小数点不再补发数字符号。
        assertEquals("⠼⠚⠂⠃⠑", braille("<math><mn>0.25</mn></math>"))
    }

    @Test
    fun `千分位按数字内部千分位出方`() {
        assertEquals("⠼⠁⠄⠃⠉⠙", braille("<math><mn>1,234</mn></math>"))
    }

    @Test
    fun `科学计数法整条可用`() {
        assertEquals(
            "⠼⠁⠂⠑⠀⠦⠼⠁⠚⠌⠒",
            braille("<math><mn>1.5</mn><mo>×</mo><msup><mn>10</mn><mn>3</mn></msup></math>"),
        )
    }

    // ------------------------------------------------------------------ 线性写法

    @Test
    fun `线性隐式乘号 3x`() {
        assertEquals("⠼⠉⠰⠭⠀⠖⠼⠃⠀⠶⠼⠓", braille("3x+2=8"))
    }

    @Test
    fun `线性隐式乘号 括号与函数`() {
        assertEquals("⠼⠃⠣⠼⠉⠀⠖⠼⠙⠜", braille("2(3+4)"))
        assertEquals("⠼⠃⠫⠎⠣⠰⠭⠜", braille("2sin(x)"))
    }

    @Test
    fun `线性前导负号`() {
        assertEquals("⠤⠼⠃", braille("-2"))
    }

    @Test
    fun `线性负号在括号里`() {
        assertEquals("⠣⠤⠼⠉⠜⠰⠭⠀⠖⠼⠃⠀⠶⠼⠓", braille("(-3)x+2=8"))
    }

    @Test
    fun `线性悬空单位符号`() {
        assertEquals("⠼⠙⠑⠐⠴", braille("45°"))
        assertEquals("⠼⠃⠑⠼⠚⠴", braille("25%"))
    }

    @Test
    fun `分数比加减优先`() {
        assertEquals("⠼⠁⠆⠀⠖⠼⠉", braille("1/2+3"))
    }

    // ------------------------------------------------------------------ 同义展开

    @Test
    fun `摄氏度展开为度符号加 C`() {
        val celsius = braille("<math><mn>20</mn><mo>℃</mo></math>")
        val explicit = braille("<math><mn>20</mn><mo>°</mo><mi>C</mi></math>")
        assertEquals(explicit, celsius)
        assertEquals("⠼⠃⠚⠐⠴⠠⠉", celsius)
    }

    @Test
    fun `角度秒展开为两个分符号`() {
        assertEquals(
            "⠼⠉⠚⠐⠴⠼⠁⠑⠨⠔⠃⠚⠨⠔⠨⠔",
            braille("<math><mn>30</mn><mo>°</mo><mn>15</mn><mo>′</mo><mn>20</mn><mo>″</mo></math>"),
        )
    }

    @Test
    fun `微符号与希腊 mu 同结果`() {
        assertEquals(
            braille("<math><mi>μ</mi><mi>m</mi></math>"),
            braille("<math><mi>µ</mi><mi>m</mi></math>"),
        )
    }

    @Test
    fun `教材乘号点与数学点乘同结果`() {
        // 教材排版写 `x²·x³`（U+00B7），表收的是 `⋅`（U+22C5），读音与含义一致。
        assertEquals(
            braille("<math><msup><mi>x</mi><mn>2</mn></msup><mo>⋅</mo><msup><mi>x</mi><mn>3</mn></msup></math>"),
            braille("<math><msup><mi>x</mi><mn>2</mn></msup><mo>·</mo><msup><mi>x</mi><mn>3</mn></msup></math>"),
        )
    }

    @Test
    fun `没有表项的圆心与弧仍然报错`() {
        // 中国盲文表里没有 ⊙ / ⌒，这里不编点位：宁可报错，也不能让读者读到错方。
        val circle = assertThrows(IllegalArgumentException::class.java) {
            braille("<math><mo>⊙</mo><mi>O</mi></math>")
        }
        assertTrue(circle.message.orEmpty().contains("⊙"))
        val arc = assertThrows(IllegalArgumentException::class.java) {
            braille("<math><mo>⌒</mo><mi>AB</mi></math>")
        }
        assertTrue(arc.message.orEmpty().contains("⌒"))
    }

    // ------------------------------------------------------------------ 物理与化学

    @Test
    fun `物理常用公式`() {
        assertEquals("⠨⠗⠀⠶⠰⠍⠳⠠⠧", braille("<math><mi>ρ</mi><mo>=</mo><mfrac><mi>m</mi><mi>V</mi></mfrac></math>"))
        assertEquals("⠠⠎⠀⠶⠨⠏⠰⠗⠌⠆", braille("<math><mi>S</mi><mo>=</mo><mi>π</mi><msup><mi>r</mi><mn>2</mn></msup></math>"))
    }

    @Test
    fun `化学方程式`() {
        assertEquals(
            "⠼⠃⠠⠓⠡⠆⠀⠖⠠⠕⠡⠆⠀⠒⠕⠼⠃⠠⠓⠡⠆⠕",
            braille("<math><mn>2</mn><msub><mi>H</mi><mn>2</mn></msub><mo>+</mo><msub><mi>O</mi><mn>2</mn></msub><mo>→</mo><mn>2</mn><msub><mi>H</mi><mn>2</mn></msub><mi>O</mi></math>"),
        )
    }
}
