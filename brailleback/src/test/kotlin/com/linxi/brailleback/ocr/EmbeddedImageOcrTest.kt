/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 嵌图 OCR 条目排版：编号用原始图片下标，跳过空白图不重排序号。
 */

package com.linxi.brailleback.ocr

import org.junit.Assert.assertEquals
import org.junit.Test

class EmbeddedImageOcrTest {

    @Test
    fun entryKeepsOriginalIndexForRecognizedText() {
        assertEquals(
            "第 3 张\n正文内容",
            EmbeddedImageOcr.formatEntry(2, "正文内容"),
        )
    }

    @Test
    fun entryNotesNoTextWithoutRenumbering() {
        assertEquals(
            "第 1 张（未识别到文字）",
            EmbeddedImageOcr.formatEntry(0, ""),
        )
        assertEquals(
            "第 5 张（未识别到文字）",
            EmbeddedImageOcr.formatEntry(4, "   \n "),
        )
    }
}
