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

/**
 * 音符的「值大类」。参考实现把 `<type>` 归成 large / small / v256 三类，
 * 大值：全/二分/四分/八分/二全；小值：十六/三十二/六十四/一百二十八分；
 * 值大类一变就发大号或小号（`utils.py:38-53`、`notes.py:78-107`）。
 * 本实现只覆盖 large/small 两类；256 分（v256）与二全音符本轮不做，见 docs/237。
 */
private enum class ValueCategory { LARGE, SMALL }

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
    /** `<tie type="start"/>`：同音连线从此音开始。 */
    val tieStart: Boolean,
    /** `<notations><slur type="start"/>`：弧线从此音开始。 */
    val slurStart: Boolean,
    /** 非休止但缺 `<pitch>/<step>/<octave>`：跳过并计数，不抛异常拖垮整曲。 */
    val skipped: Boolean = false,
)

/**
 * 单遍遍历 MusicXML 出点位。函数偏多（超过 30）是刻意的：这一层要处理的状态
 * （音组接续、值大类基线、小节变音表、连音符组、小节分隔、折行）互相耦合，
 * 拆成多个类只会把状态搬来搬去，见 docs/237 第 1 节。
 * 若将来真要拆，先拆「调号/拍号」这一组（[emitKey]、[emitTime]）成独立文件。
 */
