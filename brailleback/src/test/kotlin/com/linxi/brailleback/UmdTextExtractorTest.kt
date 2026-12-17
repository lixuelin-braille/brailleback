package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater

/**
 * UMD 正文提取。
 *
 * 没有真实 UMD 语料进仓库，这里按《太虚幻境》实测出来的结构自己拼：
 * 魔数 + `23 0B` 正文长度段 + 块头 + zlib 块（UTF-16LE 正文，段落用 U+2029）。
 */
class UmdTextExtractorTest {

    @Test
    fun `text edition returns its paragraphs`() {
        val text = "第四章\u2029\u3000\u3000他走了进去。\u2029\u3000\u3000门在身后关上。"
        val result = UmdTextExtractor.extract(umd(text))
        assertTrue("应当读出正文，实际是 $result", result is UmdTextExtractor.Result.Success)
        val out = (result as UmdTextExtractor.Result.Success).text
        assertEquals("第四章\n\u3000\u3000他走了进去。\n\u3000\u3000门在身后关上。", out)
    }

    @Test
    fun `multi block book keeps every block`() {
        // 正文超过一块 32K 字节：切块后仍然要拼成一整本。
        val para = "\u3000\u3000这是一段用来把正文撑过一块的测试文字。\u2029"
        val text = para.repeat(2000)
        val result = UmdTextExtractor.extract(umd(text))
        assertTrue("应当读出正文，实际是 $result", result is UmdTextExtractor.Result.Success)
        val out = (result as UmdTextExtractor.Result.Success).text
        assertTrue(out.length > 30_000)
        assertTrue(out.contains("测试文字。"))
        assertTrue(!out.contains('\u2029'))
    }

    @Test
    fun `comic edition is rejected`() {
        assertEquals(
            UmdTextExtractor.Result.Failure.Comic,
            UmdTextExtractor.extract(umd("图文并茂", comic = true)),
        )
    }

    @Test
    fun `non umd bytes are rejected`() {
        assertEquals(
            UmdTextExtractor.Result.Failure.NotUmd,
            UmdTextExtractor.extract("这只是一段普通文本".toByteArray()),
        )
    }

    @Test
    fun `umd without readable block is broken`() {
        val junk = ByteArray(4096)
        byteArrayOf(0x89.toByte(), 0x9B.toByte(), 0x9A.toByte(), 0xDE.toByte()).copyInto(junk, 0)
        junk[9] = 1
        assertEquals(UmdTextExtractor.Result.Failure.Broken, UmdTextExtractor.extract(junk))
    }

    @Test
    fun `damaged zlib stream does not hang`() {
        // 只有 0x78 0x9C 头、后面没有压缩数据的截断流：解压必须有限步内判失败，不能空转。
        val junk = ByteArray(18)
        byteArrayOf(0x89.toByte(), 0x9B.toByte(), 0x9A.toByte(), 0xDE.toByte()).copyInto(junk, 0)
        junk[9] = 1
        junk[16] = 0x78
        junk[17] = 0x9C.toByte()
        val result = UmdTextExtractor.extract(junk)
        assertTrue("应当判为失败，实际是 $result", result is UmdTextExtractor.Result.Failure)
    }

    @Test
    fun `supports umd suffix only`() {
        assertTrue(UmdTextExtractor.supports("book.UMD"))
        assertTrue(!UmdTextExtractor.supports("book.pdb"))
        assertTrue(!UmdTextExtractor.supports(null))
    }

    // ------------------------------------------------------------------ 语料
    private fun umd(text: String, comic: Boolean = false): ByteArray {
        val raw = text.toByteArray(Charsets.UTF_16LE)
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 0x9B.toByte(), 0x9A.toByte(), 0xDE.toByte()))
        out.write('#'.code)
        out.write(byteArrayOf(0x01, 0x00, 0x00, 0x08))
        out.write(if (comic) 2 else 1)
        out.write(byteArrayOf(0x3F, 0x4F))
        // 正文长度段：23 0B 00 00 09 + 四字节小端长度
        out.write('#'.code)
        out.write(byteArrayOf(0x0B, 0x00, 0x00, 0x09))
        out.write(intLe(raw.size))
        // 一段 0x84 块头（真实文件里有，解析要能跨过去）
        out.write(byteArrayOf(0x23, 0x84.toByte(), 0x00, 0x01, 0x09))
        out.write(ByteArray(20) { 0x5A })
        // 正文按 32K 切块，每块一个 zlib 流
        var offset = 0
        while (offset < raw.size) {
            val size = minOf(32 * 1024, raw.size - offset)
            out.write(deflate(raw, offset, size))
            offset += size
        }
        return out.toByteArray()
    }

    private fun deflate(source: ByteArray, offset: Int, size: Int): ByteArray {
        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        deflater.setInput(source, offset, size)
        deflater.finish()
        val out = ByteArrayOutputStream(size / 2)
        val buf = ByteArray(4096)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            if (n > 0) out.write(buf, 0, n)
        }
        deflater.end()
        return out.toByteArray()
    }

    private fun intLe(value: Int): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value shr 8) and 0xFF).toByte(),
        ((value shr 16) and 0xFF).toByte(),
        ((value shr 24) and 0xFF).toByte(),
    )
}
