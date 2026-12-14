/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 工具 Tab：一页工具列表，选中某个工具就直接进它自己的页面（各自独立 Activity，
 * 从工具页返回落回本列表）。
 *
 * 这里只是入口，不含任何功能逻辑：图片转点显（TactileStripActivity）、
 * 数理化翻译（MathBrailleActivity）、乐谱翻译（MusicTranslateActivity）、
 * 触觉图导出（TactileExportActivity）原本都已实现，此前的入口分散在书架页与桌面图标上，
 * 现在收敛到这一处。
 *
 * 无障碍：
 * - 外壳与行组件直接复用 SettingsHomeScaffold / SettingsActionRow，和设置页同一套
 *   视觉与语义：整行合并成一个焦点（mergeDescendants），点击角色是按钮，
 *   读屏一次朗读「标题 + 摘要」，不靠图标或颜色传达任何信息；
 * - 行内不画图标（本项目面向盲人用户，图标按钮一律不加）；
 * - 只有四条，一次性铺满，没有分页、没有搜索。
 */

package com.linxi.brailleback.compose

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.linxi.brailleback.R

/**
 * 工具清单。
 *
 * 枚举顺序 = 列表顺序，固定为「拍照识字 → 盲汉翻译 → 盲文格式转换 → BRF 拆分
 * → 点位查字 → 图片转点显 → 数理化翻译 → 乐谱翻译 → 触觉图导出」：这是读屏用户最常用的
 * 顺序（先读手头的字，再转文字、再统一格式、再拆分大书，查点位，摸图，处理公式与乐谱，
 * 最后导出打印），不要按字母或笔画重排。标题复用既有功能页的标题文案，不另起一套叫法。
 *
 * 九条都无条件列出：实验开关 TactileExperiment 目前无任何调用方（仅作历史标记，
 * 从未接进入口），工具箱不对它做门控；实验性只体现在摘要文案「（实验功能）」上。
 * 读屏用户看不到界面上的 beta 标记，所以这件事只能靠文案说清。
 */
internal enum class ToolboxTool(
    val titleRes: Int,
    val summaryRes: Int,
) {
    /** 拍照识字：图片进、文字出。 */
    OCR(R.string.ocr_title, R.string.toolbox_ocr_summary),

    /** 盲汉翻译：汉字与盲文双向互转（2026-12-05 新增，等价于阅读器「汉字版」与导入翻译）。 */
    TRANSLATE(R.string.translate_title, R.string.toolbox_translate_summary),

    /** 盲文格式转换：Unicode / BRF / 阳光三种盲文表示互转（2026-12-05 新增，纯本地）。 */
    CONVERT(R.string.convert_title, R.string.toolbox_convert_summary),

    /** BRF 拆分：把一本很大的 BRF 按页切成几卷（2026-12-12 新增，逐字节拷贝、不重排版）。 */
    BRF_SPLIT(R.string.brf_split_title, R.string.toolbox_brf_split_summary),

    /** 点位查字：`1-4-5` 这样的一方是什么，或一个词怎么写（2026-12-05 新增）。 */
    DOTS(R.string.dots_title, R.string.toolbox_dots_summary),

    /** 图片转点显。 */
    STRIP(R.string.tactile_strip_title, R.string.toolbox_strip_summary),

    /** 数理化翻译：公式、化学式、物理符号进，盲文点位出（原名「数学公式转盲文」，2026-12 改名）。 */
    MATH(R.string.math_title, R.string.toolbox_math_summary),

    /** 乐谱翻译：MusicXML 或简谱进，盲文点位出（2026-12-14 新增，与数理化并列）。 */
    MUSIC(R.string.music_title, R.string.toolbox_music_summary),

    /** 触觉图导出。实验功能：用户 2026-11-28 明确要求收进工具箱，故不读 TactileExperiment 开关。 */
    EXPORT(R.string.tactile_export_title, R.string.toolbox_export_summary),
}

/**
 * 工具列表页。
 *
 * [title] 与 [openHint] 由宿主解析后传入；行的标题/摘要按 [ToolboxTool] 里的资源
 * 键就地取，避免把六条文案逐条穿过参数列表。
 *
 * [openHint] 会原样传给 `clickable(onClickLabel = ...)`，那是「动作名」而不是
 * 「操作说明」——TalkBack 自己会补「双击」，所以值必须是纯动词（「进入」/「Open」），
 * 写成「双击进入」会被念成「双击 双击进入」。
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
