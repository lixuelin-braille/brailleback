package com.linxi.brailleback.math

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 省略号：小学除法「商…余」与初中数列都用到。
 *
 * 点位出处是参考实现 Brailix cn_current 实跑结果：`17÷5=3……2` 出
 * `⠼⠁⠛⠲⠼⠑⠶⠼⠉⠐⠐⠐⠐⠐⠐⠀⠼⠃`、`a1+a2+…+an` 出 `⠐⠐⠐`，
 * 即一个省略号三个 ⠐。空格是我们自己的运算符留空口径，点位与参考实现一致。
 */
class MathEllipsisTest {

    private fun braille(source: String): String = MathBraille.encode(source).unicode

    @Test
    fun `小学除法商与余之间的省略号`() {
        assertEquals("⠼⠁⠛⠀⠲⠼⠑⠀⠶⠼⠉⠐⠐⠐⠐⠐⠐⠼⠃", braille("17÷5=3……2"))
    }

    @Test
    fun `数列中间的省略号`() {
        assertEquals("⠰⠁⠼⠁⠀⠖⠰⠁⠼⠃⠀⠖⠐⠐⠐⠖⠰⠁⠝", braille("a1+a2+…+an"))
    }

    @Test
    fun `省略号中点写法与省略号同结果`() {
        assertEquals(braille("a1+a2+…+an"), braille("a1+a2+⋯+an"))
    }

    @Test
    fun `省略号收尾不报错`() {
        assertEquals("⠼⠁⠀⠖⠼⠃⠀⠖⠐⠐⠐", braille("1+2+…"))
    }

    @Test
    fun `MathML 里的省略号`() {
        assertEquals("⠐⠐⠐", braille("<math><mo>…</mo></math>"))
    }
}
