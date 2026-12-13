package com.linxi.brailleback.music

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 点位表逐条对照 GB/T 16431-2008 正文。
 *
 * 这张表的每一行都对应标准里的一条写法，行尾注释是条款号与出处；
 * 改点位而不改条款号，等于把国标改了，用例就该红。
 */
class MusicTablesTest {

    /** `0` 表示空方（点位全 0），其余按点序号 1..6 累加掩码。 */
    private fun maskOf(dots: String): Int =
        if (dots == "0") 0 else dots.fold(0) { acc, c -> acc or (1 shl (c - '1')) }

    private fun assertCells(clause: String, expected: String, actual: IntArray) {
        val want = expected.split(',').map { maskOf(it) }.toIntArray()
        assertArrayEquals("$clause 点位应为 ($expected)", want, actual)
    }

    private fun assertRow(clause: String, expected: String, actual: List<IntArray>) {
        val want = expected.split(',').map { maskOf(it) }.toIntArray()
        assertEquals("$clause 方数应为 (${expected})", want.size, actual.size)
        assertArrayEquals("$clause 点位应为 ($expected)", want, actual.map { it[0] }.toIntArray())
    }

    @Test
    fun `5_1_1_1 音符四种形状`() {
        assertRow("5.1.1.1 全音符", "13456,1356,12346,123456,12356,2346,23456", MusicTables.whole)
        assertRow("5.1.1.1 二分音符", "1345,135,1234,12345,1235,234,2345", MusicTables.half)
        assertRow("5.1.1.1 四分音符", "1456,156,1246,12456,1256,246,2456", MusicTables.quarter)
        assertRow("5.1.1.1 八分音符", "145,15,124,1245,125,24,245", MusicTables.eighth)
    }

    @Test
    fun `5_1_2 休止符`() {
        assertCells("5.1.2 全休止符", "134", MusicTables.restWhole)
        assertCells("5.1.2 二分休止符", "136", MusicTables.restHalf)
        assertCells("5.1.2 四分休止符", "1236", MusicTables.restQuarter)
        assertCells("5.1.2 八分休止符", "1346", MusicTables.restEighth)
    }

    @Test
    fun `5_1_3 附点与复附点`() {
        assertCells("5.1.3 附点", "3", MusicTables.dot)
        assertRow("5.1.3 复附点", "3,3", MusicTables.doubleDot)
    }

    @Test
    fun `5_1_4 音组号九个音组`() {
        assertRow("5.1.4 大字二组", "4,4", MusicTables.octaveSigns.getValue(0))
        assertRow("5.1.4 大字一组", "4", MusicTables.octaveSigns.getValue(1))
        assertRow("5.1.4 大字组", "45", MusicTables.octaveSigns.getValue(2))
        assertRow("5.1.4 小字组", "456", MusicTables.octaveSigns.getValue(3))
        assertRow("5.1.4 小字一组", "5", MusicTables.octaveSigns.getValue(4))
        assertRow("5.1.4 小字二组", "46", MusicTables.octaveSigns.getValue(5))
        assertRow("5.1.4 小字三组", "56", MusicTables.octaveSigns.getValue(6))
        assertRow("5.1.4 小字四组", "6", MusicTables.octaveSigns.getValue(7))
        assertRow("5.1.4 小字五组", "6,6", MusicTables.octaveSigns.getValue(8))
    }

    @Test
    fun `5_1_5 小节号与终止号`() {
        assertCells("5.1.5.1 小节线号", "123", MusicTables.measureLine)
        assertCells("5.1.5.1 小节未完号", "5", MusicTables.measureContinued)
        assertCells("5.1.5.1 虚小节线号", "13", MusicTables.virtualBarLine)
        assertRow("5.1.5.1 全曲终止号", "126,13", MusicTables.pieceEnd)
        assertRow("5.1.5.1 乐段终止号", "126,13,3", MusicTables.sectionEnd)
        assertCells("5.1.5.2 普通小节线是空一方", "0", MusicTables.measureGap)
    }

