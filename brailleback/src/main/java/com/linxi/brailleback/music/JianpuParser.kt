/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 简谱文本解析：记号 → MusicTables 现成点位表。语法口径：
 * - 记号之间用空白分隔（空格 / 制表符都算），换行换块；
 * - 1–7 唱名音符，默认四分音符形；0 四分休止；
 * - | 小节线（空方）；|| / |] 乐段终止；|]| / ] 全曲终止；
 * - 前缀 # 升、b 降、n 还原（紧贴或空格分隔都认）；后缀 . 附点（最多两个）；
 * - 后缀 ' 升八度、, 降八度（也接受 ↑ / ↓）；
 * - 不认识的记号：整行按「没译出来」记账，该行盲文留空，不抛异常。
 *
 * 音组号省略规则与 MusicEncoder.emitOctaveIfNeeded 一致：首音必发；
 * 同音组内音级差 ≤5 省略、≥6 重发；跨音组差 ≤3 省略、≥4 重发（按自然音级音程）。
 *
 * 折行只在小节边界：一小节整体放不下就自己独占一行，宁可超一点也不把小节劈开，
 * 行与行之间不补小节未完号。
 */

package com.linxi.brailleback.music

import kotlin.math.abs

internal object JianpuParser {

    /** 解析结果：盲文流、逐格源下标、整行没译出的行数。 */
    internal data class Result(
        val brailleText: String,
        val cellPositions: IntArray,
        val emptyLines: Int,
    )

    private data class Pitch(val degree: Int, val octave: Int) {
        val position: Int get() = octave * 7 + (degree - 1)
    }

    private data class ParsedNote(
        val isRest: Boolean,
        val degree: Int,
        val octave: Int,
        val dots: Int,
        val accidental: Char?,
    )

    fun parse(text: String, cellsPerLine: Int): Result {
        val source = text.replace("\r\n", "\n").replace('\r', '\n')
        val lines = source.split('\n')
        val brailleLines = mutableListOf<String>()
        val positions = mutableListOf<Int>()
        var emptyLines = 0
        var lineStart = 0
        for (line in lines) {
            val blocks = parseLine(line)
            if (blocks == null) {
                if (line.isNotBlank()) emptyLines++
                brailleLines.add("")
                lineStart += line.length + 1
                continue
            }
            flushLayout(blocks, cellsPerLine, lineStart, brailleLines, positions)
            lineStart += line.length + 1
        }
        return Result(brailleLines.joinToString("\n"), positions.toIntArray(), emptyLines)
    }

    /** 一行解析成若干小节块；记号认不出来返回 null（整行未译出）。 */
    private fun parseLine(line: String): List<List<IntArray>>? {
        val tokens = line.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        val blocks = mutableListOf<MutableList<IntArray>>()
        var current = mutableListOf<IntArray>()
        var pendingAccidental: Char? = null
        var lastPitch: Pitch? = null
        for (token in tokens) {
            val barline = barlineCells(token)
            if (barline != null) {
                current.addAll(barline)
                blocks.add(current)
                current = mutableListOf()
                pendingAccidental = null
            } else if (token.length == 1 && token[0] in "#bn") {
                pendingAccidental = token[0]
            } else {
                val note = parseNote(token) ?: return null
                if (note.isRest) {
                    current.add(MusicTables.restCells(MusicShape.QUARTER))
                } else {
                    val accidental = pendingAccidental ?: note.accidental
                    accidentalCell(accidental)?.let { current.add(it) }
                    val pitch = Pitch(note.degree, note.octave)
                    if (needsOctave(lastPitch, pitch)) {
                        current.addAll(MusicTables.octaveSigns[pitch.octave.coerceIn(0, 8)]!!)
                    }
                    current.add(MusicTables.noteCells(MusicShape.QUARTER, pitch.degree))
                    repeat(note.dots) { current.add(MusicTables.dot) }
                    lastPitch = pitch
                }
                pendingAccidental = null
            }
        }
        if (current.isNotEmpty()) blocks.add(current)
        return blocks
    }

    private fun parseNote(token: String): ParsedNote? {
        if (token.isEmpty()) return null
        var index = 0
        var accidental: Char? = null
        if (token[0] in "#bn") {
            accidental = token[0]
            index = 1
        }
        if (index >= token.length || token[index] !in '0'..'7') return null
        val digit = token[index]
        index++
        var dots = 0
        var up = 0
        var down = 0
        while (index < token.length) {
            when (token[index]) {
                '.' -> dots++
                '\'', '↑' -> up++
                ',', '↓' -> down++
                else -> return null
            }
            index++
        }
        if (dots > 2) return null
        val octave = 4 + up - down
        return ParsedNote(
            isRest = digit == '0',
            degree = digit - '0',
            octave = octave,
            dots = dots,
            accidental = accidental,
        )
    }

    private fun barlineCells(token: String): List<IntArray>? = when (token) {
        "|" -> listOf(MusicTables.measureGap)
        "||", "|]" -> MusicTables.sectionEnd
        "|]|", "]" -> MusicTables.pieceEnd
        else -> null
    }

    private fun accidentalCell(sign: Char?): IntArray? = when (sign) {
        '#' -> MusicTables.sharp
        'b' -> MusicTables.flat
        'n' -> MusicTables.natural
        else -> null
    }

    /** 与 MusicEncoder.needsOctave 同一口径：首音必发；同组 ≥6 度、跨组 ≥4 度重发。 */
    private fun needsOctave(prev: Pitch?, curr: Pitch): Boolean {
        if (prev == null) return true
        val interval = abs(curr.position - prev.position) + 1
        return if (curr.octave == prev.octave) interval >= 6 else interval >= 4
    }

    /** 小节边界折行：当前行放不下整小节就换行；单小节超宽也独占一行。 */
    private fun flushLayout(
        blocks: List<List<IntArray>>,
        cellsPerLine: Int,
        lineStart: Int,
        brailleLines: MutableList<String>,
        positions: MutableList<Int>,
    ) {
        var current = mutableListOf<IntArray>()
        for (block in blocks) {
            if (current.isNotEmpty() && current.size + block.size > cellsPerLine) {
                flush(current, lineStart, brailleLines, positions)
                current = mutableListOf()
            }
            current.addAll(block)
        }
        flush(current, lineStart, brailleLines, positions)
    }

    private fun flush(
        line: MutableList<IntArray>,
        lineStart: Int,
        brailleLines: MutableList<String>,
        positions: MutableList<Int>,
    ) {
        if (line.isEmpty()) return
        brailleLines.add(line.joinToString("") { (0x2800 + it[0]).toChar().toString() })
        repeat(line.size) { positions.add(lineStart) }
    }
}
