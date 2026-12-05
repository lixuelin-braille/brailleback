package com.linxi.brailleback

import com.googlecode.eyesfree.braille.translate.TranslationResult
import com.linxi.brailleback.wrapping.HeadingLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 多宽度排版不变量：8~40 方（含常见 14/20/32/40）逐档验证。
 *
 * 为什么需要它：155 号决策卡把「适配各型号」定义成「同一套规则在任何方数下
 * 都不出错」，而不是给每个型号写一套版式。此前只有 20/30/32/40 四档的零散
 * 断言，8~16 方（Focus 14 Blue 这类窄屏）从未测过；窄屏是折行最容易退不动的
 * 档位，一旦行首出现闭标点，读者手指一摸就是错的。
 *
 * 口径：1 字 1 格、词间 1 空方、标点后不空方。语料是自撰的密集标点中文段落，
 * 覆盖逗号、冒号、问号、破折号与直角引号，专门制造「闭标点落在窗口边界」。
 */
class MultiWidthLayoutInvariantTest {

    private val blank = '\u2800'
    private val cell = '\u2801'
    private val punc = '\u2803'
    private val nl = '\n'

    /** 常见点显器宽度：8 方（最小可用）、12/14/16 方（口袋机）、20/24 方、32/40 方（桌面机上限）。 */
    private val widths = listOf(8, 12, 14, 16, 20, 24, 32, 40)

    private val corpus = listOf(
        "朋友，你有没有想过这个问题：为什么同一段文字，明眼人读起来顺顺当当，盲人读起来却磕磕绊绊？",
        "答案往往不在字词，而在版式。国标里写得很清楚——正文每段首行空两方，回行顶格；标题居中，且前面至少要空四方。",
        "这些规定看起来琐碎，实际决定了一个人能不能把注意力放在读上，而不是放在找上。",
        "我们这次做的改动只有两处：一是标题空方不足四方时顶格，二是段首缩进不再自成一行。",
        "改动不大，但把两个最容易让人走神的地方堵住了。",
        "有人会问：那三级以下的标题怎么办？按国标，特级和一级上下各空一行，二级上空下不空，三级不空。",
        "另一件事是导出：文件写盘时的折行必须和点显器上看到的一样，否则同一个人读同一段话，屏幕上合规，打印件里却有标点顶在行首。",
        "他说：我不管你们用什么办法，反正别让逗号跑到行首去。",
    )

    private class Built(
        val paragraphs: List<String>,
        val text: String,
        val sources: List<CellSource>,
    )

    private fun build(): Built {
        val puncChars = "，。；：、？！“”‘’（）《》—…"
        val paragraphs = ArrayList<String>()
        val src = StringBuilder()
        val cellSources = ArrayList<CellSource>()
        for (line in corpus) {
            val sb = StringBuilder()
            fun emit(c: Char, source: String?) {
                sb.append(c)
                src.append(source ?: ' ')
                cellSources.add(
                    if (c == blank || source == null) CellSource.NONE
                    else CellSource(SourceSpan(src.length - 1, src.length, source), source)
                )
            }
            for (ch in line) {
                if (puncChars.indexOf(ch) >= 0) {
                    emit(punc, ch.toString())
                } else {
                    emit(cell, ch.toString())
                    emit(blank, null)
                }
            }
            paragraphs.add(sb.toString())
        }
        return Built(paragraphs, src.toString(), cellSources)
    }

    /**
     * 折行结果。
     *
     * [firstOfPara] / [lastOfPara] 必须分开记：段末行天然不满（不计填充率），
     * 段首行允许以空方开头（缩进），回行则必须顶格。
     */
    private data class Line(
        val cells: String,
        val offset: Int,
        val firstOfPara: Boolean,
        val lastOfPara: Boolean,
    )

    private fun wrap(b: Built, w: Int, rules: BrailleBreakRules?): List<Line> {
        val out = ArrayList<Line>()
        var cellsBefore = 0
        for (raw in b.paragraphs) {
            val wrapped = BrailleLineWrap.wrap(raw, w, BrailleWrapMode.WORD, blank, rules, cellsBefore)
            var off = cellsBefore
            wrapped.forEachIndexed { i, l ->
                out.add(Line(l, off, i == 0, i == wrapped.lastIndex))
                off += l.length
            }
            cellsBefore += raw.length
        }
        return out
    }

