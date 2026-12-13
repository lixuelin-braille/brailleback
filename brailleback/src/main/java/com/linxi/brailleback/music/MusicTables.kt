/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 中文盲文音乐表（6 点）。
 *
 * 判定基准：**参考实现 Brailix（Music Braille Code 2015 / BANA）**。见 `docs/237` 第 0 节决议。
 * 第二参考：GB/T 16431-2008《中国盲文音乐符号》，但本轮手上只有 OCR 文本，点位不可靠，
 * 只在 Brailix 完全没有对应写法时按它补（本表目前没有这种条目）。
 * 点位口径：点序号 d 对应位掩码 1 shl (d-1)，即 dot1=bit0 … dot6=bit5，第 7/8 点恒 0。
 */

package com.linxi.brailleback.music

/** 音符/休止符的四种「书写形状」；16/32/64/128 分与它们同形（5.1.1.1、5.1.2）。 */
internal enum class MusicShape { WHOLE, HALF, QUARTER, EIGHTH }

/**
 * 音符与休止的书写形状，与「实际时值」是一对多的关系：四种形状每四个时值一循环，
 * 十六分=全音符形、三十二分=二分形、六十四分=四分形、一百二十八分=八分形（5.1.1.1、5.1.2）。
 * 同形不同值靠大/小值号区分（[MusicTables.largeValueSign]、[MusicTables.smallValueSign]）。
 */
internal object MusicTables {

    /**
     * 点序号写法 → 单方位掩码：`mask(13456)` 就是 1、3、4、5、6 点，`mask(0)` 是空一方。
     * 与国标正文的写法保持一致，核对表格时可以逐条对读。
     */
    fun mask(dots: Int): IntArray {
        if (dots == 0) return intArrayOf(0)
        var value = 0
        for (ch in dots.toString()) {
            require(ch in '1'..'6') { "点序号只能是 1..6，这里出现 $dots" }
            value = value or (1 shl (ch - '1'))
        }
        return intArrayOf(value)
    }

    /** 点序号序列 → 多方点位（每方一个掩码）。 */
    private fun cells(vararg groups: IntArray): List<IntArray> = groups.toList()

    // ------------------------------------------------------------ 5.1.1.1 音符

    /** 全音符 1..7（唱名 do..si）。盲文十六分音符与全音符写法相同。 */
    val whole: List<IntArray> = listOf(
        mask(13456), mask(1356), mask(12346), mask(123456), mask(12356), mask(2346), mask(23456),
    )

    /** 二分音符 1..7。盲文三十二分音符与二分音符写法相同。 */
    val half: List<IntArray> = listOf(
        mask(1345), mask(135), mask(1234), mask(12345), mask(1235), mask(234), mask(2345),
    )

    /** 四分音符 1..7。盲文六十四分音符与四分音符写法相同。 */
    val quarter: List<IntArray> = listOf(
        mask(1456), mask(156), mask(1246), mask(12456), mask(1256), mask(246), mask(2456),
    )

    /** 八分音符 1..7。盲文一百二十八分音符与八分音符写法相同。 */
    val eighth: List<IntArray> = listOf(
        mask(145), mask(15), mask(124), mask(1245), mask(125), mask(24), mask(245),
    )

    /** 按形状取音符点位（音级 degree 取 1..7）。 */
    fun noteCells(shape: MusicShape, degree: Int): IntArray = when (shape) {
        MusicShape.WHOLE -> whole[degree - 1]
        MusicShape.HALF -> half[degree - 1]
        MusicShape.QUARTER -> quarter[degree - 1]
        MusicShape.EIGHTH -> eighth[degree - 1]
    }

    // ------------------------------------------------------------ 5.1.2 休止符

    /** 全休止符；十六分休止符同形。 */
    val restWhole: IntArray = mask(134)

    /** 二分休止符；三十二分休止符同形。 */
    val restHalf: IntArray = mask(136)

    /** 四分休止符；六十四分休止符同形。 */
    val restQuarter: IntArray = mask(1236)

    /** 八分休止符；一百二十八分休止符同形。 */
    val restEighth: IntArray = mask(1346)

    /** 按形状取休止符点位。 */
    fun restCells(shape: MusicShape): IntArray = when (shape) {
        MusicShape.WHOLE -> restWhole
        MusicShape.HALF -> restHalf
        MusicShape.QUARTER -> restQuarter
        MusicShape.EIGHTH -> restEighth
    }

    // ------------------------------------------------------------ 5.1.3 附点

    /** 附点。 */
    val dot: IntArray = mask(3)

    /** 复附点（两方，每方都是附点格）。 */
    val doubleDot: List<IntArray> = listOf(mask(3), mask(3))

    // ------------------------------------------------------------ 5.1.4 音组符号

