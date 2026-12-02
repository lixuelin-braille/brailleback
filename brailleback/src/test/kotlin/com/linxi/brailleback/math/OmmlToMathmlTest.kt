/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * OMML → MathML 结构测试（纯 JVM）。
 */

package com.linxi.brailleback.math

import org.junit.Assert.assertTrue
import org.junit.Test

class OmmlToMathmlTest {

    private fun omath(inner: String): String = """
        <m:oMath xmlns:m="http://schemas.openxmlformats.org/officeDocument/2006/math">
          $inner
        </m:oMath>
    """.trimIndent()

    private fun text(value: String): String =
        "<m:r><m:t>$value</m:t></m:r>"

    @Test
    fun `根号转 mroot 并交给数学通道`() {
        val omml = omath(
            "<m:rad><m:e>${text("x")}</m:e><m:deg>${text("3")}</m:deg></m:rad>"
        )
        val mathml = OmmlToMathml.convert(omml)
        assertTrue(mathml, mathml.contains("<mroot>"))
        assertTrue(mathml, mathml.contains("<mi>x</mi>"))
        assertTrue(mathml, mathml.contains("<mn>3</mn>"))
        assertTrue(MathBraille.encode(mathml).unicode.isNotBlank())
    }

    @Test
    fun `矩阵转 mtable`() {
        val omml = omath(
            """
            <m:m>
              <m:mr><m:e>${text("1")}</m:e><m:e>${text("2")}</m:e></m:mr>
              <m:mr><m:e>${text("3")}</m:e><m:e>${text("4")}</m:e></m:mr>
            </m:m>
            """.trimIndent()
        )
        val mathml = OmmlToMathml.convert(omml)
        assertTrue(mathml, mathml.contains("<mtable>"))
        assertTrue(mathml, mathml.contains("<mtr>"))
        assertTrue(mathml, mathml.contains("<mtd>"))
    }

    @Test
    fun `求和转上下限结构`() {
        val omml = omath(
            """
            <m:nary>
              <m:naryPr><m:chr m:val="∑"/></m:naryPr>
              <m:sub>${text("i=1")}</m:sub>
              <m:sup>${text("n")}</m:sup>
              <m:e>${text("a")}</m:e>
            </m:nary>
            """.trimIndent()
        )
        val mathml = OmmlToMathml.convert(omml)
        assertTrue(mathml, mathml.contains("<munderover>"))
        assertTrue(mathml, mathml.contains("<mo>∑</mo>"))
    }
}
