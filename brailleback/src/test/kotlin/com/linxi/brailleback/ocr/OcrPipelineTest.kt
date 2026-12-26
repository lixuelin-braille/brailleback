package com.linxi.brailleback.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 字符表解析、CTC 解码、检测后处理、行拼接的纯逻辑回归。 */
class OcrPipelineTest {

    private val dict = OcrDictionary.parse(
        """
        PostProcess:
          name: CTCLabelDecode
          character_dict:
          - a
          - b
          - ''''
          - 中
        next: 1
        """.trimIndent(),
    )

    @Test
    fun dictionaryParsesQuotedAndPlainEntries() {
        assertEquals(4, dict.size)
        assertEquals("a", dict.charAt(1))
        assertEquals("'", dict.charAt(3))
        assertEquals("中", dict.charAt(4))
        // 表尾之外的那一类就是空格；blank 与越界下标都返回空串。
        assertEquals(" ", dict.charAt(5))
        assertEquals("", dict.charAt(0))
    }

    @Test
    fun dictionaryKeepsFullWidthSpaceEntry() {
        // small 档字符表的第 1749 项就是一个全角空格；按 Kotlin 默认 trim 会把它
        // 吃掉、退化成空串，那一类字符就识别不出来。
        val fullWidth = "\u3000"
        val parsed = OcrDictionary.parse(
            "PostProcess:\n  character_dict:\n  - a\n  - $fullWidth\n  - b\nnext: 1\n",
        )
        assertEquals(3, parsed.size)
        assertEquals(fullWidth, parsed.charAt(2))
    }

    @Test
    fun ctcCollapsesRepeatsAndDropsBlanks() {
        // 4 步、5 类：blank0 a1 b2 '3 中4
        val logits = floatArrayOf(
            0.9f, 0.1f, 0f, 0f, 0f, // blank
            0.1f, 0.8f, 0f, 0f, 0f, // a
            0.1f, 0.8f, 0f, 0f, 0f, // a（重复，合并）
            0.1f, 0f, 0.7f, 0f, 0f, // b
        )
        val text = CtcDecoder.decode(logits, 4, 5, dict)
        assertEquals("ab", text.text)
        assertTrue(text.confidence > 0.7f)
    }

    @Test
    fun ctcKeepsSameCharSplitByBlank() {
        val logits = floatArrayOf(
            0.1f, 0.8f, 0f, 0f, 0f, // a
            0.9f, 0.1f, 0f, 0f, 0f, // blank
            0.1f, 0.8f, 0f, 0f, 0f, // a
        )
        assertEquals("aa", CtcDecoder.decode(logits, 3, 5, dict).text)
    }

    @Test
    fun postprocessKeepsTextBlocksAndDropsSpecks() {
        val w = 40
        val h = 20
        val map = FloatArray(w * h)
        // 一块 10x4 的文字，概率 0.9
        for (y in 2 until 6) for (x in 3 until 13) map[y * w + x] = 0.9f
        // 一块 2x2 的噪点，面积 4 < MIN_AREA
        for (y in 15 until 17) for (x in 30 until 32) map[y * w + x] = 0.9f
        val boxes = DbPostprocess.boxes(map, w, h, 2f, 2f, w * 2, h * 2)
        assertEquals(1, boxes.size)
        val box = boxes.first()
        assertTrue(box.left < 3 * 2f)
        assertTrue(box.right > 13 * 2f)
        assertTrue(box.top < 2 * 2f)
        assertTrue(box.bottom > 6 * 2f)
    }

    @Test
    fun detSizeFollowsMinAndMaxLimit() {
        val small = OcrPreprocess.detSize(100, 40)
        assertEquals(64, small[1])
        assertTrue(small[0] % 32 == 0)
        val wide = OcrPreprocess.detSize(3000, 100)
        assertEquals(960, wide[0])
        assertEquals(32, wide[1])
        val normal = OcrPreprocess.detSize(900, 260)
        assertEquals(896, normal[0])
        assertEquals(256, normal[1])
    }

    @Test
    fun recWidthKeepsAspectRatioAndCapsAt640() {
        assertEquals(300, OcrPreprocess.recWidth(300, 48))
        assertEquals(640, OcrPreprocess.recWidth(4000, 100))
        assertEquals(640, OcrPreprocess.recWidth(2000, 100))
        assertEquals(96, OcrPreprocess.recWidth(96, 48))
    }

    @Test
    fun rowsGroupByVerticalOverlap() {
        val a = OcrBox(10f, 10f, 60f, 30f, 1f)
        val b = OcrBox(70f, 12f, 120f, 32f, 1f)
        val c = OcrBox(10f, 60f, 100f, 80f, 1f)
        val rows = OcrTextLayout.rows(listOf(b, c, a))
        assertEquals(2, rows.size)
        assertEquals(listOf(a, b), rows[0])
        assertEquals(listOf(c), rows[1])
    }

    @Test
    fun joinAddsSpaceOnlyBetweenAsciiWords() {
        assertEquals("test 123", OcrTextLayout.join(listOf("test", "123")))
        assertEquals("中文内容", OcrTextLayout.join(listOf("中文", "内容")))
    }

    @Test
    fun twoColumnsReadLeftColumnThenRightColumnWithTitleFirst() {
        val title = OcrBox(20f, 10f, 180f, 30f, 1f)
        val left = (0 until 3).map { i ->
            OcrBox(20f, 100f + i * 40f, 80f, 115f + i * 40f, 1f)
        }
        val right = (0 until 3).map { i ->
            OcrBox(120f, 100f + i * 40f, 180f, 115f + i * 40f, 1f)
        }
        val rows = OcrTextLayout.rows((left + right + title).reversed())
        val order = rows.flatten()
        assertEquals(title, order.first())
        assertEquals(left, order.subList(1, 4))
        assertEquals(right, order.subList(4, 7))
    }

    @Test
    fun threeColumnsReadColumnByColumn() {
        val cols = listOf(10f, 75f, 140f)
        val boxes = cols.flatMap { x ->
            (0 until 2).map { i ->
                OcrBox(x, 80f + i * 40f, x + 40f, 95f + i * 40f, 1f)
            }
        }
        val rows = OcrTextLayout.rows(boxes)
        val order = rows.flatten()
        assertEquals(boxes.subList(0, 2), order.subList(0, 2))
        assertEquals(boxes.subList(2, 4), order.subList(2, 4))
        assertEquals(boxes.subList(4, 6), order.subList(4, 6))
        assertEquals(6, rows.size)
    }

    @Test
    fun singleLineWithWideGapIsNotSplitIntoColumns() {
        val a = OcrBox(10f, 100f, 40f, 115f, 1f)
        val b = OcrBox(80f, 100f, 110f, 115f, 1f)
        val rows = OcrTextLayout.rows(listOf(b, a))
        assertEquals(1, rows.size)
        assertEquals(listOf(a, b), rows.first())
    }
}
