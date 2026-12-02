/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 阳光格式导出。阳光盲文（U+E234～U+E273 私用区）在导出侧必须逐字换成
 * Unicode 盲文（U+2800 系列）再编码，否则整本书会被当作明眼字符丢弃。
 * 这里锁三件事：一对一映射、长度不变、三种导出格式与 Unicode 输入逐字节一致。
 */

package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SunshineExportTest {

    /** 阳光点位：码位 = 0xE233 + 六点掩码；掩码 0 是空方 U+E273。 */
    private fun sun(mask: Int): Char =
        if (mask == 0) '\uE273' else (0xE233 + mask).toChar()

    private fun uni(mask: Int): Char = (0x2800 + mask).toChar()

    private fun sunLine(vararg masks: Int): String =
        masks.joinToString("") { sun(it).toString() }

    private fun uniLine(vararg masks: Int): String =
        masks.joinToString("") { uni(it).toString() }

    // ------------------------------------------------------------ 映射本身

    @Test
    fun mapsEverySixDotMaskToUnicode() {
        for (mask in 1..63) {
            assertEquals(
                "掩码 $mask 应映射为 U+${(0x2800 + mask).toString(16)}",
                uni(mask).toString(),
                BrailleFileDecoder.sunshineToUnicode(sun(mask).toString()),
            )
        }
    }

    @Test
    fun blankCellMapsToUnicodeBlank() {
        assertEquals(
            '\u2800'.toString(),
            BrailleFileDecoder.sunshineToUnicode('\uE273'.toString()),
        )
    }

    @Test
    fun keepsLengthAndOtherCharacters() {
        val source = "a" + sun(1) + "\n" + sun(0) + "中" + sun(63)
        val converted = BrailleFileDecoder.sunshineToUnicode(source)
        assertEquals("长度必须一一对应", source.length, converted.length)
        assertEquals('a', converted[0])
        assertEquals('\n', converted[2])
        assertEquals('中', converted[4])
    }

    @Test
    fun unicodeStreamIsIdentity() {
        val stream = uniLine(1, 0, 63) + "\n" + uni(12)
        assertEquals(stream, BrailleFileDecoder.sunshineToUnicode(stream))
    }

    // -------------------------------------------------------- 三种导出格式

    @Test
    fun brfExportMatchesUnicodeInput() {
        val masks = intArrayOf(1, 0, 12, 45, 63, 2)
        val geometry = PageGeometry(40, 25)
        val fromSun = BrailleExporter.export(sunLine(*masks), BrailleExportFormat.BRF, geometry)
        val fromUni = BrailleExporter.export(uniLine(*masks), BrailleExportFormat.BRF, geometry)
        assertEquals("BRF 内容应与 Unicode 输入逐字节一致", fromUni.content, fromSun.content)
        assertEquals(0, fromSun.droppedChars)
        assertEquals("表外方点的计数也应与 Unicode 输入一致",
            fromUni.unmappableCells, fromSun.unmappableCells)
    }

    @Test
    fun brlExportMatchesUnicodeInput() {
        val masks = intArrayOf(1, 0, 12, 45, 63)
        val geometry = PageGeometry(20, 25)
        val fromSun = BrailleExporter.export(sunLine(*masks), BrailleExportFormat.BRL, geometry)
        val fromUni = BrailleExporter.export(uniLine(*masks), BrailleExportFormat.BRL, geometry)
        assertEquals(fromUni.content, fromSun.content)
        assertEquals(0, fromSun.droppedChars)
    }

    @Test
    fun unicodeTxtExportMatchesUnicodeInput() {
        val masks = intArrayOf(1, 0, 12, 45, 63)
        val fromSun = BrailleExporter.export(sunLine(*masks), BrailleExportFormat.UNICODE_TXT)
        val fromUni = BrailleExporter.export(uniLine(*masks), BrailleExportFormat.UNICODE_TXT)
        assertEquals(fromUni.content, fromSun.content)
        assertEquals(0, fromSun.droppedChars)
    }

    /** 回归护栏：改造前阳光书的导出结果是空文件（全部计入 droppedChars）。 */
    @Test
    fun sunshineBookExportsNonEmptyFile() {
        val book = buildString {
            repeat(5) { line ->
                append(sunLine(1, 0, 12, 0, 45, 63)).append('\n')
                if (line == 4) append(sun(0))
            }
        }
        val result = BrailleExporter.export(book, BrailleExportFormat.BRF, PageGeometry(30, 25))
        assertTrue("阳光书导出不能是空文件", result.content.isNotEmpty())
        assertEquals("一个盲文格都不该丢", 0, result.droppedChars)
    }

    /** 空方在 BRF 里回写成 ASCII 空格，与 Unicode 输入同口径。 */
    @Test
    fun blankBecomesSpaceInBrf() {
        // 点1 = NABCC 'A'，点1+2 = 'B'，中间是空方。
        val result = BrailleExporter.export(sunLine(1, 0, 3), BrailleExportFormat.BRF)
        assertEquals("A B", result.content.trimEnd())
    }
}
