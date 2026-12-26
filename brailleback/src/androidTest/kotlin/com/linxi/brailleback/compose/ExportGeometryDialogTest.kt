/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 仪器测试：导出格式选择、方数选择弹窗（跟随点显器 / 固定档 / 自定义…）与导出主弹窗入口。
 *
 * 历史说明：旧版 `ReaderDialog.ExportGeometry` 与 `onGeometryPick` 已在 2026-12-14 删去，
 * 版面入口整体搬到「盲文导出设置」；docs/256 又在导出主弹窗补回「方数」入口并复用
 * 同一设置存储；docs/259 补回格式入口。这里按当前 API 验证条目真的渲染、当前项可读、
 * 点击回到正确下标，格式列表与方数列表取消都回导出主弹窗。
 */

package com.linxi.brailleback.compose

import com.linxi.brailleback.ReaderSegment
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExportGeometryDialogTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val followLabel = "跟随点显器：32 方 × 25 行（当前）"
    private val fixedLabel = "每行 40 方"
    private val customLabel = "自定义…"
    private val followDesc = "跟随当前连接的点显器方数"
    private val fixedDesc = "固定每行 40 方"
    private val customDesc = "输入每行方数 16–40 与每页行数 1–60"
    private val setupFormatLabel = "格式：BRF（ASCII 盲文）"
    private val setupCellsLabel = "方数：每行 32 方"
    private val setupHint = "当前设置：每行方数取连接的点显器 32 方"

    private val readerLabels = ReaderLabels(
        prev = "上一页", next = "下一页",
        toc = "目录", bookmark = "书签", find = "查找", goto = "跳页",
        export = "导出为盲文", translate = "翻译", more = "更多",
        fontSize = "字号", ok = "确定", cancel = "取消",
        delete = "删除", clearAll = "清空",
        pageLine = { _, _ -> "行" },
        pageScrubber = { _, _ -> "页" },
        pageScrubberAction = "页码动作",
        pageLineAction = "行号动作",
    )

    private fun state() = ReaderUiState(
        readerText = "一个",
        focusSegments = listOf(ReaderSegment("一个", 0)),
    )

    @Composable
    private fun CellsDialog(picked: MutableList<Int>, dismissed: MutableList<Unit> = mutableListOf()) {
        BrailleReaderScreen(
            uiState = state(),
            scrollState = ReaderScrollState(),
            labels = readerLabels,
            dialog = ReaderDialog.ExportCells(
                title = "每行方数",
                labels = listOf(followLabel, fixedLabel, customLabel),
                descriptions = listOf(followDesc, fixedDesc, customDesc),
            ),
            actions = ReaderActionBundle(
                dialogs = ReaderDialogActions(
                    onExportCellsPick = { picked += it },
                    onExportCellsBack = { dismissed += Unit },
                ),
            ),
        )
    }

    @Test
    fun cellsDialogShowsFollowFixedAndCustomWithCurrentMark() {
        composeRule.setContent { MaterialTheme { CellsDialog(mutableListOf()) } }
        composeRule.onNodeWithText("每行方数").assertIsDisplayed()
        composeRule.onNodeWithText(followLabel, substring = true).assertIsDisplayed()
        composeRule.onNodeWithText(fixedLabel, substring = true).assertIsDisplayed()
        composeRule.onNodeWithText(customLabel).assertIsDisplayed()
        composeRule.onNodeWithText(followDesc, substring = true).assertIsDisplayed()
        composeRule.onNodeWithText(fixedDesc, substring = true).assertIsDisplayed()
        composeRule.onNodeWithText(customDesc, substring = true).assertIsDisplayed()
    }

    @Test
    fun tappingCellsRowReportsItsIndexAndCancelReturnsToSetup() {
        val picked = mutableListOf<Int>()
        val dismissed = mutableListOf<Unit>()
        composeRule.setContent { MaterialTheme { CellsDialog(picked, dismissed) } }
        composeRule.onNodeWithText(followLabel, substring = true).performClick()
        composeRule.onNodeWithText(fixedLabel, substring = true).performClick()
        composeRule.onNodeWithText(customLabel).performClick()
        composeRule.onNodeWithText(readerLabels.cancel).performClick()
        assertEquals(listOf(0, 1, 2), picked)
        assertEquals("取消应返回导出主弹窗而不是关掉整条链路", 1, dismissed.size)
    }

    @Test
    fun exportSetupShowsFormatAndCellsEntriesWithCurrentValues() {
        val picked = mutableListOf<Int>()
        composeRule.setContent {
            MaterialTheme {
                BrailleReaderScreen(
                    uiState = state(),
                    scrollState = ReaderScrollState(),
                    labels = readerLabels,
                    dialog = ReaderDialog.ExportFormat(
                        title = "导出",
                        labels = listOf(
                            "开始导出（BRF，每行 32 方，每页 25 行，带页码）",
                            setupFormatLabel,
                            setupCellsLabel,
                            "去「盲文导出设置」修改更多设置",
                        ),
                        descriptions = listOf(
                            "BRF 用途说明",
                            "格式与设置页同步",
                            "与设置页同一份方数",
                            "每页行数、页码在设置页改",
                        ),
                        hint = setupHint,
                    ),
                    actions = ReaderActionBundle(
                        dialogs = ReaderDialogActions(onExportPick = { picked += it }),
                    ),
                )
            }
        }
        composeRule.onNodeWithText(setupHint, substring = true).assertIsDisplayed()
        composeRule.onNodeWithText(setupFormatLabel, substring = true).assertIsDisplayed()
        composeRule.onNodeWithText(setupCellsLabel, substring = true).assertIsDisplayed()
        composeRule.onNodeWithText(setupFormatLabel, substring = true).performClick()
        composeRule.onNodeWithText(setupCellsLabel, substring = true).performClick()
        assertEquals("格式与方数条目应分别位于主弹窗下标 1、2", listOf(1, 2), picked)
    }
}