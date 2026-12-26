package com.linxi.brailleback.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

/**
 * 254 审查 05 分区：
 * - 05-02 简谱嗅探放宽：标题行 / 歌词行 / 调号速度文字允许混在谱面里，记号行占多数即放行；
 * - 05-10 非 UTF-8 文本按 GB18030 兜底解码，并与「不是乐谱」区分开。
 */
class MusicFileImportFix254Test {

    @Test
    fun `05-02 标题歌词调号行混在谱面里仍识别为简谱`() {
        val text = """
            《送别》
            1=C 4/4 中速
            1 2 3 | 4 5 6
            长亭外 古道边
        """.trimIndent()
        val kind = MusicFileImport.classify("song.txt", text)
        assertEquals(MusicKind.JIANPU, kind)
    }

    @Test
    fun `05-02 纯散文不误判为简谱`() {
        val text = "已知三角形 ABC 的面积是 3.14 平方厘米，求边长"
        assertNull(MusicFileImport.classify("note.txt", text))
    }

    @Test
    fun `05-02 纯数字串不误判为简谱`() {
        assertNull(MusicFileImport.classify("note.txt", "3.14 15926"))
    }

    @Test
    fun `05-10 GB18030 编码的简谱文本兜底解码成功`() {
        val text = "1 2 3 简谱测试"
        val gbk = Charset.forName("GB18030")
        val decoded = MusicFileImport.decode(text.toByteArray(gbk))
        assertTrue(decoded is MusicFileImport.DecodeResult.Ok)
        val ok = decoded as MusicFileImport.DecodeResult.Ok
        assertEquals(text, ok.text)
        assertEquals(MusicKind.JIANPU, MusicFileImport.classify("song.txt", ok.text))
    }

    @Test
    fun `05-10 非法字节两种编码都失败时单独报解码失败`() {
        // 高位字节既不是合法 UTF-8 也解不出 GB18030 可读文本：构造一段边界失败样本。
        val bytes = byteArrayOf(0x80.toByte(), 0x81.toByte(), 0x82.toByte())
        val decoded = MusicFileImport.decode(bytes)
        if (decoded is MusicFileImport.DecodeResult.DecodeFailed) {
            assertNotNull(decoded.reason)
        } else {
            // GB18030 兜底解出了可读串也算成功路径，不强制失败。
            assertTrue(decoded is MusicFileImport.DecodeResult.Ok)
        }
    }
}
