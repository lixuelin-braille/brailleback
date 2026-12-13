package com.linxi.brailleback.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 中文盲文音乐通道的覆盖回归（GB/T 16431-2008 第 5.1、5.5.1 条）。
 *
 * 每条用例对应一条条款；期望值按「点序号」逐方写出来，和表测试互为交叉：
 * 表测试管「点位对不对」，本文件管「什么时候发、发在哪、发几方」。
 */
class MusicCoverageTest {

    /** 点序号 → 盲文字符；`0` 是空一方。 */
    private fun u(vararg groups: String): String = groups.joinToString("") { group ->
        val mask = if (group == "0") 0 else group.fold(0) { acc, c -> acc or (1 shl (c - '1')) }
        (0x2800 + mask).toChar().toString()
    }

    private fun score(vararg measures: String): String = buildString {
        append("<score-partwise version=\"4.0\"><part-list>")
        append("<score-part id=\"P1\"><part-name>谱例</part-name></score-part></part-list>")
        append("<part id=\"P1\">")
        append(measures.joinToString(""))
        append("</part></score-partwise>")
    }

    private fun measure(vararg notes: String): String = "<measure number=\"1\">" + notes.joinToString("") + "</measure>"

    private fun note(
        step: String,
        octave: Int,
        type: String,
        dots: Int = 0,
        extra: String = "",
    ): String = "<note><pitch><step>$step</step><octave>$octave</octave></pitch>" +
        "<type>$type</type>" + "<dot/>".repeat(dots) + extra + "</note>"

    private fun rest(type: String, measureRest: Boolean = false): String =
        if (measureRest) "<note><rest measure=\"yes\"/></note>" else "<note><rest/><type>$type</type></note>"

    private fun braille(xml: String, cellsPerLine: Int = MusicBraille.DEFAULT_CELLS_PER_LINE): String =
        MusicBraille.encode(xml, cellsPerLine = cellsPerLine).unicode

    // ---------------------------------------------------------------- 5.1.4 音组号

    @Test
    fun `5_1_4_2 首音必发音组号，同组五度以内不再发`() {
        // C4 D4 E4：音级差 1、2，都在五度以内，只有第一个音带 ⠢ 小字一组号。
        assertEquals(u("5", "1456", "156", "1246", "0"), braille(score(measure(
            note("C", 4, "quarter"), note("D", 4, "quarter"), note("E", 4, "quarter"),
        ))))
    }

    @Test
    fun `5_1_4_2 同音组六度以上补音组号`() {
        // C4 → B4 是七度，超过五度，补 ⠢。
        assertEquals(u("5", "1456", "5", "2456", "0"), braille(score(measure(
            note("C", 4, "quarter"), note("B", 4, "quarter"),
        ))))
    }

    @Test
    fun `5_1_4_2 跨音组三度以内不补音组号`() {
        // B3 → C4 跨音组，但只差二度，三度以内，不补。
        assertEquals(u("456", "2456", "1456", "0"), braille(score(measure(
            note("B", 3, "quarter"), note("C", 4, "quarter"),
        ))))
    }

    @Test
    fun `5_1_4_2 跨音组四度以上补音组号`() {
        // B3 → E4 跨音组且是四度，补 ⠢。
        assertEquals(u("456", "2456", "5", "1246", "0"), braille(score(measure(
            note("B", 3, "quarter"), note("E", 4, "quarter"),
        ))))
    }

    // ---------------------------------------------------------------- 5.1.1 音符 / 5.1.1.2 时值区分号

    @Test
    fun `5_1_1_2 同形不同值补音符时值区分号`() {
        // 全音符 C4 后接十六分音符 C4：盲文同形，必须补 ⠲⠂。
        assertEquals(u("5", "13456", "126", "2", "13456", "0"), braille(score(measure(
            note("C", 4, "whole"), note("C", 4, "16th"),
        ))))
    }

    @Test
    fun `5_1_1_2 同形同值不补区分号`() {
        assertEquals(u("5", "1456", "156", "0"), braille(score(measure(
            note("C", 4, "quarter"), note("D", 4, "quarter"),
        ))))
    }

    @Test
    fun `5_1_1_1 三十二分与二分音符同形`() {
        // D4 二分 = ⠂⠙；D4 三十二分同形，补时值区分号。
        assertEquals(u("5", "135", "126", "2", "135", "0"), braille(score(measure(
            note("D", 4, "half"), note("D", 4, "32nd"),
        ))))
    }

    // ---------------------------------------------------------------- 5.1.3 附点

    @Test
    fun `5_1_3 附点与复附点`() {
        assertEquals(u("5", "1456", "3", "0"), braille(score(measure(note("C", 4, "quarter", dots = 1)))))
        assertEquals(u("5", "1456", "3", "3", "0"), braille(score(measure(note("C", 4, "quarter", dots = 2)))))
    }

    // ---------------------------------------------------------------- 5.1.2 休止符

    @Test
    fun `5_1_2 休止符与整小节休止用全休止符`() {
        assertEquals(u("1236", "0"), braille(score(measure(rest("quarter")))))
        assertEquals(u("134", "0"), braille(score(measure(rest("quarter", measureRest = true)))))
    }

    // ---------------------------------------------------------------- 5.1.7 变化音

