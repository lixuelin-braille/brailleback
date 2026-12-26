package com.linxi.brailleback.math

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * 254 审查 05 分区 MathDocumentBraille 修复：
 * - 05-03 行内公式候选段不再被 60 字硬上限一刀切；超长复合公式走公式通道，不翻成汉字；
 * - 05-04 未译候选段计数并记录首个失败样本，便于定位。
 */
class MathDocumentBrailleFix254Test {

    /** 空提供者：文字段原样保留，公式段才会出盲文点位。 */
    private val silent = ChineseBrailleProvider { "" }

    @Test
    fun `05-03 超过原 60 字上限的长复合公式仍走公式通道`() {
        val longFormula = List(40) { "a" }.joinToString("+")
        val report = MathDocumentBraille.encodeWithReport(longFormula, silent)
        assertEquals(0, report.failedCount)
        // 整段没有被退回汉字线：原样字母串不应留在输出里。
        assertFalse(report.text.contains("a+a"))
        assertNotNull(report.text)
    }

    @Test
    fun `05-03 普通长句仍走文字翻译线`() {
        val fake = ChineseBrailleProvider { "⠿".repeat(it.length) }
        val text = "这是一段没有公式的普通长句，用来确认文字段没有被误切成公式候选段。"
        val report = MathDocumentBraille.encodeWithReport(text, fake)
        assertEquals(0, report.failedCount)
        assertFalse(report.text.contains("普通长句"))
    }

    @Test
    fun `05-04 未译公式段计数并记录首个样本`() {
        val report = MathDocumentBraille.encodeWithReport("x=😀", silent)
        assertEquals(1, report.failedCount)
        assertNotNull(report.failedSample)
        assertFalse(report.failedSample!!.isEmpty())
    }

    @Test
    fun `05-04 纯文字不产生未译样本`() {
        val report = MathDocumentBraille.encodeWithReport("三角形面积", silent)
        assertEquals(0, report.failedCount)
        assertEquals(null, report.failedSample)
    }
}
