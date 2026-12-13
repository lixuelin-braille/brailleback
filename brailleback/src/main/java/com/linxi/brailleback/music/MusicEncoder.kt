/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * MusicXML 遍历器 + 盲文编码器（纯 JVM，不依赖 Android）。
 *
 * 规则口径全部取自 GB/T 16431-2008《中国盲文音乐符号》，逐处注明条款：
 * - 音符/休止：形状由 `<type>` 定（5.1.1.1、5.1.2）；同形不同值时补音符时值区分号（5.1.1.2）；
 * - 音组号：首个音符必发；同音组五度内、不同音组三度内不发（5.1.4.2）；
 * - 变音：写音符前，一小节内对同音名有效，不升降时补还原号（5.1.7.2）；
 * - 小节线：普通乐谱用空一方；一小节未完折行，行末补小节未完号 ⠢（5.1.5.2）；
 * - 全曲/乐段终止：`light-heavy` → 全曲终止号，`light-light`/`heavy-light` → 乐段终止号；
 * - 和弦：最低音按音符写，上方各音用音程号（3.7 直线记谱法、5.5.1；9 度以上先补音组号，5.5.2）；
 * - 连音符：三连音 ⠒⠃，其余 ⠼ 段用降位数字（5.1.10）。
 *
 * 未实现（国标写法本轮未核清，见 docs/237）：拍号(5.1.6)、调号(5.1.8)、连线(5.1.9)、
 * 同度音程号、倚音/装饰音、力度速度术语、歌词与词谱对应、音符简写法(5.1.1.3)。
 * 这些不是静默出错：遇到时按「不发该符号」处理，乐谱主体仍然成形。
 */

package com.linxi.brailleback.music

import org.w3c.dom.Element
import java.lang.Math.abs

/** 换行排版单元：不进点位数组，只在 unicode 里出现；与会话层既有 LINE_BREAK 口径一致。 */
internal const val MUSIC_LINE_BREAK: Int = -1

/** 去掉命名空间前缀：musicxml 元素名可能带前缀。 */
internal fun localNameOf(elem: Element): String = elem.nodeName.substringAfter(':')

/** 一个音的音级与音组：position = octave * 7 + (音级-1)，用于算自然音级音程。 */
private data class Pitch(val step: Char, val degree: Int, val octave: Int) {
    val position: Int get() = octave * 7 + (degree - 1)
}

/** 一个音符/休止/和弦成员解析后的形态。 */
private data class NoteInfo(
    val isRest: Boolean,
    val isChordMember: Boolean,
    val measureRest: Boolean,
    val pitch: Pitch?,
    val shape: MusicShape,
    val typeName: String,
    val dots: Int,
    val accidental: String?,
    val tuplet: Int?,
)

