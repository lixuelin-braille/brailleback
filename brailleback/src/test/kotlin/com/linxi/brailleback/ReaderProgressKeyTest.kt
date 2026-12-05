/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 进度归属：扫描件分批识别时正文落在临时 txt 上（每批一个新 uri），
 * 进度必须记在「原书 uri」上，否则每批从第 1 页开始、书架永远 0%。
 */

package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderProgressKeyTest {

    @Test
    fun logicalUriWinsOverTempTextUri() {
        assertEquals(
            "content://pdf/scan",
            progressKeyUri("content://temp/ocr-1.txt", "content://pdf/scan"),
        )
    }

    @Test
    fun plainBookKeepsItsOwnUri() {
        assertEquals(
            "content://book/novel.txt",
            progressKeyUri("content://book/novel.txt", null),
        )
    }
}
