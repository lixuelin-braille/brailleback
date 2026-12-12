/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * MathML 排版壳归一（`mstyle` / `mpadded` 透明，`mspace` / `mphantom` 丢弃）的单元测试。
 *
 * 这组测试守的是一个很容易被忽略的口径：**剥壳不能改变盲文**。
 * 用户从网页粘来的公式常带一层 `<mstyle displaystyle="true">`，
 * 剥壳前后必须逐方一致；同时不能因为「宽容」就把真结构也放过去——
 * `mstack` 这类仍然要抛异常，宁可失败也不出错盲文。
 */

package com.linxi.brailleback.math

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MathmlNormalizerTest {

    private fun encode(mathml: String): String = MathBraille.encode(mathml).unicode

    private val msup = "<math><msup><mi>x</mi><mn>2</mn></msup></math>"

    @Test
    fun `mstyle 壳剥掉之后盲文一模一样`() {
        val bare = encode(msup)
        assertEquals(
            bare,
            encode("<math><mstyle displaystyle=\"true\"><msup><mi>x</mi><mn>2</mn></msup></mstyle></math>"),
        )
    }

    @Test
    fun `mpadded 与多层壳一起剥干净`() {
        val bare = encode(msup)
        assertEquals(
            bare,
            encode(
                "<math><mstyle mathcolor=\"red\"><mpadded width=\"+1em\">" +
                    "<mstyle><msup><mi>x</mi><mn>2</mn></msup></mstyle>" +
                    "</mpadded></mstyle></math>",
            ),
        )
    }

    @Test
    fun `mspace 只在纸面上占位，盲文里直接消失`() {
        val bare = encode("<math><mrow><mi>a</mi><mo>+</mo><mi>b</mi></mrow></math>")
        assertEquals(
            bare,
            encode("<math><mrow><mi>a</mi><mspace width=\"1em\"/><mo>+</mo><mi>b</mi></mrow></math>"),
        )
        // linebreak="newline" 在盲文这侧同样没有对应物，一并丢掉。
        assertEquals(
            bare,
            encode(
                "<math><mrow><mi>a</mi><mspace linebreak=\"newline\"/>" +
                    "<mo>+</mo><mi>b</mi></mrow></math>",
            ),
        )
    }

    @Test
    fun `mphantom 里的内容不可见，也不该变成盲文`() {
        assertEquals(
            encode("<math><mi>a</mi></math>"),
            encode("<math><mrow><mi>a</mi><mphantom><mi>b</mi></mphantom></mrow></math>"),
        )
    }

    @Test
    fun `带命名空间前缀的写法照样剥壳`() {
        assertEquals(
            encode("<math><mi>a</mi></math>"),
            encode("<m:math><m:mstyle><m:mi>a</m:mi></m:mstyle></m:math>"),
        )
    }

    @Test
    fun `真结构仍然抛异常，不因为宽容而放行`() {
        val e = try {
            encode("<math><mstack><mi>a</mi></mstack></math>")
            null
        } catch (ex: IllegalArgumentException) {
            ex
        }
        assertTrue("mstack 必须继续抛异常", e != null && e.message!!.contains("mstack"))
    }

    @Test
    fun `被截断的标记给出人话错误`() {
        val e = try {
            encode("<math><mfrac><mn>1</mn>")
            null
        } catch (ex: IllegalArgumentException) {
            ex
        }
        assertTrue("必须提示标记不完整：${e?.message}", e != null && e.message!!.contains("不完整"))
    }
}