    @Test
    fun `任意方数下都不出现行首闭标点、超宽与空行`() {
        val b = build()
        val totalCells = b.paragraphs.sumOf { it.length }
        val rules = BrailleBreakRules.fromCellSources(totalCells, b.text, b.sources)
        assertTrue("规则表必须建起来，否则本用例是空断言", rules != null)

        for (w in widths) {
            val lines = wrap(b, w, rules)
            assertTrue("$w 方：折行结果不能为空", lines.isNotEmpty())

            var head = 0
            var wide = 0
            var empty = 0
            var indented = 0
            var midLines = 0
            var midUsed = 0
            for (line in lines) {
                val l = line.cells
                if (l.length > w) wide++
                if (l.isEmpty()) {
                    empty++
                    continue
                }
                if (!line.lastOfPara) {
                    midLines++
                    midUsed += l.length
                }
                // 国标「回行顶格」：非段首行不得以空方开头。断点若把分隔空方
                // 留在下一行行首，读者会把它误当成缩进。
                if (!line.firstOfPara && l[0] == blank) indented++
                val c = b.text.getOrNull(line.offset)
                if (c != null && isClosingPunctuation(c)) head++
            }

            assertEquals("$w 方：行宽不得超过屏宽", 0, wide)
            assertEquals("$w 方：不得出现纯空行（段首缩进不许自成一行）", 0, empty)
            assertEquals("$w 方：行首不得是闭标点", 0, head)
            assertEquals("$w 方：回行必须顶格（非段首行不得以空方开头）", 0, indented)
            assertEquals(
                "$w 方：折行不得增删内容",
                b.paragraphs.joinToString(""),
                lines.joinToString("") { it.cells },
            )
            // 段中行填充率下限：窄屏退行空间小，但也不该低于 90%。
            val fillRate = midUsed * 100.0 / (midLines * w)
            assertTrue("$w 方：段中行填充率 $fillRate% 低于 90%", fillRate >= 90.0)
        }
    }

    @Test
    fun `窄屏最窄行仍容纳一个完整词`() {
        // 词粒度是「2 字 + 1 空方」= 3 格；任何方数下都不该出现 1~2 格的残行，
        // 那说明折行把词从中间切开了（读者会读成两个词）。
        val b = build()
        val rules = BrailleBreakRules.fromCellSources(
            b.paragraphs.sumOf { it.length }, b.text, b.sources)
        for (w in widths) {
            val shortest = wrap(b, w, rules).filter { it.cells.isNotEmpty() }.minOf { it.cells.length }
            assertTrue("$w 方：出现 $shortest 格残行，词被从中间切断", shortest >= 3)
        }
    }

    @Test
    fun `标题在窄屏上退化为顶格而不是半吊子居中`() {
        // 国标下限：居中需左右各 4 方，即标题格数 <= 屏宽 - 8。
        // 14 方是主流口袋机（Focus 14 Blue），此时只有 6 方以内的标题能居中；
        // 中文标题通常 8 字以上，故窄屏上「居中」这条版式手段实际失效。
        val fourteen = HeadingLayout.center(translation(ByteArray(8) { 1 }), 14)
        assertEquals("14 方、8 方标题：pad 不足 4，应顶格", 8, fourteen.cells.size)

        val twenty = HeadingLayout.center(translation(ByteArray(8) { 1 }), 20)
        assertEquals("20 方、8 方标题：(20-8)/2=6 >= 4，应居中", 14, twenty.cells.size)
        assertEquals("居中后第一格必须仍在原位", 1.toByte(), twenty.cells[6])

        // 8 方屏：任何标题都无法居中（屏宽 - 8 = 0），必须顶格且不越界。
        val eight = HeadingLayout.center(translation(ByteArray(6) { 1 }), 8)
        assertEquals("8 方：无居中还手空间，顶格", 6, eight.cells.size)
    }

    @Test
    fun `段首缩进在窄屏上不做缩减`() {
        // 2 方是语义常量：盲文词间空方就是 1 方，缩进降到 1 方读者摸不出段首。
        // 8 方屏上它占 25%，仍不许缩。
        val applied = com.linxi.brailleback.wrapping.ParagraphIndent.apply(
            text = "段首内容",
            translation = translation(ByteArray(6) { 1 }),
            indentFirst = true,
        )
        assertEquals("缩进 2 方必须原样加上", 8, applied.cells.size)
    }

    /**
     * 列表项悬垂缩进的多宽度不变量：8~40 方每一档都要满足三条。
     *
     * - 每行不超过屏宽；
     * - 列表项的每一行（首行与回行）都从两方空方起头；
     * - 折行不增删正文格（缩进是版式加的，不算正文）。
     */
    @Test
    fun `列表项在 8~40 方各档都保持两方悬垂缩进且不超宽`() {
        // 每个词「2 实方 + 1 空方」，20 个词足够在 40 方屏上也折行。
        val unit = "$cell$cell$blank"
        val stream = unit.repeat(20).dropLast(1)
        val totalCells = stream.length
        for (w in widths) {
            val result = BrailleExporter.export(
                stream = stream,
                format = BrailleExportFormat.BRF,
                geometry = PageGeometry(w, 25),
                listCells = setOf(0),
            )
            val lines = result.content.split("\r\n")
            assertTrue("$w 方：折行结果不能为空", lines.isNotEmpty())
            var body = 0
            for (line in lines) {
                assertTrue("$w 方：行宽 ${line.length} 超过屏宽", line.length <= w)
                assertTrue(
                    "$w 方：「$line」没有从两方缩进起头（悬垂缩进断了）",
                    line.startsWith("  ") && line.length > 2,
                )
                body += line.length - 2
            }
            assertEquals("$w 方：缩进之外不得增删正文格", totalCells, body)
        }
    }

    private fun translation(cells: ByteArray) = TranslationResult(
        cells,
        IntArray(cells.size) { it },
        IntArray(cells.size) { it },
        0,
    )
}
