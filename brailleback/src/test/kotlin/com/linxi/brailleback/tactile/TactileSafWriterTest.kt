/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 触觉 SAF 原子写盘的字节校验：短于 BMP 文件头一律判无效，避免半成品落盘。
 */

package com.linxi.brailleback.tactile

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TactileSafWriterTest {

    @Test
    fun emptyOrShortBytesAreInvalid() {
        assertFalse(TactileSafWriter.isValidBmp(ByteArray(0)))
        assertFalse(TactileSafWriter.isValidBmp(ByteArray(TactileSafWriter.BMP_HEADER_MIN - 1)))
    }

    @Test
    fun headerLengthBytesAreValid() {
        assertTrue(TactileSafWriter.isValidBmp(ByteArray(TactileSafWriter.BMP_HEADER_MIN)))
        assertTrue(TactileSafWriter.isValidBmp(ByteArray(TactileSafWriter.BMP_HEADER_MIN + 1024)))
    }
}
