package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChmTextExtractorTest {

    private fun itsfHeader(
        dirOffset: Long = 0x78,
        dirLen: Long = 0x211C,
        dataOffset: Long = 0x10CC,
        version: Int = 3,
    ): ByteArray {
        val b = ByteArray(0x1200)
        "ITSF".toByteArray().copyInto(b, 0)
        putI32(b, 4, version)
        putI32(b, 8, 0x60)
        putI64(b, 0x48, dirOffset)
        putI64(b, 0x50, dirLen)
        putI64(b, 0x58, dataOffset)
        return b
    }

    private fun putI32(b: ByteArray, at: Int, v: Int) {
        for (i in 0 until 4) b[at + i] = ((v ushr (8 * i)) and 0xFF).toByte()
    }

    private fun putI64(b: ByteArray, at: Int, v: Long) {
        for (i in 0 until 8) b[at + i] = ((v ushr (8 * i)) and 0xFF).toByte()
    }

    @Test
    fun supportsOnlyChmExtension() {
        assertTrue(ChmTextExtractor.supports("本草纲目.CHM"))
        assertTrue(ChmTextExtractor.supports("a.b.chm"))
        assertFalse(ChmTextExtractor.supports("a.chm.txt"))
        assertFalse(ChmTextExtractor.supports("a.umd"))
        assertFalse(ChmTextExtractor.supports(null))
    }

    @Test
    fun rejectsTinyAndNonChm() {
        assertEquals(
            ChmTextExtractor.Result.Failure.NotChm,
            ChmTextExtractor.extract(ByteArray(10)),
        )
        assertEquals(
            ChmTextExtractor.Result.Failure.NotChm,
            ChmTextExtractor.extract(ByteArray(0x200)),
        )
    }

    @Test
    fun rejectsOutOfRangeDirectory() {
        // 目录偏移指到文件末尾之外：不能抛异常，只能报结构坏。
        val b = itsfHeader(dirOffset = 0x7FFF_FFF0L)
        assertEquals(
            ChmTextExtractor.Result.Failure.NotChm,
            ChmTextExtractor.extract(b),
        )
    }

    @Test
    fun rejectsNonItspDirectory() {
        val b = itsfHeader()
        "XXXX".toByteArray().copyInto(b, 0x78)
        assertEquals(
            ChmTextExtractor.Result.Failure.NotChm,
            ChmTextExtractor.extract(b),
        )
    }

    @Test
    fun rejectsUnsupportedVersion() {
        val b = itsfHeader(version = 1)
        assertEquals(
            ChmTextExtractor.Result.Failure.NotChm,
            ChmTextExtractor.extract(b),
        )
    }

    @Test
    fun truncatedLzxHeaderReturnsFailureWithoutAioobe() {
        // 截断到只剩两字节的 LZX 流：位流读取与 32 位读取都要显式判失败，不能抛 AIOOBE。
        val decoder = LzxDecoder(15)
        val out = ByteArray(1024)
        assertFalse(decoder.decompress(byteArrayOf(0, 0), 0, 2, out, 1024))
    }

    @Test
    fun truncatedLzxUncompressedBlockReturnsFailure() {
        // 块类型 3（不压缩）但源数据不足 4 字节：readLe32 应返回 null 并判失败。
        val decoder = LzxDecoder(15)
        val out = ByteArray(1024)
        assertFalse(decoder.decompress(byteArrayOf(0, 0x60), 0, 2, out, 1024))
    }
}