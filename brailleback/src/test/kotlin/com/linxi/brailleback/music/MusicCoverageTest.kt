package com.linxi.brailleback.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 音乐通道行为回归。
 *
 * 判定基准是**参考实现 Brailix（BANA 2015）**，不是 OCR 国标（见 docs/237 决议）。
 * 本文件的期望值按点序号逐方写死；与 `brailix-music-points.json` 夹具互为交叉：
 * 夹具管「Brailix 实际发什么」，这里管「同一个输入我们也发同样的东西」。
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

    private fun measure(vararg notes: String): String =
        "<measure number=\"1\">" + notes.joinToString("") + "</measure>"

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

    private val finalBar = "<barline location=\"right\"><bar-style>light-heavy</bar-style></barline>"
    private val sectionBar = "<barline location=\"right\"><bar-style>light-light</bar-style></barline>"

    // ---------------------------------------------------------------- 音组号（参考实现 utils.py:190-207）

    @Test
    fun `首音必发音组号，同组五度以内不再发`() {
        assertEquals(
            u("5", "1456", "156", "1246"),
            braille(score(measure(note("C", 4, "quarter"), note("D", 4, "quarter"), note("E", 4, "quarter")))),
        )
    }

    @Test
    fun `同音组六度以上补音组号`() {
        assertEquals(u("5", "1456", "5", "2456"), braille(score(measure(note("C", 4, "quarter"), note("B", 4, "quarter")))))
    }

    @Test
    fun `跨音组三度以内不补音组号`() {
        assertEquals(u("456", "2456", "1456"), braille(score(measure(note("B", 3, "quarter"), note("C", 4, "quarter")))))
    }

    @Test
    fun `跨音组四度以上补音组号`() {
        assertEquals(u("456", "2456", "5", "1246"), braille(score(measure(note("B", 3, "quarter"), note("E", 4, "quarter")))))
    }

    // ---------------------------------------------------------------- 音符值号（参考实现 notes.py:78-107）

    @Test
    fun `值大类由大转小发小值号`() {
        // 四分（大值）→ 十六分（小值）：小值号 ⠰⠲⠂ 在前，十六分仍用全音符形。
        assertEquals(u("5", "1456", "6", "126", "2", "13456"), braille(score(measure(
            note("C", 4, "quarter"), note("C", 4, "16th"),
        ))))
    }

    @Test
    fun `值大类由小转大发大值号`() {
        // 十六分（小值）→ 二分（大值）：大值号 ⠰⠂⠲⠂ 在前。
        assertEquals(u("5", "13456", "45", "126", "2", "1345"), braille(score(measure(
            note("C", 4, "16th"), note("C", 4, "half"),
        ))))
    }

    @Test
    fun `同一值大类内换形状不发值号`() {
        // 四分 → 八分都在大值类，换形状也不发号（这一点与 OCR 国标口径不同，以 Brailix 为准）。
        // 第二个音是八分音符的 D4，按八分形状的写法是 ⠑（点 1-5）。
        assertEquals(u("5", "1456", "15"), braille(score(measure(
            note("C", 4, "quarter"), note("D", 4, "eighth"),
        ))))
    }

    @Test
    fun `首音不发值号`() {
        assertEquals(u("5", "145"), braille(score(measure(note("C", 4, "eighth")))))
    }

    // ---------------------------------------------------------------- 附点 / 休止

    @Test
    fun `附点与复附点`() {
        assertEquals(u("5", "1456", "3"), braille(score(measure(note("C", 4, "quarter", dots = 1)))))
        assertEquals(u("5", "1456", "3", "3"), braille(score(measure(note("C", 4, "quarter", dots = 2)))))
    }

    @Test
    fun `休止符与整小节休止用全休止符`() {
        assertEquals(u("1236"), braille(score(measure(rest("quarter")))))
        assertEquals(u("134"), braille(score(measure(rest("quarter", measureRest = true)))))
    }

    // ---------------------------------------------------------------- 变音

    @Test
    fun `变音写音符前，音组号紧随音符`() {
        val sharp = "<accidental>sharp</accidental>"
        assertEquals(
            u("146", "5", "1456", "1456", "16", "1456"),
            braille(score(measure(
                note("C", 4, "quarter", extra = sharp),
                note("C", 4, "quarter", extra = sharp),
                note("C", 4, "quarter", extra = "<accidental>natural</accidental>"),
            ))),
        )
    }

    @Test
    fun `换小节后同一音名重新发记号`() {
        val sharp = "<accidental>sharp</accidental>"
        assertEquals(
            u("146", "5", "1456", "0", "146", "1456"),
            braille(score(measure(note("C", 4, "quarter", extra = sharp)), measure(note("C", 4, "quarter", extra = sharp)))),
        )
    }

    @Test
    fun `只有 alter 没有 accidental 时也要出升降号`() {
        // 参考实现故意不读 <alter>（utils.py:121-123），这是它漏掉的功能，我们补上并锁在这里。
        val alterSharp = "<pitch><step>C</step><octave>4</octave><alter>1</alter></pitch><type>quarter</type>"
        val alterFlat = "<pitch><step>C</step><octave>4</octave><alter>-1</alter></pitch><type>quarter</type>"
        assertEquals(
            u("146", "5", "1456", "126", "1456"),
            braille(score(measure("<note>$alterSharp</note>", "<note>$alterFlat</note>"))),
        )
    }

    @Test
    fun `alter 为零不发还原号`() {
        // 导出工具常写 <alter>0</alter>；那不是「还原」，不该乱发还原号。
        val alterZero = "<pitch><step>C</step><octave>4</octave><alter>0</alter></pitch><type>quarter</type>"
        assertEquals(u("5", "1456"), braille(score(measure("<note>$alterZero</note>"))))
    }

    // ---------------------------------------------------------------- 小节线与终止线（参考实现 barline.py）

    @Test
    fun `普通小节线只在小节之间隔一个空方，末尾不补`() {
        assertEquals(
            u("5", "1456", "0", "156"),
            braille(score(measure(note("C", 4, "quarter")), measure(note("D", 4, "quarter")))),
        )
    }

    @Test
    fun `全曲终止号在末小节`() {
        assertEquals(
            u("5", "1456", "0", "156", "126", "13"),
            braille(score(measure(note("C", 4, "quarter")), measure(note("D", 4, "quarter") + finalBar))),
        )
    }

    @Test
    fun `乐段终止号在末小节`() {
        assertEquals(u("5", "1456", "126", "13", "3"), braille(score(measure(note("C", 4, "quarter") + sectionBar))))
    }

    // ---------------------------------------------------------------- 拍号 / 调号（参考实现 meter.json / accidentals_key.json）

    @Test
    fun `四四拍与二四拍`() {
        val fourFour = "<attributes><time><beats>4</beats><beat-type>4</beat-type></time></attributes>"
        val twoFour = "<attributes><time><beats>2</beats><beat-type>4</beat-type></time></attributes>"
        assertEquals(u("3456", "145", "256", "5", "1456"), braille(score(measure(fourFour + note("C", 4, "quarter")))))
        assertEquals(u("3456", "12", "256", "5", "1456"), braille(score(measure(twoFour + note("C", 4, "quarter")))))
    }

    @Test
    fun `普通拍号与二全拍号符号`() {
        val common = "<attributes><time symbol=\"common\"><beats>4</beats><beat-type>4</beat-type></time></attributes>"
        val cut = "<attributes><time symbol=\"cut\"><beats>2</beats><beat-type>2</beat-type></time></attributes>"
        assertEquals(u("46", "14", "5", "1456"), braille(score(measure(common + note("C", 4, "quarter")))))
        assertEquals(u("456", "14", "5", "1456"), braille(score(measure(cut + note("C", 4, "quarter")))))
    }

    @Test
    fun `六个降号的调号用数字号加数字加降号`() {
        val sixFlats = "<attributes><key><fifths>-6</fifths></key></attributes>"
        assertEquals(u("3456", "124", "126", "5", "1456"), braille(score(measure(sixFlats + note("C", 4, "quarter")))))
    }

    @Test
    fun `三个升号的调号重复三次记号`() {
        val threeSharps = "<attributes><key><fifths>3</fifths></key></attributes>"
        assertEquals(u("146", "146", "146", "5", "1456"), braille(score(measure(threeSharps + note("C", 4, "quarter")))))
    }

    @Test
    fun `四个升号的调号用数字号加数字加记号`() {
        val fourSharps = "<attributes><key><fifths>4</fifths></key></attributes>"
        assertEquals(u("3456", "145", "146", "5", "1456"), braille(score(measure(fourSharps + note("C", 4, "quarter")))))
    }

    @Test
    fun `C 大调不发调号`() {
        val natural = "<attributes><key><fifths>0</fifths></key></attributes>"
        assertEquals(u("5", "1456"), braille(score(measure(natural + note("C", 4, "quarter")))))
    }

    // ---------------------------------------------------------------- 连线（参考实现 slur.json / tie.json）

    @Test
    fun `同音连线写在起连音符之后`() {
        val xml = score(measure(note("C", 4, "quarter", extra = "<tie type=\"start\"/>"), note("C", 4, "quarter")))
        assertEquals(u("5", "1456", "4", "14", "1456"), braille(xml))
    }

    @Test
    fun `弧线写在起连音符之后`() {
        val slur = "<notations><slur type=\"start\" number=\"1\"/></notations>"
        val xml = score(measure(note("C", 4, "quarter", extra = slur), note("D", 4, "quarter")))
        assertEquals(u("5", "1456", "14", "156"), braille(xml))
    }

    // ---------------------------------------------------------------- 和弦与音程号（参考实现 notes.py:462-520）

    @Test
    fun `和弦最低音按音符写，上方各音用音程号`() {
        val chordNote = { step: String ->
            "<note><chord/><pitch><step>$step</step><octave>4</octave></pitch><type>quarter</type></note>"
        }
        val xml = score(measure(note("C", 4, "quarter") + chordNote("E") + chordNote("G")))
        assertEquals(u("5", "1456", "346", "35"), braille(xml))
    }

    @Test
    fun `八度用八度音程格，九度先八度格再加二度`() {
        val chordNote = { step: String, octave: Int ->
            "<note><chord/><pitch><step>$step</step><octave>$octave</octave></pitch><type>quarter</type></note>"
        }
        assertEquals(u("5", "1456", "36"), braille(score(measure(note("C", 4, "quarter") + chordNote("C", 5)))))
        assertEquals(u("5", "1456", "36", "34"), braille(score(measure(note("C", 4, "quarter") + chordNote("D", 5)))))
    }

    @Test
    fun `和弦同音按二度格占位`() {
        // 参考实现的做法（BANA 无同度格，用二度格占位并告警，notes.py:478-491）；本轮按它执行。
        val chordNote = "<note><chord/><pitch><step>C</step><octave>4</octave></pitch><type>quarter</type></note>"
        assertEquals(u("5", "1456", "34"), braille(score(measure(note("C", 4, "quarter") + chordNote))))
    }

    // ---------------------------------------------------------------- 连音符（参考实现 utils.py:496-516）

    @Test
    fun `三连音只发一次简写号`() {
        val tuplet = "<time-modification><actual-notes>3</actual-notes><normal-notes>2</normal-notes></time-modification>"
        assertEquals(
            u("23", "5", "145", "124", "125"),
            braille(score(measure(
                note("C", 4, "eighth", extra = tuplet),
                note("E", 4, "eighth", extra = tuplet),
                note("G", 4, "eighth", extra = tuplet),
            ))),
        )
    }

    @Test
    fun `五连音用起始格加降位数字加末尾格`() {
        val tuplet = "<time-modification><actual-notes>5</actual-notes><normal-notes>4</normal-notes></time-modification>"
        assertEquals(u("456", "26", "3", "5", "145"), braille(score(measure(note("C", 4, "eighth", extra = tuplet)))))
    }

    // ---------------------------------------------------------------- 折行

    @Test
    fun `一小节未完折行，行末补小节未完号`() {
        assertEquals(
            u("5", "1456", "5") + "\n" + u("156", "1246"),
            braille(score(measure(note("C", 4, "quarter"), note("D", 4, "quarter"), note("E", 4, "quarter"))), cellsPerLine = 3),
        )
    }

    @Test
    fun `小节边界折行不补小节未完号`() {
        assertEquals(
            u("5", "1456", "0") + "\n" + u("156"),
            braille(score(measure(note("C", 4, "quarter")), measure(note("D", 4, "quarter"))), cellsPerLine = 3),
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
        chars.forEachIndexed { index, ch -> assertEquals("第 $index 方", result.cells[index], ch.code - 0x2800) }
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
        val result = MusicBraille.encode(score(measure("<note><pitch><step>C</step><octave>4</octave></pitch></note>")))
        assertEquals(u("5", "1456"), result.unicode)
    }
}
