/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback.compose

import com.linxi.brailleback.BrailleWrapMode
import com.linxi.brailleback.PageGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 导出排版目录的纯逻辑单测：设备方数可用性、菜单项顺序、跟随后的实际版面。 */
class ExportGeometryCatalogTest {

    private val columns = listOf(20, 30, 32, 40)
    private val lines = listOf(20, 25, 28)

    @Test
    fun standardLayoutsSitAfterFixedGridAndBeforeCustom() {
        val choices = ExportGeometryCatalog.choices(
            reportedCells = null, fixedColumns = columns, fixedLines = lines, linesForFollow = 25,
            standardLayouts = PageGeometry.STANDARD_LAYOUTS)
        // 12 档固定 + 2 条国标 + 自定义 + 折行 + 页码
        assertEquals(17, choices.size)
        assertEquals(GeometryChoice.Standard(30, 27), choices[12])
        assertEquals(GeometryChoice.Standard(32, 26), choices[13])
        assertEquals(GeometryChoice.Custom, choices[14])
        assertEquals(GeometryChoice.PageNumberToggle(false), choices.last())
    }

    @Test
    fun standardLayoutsCarryPrintPageLinesAndStayWithinExportBounds() {
        // 国标 26/27 行是印刷厂口径，必须落在导出允许的 20~28 行内，
        // 否则选中后会被对话框拒掉，菜单里就成了死项。
        val bounds = 20..28
        PageGeometry.STANDARD_LAYOUTS.forEach { geometry ->
            assertTrue(geometry.linesPerPage in bounds)
            assertTrue(geometry.columns in 1..PageGeometry.MAX_COLUMNS)
        }
    }

    @Test
    fun fixedPageOnlyAnswersForFlatLayouts() {
        assertEquals(PageGeometry(30, 27), ExportGeometryCatalog.fixedPage(GeometryChoice.Standard(30, 27)))
        assertEquals(PageGeometry(20, 20), ExportGeometryCatalog.fixedPage(GeometryChoice.Fixed(20, 20)))
        assertEquals(null, ExportGeometryCatalog.fixedPage(GeometryChoice.Custom))
        assertEquals(null, ExportGeometryCatalog.fixedPage(GeometryChoice.WrapToggle(BrailleWrapMode.WORD)))
        assertEquals(null, ExportGeometryCatalog.fixedPage(GeometryChoice.PageNumberToggle(true)))
        assertEquals(null, ExportGeometryCatalog.fixedPage(GeometryChoice.FollowDisplay(32, 25)))
    }

    @Test
    fun noDisplayMeansNoFollowItem() {
        val choices = ExportGeometryCatalog.choices(null, columns, lines, 25)
        assertEquals(GeometryChoice.Fixed(20, 20), choices.first())
        assertEquals(GeometryChoice.Custom, choices[choices.lastIndex - 2])
        // 4 档方数 × 3 档行数 + 自定义 + 折行开关 + 页码开关
        assertEquals(15, choices.size)
        assertEquals(GeometryChoice.WrapToggle(BrailleWrapMode.WORD), choices[choices.lastIndex - 1])
        assertEquals(GeometryChoice.PageNumberToggle(false), choices.last())
    }

    @Test
    fun connectedDisplayPutsFollowFirstAndKeepsRestOrder() {
        val choices = ExportGeometryCatalog.choices(32, columns, lines, 25)
        assertEquals(GeometryChoice.FollowDisplay(32, 25), choices[0])
        assertEquals(GeometryChoice.Fixed(20, 20), choices[1])
        assertEquals(16, choices.size)
        assertEquals(GeometryChoice.PageNumberToggle(false), choices.last())
    }

    @Test
    fun pageNumberToggleReflectsCurrentSetting() {
        val off = ExportGeometryCatalog.choices(null, columns, lines, 25, pageNumbers = false)
        assertEquals(GeometryChoice.PageNumberToggle(false), off.last())
        val on = ExportGeometryCatalog.choices(null, columns, lines, 25, pageNumbers = true)
        assertEquals(GeometryChoice.PageNumberToggle(true), on.last())
    }

    @Test
    fun wrapToggleReflectsCurrentMode() {
        val word = ExportGeometryCatalog.choices(null, columns, lines, 25, BrailleWrapMode.WORD)
        assertEquals(GeometryChoice.WrapToggle(BrailleWrapMode.WORD), word[word.lastIndex - 1])
        val cell = ExportGeometryCatalog.choices(null, columns, lines, 25, BrailleWrapMode.CELL)
        assertEquals(GeometryChoice.WrapToggle(BrailleWrapMode.CELL), cell[cell.lastIndex - 1])
        val none = ExportGeometryCatalog.choices(null, columns, lines, 25, BrailleWrapMode.NONE)
        assertEquals(GeometryChoice.WrapToggle(BrailleWrapMode.NONE), none[none.lastIndex - 1])
    }

    @Test
    fun wrapToggleCyclesThroughAllThreeModes() {
        // 三档是一个环，点一下前进一档，点三次回到原处。
        assertEquals(BrailleWrapMode.CELL, ExportGeometryCatalog.nextWrapMode(BrailleWrapMode.WORD))
        assertEquals(BrailleWrapMode.NONE, ExportGeometryCatalog.nextWrapMode(BrailleWrapMode.CELL))
        assertEquals(BrailleWrapMode.WORD, ExportGeometryCatalog.nextWrapMode(BrailleWrapMode.NONE))
    }

