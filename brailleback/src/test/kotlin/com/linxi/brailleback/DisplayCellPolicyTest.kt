/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

import com.linxi.brailleback.DisplayCellPolicy.Reason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 点显器方数策略：真实宽度 / 规范上限钳制 / 未上报 / 驱动误报 四条分支。
 *
 * 重点盯一条铁律：`mDisplayCells` 同时决定重排版宽和翻页步进，
 * 钳制后的值必须是两者共用的那一个，不能出现「排 40 走 80」。
 */
class DisplayCellPolicyTest {

    private val fallback = 30

    @Test
    fun normalDeviceUsesReportedCells() {
        assertEquals(DisplayCellPolicy.Resolved(20, Reason.DEVICE), resolve(20))
        assertEquals(DisplayCellPolicy.Resolved(32, Reason.DEVICE), resolve(32))
        assertEquals(DisplayCellPolicy.Resolved(40, Reason.DEVICE), resolve(40))
    }

    @Test
    fun wideSingleLineDeviceReadsAtItsOwnWidth() {
        // 64/80 方单行机真实存在：按实宽读，不让一半屏幕空着
        assertEquals(DisplayCellPolicy.Resolved(64, Reason.DEVICE), resolve(64))
        assertEquals(DisplayCellPolicy.Resolved(80, Reason.DEVICE), resolve(80))
        // 更宽的多半是多行机把整机方数当每行上报：钳到单行最宽
        assertEquals(DisplayCellPolicy.Resolved(80, Reason.CLAMPED), resolve(81))
        assertEquals(DisplayCellPolicy.Resolved(80, Reason.CLAMPED), resolve(4096))
    }

    @Test
    fun metec40Plus2ThreeKeyReported42ReadsAt42() {
        // 驱动给 Metec 40+2 三键上报 42 格后，阅读策略按单行设备实宽直接采用。
        assertEquals(DisplayCellPolicy.Resolved(42, Reason.DEVICE), resolve(42))
    }

    @Test
    fun notReportedFallsBack() {
        assertEquals(DisplayCellPolicy.Resolved(fallback, Reason.NOT_REPORTED), resolve(0))
        assertEquals(DisplayCellPolicy.Resolved(fallback, Reason.NOT_REPORTED), resolve(-8))
    }

    @Test
    fun implausibleReportFallsBack() {
        assertEquals(DisplayCellPolicy.Resolved(fallback, Reason.IMPLAUSIBLE), resolve(4097))
        assertEquals(DisplayCellPolicy.Resolved(fallback, Reason.IMPLAUSIBLE), resolve(99_999))
    }

    @Test
    fun exportOnlyFollowsRealReportedCells() {
        assertNull(DisplayCellPolicy.reportedForExport(0))
        assertNull(DisplayCellPolicy.reportedForExport(-8))
        assertNull(DisplayCellPolicy.reportedForExport(4097))
        assertEquals(8, DisplayCellPolicy.reportedForExport(8))
        // 超宽值原样放行，由导出侧统一钳到每行上限，避免两处各钳一套
        assertEquals(80, DisplayCellPolicy.reportedForExport(80))
    }

    @Test
    fun everyReasonProducesUsableWidth() {
        // 任何分支都不许返回 0 或负数：那个值会直接进翻页步进。
        val samples = listOf(-1, 0, 1, 8, 40, 41, 80, 4096, 4097)
        for (cells in samples) {
            val resolved = resolve(cells)
            assertEquals(true, resolved.cells in 1..DisplayCellPolicy.MAX_READING_CELLS)
        }
    }

    private fun resolve(cells: Int) = DisplayCellPolicy.resolve(cells, fallback)
}
