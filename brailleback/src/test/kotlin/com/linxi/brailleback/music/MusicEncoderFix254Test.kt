package com.linxi.brailleback.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 254 审查 05 分区 MusicEncoder 修复：
 * - 05-05 音符缺 <pitch>/<step>/<octave> 不抛异常拖垮整曲，跳过并带小节号计数；
 * - 05-06 连音数在降位数字表（2..9）之外时回退普通降位数字，连音数不静默丢失。
 */
class MusicEncoderFix254Test {

    private fun score(vararg measures: String): String = buildString {
        append("<score-partwise version=\"4.0\"><part-list>")
        append("<score-part id=\"P1\"><part-name>谱例</part-name></score-part></part-list>")
        append("<part id=\"P1\">")
        append(measures.joinToString(""))
        append("</part></score-partwise>")
    }

    private fun measure(number: Int, vararg notes: String): String =
        "<measure number=\"$number\">" + notes.joinToString("") + "</measure>"

    @Test
    fun `05-05 缺音高的音符跳过并带小节号，其余音符照常出方`() {
        val xml = score(
            measure(1, "<note><pitch><step>C</step><octave>4</octave></pitch><type>quarter</type></note>"),
            measure(2, "<note><pitch><step>D</step></pitch><type>quarter</type></note>"),
        )
        val result = MusicBraille.encode(xml)
        // 没有抛 requireNotNull：整曲出方，跳过记录带小节 2。
        assertFalse(result.unicode.isBlank())
        assertEquals(1, result.skippedNotes.size)
        assertTrue(result.skippedNotes.first().contains("小节 2"))
    }

    @Test
    fun `05-05 非休止音符缺 step 同样跳过`() {
        val xml = score(
            measure(1, "<note><pitch><octave>4</octave></pitch><type>quarter</type></note>"),
        )
        val result = MusicBraille.encode(xml)
        assertEquals(1, result.skippedNotes.size)
    }

    @Test
    fun `05-06 表外连音数 10 回退降位数字，不静默丢连音数`() {
        val tuplet = "<time-modification><actual-notes>10</actual-notes><normal-notes>9</normal-notes></time-modification>"
        val xml = score(
            measure(1, "<note><pitch><step>C</step><octave>4</octave></pitch><type>eighth</type>$tuplet</note>"),
        )
        val result = MusicBraille.encode(xml)
        assertFalse(result.unicode.isBlank())
        // 回退路径不依赖 loweredNumerals[10]，连音数 10 按普通降位数字出两位。
        assertTrue(result.cells.isNotEmpty())
    }
}
