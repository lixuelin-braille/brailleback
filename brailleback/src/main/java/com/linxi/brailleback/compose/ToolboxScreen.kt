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
 * - 九条按用途分成三组（文字与文件 / 查询与触觉 / 公式、乐谱与打印），
 *   组标题用 heading()，读屏可以按标题整段跳过——九条平铺时只能一条条滑；
 *   分组只加标题、不改顺序，条目次序仍与 [ToolboxTool] 的枚举顺序一致；
 * - 行内不画图标（本项目面向盲人用户，图标按钮一律不加）；
 * - 一次性铺满，没有分页、没有搜索。
 */

package com.linxi.brailleback.compose

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.linxi.brailleback.R

/**
 * 工具分组。只用于列表分段与读屏跳转，不参与任何功能判断。
 *
 * 分组是按【既有顺序】切的，没有为了分组去重排条目：顺序本身是读屏用户的常用顺序
 * （见 [ToolboxTool] 的注释），重排会让肌肉记忆失效。所以组的划分必须保证
 * 同一组的条目在枚举里是连续的，单测 `ToolboxCatalogTest` 会检查这一点。
 */
internal enum class ToolboxGroup(val titleRes: Int) {
    /** 文字与文件：把文字译成盲文、把已有盲文/成品文件换格式、拆分。 */
    TEXT_FILE(R.string.toolbox_group_text_file),

    /** 查询与触觉：查一方点位是什么、把图送到点显上摸。 */
    LOOKUP_TOUCH(R.string.toolbox_group_lookup_touch),

    /** 公式、乐谱与打印：数理化与乐谱翻译，以及把图打成触觉图。 */
    FORMULA_MUSIC(R.string.toolbox_group_formula_music),
}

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
    val group: ToolboxGroup,
) {
    /** 拍照识字：图片进、文字出。 */
    OCR(R.string.ocr_title, R.string.toolbox_ocr_summary, ToolboxGroup.TEXT_FILE),

    /** 盲汉翻译：汉字与盲文双向互转（2026-12-05 新增，等价于阅读器「汉字版」与导入翻译）。 */
    TRANSLATE(R.string.translate_title, R.string.toolbox_translate_summary, ToolboxGroup.TEXT_FILE),

    /** 盲文格式转换：Unicode / BRF / 阳光三种盲文表示互转（2026-12-05 新增，纯本地）。 */
    CONVERT(R.string.convert_title, R.string.toolbox_convert_summary, ToolboxGroup.TEXT_FILE),

    /** BRF 拆分：把一本很大的 BRF 按页切成几卷（2026-12-12 新增，逐字节拷贝、不重排版）。 */
    BRF_SPLIT(R.string.brf_split_title, R.string.toolbox_brf_split_summary, ToolboxGroup.TEXT_FILE),

    /** 点位查字：`1-4-5` 这样的一方是什么，或一个词怎么写（2026-12-05 新增）。 */
    DOTS(R.string.dots_title, R.string.toolbox_dots_summary, ToolboxGroup.LOOKUP_TOUCH),

    /** 图片转点显。 */
    STRIP(R.string.tactile_strip_title, R.string.toolbox_strip_summary, ToolboxGroup.LOOKUP_TOUCH),

    /** 数理化翻译：公式、化学式、物理符号进，盲文点位出（原名「数学公式转盲文」，2026-12 改名）。 */
    MATH(R.string.math_title, R.string.toolbox_math_summary, ToolboxGroup.FORMULA_MUSIC),

    /** 乐谱翻译：MusicXML 或简谱进，盲文点位出（2026-12-14 新增，与数理化并列）。 */
    MUSIC(R.string.music_title, R.string.toolbox_music_summary, ToolboxGroup.FORMULA_MUSIC),

    /** 触觉图导出。实验功能：用户 2026-11-28 明确要求收进工具箱，故不读 TactileExperiment 开关。 */
    EXPORT(
        R.string.tactile_export_title,
        R.string.toolbox_export_summary,
        ToolboxGroup.FORMULA_MUSIC,
    ),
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
    // 组标题在这里先取好：LazyListScope 的 lambda 不是 @Composable，里面不能用
    // stringResource（只能在 item { } 的合成内容里用）。
    val groupTitles = ToolboxGroup.entries.associateWith { stringResource(it.titleRes) }
    SettingsHomeScaffold(title = title) {
        var currentGroup: ToolboxGroup? = null
        ToolboxTool.entries.forEach { tool ->
            // 组标题只在换组时插一条，组名用 heading()，读屏可按标题跳段。
            if (tool.group != currentGroup) {
                currentGroup = tool.group
                settingsSectionHeader(groupTitles.getValue(tool.group))
            }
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
