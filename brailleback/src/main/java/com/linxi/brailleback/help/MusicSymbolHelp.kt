/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 乐谱「符号帮助」内容：全部由 MusicTables 现算，本文件不存任何点位。
 *
 * 分组顺序按「先音符、后记号、最后拍号调号」，与读谱时的认知顺序一致；
 * 表里没有的条目（比如只给四四拍/六八拍两种）帮助里就只有这两种，
 * 不补写「理论上有但表里没有」的符号，避免与实际输出漂移。
 */

package com.linxi.brailleback.help

import com.linxi.brailleback.music.MusicShape
import com.linxi.brailleback.music.MusicTables

internal object MusicSymbolHelp {

    private val SHAPE_NAMES = mapOf(
        MusicShape.WHOLE to "全音符",
        MusicShape.HALF to "二分音符",
        MusicShape.QUARTER to "四分音符",
        MusicShape.EIGHTH to "八分音符",
    )

    private val DEGREE_NAMES = listOf("do", "re", "mi", "fa", "sol", "la", "si")

    private fun row(name: String, cell: IntArray) = SymbolHelpRow(name, listOf(cell))
    private fun row(name: String, cells: List<IntArray>) = SymbolHelpRow(name, cells)

    fun catalog(): SymbolHelpCatalog = SymbolHelpCatalog(
        title = "乐谱符号帮助",
        groups = listOf(
            notes(), rests(), octaves(), dots(), accidentals(),
            bars(), times(), keys(), slurs(), tuplets(), intervals(),
        ),
    )

    /** 音符：四形 × 七级，共 28 行；点位直接取编码器用的 noteCells。 */
    private fun notes(): SymbolHelpGroup {
        val rows = MusicShape.entries.flatMap { shape ->
            (1..7).map { degree ->
                row(
                    "${SHAPE_NAMES.getValue(shape)} ${DEGREE_NAMES[degree - 1]}",
                    MusicTables.noteCells(shape, degree),
                )
            }
        }
        return SymbolHelpGroup("音符（四形 × 七级）", rows)
    }

    private fun rests(): SymbolHelpGroup {
        val rows = MusicShape.entries.map { shape ->
            row(
                "${SHAPE_NAMES.getValue(shape).removeSuffix("音符")}休止",
                MusicTables.restCells(shape),
            )
        }
        return SymbolHelpGroup("休止符（四档）", rows)
    }

    private fun octaves(): SymbolHelpGroup {
        val rows = MusicTables.octaveSigns.entries
            .sortedBy { it.key }
            .map { row("音组号 ${it.key}", it.value) }
        return SymbolHelpGroup("音组号（九个）", rows)
    }

    private fun dots(): SymbolHelpGroup = SymbolHelpGroup(
        "附点与复附点",
        listOf(row("附点", MusicTables.dot), row("复附点（两点）", MusicTables.doubleDot)),
    )

    private fun accidentals(): SymbolHelpGroup = SymbolHelpGroup(
        "升、降、还原",
        listOf(
            row("升号", MusicTables.sharp),
            row("重升号（两个升号）", MusicTables.doubleSharp),
            row("降号", MusicTables.flat),
            row("重降号（两个降号）", MusicTables.doubleFlat),
            row("还原号", MusicTables.natural),
        ),
    )

    private fun bars(): SymbolHelpGroup = SymbolHelpGroup(
        "小节线与终止号",
        listOf(
            row("小节线", MusicTables.measureLine),
            row("续行小节线", MusicTables.measureContinued),
            row("虚拟小节线", MusicTables.virtualBarLine),
            row("曲终号", MusicTables.pieceEnd),
            row("段终号", MusicTables.sectionEnd),
            row("分隔空方", MusicTables.measureGap),
        ),
    )

    private fun times(): SymbolHelpGroup = SymbolHelpGroup(
        "拍号",
        listOf(
            row("四四拍", MusicTables.timeFourFour),
            row("六八拍", MusicTables.timeSixEight),
            row("普通拍（C）", MusicTables.timeCommon),
            row("剪拍（Cut）", MusicTables.timeCut),
        ),
    )

    private fun keys(): SymbolHelpGroup = SymbolHelpGroup(
        "调号",
        listOf(
            row("四个升号", MusicTables.keyFourSharp),
            row("四个降号", MusicTables.keyFourFlat),
        ),
    )

    private fun slurs(): SymbolHelpGroup = SymbolHelpGroup(
        "连音线与同音连线",
        listOf(
            row("连音线", MusicTables.slur),
            row("同音连线", MusicTables.tieSamePitch),
            row("和弦号", MusicTables.chordConnection),
        ),
    )

    private fun tuplets(): SymbolHelpGroup {
        val lowered = (2..9).mapNotNull { n ->
            MusicTables.loweredNumerals[n]?.let { row("${cnNumber(n)}连音", it) }
        }
        return SymbolHelpGroup(
            "连音符",
            listOf(
                row("连音符起始", MusicTables.tupletBase),
                row("连音符结束", MusicTables.tupletEnd),
                row("三连音（简写）", MusicTables.tupletThree),
            ) + lowered,
        )
    }

    private fun intervals(): SymbolHelpGroup {
        val rows = MusicTables.intervals.entries
            .sortedBy { it.key }
            .map { row("${cnNumber(it.key)}度音程", it.value) }
        return SymbolHelpGroup("音程与和弦号", rows)
    }

    private fun cnNumber(n: Int): String = when (n) {
        2 -> "二"
        3 -> "三"
        4 -> "四"
        5 -> "五"
        6 -> "六"
        7 -> "七"
        8 -> "八"
        9 -> "九"
        else -> n.toString()
    }
}
