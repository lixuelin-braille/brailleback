package com.linxi.brailleback

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

/**
 * 切档前后必须一模一样：同一份内容，String 版与紧凑流版在取屏、步进、页表、
 * 行起点、逐格回显上给出逐字节相同的结果。这条不过，大书就不能放开读。
 */
class BrailleStreamParityTest {

    private fun sampleStream(length: Int, seed: Int): String {
        val rnd = Random(seed)
        val sb = StringBuilder(length)
        while (sb.length < length) {
            when (rnd.nextInt(100)) {
                in 0..6 -> sb.append('\n')
                in 7..12 -> sb.append('\u2800')          // 空方：缩进/词间
                else -> sb.append((0x2800 + rnd.nextInt(256)).toChar())
            }
        }
        return sb.toString()
    }

    @Test
    fun `page offsets and steps are identical`() {
        val text = sampleStream(40_000, 21)
        val packed = BrailleCellStream().appendCells(text)
        for (unit in listOf(20, 32, 40, 80, 120)) {
            assertArrayEquals("unit=$unit",
                BrailleFileDecoder.pageOffsets(text, unit),
                BrailleFileDecoder.pageOffsets(packed, unit))
            // 每一屏再走一遍：nextOffset / prevOffset 必须同点位
            val offsets = BrailleFileDecoder.pageOffsets(text, unit)
            for (off in offsets) {
                assertEquals("next@$off/$unit",
                    BrailleFileDecoder.nextOffset(text, off, unit),
                    BrailleFileDecoder.nextOffset(packed, off, unit))
                assertEquals("prev@$off/$unit",
                    BrailleFileDecoder.prevOffset(text, off, unit),
                    BrailleFileDecoder.prevOffset(packed, off, unit))
            }
        }
    }

    @Test
    fun `screen text and line starts are identical`() {
        val text = sampleStream(20_000, 22)
        val packed = BrailleCellStream().appendCells(text)
        val offsets = BrailleFileDecoder.pageOffsets(text, 40)
        for (off in offsets.take(50)) {
            assertEquals(BrailleFileDecoder.cellsAt(text, off, 40),
                BrailleFileDecoder.cellsAt(packed, off, 40))
            for (lines in listOf(1, 5, 20)) {
                assertEquals("screen $off x$lines",
                    BrailleFileDecoder.screenAt(text, off, 24, lines),
                    BrailleFileDecoder.screenAt(packed, off, 24, lines))
                assertArrayEquals("starts $off x$lines",
                    BrailleFileDecoder.lineStarts(text, off, 24, lines),
                    BrailleFileDecoder.lineStarts(packed, off, 24, lines))
            }
        }
    }

    @Test
    fun `incremental page table matches full rebuild`() {
        val head = sampleStream(9_000, 23)
        val tail = sampleStream(9_000, 24)
        val packed = BrailleCellStream().appendCells(head)
        val unit = 32
        val first = BrailleFileDecoder.pageOffsets(packed, unit)
        packed.appendCells(tail)
        val grown = BrailleFileDecoder.appendPageOffsets(packed, unit, first)
        val full = BrailleFileDecoder.pageOffsets(packed, unit)
        assertArrayEquals(full, grown)
        assertArrayEquals(BrailleFileDecoder.pageOffsets(head + tail, unit), grown)
    }

    @Test
    fun `screen echo is identical for both source tables`() {
        val source = "他说：“我们明天一早就出发，别迟到了。”然后转身走了。"
        val stream = sampleStream(3_000, 25)
        // 逐格源下标：按「一字多格」造，和真翻译同形
        val positions = IntArray(stream.countBrailleCells())
        var pos = 0
        var i = 0
        while (i < positions.size) {
            repeat(1 + (i % 3)) { if (i < positions.size) positions[i++] = pos }
            pos = (pos + 1).coerceAtMost(source.length - 1)
        }
        val legacy = CellSourceTable(source, positions)
        val compact = CompactCellSourceTable(source).apply { appendAll(positions) }
        val packed = BrailleCellStream().appendCells(stream)
        val offsets = BrailleFileDecoder.pageOffsets(stream, 40)
        for (off in offsets.take(40)) {
            val a = ReaderSourceModel.build(
                kind = ReaderSourceKind.TEXT, sourceText = source,
                brailleScreenText = BrailleFileDecoder.screenAt(stream, off, 24, 20),
                spans = legacy, offset = off, count = 40,
                currentUnit = 1, totalUnits = offsets.size, stream = stream)
            val b = ReaderSourceModel.build(
                kind = ReaderSourceKind.TEXT, sourceText = source,
                brailleScreenText = BrailleFileDecoder.screenAt(packed, off, 24, 20),
                spans = compact, offset = off, count = 40,
                currentUnit = 1, totalUnits = offsets.size, stream = packed)
            assertEquals("display@$off", a.displayText, b.displayText)
            assertEquals(a.focusSegments, b.focusSegments)
            assertEquals(a.percent, b.percent)
        }
    }

    @Test
    fun `cellsBefore agrees with counting`() {
        val text = sampleStream(30_000, 26)
        val packed = BrailleCellStream().appendCells(text)
        var counted = 0
        for (i in 0..text.length) {
            assertEquals("before $i", counted, packed.cellsBefore(i))
            if (i < text.length && text[i].code in 0x2800..0x28FF) counted++
        }
        assertEquals(counted, packed.brailleCells)
    }
}
