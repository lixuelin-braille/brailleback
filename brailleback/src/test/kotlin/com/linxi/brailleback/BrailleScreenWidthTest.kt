package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 不同方数点显器上的分页与折行。
 *
 * 点显器是单行的，方数就是「一屏读几方」：16、20、32、40 方都要能读，
 * 换成别的方数就整本重切页。口径：
 * - 页起点严格递增、每屏最多 [unit] 方，切片首尾相接覆盖整条阅读流；
 * - 屏末不留前缀指示符（数字号/大写号/字母号/符号号/强调号），否则下一屏少一个号就读错；
 * - 窄屏回行缩进收缩，至少留 8 方正文。
 */
class BrailleScreenWidthTest {

    private val A = "\u2801"
    private val SIGN_NUMBER = "\u283C" // ⠼ 数号
    private val SIGN_CAPITAL = "\u2820" // ⠠ 大写号
    private val BLANK = "\u2800"

    private val widths = listOf(16, 20, 32, 40)

    private fun chunks(stream: String, unit: Int): List<String> {
        val offs = BrailleFileDecoder.pageOffsets(stream, unit)
        val out = ArrayList<String>(offs.size)
        for (i in offs.indices) {
            val end = if (i == offs.size - 1) stream.length else offs[i + 1]
            out.add(stream.substring(offs[i], end))
        }
        return out
    }

    @Test
    fun `every width slices the stream into contiguous screens`() {
        val text = listOf(
            "⠠⠁⠃⠉⠙⠑⠋⠛⠓⠊⠚⠅⠇⠍⠝⠕⠏⠟⠗⠎⠞⠥⠧⠺⠭⠽⠵",
            "",
            "⠼⠁⠃⠉⠙⠑⠋⠛⠓⠊⠚⠅⠇⠍⠝⠕⠏",
        ).joinToString("\n")
        val stream = BrailleFileDecoder.toReadingStream(text)
        for (w in widths) {
            val cs = chunks(stream, w)
            assertEquals("${w} 方：拼接应还原阅读流", stream, cs.joinToString(""))
            assertTrue("${w} 方：每屏不超过 $w 方", cs.all { it.length <= w })
            assertTrue("${w} 方：应切出多屏", cs.size > 1)
        }
    }

    @Test
    fun `page count grows as the display gets narrower`() {
        val stream = BrailleFileDecoder.toReadingStream(A.repeat(400))
        val p40 = BrailleFileDecoder.pageOffsets(stream, 40).size
        val p32 = BrailleFileDecoder.pageOffsets(stream, 32).size
        val p20 = BrailleFileDecoder.pageOffsets(stream, 20).size
        val p16 = BrailleFileDecoder.pageOffsets(stream, 16).size
        assertTrue("方数越少页越多：$p40/$p32/$p20/$p16",
            p40 < p32 && p32 < p20 && p20 < p16)
    }

    @Test
    fun `screen never ends with a prefix sign`() {
        for (w in widths) {
            // 不加空方，整段是一个长词：只有「屏末不留指示符」这一条能救
            val stream = A.repeat(w - 1) + SIGN_NUMBER + A
            val cs = chunks(stream, w)
            assertFalse("${w} 方：屏末不应是数号，实际 ${cs[0]}",
                cs[0].last() == SIGN_NUMBER[0])
            assertTrue("${w} 方：数号应推到下一屏开头", cs[1].startsWith(SIGN_NUMBER))
        }
    }

    @Test
    fun `chained prefix signs are pushed together`() {
        val w = 20
        val stream = A.repeat(w - 2) + SIGN_CAPITAL + SIGN_CAPITAL + A
        val cs = chunks(stream, w)
        assertFalse("屏末不应是大写号", cs[0].last() == SIGN_CAPITAL[0])
        assertTrue("两个大写号一起推到下一屏", cs[1].startsWith(SIGN_CAPITAL + SIGN_CAPITAL))
    }

    @Test
    fun `hanging indent shrinks on narrow displays`() {
        // 诗歌缩进 4 方、回行空 6 方；12 方屏上 6 方缩进只剩 6 方放字，收缩到 4 方
        val stream = BrailleFileDecoder.toReadingStream(BLANK.repeat(4) + A.repeat(60))
        val lines = BrailleFileDecoder.screenAt(stream, 0, 12, 6).split('\n')
        assertTrue("每行不超过 12 方，实际 $lines", lines.all { it.length <= 12 })
        val hang = lines[1].takeWhile { it == BLANK[0] }.length
        assertEquals("12 方屏回行缩进收缩到 4 方", 4, hang)
    }

    @Test
    fun `hanging indent stays on a 40 cell display`() {
        val stream = BrailleFileDecoder.toReadingStream(BLANK.repeat(4) + A.repeat(200))
        val lines = BrailleFileDecoder.screenAt(stream, 0, 40, 4).split('\n')
        val hang = lines[1].takeWhile { it == BLANK[0] }.length
        assertEquals("标准版面上诗歌回行空 6 方不变", 6, hang)
    }
}
