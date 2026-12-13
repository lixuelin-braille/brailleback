/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 主屏容器：底部导航 + 三个内嵌 Tab。
 *
 * 纯状态切换，不引 NavHost（本仓库 idiom 是「子屏各自独立 Activity、主屏无
 * back stack」）。选中 Tab 用 rememberSaveable 持有，从二级页返回后回到离开时
 * 的 Tab；切 Tab 由宿主播报目标 Tab 名。
 *
 * 无障碍：
 * - 每个 Tab 项是一个合并焦点，选中态用 stateDescription 播报，不只靠颜色/指示器；
 * - 点击区沿用 NavigationBarItem 默认高度（≥56dp）；
 * - 阅读 Tab 内嵌 [BookshelfScreen]，设置 Tab 内嵌 [SettingsHomeScreen]，
 *   工具 Tab 内嵌 [ToolboxScreen]；三者的分组/行语义保持不变。
 */

package com.linxi.brailleback.compose

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription

@Suppress("LongParameterList")
@Composable
internal fun HomeContainerScreen(
    initialTab: HomeTab,
    readingLabels: BookshelfLabels,
    readingEntries: List<BookshelfEntry>,
    readingDialog: BookshelfDialog?,
    readingActions: BookshelfActions,
    /** 书架是否处在批量导出的选中模式，以及已勾选的 uri。 */
    readingSelecting: Boolean = false,
    readingSelected: Set<String> = emptySet(),
    /** 书架筛选入口的状态（按钮文案 / 空态文案 / 代数）。 */
    readingFilter: ShelfFilterUi = ShelfFilterUi(),
    settingsTitle: String,
    settingsSections: List<HomeSectionUi>,
    settingsOpenHint: String,
    toolboxTitle: String,
    toolboxOpenHint: String,
    tabLabels: List<String>,
    selectedLabel: String,
    unselectedLabel: String,
    onSettingsOpen: (String) -> Unit,
    onToolPicked: (ToolboxTool) -> Unit,
    onTabSelected: (HomeTab) -> Unit,
    /** 外部「用其他应用打开」要求落到指定 Tab；只在值变化时跟随一次。 */
    requestedTab: HomeTab? = null,
) {
    var selectedTab by rememberSaveable { mutableStateOf(initialTab) }

    // 外部打开时源文件已经进了书架，落点必须是阅读 Tab；之后怎么切仍由用户决定。
    LaunchedEffect(requestedTab) {
        if (requestedTab != null) selectedTab = requestedTab
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                HomeTab.entries.forEach { tab ->
                    val isSelected = tab == selectedTab
                    NavigationBarItem(
                        selected = isSelected,
                        onClick = {
                            if (!isSelected) {
                                selectedTab = tab
                                onTabSelected(tab)
                            }
                        },
                        modifier = Modifier.semantics {
                            stateDescription = if (isSelected) selectedLabel else unselectedLabel
                        },
                        icon = {},
                        label = { Text(tabLabels[tab.ordinal]) },
                    )
                }
            }
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            when (selectedTab) {
                HomeTab.READING -> BookshelfScreen(
                    labels = readingLabels,
                    entries = readingEntries,
                    dialog = readingDialog,
                    actions = readingActions,
                    selecting = readingSelecting,
                    selected = readingSelected,
                    filter = readingFilter,
                )

                HomeTab.SETTINGS -> SettingsHomeScreen(
                    title = settingsTitle,
                    sections = settingsSections,
                    openHint = settingsOpenHint,
                    onOpen = onSettingsOpen,
                )

                HomeTab.TOOLBOX -> ToolboxScreen(
                    title = toolboxTitle,
                    openHint = toolboxOpenHint,
                    onPick = onToolPicked,
                )
            }
        }
    }
}