    /**
     * 音组号：按 MusicXML 的 octave 直接取（中央 C = C4 = 小字一组）。
     * 0 大字二组、1 大字一组、2 大字组、3 小字组、4 小字一组、
     * 5 小字二组、6 小字三组、7 小字四组、8 小字五组（5.1.4.1）。
     */
    val octaveSigns: Map<Int, List<IntArray>> = mapOf(
        0 to cells(mask(4), mask(4)),
        1 to cells(mask(4)),
        2 to cells(mask(45)),
        3 to cells(mask(456)),
        4 to cells(mask(5)),
        5 to cells(mask(46)),
        6 to cells(mask(56)),
        7 to cells(mask(6)),
        8 to cells(mask(6), mask(6)),
    )

    // ------------------------------------------------------------ 5.1.5 小节号与终止号

    /** 小节线号 ⠇（123），逐节记谱法用（参考实现 `barline.bar_line_unusual`）；普通乐谱用空方，见 [measureGap]。 */
    val measureLine: IntArray = mask(123)

    /** 小节未完号（乐谱连接号）⠐：一小节未完需换行时写在行末（参考实现行末续接）。 */
    val measureContinued: IntArray = mask(5)

    /** 虚小节线号 ⠉（13），自由拍乐谱用。 */
    val virtualBarLine: IntArray = mask(13)

    /** 全曲终止号 ⠲⠉（126，13）（参考实现 `barline.final_double_bar`）。 */
    val pieceEnd: List<IntArray> = cells(mask(126), mask(13))

    /** 乐段终止号（半终止号）⠲⠉⠄（126，13，3）（参考实现 `barline.sectional_double_bar`）。 */
    val sectionEnd: List<IntArray> = cells(mask(126), mask(13), mask(3))

    /**
     * 普通小节线：一个空方，写在**下一个**小节/声部之前，末尾小节之后不补。
     * 出处：参考实现 Brailix（BANA 2015）`handlers/barline.py:87-89`（regular 样式不发点位）
     * 与 `containers.py:178-190`（`music_measure_sep` 空方）。
     */
    val measureGap: IntArray = IntArray(1)

    // ------------------------------------------------------------ 5.1.7 变化音记号

    /** 升号。 */
    val sharp: IntArray = mask(146)

    /** 重升号。 */
    val doubleSharp: List<IntArray> = cells(mask(146), mask(146))

    /** 降号。 */
    val flat: IntArray = mask(126)

    /** 重降号。 */
    val doubleFlat: List<IntArray> = cells(mask(126), mask(126))

    /** 还原号。 */
    val natural: IntArray = mask(16)

    // ------------------------------------------------------------ 5.1.1.2 音符时值区分号

    /**
     * 大音符值号 ⠰⠲⠂：音符值从「小值」切到「大值」时发。
     * 出处：参考实现 Brailix（BANA 2015）`notes.json` `large_value_sign`、`handlers/notes.py:78-107`。
     */
    val largeValueSign: List<IntArray> = cells(mask(45), mask(126), mask(2))

    /**
     * 小音符值号 ⠰⠲⠂（点位与上式只差首格 ⠠）：从「大值」切到「小值」时发。
     * 出处：参考实现 Brailix（BANA 2015）`notes.json` `small_value_sign`。
     */
    val smallValueSign: List<IntArray> = cells(mask(6), mask(126), mask(2))

    // ------------------------------------------------------------ 5.5.1 音程号

    /**
     * 音程号 2..8 度（和弦上方各音用，直线记谱法 3.7）。
     * 同度（1 度）没有专用点位：BANA 无同度格，参考实现用二度格 ⠌ 占位（`notes.py:478-491`），
     * 我们也照它占位，见 [MusicEncoder.emitInterval]。八度用 ⠶ 并可为九度以上再叠一个余数格。
     */
    val intervals: Map<Int, IntArray> = mapOf(
        2 to mask(34),
        3 to mask(346),
        4 to mask(3456),
        5 to mask(35),
        6 to mask(356),
        7 to mask(25),
        8 to mask(36),
    )

    // ------------------------------------------------------------ 5.1.10 连音符

    /** 连音符起始格。 */
    val tupletBase: IntArray = mask(456)

    /** 连音符末尾格。 */
    val tupletEnd: IntArray = mask(3)

    /** 三连音的常用简写。 */
    val tupletThree: IntArray = mask(23)

    /**
     * 降位数字：把数字的点位整体下移一行（1→2、2→3、4→5、5→6）。
     * 二连音 (456,23,3)、三连音 (456,25,3)、五连音 (456,26,3)、六连音 (456,235,3)、
     * 七连音 (456,2356,3) 三处国标示例都是这一套，可反推 2..9 全表。
     */
    val loweredNumerals: Map<Int, IntArray> = mapOf(
        2 to mask(23),
        3 to mask(25),
        4 to mask(256),
        5 to mask(26),
        6 to mask(235),
        7 to mask(2356),
        8 to mask(236),
        9 to mask(35),
    )

