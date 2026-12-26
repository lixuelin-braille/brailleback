package com.linxi.brailleback.math

import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * 254 审查 05-12：MathEncoder / LinearMathParser / ChemFormula 递归深度上限（200 层），
 * 超阈值抛可读错误，防 StackOverflow。
 */
class DepthFix254Test {

    @Test
    fun `MathML 两百层以上 mrow 嵌套抛可读错误而不是栈溢出`() {
        val mathml = "<math>" +
            "<mrow>".repeat(250) + "<mn>1</mn>" + "</mrow>".repeat(250) + "</math>"
        val e = assertThrows(IllegalArgumentException::class.java) { MathBraille.encode(mathml) }
        assert(e.message!!.contains("嵌套过深"))
    }

    @Test
    fun `线性写法两百层以上括号嵌套抛可读错误`() {
        val linear = "(".repeat(250) + "x" + ")".repeat(250)
        val e = assertThrows(IllegalArgumentException::class.java) { MathBraille.encode(linear) }
        assert(e.message!!.contains("嵌套过深"))
    }

    @Test
    fun `化学式两百层以上括号嵌套回退数学通道，不栈溢出`() {
        val chem = "(".repeat(250) + "H" + ")".repeat(250)
        // 化学解析器内部深度超限抛 NotChemFormulaException，被 parseOrNull 吞成 null；
        // 断言不抛 StackOverflow、返回 null 即可。
        assertNull(ChemFormula.parseOrNull(chem))
    }

    @Test
    fun `常规深度公式不受上限影响`() {
        MathBraille.encode("a+(b-c)").unicode
        MathBraille.encode("<math><mrow><msub><mi>x</mi><mn>1</mn></msub></mrow></math>").unicode
    }
}
