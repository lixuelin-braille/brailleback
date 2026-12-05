package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** 两位增量编码的逐格源下标：取值必须与 IntArray 逐格一致，占用要真的降下来。 */
class CompactCellSourceTableTest {

    /**
     * 造一段「像翻译器输出」的位置序列：同一字占多格（delta 0）、
     * 段落跳转（delta 远大于 2）、偶发无映射（-1）。
     */
    private fun samplePositions(cells: Int, seed: Int, sourceChars: Int): IntArray {
        val rnd = Random(seed)
        val out = IntArray(cells)
        var pos = 0
        var i = 0
        while (i < cells) {
            when (rnd.nextInt(100)) {
                in 0..1 -> {
                    out[i++] = -1            // 无映射
                }
                in 2..4 -> {
                    pos = rnd.nextInt(sourceChars)   // 段落跳转
                    out[i++] = pos
                }
                else -> {
                    repeat(1 + rnd.nextInt(5)) {   // 同一个字的若干格
                        if (i < cells) out[i++] = pos
                    }
                    pos++
                }
            }
        }
        return out
    }

    @Test
    fun `sequential read matches int array`() {
        val ref = samplePositions(10_000, 11, 4_000)
        val table = CompactCellSourceTable("x".repeat(8_000))
        table.appendAll(ref)
        assertEquals(ref.size, table.size)
        for (i in ref.indices) {
            assertEquals("at $i", ref[i], table.charPosAt(i))
        }
    }

    @Test
    fun `random jump read matches int array`() {
        val ref = samplePositions(20_000, 12, 8_000)
        val table = CompactCellSourceTable("x".repeat(20_000))
        table.appendAll(ref)
        val rnd = Random(13)
        repeat(3000) {
            val i = rnd.nextInt(ref.size)
            assertEquals("jump $i", ref[i], table.charPosAt(i))
        }
        // 反向倒着走也必须对（跳转路径、memo 回退路径都覆盖）
        for (i in ref.indices.reversed()) {
            assertEquals("rev $i", ref[i], table.charPosAt(i))
        }
    }

    @Test
    fun `chunked append matches one shot`() {
        val ref = samplePositions(12_000, 14, 5_000)
        val oneShot = CompactCellSourceTable("x".repeat(6_000)).apply { appendAll(ref) }
        val chunked = CompactCellSourceTable("x".repeat(6_000))
        var pos = 0
        var step = 1
        while (pos < ref.size) {
            val end = minOf(pos + step, ref.size)
            chunked.appendAll(ref.copyOfRange(pos, end))
            pos = end
            step = (step * 3 + 7) % 1500 + 1
        }
        assertEquals(ref.size, chunked.size)
        for (i in ref.indices) {
            assertEquals("at $i", oneShot.charPosAt(i), chunked.charPosAt(i))
        }
    }

    @Test
    fun `get returns the source character`() {
        val source = "春天的花开了"
        // 一格一字的常见情形：位置 0,0,1,1,2...
        val ref = intArrayOf(0, 0, 1, 1, 2, 2, 3, 4)
        val table = CompactCellSourceTable(source)
        table.appendAll(ref)
        assertEquals("春", table[0].sourceText)
        assertEquals("天", table[2].sourceText)
        assertEquals(1, table[2].span?.start)
        assertEquals("的", table[4].sourceText)
        assertEquals(CellSource.NONE, table.appendAllAndGet(intArrayOf(-1)))
    }

    private fun CompactCellSourceTable.appendAllAndGet(more: IntArray): CellSource {
        appendAll(more)
        return get(size - 1)
    }

    @Test
    fun `two bits per cell really holds`() {
        val cells = 1_000_000
        val ref = samplePositions(cells, 15, 400_000)
        val table = CompactCellSourceTable("x".repeat(600_000))
        table.appendAll(ref)
        val bytes = table.footprintBytes()
        val legacyBytes = cells.toLong() * 4
        // 码位 2 位/格 ≈ 250KB，块表约 8KB，旁路随跳转数量；整体必须远低于 IntArray 的 4 字节/格。
        assertTrue("footprint=$bytes legacy=$legacyBytes", bytes < legacyBytes / 8)
    }

    @Test
    fun `append source keeps grown text addressable`() {
        // 紧凑表同样：位置按增量编码，原文必须与位置同步长，否则屏显取不到新字的字。
        val table = CompactCellSourceTable("第 6 页")
        table.appendAll(intArrayOf(0, 1, 2, 3, 4))
        table.appendSource("\n第 7 页")
        table.appendAll(intArrayOf(5, 6, 7, 8, 9, 10))

        assertEquals("第 6 页\n第 7 页", table.sourceText)
        assertEquals(11, table.size)
        assertEquals(5, table.charPosAt(5))
        assertEquals("\n", table[5].sourceText)
        assertEquals("7", table[8].sourceText)
    }

    @Test
    fun `empty table is safe`() {
        val table = CompactCellSourceTable("")
        assertEquals(0, table.size)
        assertEquals(-1, table.charPosAt(0))
        assertEquals(CellSource.NONE, table.get(0))
        assertEquals(0, table.charPositions(0, 10).size)
    }
}
