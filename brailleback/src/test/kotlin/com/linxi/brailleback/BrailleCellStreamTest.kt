package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** 一格一字节的阅读流：对外必须与 String 完全等价，长度、取字、切片、追块都对得上。 */
class BrailleCellStreamTest {

    private fun sample(length: Int, seed: Int): String {
        val rnd = Random(seed)
        val sb = StringBuilder(length)
        while (sb.length < length) {
            when (rnd.nextInt(100)) {
                in 0..7 -> sb.append('\n')
                in 8..90 -> sb.append((0x2800 + rnd.nextInt(256)).toChar())
                else -> sb.append('\u2800')
            }
        }
        return sb.toString()
    }

    @Test
    fun `foreign chars are flagged instead of stored`() {
        val stream = BrailleCellStream().appendCells("汉\u2801\n")
        assertTrue(stream.hasForeignChars)
        assertEquals(3, stream.length)
    }

    @Test
    fun `matches string char by char`() {
        val text = sample(20_000, 1)
        val stream = BrailleCellStream().appendCells(text)
        assertEquals(text.length, stream.length)
        for (i in text.indices) {
            assertEquals("at $i", text[i], stream[i])
        }
        assertEquals(text, stream.toString())
    }

    @Test
    fun `chunked append equals one shot`() {
        val text = sample(30_000, 2)
        val oneShot = BrailleCellStream().appendCells(text)
        val chunked = BrailleCellStream()
        var pos = 0
        var step = 997
        while (pos < text.length) {
            val end = minOf(pos + step, text.length)
            chunked.appendCells(text.substring(pos, end))
            pos = end
            step = (step * 7 + 13) % 5000 + 100
        }
        assertEquals(text.length, chunked.length)
        assertEquals(oneShot.toString(), chunked.toString())
        assertEquals(oneShot.brailleCells, chunked.brailleCells)
        assertEquals(oneShot.paragraphBreaks, chunked.paragraphBreaks)
    }

    @Test
    fun `slice crosses window boundaries`() {
        val text = sample(20_000, 3)
        val stream = BrailleCellStream().appendCells(text)
        // 起点故意落在窗口中间、长度跨过若干个 4096 窗口
        for (start in listOf(0, 1, 4095, 4096, 4097, 8190)) {
            val end = minOf(start + 9000, text.length)
            assertEquals("slice $start..$end", text.substring(start, end), stream.slice(start, end))
        }
        assertEquals(text.substring(500, 1500), stream.subSequence(500, 1500).toString())
    }

    @Test
    fun `slice clamps out of range`() {
        val text = sample(1000, 4)
        val stream = BrailleCellStream().appendCells(text)
        assertEquals("", stream.slice(-10, -1))
        assertEquals("", stream.slice(5000, 9000))
        assertEquals(text, stream.slice(-5, 99999))
    }

    @Test
    fun `braille cell count excludes line breaks`() {
        val brf = "\u2801\u2803\u2809\n\u2801\n\n\u2847"
        val stream = BrailleCellStream().appendCells(brf)
        assertEquals(brf.length, stream.length)
        assertEquals(5, stream.brailleCells)
        assertEquals(3, stream.paragraphBreaks)
    }

    @Test
    fun `append keeps earlier reads valid`() {
        val head = sample(10_000, 5)
        val tail = sample(6_000, 6)
        val stream = BrailleCellStream().appendCells(head)
        val before = stream[9999]
        stream.appendCells(tail)
        assertEquals(before, stream[9999])
        assertEquals(head + tail, stream.toString())
    }

    @Test
    fun `index out of range throws`() {
        val stream = BrailleCellStream().appendCells("abc".map { '\u2801' }.joinToString(""))
        var thrown = false
        try {
            stream[stream.length]
        } catch (e: IndexOutOfBoundsException) {
            thrown = true
        }
        assertTrue(thrown)
    }

    @Test
    fun `random access matches sequential`() {
        val text = sample(50_000, 7)
        val stream = BrailleCellStream().appendCells(text)
        val rnd = Random(8)
        repeat(2000) {
            val i = rnd.nextInt(text.length)
            assertEquals("at $i", text[i], stream[i])
        }
    }
}
