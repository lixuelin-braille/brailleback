package com.linxi.brailleback.math

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 题目文档 → 盲文的分段规则。
 *
 * 关键约束：抽取器已经转好的盲文点位必须原样留着（再过一遍中文翻译会被翻烂），
 * 汉字才交翻译链路；换行照旧断行。
 */
class MathDocumentBrailleTest {

    /** 每个汉字一个 ⠿，用来确认「哪一段走了翻译、翻了几段」。 */
    private val fakeProvider = ChineseBrailleProvider { text -> "⠿".repeat(text.length) }

    @Test
    fun `已有盲文点位原样通过`() {
        val spy = ChineseBrailleProvider { throw AssertionError("盲文段不该送翻译") }
        assertEquals("⠼⠁⠂⠒", MathDocumentBraille.encode("⠼⠁⠂⠒", spy))
    }

    @Test
    fun `汉字按段送翻译，空结果原样保留`() {
        assertEquals("⠿⠿⠿", MathDocumentBraille.encode("三角形", fakeProvider))

        val silent = ChineseBrailleProvider { "" }
        assertEquals("三角形", MathDocumentBraille.encode("三角形", silent))
    }

    @Test
    fun `没有提供者时汉字原样保留`() {
        assertEquals("已知 x", MathDocumentBraille.encode("已知 x", null))
    }

    @Test
    fun `题干与公式混排时只翻汉字段`() {
        val source = "已知⠼⠁，求面积"
        assertEquals("⠿⠿⠼⠁⠿⠿⠿⠿", MathDocumentBraille.encode(source, fakeProvider))
    }

    @Test
    fun `换行保留且拆开句子`() {
        val source = "第一题\n第二题"
        val out = MathDocumentBraille.encode(source, fakeProvider)
        assertEquals("⠿⠿⠿\n⠿⠿⠿", out)
        assertTrue(out.contains('\n'))
    }

    @Test
    fun `空文档不进翻译`() {
        var called = false
        val provider = ChineseBrailleProvider { called = true; "" }
        assertEquals("", MathDocumentBraille.encode("", provider))
        assertFalse(called)
    }
}
