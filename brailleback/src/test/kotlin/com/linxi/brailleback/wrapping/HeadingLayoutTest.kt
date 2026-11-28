package com.linxi.brailleback.wrapping

import com.googlecode.eyesfree.braille.translate.TranslationResult
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * 标题居中：左侧补空白方，映射与光标同步平移。
 */
class HeadingLayoutTest {

    private fun translation(cells: ByteArray, cursor: Int = -1): TranslationResult =
        TranslationResult(
            cells = cells,
            textToBraillePositions = IntArray(cells.size) { it },
            brailleToTextPositions = IntArray(cells.size) { it },
            cursorPosition = cursor
        )

    @Test
    fun `centers short heading on display`() {
        val result = HeadingLayout.center(translation(byteArrayOf(1, 2, 3, 4)), 40)

        // (40 - 4) / 2 = 18 方空白，标题从第 18 格开始。
        assertEquals(22, result.cells.size)
        assertEquals(0.toByte(), result.cells[17])
        assertEquals(1.toByte(), result.cells[18])
        assertEquals(4.toByte(), result.cells[21])
        assertArrayEquals(intArrayOf(18, 19, 20, 21), result.textToBraillePositions)
        assertEquals(0, result.brailleToTextPositions[17])
        assertEquals(0, result.brailleToTextPositions[18])
        assertEquals(1, result.brailleToTextPositions[19])
        assertEquals(-1, result.cursorPosition)
    }

    @Test
    fun `cursor shifts with centering`() {
        assertEquals(
            20,
            HeadingLayout.center(translation(byteArrayOf(1, 2, 3, 4), 2), 40).cursorPosition
        )
    }

    @Test
    fun `heading that fills display is unchanged`() {
        val result = HeadingLayout.center(translation(ByteArray(40) { 1 }), 40)
        assertEquals(40, result.cells.size)
        assertEquals(1.toByte(), result.cells[0])
    }

    @Test
    fun `oversized heading is not padded`() {
        val result = HeadingLayout.center(translation(ByteArray(41) { 1 }), 40)
        assertEquals(41, result.cells.size)
    }

    @Test
    fun `empty content and invalid width are unchanged`() {
        val empty = translation(ByteArray(0))
        assertSame(empty, HeadingLayout.center(empty, 40))
        val one = translation(byteArrayOf(1))
        assertSame(one, HeadingLayout.center(one, 0))
    }

    // ---------- 左空下限 4 方（GB/T 44725-2024 4.5.1） ----------

    @Test
    fun `pad of exactly four cells still centers`() {
        // 40 方屏、32 方标题：(40-32)/2 = 4，正好等于下限。
        val result = HeadingLayout.center(translation(ByteArray(32) { 1 }), 40)
        assertEquals(36, result.cells.size)
        assertEquals(1.toByte(), result.cells[4])
    }

    @Test
    fun `pad of three cells falls back to flush left on 20 cell display`() {
        // 20 方屏、14 方标题：居中只能补 3 方，与正文抬头 2 方同档 → 不居中。
        val result = HeadingLayout.center(translation(ByteArray(14) { 1 }), 20)
        assertEquals(14, result.cells.size)
        assertEquals(1.toByte(), result.cells[0])
    }

    @Test
    fun `narrow heading band on twenty cell display is never padded one to three`() {
        // 20 方屏上 13~18 方的标题会算出 1~3 方左空（公众号标题常见长度）。
        // 全部必须顶格，否则与正文抬头两方混为一谈。
        for (n in 13..18) {
            val result = HeadingLayout.center(translation(ByteArray(n) { 1 }), 20)
            assertEquals("n=$n 不应补位", n, result.cells.size)
            assertEquals("n=$n 应顶格", 1.toByte(), result.cells[0])
        }
    }

    @Test
    fun `narrow heading band on forty cell display is never padded one to three`() {
        for (n in 33..38) {
            val result = HeadingLayout.center(translation(ByteArray(n) { 1 }), 40)
            assertEquals("n=$n 不应补位", n, result.cells.size)
        }
    }

    @Test
    fun `short heading on twenty cell display still centers`() {
        // 20 方屏、12 方标题：(20-12)/2 = 4，仍满足下限。
        val result = HeadingLayout.center(translation(ByteArray(12) { 1 }), 20)
        assertEquals(16, result.cells.size)
        assertEquals(1.toByte(), result.cells[4])
    }

    // ---------- 三级以下标题抬头（GB/T 44725-2024 4.5.1） ----------

    @Test
    fun `deep heading is indented instead of centered`() {
        // 同一个 4 方标题：40 方屏上居中是 18 方空白，抬头只有 2 方。
        val centered = HeadingLayout.layout(
            translation(byteArrayOf(1, 2, 3, 4)), 40, HeadingRules.LEVEL_CHAPTER)
        assertEquals(22, centered.cells.size)
        assertEquals(1.toByte(), centered.cells[18])

        val indented = HeadingLayout.layout(
            translation(byteArrayOf(1, 2, 3, 4)), 40, HeadingRules.LEVEL_ORDINAL_PAREN)
        assertEquals("抬头只补 2 方", 6, indented.cells.size)
        assertEquals(0.toByte(), indented.cells[1])
        assertEquals(1.toByte(), indented.cells[2])
        assertArrayEquals(intArrayOf(2, 3, 4, 5), indented.textToBraillePositions)
        // 两格空白方没有对应原文（都记 0），第 3 格才是原文第 2 个字符。
        assertEquals(0, indented.brailleToTextPositions[0])
        assertEquals(0, indented.brailleToTextPositions[1])
        assertEquals(0, indented.brailleToTextPositions[2])
        assertEquals(1, indented.brailleToTextPositions[3])
    }

    @Test
    fun `level boundary is exactly four`() {
        // 三级（第X节）仍居中；四级（第X条 / （一）/ 1.）起抬头。
        val l3 = HeadingLayout.layout(translation(ByteArray(4) { 1 }), 40, HeadingRules.LEVEL_SECTION)
        assertEquals("三级应居中", 22, l3.cells.size)
        for (level in listOf(
            HeadingRules.LEVEL_ORDINAL_CN,
            HeadingRules.LEVEL_ORDINAL_PAREN,
            HeadingRules.LEVEL_ORDINAL_DIGIT,
        )) {
            val r = HeadingLayout.layout(translation(ByteArray(4) { 1 }), 40, level)
            assertEquals("level=$level 应抬头 2 方", 6, r.cells.size)
        }
    }

    @Test
    fun `unknown level zero falls back to centering`() {
        // 语义标题但文字定不出级：0 → 居中，保持加 headingLevel 之前的行为。
        val result = HeadingLayout.layout(translation(ByteArray(4) { 1 }), 40, 0)
        assertEquals(22, result.cells.size)
    }

    @Test
    fun `heading that barely fits is left alone instead of overflowing`() {
        // 19 方标题在 20 方屏上抬头 2 方会变 21 方（超宽），必须原样返回。
        val result = HeadingLayout.layout(
            translation(ByteArray(19) { 1 }), 20, HeadingRules.LEVEL_ORDINAL_DIGIT)
        assertEquals(19, result.cells.size)
        assertEquals(1.toByte(), result.cells[0])
    }

    @Test
    fun `indent shifts cursor too`() {
        val r = HeadingLayout.layout(
            translation(byteArrayOf(1, 2, 3, 4), 2), 40, HeadingRules.LEVEL_ORDINAL_PAREN)
        assertEquals(4, r.cursorPosition)
    }
}
