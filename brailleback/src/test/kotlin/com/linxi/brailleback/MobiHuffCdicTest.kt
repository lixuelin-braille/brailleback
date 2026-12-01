package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * HUFF/CDIC 解压。
 *
 * 真实 azw3 没法塞进仓库，这里用「全 8 位定长码」的 HUFF 表造样本：
 * 每个字节就是一个码，直接指到 CDIC 词典的第 N 项。定长码覆盖了
 * 窗口滑动、码长查表、词典索引三条主路径；真实文件另在模拟器上验。
 */
class MobiHuffCdicTest {

    @Test
    fun `uniform 8 bit codes map straight to dictionary entries`() {
        val phrases = (0 until 256).map { byteArrayOf(it.toByte()) }
        val decoder = MobiHuffCdic(huffRecord(), listOf(cdicRecord(phrases)))
        val payload = ByteArray(300) { (it % 256).toByte() }
        val out = decoder.decode(payload)
        assertTrue(byteArrayEquals(payload, out))
    }

    @Test
    fun `multi byte phrases are concatenated in order`() {
        // 词典项是两字节，"AB"、"CD"、"EF" 各一项，码 0/1/2 指过去。
        val phrases = listOf("AB", "CD", "EF").map { it.toByteArray(Charsets.US_ASCII) }
        val decoder = MobiHuffCdic(huffRecord(), listOf(cdicRecord(phrases)))
        val text = String(decoder.decode(byteArrayOf(0, 1, 2, 0)), Charsets.US_ASCII)
        assertEquals("ABCDEFAB", text)
    }

    @Test
    fun `trailing extra data is measured from the end`() {
        // EXTH 121 = 0x81：一条尾记录 + 多字节重叠。尾记录从末尾往前读，末字节 0x81
        // 自带高位终止、值 1；再往前的 0x00 是重叠长度位，(0 & 3) + 1 = 1 字节。
        val record = byteArrayOf(1, 2, 3, 0x00, 0x81.toByte())
        assertEquals(2, MobiTextExtractor.trailingBytes(record, 0x81))
        // flags 为 0 时不该剪任何东西。
        assertEquals(0, MobiTextExtractor.trailingBytes(record, 0))
    }

    // ------------------------------------------------------------------ 语料

    /** 256 项全定长 8 位、终结码的 HUFF 记录。 */
    private fun huffRecord(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("HUFF".toByteArray(Charsets.US_ASCII))
        out.write(byteArrayOf(0, 0, 0, 0x18))
        val dict1Offset = 16
        val dict2Offset = dict1Offset + 256 * 4
        out.write(u32(dict1Offset))
        out.write(u32(dict2Offset))
        for (v in 0 until 256) {
            // 码长 8、终结位 0x80，上界字段取 2v：这样字节 v 的码把解出的
            // 词典下标正好落在 v 上（下标 = (上界 - 码) >> 24）。
            out.write(u32((v * 2 shl 8) or 0x80 or 8))
        }
        repeat(64) { out.write(u32(0)) }
        return out.toByteArray()
    }

    /** CDIC 记录：表头 16 字节 + 偏移表 + 每项「2 字节长度 + 数据」。 */
    private fun cdicRecord(phrases: List<ByteArray>): ByteArray {
        val offsets = IntArray(phrases.size)
        var cursor = phrases.size * 2
        phrases.forEachIndexed { i, phrase ->
            offsets[i] = cursor
            cursor += 2 + phrase.size
        }
        val out = ByteArrayOutputStream()
        out.write("CDIC".toByteArray(Charsets.US_ASCII))
        out.write(byteArrayOf(0, 0, 0, 0x10))
        out.write(u32(phrases.size))
        out.write(u32(8))
        offsets.forEach { out.write(u16(it)) }
        phrases.forEach { phrase ->
            // 最高位置 1 = 明文，不置位就是要递归解压的压缩段。
            out.write(u16(phrase.size or 0x8000))
            out.write(phrase)
        }
        return out.toByteArray()
    }

    private fun u16(value: Int) = byteArrayOf((value ushr 8).toByte(), value.toByte())

    private fun u32(value: Int) = byteArrayOf(
        (value ushr 24).toByte(), (value ushr 16).toByte(),
        (value ushr 8).toByte(), value.toByte())

    private fun byteArrayEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        for (i in a.indices) if (a[i] != b[i]) return false
        return true
    }
}
