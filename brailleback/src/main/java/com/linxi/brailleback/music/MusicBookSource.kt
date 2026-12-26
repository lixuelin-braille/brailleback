/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 音乐文档 → 「虚拟书」：简谱文本与 MusicXML 乐谱统一编成阅读器能直接吃的三件套
 * （原文、盲文流、逐格源下标），书籍阅读的翻页 / 目录 / 进度 / 书签因此复用，
 * 不再单独维护一套音乐阅读页。
 *
 * 同步单位是「块」＝原文的一行（一小节摘要、一行简谱各算一块）。一块的所有盲文格都
 * 挂到该行行首这一个源下标上，口径与 math/MathBookSource.kt 一致：屏幕只显示原文，
 * 点显器只吃盲文，两边不必逐字对齐。
 *
 * 纯 JVM，不依赖 Android；简谱点位全部走 MusicTables 现成表，不写字面点位常量。
 */

package com.linxi.brailleback.music

import org.w3c.dom.Element
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import org.xml.sax.InputSource

/** 音乐文档来源形态：简谱文本 / MusicXML 乐谱。 */
internal enum class MusicKind { JIANPU, MUSICXML }

/** 一本音乐「虚拟书」：原文、盲文流与逐格源下标。 */
internal data class MusicBook(
    /** 屏幕正文：简谱原文（简谱源）或每小节音名摘要（MusicXML）。 */
    val sourceText: String,
    /** 盲文流：U+2800..U+28FF 与 '\n'。 */
    val brailleText: String,
    /** 与 brailleText 里每个非换行字符一一对应的 sourceText 下标（块首）。 */
    val cellPositions: IntArray,
    /** 原文非空但一个方都没出成的行数（整行没译出来，给用户报一句）。 */
    val emptyLines: Int,
    val kind: MusicKind,
    /** 超标准时值口径、按延续音头重复的延音记号个数（简谱）。 */
    val extensionDashes: Int = 0,
    /** 八度后缀越界（夹紧到 0..8）的记号个数（简谱）。 */
    val octaveOverflow: Int = 0,
    /** 跳过的缺音高音符（带小节号说明，MusicXML）。 */
    val skippedNotes: List<String> = emptyList(),
) {
    val lines: Int get() = if (sourceText.isEmpty()) 0 else sourceText.count { it == '\n' } + 1
    val cells: Int get() = cellPositions.size
}

internal object MusicBookSource {

    private const val BRAILLE_START = 0x2800
    private const val BRAILLE_END = 0x28FF

    /**
     * 编成一本音乐虚拟书。
     *
     * @param text 抽取出来的整篇纯文本（简谱原文或 MusicXML 全文）
     * @param kind 文档形态：简谱 / MusicXML
     * @param dotsPerCell 6 或 8
     * @param cellsPerLine 每行方数；简谱只在小节边界折行
     */
    fun build(
        text: String,
        kind: MusicKind,
        dotsPerCell: Int = 6,
        cellsPerLine: Int = 40,
    ): MusicBook {
        val source = text.replace("\r\n", "\n").replace('\r', '\n')
        if (source.isEmpty()) return MusicBook("", "", IntArray(0), 0, kind)
        return when (kind) {
            MusicKind.JIANPU -> buildJianpu(source, cellsPerLine)
            MusicKind.MUSICXML -> buildMusicXml(source, dotsPerCell, cellsPerLine)
        }
    }

    // ------------------------------------------------------------ 简谱

    private fun buildJianpu(source: String, cellsPerLine: Int): MusicBook {
        val result = JianpuParser.parse(source, cellsPerLine)
        return MusicBook(
            sourceText = source,
            brailleText = result.brailleText,
            cellPositions = result.cellPositions,
            emptyLines = result.emptyLines,
            kind = MusicKind.JIANPU,
            extensionDashes = result.extensionDashes,
            octaveOverflow = result.octaveOverflow,
        )
    }

    // ------------------------------------------------------------ MusicXML

    private fun buildMusicXml(source: String, dotsPerCell: Int, cellsPerLine: Int): MusicBook {
        val summaries = summarize(source)
        val sourceText = summaries.joinToString("\n")
        val encoded = runCatching {
            MusicBraille.encode(source, dotsPerCell = dotsPerCell, cellsPerLine = cellsPerLine)
        }.getOrNull()
        if (encoded == null) {
            // 乐谱标记读不出来：摘要留给屏幕，盲文留空，整行记一笔未译出，不抛到界面层。
            val empty = if (summaries.isEmpty()) 0 else 1
            return MusicBook(sourceText, "", IntArray(0), empty, MusicKind.MUSICXML)
        }

        // 编码器在每两小节（或两声部）之间发一个空方 U+2800，按它切块；
        // 块数比摘要行多时，多出来的块并到最后一行，位置下标不越界。
        val blocks = encoded.unicode.split('\u2800').toMutableList()
        val lineCount = summaries.size
        if (blocks.size > lineCount && lineCount > 0) {
            val merged = blocks.subList(lineCount - 1, blocks.size).joinToString("\u2800")
            blocks.subList(lineCount - 1, blocks.size).clear()
            blocks.add(merged)
        }

        val starts = lineStarts(sourceText)
        val braille = StringBuilder(encoded.unicode.length)
        val positions = ArrayList<Int>(encoded.cells.size)
        val limit = minOf(blocks.size, lineCount)
        for (blockIndex in 0 until limit) {
            val start = starts[blockIndex]
            // 块与块之间那个空方是普通小节线，本身要留在点位里（不然小节边界就没了），
            // 它挂到下一小节那一行。
            if (blockIndex > 0) {
                braille.append('\u2800')
                positions.add(start)
            }
            for (ch in blocks[blockIndex]) {
                braille.append(ch)
                if (ch == '\n') continue
                positions.add(start)
            }
        }
        return MusicBook(
            sourceText,
            braille.toString(),
            positions.toIntArray(),
            0,
            MusicKind.MUSICXML,
            skippedNotes = encoded.skippedNotes,
        )
    }

    /** 轻量摘要：每个 `<measure>` 一行，音名取 `<step><octave>`，休止记「休止」。 */
    private fun summarize(xml: String): List<String> {
        val root = parseRoot(xml) ?: return emptyList()
        val measures = when (localNameOf(root)) {
            "score-partwise" -> root.childElements("part").flatMap { it.childElements("measure") }
            else -> root.childElements("measure")
        }
        return measures.mapIndexed { index, measure ->
            val items = measure.childElements("note").mapNotNull { note ->
                if (note.child("rest") != null) return@mapNotNull "休止"
                val pitch = note.child("pitch") ?: return@mapNotNull null
                val step = pitch.childText("step") ?: return@mapNotNull null
                val octave = pitch.childText("octave") ?: return@mapNotNull null
                "$step$octave"
            }
            "小节 ${index + 1}: " + items.joinToString(" ")
        }
    }

    private fun parseRoot(xml: String): Element? = runCatching {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = false
        factory.isValidating = false
        runCatching {
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        }
        factory.newDocumentBuilder().parse(InputSource(StringReader(xml))).documentElement
    }.getOrNull()

    // ------------------------------------------------------------ 下标口径

    /** 每行在 sourceText 里的起始下标（与 MathBookSource 同一口径）。 */
    private fun lineStarts(source: String): List<Int> {
        val starts = ArrayList<Int>()
        var start = 0
        for (line in source.split('\n')) {
            starts.add(start)
            start += line.length + 1
        }
        return starts
    }

    /** 盲文流里非换行字符数（自检用）。 */
    internal fun nonNewline(text: String): Int = text.count { it.code in BRAILLE_START..BRAILLE_END }
}