    @Test
    fun `5_1_7 变化音记号`() {
        assertCells("5.1.7.1 升号", "146", MusicTables.sharp)
        assertRow("5.1.7.1 重升号", "146,146", MusicTables.doubleSharp)
        assertCells("5.1.7.1 降号", "126", MusicTables.flat)
        assertRow("5.1.7.1 重降号", "126,126", MusicTables.doubleFlat)
        assertCells("5.1.7.1 还原号", "16", MusicTables.natural)
    }

    @Test
    fun `音符值号大号与小号`() {
        // 出处：参考实现 Brailix（BANA 2015）notes.json large_value_sign / small_value_sign。
        assertRow("大音符值号", "45,126,2", MusicTables.largeValueSign)
        assertRow("小音符值号", "6,126,2", MusicTables.smallValueSign)
    }

    @Test
    fun `5_5_1 音程号二到八度`() {
        assertEquals("5.5.1 音程号应有 2..8 度共 7 档", 7, MusicTables.intervals.size)
        assertCells("5.5.1 二度", "34", MusicTables.intervals.getValue(2))
        assertCells("5.5.1 三度", "346", MusicTables.intervals.getValue(3))
        assertCells("5.5.1 四度", "3456", MusicTables.intervals.getValue(4))
        assertCells("5.5.1 五度", "35", MusicTables.intervals.getValue(5))
        assertCells("5.5.1 六度", "356", MusicTables.intervals.getValue(6))
        assertCells("5.5.1 七度", "25", MusicTables.intervals.getValue(7))
        assertCells("5.5.1 八度", "36", MusicTables.intervals.getValue(8))
    }

    @Test
    fun `5_1_10 连音符`() {
        assertCells("5.1.10 连音符起始格", "456", MusicTables.tupletBase)
        assertCells("5.1.10 连音符末尾格", "3", MusicTables.tupletEnd)
        assertCells("5.1.10 三连音简写", "23", MusicTables.tupletThree)
        assertCells("5.1.10 二连音降位数字", "23", MusicTables.loweredNumerals.getValue(2))
        assertCells("5.1.10 三连音降位数字", "25", MusicTables.loweredNumerals.getValue(3))
        assertCells("5.1.10 五连音降位数字", "26", MusicTables.loweredNumerals.getValue(5))
        assertCells("5.1.10 六连音降位数字", "235", MusicTables.loweredNumerals.getValue(6))
        assertCells("5.1.10 七连音降位数字", "2356", MusicTables.loweredNumerals.getValue(7))
    }

    @Test
    fun `拍号与调号点位`() {
        // 出处：参考实现 Brailix（BANA 2015）meter.json / accidentals_key.json。
        assertCells("数字号", "3456", MusicTables.numberSign)
        assertRow("四四拍", "3456,145,256", MusicTables.timeFourFour)
        assertRow("六八拍", "3456,124,236", MusicTables.timeSixEight)
        assertRow("普通拍号 C", "46,14", MusicTables.timeCommon)
        assertRow("二全拍号 ¢", "456,14", MusicTables.timeCut)
        assertRow("四个升号调号", "3456,145,146", MusicTables.keyFourSharp)
        assertRow("四个降号调号", "3456,145,126", MusicTables.keyFourFlat)
    }

    @Test
    fun `上行数字与降位数字`() {
        assertCells("上行 2", "12", MusicTables.digitUpper.getValue('2'))
        assertCells("上行 4", "145", MusicTables.digitUpper.getValue('4'))
        assertCells("降位 4", "256", MusicTables.digitLower.getValue('4'))
        assertCells("降位 8", "236", MusicTables.digitLower.getValue('8'))
        assertEquals("上行数字 10 档", 10, MusicTables.digitUpper.size)
        assertEquals("降位数字 10 档", 10, MusicTables.digitLower.size)
    }

    @Test
    fun `连线点位`() {
        // 出处：参考实现 Brailix（BANA 2015）slur.json / tie.json。
        assertCells("弧线", "14", MusicTables.slur)
        assertRow("同音连线", "4,14", MusicTables.tieSamePitch)
        assertRow("和弦连线", "46,14", MusicTables.chordConnection)
    }

    @Test
    fun `音级与音名一致`() {
        assertEquals(1, MusicTables.degreeOf('C'))
        assertEquals(7, MusicTables.degreeOf('b'))
    }
}
