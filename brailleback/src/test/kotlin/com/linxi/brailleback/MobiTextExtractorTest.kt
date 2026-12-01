package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * Kindle 格式（.mobi / .azw3）取字。
 *
 * 语料自己按 PalmDB + PalmDOC 规范拼出来：本机没有真实 Kindle 书，
 * 但这一段的结构是公开且固定的，用构造样本能覆盖记录表、压缩、加密、双段这几条分支。
 */
class MobiTextExtractorTest {

    @Test
    fun `uncompressed mobi returns its text`() {
        val text = "第一章 盲文的起源\n盲文是路易·布莱叶发明的六点文字。\n"
        val bytes = mobi(text, compression = 1)
        val result = MobiTextExtractor.extract(bytes)
        assertTrue("应当读出正文，实际是 $result", result is MobiTextExtractor.Result.Success)
        assertEquals(text.trim(), (result as MobiTextExtractor.Result.Success).text)
    }

    @Test
    fun `palmdoc compressed records are decoded`() {
        val text = buildString {
            repeat(300) { append("0123456789abcdef") }
            append("\n结束。")
        }
        val bytes = mobi(text, compression = 2)
        val result = MobiTextExtractor.extract(bytes)
        assertTrue(result is MobiTextExtractor.Result.Success)
        assertEquals(text.trim(), (result as MobiTextExtractor.Result.Success).text)
    }

    @Test
    fun `unknown compression is reported as unsupported`() {
        val result = MobiTextExtractor.extract(mobi("随便一段正文", compression = 0x4447))
        assertEquals(MobiTextExtractor.Result.Failure.CompressionUnsupported, result)
        // 0x4448 = 17480 是 HUFF/CDIC，现在会走进解码；样本没有 HUFF 记录，只能算坏书。
        assertEquals(
            MobiTextExtractor.Result.Failure.NotMobi,
            MobiTextExtractor.extract(mobi("随便一段正文", compression = 17480)),
        )
    }

    @Test
    fun `drm protected book is reported as encrypted`() {
        val result = MobiTextExtractor.extract(mobi("正文", compression = 2, encryption = 2))
        assertEquals(MobiTextExtractor.Result.Failure.Encrypted, result)
    }

    @Test
    fun `non mobi bytes are not accepted`() {
        val junk = ByteArray(1024) { (it % 251).toByte() }
        assertEquals(MobiTextExtractor.Result.Failure.NotMobi, MobiTextExtractor.extract(junk))
        assertEquals(
            MobiTextExtractor.Result.Failure.EmptyFile,
            MobiTextExtractor.extract(ByteArray(0)),
        )
    }

    @Test
    fun `truncated file keeps the readable head and is marked incomplete`() {
        // 记录表里后面的偏移落在文件之外：典型的没下载完。前半本照读，
        // 但要标成 truncated 让 UI 提醒「不完整」。
        val text = "正".repeat(9000)
        val full = mobi(text, compression = 1)
        val cut = full.copyOf(full.size / 2)
        val result = MobiTextExtractor.extract(cut)
        assertTrue(result is MobiTextExtractor.Result.Success)
        result as MobiTextExtractor.Result.Success
        assertTrue(result.truncated)
        assertTrue(result.text.startsWith("正"))
        assertTrue(result.text.length in 1 until 9000)
        assertFalse(result.text.contains('\uFFFD'))
    }

    @Test
    fun `truncated file with no usable record fails as incomplete`() {
        // 从头就断：连第一条记录都取不到，只能报不完整。
        val text = "正".repeat(9000)
        val full = mobi(text, compression = 1)
        val cut = full.copyOf(200)
        assertEquals(MobiTextExtractor.Result.Failure.Truncated, MobiTextExtractor.extract(cut))
    }

    @Test
    fun `kf8 file falls back to the second section`() {
        // 双格式 azw3：第一段是 HUFF（读不了），第二段是 PalmDOC 正文。
        val text = "第二代正文：这本是 KF8 版本。"
        val bytes = run { val first = mobi("老格式占位", compression = 17480); first + mobi(text, compression = 2, baseOffset = first.size) }
        val result = MobiTextExtractor.extract(bytes)
        assertTrue("第二段应当能读，实际是 $result", result is MobiTextExtractor.Result.Success)
        assertEquals(text.trim(), (result as MobiTextExtractor.Result.Success).text)
    }

