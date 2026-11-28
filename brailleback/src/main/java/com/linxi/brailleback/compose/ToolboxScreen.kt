/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 工具 Tab：一页工具列表，选中某个工具就直接进它自己的页面（各自独立 Activity，
 * 从工具页返回落回本列表）。
 *
 * 这里只是入口，不含任何功能逻辑：图片转点显（TactileStripActivity）、
 * 数学公式转盲文（MathBrailleActivity）、触觉图导出（TactileExportActivity）
 * 三个功能原本都已实现，此前的入口分散在书架页与桌面图标上，现在收敛到这一处。
 *
 * 无障碍：
 * - 外壳与行组件直接复用 SettingsHomeScaffold / SettingsActionRow，和设置页同一套
 *   视觉与语义：整行合并成一个焦点（mergeDescendants），点击角色是按钮，
 *   读屏一次朗读「标题 + 摘要」，不靠图标或颜色传达任何信息；
 * - 行内不画图标（本项目面向盲人用户，图标按钮一律不加）；
 * - 只有三条，一次性铺满，没有分页、没有搜索。
 */

package com.linxi.brailleback.compose

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.linxi.brailleback.R

/**
 * 工具清单。
 *
 * 枚举顺序 = 列表顺序，固定为「图片转点显 → 数学公式转盲文 → 触觉图导出」：
 * 这是读屏用户最常用的顺序（先把手头的图摸一遍，再处理公式，最后才导出打印），
 * 不要按字母或笔画重排。标题复用既有功能页的标题文案，不另起一套叫法。
 *
 * 三条都无条件列出，没有任何门控：触觉图导出在代码里还挂着 TactileExperiment
 * 实验开关（默认关），但用户 2026-11-28 明确要求把它收进工具箱，这本身就等于
 * 「显式打开」。读屏用户看不到界面上的 beta 标记，所以实验性质写进摘要文案里。
 */
internal enum class ToolboxTool(
    val titleRes: Int,
    val summaryRes: Int,
) {
    /** 图片转点显。 */
    STRIP(R.string.tactile_strip_title, R.string.toolbox_strip_summary),

    /** 数学公式转盲文。 */
    MATH(R.string.math_title, R.string.toolbox_math_summary),

    /** 触觉图导出。 */
    // 实验功能：用户 2026-11-28 明确要求收进工具箱，故不读 TactileExperiment 开关。
    EXPORT(R.string.tactile_export_title, R.string.toolbox_export_summary),
}

/**
 * 工具列表页。
 *
 * [title] 与 [openHint] 由宿主解析后传入；行的标题/摘要按 [ToolboxTool] 里的资源
 * 键就地取，避免把六条文案逐条穿过参数列表。
 */
@Composable
internal fun ToolboxScreen(
    title: String,
    openHint: String,
    onPick: (ToolboxTool) -> Unit,
) {
    SettingsHomeScaffold(title = title) {
        ToolboxTool.entries.forEach { tool ->
            item(key = "tool:${tool.name}") {
                SettingsActionRow(
                    title = stringResource(tool.titleRes),
                    summary = stringResource(tool.summaryRes),
                    clickLabel = openHint,
                    onClick = { onPick(tool) },
                )
            }
        }
    }
}
