package com.linxi.brailleback.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 正文里内嵌乐谱的切分：点位段换成盲文，文字段原样留着。 */
class MusicDocumentBrailleTest {

    private val sampleScore = """
        <score-partwise version="4.0"><part-list><score-part id="P1"><part-name>谱例</part-name></score-part></part-list><part id="P1"><measure number="1"><note><pitch><step>C</step><octave>4</octave></pitch><type>quarter</type></note></measure></part></score-partwise>
    """.trimIndent()

    private val brailleOfScore = MusicBraille.encode(sampleScore).unicode

    @Test
    fun `内嵌乐谱换成点位，前后文字不改`() {
        val text = "谱例一\n$sampleScore\n以上是第一句。"
        val out = MusicDocumentBraille.encode(text)
        assertTrue(out.contains(brailleOfScore))
        assertTrue(out.startsWith("谱例一\n"))
        assertTrue(out.endsWith("\n以上是第一句。"))
        assertFalse(out.contains("<score-partwise"))
    }

    @Test
    fun `带 XML 声明一起切进去`() {
        val text = "前奏\n<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n$sampleScore\n尾声"
        val out = MusicDocumentBraille.encode(text)
        assertTrue(out.contains(brailleOfScore))
        assertFalse(out.contains("<?xml"))
        assertFalse(out.contains("<part-list>"))
    }

    @Test
    fun `纯文字原样返回`() {
        val text = "这是一段没有乐谱的课文。"
        assertEquals(text, MusicDocumentBraille.encode(text))
    }

    @Test
    fun `截断的乐谱不吞正文`() {
        val text = "谱例二\n<score-partwise><part id=\"P1\"><measure><note>"
        assertEquals(text, MusicDocumentBraille.encode(text))
    }

    @Test
    fun `乐谱标记不合法时保留原文而不是留空`() {
        val text = "谱例三\n<score-partwise><part-list/><part id=\"P1\"><measure number=\"1\"><note><rest/></measure></part></score-partwise>"
        val out = MusicDocumentBraille.encode(text)
        assertTrue(out.contains("<score-partwise"))
    }

    @Test
    fun `没有乐谱时不算有盲文点位`() {
        assertFalse(MusicDocumentBraille.containsBraille("纯文字"))
        assertTrue(MusicDocumentBraille.containsBraille(MusicBraille.encode(sampleScore).unicode))
    }
}