    // ------------------------------------------------------------ 音名

    /**
     * 音名（大写号 + 拉丁字母）曾按 OCR 国标抄过一版，但参考实现 Brailix 里根本没有独立音名路径
     * （音符只查 notes 表出形状，裸字母只经 `profile.bare_letter` 用于术语合成，`utils.py:488`）。
     * 本轮以 Brailix 为准，不保留一张没有接线、也没有对照对象的表。
     */

    /** MusicXML 音名 step → 音级 1..7（C=1 … B=7）。 */
    fun degreeOf(step: Char): Int = when (step.uppercaseChar()) {
        'C' -> 1
        'D' -> 2
        'E' -> 3
        'F' -> 4
        'G' -> 5
        'A' -> 6
        'B' -> 7
        else -> throw IllegalArgumentException("不是七声音级里的音名：$step")
    }

    // ============================================================
    // 以下五组点位按参考实现（Brailix，BANA 2015）的写法补齐。
    // 出处：参考实现 Brailix（BANA 2015），其 resources/music/*.json 表标 unchecked；
    // 表名与行号见 docs/237 第 7 节。GB/T 16431-2008 原文为 OCR 文本，此节不可靠，只作第二参考。
    // ============================================================

    // -------------------------------------------------------- 5.1.6 拍号（参考实现 meter.json）

    /** 数字号 ⠼（3456）。拍号、大调号前缀都用它。 */
    val numberSign: IntArray = mask(3456)

    /** 上行数字（即普通盲文数字）：数字号之后写拍号的上方数。 */
    val digitUpper: Map<Char, IntArray> = mapOf(
        '0' to mask(245), '1' to mask(1), '2' to mask(12), '3' to mask(14), '4' to mask(145),
        '5' to mask(15), '6' to mask(124), '7' to mask(1245), '8' to mask(125), '9' to mask(24),
    )

    /** 降位数字（整体下移一行）：拍号的下方数、连音符序号都用它。 */
    val digitLower: Map<Char, IntArray> = mapOf(
        '0' to mask(356), '1' to mask(2), '2' to mask(23), '3' to mask(25), '4' to mask(256),
        '5' to mask(26), '6' to mask(235), '7' to mask(2356), '8' to mask(236), '9' to mask(35),
    )

    /** 4/4 拍：⠼⠙⠢（参考实现 `meter.four_four_time`）。 */
    val timeFourFour: List<IntArray> = cells(mask(3456), mask(145), mask(256))

    /** 6/8 拍：⠼⠣⠦（参考实现 `meter.six_eight_time`）。 */
    val timeSixEight: List<IntArray> = cells(mask(3456), mask(124), mask(236))

    /** 普通拍号符号 C：⠨⠂（参考实现 `meter.common_time`）。 */
    val timeCommon: List<IntArray> = cells(mask(46), mask(14))

    /** 二全拍号符号 ¢：⠸⠂（参考实现 `meter.alla_breve_cut_time`）。 */
    val timeCut: List<IntArray> = cells(mask(456), mask(14))

    // -------------------------------------------------------- 5.1.8 调号（参考实现 accidentals_key.json）

    /** 四个升号的调号：⠼⠙⠩（参考实现 `four_sharp_signature`）。 */
    val keyFourSharp: List<IntArray> = cells(mask(3456), mask(145), mask(146))

    /** 四个降号的调号：⠼⠙⠢（参考实现 `four_flat_signature`）。 */
    val keyFourFlat: List<IntArray> = cells(mask(3456), mask(145), mask(126))

    // -------------------------------------------------------- 5.1.9 连线（参考实现 slur.json / tie.json）

    /** 短弧线 ⠉（1-4）：写在起连音符之后（参考实现 `slur.simple_short_slur`）。

     * 出处：参考实现 Brailix（BANA 2015，表标 unchecked）。 */
    val slur: IntArray = mask(14)

    /** 单音符间同音连线 ⠄⠉（4，1-4）：写在起连音符之后（参考实现 `tie.tie_between_single_notes`）。

     * 出处：参考实现 Brailix（BANA 2015，表标 unchecked）。 */
    val tieSamePitch: List<IntArray> = cells(mask(4), mask(14))

    /** 和弦上的连线/同音连线 ⠨⠉（46，1-4）：压在所有音程号之后（参考实现 `tie.tie_between_chords`）。

     * 出处：参考实现 Brailix（BANA 2015，表标 unchecked）。 */
    val chordConnection: List<IntArray> = cells(mask(46), mask(14))
}
