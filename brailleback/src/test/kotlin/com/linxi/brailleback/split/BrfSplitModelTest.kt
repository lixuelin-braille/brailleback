/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * BRF 拆分规则的单元测试：切点位置、卷名、以及**书签换算的口径一致性**。
 *
 * 最后那一组是重点：书签存的是阅读流下标，而阅读流由「空行折叠」重排过。
 * 只要 [BrfSplit.readingMap] 和 `BrailleFileDecoder.toReadingStream` 的口径
 * 差一个字符，用户拆完书打开，书签就会落错地方——这种错没法靠肉眼发现，
 * 只能靠这里比长度、比落点。
 */

package com.linxi.brailleback.split

import com.linxi.brailleback.BrailleFileDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrfSplitModelTest {

    private fun bytesOf(text: String): ByteArray = text.toByteArray(Charsets.ISO_8859_1)

    // ---------------------------------------------------------------- 拆法

    @Test
    fun `有换页符就按页拆，切点落在换页符之后`() {
        // 250 页，每页 "p" + 序号 + 一个换页符；每卷 100 页 → 3 卷
        val text = buildString {
            for (i in 1..250) append("p").append(i).append('\u000C')
        }
        val bytes = bytesOf(text)
        val plan = BrfSplit.plan(bytes, perVolume = 100)

        assertEquals(BrfSplitUnit.PAGE, plan.unit)
        assertEquals(250, plan.totalPages)
        assertEquals(3, plan.volumes.size)
        assertEquals(0, plan.volumes[0].start)
        assertEquals(100, plan.volumes[0].pages)
        assertEquals(plan.volumes[0].end, plan.volumes[1].start)
        // 切点紧跟在换页符之后：上一卷自带完整的一页
        assertEquals('\u000C'.code.toByte(), bytes[plan.volumes[0].end - 1])
        // 最后一卷拿到剩下的 50 页
        assertEquals(50, plan.volumes[2].pages)
        assertEquals(bytes.size, plan.volumes[2].end)
    }

    @Test
    fun `没有换页符就按行拆`() {
        val text = buildString {
            for (i in 1..6000) append("line").append(i).append('\n')
        }
        val bytes = bytesOf(text)
        val plan = BrfSplit.plan(bytes, perVolume = 2500)

        assertEquals(BrfSplitUnit.LINE, plan.unit)
        assertEquals(0, plan.totalPages)
        assertEquals(6000, plan.totalLines)
        assertEquals(3, plan.volumes.size)
        assertEquals(2500, plan.volumes[0].lines)
        assertEquals(1000, plan.volumes[2].lines)
        // 切点都在换行之后：每一卷都以换行结尾，下一卷从行首开始
        assertEquals('\n'.code.toByte(), bytes[plan.volumes[0].end - 1])
    }

    @Test
    fun `文末没有分隔符收尾也照实算一页`() {
        // 两页只有一个换页符：念成「1 页」就是骗人。
        val pages = BrfSplit.plan(bytesOf("p1\u000Cp2"), perVolume = 100)
        assertEquals(2, pages.totalPages)
        assertEquals(2, pages.volumes[0].pages)

        val lines = BrfSplit.plan(bytesOf("l1\nl2\nl3"), perVolume = 2_500)
        assertEquals(3, lines.totalLines)
        assertEquals(3, lines.volumes[0].lines)

        // 以分隔符收尾时不重复计数。
        val ended = BrfSplit.plan(bytesOf("p1\u000C"), perVolume = 100)
        assertEquals(1, ended.totalPages)
        assertEquals(1, ended.volumes[0].pages)
    }

    @Test
    fun `切点拼回去正好是原件`() {
        val text = buildString {
            for (i in 1..300) append("第").append(i).append("页\n").append('\u000C')
        }
        val bytes = bytesOf(text)
        val plan = BrfSplit.plan(bytes, perVolume = 100)
        val joined = plan.volumes.fold(ByteArray(0)) { acc, v ->
            acc + bytes.copyOfRange(v.start, v.end)
        }
        assertTrue("每一段必须首尾相接、不重不漏", joined.contentEquals(bytes))
    }

    @Test
    fun `只有一卷时不必拆`() {
        val plan = BrfSplit.plan(bytesOf("a\nb\nc\n"), perVolume = 2_500)
        assertEquals(1, plan.volumes.size)
        assertFalse(plan.worthSplitting)
    }

    @Test
    fun `每卷数量按单位各自设限`() {
        assertEquals(100, BrfSplit.clampPerVolume(BrfSplitUnit.PAGE, 1))
        assertEquals(2000, BrfSplit.clampPerVolume(BrfSplitUnit.PAGE, 99_999))
        assertEquals(2_500, BrfSplit.clampPerVolume(BrfSplitUnit.LINE, 1))
        assertEquals(50_000, BrfSplit.clampPerVolume(BrfSplitUnit.LINE, 99_999))
        assertEquals(500, BrfSplit.defaultPerVolume(BrfSplitUnit.PAGE))
        assertEquals(12_500, BrfSplit.defaultPerVolume(BrfSplitUnit.LINE))
    }

    // ---------------------------------------------------------------- 卷名

    @Test
    fun `卷名沿用原后缀并补两位数`() {
        val (stem, ext) = BrfSplit.splitName("落难江湖.brf")
        assertEquals("落难江湖", stem)
        assertEquals("brf", ext)
        assertEquals("落难江湖-卷03.brf", BrfSplit.volumeName(stem, ext, "卷03"))
    }

    @Test
    fun `没有后缀的文件也能拆`() {
        val (stem, ext) = BrfSplit.splitName("book")
        assertEquals("book", stem)
        assertEquals("", ext)
        assertEquals("book-Part02", BrfSplit.volumeName(stem, ext, "Part02"))
    }

    @Test
    fun `只看后缀不看隐藏文件的首点`() {
        val (stem, ext) = BrfSplit.splitName(".brf")
        assertEquals(".brf", stem)
        assertEquals("", ext)
    }

    // ---------------------------------------------------------------- 书签换算

    @Test
    fun `阅读流下标表与 toReadingStream 长度一致`() {
        val samples = listOf(
            "abc\ndef\n",
            "abc\n\ndef\n",
            "\n\nabc\ndef\n\n\nghi\n",
            "p1\u000Cp2\u000Cp3\u000C",
            "abc\r\ndef\r\n",
            "",
            "只有一行",
        )
        for (text in samples) {
            val stream = BrailleFileDecoder.toReadingStream(text)
            val map = BrfSplit.readingMap(text)
            assertEquals("口径不一致：<$text>", stream.length, map.size)
        }
    }

    @Test
    fun `空行折叠后书签落在同一段文字上`() {
        // 明眼字会被 toUnicodeBraille 变成点位，所以这里用汉字——它在阅读流里原样保留
        val text = "第一行\n第二行\n\n第三行\n"
        val stream = BrailleFileDecoder.toReadingStream(text)
        val map = BrfSplit.readingMap(text)
        // 找 "第三行" 在阅读流里的位置，再反查原文下标，应当仍然是 "第三行" 那一行的起点
        val readingIndex = stream.indexOf("第三行")
        assertTrue("阅读流里找不到第三行：<$stream>", readingIndex > 0)
        val raw = BrfSplit.rawOfReading(map, readingIndex)
        assertEquals(text.indexOf("第三行"), raw)
    }

    @Test
    fun `块间换行取前面最近的真实字符`() {
        val map = BrfSplit.readingMap("a\n\nb\n")
        // 结构："a" 换行 换行 "b"
        assertEquals(0, BrfSplit.rawOfReading(map, 0))
        assertEquals(0, BrfSplit.rawOfReading(map, 1))
        assertEquals(3, BrfSplit.rawOfReading(map, 3))
    }

    @Test
    fun `卷内落点按原文下标换算`() {
        val slice = "p2\nline\n"
        assertEquals(0, BrfSplit.readingOfRaw(slice, 0))
        // 原文下标 2 是 "p2" 后面那个换行：落到下一行的行首
        assertEquals(3, BrfSplit.readingOfRaw(slice, 2))
        assertEquals(3, BrfSplit.readingOfRaw(slice, 3))
        // 落在卷尾之外：退回最后一个真实字符，不要跑到卷首
        assertEquals(6, BrfSplit.readingOfRaw(slice, 999))
    }

    @Test
    fun `纯 ASCII 判定`() {
        assertTrue(BrfSplit.isPlainAscii(bytesOf("abc\u000C\n")))
        assertFalse(BrfSplit.isPlainAscii(byteArrayOf(0x41, 0x80.toByte())))
    }

    @Test
    fun `书签跟着卷走之后仍落在原来那一行上`() {
        // 这是拆分里唯一会静默毁掉用户笔记的一步：原件阅读流下标 →
        // 原文字节下标 → 卷内阅读流下标。任一环节差一个字符，笔记就偏了，
        // 而且偏了也没人看得出来，所以这里逐段抽样比对「落点所在的那一行」。
        // 样本必须是纯 ASCII：卷内的文字是从字节还原的（ISO_8859_1），
        // 拿汉字做样本会先在编码这一步变成 '?'，比的就不是同一份东西了。
        val text = buildString {
            // 每卷页数下限就是 100，样本得比下限大得多才拆得开。
            for (p in 1..400) {
                for (l in 1..5) append("page").append(p).append(" line ").append(l).append('\n')
                if (p % 3 == 0) append('\n') // 掺空行，专门压空行折叠那一支
                append('\u000C')
            }
        }
        val bytes = bytesOf(text)
        val plan = BrfSplit.plan(bytes, perVolume = 100)
        assertTrue("样本要真的拆成多卷", plan.volumes.size >= 3)

        val whole = BrailleFileDecoder.toReadingStream(text)
        val map = BrfSplit.readingMap(text)
        var checked = 0
        for (reading in 0 until whole.length) {
            if (whole[reading] == '\n') continue // 落在换行符文上时行归属有歧义，跳过
            val raw = BrfSplit.rawOfReading(map, reading)
            if (raw < 0) continue
            val volume = plan.volumes.firstOrNull { raw >= it.start && raw < it.end } ?: continue
            val slice = String(bytes, volume.start, volume.end - volume.start, Charsets.ISO_8859_1)
            val stream = BrailleFileDecoder.toReadingStream(slice)
            val limit = stream.length
            if (limit <= 0) continue
            val inVolume = BrfSplit.readingOfRaw(slice, raw - volume.start).coerceIn(0, limit - 1)

            assertEquals(
                "落点在卷内偏了：原件 <${lineAt(whole, reading)}> / 卷内 <${lineAt(stream, inVolume)}>",
                lineAt(whole, reading),
                lineAt(stream, inVolume),
            )
            checked++
        }
        assertTrue("样本太短，什么都没比", checked > 200)
    }

    /** 下标所在那一行的文字（行首到行尾）。 */
    private fun lineAt(stream: String, index: Int): String {
        val start = stream.lastIndexOf('\n', index.coerceAtLeast(0) - 1) + 1
        val end = stream.indexOf('\n', start).let { if (it < 0) stream.length else it }
        return stream.substring(start, end)
    }
}
