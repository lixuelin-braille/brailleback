/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback.compose

import com.linxi.brailleback.BrailleWrapMode
import com.linxi.brailleback.PageGeometry

/**
 * 导出排版选项：连接点显器时，第一项是「按点显器方数排版」。
 *
 * 为什么需要它：点显器会通过驱动上报自己的方数（numTextCells），但导出排版此前只有
 * 20/30/32/40 四档固定方数，连接 32 方设备的人要自己算该选哪一档。这里把设备方数
 * 变成选项本身，并在「跟随设备」时用它作为每行方数，断开后自动回落上次的固定版面。
 *
 * 全部纯逻辑，可在 JVM 单测里覆盖；Activity 只负责把字符串资源和偏好喂进来。
 */
internal sealed interface GeometryChoice {

    /** 按点显器方数排版：方数取自设备上报，随连接变化。 */
    data class FollowDisplay(val cells: Int, val lines: Int) : GeometryChoice

    /** 固定版面（20/30/32/40 × 20/25/28）。 */
    data class Fixed(val columns: Int, val lines: Int) : GeometryChoice

    /**
     * 国标书页常用版面（26/27 行这类印刷厂口径）。
     *
     * 与 [Fixed] 分开是为了让菜单念出「国标」两个字——用户按行数找版面时，
     * 念成「30 方 27 行」会以为和固定档里的 30 方混在一起。
     */
    data class Standard(val columns: Int, val lines: Int) : GeometryChoice

    /** 自定义方数 × 行数。 */
    data object Custom : GeometryChoice

    /** 折行方式开关：点一下换到下一档，不立即导出。 */
    data class WrapToggle(val mode: BrailleWrapMode) : GeometryChoice

    /**
     * 页码开关：BRF 每页页眉加一行「第 X 页」。
     *
     * 只对 BRF 生效（只有它分页）；BRL / 文本连续行，没有页可言。
     */
    data class PageNumberToggle(val enabled: Boolean) : GeometryChoice
}

internal object ExportGeometryCatalog {

    /** 可用的方数下限：再低就不是一行盲文了，按设备方数排也不成立。 */
    const val MIN_FOLLOW_CELLS = 8

    /**
     * 设备上报的方数是否可用，以及实际该按多少方排。
     *
     * 下限不接受（低于 8 方不是一行盲文）；**上限不是拒绝而是钳制**：
     * 中文盲文每行最宽 40 方（[PageGeometry.MAX_COLUMNS]），80 方设备不是
     * 不能用，只是排在左 40 格。原先「超过 80 直接判为误报丢弃」会让这类
     * 设备悄悄回落到上次的固定版面（可能是 20 方），比钳制更离谱。
     */
    fun followCells(
        reportedCells: Int?,
        maxColumns: Int = PageGeometry.MAX_COLUMNS,
    ): Int? =
        reportedCells
            ?.takeIf { it >= MIN_FOLLOW_CELLS }
            ?.coerceAtMost(maxColumns)

    /**
     * 版面菜单项：能跟随时第一项是 [GeometryChoice.FollowDisplay]，
     * 其后按固定方数 × 固定行数铺开，再是自定义，最后是折行方式开关。
     */
    fun choices(
        reportedCells: Int?,
        fixedColumns: List<Int>,
        fixedLines: List<Int>,
        linesForFollow: Int,
        wrapMode: BrailleWrapMode = BrailleWrapMode.WORD,
        pageNumbers: Boolean = false,
        standardLayouts: List<PageGeometry> = emptyList(),
        maxColumns: Int = PageGeometry.MAX_COLUMNS,
    ): List<GeometryChoice> {
        val cells = followCells(reportedCells, maxColumns)
        return buildList {
            if (cells != null) add(GeometryChoice.FollowDisplay(cells, linesForFollow))
            fixedColumns.forEach { columns ->
                fixedLines.forEach { lines ->
                    add(GeometryChoice.Fixed(columns, lines))
                }
            }
            standardLayouts.forEach { geometry ->
                add(GeometryChoice.Standard(geometry.columns, geometry.linesPerPage))
            }
            add(GeometryChoice.Custom)
            add(GeometryChoice.WrapToggle(wrapMode))
            add(GeometryChoice.PageNumberToggle(pageNumbers))
        }
    }

    /** 该选项拍定的固定版面；跟随设备、自定义和两个开关返回 null。 */
    fun fixedPage(choice: GeometryChoice): PageGeometry? = when (choice) {
        is GeometryChoice.Fixed -> PageGeometry(choice.columns, choice.lines)
        is GeometryChoice.Standard -> PageGeometry(choice.columns, choice.lines)
        else -> null
    }

    /**
     * 折行开关的下一档：按词 → 按方数 → 不折行 → 按词。
     *
     * 三档是一个环，不另设「上一档」：菜单项只有一行，点按循环最省动作，
     * 每一档的标签都写明「当前」和「点按会变成什么」，不用记顺序。
     */
    fun nextWrapMode(mode: BrailleWrapMode): BrailleWrapMode = when (mode) {
        BrailleWrapMode.WORD -> BrailleWrapMode.CELL
        BrailleWrapMode.CELL -> BrailleWrapMode.NONE
        BrailleWrapMode.NONE -> BrailleWrapMode.WORD
    }

    /**
     * 真正用于导出的版面：
     * 跟随开启且有可用设备方数时，每行方数取设备方数、每页行数沿用用户上次的行数；
     * 否则一律用已保存的固定版面（因此断开点显器不会改变导出结果）。
     */
    fun resolve(
        stored: PageGeometry,
        followEnabled: Boolean,
        reportedCells: Int?,
        maxColumns: Int = PageGeometry.MAX_COLUMNS,
    ): PageGeometry {
        if (!followEnabled) return stored
        val cells = followCells(reportedCells, maxColumns) ?: return stored
        return PageGeometry(cells, stored.linesPerPage)
    }
}
