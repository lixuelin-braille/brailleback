/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 导出自定义版面纯逻辑契约（纯 JVM，不依赖 Android 桩）：
 * 方数 16..40、行数 1..60 的边界、解析与「是否手填自定义」判定。
 */

package com.linxi.brailleback.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportCustomLayoutTest {

    private val fixedCells = setOf("40", "32", "30", "16")

    @Test
    fun `方数边界 16 与 40 合法，15 与 41 越界`() {
        assertTrue(ExportCustomLayout.cellsInRange(16))
        assertTrue(ExportCustomLayout.cellsInRange(20))
        assertTrue(ExportCustomLayout.cellsInRange(27))
        assertTrue(ExportCustomLayout.cellsInRange(40))
        assertFalse(ExportCustomLayout.cellsInRange(15))
        assertFalse(ExportCustomLayout.cellsInRange(41))
        assertFalse(ExportCustomLayout.cellsInRange(0))
    }

    @Test
    fun `行数边界 1 与 60 合法，0 与 61 越界`() {
        assertTrue(ExportCustomLayout.linesInRange(1))
        assertTrue(ExportCustomLayout.linesInRange(27))
        assertTrue(ExportCustomLayout.linesInRange(60))
        assertFalse(ExportCustomLayout.linesInRange(0))
        assertFalse(ExportCustomLayout.linesInRange(61))
        assertFalse(ExportCustomLayout.linesInRange(-3))
    }

    @Test
    fun `方数解析：范围内数字串通过，越界与非法串返回 null`() {
        assertEquals(16, ExportCustomLayout.parseCells("16"))
        assertEquals(20, ExportCustomLayout.parseCells("20"))
        assertEquals(27, ExportCustomLayout.parseCells("27"))
        assertEquals(40, ExportCustomLayout.parseCells("40"))
        assertNull(ExportCustomLayout.parseCells("15"))
        assertNull(ExportCustomLayout.parseCells("41"))
        assertNull(ExportCustomLayout.parseCells("abc"))
        assertNull(ExportCustomLayout.parseCells(""))
        assertNull(ExportCustomLayout.parseCells(null))
        assertEquals(28, ExportCustomLayout.parseCells(" 28 "))
    }

    @Test
    fun `行数解析：范围内数字串通过，越界与非法串返回 null`() {
        assertEquals(1, ExportCustomLayout.parseLines("1"))
        assertEquals(27, ExportCustomLayout.parseLines("27"))
        assertEquals(60, ExportCustomLayout.parseLines("60"))
        assertNull(ExportCustomLayout.parseLines("0"))
        assertNull(ExportCustomLayout.parseLines("61"))
        assertNull(ExportCustomLayout.parseLines("二十"))
        assertNull(ExportCustomLayout.parseLines(""))
    }

    @Test
    fun `跟随点显与固定档不算手填自定义`() {
        assertFalse(ExportCustomLayout.isCustomCellsKey("follow", fixedCells))
        assertFalse(ExportCustomLayout.isCustomCellsKey("40", fixedCells))
        assertFalse(ExportCustomLayout.isCustomCellsKey("32", fixedCells))
        assertFalse(ExportCustomLayout.isCustomCellsKey("30", fixedCells))
        assertFalse(ExportCustomLayout.isCustomCellsKey("16", fixedCells))
        assertFalse(ExportCustomLayout.isCustomCellsKey(ExportCustomLayout.CUSTOM_KEY, fixedCells))
    }

    @Test
    fun `范围内非固定档方数算自定义`() {
        assertTrue(ExportCustomLayout.isCustomCellsKey("20", fixedCells))
        assertTrue(ExportCustomLayout.isCustomCellsKey("24", fixedCells))
        assertTrue(ExportCustomLayout.isCustomCellsKey("27", fixedCells))
        assertTrue(ExportCustomLayout.isCustomCellsKey("28", fixedCells))
    }

    @Test
    fun `越界或非法方数键不算自定义`() {
        assertFalse(ExportCustomLayout.isCustomCellsKey("15", fixedCells))
        assertFalse(ExportCustomLayout.isCustomCellsKey("41", fixedCells))
        assertFalse(ExportCustomLayout.isCustomCellsKey("abc", fixedCells))
        assertFalse(ExportCustomLayout.isCustomCellsKey("", fixedCells))
    }

    @Test
    fun `行数自定义判定`() {
        val fixedLines = setOf(25, 30, 40)
        assertFalse(ExportCustomLayout.isCustomLinesValue(25, fixedLines))
        assertFalse(ExportCustomLayout.isCustomLinesValue(30, fixedLines))
        assertFalse(ExportCustomLayout.isCustomLinesValue(40, fixedLines))
        assertTrue(ExportCustomLayout.isCustomLinesValue(27, fixedLines))
        assertTrue(ExportCustomLayout.isCustomLinesValue(1, fixedLines))
        assertFalse(ExportCustomLayout.isCustomLinesValue(0, fixedLines))
        assertFalse(ExportCustomLayout.isCustomLinesValue(61, fixedLines))
    }
}