internal class MusicEncoder(
    private val dotsPerCell: Int,
    private val cellsPerLine: Int,
) {
    private val out = mutableListOf<Int>()
    private var cellsOnLine = 0

    /** 上一音符的音高（休止不动它，和弦成员不更新它）。 */
    private var lastPitch: Pitch? = null

    /** 同形不同值判据：上一个音符/休止的形状与 `<type>` 全名。 */
    private var lastShape: MusicShape? = null
    private var lastTypeName: String? = null

    /** 本小节已发过的变音记号：音名 → 记号名（5.1.7.2 一小节内对同音名有效）。 */
    private val measureAccidentals = mutableMapOf<Char, String>()

    private var currentTuplet: Int? = null

    /** 上一小节已收尾（小节线已发），折行时不需要补小节未完号。 */
    private var measureClosed = false

    fun encode(root: Element): MusicBrailleResult {
        when (localNameOf(root)) {
            "score-partwise" -> {
                val parts = root.childElements("part")
                require(parts.isNotEmpty()) { "乐谱里没有 <part>" }
                parts.forEachIndexed { index, part ->
                    resetPartState()
                    part.childElements("measure").forEach { emitMeasure(it) }
                    if (index != parts.lastIndex) newLine()
                }
            }
            // score-timewise：小节在外、声部在内，按文档顺序串成一条流，状态不按声部分割。
            else -> {
                resetPartState()
                root.childElements("measure").forEach { measure ->
                    measure.childElements("part").forEach { emitMeasure(it) }
                }
            }
        }
        val cells = out.filter { it != MUSIC_LINE_BREAK }.toIntArray()
        if (dotsPerCell == 6) {
            cells.forEach { mask -> require(mask and 0xC0 == 0) { "6 点位第 7/8 点必须为 0：$mask" } }
        }
        val unicode = buildString(out.size) {
            for (mask in out) {
                if (mask == MUSIC_LINE_BREAK) append('\n') else append((0x2800 + mask).toChar())
            }
        }
        return MusicBrailleResult(unicode = unicode, cells = cells, dotsPerCell = dotsPerCell)
    }

    private fun resetPartState() {
        lastPitch = null
        lastShape = null
        lastTypeName = null
        measureAccidentals.clear()
        currentTuplet = null
        measureClosed = false
    }

    // ---------------------------------------------------------------- 小节

    private fun emitMeasure(measure: Element) {
        measureAccidentals.clear()
        currentTuplet = null
        var chordRun = mutableListOf<NoteInfo>()
        var endStyle: String? = null
        for (child in measure.childElements()) {
            when (localNameOf(child)) {
                "note" -> {
                    val info = parseNote(child)
                    if (info.isChordMember && chordRun.isNotEmpty()) {
                        chordRun.add(info)
                    } else {
                        if (chordRun.isNotEmpty()) emitChord(chordRun)
                        chordRun = mutableListOf(info)
                    }
                }
                "barline" -> {
                    val location = child.getAttribute("location")
                    if (location.isEmpty() || location == "right") {
                        endStyle = child.childText("bar-style")
                    }
                }
                // attributes(divisions/time/key/clef)、backup、forward、direction、sound、
                // print 等不影响已核实的点位，按跳过处理。
                else -> Unit
            }
        }
        if (chordRun.isNotEmpty()) emitChord(chordRun)
        emitMeasureEnd(endStyle)
    }

    /** 小节收尾：普通小节线=空一方；终止线换成全曲/乐段终止号（5.1.5.1、5.1.5.2）。 */
    private fun emitMeasureEnd(endStyle: String?) {
        val cells = when (endStyle) {
            "light-heavy" -> MusicTables.pieceEnd
            "light-light", "heavy-light" -> MusicTables.sectionEnd
            else -> listOf(MusicTables.measureGap)
        }
        if (cellsPerLine > 0 && cellsOnLine > 0 && cellsOnLine + cells.size > cellsPerLine) newLine()
        emitCells(cells)
        measureClosed = true
    }

    // ---------------------------------------------------------------- 音符

    private fun parseNote(elem: Element): NoteInfo {
        val rest = elem.child("rest") != null
        val measureRest = elem.child("rest")?.getAttribute("measure") == "yes"
        val typeName = elem.childText("type") ?: "quarter"
        val shape = shapeOf(typeName)
        val dots = elem.childElements("dot").size
        val accidental = accidentalOf(elem)
        val actualNotes = elem.child("time-modification")?.childText("actual-notes")?.toIntOrNull()
        val pitchElement = elem.child("pitch")
        val stepText = pitchElement?.childText("step")
        val octaveText = pitchElement?.childText("octave")
        val pitch = if (rest) {
            null
        } else {
            requireNotNull(stepText) { "音符缺少 <pitch><step>" }
            requireNotNull(octaveText) { "音符缺少 <pitch><octave>" }
            val step = stepText.first()
            Pitch(
                step = step.uppercaseChar(),
                degree = MusicTables.degreeOf(step),
                octave = octaveText.toInt(),
            )
        }
        return NoteInfo(
            isRest = rest,
            isChordMember = elem.child("chord") != null,
            measureRest = measureRest,
            pitch = pitch,
            shape = if (measureRest) MusicShape.WHOLE else shape,
            typeName = if (measureRest) "whole" else typeName,
            dots = dots,
            accidental = accidental,
            tuplet = actualNotes?.takeIf { it > 1 },
        )
    }

    /** MusicXML `<type>` → 书写形状；十六/三十二/六十四/一百二十八分与四种基础形状同形。 */
    private fun shapeOf(typeName: String): MusicShape = when (typeName) {
        "whole", "breve", "long", "16th" -> MusicShape.WHOLE
        "half", "32nd" -> MusicShape.HALF
        "quarter", "64th" -> MusicShape.QUARTER
        "eighth", "128th" -> MusicShape.EIGHTH
        else -> MusicShape.QUARTER
    }

    /** 变音记号：只认 `<accidental>`；没有时才回落到 `<pitch><alter>`（5.1.7.1 的五种记号）。 */
    private fun accidentalOf(elem: Element): String? {
        val text = elem.childText("accidental")
        if (text != null) {
            return when (text) {
                "sharp" -> "sharp"
                "flat" -> "flat"
                "natural" -> "natural"
                "double-sharp", "sharp-sharp" -> "double-sharp"
                "double-flat", "flat-flat" -> "double-flat"
                else -> null
            }
        }
        return when (elem.child("pitch")?.childText("alter")?.toIntOrNull()) {
            1 -> "sharp"
            -1 -> "flat"
            2 -> "double-sharp"
            -2 -> "double-flat"
            0 -> "natural"
            else -> null
        }
    }

    /**
     * 和弦：最低音按音符写，上方各音用音程号（3.7 直线记谱法）。
     * 成员顺序按自然音级位置重排，不信 MusicXML 的书写次序。
     */
    private fun emitChord(run: List<NoteInfo>) {
        val single = run.first()
        if (run.size == 1 && single.isRest) {
            emitRest(single)
            return
        }
        val pitched = run.filter { it.pitch != null }.sortedBy { it.pitch!!.position }
        require(pitched.isNotEmpty()) { "和弦里没有带音高的音符" }
        val root = pitched.first()
        val chordMembers = pitched.drop(1)
        var need = cellsForNote(root)
        chordMembers.forEach { need += cellsForInterval(root.pitch!!, it.pitch!!) }
        ensureRoom(need)
        emitNoteHead(root)
        chordMembers.forEach { emitInterval(root.pitch!!, it.pitch!!) }
        lastPitch = root.pitch
        measureClosed = false
    }

    private fun emitRest(info: NoteInfo) {
        val need = cellsForNote(info)
        ensureRoom(need)
        emitValueDistinct(info)
        emitCells(listOf(MusicTables.restCells(info.shape)))
        repeat(info.dots) { emitCells(listOf(MusicTables.dot)) }
        noteDone(info)
    }

    /** 单个音符本体：时值区分号 → 变音 → 音组号 → 音符格 → 附点（顺序见 5.1.4.2、5.1.7.2）。 */
    private fun emitNoteHead(info: NoteInfo) {
        emitValueDistinct(info)
        val pitch = info.pitch ?: throw IllegalArgumentException("音符缺少音高")
        emitAccidental(info, pitch)
        emitOctaveIfNeeded(pitch)
        emitCells(listOf(MusicTables.noteCells(info.shape, pitch.degree)))
        repeat(info.dots) { emitCells(listOf(MusicTables.dot)) }
        noteDone(info)
    }

    /** 记录「上一个音符」，供时值区分号与音组号省略判据使用。 */
    private fun noteDone(info: NoteInfo) {
        lastShape = info.shape
        lastTypeName = info.typeName
    }

    /** 同形不同值补音符时值区分号（5.1.1.2），避免 ⠹ 到底是四分还是六十四分说不清。 */
    private fun emitValueDistinct(info: NoteInfo) {
        emitTupletIfNeeded(info)
        if (info.shape == lastShape && info.typeName != lastTypeName) {
            emitCells(MusicTables.noteValueDistinct)
        }
    }

    /** 连音符：三连音用 ⠒⠃，其余用 ⠼ + 降位数字 + ⠄；一组只发一次（5.1.10）。 */
    private fun emitTupletIfNeeded(info: NoteInfo) {
        val tuplet = info.tuplet
        if (tuplet == null) {
            currentTuplet = null
            return
        }
        if (tuplet == currentTuplet) return
        currentTuplet = tuplet
        if (tuplet == 3) {
            emitCells(listOf(MusicTables.tupletThree))
            return
        }
        emitCells(listOf(MusicTables.tupletBase))
        MusicTables.loweredNumerals[tuplet]?.let { emitCells(listOf(it)) }
        emitCells(listOf(MusicTables.tupletEnd))
    }

    /** 变音记号写音符前；同小节同音名已发过同一个记号就不再发（5.1.7.2）。 */
    private fun emitAccidental(info: NoteInfo, pitch: Pitch) {
        val accidental = info.accidental ?: return
        if (measureAccidentals[pitch.step] == accidental) return
        emitCells(accidentalCells(accidental))
        measureAccidentals[pitch.step] = accidental
    }

    /**
     * 音组号（5.1.4.2）：乐谱或乐段第一个音符必加；同音组五度之内不加、六度以上加；
     * 不同音组三度之内不加、四度以上加。音程按自然音级算。
     */
    private fun emitOctaveIfNeeded(pitch: Pitch) {
        if (!needsOctave(lastPitch, pitch)) return
        emitCells(MusicTables.octaveSigns[clampedOctave(pitch.octave)]!!)
    }

    private fun needsOctave(prev: Pitch?, curr: Pitch): Boolean {
        if (prev == null) return true
        val interval = abs(curr.position - prev.position) + 1
        return if (curr.octave == prev.octave) interval >= 6 else interval >= 4
    }

    private fun clampedOctave(octave: Int): Int = octave.coerceIn(0, 8)

    /** 音程号（5.5.1）：9 度以上先按每八度补一个音组号，再发音程号余数（5.5.2）。 */
    private fun emitInterval(root: Pitch, upper: Pitch) {
        var degreeNumber = upper.position - root.position + 1
        if (degreeNumber < 2) return
        while (degreeNumber > 8) {
            emitCells(MusicTables.octaveSigns[clampedOctave(upper.octave)]!!)
            degreeNumber -= 7
        }
        MusicTables.intervals[degreeNumber]?.let { emitCells(listOf(it)) }
    }

    // ---------------------------------------------------------------- 计数与排版

    private fun accidentalCells(accidental: String): List<IntArray> = when (accidental) {
        "sharp" -> listOf(MusicTables.sharp)
        "flat" -> listOf(MusicTables.flat)
        "natural" -> listOf(MusicTables.natural)
        "double-sharp" -> MusicTables.doubleSharp
        "double-flat" -> MusicTables.doubleFlat
        else -> emptyList()
    }

    private fun cellsForNote(info: NoteInfo): Int {
        var need = 1 + info.dots
        if (info.shape == lastShape && info.typeName != lastTypeName) need += MusicTables.noteValueDistinct.size
        info.tuplet?.let { tuplet ->
            if (tuplet != currentTuplet) {
                need += if (tuplet == 3) 1 else 2 + if (MusicTables.loweredNumerals[tuplet] != null) 1 else 0
            }
        }
        if (info.isRest) return need
        val pitch = info.pitch ?: return need
        info.accidental?.let { if (measureAccidentals[pitch.step] != it) need += accidentalCells(it).size }
        if (needsOctave(lastPitch, pitch)) need += MusicTables.octaveSigns[clampedOctave(pitch.octave)]!!.size
        return need
    }

    private fun cellsForInterval(root: Pitch, upper: Pitch): Int {
        var degreeNumber = upper.position - root.position + 1
        if (degreeNumber < 2) return 0
        var need = 0
        while (degreeNumber > 8) {
            need += MusicTables.octaveSigns[clampedOctave(upper.octave)]!!.size
            degreeNumber -= 7
        }
        return need + 1
    }

    /** 折行：一整方组合不许拆（5.1.4.2 音组号与音符之间不能隔别的符号）；小节未完补 ⠢（5.1.5.2）。 */
    private fun ensureRoom(need: Int) {
        if (cellsPerLine <= 0) return
        if (cellsOnLine == 0) return
        // 一小节未完要占一格放小节未完号，别把它挤到屏外。
        val reserve = if (measureClosed) 0 else 1
        if (cellsOnLine + need + reserve <= cellsPerLine) return
        if (!measureClosed) emitCells(listOf(MusicTables.measureContinued))
        newLine()
    }

    private fun newLine() {
        out.add(MUSIC_LINE_BREAK)
        cellsOnLine = 0
        measureClosed = false
    }

    private fun emitCells(cells: List<IntArray>) {
        for (cell in cells) {
            out.add(cell[0])
            cellsOnLine++
        }
    }
}

// -------------------------------------------------------------------- DOM 便利函数

internal fun Element.childElements(): List<Element> {
    val children = childNodes
    val list = ArrayList<Element>(children.length)
    for (i in 0 until children.length) {
        val node = children.item(i)
        if (node is Element) list.add(node)
    }
    return list
}

internal fun Element.childElements(name: String): List<Element> =
    childElements().filter { localNameOf(it) == name }

internal fun Element.child(name: String): Element? =
    childElements().firstOrNull { localNameOf(it) == name }

internal fun Element.childText(name: String): String? {
    val elem = child(name) ?: return null
    val text = elem.textContent?.trim()
    return if (text.isNullOrEmpty()) null else text
}
