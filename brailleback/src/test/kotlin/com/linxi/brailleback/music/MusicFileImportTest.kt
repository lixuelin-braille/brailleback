/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 类型嗅探钉住：MusicXML 按扩展名 + score 标签；简谱只收保守命中的 txt；
 * 中文散文、英文段落、纯数字串一律 null，不许误判。
 */

package com.linxi.brailleback.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MusicFileImportTest {

    private val scoreText = """
        <score-partwise version="4.0"><part-list><score-part id="P1"><part-name>谱例</part-name></score-part></part-list><part id="P1"><measure number="1"><note><pitch><step>C</step><octave>4</octave></pitch><type>quarter</type></note></measure></part></score-partwise>
    """.trimIndent()

    @Test
    fun `MusicXML 扩展名判 MUSICXML`() {
        assertEquals(MusicKind.MUSICXML, MusicFileImport.classify("song.musicxml", scoreText))
        assertEquals(MusicKind.MUSICXML, MusicFileImport.classify("song.xml", scoreText))
    }

    @Test
    fun `正文含 score 标签 无名文件也判 MUSICXML`() {
        assertEquals(MusicKind.MUSICXML, MusicFileImport.classify(null, scoreText))
        assertEquals(MusicKind.MUSICXML, MusicFileImport.classify("score", "<score-partwise><part/></score-partwise>"))
    }

    @Test
    fun `简谱 txt 判 JIANPU`() {
        assertEquals(MusicKind.JIANPU, MusicFileImport.classify("melody.txt", "1 2 3 | 4 5 6"))
        assertEquals(MusicKind.JIANPU, MusicFileImport.classify(null, "1' 2, 3. | 0"))
    }

    @Test
    fun `中文散文不判简谱`() {
        val prose = "床前明月光，疑是地上霜。举头望明月，低头思故乡。"
        assertNull(MusicFileImport.classify("poem.txt", prose))
    }

    @Test
    fun `英文段落不判简谱`() {
        val english = "Twinkle twinkle little star, how I wonder what you are."
        assertNull(MusicFileImport.classify("lyrics.txt", english))
    }

    @Test
    fun `纯数字串不判简谱`() {
        assertNull(MusicFileImport.classify("note.txt", "3.14 圆周率"))
        assertNull(MusicFileImport.classify(null, "1 2 3.14 5"))
    }

    @Test
    fun `空内容返回 null`() {
        assertNull(MusicFileImport.classify("a.txt", ""))
        assertNull(MusicFileImport.classify(null, "   \n\t "))
    }
}