    @Test
    fun `5_1_7_2 升号写音符前，一小节内同音名只发一次，还原要补记号`() {
        val sharp = "<accidental>sharp</accidental>"
        assertEquals(
            // 变音在音组号前：音组号与音符之间不许夹别的符号（5.1.4.2）。
            u("146", "5", "1456", "1456", "16", "1456", "0"),
            braille(score(measure(
                note("C", 4, "quarter", extra = sharp),
                note("C", 4, "quarter", extra = sharp),
                note("C", 4, "quarter", extra = "<accidental>natural</accidental>"),
            ))),
        )
    }

    @Test
    fun `5_1_7_2 换小节后同一音名重新发记号`() {
        val sharp = "<accidental>sharp</accidental>"
        assertEquals(
            u("146", "5", "1456", "0", "146", "1456", "0"),
            braille(score(
                measure(note("C", 4, "quarter", extra = sharp)),
                measure(note("C", 4, "quarter", extra = sharp)),
            )),
        )
    }

    // ---------------------------------------------------------------- 5.1.5 小节线

    @Test
    fun `5_1_5_2 普通小节线是空一方，全曲终止换成终止号`() {
        val finalBar = "<barline location=\"right\"><bar-style>light-heavy</bar-style></barline>"
        assertEquals(
            u("5", "1456", "0", "156", "126", "13"),
            braille(score(
                measure(note("C", 4, "quarter")),
                measure(note("D", 4, "quarter") + finalBar),
            )),
        )
    }

    @Test
    fun `5_1_5_2 乐段终止用半终止号`() {
        val sectionBar = "<barline location=\"right\"><bar-style>light-light</bar-style></barline>"
        assertEquals(
            u("5", "1456", "126", "13", "3"),
            braille(score(measure(note("C", 4, "quarter") + sectionBar))),
        )
    }

    @Test
    fun `5_1_5_2 一小节未完折行，行末补小节未完号`() {
        // 每行 3 方：⠢⠹ 占两方，⠱ 加进来会挤掉行末的小节未完号，所以在 ⠱ 前折行。
        assertEquals(
            u("5", "1456", "5") + "\n" + u("156", "1246", "0"),
            braille(score(measure(
                note("C", 4, "quarter"), note("D", 4, "quarter"), note("E", 4, "quarter"),
            )), cellsPerLine = 3),
        )
    }

    @Test
    fun `小节边界折行不补小节未完号`() {
        assertEquals(
            u("5", "1456", "0") + "\n" + u("156", "0"),
            braille(score(
                measure(note("C", 4, "quarter")),
                measure(note("D", 4, "quarter")),
            ), cellsPerLine = 3),
        )
    }

    // ---------------------------------------------------------------- 和弦与音程号

    @Test
    fun `5_5_1 和弦最低音按音符写，上方各音用音程号`() {
        val chordNote = { step: String ->
            "<note><chord/><pitch><step>$step</step><octave>4</octave></pitch><type>quarter</type></note>"
        }
        val chordXml = score(measure(note("C", 4, "quarter") + chordNote("E") + chordNote("G")))
        assertEquals(
            u("5", "1456", "346", "35", "0"),
            braille(chordXml),
        )
    }

    // ---------------------------------------------------------------- 5.1.10 连音符

    @Test
    fun `5_1_10 三连音只发一次简写号`() {
        val tuplet = "<time-modification><actual-notes>3</actual-notes><normal-notes>2</normal-notes></time-modification>"
        assertEquals(
            u("23", "5", "145", "124", "125", "0"),
            braille(score(measure(
                note("C", 4, "eighth", extra = tuplet),
                note("E", 4, "eighth", extra = tuplet),
                note("G", 4, "eighth", extra = tuplet),
            ))),
        )
    }

    @Test
    fun `5_1_10 五连音用起始格加降位数字加末尾格`() {
        val tuplet = "<time-modification><actual-notes>5</actual-notes><normal-notes>4</normal-notes></time-modification>"
        assertEquals(
            u("456", "26", "3", "5", "145", "0"),
            braille(score(measure(note("C", 4, "eighth", extra = tuplet)))),
        )
    }

    // ---------------------------------------------------------------- 通道契约

    @Test
    fun `点位与 Unicode 两条通道逐方一致`() {
        val result = MusicBraille.encode(score(measure(
            note("C", 4, "quarter"), note("E", 4, "quarter"), note("G", 4, "quarter"),
        )))
        val chars = result.unicode.filter { it != '\n' }
        assertEquals(result.cells.size, chars.length)
        chars.forEachIndexed { index, ch ->
            assertEquals("第 $index 方", result.cells[index], ch.code - 0x2800)
        }
    }

    @Test
    fun `八点设备复用同一套六点点位`() {
        val result = MusicBraille.encode(score(measure(note("C", 4, "quarter"))), dotsPerCell = 8)
        assertEquals(8, result.dotsPerCell)
        assertTrue(result.cells.all { it and 0xC0 == 0 })
    }

    @Test
    fun `不认识的输入直接报错，不静默出空乐谱`() {
        assertThrows(IllegalArgumentException::class.java) { MusicBraille.encode("这是一段散文") }
        assertThrows(IllegalArgumentException::class.java) {
            MusicBraille.encode("<score-partwise><part-list/></score-partwise>")
        }
        assertThrows(IllegalArgumentException::class.java) { MusicBraille.encode("<note/>") }
    }

    @Test
    fun `缺少 type 的音符按四分音符兜底`() {
        val result = MusicBraille.encode(score(measure(
            "<note><pitch><step>C</step><octave>4</octave></pitch></note>",
        )))
        assertEquals(u("5", "1456", "0"), result.unicode)
    }
}
