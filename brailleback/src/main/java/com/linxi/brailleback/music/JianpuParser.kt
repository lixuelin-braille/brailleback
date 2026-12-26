/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 简谱文本解析：记号 → MusicTables 现成点位表。语法口径：
 * - 记号之间用空白分隔（空格 / 制表符都算），换行换块；
 * - 1–7 唱名音符，默认四分音符形；0 四分休止；
 * - | 小节线（空方）；|| / |] 乐段终止；|]| / ] 全曲终止；
 * - 前缀 # 升、b 降、n 还原（紧贴或空格分隔都认）；后缀 . 附点（最多两个）；
 * - 后缀 ' 升八度、, 降八度（也接受 ↑ / ↓）；八度夹紧到 0..8，越界计数；
 * - 延音记号 - / – / —：延续上一音。1 个延音位按二分音符形，≥3 个按全音符形，
 *   超出标准时值的延音记号按「延续音头」重复本音并计入 [Result.extensionDashes]，
 *   不把整行判成未译；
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

    /** 解析结果：盲文流、逐格源下标、整行没译出的行数，以及未能按标准口径出方的记号计数。 */
    internal data class Result(
        val brailleText: String,
        val cellPositions: IntArray,
        val emptyLines: Int,
        /** 超出标准时值口径、按延续音头重复处理的延音记号个数。 */
        val extensionDashes: Int = 0,
        /** 八度后缀越界（夹紧到 0..8）的记号个数。 */
        val octaveOverflow: Int = 0,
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
        val octaveOverflow: Boolean,
    )

    /** 延音记号：ASCII 连字符、en dash、em dash。 */
    private fun isDash(token: String): Boolean =
        token == "-" || token == "–" || token == "—"

    fun parse(text: String, cellsPerLine: Int): Result {
        val source = text.replace("\r\n", "\n").replace('\r', '\n')
        val lines = source.split('\n')
        val brailleLines = mutableListOf<String>()
        val positions = mutableListOf<Int>()
        var emptyLines = 0
        var extensionDashes = 0
        var octaveOverflow = 0
        var lineStart = 0
        for (line in lines) {
            val blocks = parseLine(line) { ext, oct ->
                extensionDashes += ext
                octaveOverflow += oct
            }
            if (blocks == null) {
                if (line.isNotBlank()) emptyLines++
                brailleLines.add("")
                lineStart += line.length + 1
                continue
            }
            flushLayout(blocks, cellsPerLine, lineStart, brailleLines, positions)
            lineStart += line.length + 1
        }
        return Result(
            brailleLines.joinToString("\n"),
            positions.toIntArray(),
            emptyLines,
            extensionDashes,
            octaveOverflow,
        )
    }

    /** 一行解析成若干小节块；记号认不出来返回 null（整行未译出）。 */
    @Suppress("CyclomaticComplexMethod", "LoopWithTooManyJumpStatements") // 记号循环：小节线/变音/延音/音符各一支，拆开会共享一堆局部状态
    private fun parseLine(
        line: String,
        onCount: (extensionDashes: Int, octaveOverflow: Int) -> Unit,
    ): List<List<IntArray>>? {
        val tokens = line.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        val blocks = mutableListOf<MutableList<IntArray>>()
        var current = mutableListOf<IntArray>()
        var pendingAccidental: Char? = null
        var lastPitch: Pitch? = null
        var lastNoteDegree: Int? = null
        var lastNoteShape: MusicShape? = null
        var extTotal = 0
        var octTotal = 0
        var continuation = 0
        var i = 0
        while (i < tokens.size) {
            val token = tokens[i]
            val barline = barlineCells(token)
            if (barline != null) {
                current.addAll(barline)
                blocks.add(current)
                current = mutableListOf()
                pendingAccidental = null
                // 小节线不重置音组号判断：跨小节仍在同组五度内就不重发（与既有用例一致）。
                lastNoteDegree = null
                lastNoteShape = null
                continuation = 0
                i++
                continue
            }
            if (token.length == 1 && token[0] in "#bn") {
                pendingAccidental = token[0]
                i++
                continue
            }
            if (isDash(token)) {
                // 延音记号：必须延续上一音；前面没有音就是不认识的记号，整行未译出。
                val degree = lastNoteDegree
                val shape = lastNoteShape
                if (degree == null || shape == null) return null
                continuation++
                if (continuation > dashBudget(shape)) {
                    current.add(MusicTables.noteCells(shape, degree))
                    extTotal++
                }
                i++
                continue
            }
            val note = parseNote(token) ?: return null
            val dashes = countLeadingDashes(tokens, i + 1)
            i += 1 + dashes
            continuation = dashes
            if (note.octaveOverflow) octTotal++
            if (note.isRest) {
                current.add(MusicTables.restCells(restShapeFor(dashes)))
                lastPitch = null
                lastNoteDegree = null
                lastNoteShape = null
                continue
            }
            val accidental = pendingAccidental ?: note.accidental
            accidentalCell(accidental)?.let { current.add(it) }
            val shape = shapeForDashes(dashes)
            val pitch = Pitch(note.degree, note.octave)
            if (needsOctave(lastPitch, pitch)) {
                current.addAll(MusicTables.octaveSigns[pitch.octave]!!)
            }
            current.add(MusicTables.noteCells(shape, pitch.degree))
            repeat(note.dots) { current.add(MusicTables.dot) }
            // 超出标准时值的延音位：按延续音头重复本音并计数。
            val extra = dashes - dashBudget(shape)
            if (extra > 0) {
                repeat(extra) { current.add(MusicTables.noteCells(shape, pitch.degree)) }
                extTotal += extra
            }
            lastPitch = pitch
            lastNoteDegree = pitch.degree
            lastNoteShape = shape
            pendingAccidental = null
        }
        if (current.isNotEmpty()) blocks.add(current)
        onCount(extTotal, octTotal)
        return blocks
    }

    /** 统计紧随记号之后的延音记号个数（遇到下一个音/小节线/变音即停）。 */
    private fun countLeadingDashes(tokens: List<String>, from: Int): Int {
        var j = from
        while (j < tokens.size && isDash(tokens[j])) j++
        return j - from
    }

    /** 延音位数对应的书写形状：1 个延音位 = 二分；≥3 个 = 全音符；2 个按二分口径兜底。 */
    private fun shapeForDashes(dashes: Int): MusicShape = when {
        dashes == 1 -> MusicShape.HALF
        dashes >= 3 -> MusicShape.WHOLE
        dashes == 2 -> MusicShape.HALF
        else -> MusicShape.QUARTER
    }

    /** 各形状自带的标准延音位数：四分 0、二分 1、全音符 3。 */
    private fun dashBudget(shape: MusicShape): Int = when (shape) {
        MusicShape.WHOLE -> 3
        MusicShape.HALF -> 1
        MusicShape.QUARTER, MusicShape.EIGHTH -> 0
    }

    /** 休止符跟随延音位：按对应形状取休止。 */
    private fun restShapeFor(dashes: Int): MusicShape = shapeForDashes(dashes)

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
        val rawOctave = 4 + up - down
        // 八度夹紧到表内 0..8；越界不拒收，交由上层计数播报。
        val octave = rawOctave.coerceIn(0, 8)
        return ParsedNote(
            isRest = digit == '0',
            degree = digit - '0',
            octave = octave,
            dots = dots,
            accidental = accidental,
            octaveOverflow = rawOctave != octave,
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