    @Test
    fun `lz77 back reference copies from history`() {
        // 300 个 A 之后用一个距离 300、长度 5 的回溯对，应当补出 5 个 A。
        val payload = ByteArrayOutputStream()
        var remaining = 300
        while (remaining > 0) {
            val chunk = minOf(8, remaining)
            payload.write(chunk)
            repeat(chunk) { payload.write('A'.code) }
            remaining -= chunk
        }
        val pairDistance = 300
        val pairLength = 5
        // 首字节 0x80 | 距离的高 6 位，次字节 = 距离低 5 位 | 长度减 3。
        payload.write(0x80 or (pairDistance shr 5))
        payload.write(((pairDistance and 0x1F) shl 3) or (pairLength - 3))

        val decoded = MobiTextExtractor.decompressPalmDoc(payload.toByteArray())
        assertEquals(305, decoded.size)
        assertTrue(decoded.all { it == 'A'.code.toByte() })
    }

    @Test
    fun `html markup in text records is stripped`() {
        // 真实 Kindle 书的正文记录里装的是 HTML，标签不能进翻译链路。
        val html = "<html><head></head><body><div><p height=\"1em\" width=\"0pt\">第01章</p>" +
            "<p height=\"1em\" width=\"0pt\">她惊叫了一声。</p><br></br></div></body></html>"
        val result = MobiTextExtractor.extract(mobi(html, compression = 2))
        assertTrue(result is MobiTextExtractor.Result.Success)
        val text = (result as MobiTextExtractor.Result.Success).text
        assertEquals("第01章\n她惊叫了一声。", text)
    }

    @Test
    fun `record tail junk beyond recordSize is dropped`() {
        // 真实书里每条记录解压后会多出几个字节的填充垃圾；不按 4096 截断，
        // 每 4096 字节就会错位一次，表现为乱码和标签残片。
        val text = "A".repeat(4096)
        val bytes = mobi(
            text,
            compression = 2,
            padTail = byteArrayOf(0x05, 'X'.code.toByte(), 'X'.code.toByte(),
                'X'.code.toByte(), 'X'.code.toByte(), 'X'.code.toByte()),
        )
        val result = MobiTextExtractor.extract(bytes)
        assertTrue("应当读出正文，实际是 $result", result is MobiTextExtractor.Result.Success)
        val out = (result as MobiTextExtractor.Result.Success).text
        assertEquals(4096, out.length)
        assertTrue(out.all { it == 'A' })
    }

    @Test
    fun `supports kindle suffixes only`() {
        assertTrue(MobiTextExtractor.supports("book.MOBI"))
        assertTrue(MobiTextExtractor.supports("book.azw3"))
        assertTrue(MobiTextExtractor.supports("book.prc"))
        assertTrue(MobiTextExtractor.supports("book.pdb"))
        assertTrue(!MobiTextExtractor.supports("book.epub"))
        assertTrue(!MobiTextExtractor.supports(null))
    }

    @Test
    fun `old palm pdb with textread creator is read as palm doc`() {
        // 老 PDB 电子书：type/creator 是 TEXtREAd，record0 后面没有 MOBI 头，
        // 编码无处可查。正文是 GBK，必须回退到 GBK 才不是乱码。
        val text = "一个谨慎的杀手\n罗塞蒂的餐馆位置很好，位于纽约46街。"
        val result = MobiTextExtractor.extract(
            palmPdb(text.toByteArray(charset("GBK")), compression = 2))
        assertTrue("应当读出正文，实际是 $result", result is MobiTextExtractor.Result.Success)
        assertEquals(text, (result as MobiTextExtractor.Result.Success).text)
    }

    // ------------------------------------------------------------------ 语料

