/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 05-04 补：OMML 退回原因细分（解析失败 / 编码失败 / 空公式）。
 */

package com.linxi.brailleback

import com.linxi.brailleback.EbookTextExtractor.FormulaFallbackReason
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OmmlFormulaFallbackTest {

    private fun omath(inner: String): String = """<m:oMath>$inner</m:oMath>"""

    private fun text(value: String): String = "<m:r><m:t>$value</m:t></m:r>"

    @Test
    fun `01 正常公式不记退回`() {
        val converted = EbookTextExtractor.formulaToBrailleDetailed(
            omath("<m:f><m:num>${text("1")}</m:num><m:den>${text("2")}</m:den></m:f>")
        )
        assertNull(converted.fallback)
        assertTrue(converted.text.isNotBlank())
        assertTrue(converted.text.any { it.code in 0x2800..0x28FF })
    }

    @Test
    fun `02 解析失败但有可见文字时退回文字并标 OMML_CONVERT_FAILED`() {
        // 缺少闭合标签：XML 解析失败；可见文字仍能抠出来，不落空占位。
        val broken = "<m:oMath><m:r><m:t>α+β</m:t></m:r>"
        val converted = EbookTextExtractor.formulaToBrailleDetailed(broken)
        assertEquals("α+β", converted.text)
        assertNotNull(converted.fallback)
        assertEquals(FormulaFallbackReason.OMML_CONVERT_FAILED, converted.fallback?.reason)
        assertEquals(false, converted.fallback?.placeholder)
        assertNotNull("详细原因应带底层异常消息供日志排查", converted.fallback?.detail)
    }

    @Test
    fun `03 解析失败且无可见文字时记空占位与解析原因`() {
        val converted = EbookTextExtractor.formulaToBrailleDetailed("<m:oMath><m:r>")
        assertEquals(EbookTextExtractor.FORMULA_PLACEHOLDER, converted.text)
        assertEquals(FormulaFallbackReason.OMML_CONVERT_FAILED, converted.fallback?.reason)
        assertEquals(true, converted.fallback?.placeholder)
    }

    @Test
    fun `04 空公式记 EMPTY_FORMULA 而不是编码失败`() {
        val converted = EbookTextExtractor.formulaToBrailleDetailed(omath(""))
        assertEquals(EbookTextExtractor.FORMULA_PLACEHOLDER, converted.text)
        assertEquals(FormulaFallbackReason.EMPTY_FORMULA, converted.fallback?.reason)
        assertEquals(true, converted.fallback?.placeholder)
    }

    @Test
    fun `05 MathML 编码失败退回可见文字并标 MATHML_ENCODE_FAILED`() {
        // 汉字 mtext 没有中文提供者时 MathBraille 会抛「文本字符无表项」，与结构解析无关。
        val converted = EbookTextExtractor.formulaToBrailleDetailed(omath(text("浮")))
        assertEquals("浮", converted.text)
        assertEquals(FormulaFallbackReason.MATHML_ENCODE_FAILED, converted.fallback?.reason)
        assertEquals(false, converted.fallback?.placeholder)
        assertTrue(converted.fallback?.detail?.contains("浮") == true)
    }

    @Test
    fun `06 DOCX 抽取结果带上每条公式退回原因`() {
        val body = """
            <w:p><w:r><w:t>公式前</w:t></w:r></w:p>
            <w:p><w:r><w:t>另一段正文</w:t></w:r></w:p>
            <w:p><m:oMath><m:r><m:t>α+β</m:t></m:oMath></w:p>
            <w:p><m:oMath></m:oMath></w:p>
            <w:p><m:oMath><m:r><m:t>浮</m:t></m:r></m:oMath></w:p>
        """.trimIndent()
        val doc = zip("word/document.xml" to
            """<?xml version="1.0" encoding="UTF-8"?><w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:m="http://schemas.openxmlformats.org/officeDocument/2006/math"><w:body>$body</w:body></w:document>""")
        val result = EbookTextExtractor.extract(doc, "formula.docx")
        assertTrue("应抽取成功：$result", result is EbookTextExtractor.Result.Success)
        val success = result as EbookTextExtractor.Result.Success
        assertEquals(
            "每条公式只记一次退回原因（多段正文不能重复计数）",
            listOf(
                FormulaFallbackReason.OMML_CONVERT_FAILED,
                FormulaFallbackReason.EMPTY_FORMULA,
                FormulaFallbackReason.MATHML_ENCODE_FAILED,
            ),
            success.formulaFallbacks.map { it.reason },
        )
        assertTrue("正文仍需保留可见文字", success.text.contains("α+β"))
        assertTrue("空公式正文保留占位", success.text.contains(EbookTextExtractor.FORMULA_PLACEHOLDER))
    }

    @Test
    fun `07 阅读器把公式退回原因拼进题目文档提示`() {
        val reader = projectText("brailleback/src/main/java/com/linxi/brailleback/ReaderMathBook.kt")
        assertTrue(reader.contains("extracted.formulaFallbacks"))
        assertTrue(reader.contains("formulaFallbackNote(formulaFallbacks)"))
        assertTrue(reader.contains("R.string.math_book_formula_fallback"))
        assertTrue(reader.contains("FormulaFallbackReason.OMML_CONVERT_FAILED"))
        assertTrue(reader.contains("FormulaFallbackReason.MATHML_ENCODE_FAILED"))
        assertTrue(reader.contains("FormulaFallbackReason.EMPTY_FORMULA"))
    }

    private fun zip(vararg entries: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, content) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(content.toByteArray(Charsets.UTF_8))
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun projectText(rel: String): String {
        val candidates = listOf(java.io.File(rel), java.io.File("..", rel), java.io.File("../..", rel))
        return candidates.firstOrNull { it.isFile }?.readText() ?: error("找不到 $rel")
    }
}