    @Test
    fun reportedCellsBelowMinimumIsRejected() {
        assertEquals(null, ExportGeometryCatalog.followCells(null))
        assertEquals(null, ExportGeometryCatalog.followCells(0))
        assertEquals(null, ExportGeometryCatalog.followCells(-8))
        assertEquals(null, ExportGeometryCatalog.followCells(7))
        assertEquals(8, ExportGeometryCatalog.followCells(8))
    }

    @Test
    fun reportedCellsAboveStandardMaximumIsClampedNotRejected() {
        // 中文盲文一行最宽 40 方。80 方的专业机不是不可用，是排在左 40 格；
        // 若按「超上限即丢弃」处理，这类设备会悄悄回落到上次的固定版面。
        assertEquals(40, ExportGeometryCatalog.followCells(40))
        assertEquals(40, ExportGeometryCatalog.followCells(80))
        assertEquals(40, ExportGeometryCatalog.followCells(4096))
    }

    @Test
    fun metec42LimitTakesEffectOnlyWhenCallerPasses42() {
        val limit = PageGeometry.METEC_40PLUS2_3KEY_MAX_COLUMNS
        assertEquals(42, limit)
        assertEquals(42, ExportGeometryCatalog.followCells(42, limit))
        assertEquals(42, ExportGeometryCatalog.followCells(80, limit))
        // 不传上限时仍是原来的 40，保证其他设备和默认导出不受影响。
        assertEquals(40, ExportGeometryCatalog.followCells(42))
        assertEquals(
            PageGeometry(42, 25),
            ExportGeometryCatalog.resolve(
                stored = PageGeometry(30, 25),
                followEnabled = true,
                reportedCells = 42,
                maxColumns = limit,
            ),
        )
        assertEquals(
            PageGeometry(40, 25),
            ExportGeometryCatalog.resolve(PageGeometry(30, 25), true, 42),
        )
    }

    @Test
    fun metec42ChoicesShowFollowAndPresetOnlyWithExtendedLimit() {
        val limit = PageGeometry.METEC_40PLUS2_3KEY_MAX_COLUMNS
        val choices = ExportGeometryCatalog.choices(
            reportedCells = 42,
            fixedColumns = columns + 42,
            fixedLines = lines,
            linesForFollow = 25,
            maxColumns = limit,
        )
        assertEquals(GeometryChoice.FollowDisplay(42, 25), choices.first())
        assertTrue(choices.contains(GeometryChoice.Fixed(42, 25)))
    }

    
    @Test
    fun presetsAndDefaultNeverExceedStandardMaximum() {
        assertTrue(PageGeometry.PRESET_COLUMNS.all { it <= PageGeometry.MAX_COLUMNS })
        assertTrue(PageGeometry.Default.columns <= PageGeometry.MAX_COLUMNS)
        assertEquals(40, PageGeometry.MAX_COLUMNS)
    }

    @Test
    fun followUsesDeviceCellsAndKeepsSavedLines() {
        val resolved = ExportGeometryCatalog.resolve(
            stored = PageGeometry(40, 25), followEnabled = true, reportedCells = 32)
        assertEquals(PageGeometry(32, 25), resolved)
    }

    @Test
    fun disconnectedOrDisabledFallsBackToStoredLayout() {
        val stored = PageGeometry(30, 28)
        assertEquals(stored, ExportGeometryCatalog.resolve(stored, true, null))
        assertEquals(stored, ExportGeometryCatalog.resolve(stored, true, 0))
        // 多行显示器上报数百方：不回落，按每行 40 方排（行数沿用存档）
        assertEquals(PageGeometry(40, 28), ExportGeometryCatalog.resolve(stored, true, 500))
        // 关掉跟随：即使连着 32 方设备也用固定版面
        assertEquals(stored, ExportGeometryCatalog.resolve(stored, false, 32))
    }

    @Test
    fun followNeverChangesLinesOnlyColumns() {
        val resolved = ExportGeometryCatalog.resolve(
            stored = PageGeometry(20, 20), followEnabled = true, reportedCells = 40)
        assertEquals(40, resolved.columns)
        assertEquals(20, resolved.linesPerPage)
    }

    @Test
    fun exportFollowsDeviceWhenCellsChangeAcrossReconnects() {
        // 「根据设备自动调节」的核心断言：同一个存档版面，换设备就跟着换宽度，
        // 断开后回落存档。若有人把结果缓存成首次值，这条必须红。
        val stored = PageGeometry(30, 25)
        assertEquals(PageGeometry(20, 25),
            ExportGeometryCatalog.resolve(stored, true, 20))
        assertEquals(PageGeometry(32, 25),
            ExportGeometryCatalog.resolve(stored, true, 32))
        assertEquals(PageGeometry(40, 25),
            ExportGeometryCatalog.resolve(stored, true, 40))
        // 超宽设备仍然跟着设备走，但钳到每行上限
        assertEquals(PageGeometry(40, 25),
            ExportGeometryCatalog.resolve(stored, true, 80))
        assertEquals(stored, ExportGeometryCatalog.resolve(stored, true, null))
    }
}
