package com.linxi.brailleback.math

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 弧号 `⌒`（U+2312）：几何「弦AB所对的弧AB」「同弧上的圆周角」要用。
 *
 * 点位出处是彗光「数学」通道实跑：单独 `⌒` 出 `⠀⠀⠫⠥`、`⌒AB` 出
 * `⠀⠀⠫⠥⠠⠠⠁⠃`（两个 ⠠ 是它的写法，我们按自己的字母前缀口径只发一个）。
 * 同批 `⌓` `⍟` `⌁` `😀` 全部出空，因此这不是未知字符兜底，而是真表项。
 *
 * 表内实现：裸点位 ⠥(1-4-6)，`role = shape` 且 `indicator = "symbol"`，
 * 渲染层先发 ⠫ 再发 ⠥，合计 ⠫⠥ 两方；与 ∠（⠫⠪）、⊙（⠫⠂）同一条路。
 */
class MathArcTest {

    private fun braille(source: String): String = MathBraille.encode(source).unicode

    @Test
    fun `弧号加两个字母`() {
        assertEquals("⠫⠥⠠⠁⠃", braille("⌒AB"))
    }

    @Test
    fun `两个弧号相等`() {
        assertEquals("⠫⠥⠠⠁⠃⠀⠶⠫⠥⠠⠉⠙", braille("⌒AB=⌒CD"))
    }

    @Test
    fun `弧号在算式中间`() {
        assertEquals("⠠⠁⠃⠀⠖⠫⠥⠠⠉⠙⠀⠶⠼⠃", braille("AB+⌒CD=2"))
    }

    @Test
    fun `MathML 里的弧号`() {
        assertEquals("⠫⠥⠠⠁⠃", braille("<math><mrow><mo>⌒</mo><mi>A</mi><mi>B</mi></mrow></math>"))
    }

    @Test
    fun `弧号与角号同前缀 ⠫`() {
        val arc = braille("⌒AB")
        val angle = braille("∠A")
        assertEquals(arc.take(1), angle.take(1))
        assertEquals("⠫", arc.take(1))
    }
}
