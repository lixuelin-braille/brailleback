/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 中文盲文音乐表（GB/T 16431-2008《中国盲文音乐符号》，6 点）。
 *
 * 表源与出处：本标准正文 5.1.1–5.1.10、5.5.1 各条，逐条注明条款号；
 * 凡本表没有的符号，不是漏抄，是本轮实现范围之外（见 docs/237 第 6 节）。
 * 点位口径：点序号 d 对应位掩码 1 shl (d-1)，即 dot1=bit0 … dot6=bit5，第 7/8 点恒 0。
 *
 * 与参考实现（Brailix 后端 BANA 2015 体系）的逐条对照见 docs/237 的四栏表；
 * 本文件只收国标点位，参考实现只在国标写法未定的地方提供写法参考（此处没有这种条目）。
 */

package com.linxi.brailleback.music

/** 音符/休止符的四种「书写形状」；16/32/64/128 分与它们同形（5.1.1.1、5.1.2）。 */
internal enum class MusicShape { WHOLE, HALF, QUARTER, EIGHTH }

/**
 * 音符与休止的书写形状，与「实际时值」是一对多的关系：
 * 全音符=十六分音符、二分=三十二分、四分=六十四分、八分=一百二十八分（5.1.1.1）。
 * 同形不同值时用 [MusicTables.noteValueDistinct] 区分（5.1.1.2）。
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

    /** 小节线号（逐节记谱法用；普通乐谱的小节线是空一方，见 [measureGap]）。 */
    val measureLine: IntArray = mask(123)

    /** 小节未完号（乐谱连接号）：一小节未完需换行时写在行末。 */
    val measureContinued: IntArray = mask(5)

    /** 虚小节线号（自由拍乐谱）。 */
    val virtualBarLine: IntArray = mask(13)

    /** 全曲终止号。 */
    val pieceEnd: List<IntArray> = cells(mask(126), mask(13))

    /** 乐段终止号（半终止号）。 */
    val sectionEnd: List<IntArray> = cells(mask(126), mask(13), mask(3))

    /** 普通小节线：一个空方（5.1.5.2「一般用空一方表示小节线」）。 */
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

    /** 音符时值区分号（分点号）：同形不同值的音符相遇时发。 */
    val noteValueDistinct: List<IntArray> = cells(mask(126), mask(2))

    /**
     * 长时值区分号（自由拍乐谱用）。
     * 点位与参考实现的 large_value_sign 相同，国标用法限定在自由拍，见 docs/237。
     */
    val longerValueDistinct: List<IntArray> = cells(mask(45), mask(126), mask(2))

    /** 短时值区分号（自由拍乐谱用）。 */
    val shorterValueDistinct: List<IntArray> = cells(mask(6), mask(126), mask(2))

    // ------------------------------------------------------------ 5.5.1 音程号

    /**
     * 音程号 2..8 度（和弦上方各音用，直线记谱法 3.7）。
     * 1 度（同度号）国标写法在 OCR 里粘连不清，本轮不实现，见 docs/237。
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

    // ------------------------------------------------------------ 5.1.1.1 音名

    /** 音名（大写号 ⠠ + 拉丁字母）：C(6,14) D(6,145) E(6,15) F(6,124) G(6,1245) A(6,1) B(6,12)。 */
    val noteNames: Map<Char, List<IntArray>> = mapOf(
        'C' to cells(mask(6), mask(14)),
        'D' to cells(mask(6), mask(145)),
        'E' to cells(mask(6), mask(15)),
        'F' to cells(mask(6), mask(124)),
        'G' to cells(mask(6), mask(1245)),
        'A' to cells(mask(6), mask(1)),
        'B' to cells(mask(6), mask(12)),
    )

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
}
