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
    fun `short continuation ending with closing quote stays in the same paragraph`() {
        // 真实页 240：段末“们，到时候你去我家。”后面跟着右引号，但仍是上一行的续句。
        val text = """
            时间的列车开到了这一年的深冬，1985年的元旦刚刚过去，就一连阴沉了
            两天，北风渐起，推着乌云在天空盘桓，黄叶被北风蹂躏着，飘向更高的天空。这
            一天是周五，到了傍晚的时候，夏念祥与端木钰晴在校园中梧桐树对峙着的道
            路上散步。端木钰晴穿了件高领的黑色皮毛长风衣，一头乌发从领上呈瀑布状
            笔直落下，更衬得她俏脸如玉。两人见面后，迎着被风卷起直拍面的黄叶默默走
            了一段路，端木钰晴好像经过很大的努力，沉默了一会儿，说：“明天是周六，你
            有空么？”夏念祥本来准备去市里参加一个秘书培训班，但他忙说：“没有事情。
            你有事么？”端木钰晴低下头，红云满脸：“我爸想……想见见你。”夏念祥心中一
            动，忙说：“好啊！只要伯父有时间，我随时听候！”端木钰晴裹裹风衣以迎接将至
            的一阵冷风，说：“明天上午九点，我们在校门口见面，我爸的司机开车来接我
            们，到时候你去我家。”
            夏念祥激动得一夜未眠，第二天早上就把他平常出席会议的压轴衣服——
        """.trimIndent()
        val lines = PdfParagraphs.rebuild(text).split('\n').filter { it.isNotBlank() }
        assertEquals(2, lines.size)
        assert(lines[0].endsWith("我们在校门口见面，我爸的司机开车来接我们，到时候你去我家。”"))
        assert(lines[1].startsWith("夏念祥激动得一夜未眠"))
    }

    @Test
    fun `short heading without closing punctuation still starts its own paragraph`() {
        val text = "这一整行排得满满的，一直排到版心的右边才换行，说明后面还有很多内容要接着写\n" +
            "小标题\n这一段的正文同样排得满满当当一直到版心的右边才换行，还没说完"
        val lines = PdfParagraphs.rebuild(text).split('\n').filter { it.isNotBlank() }
        assertEquals(3, lines.size)
        assertEquals("小标题", lines[1])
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
