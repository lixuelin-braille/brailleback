package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderProgressAnchorTest {

    private val blank = '\u2800'

    @Test
    fun `resolve maps anchor back to same character after reflow`() {
        // 同一段盲文内容：流 A 每 4 方换行，流 B 每 5 方换行（模拟换屏宽重排）。
        val content = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
        val a = content.chunked(4).joinToString("\n")
        val b = content.chunked(5).joinToString("\n")
        val oldOffset = a.indexOf('S')  // 定位光标落在旧流的 S 上
        val anchor = progressAnchorAt(a, oldOffset)

        val resolved = resolveProgressOffset(b, oldOffset, anchor)

        assertEquals(b.indexOf('S'), resolved)
        assertEquals('S', b[resolved])
    }

    @Test
    fun `blank or newline at saved position anchors to next content cell`() {
        val a = "AB${blank}CD${blank}EF"
        val anchor = progressAnchorAt(a, a.indexOf(blank) + 1) // 指向 C
        assertEquals("CDEF", anchor)
        val b = "AB\nCD\nEF"
        assertEquals(b.indexOf('C'), resolveProgressOffset(b, 2, anchor))
    }

    @Test
    fun `missing anchor keeps saved offset clamped`() {
        val s = "ABCDEFG"
        assertEquals(3, resolveProgressOffset(s, 3, ""))
        assertEquals(3, resolveProgressOffset(s, 3, "XYZ"))
        assertEquals(7, resolveProgressOffset(s, 99, ""))
    }
}