    /** 拼一个老 PDB（TEXtREAd）：PalmDB 头 + 记录表 + 裸 PalmDOC 头 + 正文。 */
    private fun palmPdb(raw: ByteArray, compression: Int): ByteArray {
        val chunks = raw.toList().chunked(4096).map { it.toByteArray() }
        val records = ArrayList<ByteArray>()
        // 只有 16 字节 PalmDOC 头，后面不跟 MOBI 头。
        val doc = ByteArray(16)
        putU16(doc, 0, compression)
        putU32(doc, 4, raw.size)
        putU16(doc, 8, chunks.size)
        putU16(doc, 10, 4096)
        records.add(doc)
        chunks.forEach { records.add(if (compression == 2) lz77Literal(it) else it) }

        val header = ByteArray(78)
        val name = "一个谨慎的杀手".toByteArray(charset("GBK"))
        name.copyInto(header, 0, 0, minOf(31, name.size))
        "TEXtREAd".toByteArray(Charsets.US_ASCII).copyInto(header, 60)
        putU16(header, 76, records.size)

        val entries = ByteArray(records.size * 8)
        var offset = 78 + entries.size
        records.forEachIndexed { index, record ->
            putU32(entries, index * 8, offset)
            offset += record.size
        }
        val out = ByteArrayOutputStream()
        out.write(header)
        out.write(entries)
        records.forEach { out.write(it) }
        return out.toByteArray()
    }

    /** 拼一个最小可用的 MOBI：PalmDB 头 + 记录表 + PalmDOC 头 + 正文记录。 */
    private fun mobi(
        text: String,
        compression: Int,
        encryption: Int = 0,
        baseOffset: Int = 0,
        padTail: ByteArray = ByteArray(0),
    ): ByteArray {
        val raw = text.toByteArray(Charsets.UTF_8)
        val chunks = raw.toList().chunked(4096).map { it.toByteArray() }
        val records = ArrayList<ByteArray>()
        records.add(palmDocHeader(compression, raw.size, chunks.size, encryption))
        chunks.forEach { records.add((if (compression == 2) lz77Literal(it) else it) + padTail) }

        val header = ByteArray(78)
        val name = "MOBI 测试书".toByteArray(Charsets.UTF_8)
        name.copyInto(header, 0, 0, minOf(31, name.size))
        "BOOKMOBI".toByteArray(Charsets.US_ASCII).copyInto(header, 60)
        putU16(header, 76, records.size)

        val entries = ByteArray(records.size * 8)
        var offset = baseOffset + 78 + entries.size
        records.forEachIndexed { index, record ->
            putU32(entries, index * 8, offset)
            offset += record.size
        }

        val out = ByteArrayOutputStream()
        out.write(header)
        out.write(entries)
        records.forEach { out.write(it) }
        return out.toByteArray()
    }
    private fun palmDocHeader(
        compression: Int,
        textLength: Int,
        textRecords: Int,
        encryption: Int,
    ): ByteArray {
        val record = ByteArray(16 + 232)
        putU16(record, 0, compression)
        putU32(record, 4, textLength)
        putU16(record, 8, textRecords)
        putU16(record, 10, 4096)
        putU16(record, 12, encryption)
        "MOBI".toByteArray(Charsets.US_ASCII).copyInto(record, 16)
        putU32(record, 20, 232)
        putU32(record, 24, 2)
        putU32(record, 28, 65001)
        putU32(record, 36, 6)
        return record
    }

    /** 只用「原样块」这条路径编码：每块最多 8 字节，前面放块长。 */
    private fun lz77Literal(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var index = 0
        while (index < data.size) {
            val chunk = minOf(8, data.size - index)
            out.write(chunk)
            out.write(data, index, chunk)
            index += chunk
        }
        return out.toByteArray()
    }

    private fun putU16(target: ByteArray, offset: Int, value: Int) {
        target[offset] = ((value shr 8) and 0xFF).toByte()
        target[offset + 1] = (value and 0xFF).toByte()
    }

    private fun putU32(target: ByteArray, offset: Int, value: Int) {
        target[offset] = ((value shr 24) and 0xFF).toByte()
        target[offset + 1] = ((value shr 16) and 0xFF).toByte()
        target[offset + 2] = ((value shr 8) and 0xFF).toByte()
        target[offset + 3] = (value and 0xFF).toByte()
    }
}