@Suppress("TooManyFunctions")
internal class MusicEncoder(
    private val dotsPerCell: Int,
    private val cellsPerLine: Int,
) {
    private val out = mutableListOf<Int>()
    private var cellsOnLine = 0

    /** 上一音符的音高（休止不动它，和弦成员不更新它）。 */
    private var lastPitch: Pitch? = null

    /** 上一个音符/休止的「值大类」，用于决定要不要发大/小音符值号（参考实现 notes.py:78-107）。 */
    private var prevValue: ValueCategory? = null

    /** 本小节已发过的变音记号：音名 → 记号名（一小节内对同音名有效）。 */
    private val measureAccidentals = mutableMapOf<Char, String>()

    private var currentTuplet: Int? = null

    /** 上一小节已收尾（小节线已发），折行时不需要补小节未完号。 */
    private var measureClosed = false

    /** 跳过的缺音高音符（带小节号），出结果时随书上报。 */
    val skippedNotes = mutableListOf<String>()

    fun encode(root: Element): MusicBrailleResult {
        when (localNameOf(root)) {
            "score-partwise" -> {
                val parts = root.childElements("part")
                require(parts.isNotEmpty()) { "乐谱里没有 <part>" }
                parts.forEachIndexed { index, part ->
                    resetPartState()
                    // 声部之间只隔一个空方（参考实现 containers.py:88-99，music_part_sep）。
                    if (index != 0) emitSeparator()
                    part.childElements("measure").forEachIndexed { measureIndex, measure ->
                        if (measureIndex != 0) emitSeparator()
                        emitMeasure(measure, "小节 ${measureIndex + 1}")
                    }
                }
            }
            // score-timewise：小节在外、声部在内，按文档顺序串成一条流，状态不按声部分割。
            else -> {
                resetPartState()
                root.childElements("measure").forEachIndexed { measureIndex, measure ->
                    measure.childElements("part").forEach { emitMeasure(it, "小节 ${measureIndex + 1}") }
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
        return MusicBrailleResult(
            unicode = unicode,
            cells = cells,
            dotsPerCell = dotsPerCell,
            skippedNotes = skippedNotes.toList(),
        )
    }

    /**
     * 普通小节线：一个空方，写在**下一个**小节（或声部）之前，末尾小节之后不补。
     * 出处：参考实现 Brailix（BANA 2015）`handlers/barline.py:87-89`（regular 样式不发点位）
     * 加 `containers.py:178-190`（`music_measure_sep` 空方）。
     */
    private fun emitSeparator() {
        emitCells(listOf(MusicTables.measureGap))
        measureClosed = true
    }

    private fun resetPartState() {
        lastPitch = null
        prevValue = null
        measureAccidentals.clear()
        currentTuplet = null
        measureClosed = false
    }

    // ---------------------------------------------------------------- 小节

    private fun emitMeasure(measure: Element, measureLabel: String) {
        measureAccidentals.clear()
        currentTuplet = null
        var chordRun = mutableListOf<NoteInfo>()
        var endStyle: String? = null
        for (child in measure.childElements()) {
            when (localNameOf(child)) {
                "note" -> {
                    val info = parseNote(child)
                    if (info.skipped) {
                        skippedNotes.add(measureLabel + "：缺 <pitch>/<step>/<octave>，音符跳过")
                        continue
                    }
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
                "attributes" -> emitAttributes(child)
                // 有些导出工具把 <key>/<time> 直接挂在小节下（参考实现也照收），两种写法都认。
                "key" -> emitKey(child)
                "time" -> emitTime(child)
                // backup、forward、direction、sound、print 等不影响本轮点位，按跳过处理。
                else -> Unit
            }
        }
        if (chordRun.isNotEmpty()) emitChord(chordRun)
        emitMeasureEnd(endStyle)
    }

    /**
     * 小节收尾：只有终止线才出点位（普通小节线是空方，已由下一个小节前的 [emitSeparator] 发出）。
     * 终止线点位与样式对应关系见参考实现 `handler/barline.py:120-121`（`final_double_bar` / `sectional_double_bar`）。
     */
    private fun emitMeasureEnd(endStyle: String?) {
        val cells = when (endStyle) {
            "light-heavy" -> MusicTables.pieceEnd
            "light-light", "heavy-light" -> MusicTables.sectionEnd
            else -> return
        }
        if (cellsPerLine > 0 && cellsOnLine > 0 && cellsOnLine + cells.size > cellsPerLine) newLine()
        emitCells(cells)
        measureClosed = true
    }

    // ---------------------------------------------------------------- 调号 / 拍号

    /** `<attributes>` 里只取 `<key>` 与 `<time>`，其余（divisions/clef/transpose…）跳过。 */
    private fun emitAttributes(attributes: Element) {
        for (child in attributes.childElements()) {
            when (localNameOf(child)) {
                "key" -> emitKey(child)
                "time" -> emitTime(child)
                else -> Unit
            }
        }
    }

    /**
     * 调号。出处：参考实现 Brailix（BANA 2015）`handlers/attributes.py:160-218`
     * 与 `accidentals_key.json`：`<fifths>` 正升负降，0 不发；|fifths| 1..3 重复记号格；
     * 4 用 ⠼⠙+记号；≥5 合成 ⠼+上行数字+记号。
     */
    private fun emitKey(key: Element) {
        val fifths = key.childText("fifths")?.toIntOrNull() ?: return
        val count = abs(fifths)
        if (count == 0) return
        val signCell = if (fifths > 0) MusicTables.sharp else MusicTables.flat
        val cells = when {
            count <= 3 -> List(count) { signCell }
            count == 4 -> if (fifths > 0) MusicTables.keyFourSharp else MusicTables.keyFourFlat
            else -> buildList {
                add(MusicTables.numberSign)
                addAll(upperDigits(count))
                add(signCell)
            }
        }
        ensureRoom(cells.size)
        emitCells(cells)
        measureClosed = false
    }

    /**
     * 拍号。出处：参考实现 Brailix（BANA 2015）`handlers/attributes.py:233-306`
     * 与 `meter.json`：`symbol="common"` 出 ⠨⠂，`symbol="cut"` 出 ⠸⠂，4/4 与 6/8 有成品条目，
     * 其余数字拍合成 ⠼+上行数字（分子）+降位数字（分母）。
     */
    private fun emitTime(time: Element) {
        val symbol = time.getAttribute("symbol").lowercase()
        val cells = when (symbol) {
            "common" -> MusicTables.timeCommon
            "cut" -> MusicTables.timeCut
            else -> numericTime(time) ?: return
        }
        ensureRoom(cells.size)
        emitCells(cells)
        measureClosed = false
    }

    private fun numericTime(time: Element): List<IntArray>? {
        val beats = time.childElements("beats").firstOrNull()?.textContent?.trim()?.toIntOrNull() ?: return null
        val beatType = time.childElements("beat-type").firstOrNull()?.textContent?.trim()?.toIntOrNull()
            ?: return null
        return when (beats to beatType) {
            (4 to 4) -> MusicTables.timeFourFour
            (6 to 8) -> MusicTables.timeSixEight
            else -> buildList {
                add(MusicTables.numberSign)
                addAll(upperDigits(beats))
                beatType.toString().forEach { digit -> MusicTables.digitLower[digit]?.let { add(it) } }
            }
        }
    }

    private fun upperDigits(value: Int): List<IntArray> =
        value.toString().mapNotNull { digit -> MusicTables.digitUpper[digit] }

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
        val pitch: Pitch?
        var skipped = false
        if (rest) {
            pitch = null
        } else if (stepText == null || octaveText == null) {
            // 非休止但缺音高：不抛异常拖垮整曲，记为跳过，上层按小节号上报。
            pitch = null
            skipped = true
        } else {
            val step = stepText.first()
            pitch = Pitch(
                step = step.uppercaseChar(),
                degree = MusicTables.degreeOf(step),
                octave = octaveText.toIntOrNull() ?: 4,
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
            // 同音连线两种写法都收：`<tie type="start"/>` 与 `<notations><tied type="start"/></notations>`。
            tieStart = elem.childElements("tie").any { it.getAttribute("type") == "start" } ||
                elem.child("notations")?.childElements("tied")
                    ?.any { it.getAttribute("type") == "start" } == true,
            slurStart = elem.child("notations")?.childElements("slur")
                ?.any { it.getAttribute("type") == "start" } == true,
            skipped = skipped,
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

    /** `<type>` → 值大类（参考实现 `utils.py:38-53`）；未知类型按大值处理，与它的兜底一致。 */
    private fun categoryOf(typeName: String): ValueCategory = when (typeName) {
        "16th", "32nd", "64th", "128th" -> ValueCategory.SMALL
        else -> ValueCategory.LARGE
    }

    /**
     * 变音记号：优先认 `<accidental>`（作曲家写下的写法）；没有时才回落到 `<pitch><alter>`。
     *
     * 回落到 `<alter>` 是对参考实现在这里的一处**纠正**：参考实现明确不读 alter
     * （Brailix `utils.py:121-123` 注释 "intentionally ignored"），于是只有 alter 没有
     * accidental 的谱（很多导出工具就这么写）升降整体丢失，音高读错。国标 5.1.7.2 要求
     * 临时升降必须出记号，所以这里按 alter 补记号。
     * alter=0 不发还原号：还原号只在「同小节内该音名先前被升降过」时才需要，那种情形由
     * `<accidental>natural</accidental>` 明确给出，不该拿 alter=0 当成还原号乱发。
     */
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
        // 单音不按和弦写：连线/弧线用单音符的写法（⠄⠉ / ⠉），不用和弦形式的 ⠨⠉。
        if (run.size == 1) {
            emitSingleNote(single)
            return
        }
        val pitched = run.filter { it.pitch != null }.sortedBy { it.pitch!!.position }
        require(pitched.isNotEmpty()) { "和弦里没有带音高的音符" }
        val root = pitched.first()
        val chordMembers = pitched.drop(1)
        var need = cellsForNote(root)
        chordMembers.forEach { need += cellsForInterval(root.pitch!!, it.pitch!!) }
        if (root.tieStart || root.slurStart) need += MusicTables.chordConnection.size
        ensureRoom(need)
        emitNoteHead(root, withConnections = false)
        chordMembers.forEach { emitInterval(root.pitch!!, it.pitch!!) }
        // 和弦上的连线/弧线压在所有音程号之后（参考实现 notes.py:365-375）。
        if (root.tieStart || root.slurStart) emitCells(MusicTables.chordConnection)
        lastPitch = root.pitch
        measureClosed = false
    }

    /** 单个音符整体：备足方数后按次序出格，并把音高接续状态推进。 */
    private fun emitSingleNote(info: NoteInfo) {
        ensureRoom(cellsForNote(info))
        emitNoteHead(info)
        lastPitch = info.pitch
        measureClosed = false
    }

    private fun emitRest(info: NoteInfo) {
        val need = cellsForNote(info)
        ensureRoom(need)
        emitValueSign(info)
        emitCells(listOf(MusicTables.restCells(info.shape)))
        repeat(info.dots) { emitCells(listOf(MusicTables.dot)) }
    }

    /** 单个音符本体：值号 → 变音 → 音组号 → 音符格 → 附点 → 连线（次序同参考实现 notes.py:201-268）。 */
    private fun emitNoteHead(info: NoteInfo, withConnections: Boolean = true) {
        emitValueSign(info)
        val pitch = info.pitch ?: throw IllegalArgumentException("音符缺少音高")
        emitAccidental(info, pitch)
        emitOctaveIfNeeded(pitch)
        emitCells(listOf(MusicTables.noteCells(info.shape, pitch.degree)))
        repeat(info.dots) { emitCells(listOf(MusicTables.dot)) }
        // 和弦的连线不在这里发：它压在上方各音的音程号之后。
        if (withConnections) emitConnections(info)
    }

    /**
     * 连线与弧线：点位按参考实现 Brailix（BANA 2015，表标 unchecked）。
     * 位置按它的「音符 → 附点 → 同音连线 → 弧线」次序，写在起连音符之后。
     */
    private fun emitConnections(info: NoteInfo) {
        if (info.tieStart) emitCells(MusicTables.tieSamePitch)
        if (info.slurStart) emitCells(listOf(MusicTables.slur))
    }

    /**
     * 大/小音符值号：值大类（large / small）一变就发一个（参考实现 `notes.py:78-107`）。
     * 首个音符不发号（它自己建立基线）；未知 `<type>` 按大值处理并同步基线（`notes.py:85-92`）。
     */
    private fun emitValueSign(info: NoteInfo) {
        emitTupletIfNeeded(info)
        val category = categoryOf(info.typeName)
        val previous = prevValue
        prevValue = category
        if (category == previous) return
        if (previous == null) return
        emitCells(
            if (category == ValueCategory.LARGE) MusicTables.largeValueSign else MusicTables.smallValueSign,
        )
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
        val numeral = MusicTables.loweredNumerals[tuplet]
        if (numeral != null) {
            emitCells(listOf(numeral))
        } else {
            // 表外连音数（2..9 之外）：回退普通降位数字逐位出，连音数不静默丢失；
            // 某位数字也缺表项时跳过该位（digitLower 覆盖 0..9，正常不会落到这）。
            tuplet.toString().forEach { digit ->
                MusicTables.digitLower[digit]?.let { emitCells(listOf(it)) }
            }
        }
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

    /**
     * 音程号：`diatonic = |上方音位置 − 根音位置|`（按自然音级七进制），
     * `octaves, rest = divmod(diatonic, 7)`：整八度发八度格 ⠦，余数发 2..7 度音程格；
     * 同度（diatonic=0）BANA 没有同度格，按参考实现用二度格占位。
     * 出处：参考实现 Brailix（BANA 2015）`notes.py:462-520`。
     */
    private fun emitInterval(root: Pitch, upper: Pitch) {
        val diatonic = abs(upper.position - root.position)
        if (diatonic == 0) {
            emitCells(listOf(MusicTables.intervals.getValue(2)))
            return
        }
        val octaves = diatonic / 7
        val rest = diatonic % 7
        repeat(octaves) { emitCells(listOf(MusicTables.intervals.getValue(8))) }
        if (rest != 0) emitCells(listOf(MusicTables.intervals.getValue(rest + 1)))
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
        if (categoryOf(info.typeName) != prevValue && prevValue != null) {
            need += MusicTables.smallValueSign.size
        }
        info.tuplet?.let { tuplet ->
            if (tuplet != currentTuplet) {
                if (tuplet == 3) {
                    need += 1
                } else {
                    val numeralCells = MusicTables.loweredNumerals[tuplet]?.let { 1 }
                        ?: tuplet.toString().count { MusicTables.digitLower[it] != null }
                    need += 2 + numeralCells
                }
            }
        }
        if (info.isRest) return need
        val pitch = info.pitch ?: return need
        info.accidental?.let { if (measureAccidentals[pitch.step] != it) need += accidentalCells(it).size }
        if (needsOctave(lastPitch, pitch)) need += MusicTables.octaveSigns[clampedOctave(pitch.octave)]!!.size
        return need
    }

    private fun cellsForInterval(root: Pitch, upper: Pitch): Int {
        val diatonic = abs(upper.position - root.position)
        if (diatonic == 0) return 1
        val octaves = diatonic / 7
        return octaves + if (diatonic % 7 != 0) 1 else 0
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
