package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * PDF 段落重建：把版面硬换行拼回段落。
 *
 * 语料按真实 PDF 抽取的形态造：一行接近版心宽、断在句子中间；段末那行短一截。
 */
class PdfParagraphsTest {

    @Test
    fun `chinese hard wraps are merged into one paragraph`() {
        val text = """
            BLE MIDI Bridge 用于在 Windows 上管理蓝牙 MIDI 设备，快速连接蓝牙
            MIDI 设备。不管是电吹管还是 MIDI 键盘等，只要支持标准的 BLE MIDI，
            就可以用 BLE MIDI Bridge 连接到 Windows 电脑。
        """.trimIndent()
        val out = PdfParagraphs.rebuild(text)
        assertEquals(1, out.split('\n').size)
        assert(out.startsWith("BLE MIDI Bridge 用于在 Windows"))
        assert(out.endsWith("连接到 Windows 电脑。"))
    }

    @Test
    fun `full width line ending with a period keeps merging`() {
        // 中文正好把一句排到版心边上，句号不是段落结束的信号。
        val text = "BLE MIDI Bridge 用于在 Windows 上管理蓝牙 MIDI 设备，快速连接蓝牙 MIDI 设备。\n" +
            "不管是电吹管还是 MIDI 键盘等，只要支持标准的 BLE MIDI，就可以用 BLE MIDI Bridge。"
        val out = PdfParagraphs.rebuild(text)
        assertEquals(1, out.split('\n').size)
    }

    @Test
    fun `short line ending the paragraph closes it`() {
        val text = "这一整行排得满满的，一直排到版心的右边才换行，说明后面还有很多内容要接着写\n短尾。\n" +
            "下一段正文又从这里开始，同样排得满满当当一直到版心的右边才换行，还没说完"
        val lines = PdfParagraphs.rebuild(text).split('\n').filter { it.isNotBlank() }
        assertEquals(2, lines.size)
        assertEquals("这一整行排得满满的，一直排到版心的右边才换行，说明后面还有很多内容要接着写短尾。", lines[0])
    }

    @Test
    fun `blank line separates paragraphs`() {
        val out = PdfParagraphs.rebuild("上一段的正文\n\n下一段的正文")
        assertEquals("上一段的正文\n\n下一段的正文", out)
    }

    @Test
    fun `list item starts its own paragraph`() {
        val text = "以下设备经过网友测试能够正常使用\n·电吹管：无笛 oodi C1/C2\n·蓝牙 MIDI 发射器：CME WIDI Master"
        val lines = PdfParagraphs.rebuild(text).split('\n')
        assertEquals(3, lines.size)
        assert(lines[1].startsWith("·电吹管"))
    }

    @Test
    fun `english wrap gets a space and keeps words whole`() {
        val text = "This book explains how braille\nreaders work with a display."
        assertEquals(
            "This book explains how braille readers work with a display.",
            PdfParagraphs.rebuild(text)
        )
    }

    @Test
    fun `hyphenated word is rejoined`() {
        val text = "The display under-\nstands the protocol."
        assertEquals("The display understands the protocol.", PdfParagraphs.rebuild(text))
    }

    @Test
    fun `hanging indent continues the same paragraph`() {
        // 中文 PDF 里条目的续行是悬挂缩进，不能被当成新段。
        val text = "2. 电脑内置蓝牙，或者使用USB 蓝牙接收器。蓝牙版本较旧的可能支持不好，建议选择\n  蓝牙5.3 以上的接收器。"
        val lines = PdfParagraphs.rebuild(text).split('\n')
        assertEquals(1, lines.size)
        assert(lines[0].endsWith("建议选择蓝牙5.3 以上的接收器。"))
    }

    @Test
    fun `line ending with a page number closes the paragraph`() {
        val text = "第一章 盲文点显器的基本原理与技术发展概况，本章介绍点显器的工作方式……  12\n第二章 蓝牙协议与设备适配"
        val lines = PdfParagraphs.rebuild(text).split('\n')
        assertEquals(2, lines.size)
    }

    @Test
    fun `rebuild is idempotent`() {
        val text = "第一段到这里就结束了。\n第二段从这里开始，写得很长很长很长很长很长很长很长很长很长很长很长很长很长很长"
        val once = PdfParagraphs.rebuild(text)
        assertEquals(once, PdfParagraphs.rebuild(once))
    }

    @Test
    fun `visual width counts full width as two`() {
        assertEquals(6, PdfParagraphs.visualWidth("盲文ab"))
    }
}
